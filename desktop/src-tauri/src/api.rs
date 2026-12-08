//! Client per il catalogo gratuito Radio Browser: solo HTTPS, risposte di dimensione limitata,
//! server ammessi solo *.api.radio-browser.info.

use crate::{safety, station::Station};
use reqwest::{redirect, Client};
use serde_json::Value;
use std::{collections::HashSet, sync::Mutex, time::Duration};
use url::form_urlencoded;

const MAX_RESPONSE_BYTES: usize = 4 * 1024 * 1024;
const MAX_STATIONS: usize = 500;
const FALLBACK_HOSTS: [&str; 3] = [
    "de1.api.radio-browser.info",
    "de2.api.radio-browser.info",
    "fi1.api.radio-browser.info",
];

/// Le sole ricerche che l'interfaccia può chiedere.
pub enum Query {
    Italy,
    Country(String),
    Top,
    Tag(String),
    Name(String),
}

impl Query {
    pub fn parse(kind: &str, value: Option<&str>) -> Result<Query, String> {
        match kind {
            "italy" => Ok(Query::Italy),
            "country" => {
                let code = value.unwrap_or("").trim().to_ascii_uppercase();
                if safety::is_country_code(&code) { Ok(Query::Country(code)) } else { Err("Paese non valido".into()) }
            }
            "top" => Ok(Query::Top),
            "tag" => {
                let tag = value.unwrap_or("").trim().to_lowercase();
                let valid = !tag.is_empty()
                    && tag.len() <= 30
                    && tag.chars().all(|c| c.is_ascii_alphanumeric() || c == ' ' || c == '-');
                if valid { Ok(Query::Tag(tag)) } else { Err("Genere non valido".into()) }
            }
            "name" => {
                let name = safety::clean_text(value.unwrap_or(""), 60);
                if name.chars().count() >= 2 { Ok(Query::Name(name)) } else { Err("Ricerca troppo corta".into()) }
            }
            _ => Err("Richiesta non valida".into()),
        }
    }

    fn to_path(&self) -> String {
        let mut q = form_urlencoded::Serializer::new(String::new());
        let limit = match self {
            Query::Italy => {
                q.append_pair("countrycode", "IT");
                "150"
            }
            Query::Country(code) => {
                q.append_pair("countrycode", code);
                "150"
            }
            Query::Top => "120",
            Query::Tag(t) => {
                q.append_pair("tag", t);
                "120"
            }
            Query::Name(n) => {
                q.append_pair("name", n);
                "120"
            }
        };
        q.append_pair("order", "clickcount")
            .append_pair("reverse", "true")
            .append_pair("hidebroken", "true")
            .append_pair("limit", limit);
        format!("/json/stations/search?{}", q.finish())
    }
}

pub struct Api {
    client: Client,
    hosts: Mutex<Option<Vec<String>>>,
    countries: Mutex<Option<(std::time::Instant, Vec<Country>)>>,
}

/// Paese del catalogo (il nome in italiano lo calcola l'interfaccia dal codice).
#[derive(Debug, Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Country {
    pub code: String,
    pub stations: u32,
}

impl Api {
    pub fn new() -> Result<Api, String> {
        let client = Client::builder()
            .user_agent(concat!("OndaRadio/", env!("CARGO_PKG_VERSION"), " (desktop)"))
            .https_only(true)
            .connect_timeout(Duration::from_secs(8))
            .timeout(Duration::from_secs(20))
            .redirect(redirect::Policy::limited(5))
            .build()
            .map_err(|e| e.to_string())?;
        Ok(Api { client, hosts: Mutex::new(None), countries: Mutex::new(None) })
    }

    pub async fn search(&self, query: Query) -> Result<Vec<Station>, String> {
        let body = self.request_with_fallback(&query.to_path(), MAX_RESPONSE_BYTES).await?;
        let json: Value = serde_json::from_slice(&body).map_err(|_| "Risposta del catalogo non valida".to_string())?;
        let arr = json.as_array().ok_or("Risposta del catalogo non valida")?;
        let mut seen = HashSet::new();
        let mut out = Vec::new();
        for item in arr.iter().take(MAX_STATIONS) {
            if let Some(st) = Station::from_api(item) {
                // Il catalogo ha molti doppioni con lo stesso nome: si tiene il più ascoltato.
                if seen.insert(st.name.to_lowercase()) {
                    out.push(st);
                }
            }
        }
        Ok(out)
    }

