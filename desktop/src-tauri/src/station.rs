//! Modello di una stazione, sempre validato prima di arrivare all'interfaccia.

use crate::safety;
use serde::{Deserialize, Serialize};
use serde_json::Value;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct Station {
    pub uuid: String,
    pub name: String,
    pub stream_url: String,
    #[serde(default)]
    pub favicon_url: Option<String>,
    #[serde(default)]
    pub country_code: String,
    #[serde(default)]
    pub tags: Vec<String>,
    #[serde(default)]
    pub codec: String,
    #[serde(default)]
    pub bitrate: u32,
    #[serde(default)]
    pub hls: bool,
}

impl Station {
    /// Da un oggetto JSON del catalogo Radio Browser. None se i dati non sono sicuri o completi.
    pub fn from_api(v: &Value) -> Option<Station> {
        let s = |k: &str| v.get(k).and_then(Value::as_str).unwrap_or("").trim().to_string();
        let url = {
            let resolved = s("url_resolved");
            if resolved.is_empty() { s("url") } else { resolved }
        };
        let tags = s("tags");
        Station {
            uuid: s("stationuuid"),
            name: s("name"),
            stream_url: url,
            favicon_url: Some(s("favicon")),
            country_code: s("countrycode").to_ascii_uppercase(),
            tags: tags.split(',').map(str::to_string).collect(),
            codec: s("codec"),
            bitrate: v.get("bitrate").and_then(Value::as_u64).unwrap_or(0).min(10_000) as u32,
            hls: v.get("hls").and_then(Value::as_u64) == Some(1),
        }
        .sanitized()
    }

    /// Rivalida tutti i campi: usata anche per i dati che arrivano dall'interfaccia o dal file salvato.
    pub fn sanitized(self) -> Option<Station> {
        if !safety::is_valid_uuid(&self.uuid)
            || !safety::is_allowed_stream_url(&self.stream_url)
            || !safety::is_public_host(&self.stream_url)
        {
            return None;
        }
        let name = safety::clean_text(&self.name, 80);
        if name.is_empty() {
            return None;
        }
        let codec = safety::clean_text(&self.codec, 12).to_ascii_uppercase();
        Some(Station {
            uuid: self.uuid.to_ascii_lowercase(),
            name,
            stream_url: self.stream_url,
            favicon_url: self.favicon_url.filter(|f| safety::is_https_url(f) && safety::is_public_host(f)),
            country_code: if safety::is_country_code(&self.country_code) { self.country_code } else { String::new() },
            tags: self
                .tags
                .iter()
                .map(|t| safety::clean_text(t, 24))
                .filter(|t| !t.is_empty())
                .take(3)
                .collect(),
            codec: if codec == "UNKNOWN" { String::new() } else { codec },
            bitrate: self.bitrate.min(10_000),
            hls: self.hls,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_and_rejects() {
        let ok = serde_json::json!({
            "stationuuid": "9617a958-0601-11e8-ae97-52543be04c81",
            "name": "  Radio\nTest ",
            "url_resolved": "http://stream.example.it/live.mp3",
            "favicon": "http://insecure.example/logo.png",
            "countrycode": "it",
            "tags": "pop,rock,,italian,news",
            "codec": "MP3",
            "bitrate": 128,
            "hls": 0
        });
        let st = Station::from_api(&ok).unwrap();
        assert_eq!(st.name, "Radio Test");
        assert_eq!(st.favicon_url, None);
        assert_eq!(st.country_code, "IT");
        assert_eq!(st.tags, vec!["pop", "rock", "italian"]);

        let bad = serde_json::json!({
            "stationuuid": "9617a958-0601-11e8-ae97-52543be04c81",
            "name": "X",
            "url_resolved": "file:///etc/passwd"
        });
        assert!(Station::from_api(&bad).is_none());

        let lan = serde_json::json!({
            "stationuuid": "9617a958-0601-11e8-ae97-52543be04c81",
            "name": "Router",
            "url_resolved": "http://192.168.1.1/cgi-bin/reboot"
        });
        assert!(Station::from_api(&lan).is_none());
    }
}
