//! Preferiti, ultima stazione e volume in un file JSON nella cartella dati portable.

use crate::station::Station;
use serde::{Deserialize, Serialize};
use std::{
    fs,
    path::{Path, PathBuf},
    sync::Mutex,
};

const MAX_FILE_BYTES: u64 = 2 * 1024 * 1024;
const MAX_FAVORITES: usize = 300;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AppState {
    #[serde(default)]
    pub favorites: Vec<Station>,
    #[serde(default)]
    pub last_station: Option<Station>,
    #[serde(default = "default_volume")]
    pub volume: f64,
    /// Volume uniforme tra le stazioni
    #[serde(default = "default_true")]
    pub normalize: bool,
    /// Risparmio dati: stream a qualità ridotta (max 64 kbps) quando disponibili
    #[serde(default)]
    pub data_saver: bool,
    /// Paese scelto nella sezione Paesi (codice ISO)
    #[serde(default = "default_country")]
    pub country: String,
    /// Ultimo controllo aggiornamenti (secondi Unix)
    #[serde(default)]
    pub last_update_check: u64,
}

fn default_country() -> String {
    "IT".into()
}

fn default_true() -> bool {
    true
}

fn default_volume() -> f64 {
    0.8
}

impl Default for AppState {
    fn default() -> Self {
        AppState {
            favorites: Vec::new(),
            last_station: None,
            volume: default_volume(),
            normalize: true,
            data_saver: false,
            country: default_country(),
            last_update_check: 0,
        }
    }
}

impl AppState {
    /// Rivalida tutto: i dati arrivano dall'interfaccia o da un file che qualcuno potrebbe aver modificato.
    fn sanitized(self) -> AppState {
        let mut seen = std::collections::HashSet::new();
        let favorites = self
            .favorites
            .into_iter()
            .filter_map(Station::sanitized)
            .filter(|s| seen.insert(s.uuid.clone()))
            .take(MAX_FAVORITES)
            .collect();
        let volume = if self.volume.is_finite() { self.volume.clamp(0.0, 1.0) } else { default_volume() };
        AppState {
            favorites,
            last_station: self.last_station.and_then(Station::sanitized),
            volume,
            normalize: self.normalize,
            data_saver: self.data_saver,
            country: if crate::safety::is_country_code(&self.country) { self.country } else { default_country() },
            last_update_check: self.last_update_check,
        }
    }
}

pub struct Store {
    file: PathBuf,
    lock: Mutex<()>,
}

impl Store {
    pub fn new(file: PathBuf) -> Store {
        Store { file, lock: Mutex::new(()) }
    }

    pub fn load(&self) -> AppState {
        let _guard = self.lock.lock();
        let too_big = fs::metadata(&self.file).map_or(true, |m| m.len() > MAX_FILE_BYTES);
        if too_big {
            return AppState::default();
        }
        fs::read(&self.file)
            .ok()
            .and_then(|b| serde_json::from_slice::<AppState>(&b).ok())
            .map(AppState::sanitized)
            .unwrap_or_default()
    }

    pub fn save(&self, state: AppState) -> Result<(), String> {
        let _guard = self.lock.lock();
        let data = serde_json::to_vec_pretty(&state.sanitized()).map_err(|e| e.to_string())?;
        // Scrittura atomica: prima un file temporaneo, poi la sostituzione
        let tmp = self.file.with_extension("json.tmp");
        fs::write(&tmp, &data).map_err(|e| e.to_string())?;
        fs::rename(&tmp, &self.file).map_err(|e| e.to_string())
    }
}

/// Cartella dati portable: `OndaRadio-data` accanto all'exe. Se lì non si può scrivere
/// (es. exe in Programmi o su chiavetta protetta) si usa la cartella di fallback.
pub fn data_dir(fallback: PathBuf) -> PathBuf {
    if let Some(dir) = std::env::current_exe().ok().and_then(|p| p.parent().map(Path::to_path_buf)) {
        let candidate = dir.join("OndaRadio-data");
        if is_writable(&candidate) {
            return candidate;
        }
    }
    let _ = fs::create_dir_all(&fallback);
    fallback
}

fn is_writable(dir: &Path) -> bool {
    if fs::create_dir_all(dir).is_err() {
        return false;
    }
    let probe = dir.join(".write-test");
    let ok = fs::write(&probe, b"ok").is_ok();
    let _ = fs::remove_file(&probe);
    ok
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn roundtrip_and_sanitize() {
        let dir = std::env::temp_dir().join(format!("onda-test-{}", std::process::id()));
        fs::create_dir_all(&dir).unwrap();
        let store = Store::new(dir.join("state.json"));
        let good = Station {
            uuid: "9617a958-0601-11e8-ae97-52543be04c81".into(),
            name: "Radio".into(),
            stream_url: "http://a.example/s".into(),
            favicon_url: None,
            country_code: "IT".into(),
            tags: vec![],
            codec: "MP3".into(),
            bitrate: 128,
            hls: false,
        };
        let mut bad = good.clone();
        bad.stream_url = "file:///x".into();
        store
            .save(AppState {
                favorites: vec![good.clone(), bad, good.clone()],
                volume: 7.0,
                ..AppState::default()
            })
            .unwrap();
        let loaded = store.load();
        assert_eq!(loaded.favorites, vec![good]);
        assert_eq!(loaded.volume, 1.0);
        fs::write(dir.join("state.json"), b"{not json").unwrap();
        assert!(store.load().favorites.is_empty());
        fs::remove_dir_all(&dir).ok();
    }
}
