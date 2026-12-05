//! Lettura del titolo del brano in onda (metadati ICY / Shoutcast-Icecast).
//!
//! Non serve a riprodurre l'audio (lo fa la WebView): ogni 15 secondi si apre una connessione
//! breve allo stream, si legge solo il primo blocco di metadati e si chiude.

use crate::safety;
use reqwest::{redirect, Client};
use std::time::Duration;

const MAX_METAINT: usize = 256 * 1024;

pub enum IcyResult {
    /// Titolo trovato (già ripulito)
    Title(String),
    /// Lo stream invia metadati, ma senza titolo in questo momento
    Empty,
    /// Lo stream non invia metadati: inutile riprovare
    Unsupported,
}

pub fn client() -> Result<Client, String> {
    Client::builder()
        .user_agent(concat!("OndaRadio/", env!("CARGO_PKG_VERSION"), " (desktop)"))
        .connect_timeout(Duration::from_secs(8))
        .timeout(Duration::from_secs(20))
        .redirect(redirect::Policy::limited(5))
        .build()
        .map_err(|e| e.to_string())
}

pub async fn fetch_title(client: &Client, url: &str) -> Result<IcyResult, String> {
    if !safety::is_allowed_stream_url(url) {
        return Ok(IcyResult::Unsupported);
    }
    let mut resp = client
        .get(url)
        .header("Icy-MetaData", "1")
        .send()
        .await
        .map_err(|e| e.to_string())?;
    if !resp.status().is_success() {
        return Err(format!("HTTP {}", resp.status().as_u16()));
    }
    let metaint = resp
        .headers()
        .get("icy-metaint")
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.trim().parse::<usize>().ok())
        .filter(|&n| n > 0 && n <= MAX_METAINT);
    let Some(metaint) = metaint else {
        return Ok(IcyResult::Unsupported);
    };

    let mut parser = MetaParser::new(metaint);
    while let Some(chunk) = resp.chunk().await.map_err(|e| e.to_string())? {
        if let Some(block) = parser.feed(&chunk) {
            return Ok(match parse_stream_title(&block) {
                Some(t) => IcyResult::Title(t),
                None => IcyResult::Empty,
            });
        }
        if parser.consumed > metaint + 4096 + 16 {
            break;
        }
    }
    Ok(IcyResult::Empty)
}

/// Separa audio e metadati: dopo `metaint` byte di audio arriva un byte di lunghezza (x16)
/// seguito dal blocco di metadati.
struct MetaParser {
    metaint: usize,
    audio_left: usize,
    meta_left: Option<usize>,
    meta: Vec<u8>,
    consumed: usize,
}

impl MetaParser {
    fn new(metaint: usize) -> Self {
        MetaParser { metaint, audio_left: metaint, meta_left: None, meta: Vec::new(), consumed: 0 }
    }

    /// Restituisce il primo blocco di metadati non vuoto (o vuoto, se il server ne manda uno vuoto).
    fn feed(&mut self, mut data: &[u8]) -> Option<Vec<u8>> {
        self.consumed += data.len();
        while !data.is_empty() {
            match self.meta_left {
                None if self.audio_left > 0 => {
                    let take = self.audio_left.min(data.len());
                    self.audio_left -= take;
                    data = &data[take..];
                }
                None => {
                    let len = data[0] as usize * 16;
                    data = &data[1..];
                    if len == 0 {
                        return Some(Vec::new());
                    }
                    self.meta.clear();
                    self.meta_left = Some(len);
                }
                Some(left) => {
                    let take = left.min(data.len());
                    self.meta.extend_from_slice(&data[..take]);
                    data = &data[take..];
                    if left == take {
                        self.meta_left = None;
                        self.audio_left = self.metaint;
                        return Some(std::mem::take(&mut self.meta));
                    }
                    self.meta_left = Some(left - take);
                }
            }
        }
        None
    }
}

/// Estrae StreamTitle='...'; dai metadati. Accetta UTF-8 e, in mancanza, Latin-1.
fn parse_stream_title(block: &[u8]) -> Option<String> {
    let text = match std::str::from_utf8(block) {
        Ok(s) => s.to_string(),
        Err(_) => block.iter().map(|&b| b as char).collect(),
    };
    let start = text.find("StreamTitle='")? + "StreamTitle='".len();
    let rest = &text[start..];
    let end = rest.find("';").unwrap_or_else(|| rest.trim_end_matches('\0').trim_end_matches('\'').len());
    let title = safety::clean_text(&rest[..end], 150);
    let lower = title.to_lowercase();
    // Alcune radio mandano segnaposto inutili
    if title.is_empty() || title == "-" || lower == "unknown" || lower == "n/a" {
        None
    } else {
        Some(title)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn stream(metaint: usize, meta: &str) -> Vec<u8> {
        let mut v = vec![0xAAu8; metaint];
        let mut m = meta.as_bytes().to_vec();
        let blocks = (m.len() + 15) / 16;
        m.resize(blocks * 16, 0);
        v.push(blocks as u8);
        v.extend_from_slice(&m);
        v.extend_from_slice(&[0xBB; 100]);
        v
    }

    #[test]
    fn parses_title_across_chunks() {
        let data = stream(1000, "StreamTitle='Artista - Brano';StreamUrl='';");
        let mut p = MetaParser::new(1000);
        let mut found = None;
        for chunk in data.chunks(7) {
            if let Some(b) = p.feed(chunk) {
                found = Some(b);
                break;
            }
        }
        assert_eq!(parse_stream_title(&found.unwrap()).as_deref(), Some("Artista - Brano"));
    }

    #[test]
    fn latin1_and_placeholders() {
        assert_eq!(parse_stream_title(b"StreamTitle='Caf\xe9 del Mar';").as_deref(), Some("Café del Mar"));
        assert_eq!(parse_stream_title(b"StreamTitle='';"), None);
        assert_eq!(parse_stream_title(b"StreamTitle=' - ';"), None);
        assert_eq!(parse_stream_title(b"nothing here"), None);
    }

    #[test]
    fn empty_block() {
        let mut v = vec![0u8; 10];
        v.push(0);
        let mut p = MetaParser::new(10);
        assert_eq!(p.feed(&v), Some(Vec::new()));
    }
}