    /// Paesi con almeno 5 stazioni funzionanti, dal più ricco. Al massimo un download al giorno.
    pub async fn countries(&self) -> Result<Vec<Country>, String> {
        if let Some((time, list)) = self.countries.lock().ok().and_then(|c| c.clone()) {
            if time.elapsed() < Duration::from_secs(24 * 3600) {
                return Ok(list);
            }
        }
        let body = self
            .request_with_fallback("/json/countries?order=stationcount&reverse=true&hidebroken=true", 512 * 1024)
            .await?;
        let json: Value = serde_json::from_slice(&body).map_err(|_| "Risposta del catalogo non valida".to_string())?;
        let list = parse_countries(&json);
        if let Ok(mut c) = self.countries.lock() {
            *c = Some((std::time::Instant::now(), list.clone()));
        }
        Ok(list)
    }

    /// Risparmio dati: la stessa radio (stesso nome e paese) a qualità più bassa, se esiste.
    pub async fn lighter_variant(&self, station: &Station, max_kbps: u32) -> Option<Station> {
        // Query costruita prima dell'await: il Serializer non è Send
        let query = {
            let mut q = form_urlencoded::Serializer::new(String::new());
            q.append_pair("name", &station.name).append_pair("nameExact", "true");
            if !station.country_code.is_empty() {
                q.append_pair("countrycode", &station.country_code);
            }
            q.append_pair("order", "bitrate")
                .append_pair("reverse", "false")
                .append_pair("hidebroken", "true")
                .append_pair("limit", "40");
            q.finish()
        };
        let body = self
            .request_with_fallback(&format!("/json/stations/search?{query}"), MAX_RESPONSE_BYTES)
            .await
            .ok()?;
        let json: Value = serde_json::from_slice(&body).ok()?;
        json.as_array()?
            .iter()
            .filter_map(Station::from_api)
            .filter(|s| s.uuid != station.uuid && (24..=max_kbps).contains(&s.bitrate))
            .filter(|s| station.bitrate == 0 || s.bitrate < station.bitrate)
            .max_by_key(|s| s.bitrate)
    }

    /// Segnala l'ascolto al catalogo, come chiedono le regole d'uso dell'API. Errori ignorati.
    pub async fn register_click(&self, uuid: &str) {
        if safety::is_valid_uuid(uuid) {
            let _ = self.request_with_fallback(&format!("/json/url/{uuid}"), 64 * 1024).await;
        }
    }

    async fn request_with_fallback(&self, path: &str, max: usize) -> Result<Vec<u8>, String> {
        for host in self.server_list().await {
            if let Ok(body) = get_limited(&self.client, &format!("https://{host}{path}"), max).await {
                return Ok(body);
            }
        }
        Err("Catalogo delle radio non raggiungibile".into())
    }

    async fn server_list(&self) -> Vec<String> {
        if let Some(list) = self.hosts.lock().ok().and_then(|h| h.clone()) {
            return list;
        }
        let mut discovered: Vec<String> = Vec::new();
        if let Ok(body) = get_limited(&self.client, "https://all.api.radio-browser.info/json/servers", 64 * 1024).await {
            if let Ok(Value::Array(items)) = serde_json::from_slice::<Value>(&body) {
                for item in items {
                    if let Some(name) = item.get("name").and_then(Value::as_str) {
                        let name = name.to_ascii_lowercase();
                        if is_allowed_host(&name) && !discovered.contains(&name) {
                            discovered.push(name);
                        }
                    }
                }
            }
        }
        // Distribuisce il carico partendo da un server diverso a ogni avvio.
        if !discovered.is_empty() {
            let shift = (std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)
                .map(|d| d.subsec_nanos())
                .unwrap_or(0) as usize)
                % discovered.len();
            discovered.rotate_left(shift);
        }
        let mut list = discovered.clone();
        for h in FALLBACK_HOSTS {
            if !list.iter().any(|x| x == h) {
                list.push(h.to_string());
            }
        }
        list.truncate(5);
        if !discovered.is_empty() {
            if let Ok(mut h) = self.hosts.lock() {
                *h = Some(list.clone());
            }
        }
        list
    }
}

