//! Aggiornamento dell'exe portable dalle release pubbliche di GitHub.
//!
//! Ogni release contiene `OndaRadio-<versione>-windows.exe` e il file `.sig` con una firma Ed25519
//! creata dal workflow di rilascio con una chiave privata che esiste solo nei Secrets di GitHub.
//! La chiave pubblica è dentro l'app: un exe non firmato da quella chiave (o firmato per un'altra
//! versione) viene rifiutato, anche se qualcuno riuscisse a pubblicare una release falsa.

use base64::{engine::general_purpose::STANDARD as B64, Engine};
use ed25519_dalek::{Signature, Verifier, VerifyingKey};
use reqwest::{redirect, Client};
use serde::Serialize;
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::{path::Path, time::Duration};

const REPO: &str = "OldRomance89/ondaradio";
const DOWNLOAD_PREFIX: &str = "https://github.com/OldRomance89/ondaradio/releases/download/";
const MAX_EXE_BYTES: usize = 80 * 1024 * 1024;

/// Chiave pubblica Ed25519 (32 byte, base64) che verifica gli aggiornamenti.
const UPDATE_PUBLIC_KEY: &str = "bk7Ezk4SZ3ce4W4bzyaATGSmbvgHP/V6XEf0jMplEzA=";

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Release {
    pub version: String,
    pub notes: String,
    #[serde(skip)]
    exe_url: String,
    #[serde(skip)]
    sig_url: String,
}

pub fn client() -> Result<Client, String> {
    Client::builder()
        .user_agent(concat!("OndaRadio/", env!("CARGO_PKG_VERSION"), " (desktop)"))
        .https_only(true)
        .connect_timeout(Duration::from_secs(10))
        .timeout(Duration::from_secs(180))
        .redirect(redirect::Policy::limited(5))
        .build()
        .map_err(|e| e.to_string())
}

/// Ultima release, se più recente di `current`.
pub async fn check(client: &Client, current: &str) -> Result<Option<Release>, String> {
    let body = get_limited(client, &format!("https://api.github.com/repos/{REPO}/releases/latest"), 1024 * 1024).await?;
    let json: Value = serde_json::from_slice(&body).map_err(|_| "Risposta di GitHub non valida".to_string())?;
    let Some(release) = parse_release(&json) else { return Ok(None) };
    Ok(if is_newer(&release.version, current) { Some(release) } else { None })
}

fn parse_release(json: &Value) -> Option<Release> {
    if json.get("draft").and_then(Value::as_bool) == Some(true)
        || json.get("prerelease").and_then(Value::as_bool) == Some(true)
    {
        return None;
    }
    let version = json.get("tag_name")?.as_str()?.trim_start_matches('v').to_string();
    parse_version(&version)?;
    let exe_name = format!("OndaRadio-{version}-windows.exe");
    let mut exe_url = None;
    let mut sig_url = None;
    for asset in json.get("assets")?.as_array()? {
        let name = asset.get("name").and_then(Value::as_str).unwrap_or("");
        let url = asset.get("browser_download_url").and_then(Value::as_str).unwrap_or("");
        if !url.starts_with(DOWNLOAD_PREFIX) {
            continue;
        }
        if name == exe_name {
            exe_url = Some(url.to_string());
        } else if name == format!("{exe_name}.sig") {
            sig_url = Some(url.to_string());
        }
    }
    let notes = crate::safety::clean_text(json.get("body").and_then(Value::as_str).unwrap_or(""), 800);
    Some(Release { version, notes, exe_url: exe_url?, sig_url: sig_url? })
}

fn parse_version(v: &str) -> Option<[u32; 3]> {
    let parts: Vec<&str> = v.trim().trim_start_matches('v').split('.').collect();
    if parts.len() != 3 || parts.iter().any(|p| p.is_empty() || p.len() > 4 || !p.chars().all(|c| c.is_ascii_digit())) {
        return None;
    }
    Some([parts[0].parse().ok()?, parts[1].parse().ok()?, parts[2].parse().ok()?])
}

pub fn is_newer(remote: &str, local: &str) -> bool {
    match (parse_version(remote), parse_version(local)) {
        (Some(r), Some(l)) => r > l,
        (Some(_), None) => true,
        _ => false,
    }
}

/// Messaggio firmato dal workflow: lega la firma alla versione e al contenuto esatto dell'exe.
fn signed_message(version: &str, exe: &[u8]) -> String {
    let digest = Sha256::digest(exe);
    let hex: String = digest.iter().map(|b| format!("{b:02x}")).collect();
    format!("OndaRadio|windows|{version}|{hex}")
}

pub fn verify(version: &str, exe: &[u8], sig_b64: &str, public_key_b64: &str) -> Result<(), String> {
    let key_bytes: [u8; 32] = B64
        .decode(public_key_b64.trim())
        .ok()
        .and_then(|k| k.try_into().ok())
        .ok_or("Chiave di verifica non valida")?;
    let key = VerifyingKey::from_bytes(&key_bytes).map_err(|_| "Chiave di verifica non valida")?;
    let sig_bytes: [u8; 64] = B64
        .decode(sig_b64.trim())
        .ok()
        .and_then(|s| s.try_into().ok())
        .ok_or("Firma dell'aggiornamento non valida")?;
    let sig = Signature::from_bytes(&sig_bytes);
    key.verify(signed_message(version, exe).as_bytes(), &sig)
        .map_err(|_| "La firma dell'aggiornamento non è valida: installazione annullata".to_string())
}

