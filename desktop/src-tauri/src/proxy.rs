//! Proxy audio locale (solo 127.0.0.1).
//!
//! Perché esiste: per il volume uniforme l'interfaccia deve elaborare l'audio con Web Audio, che
//! funziona solo con flussi "same-origin" o con CORS, mentre quasi nessuna radio invia CORS.
//! Il proxy scarica lo stream, toglie i metadati ICY (il titolo del brano arriva così dalla stessa
//! connessione, senza collegamenti extra) e lo passa alla WebView con l'header CORS giusto.
//!
//! Sicurezza:
//! - ascolta solo su 127.0.0.1, porta casuale;
//! - ogni URL contiene un token casuale di 256 bit: altri programmi o siti non possono usarlo;
//! - accetta solo l'host 127.0.0.1:porta (difesa dal DNS rebinding) e solo lo stream corrente;
//! - inoltra solo URL http/https pubblici, validati, e non segue redirect verso la rete locale.

use crate::{icy, safety};
use reqwest::{redirect, Client};
use std::{
    sync::{
        atomic::{AtomicU64, AtomicUsize, Ordering},
        Arc, Mutex,
    },
    time::Duration,
};
use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::{TcpListener, TcpStream},
};

const MAX_REQUEST_HEAD: usize = 8 * 1024;
const MAX_CONNECTIONS: usize = 4;
const ALLOWED_ORIGINS: [&str; 3] = ["http://tauri.localhost", "https://tauri.localhost", "tauri://localhost"];

/// Chiamata per ogni nuovo titolo: (titolo, id dello stream)
pub type TitleCallback = Arc<dyn Fn(String, u64) + Send + Sync>;

pub struct Proxy {
    port: u16,
    token: String,
    current: Mutex<Option<(u64, String)>>,
    /// Stream rifiutati perché portavano alla rete locale: niente ripiego diretto per questi
    blocked: Mutex<Vec<u64>>,
    next_id: AtomicU64,
    connections: AtomicUsize,
    client: Client,
    on_title: TitleCallback,
}

impl Proxy {
    /// Avvia il proxy su una porta casuale di 127.0.0.1.
    pub async fn start(on_title: TitleCallback) -> Result<Arc<Proxy>, String> {
        let listener = TcpListener::bind("127.0.0.1:0").await.map_err(|e| e.to_string())?;
        let port = listener.local_addr().map_err(|e| e.to_string())?.port();
        let proxy = Arc::new(Proxy {
            port,
            token: random_token()?,
            current: Mutex::new(None),
            blocked: Mutex::new(Vec::new()),
            next_id: AtomicU64::new(1),
            connections: AtomicUsize::new(0),
            client: upstream_client()?,
            on_title,
        });
        let p = proxy.clone();
        tokio::spawn(async move {
            while let Ok((socket, _)) = listener.accept().await {
                if p.connections.load(Ordering::SeqCst) >= MAX_CONNECTIONS {
                    continue; // il socket viene chiuso subito
                }
                let p2 = p.clone();
                p2.connections.fetch_add(1, Ordering::SeqCst);
                tokio::spawn(async move {
                    let _ = p2.handle(socket).await;
                    p2.connections.fetch_sub(1, Ordering::SeqCst);
                });
            }
        });
        Ok(proxy)
    }

    /// Registra lo stream da riprodurre e restituisce (URL locale, id). Lo stream precedente si chiude.
    pub fn open(&self, url: &str) -> Result<(String, u64), String> {
        if !safety::is_allowed_stream_url(url) || !safety::is_public_host(url) {
            return Err("Indirizzo della stazione non consentito".into());
        }
        let id = self.next_id.fetch_add(1, Ordering::SeqCst);
        *self.current.lock().map_err(|_| "errore interno")? = Some((id, url.to_string()));
        Ok((format!("http://127.0.0.1:{}/stream/{}/{}", self.port, self.token, id), id))
    }

    /// Chiude lo stream corrente (le connessioni aperte terminano entro pochi istanti).
    pub fn close(&self) {
        if let Ok(mut c) = self.current.lock() {
            *c = None;
        }
    }

    /// true se lo stream `id` è stato rifiutato per un redirect verso la rete locale.
    pub fn is_blocked(&self, id: u64) -> bool {
        self.blocked.lock().map(|b| b.contains(&id)).unwrap_or(false)
    }

    fn mark_blocked(&self, id: u64) {
        if let Ok(mut b) = self.blocked.lock() {
            if b.len() > 64 {
                b.clear();
            }
            b.push(id);
        }
    }

    fn is_current(&self, id: u64) -> bool {
        self.current.lock().map(|c| c.as_ref().map(|(i, _)| *i) == Some(id)).unwrap_or(false)
    }