fn parse_countries(json: &Value) -> Vec<Country> {
    let mut seen = HashSet::new();
    let mut out: Vec<Country> = json
        .as_array()
        .map(|a| a.as_slice())
        .unwrap_or(&[])
        .iter()
        .take(400)
        .filter_map(|c| {
            let code = c.get("iso_3166_1")?.as_str()?.trim().to_ascii_uppercase();
            let stations = c.get("stationcount")?.as_u64()?.min(1_000_000) as u32;
            (safety::is_country_code(&code) && stations >= 5).then_some(Country { code, stations })
        })
        .filter(|c| seen.insert(c.code.clone()))
        .collect();
    out.sort_by(|a, b| b.stations.cmp(&a.stations));
    out
}

fn is_allowed_host(name: &str) -> bool {
    match name.strip_suffix(".api.radio-browser.info") {
        Some(prefix) => {
            !prefix.is_empty()
                && prefix.len() <= 30
                && prefix.chars().all(|c| c.is_ascii_lowercase() || c.is_ascii_digit() || c == '-')
        }
        None => false,
    }
}

/// GET con limite di dimensione: si ferma appena la risposta supera `max` byte.
async fn get_limited(client: &Client, url: &str, max: usize) -> Result<Vec<u8>, String> {
    let mut resp = client
        .get(url)
        .header("Accept", "application/json")
        .send()
        .await
        .map_err(|e| e.to_string())?;
    if !resp.status().is_success() {
        return Err(format!("HTTP {}", resp.status().as_u16()));
    }
    if resp.url().scheme() != "https" {
        return Err("Redirect non sicuro".into());
    }
    if resp.content_length().map_or(false, |l| l as usize > max) {
        return Err("Risposta troppo grande".into());
    }
    let mut out = Vec::new();
    while let Some(chunk) = resp.chunk().await.map_err(|e| e.to_string())? {
        if out.len() + chunk.len() > max {
            return Err("Risposta troppo grande".into());
        }
        out.extend_from_slice(&chunk);
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hosts() {
        assert!(is_allowed_host("de1.api.radio-browser.info"));
        assert!(!is_allowed_host("evil.com"));
        assert!(!is_allowed_host("x.api.radio-browser.info.evil.com"));
        assert!(!is_allowed_host(".api.radio-browser.info"));
    }

    #[test]
    fn countries_parsing() {
        let json = serde_json::json!([
            {"name": "Italy", "iso_3166_1": "IT", "stationcount": 1500},
            {"name": "Germany", "iso_3166_1": "DE", "stationcount": 4000},
            {"name": "Tiny", "iso_3166_1": "TT", "stationcount": 2},
            {"name": "Bad", "iso_3166_1": "<script>", "stationcount": 99},
            {"name": "Dup", "iso_3166_1": "it", "stationcount": 10}
        ]);
        let list = parse_countries(&json);
        let codes: Vec<&str> = list.iter().map(|c| c.code.as_str()).collect();
        assert_eq!(codes, vec!["DE", "IT"]);
        assert!(Query::parse("country", Some("de")).is_ok());
        assert!(Query::parse("country", Some("DEU")).is_err());
    }

    #[test]
    fn queries() {
        assert!(Query::parse("tag", Some("bossa")).is_ok());
        assert!(Query::parse("tag", Some("<script>")).is_err());
        assert!(Query::parse("name", Some("a")).is_err());
        assert!(Query::parse("rm -rf", None).is_err());
        let p = Query::parse("name", Some("Radio 105 & co")).unwrap().to_path();
        assert!(p.contains("name=Radio+105+%26+co"));
        assert!(p.contains("hidebroken=true"));
    }
}
