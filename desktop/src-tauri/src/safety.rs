//! Controlli su tutto ciò che arriva dall'esterno (catalogo, stream, interfaccia).

use url::Url;

const MAX_URL_LENGTH: usize = 2048;

/// Stream audio: solo http/https, host presente, niente credenziali nell'URL.
pub fn is_allowed_stream_url(raw: &str) -> bool {
    check_url(raw, &["http", "https"])
}

/// Catalogo e loghi: solo https.
pub fn is_https_url(raw: &str) -> bool {
    check_url(raw, &["https"])
}

fn check_url(raw: &str, schemes: &[&str]) -> bool {
    if raw.is_empty() || raw.len() > MAX_URL_LENGTH {
        return false;
    }
    match Url::parse(raw) {
        Ok(u) => {
            schemes.contains(&u.scheme())
                && u.host_str().map_or(false, |h| !h.is_empty())
                && u.username().is_empty()
                && u.password().is_none()
        }
        Err(_) => false,
    }
}

/// UUID nel formato 8-4-4-4-12 esadecimale.
pub fn is_valid_uuid(value: &str) -> bool {
    let parts: Vec<&str> = value.split('-').collect();
    let lens = [8, 4, 4, 4, 12];
    parts.len() == 5
        && parts
            .iter()
            .zip(lens.iter())
            .all(|(p, &l)| p.len() == l && p.chars().all(|c| c.is_ascii_hexdigit()))
}

/// Codice paese ISO a due lettere maiuscole.
pub fn is_country_code(value: &str) -> bool {
    value.len() == 2 && value.chars().all(|c| c.is_ascii_uppercase())
}

/// Toglie i caratteri di controllo, comprime gli spazi e limita la lunghezza (in caratteri).
pub fn clean_text(raw: &str, max: usize) -> String {
    let mut out = String::with_capacity(raw.len().min(max + 8));
    let mut last_space = false;
    let mut count = 0usize;
    for ch in raw.chars() {
        let c = if ch.is_control() || ch.is_whitespace() { ' ' } else { ch };
        if c == ' ' {
            if last_space {
                continue;
            }
            last_space = true;
        } else {
            last_space = false;
        }
        out.push(c);
        count += 1;
        if count > max + 8 {
            break;
        }
    }
    let trimmed = out.trim();
    if trimmed.chars().count() <= max {
        trimmed.to_string()
    } else {
        let cut: String = trimmed.chars().take(max.saturating_sub(1)).collect();
        format!("{}…", cut.trim_end())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn urls() {
        assert!(is_allowed_stream_url("http://icecast.example.it:8000/stream.mp3"));
        assert!(is_allowed_stream_url("https://radio.example.com/live"));
        assert!(!is_allowed_stream_url("file:///C:/Windows/win.ini"));
        assert!(!is_allowed_stream_url("javascript:alert(1)"));
        assert!(!is_allowed_stream_url("http://user:pw@host/stream"));
        assert!(!is_allowed_stream_url("http://"));
        assert!(!is_allowed_stream_url("not a url"));
        assert!(!is_https_url("http://x.com/a.png"));
        assert!(is_https_url("https://x.com/a.png"));
    }

    #[test]
    fn uuid_and_country() {
        assert!(is_valid_uuid("9617a958-0601-11e8-ae97-52543be04c81"));
        assert!(!is_valid_uuid("../../etc/passwd"));
        assert!(is_country_code("IT"));
        assert!(!is_country_code("it"));
    }

    #[test]
    fn text() {
        assert_eq!(clean_text("Radio\u{0}  \n Deejay\t", 80), "Radio Deejay");
        let long = clean_text(&"A".repeat(200), 20);
        assert_eq!(long.chars().count(), 20);
        assert!(long.ends_with('…'));
    }
}