    async fn handle(&self, mut socket: TcpStream) -> Result<(), String> {
        let head = read_head(&mut socket).await?;
        let req = parse_request(&head).ok_or("richiesta non valida")?;

        let expected_host = format!("127.0.0.1:{}", self.port);
        if req.host.as_deref() != Some(expected_host.as_str()) {
            return respond_error(&mut socket, 403).await;
        }
        let Some(id) = req.path_id(&self.token) else {
            return respond_error(&mut socket, 404).await;
        };
        let url = match self.current.lock().ok().and_then(|c| c.clone()) {
            Some((cur, url)) if cur == id => url,
            _ => return respond_error(&mut socket, 404).await,
        };
        let origin = req
            .origin
            .as_deref()
            .filter(|o| ALLOWED_ORIGINS.contains(o))
            .unwrap_or(ALLOWED_ORIGINS[0])
            .to_string();

        let mut resp = match self.client.get(&url).header("Icy-MetaData", "1").send().await {
            Ok(r) => r,
            Err(_) => return respond_error(&mut socket, 502).await,
        };
        // Un redirect non seguito significa che portava alla rete locale (vedi upstream_client)
        if resp.status().is_redirection() || !safety::is_public_host(resp.url().as_str()) {
            self.mark_blocked(id);
            return respond_error(&mut socket, 403).await;
        }
        if !resp.status().is_success() {
            return respond_error(&mut socket, 502).await;
        }
        let content_type = resp
            .headers()
            .get("content-type")
            .and_then(|v| v.to_str().ok())
            .map(|v| v.split(';').next().unwrap_or("").trim().to_ascii_lowercase())
            .filter(|v| is_audio_type(v))
            .unwrap_or_else(|| "audio/mpeg".into());
        let metaint = resp
            .headers()
            .get("icy-metaint")
            .and_then(|v| v.to_str().ok())
            .and_then(|s| s.trim().parse::<usize>().ok())
            .filter(|&n| n > 0 && n <= icy::MAX_METAINT);

        let header = format!(
            "HTTP/1.1 200 OK\r\nContent-Type: {content_type}\r\nAccess-Control-Allow-Origin: {origin}\r\n\
             Vary: Origin\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
        );
        socket.write_all(header.as_bytes()).await.map_err(|e| e.to_string())?;

        let mut stripper = metaint.map(icy::IcyStripper::new);
        let mut last_title: Option<String> = None;
        let mut audio = Vec::with_capacity(32 * 1024);
        loop {
            if !self.is_current(id) {
                break;
            }
            let chunk = match tokio::time::timeout(Duration::from_secs(30), resp.chunk()).await {
                Ok(Ok(Some(c))) => c,
                _ => break,
            };
            audio.clear();
            match stripper.as_mut() {
                Some(s) => {
                    for title in s.feed(&chunk, &mut audio) {
                        if last_title.as_deref() != Some(title.as_str()) {
                            (self.on_title)(title.clone(), id);
                            last_title = Some(title);
                        }
                    }
                }
                None => audio.extend_from_slice(&chunk),
            }
            if !audio.is_empty() && socket.write_all(&audio).await.is_err() {
                break; // la WebView ha chiuso la connessione
            }
        }
        let _ = socket.shutdown().await;
        Ok(())
    }
}

struct Request {
    path: String,
    host: Option<String>,
    origin: Option<String>,
}

impl Request {
    /// Estrae l'id da /stream/<token>/<id>, confrontando il token in tempo costante.
    fn path_id(&self, token: &str) -> Option<u64> {
        let rest = self.path.strip_prefix("/stream/")?;
        let (tok, id) = rest.split_once('/')?;
        if !constant_time_eq(tok.as_bytes(), token.as_bytes()) {
            return None;
        }
        id.parse().ok()
    }
}

fn parse_request(head: &str) -> Option<Request> {
    let mut lines = head.split("\r\n");
    let mut first = lines.next()?.split(' ');
    if first.next()? != "GET" {
        return None;
    }
    let path = first.next()?.to_string();
    let mut host = None;
    let mut origin = None;
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            match k.trim().to_ascii_lowercase().as_str() {
                "host" => host = Some(v.trim().to_string()),
                "origin" => origin = Some(v.trim().to_string()),
                _ => {}
            }
        }
    }
    Some(Request { path, host, origin })
}

