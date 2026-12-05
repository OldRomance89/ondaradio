// Nessuna finestra di console nella build release
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod api;
mod icy;
mod safety;
mod station;
mod storage;

use std::{
    sync::{
        atomic::{AtomicU64, Ordering},
        Arc,
    },
    time::Duration,
};
use tauri::{AppHandle, Emitter, Manager, State, WebviewUrl, WebviewWindowBuilder};

struct IcyState {
    generation: Arc<AtomicU64>,
    client: reqwest::Client,
}

#[derive(Clone, serde::Serialize)]
struct NowPlaying {
    title: String,
    generation: u64,
}

#[tauri::command]
async fn search_stations(
    api: State<'_, api::Api>,
    kind: String,
    value: Option<String>,
) -> Result<Vec<station::Station>, String> {
    let query = api::Query::parse(&kind, value.as_deref())?;
    api.search(query).await
}

#[tauri::command]
async fn register_click(api: State<'_, api::Api>, uuid: String) -> Result<(), String> {
    api.register_click(&uuid).await;
    Ok(())
}

#[tauri::command]
fn load_state(store: State<'_, storage::Store>) -> storage::AppState {
    store.load()
}

#[tauri::command]
fn save_state(store: State<'_, storage::Store>, state: storage::AppState) -> Result<(), String> {
    store.save(state)
}

/// Avvia (url presente) o ferma (url assente) la lettura del titolo in onda.
/// Ogni chiamata invalida la precedente tramite un numero di "generazione".
#[tauri::command]
fn watch_now_playing(app: AppHandle, icy: State<'_, IcyState>, url: Option<String>) -> Result<u64, String> {
    let generation = icy.generation.fetch_add(1, Ordering::SeqCst) + 1;
    if let Some(url) = url {
        if !safety::is_allowed_stream_url(&url) {
            return Err("URL non consentito".into());
        }
        let client = icy.client.clone();
        let current = icy.generation.clone();
        tauri::async_runtime::spawn(async move {
            let mut last: Option<String> = None;
            let mut failures = 0;
            while current.load(Ordering::SeqCst) == generation {
                match icy::fetch_title(&client, &url).await {
                    Ok(icy::IcyResult::Title(title)) => {
                        failures = 0;
                        if last.as_deref() != Some(title.as_str()) {
                            if current.load(Ordering::SeqCst) != generation {
                                break;
                            }
                            let _ = app.emit("now-playing", NowPlaying { title: title.clone(), generation });
                            last = Some(title);
                        }
                    }
                    Ok(icy::IcyResult::Empty) => failures = 0,
                    Ok(icy::IcyResult::Unsupported) => break,
                    Err(_) => {
                        failures += 1;
                        if failures >= 3 {
                            break;
                        }
                    }
                }
                for _ in 0..15 {
                    if current.load(Ordering::SeqCst) != generation {
                        return;
                    }
                    tokio::time::sleep(Duration::from_secs(1)).await;
                }
            }
        });
    }
    Ok(generation)
}

fn main() {
    let api = api::Api::new().expect("impossibile creare il client HTTP");
    let icy_client = icy::client().expect("impossibile creare il client HTTP");

    tauri::Builder::default()
        .manage(api)
        .manage(IcyState { generation: Arc::new(AtomicU64::new(0)), client: icy_client })
        .invoke_handler(tauri::generate_handler![
            search_stations,
            register_click,
            load_state,
            save_state,
            watch_now_playing
        ])
        .setup(|app| {
            let fallback = app
                .path()
                .app_local_data_dir()
                .unwrap_or_else(|_| std::env::temp_dir().join("OndaRadio"));
            let dir = storage::data_dir(fallback);
            app.manage(storage::Store::new(dir.join("onda-radio.json")));

            // Anche i dati della WebView (cache, impostazioni) restano nella cartella portable.
            WebviewWindowBuilder::new(app, "main", WebviewUrl::App("index.html".into()))
                .title("Onda Radio")
                .inner_size(1280.0, 800.0)
                .min_inner_size(960.0, 620.0)
                .theme(Some(tauri::Theme::Dark))
                .data_directory(dir.join("webview"))
                .build()?;
            Ok(())
        })
        .run(tauri::generate_context!())
        .expect("errore durante l'avvio di Onda Radio");
}
