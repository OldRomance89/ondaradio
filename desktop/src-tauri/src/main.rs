// Nessuna finestra di console nella build release
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

mod api;
mod icy;
mod proxy;
mod safety;
mod station;
mod storage;
mod update;

use std::sync::{Arc, Mutex};
use tauri::{AppHandle, Emitter, Manager, State, WebviewUrl, WebviewWindowBuilder};

#[derive(Clone, serde::Serialize)]
struct NowPlaying {
    title: String,
    generation: u64,
}

#[derive(serde::Serialize)]
struct StreamInfo {
    url: String,
    id: u64,
}

struct UpdateState {
    client: reqwest::Client,
    available: Mutex<Option<update::Release>>,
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

/// Paesi del catalogo (codice + numero di stazioni).
#[tauri::command]
async fn list_countries(api: State<'_, api::Api>) -> Result<Vec<api::Country>, String> {
    api.countries().await
}

#[tauri::command]
async fn register_click(api: State<'_, api::Api>, uuid: String) -> Result<(), String> {
    api.register_click(&uuid).await;
    Ok(())
}

/// Risparmio dati: versione più leggera della stessa radio (max 64 kbps), se esiste.
#[tauri::command]
async fn lighter_variant(api: State<'_, api::Api>, station: station::Station) -> Result<Option<station::Station>, String> {
    let Some(station) = station.sanitized() else { return Ok(None) };
    Ok(api.lighter_variant(&station, 64).await)
}

#[tauri::command]
fn load_state(store: State<'_, storage::Store>) -> storage::AppState {
    store.load()
}

#[tauri::command]
fn save_state(store: State<'_, storage::Store>, state: storage::AppState) -> Result<(), String> {
    store.save(state)
}

/// Apre lo stream tramite il proxy locale (volume uniforme + titolo dalla stessa connessione).
#[tauri::command]
fn open_stream(proxy: State<'_, Arc<proxy::Proxy>>, url: String) -> Result<StreamInfo, String> {
    let (url, id) = proxy.open(&url)?;
    Ok(StreamInfo { url, id })
}

#[tauri::command]
fn close_stream(proxy: State<'_, Arc<proxy::Proxy>>) {
    proxy.close();
}

/// true se lo stream è stato rifiutato perché rimandava alla rete locale (niente ripiego diretto).
#[tauri::command]
fn stream_blocked(proxy: State<'_, Arc<proxy::Proxy>>, id: u64) -> bool {
    proxy.is_blocked(id)
}

#[tauri::command]
fn app_version(app: AppHandle) -> String {
    app.package_info().version.to_string()
}

/// Controlla se su GitHub c'è una versione più recente (firmata).
#[tauri::command]
async fn check_update(app: AppHandle, updates: State<'_, UpdateState>) -> Result<Option<update::Release>, String> {
    // Su Linux gli aggiornamenti arrivano con il pacchetto .deb: la release firmata è un exe Windows
    if cfg!(target_os = "linux") {
        return Ok(None);
    }
    let current = app.package_info().version.to_string();
    let release = update::check(&updates.client, &current).await?;
    if let Ok(mut slot) = updates.available.lock() {
        *slot = release.clone();
    }
    Ok(release)
}

/// Scarica, verifica la firma, sostituisce l'exe e riavvia l'app.
#[tauri::command]
async fn install_update(app: AppHandle, updates: State<'_, UpdateState>) -> Result<(), String> {
    if cfg!(target_os = "linux") {
        return Err("Su Linux installa il nuovo pacchetto .deb".into());
    }
    let release = updates
        .available
        .lock()
        .ok()
        .and_then(|r| r.clone())
        .ok_or("Nessun aggiornamento disponibile")?;
    let exe = update::install(&updates.client, &release).await?;
    std::process::Command::new(exe).spawn().map_err(|e| e.to_string())?;
    app.exit(0);
    Ok(())
}

fn main() {
    if cfg!(windows) {
        update::cleanup_leftovers();
    }
    let api = api::Api::new().expect("impossibile creare il client HTTP");
    let update_client = update::client().expect("impossibile creare il client HTTP");

    tauri::Builder::default()
        .manage(api)
        .manage(UpdateState { client: update_client, available: Mutex::new(None) })
        .invoke_handler(tauri::generate_handler![
            search_stations,
            register_click,
            list_countries,
            lighter_variant,
            load_state,
            save_state,
            open_stream,
            close_stream,
            stream_blocked,
            app_version,
            check_update,
            install_update
        ])
        .setup(|app| {
            let fallback = app
                .path()
                .app_local_data_dir()
                .unwrap_or_else(|_| std::env::temp_dir().join("OndaRadio"));
            let dir = if cfg!(target_os = "linux") {
                std::fs::create_dir_all(&fallback)?;
                fallback
            } else {
                storage::data_dir(fallback)
            };
            app.manage(storage::Store::new(dir.join("onda-radio.json")));

            // Proxy audio locale: i titoli dei brani arrivano all'interfaccia come eventi
            let handle = app.handle().clone();
            let on_title: proxy::TitleCallback = Arc::new(move |title, generation| {
                let _ = handle.emit("now-playing", NowPlaying { title, generation });
            });
            let proxy = tauri::async_runtime::block_on(proxy::Proxy::start(on_title))?;
            app.manage(proxy);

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