/// Scarica, verifica e sostituisce l'exe in esecuzione. Restituisce il percorso del nuovo exe.
pub async fn install(client: &Client, release: &Release) -> Result<std::path::PathBuf, String> {
    let sig = get_limited(client, &release.sig_url, 4 * 1024).await?;
    let exe = get_limited(client, &release.exe_url, MAX_EXE_BYTES).await?;
    verify(&release.version, &exe, &String::from_utf8_lossy(&sig), UPDATE_PUBLIC_KEY)?;

    let current = std::env::current_exe().map_err(|e| e.to_string())?;
    replace_exe(&current, &exe)?;
    Ok(current)
}

/// Windows permette di rinominare un exe in esecuzione: il vecchio diventa .old e viene
/// cancellato al prossimo avvio.
fn replace_exe(current: &Path, new_bytes: &[u8]) -> Result<(), String> {
    let new_path = current.with_extension("exe.new");
    let old_path = current.with_extension("exe.old");
    let not_writable = |_| "La cartella dell'app non è scrivibile: sposta OndaRadio in una cartella tua".to_string();
    std::fs::write(&new_path, new_bytes).map_err(not_writable)?;
    let _ = std::fs::remove_file(&old_path);
    std::fs::rename(current, &old_path).map_err(not_writable)?;
    if let Err(e) = std::fs::rename(&new_path, current) {
        // ripristina la versione precedente
        let _ = std::fs::rename(&old_path, current);
        return Err(e.to_string());
    }
    Ok(())
}

/// Al primo avvio dopo un aggiornamento cancella i file rimasti.
pub fn cleanup_leftovers() {
    if let Ok(current) = std::env::current_exe() {
        let _ = std::fs::remove_file(current.with_extension("exe.old"));
        let _ = std::fs::remove_file(current.with_extension("exe.new"));
    }
}

async fn get_limited(client: &Client, url: &str, max: usize) -> Result<Vec<u8>, String> {
    let mut resp = client
        .get(url)
        .header("Accept", "application/vnd.github+json, application/octet-stream")
        .send()
        .await
        .map_err(|_| "Impossibile contattare GitHub".to_string())?;
    if !resp.status().is_success() {
        return Err(format!("GitHub ha risposto con errore {}", resp.status().as_u16()));
    }
    if resp.content_length().map_or(false, |l| l as usize > max) {
        return Err("File troppo grande".into());
    }
    let mut out = Vec::new();
    while let Some(chunk) = resp.chunk().await.map_err(|e| e.to_string())? {
        if out.len() + chunk.len() > max {
            return Err("File troppo grande".into());
        }
        out.extend_from_slice(&chunk);
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use ed25519_dalek::{Signer, SigningKey};

    #[test]
    fn versions() {
        assert!(is_newer("1.6.1", "1.6.0"));
        assert!(is_newer("2.0.0", "1.99.99"));
        assert!(!is_newer("1.6.0", "1.6.0"));
        assert!(!is_newer("1.5.9", "1.6.0"));
        assert!(!is_newer("1.6.0-beta", "1.5.0"));
    }

    #[test]
    fn signature_binds_version_and_content() {
        let sk = SigningKey::from_bytes(&[7u8; 32]);
        let pk = B64.encode(sk.verifying_key().to_bytes());
        let exe = b"MZ fake exe";
        let sig = B64.encode(sk.sign(signed_message("1.6.0", exe).as_bytes()).to_bytes());
        assert!(verify("1.6.0", exe, &sig, &pk).is_ok());
        assert!(verify("1.6.1", exe, &sig, &pk).is_err(), "stessa firma, altra versione");
        assert!(verify("1.6.0", b"MZ tampered", &sig, &pk).is_err(), "exe modificato");
        let other = B64.encode(SigningKey::from_bytes(&[9u8; 32]).verifying_key().to_bytes());
        assert!(verify("1.6.0", exe, &sig, &other).is_err(), "chiave diversa");
    }

    #[test]
    fn release_parsing_only_trusts_this_repo() {
        let json = serde_json::json!({
            "tag_name": "v1.6.0", "draft": false, "prerelease": false, "body": "Novità",
            "assets": [
                {"name": "OndaRadio-1.6.0-windows.exe", "browser_download_url": "https://evil.example/OndaRadio.exe"},
                {"name": "OndaRadio-1.6.0-windows.exe.sig", "browser_download_url": format!("{DOWNLOAD_PREFIX}v1.6.0/OndaRadio-1.6.0-windows.exe.sig")}
            ]
        });
        assert!(parse_release(&json).is_none());
    }

    #[test]
    fn replace_and_cleanup() {
        let dir = std::env::temp_dir().join(format!("onda-upd-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let exe = dir.join("OndaRadio.exe");
        std::fs::write(&exe, b"old").unwrap();
        replace_exe(&exe, b"new").unwrap();
        assert_eq!(std::fs::read(&exe).unwrap(), b"new");
        assert_eq!(std::fs::read(exe.with_extension("exe.old")).unwrap(), b"old");
        std::fs::remove_dir_all(&dir).ok();
    }
}
