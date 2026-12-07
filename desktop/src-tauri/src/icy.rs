//! Metadati ICY (Shoutcast/Icecast): separa l'audio dai titoli dei brani dentro lo stream.
//!
//! Con l'header `Icy-MetaData: 1` il server inserisce, ogni `metaint` byte di audio, un byte di
//! lunghezza (x16) seguito da un blocco di testo con `StreamTitle='...';`. Il proxy locale usa
//! [IcyStripper] per inoltrare alla WebView solo l'audio e leggere i titoli dalla stessa connessione.

use crate::safety;

/// Massimo intervallo di metadati accettato: valori più grandi non sono plausibili.
pub const MAX_METAINT: usize = 256 * 1024;

pub struct IcyStripper {
    metaint: usize,
    audio_left: usize,
    meta_left: Option<usize>,
    meta: Vec<u8>,
}

impl IcyStripper {
    pub fn new(metaint: usize) -> Self {
        IcyStripper { metaint, audio_left: metaint, meta_left: None, meta: Vec::new() }
    }

    /// Aggiunge a `audio` i byte audio di `data` e restituisce i titoli trovati.
    pub fn feed(&mut self, mut data: &[u8], audio: &mut Vec<u8>) -> Vec<String> {
        let mut titles = Vec::new();
        while !data.is_empty() {
            match self.meta_left {
                None if self.audio_left > 0 => {
                    let take = self.audio_left.min(data.len());
                    audio.extend_from_slice(&data[..take]);
                    self.audio_left -= take;
                    data = &data[take..];
                }
                None => {
                    let len = data[0] as usize * 16;
                    data = &data[1..];
                    if len == 0 {
                        self.audio_left = self.metaint;
                    } else {
                        self.meta.clear();
                        self.meta_left = Some(len);
                    }
                }
                Some(left) => {
                    let take = left.min(data.len());
                    self.meta.extend_from_slice(&data[..take]);
                    data = &data[take..];
                    if take == left {
                        self.meta_left = None;
                        self.audio_left = self.metaint;
                        if let Some(t) = parse_stream_title(&self.meta) {
                            titles.push(t);
                        }
                    } else {
                        self.meta_left = Some(left - take);
                    }
                }
            }
        }
        titles
    }
}

/// Estrae StreamTitle='...'; dai metadati. Accetta UTF-8 e, in mancanza, Latin-1.
pub fn parse_stream_title(block: &[u8]) -> Option<String> {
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

    fn stream(metaint: usize, metas: &[&str]) -> (Vec<u8>, usize) {
        let mut v = Vec::new();
        let mut audio_len = 0;
        for meta in metas {
            v.extend(std::iter::repeat(0xAAu8).take(metaint));
            audio_len += metaint;
            let mut m = meta.as_bytes().to_vec();
            let blocks = m.len().div_ceil(16);
            m.resize(blocks * 16, 0);
            v.push(blocks as u8);
            v.extend_from_slice(&m);
        }
        v.extend(std::iter::repeat(0xBBu8).take(100));
        audio_len += 100;
        (v, audio_len)
    }

    #[test]
    fn strips_metadata_across_chunks() {
        let (data, audio_len) = stream(1000, &["StreamTitle='Artista - Brano';", "", "StreamTitle='Secondo';"]);
        let mut s = IcyStripper::new(1000);
        let mut audio = Vec::new();
        let mut titles = Vec::new();
        for chunk in data.chunks(7) {
            titles.extend(s.feed(chunk, &mut audio));
        }
        assert_eq!(titles, vec!["Artista - Brano", "Secondo"]);
        assert_eq!(audio.len(), audio_len);
        assert!(audio.iter().all(|&b| b == 0xAA || b == 0xBB));
    }

    #[test]
    fn latin1_and_placeholders() {
        assert_eq!(parse_stream_title(b"StreamTitle='Caf\xe9 del Mar';").as_deref(), Some("Café del Mar"));
        assert_eq!(parse_stream_title(b"StreamTitle='';"), None);
        assert_eq!(parse_stream_title(b"StreamTitle=' - ';"), None);
        assert_eq!(parse_stream_title(b"nothing here"), None);
    }
}