async fn read_head(socket: &mut TcpStream) -> Result<String, String> {
    let mut buf = Vec::with_capacity(1024);
    let mut tmp = [0u8; 1024];
    let read = async {
        loop {
            let n = socket.read(&mut tmp).await.map_err(|e| e.to_string())?;
            if n == 0 {
                return Err("connessione chiusa".to_string());
            }
            buf.extend_from_slice(&tmp[..n]);
            if buf.windows(4).any(|w| w == b"\r\n\r\n") {
                return Ok(());
            }
            if buf.len() > MAX_REQUEST_HEAD {
                return Err("richiesta troppo lunga".to_string());
            }
        }
    };
    tokio::time::timeout(Duration::from_secs(5), read).await.map_err(|_| "timeout".to_string())??;
    String::from_utf8(buf).map_err(|_| "richiesta non valida".to_string())
}

async fn respond_error(socket: &mut TcpStream, code: u16) -> Result<(), String> {
    let text = match code {
        403 => "Forbidden",
        404 => "Not Found",
        _ => "Bad Gateway",
    };
    let msg = format!("HTTP/1.1 {code} {text}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
    let _ = socket.write_all(msg.as_bytes()).await;
    let _ = socket.shutdown().await;
    Ok(())
}

fn is_audio_type(v: &str) -> bool {
    v.starts_with("audio/") || v == "application/ogg" || v == "video/mp2t"
}

fn constant_time_eq(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

/// Token casuale da 32 byte, dal generatore crittografico del sistema operativo.
fn random_token() -> Result<String, String> {
    let mut bytes = [0u8; 32];
    getrandom::getrandom(&mut bytes).map_err(|e| e.to_string())?;
    Ok(bytes.iter().map(|b| format!("{b:02x}")).collect())
}

/// Client per gli stream: al massimo 5 redirect e mai verso la rete locale.
///
/// I redirect da https a http sono ammessi: molte radio (es. Dance Wave!) pubblicano un indirizzo https
/// che rimanda al server di streaming in http. Bloccarli non aggiungeva sicurezza, perché il ripiego
/// diretto della WebView li segue comunque, e toglieva volume uniforme e titolo a quelle radio.
/// L'audio è pubblico e i dati dello stream non vengono mai eseguiti.
pub fn upstream_client() -> Result<Client, String> {
    let policy = redirect::Policy::custom(|attempt| {
        if attempt.previous().len() >= 5 {
            attempt.error("troppi redirect")
        } else if !safety::is_public_host(attempt.url().as_str()) {
            attempt.stop()
        } else {
            attempt.follow()
        }
    });
    Client::builder()
        .user_agent(concat!("OndaRadio/", env!("CARGO_PKG_VERSION"), " (desktop)"))
        .connect_timeout(Duration::from_secs(10))
        .redirect(policy)
        .build()
        .map_err(|e| e.to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn request_parsing_and_token() {
        let head = "GET /stream/abcd/7 HTTP/1.1\r\nHost: 127.0.0.1:5000\r\nOrigin: http://tauri.localhost\r\nRange: bytes=0-\r\n\r\n";
        let r = parse_request(head).unwrap();
        assert_eq!(r.host.as_deref(), Some("127.0.0.1:5000"));
        assert_eq!(r.origin.as_deref(), Some("http://tauri.localhost"));
        assert_eq!(r.path_id("abcd"), Some(7));
        assert_eq!(r.path_id("abce"), None);
        assert!(parse_request("POST /stream/abcd/7 HTTP/1.1\r\n\r\n").is_none());
    }

    #[test]
    fn audio_types() {
        assert!(is_audio_type("audio/mpeg"));
        assert!(is_audio_type("audio/aacp"));
        assert!(!is_audio_type("text/html"));
    }

    #[tokio::test]
    async fn rejects_wrong_token_and_host() {
        let proxy = Proxy::start(Arc::new(|_, _| {})).await.unwrap();
        let (url, _id) = proxy.open("http://stream.example.com/live").unwrap();
        assert!(url.starts_with("http://127.0.0.1:"));
        assert!(proxy.open("http://192.168.1.1/x").is_err());

        // Token sbagliato -> 404, Host sbagliato -> 403
        for (path, host, expected) in [
            ("/stream/wrong/1".to_string(), format!("127.0.0.1:{}", proxy.port), "404"),
            (format!("/stream/{}/1", proxy.token), "evil.example:80".to_string(), "403"),
        ] {
            let mut s = TcpStream::connect(("127.0.0.1", proxy.port)).await.unwrap();
            s.write_all(format!("GET {path} HTTP/1.1\r\nHost: {host}\r\n\r\n").as_bytes()).await.unwrap();
            let mut out = String::new();
            s.read_to_string(&mut out).await.unwrap();
            assert!(out.starts_with(&format!("HTTP/1.1 {expected}")), "{out}");
        }
    }
}
