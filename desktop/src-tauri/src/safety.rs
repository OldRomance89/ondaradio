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

/// Vero se l'URL punta a un host pubblico. Blocca indirizzi della rete locale, loopback,
/// link-local e nomi come `localhost` o `*.local`: il catalogo è compilato da chiunque e non
/// deve poter far contattare all'app il router o altri dispositivi di casa.
/// (Non protegge da un nome DNS pubblico che risolve verso un IP privato.)
pub fn is_public_host(raw: &str) -> bool {
    let Ok(u) = Url::parse(raw) else { return false };
    match u.host() {
        Some(url::Host::Ipv4(ip)) => {
            !(ip.is_private()
                || ip.is_loopback()
                || ip.is_link_local()
                || ip.is_unspecified()
                || ip.is_broadcast()
                || ip.is_multicast()
                || ip.octets()[0] == 0
                || (ip.octets()[0] == 100 && (ip.octets()[1] & 0xC0) == 64)) // 100.64.0.0/10 (CGNAT)
        }
        Some(url::Host::Ipv6(ip)) => {
            let seg = ip.segments();
            let mapped_v4 = ip.to_ipv4_mapped();
            !(ip.is_loopback()
                || ip.is_unspecified()
                || ip.is_multicast()
                || (seg[0] & 0xfe00) == 0xfc00 // unique local fc00::/7
                || (seg[0] & 0xffc0) == 0xfe80 // link-local fe80::/10
                || mapped_v4.map_or(false, |v4| v4.is_private() || v4.is_loopback() || v4.is_link_local()))
        }
        Some(url::Host::Domain(d)) => {
            let d = d.trim_end_matches('.').to_ascii_lowercase();
            !(d == "localhost"
                || [".localhost", ".local", ".lan", ".home", ".internal", ".home.arpa", ".corp", ".intranet"]
                    .iter()
                    .any(|suffix| d.ends_with(suffix))
                || !d.contains('.'))
        }
        None => false,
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
    fn public_hosts() {
        assert!(is_public_host("http://stream.example.it/live"));
        assert!(is_public_host("https://8.8.8.8/x"));
        assert!(!is_public_host("http://192.168.1.1/reboot"));
        assert!(!is_public_host("http://10.0.0.5:8000/"));
        assert!(!is_public_host("http://127.0.0.1:631/"));
        assert!(!is_public_host("http://169.254.169.254/latest"));
        assert!(!is_public_host("http://[::1]/"));
        assert!(!is_public_host("http://[fd00::1]/"));
        assert!(!is_public_host("http://[::ffff:192.168.0.1]/"));
        assert!(!is_public_host("http://localhost:8080/"));
        assert!(!is_public_host("http://nas.local/"));
        assert!(!is_public_host("http://router/"));
        assert!(!is_public_host("http://100.64.1.1/"));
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
