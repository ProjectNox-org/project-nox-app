mod bridge;
mod cache;
mod components;
mod cred_bundle;
mod db;
mod dns_resolver;
mod downloads;
mod integrations;
mod local_source;
mod mpv_ffi;
mod ocr_service;
mod player;
mod profile;
mod reader_http;
mod repo;
mod sandbox;
mod schicksal_auth;
mod single_instance;
mod startup_guard;
mod storage;
mod sync_service;
mod tachibk;
mod telegram;
mod telegram_cloud;
mod trackers;
mod translation;
mod translation_queue;
mod tts_engine;
mod updater;
mod webview;
mod webview_rpc;
#[cfg(target_os = "windows")]
mod win_appcontainer;

use crate::bridge::BridgeManager;
use crate::cache::{CachedBlob, GlobalCacheManager};
use crate::db::{infer_extension_media_type, is_extension_update_available, AppDb, ChapterProgressDto, ExtensionRepoMeta, ExternalRepoDto, ExternalRepoPluginDto, HistoryEntryDto, InstalledExtension, InstalledExternalPluginDto, LibraryItemDto, TrackerAccountDto, WorkTrackerDto};
use crate::downloads::{DownloadEventPayload, DownloadManager, EnqueueDownloadRequest};
use crate::integrations::{
    delete_local_secret, load_local_secret, save_local_secret, validate_backup_archive,
    DiscordIpcManager, DiscordIpcStatusSnapshot, DiscordPresencePayload, SanitizedDiscordActivity,
};
use crate::local_source::{
    list_archive_entries_safe, sanitize_novel_html,
    scan_unified_local_folder, LocalItem,
};
use crate::mpv_ffi::{EmbeddedMpvController, EmbeddedPlayerStatus};
use crate::ocr_service::{DesktopOcrService, OcrProbeDto};
use crate::player::{detect_player_capabilities, launch_mpv, PlayRequest, PlayerCapabilities};
use crate::repo::{download_apk_to_file, fetch_catalog_for_media, fetch_icon_data_url_cached, RepoCatalog, RepoExtension, RepoSource};
use crate::sandbox::{build_convert_command, resolve_resources};
use crate::single_instance::SingleInstanceGuard;
use crate::sync_service::{DesktopSyncService, NoxSyncOverviewDto};
use crate::translation::{
    list_validated_providers, LanguageDetectionVerdict,
    TranslationProviderInfo,
};
use crate::updater::{
    current_target_key, evaluate_manifest, UpdateCheckResult, UpdateManifest,
};
use nox_core_external::{
    canonicalize_stremio_url, compute_external_source_id, execute_nuvio_catalog,
    execute_nuvio_js_sandboxed, execute_nuvio_meta, execute_nuvio_plugin, execute_nuvio_search,
    fetch_and_detect_repo, fetch_cloudstream_repo_plugins, fetch_nuvio_repo_plugins,
    fetch_stremio_catalog_filtered, fetch_stremio_meta, fetch_stremio_streams,
    fetch_stremio_subtitles, is_resource_supported, normalize_sha256_hex, parse_stremio_manifest,
    validate_cs3_archive, validate_nuvio_js_source, ExternalRepoFormat, ExternalRepoPluginEntry,
};
use nox_core_sync::DiscoveryPeer;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::path::PathBuf;
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
#[cfg(target_os = "windows")]
use tauri::Manager;
use tauri::{Emitter, RunEvent, State};

const DEFAULT_UPDATE_MANIFEST_URL: &str =
    "https://github.com/ProjectNox-org/project-nox-app/releases/latest/download/latest.json";

struct AppState {
    db: AppDb,
    cache: Arc<GlobalCacheManager>,
    bridge: Arc<BridgeManager>,
    reader_http: reader_http::ReaderHttpServer,
    sync: Arc<DesktopSyncService>,
    mpv: Arc<EmbeddedMpvController>,
    ocr: Arc<DesktopOcrService>,
    tr_queue: Arc<translation_queue::TranslationQueueService>,
    tdlib: Arc<telegram::TdlibClient>,
    tg_cloud_rt: Arc<telegram_cloud::TelegramCloudRuntime>,
    torrent: Arc<nox_core_torrent::TorrentSessionManager>,
    downloads: Arc<DownloadManager>,
    http_client: reqwest::Client,
    component_cancels: Arc<std::sync::Mutex<std::collections::HashMap<String, Arc<AtomicBool>>>>,
    in_flight_downloads: Arc<tokio::sync::Mutex<std::collections::HashSet<String>>>,
    bridge_only_cover_sources: Arc<std::sync::Mutex<std::collections::HashSet<String>>>,
    meta_in_flight: Arc<tokio::sync::Mutex<std::collections::HashMap<String, Arc<tokio::sync::Notify>>>>,
    pkg_locks: Arc<tokio::sync::Mutex<std::collections::HashMap<String, Arc<tokio::sync::Mutex<()>>>>>,
    update_cancel: Arc<AtomicBool>,
    ext_batch_cancel: Arc<AtomicBool>,
    discord_oauth_cancel: Arc<AtomicBool>,
    discord_ipc: Arc<DiscordIpcManager>,
    pending_open_files: Arc<std::sync::Mutex<Vec<String>>>,
    data_root: PathBuf,
    _instance_guard: Option<SingleInstanceGuard>,
}

fn media_proto_url(scheme: &str, key: &str) -> String {
    #[cfg(target_os = "windows")]
    {
        format!("http://{scheme}.localhost/{key}")
    }
    #[cfg(not(target_os = "windows"))]
    {
        format!("{scheme}://localhost/{key}")
    }
}

fn extract_proto_key(uri: &tauri::http::Uri) -> String {
    let path = uri.path().trim_start_matches('/').trim();
    if !path.is_empty() && path != "localhost" {
        let seg = path.split('/').next().unwrap_or(path);
        return seg.split('?').next().unwrap_or(seg).to_string();
    }
    if let Some(host) = uri.host() {
        if host != "localhost" && !host.ends_with(".localhost") {
            return host.to_string();
        }
    }
    String::new()
}

fn is_incognito_setting_on(db: &AppDb) -> bool {
    db.get_setting("ui.incognitoMode")
        .ok()
        .flatten()
        .map(|raw| raw.trim().eq_ignore_ascii_case("true"))
        .unwrap_or(false)
}

fn extract_cover_hash(raw: &str) -> Option<&str> {
    let t = raw.trim();
    for prefix in [
        "noxcover://localhost/",
        "noxthumb://localhost/",
        "http://noxcover.localhost/",
        "http://noxthumb.localhost/",
        "noxcover://",
        "noxthumb://",
    ] {
        if let Some(rest) = t.strip_prefix(prefix) {
            let k = rest
                .split(['/', '?', '#'])
                .next()
                .unwrap_or(rest)
                .trim();
            if !k.is_empty() && k.bytes().all(|b| b.is_ascii_hexdigit()) {
                return Some(k);
            }
        }
    }
    None
}

fn normalize_cover_for_db(raw: Option<String>, cache: &GlobalCacheManager) -> Option<String> {
    let c = raw?.trim().to_string();
    if c.is_empty() {
        return None;
    }
    if c.starts_with("data:") {
        return cache.offload_data_uri_cover(&c);
    }
    if let Some(key) = extract_cover_hash(&c) {
        return Some(format!("noxcover://{key}"));
    }
    Some(c)
}

fn hydrate_cover_for_ui(raw: Option<String>, prefer_thumb: bool) -> Option<String> {
    let c = raw?.trim().to_string();
    if c.is_empty() {
        return None;
    }
    if let Some(key) = extract_cover_hash(&c) {
        return Some(media_proto_url(if prefer_thumb { "noxthumb" } else { "noxcover" }, key));
    }
    Some(c)
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct BridgeStatusDto {
    sandbox_available: bool,
    sandbox_detail: String,
    active_workers: Vec<crate::bridge::WorkerInfo>,
    jre_path: String,
    bridge_jar_path: String,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ConvertedMeta {
    package_name: String,
    version_code: i64,
    version_name: String,
    extension_class: String,
    apk_sha256: String,
    #[serde(default)]
    nsfw: i32,
    #[serde(default)]
    content_warning: i32,
    #[serde(default)]
    icon_path: Option<String>,
    #[serde(default)]
    bridge_sha256: String,
    #[serde(default)]
    converter_version: i64,
    #[serde(default)]
    signing_cert_sha256: String,
    #[serde(default)]
    is_debuggable: bool,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct PageInput {
    index: i32,
    url: String,
    #[serde(default)]
    image_url: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct PageImageDto {
    mime: String,
    size: u64,
    image_url: String,
    data_base64: String,
}

fn trust_origin_for(repo_url: &str, pkg_name: &str) -> String {
    let host = url::Url::parse(repo_url)
        .ok()
        .and_then(|u| u.host_str().map(|h| h.to_string()))
        .unwrap_or_else(|| "local".into());
    format!("{host}:{pkg_name}")
}

async fn acquire_pkg_lock(state: &AppState, pkg_name: &str) -> tokio::sync::OwnedMutexGuard<()> {
    let lock = {
        let mut map = state.pkg_locks.lock().await;
        map.entry(pkg_name.to_string())
            .or_insert_with(|| Arc::new(tokio::sync::Mutex::new(())))
            .clone()
    };
    lock.lock_owned().await
}

async fn remove_file_retry(path: &std::path::Path) {
    for attempt in 0..5 {
        if !path.exists() {
            return;
        }
        if std::fs::remove_file(path).is_ok() {
            return;
        }
        if attempt < 4 {
            tokio::time::sleep(std::time::Duration::from_millis(80 * (attempt + 1))).await;
        }
    }
}

fn is_empty_catalog_payload(val: &Value) -> bool {
    if let Some(arr) = val.get("mangas").and_then(|v| v.as_array()) {
        return arr.is_empty();
    }
    if let Some(arr) = val.get("animes").and_then(|v| v.as_array()) {
        return arr.is_empty();
    }
    if let Some(arr) = val.get("novels").and_then(|v| v.as_array()) {
        return arr.is_empty();
    }
    false
}

#[tauri::command]
async fn add_or_fetch_repo(
    state: State<'_, AppState>,
    url: String,
    media_type: Option<String>,
) -> Result<RepoCatalog, String> {
    let mt = media_type.unwrap_or_else(|| "manga".to_string());
    let timeout = std::env::var("NOX_HTTP_TIMEOUT_SEC")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(25);
    let catalog = fetch_catalog_for_media(&url, &mt, timeout).await?;
    let resolved_mt = if catalog.media_type.trim().is_empty() {
        mt
    } else {
        catalog.media_type.clone()
    };
    state.db.upsert_repo_full(
        &catalog.repo_url,
        &catalog.name,
        &catalog.format,
        &catalog.signing_key,
        &resolved_mt,
        catalog.extension_count,
    )?;
    if let Ok(json_str) = serde_json::to_string(&catalog) {
        state.cache.record_category_event("repo_catalogs", false, true, json_str.len() as u64);
        let _ = state
            .db
            .save_repo_catalog_cache(&catalog.repo_url, &resolved_mt, &json_str);
    }
    Ok(catalog)
}

#[tauri::command]
fn list_extension_repos(
    state: State<'_, AppState>,
    media_type: Option<String>,
) -> Result<Vec<ExtensionRepoMeta>, String> {
    state.db.list_repos(media_type.as_deref())
}

#[tauri::command]
fn remove_extension_repo(state: State<'_, AppState>, url: String) -> Result<(), String> {
    state.db.remove_repo(&url)
}

#[tauri::command]
fn toggle_extension_repo(state: State<'_, AppState>, url: String, enabled: bool) -> Result<(), String> {
    state.db.toggle_repo(&url, enabled)
}

#[tauri::command]
async fn edit_extension_repo(
    state: State<'_, AppState>,
    old_url: String,
    new_url: String,
    custom_name: Option<String>,
    media_type: Option<String>,
) -> Result<ExtensionRepoMeta, String> {
    let trimmed_old = old_url.trim().to_string();
    let trimmed_new = new_url.trim().to_string();
    let parsed_new = crate::repo::validate_repo_url(&trimmed_new)?;
    let normalized_new = parsed_new.to_string();
    let mt = media_type.unwrap_or_else(|| "manga".to_string());
    let existing = state
        .db
        .list_repos(None)?
        .into_iter()
        .find(|r| r.url == trimmed_old)
        .ok_or_else(|| "Repositório não encontrado.".to_string())?;
    let mut final_name = custom_name
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| existing.name.clone());
    if trimmed_old.trim_end_matches('/') != normalized_new.trim_end_matches('/') {
        let timeout = std::env::var("NOX_HTTP_TIMEOUT_SEC")
            .ok()
            .and_then(|v| v.parse::<u64>().ok())
            .unwrap_or(25);
        let mut catalog = fetch_catalog_for_media(&normalized_new, &mt, timeout).await?;
        if custom_name_is_nonempty(&final_name, &existing.name) {
            catalog.name = final_name.clone();
        } else {
            final_name = catalog.name.clone();
        }
        let effective_mt = if !catalog.media_type.trim().is_empty() {
            catalog.media_type.clone()
        } else {
            mt.clone()
        };
        state.db.update_repo_meta(&trimmed_old, &catalog.repo_url, &final_name, &effective_mt)?;
        state.db.upsert_repo_full(
            &catalog.repo_url,
            &final_name,
            &catalog.format,
            &catalog.signing_key,
            &effective_mt,
            catalog.extension_count,
        )?;
        if let Ok(json_str) = serde_json::to_string(&catalog) {
            let _ = state.db.save_repo_catalog_cache(&catalog.repo_url, &effective_mt, &json_str);
        }
    } else {
        state.db.update_repo_meta(&trimmed_old, &existing.url, &final_name, &mt)?;
    }
    state
        .db
        .list_repos(None)?
        .into_iter()
        .find(|r| r.url == normalized_new || r.url == trimmed_old)
        .ok_or_else(|| "Erro lendo repositório atualizado.".to_string())
}

fn custom_name_is_nonempty(final_name: &str, old_name: &str) -> bool {
    !final_name.trim().is_empty() && final_name.trim() != old_name.trim()
}

#[tauri::command]
async fn refresh_extension_repo(
    state: State<'_, AppState>,
    url: String,
    media_type: Option<String>,
) -> Result<RepoCatalog, String> {
    let mt = media_type.unwrap_or_else(|| "manga".to_string());
    let timeout = std::env::var("NOX_HTTP_TIMEOUT_SEC")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(25);
    let catalog = fetch_catalog_for_media(&url, &mt, timeout).await?;
    let effective_mt = if !catalog.media_type.trim().is_empty() {
        catalog.media_type.clone()
    } else {
        mt.clone()
    };
    state.db.upsert_repo_full(
        &catalog.repo_url,
        &catalog.name,
        &catalog.format,
        &catalog.signing_key,
        &effective_mt,
        catalog.extension_count,
    )?;
    if let Ok(json_str) = serde_json::to_string(&catalog) {
        let _ = state.db.save_repo_catalog_cache(&catalog.repo_url, &effective_mt, &json_str);
    }
    Ok(catalog)
}

#[tauri::command]
async fn import_extension_repos(
    state: State<'_, AppState>,
    urls: Vec<String>,
    media_type: Option<String>,
) -> Result<Value, String> {
    let mt = media_type.unwrap_or_else(|| "manga".to_string());
    let timeout = std::env::var("NOX_HTTP_TIMEOUT_SEC")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(25);
    let existing_urls: std::collections::HashSet<String> = state
        .db
        .list_repos(None)
        .unwrap_or_default()
        .into_iter()
        .map(|r| r.url.trim().trim_end_matches('/').to_string())
        .collect();
    let mut seen: std::collections::HashSet<String> = existing_urls;
    let mut added: Vec<String> = Vec::new();
    let mut skipped: Vec<String> = Vec::new();
    let mut failed: Vec<Value> = Vec::new();
    for raw in urls {
        let trimmed = raw.trim().to_string();
        if trimmed.is_empty() {
            continue;
        }
        let key = trimmed.trim_end_matches('/').to_string();
        if !seen.insert(key) {
            skipped.push(trimmed);
            continue;
        }
        match fetch_catalog_for_media(&trimmed, &mt, timeout).await {
            Ok(catalog) => {
                let effective_mt = if !catalog.media_type.trim().is_empty() {
                    catalog.media_type.clone()
                } else {
                    mt.clone()
                };
                let _ = state.db.upsert_repo_full(
                    &catalog.repo_url,
                    &catalog.name,
                    &catalog.format,
                    &catalog.signing_key,
                    &effective_mt,
                    catalog.extension_count,
                );
                if let Ok(json_str) = serde_json::to_string(&catalog) {
                    let _ = state.db.save_repo_catalog_cache(&catalog.repo_url, &effective_mt, &json_str);
                }
                added.push(catalog.name);
            }
            Err(err) => {
                failed.push(json!({ "url": trimmed.split('?').next().unwrap_or(&trimmed), "error": err }));
            }
        }
    }
    Ok(json!({ "added": added, "skipped": skipped, "failed": failed }))
}

#[tauri::command]
fn get_cached_repo_catalogs(
    state: State<'_, AppState>,
    media_type: Option<String>,
) -> Result<Vec<RepoCatalog>, String> {
    let raw_list = state.db.load_repo_catalog_caches(media_type.as_deref())?;
    let mut out = Vec::new();
    let mut total_bytes = 0u64;
    for raw in raw_list {
        total_bytes += raw.len() as u64;
        if let Ok(mut cat) = serde_json::from_str::<RepoCatalog>(&raw) {
            let is_private_repo = cat.name.to_lowercase().contains("schicksal")
                || cat.name.to_lowercase().contains("privad");
            if !is_private_repo {
                for e in &mut cat.extensions {
                    if e.is_private && e.is_nsfw {
                        e.is_private = false;
                    }
                }
            }
            out.push(cat);
        }
    }
    state.cache.record_category_event("repo_catalogs", !out.is_empty(), false, total_bytes);
    Ok(out)
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct ExtensionUpdateDto {
    pkg_name: String,
    name: String,
    installed_version_name: String,
    installed_version_code: i64,
    available_version_name: String,
    available_version_code: i64,
    repo_url: String,
    entry: RepoExtension,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct BatchUpdateResultDto {
    updated: Vec<String>,
    failed: Vec<(String, String)>,
}

fn validate_novel_js_bytes(bytes: &[u8]) -> Result<(), String> {
    if bytes.len() < 40 {
        return Err(format!("Plugin de novel inválido/vazio ({} bytes).", bytes.len()));
    }
    let text = String::from_utf8_lossy(bytes);
    let trimmed = text.trim_start_matches('\u{feff}').trim_start();
    let lower_head = trimmed.chars().take(64).collect::<String>().to_ascii_lowercase();
    if lower_head.starts_with("<!doctype") || lower_head.starts_with("<html") || lower_head.starts_with("<") {
        return Err("Plugin de novel inválido (resposta HTML recebida em vez de JS).".into());
    }
    if !(trimmed.contains("exports")
        || trimmed.contains("module")
        || trimmed.contains("popularNovels")
        || trimmed.contains("searchNovels")
        || trimmed.contains("class "))
    {
        return Err("Conteúdo baixado não parece um plugin JS de Light Novel válido.".into());
    }
    Ok(())
}

async fn perform_safe_novel_js_update(
    state: &AppState,
    repo_url: String,
    entry: RepoExtension,
) -> Result<InstalledExtension, String> {
    let existing = state.db.get_extension(&entry.pkg_name).ok();
    let trust_origin = existing
        .as_ref()
        .map(|e| e.trust_origin.clone())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| trust_origin_for(&repo_url, &entry.pkg_name));
    let origin_hash = BridgeManager::origin_hash(&trust_origin);
    let ext_dir = state.bridge.ext_jars_dir(&origin_hash);
    std::fs::create_dir_all(&ext_dir).map_err(|e| format!("Erro criando dir ext: {e}"))?;
    let safe_pkg = entry
        .pkg_name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
        .collect::<String>();

    let parsed_url = crate::repo::validate_repo_url(&entry.apk_url)?;
    let timeout = std::env::var("NOX_HTTP_TIMEOUT_SEC")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(45);
    let client = reqwest::Client::builder()
        .dns_resolver(std::sync::Arc::new(crate::dns_resolver::NoxDnsResolver))
        .timeout(std::time::Duration::from_secs(timeout))
        .user_agent("ProjectNox-Desktop/0.4.1")
        .build()
        .map_err(|e| format!("Erro criando cliente HTTP para atualização JS: {e}"))?;
    let mut resp = client
        .get(parsed_url)
        .send()
        .await
        .map_err(|e| format!("Falha ao baixar atualização JS: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("Falha ao baixar atualização JS: HTTP {}", resp.status().as_u16()));
    }
    const MAX_NOVEL_JS_BYTES: usize = 8 * 1024 * 1024;
    let mut bytes = Vec::new();
    while let Some(chunk) = resp
        .chunk()
        .await
        .map_err(|e| format!("Erro lendo corpo do plugin JS: {e}"))?
    {
        if bytes.len() + chunk.len() > MAX_NOVEL_JS_BYTES {
            return Err("Plugin de novel excede o limite de segurança (8 MB).".into());
        }
        bytes.extend_from_slice(&chunk);
    }
    validate_novel_js_bytes(&bytes)?;

    use sha2::{Digest, Sha256};
    let js_sha = hex::encode(Sha256::digest(&bytes));
    let final_js = existing
        .as_ref()
        .map(|e| PathBuf::from(&e.jar_path))
        .filter(|p| p.extension().and_then(|s| s.to_str()).map(|s| s.eq_ignore_ascii_case("js")).unwrap_or(false))
        .unwrap_or_else(|| ext_dir.join(format!("{safe_pkg}.js")));
    if let Some(parent) = final_js.parent() {
        std::fs::create_dir_all(parent).map_err(|e| format!("Erro criando pasta do plugin: {e}"))?;
    }
    let nonce = chrono::Utc::now().timestamp_nanos_opt().unwrap_or(0);
    let staging_js = final_js.with_file_name(format!("{safe_pkg}.staging.{nonce}.js"));
    let backup_js = final_js.with_file_name(format!("{safe_pkg}.bak.{nonce}.js"));
    std::fs::write(&staging_js, &bytes).map_err(|e| format!("Erro gravando staging JS: {e}"))?;

    state.bridge.unload_worker("__novel_rhino__").await;
    let had_backup = if final_js.is_file() {
        let _ = std::fs::remove_file(&backup_js);
        std::fs::rename(&final_js, &backup_js).is_ok()
    } else {
        false
    };
    if let Err(e) = std::fs::rename(&staging_js, &final_js) {
        if had_backup {
            let _ = std::fs::rename(&backup_js, &final_js);
        }
        let _ = std::fs::remove_file(&staging_js);
        return Err(format!("Swap atômico JS falhou (versão anterior mantida): {e}"));
    }

    let sources = if !entry.sources.is_empty() {
        entry.sources
    } else {
        existing.as_ref().map(|e| e.sources.clone()).unwrap_or_default()
    };
    let persisted_icon_path = existing.as_ref().map(|e| e.icon_path.clone()).unwrap_or_default();
    let installed = InstalledExtension {
        pkg_name: entry.pkg_name,
        name: entry.name,
        version_name: entry.version_name,
        version_code: entry.version_code.max(1),
        apk_sha256: js_sha,
        trust_origin,
        jar_path: final_js.to_string_lossy().to_string(),
        ext_class: "novel-js".to_string(),
        repo_url: if !repo_url.trim().is_empty() {
            repo_url
        } else {
            entry.repo_url
        },
        icon_url: if entry.icon_url.is_empty() { existing.as_ref().map(|e| e.icon_url.clone()).unwrap_or_default() } else { entry.icon_url },
        icon_path: persisted_icon_path,
        media_type: "novel".to_string(),
        is_nsfw: entry.is_nsfw,
        bridge_sha256: state.bridge.current_bridge_sha256(),
        converter_version: 3,
        signature_sha256: "NOVEL_REPO".to_string(),
        is_debuggable: false,
        install_origin: existing.as_ref().map(|e| e.install_origin.clone()).unwrap_or_else(|| "repo".into()),
        sources,
        installed_at: chrono::Utc::now().to_rfc3339(),
    };
    if let Err(db_err) = state.db.upsert_extension(&installed) {
        if had_backup {
            let _ = std::fs::rename(&backup_js, &final_js);
        } else {
            let _ = std::fs::remove_file(&final_js);
        }
        return Err(format!("Falha persistindo atualização JS no SQLite (rollback restaurado): {db_err}"));
    }
    let _ = std::fs::remove_file(&backup_js);
    Ok(installed)
}

async fn perform_safe_extension_update(
    state: &AppState,
    repo_url: String,
    entry: RepoExtension,
) -> Result<InstalledExtension, String> {
    let _pkg_guard = acquire_pkg_lock(state, &entry.pkg_name).await;
    if is_novel_js_extension(&entry) {
        return perform_safe_novel_js_update(state, repo_url, entry).await;
    }
    if !state.bridge.sandbox.available {
        return Err(format!(
            "Execução de extensões bloqueada (fail-closed): {}",
            state.bridge.sandbox.detail
        ));
    }
    let res = state.bridge.ensure_resources()?;
    let res = &res;

    let existing_opt = state.db.get_extension(&entry.pkg_name).ok();
    // Preserve existing trust_origin so updates from mirror repos with same signing key never orphan prefs/cookies.
    let trust_origin = existing_opt
        .as_ref()
        .map(|e| e.trust_origin.clone())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| trust_origin_for(&repo_url, &entry.pkg_name));
    let repo_signing_key = state
        .db
        .list_repos(None)
        .unwrap_or_default()
        .into_iter()
        .find(|r| r.url == repo_url)
        .map(|r| r.signing_key)
        .unwrap_or_default();
    if let Some(ref existing) = existing_opt {
        if !crate::db::is_installed_compatible_with_repo(existing, &repo_url, &repo_signing_key) {
            return Err(format!(
                "SIGNATURE_CONFLICT::Já existe uma versão local/de desenvolvimento ou com assinatura diferente instalada para \"{}\". Remova a versão atual manualmente antes de instalar a versão oficial.",
                entry.name
            ));
        }
    }
    let origin_hash = BridgeManager::origin_hash(&trust_origin);
    let tmp_dir = state.data_root.join("tmp").join(&origin_hash);
    std::fs::create_dir_all(&tmp_dir).map_err(|e| format!("Erro criando tmp: {e}"))?;

    let nonce = chrono::Utc::now().timestamp_nanos_opt().unwrap_or(0);
    let apk_path = tmp_dir.join(format!("update_{nonce}.apk"));
    let timeout = std::env::var("NOX_HTTP_TIMEOUT_SEC")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(45);
    let apk_sha = download_apk_to_file(&entry.apk_url, &apk_path, timeout).await?;

    let ext_dir = state.bridge.ext_jars_dir(&origin_hash);
    std::fs::create_dir_all(&ext_dir).map_err(|e| format!("Erro criando dir ext: {e}"))?;
    let safe_pkg = entry
        .pkg_name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
        .collect::<String>();

    let staging_jar_name = format!("{safe_pkg}.staging.{nonce}.jar");
    let staging_meta_name = format!("{safe_pkg}.staging.{nonce}.meta.json");
    let final_jar_name = format!("{safe_pkg}.jar");
    let final_meta_name = format!("{safe_pkg}.meta.json");
    let backup_jar_name = format!("{safe_pkg}.bak.{nonce}.jar");
    let backup_meta_name = format!("{safe_pkg}.bak.{nonce}.meta.json");

    // 1. Convert inside sandbox into staging files (leaves currently installed JAR & cached APK untouched!)
    #[cfg(target_os = "windows")]
    {
        let res_c = res.clone();
        let apk_c = apk_path.clone();
        let ext_c = ext_dir.clone();
        let jn = staging_jar_name.clone();
        let mn = staging_meta_name.clone();
        let conv = tokio::task::spawn_blocking(move || {
            crate::win_appcontainer::run_convert_in_appcontainer(&res_c, &apk_c, &ext_c, &jn, &mn)
        })
        .await
        .map_err(|e| format!("Falha thread conversão AppContainer: {e}"))?;
        if let Err(e) = conv {
            let _ = std::fs::remove_file(&apk_path);
            let _ = std::fs::remove_file(ext_dir.join(&staging_jar_name));
            let _ = std::fs::remove_file(ext_dir.join(&staging_meta_name));
            return Err(e);
        }
    }
    #[cfg(not(target_os = "windows"))]
    {
        let mut cmd = build_convert_command(
            res,
            &state.bridge.sandbox,
            &apk_path,
            &ext_dir,
            &staging_jar_name,
            &staging_meta_name,
        )?;
        cmd.stdout(Stdio::piped()).stderr(Stdio::piped());
        let out = cmd
            .output()
            .await
            .map_err(|e| format!("Falha ao executar conversor DEX→JAR isolado: {e}"))?;
        if !out.status.success() {
            let _ = std::fs::remove_file(&apk_path);
            let stderr = String::from_utf8_lossy(&out.stderr);
            let _ = std::fs::remove_file(ext_dir.join(&staging_jar_name));
            let _ = std::fs::remove_file(ext_dir.join(&staging_meta_name));
            return Err(format!(
                "Conversão DEX→JAR falhou (rollback preservado, exit {:?}): {}",
                out.status.code(),
                stderr.chars().take(360).collect::<String>()
            ));
        }
    }

    let staging_jar = ext_dir.join(&staging_jar_name);
    let staging_meta = ext_dir.join(&staging_meta_name);
    let final_jar = ext_dir.join(&final_jar_name);
    let final_meta = ext_dir.join(&final_meta_name);
    let backup_jar = ext_dir.join(&backup_jar_name);
    let backup_meta = ext_dir.join(&backup_meta_name);

    let meta_raw = std::fs::read_to_string(&staging_meta).map_err(|e| {
        let _ = std::fs::remove_file(&apk_path);
        let _ = std::fs::remove_file(&staging_jar);
        let _ = std::fs::remove_file(&staging_meta);
        format!("Erro lendo metadados staging: {e}")
    })?;
    let meta: ConvertedMeta = serde_json::from_str(&meta_raw).map_err(|e| {
        let _ = std::fs::remove_file(&apk_path);
        let _ = std::fs::remove_file(&staging_jar);
        let _ = std::fs::remove_file(&staging_meta);
        format!("Metadados staging inválidos: {e}")
    })?;

    // 2. Verify new version loads cleanly under strict JDK 21 `-Xverify:all` BEFORE swapping!
    let verify_origin = format!("{trust_origin}:verify-staging-{nonce}");
    let verify_dir = state.bridge.ext_jars_dir(&BridgeManager::origin_hash(&verify_origin));
    let _ = std::fs::create_dir_all(&verify_dir);
    let verify_jar_name = format!("{safe_pkg}.verify.jar");
    let verify_jar_path = verify_dir.join(&verify_jar_name);
    std::fs::copy(&staging_jar, &verify_jar_path).map_err(|e| {
        let _ = std::fs::remove_file(&apk_path);
        let _ = std::fs::remove_file(&staging_jar);
        let _ = std::fs::remove_file(&staging_meta);
        let _ = std::fs::remove_dir_all(&verify_dir);
        format!("Erro preparando staging verify: {e}")
    })?;
    let load_check = state
        .bridge
        .ensure_loaded_and_call(
            &verify_origin,
            &verify_jar_name,
            &meta.package_name,
            &meta.extension_class,
            "ping",
            json!({}),
        )
        .await;
    state.bridge.unload_worker(&verify_origin).await;
    let _ = std::fs::remove_dir_all(&verify_dir);
    if let Err(e) = load_check {
        let _ = std::fs::remove_file(&apk_path);
        let _ = std::fs::remove_file(&staging_jar);
        let _ = std::fs::remove_file(&staging_meta);
        return Err(format!("Verificação estrita da nova versão falhou (versão anterior mantida): {e}"));
    }

    // 3. Unload running worker for this origin so swap never hits file locks (esp. Windows),
    //    backup old JAR + meta, atomically swap, keep backups until DB commit succeeds!
    state.bridge.unload_worker(&trust_origin).await;
    let had_backup_jar = if final_jar.is_file() {
        let _ = std::fs::remove_file(&backup_jar);
        std::fs::rename(&final_jar, &backup_jar).is_ok()
    } else {
        false
    };
    let had_backup_meta = if final_meta.is_file() {
        let _ = std::fs::remove_file(&backup_meta);
        std::fs::rename(&final_meta, &backup_meta).is_ok()
    } else {
        false
    };
    if let Err(e) = std::fs::rename(&staging_jar, &final_jar) {
        if had_backup_jar {
            let _ = std::fs::rename(&backup_jar, &final_jar);
        }
        if had_backup_meta {
            let _ = std::fs::rename(&backup_meta, &final_meta);
        }
        let _ = std::fs::remove_file(&apk_path);
        let _ = std::fs::remove_file(&staging_meta);
        return Err(format!("Swap atômico falhou (rollback restaurado): {e}"));
    }
    let _ = std::fs::rename(&staging_meta, &final_meta);

    // 4. Refresh persisted icon & APK cache ONLY after verification + swap succeeded.
    let cached_apk = ext_dir.join(format!("{safe_pkg}.apk"));
    let _ = std::fs::copy(&apk_path, &cached_apk);
    let _ = std::fs::remove_file(&apk_path);

    let icons_dir = state.data_root.join("icons");
    let _ = std::fs::create_dir_all(&icons_dir);
    let mut persisted_icon_path = existing_opt.as_ref().map(|e| e.icon_path.clone()).unwrap_or_default();
    if let Some(ref extracted) = meta.icon_path {
        let mapped = if let Some(rel) = extracted.strip_prefix("/out/") {
            ext_dir.join(rel)
        } else {
            PathBuf::from(extracted)
        };
        if mapped.is_file() {
            let ext_suffix = mapped.extension().and_then(|e| e.to_str()).unwrap_or("png");
            let dest = icons_dir.join(format!("{safe_pkg}.{ext_suffix}"));
            if std::fs::copy(&mapped, &dest).is_ok() {
                persisted_icon_path = dest.to_string_lossy().to_string();
            }
        }
    }

    let sources: Vec<RepoSource> = if !entry.sources.is_empty() {
        entry.sources
    } else {
        let fetched = fetch_sources_from_bridge(
            state,
            &trust_origin,
            &final_jar_name,
            &final_jar,
            &meta.package_name,
            &meta.extension_class,
            &entry.name,
        )
        .await;
        if !fetched.is_empty() {
            fetched
        } else {
            existing_opt.as_ref().map(|e| e.sources.clone()).unwrap_or_default()
        }
    };

    let resolved_media = infer_extension_media_type(&meta.package_name, &repo_url, &meta.extension_class, &entry.media_type);
    let resolved_nsfw = meta.nsfw != 0 || meta.content_warning >= 2 || entry.is_nsfw;
    let installed = InstalledExtension {
        pkg_name: meta.package_name,
        name: entry.name,
        version_name: if meta.version_name.is_empty() { entry.version_name } else { meta.version_name },
        version_code: entry.version_code.max(meta.version_code),
        apk_sha256: if meta.apk_sha256.is_empty() { apk_sha } else { meta.apk_sha256 },
        trust_origin,
        jar_path: final_jar.to_string_lossy().to_string(),
        ext_class: meta.extension_class,
        repo_url,
        icon_url: entry.icon_url,
        icon_path: persisted_icon_path,
        media_type: resolved_media,
        is_nsfw: resolved_nsfw,
        bridge_sha256: if !state.bridge.current_bridge_sha256().is_empty() {
            state.bridge.current_bridge_sha256()
        } else {
            meta.bridge_sha256
        },
        converter_version: meta.converter_version.max(3),
        signature_sha256: meta.signing_cert_sha256,
        is_debuggable: meta.is_debuggable,
        install_origin: "repo".into(),
        sources,
        installed_at: chrono::Utc::now().to_rfc3339(),
    };
    if let Err(db_err) = state.db.upsert_extension(&installed) {
        if had_backup_jar {
            let _ = std::fs::rename(&backup_jar, &final_jar);
        }
        if had_backup_meta {
            let _ = std::fs::rename(&backup_meta, &final_meta);
        }
        return Err(format!("Falha persistindo atualização no SQLite (rollback restaurado): {db_err}"));
    }
    let _ = std::fs::remove_file(&backup_jar);
    let _ = std::fs::remove_file(&backup_meta);
    Ok(installed)
}

#[tauri::command]
async fn check_extension_updates(
    state: State<'_, AppState>,
    refresh_repos: bool,
) -> Result<Vec<ExtensionUpdateDto>, String> {
    let repos_snapshot = state.db.list_repos(None)?;
    let disabled_repo_urls: std::collections::HashSet<String> = repos_snapshot
        .iter()
        .filter(|r| !r.enabled)
        .map(|r| r.url.trim().trim_end_matches('/').to_string())
        .collect();
    if refresh_repos {
        let timeout = std::env::var("NOX_HTTP_TIMEOUT_SEC")
            .ok()
            .and_then(|v| v.parse::<u64>().ok())
            .unwrap_or(20);
        for r in &repos_snapshot {
            if !r.enabled {
                continue;
            }
            if let Ok(cat) = fetch_catalog_for_media(&r.url, &r.media_type, timeout).await {
                let effective_mt = if !cat.media_type.trim().is_empty() {
                    cat.media_type.as_str()
                } else {
                    r.media_type.as_str()
                };
                let _ = state.db.upsert_repo_full(
                    &cat.repo_url,
                    &cat.name,
                    &cat.format,
                    &cat.signing_key,
                    effective_mt,
                    cat.extension_count,
                );
                if let Ok(js) = serde_json::to_string(&cat) {
                    let _ = state.db.save_repo_catalog_cache(&cat.repo_url, effective_mt, &js);
                }
            } else {
                startup_guard::log_step(&state.data_root, "repo_refresh_err", &r.url);
            }
        }
    }
    let installed = state.db.list_extensions()?;
    let catalogs_raw = state.db.load_repo_catalog_caches(None)?;
    let mut candidates_by_pkg: std::collections::HashMap<String, Vec<(String, String, RepoExtension)>> =
        std::collections::HashMap::new();
    for raw in catalogs_raw {
        if let Ok(cat) = serde_json::from_str::<RepoCatalog>(&raw) {
            if disabled_repo_urls.contains(cat.repo_url.trim().trim_end_matches('/')) {
                continue;
            }
            for ext in cat.extensions {
                candidates_by_pkg
                    .entry(ext.pkg_name.clone())
                    .or_default()
                    .push((cat.repo_url.clone(), cat.signing_key.clone(), ext));
            }
        }
    }
    let mut updates = Vec::new();
    for inst in installed {
        // Filter by signing/origin compatibility BEFORE picking highest version (prevents multi-repo shadowing).
        let Some(cands) = candidates_by_pkg.get(&inst.pkg_name) else {
            continue;
        };
        let best_compatible = cands
            .iter()
            .filter(|(repo_url, repo_sig, _)| {
                crate::db::is_installed_compatible_with_repo(&inst, repo_url, repo_sig)
            })
            .max_by_key(|(_, _, ext)| ext.version_code);
        if let Some((repo_url, _repo_sig, avail)) = best_compatible {
            if is_extension_update_available(
                inst.version_code,
                &inst.version_name,
                avail.version_code,
                &avail.version_name,
            ) {
                updates.push(ExtensionUpdateDto {
                    pkg_name: inst.pkg_name,
                    name: inst.name,
                    installed_version_name: inst.version_name,
                    installed_version_code: inst.version_code,
                    available_version_name: avail.version_name.clone(),
                    available_version_code: avail.version_code,
                    repo_url: repo_url.clone(),
                    entry: avail.clone(),
                });
            }
        }
    }
    Ok(updates)
}

#[tauri::command]
async fn update_extension(
    state: State<'_, AppState>,
    repo_url: String,
    entry: RepoExtension,
) -> Result<InstalledExtension, String> {
    perform_safe_extension_update(&state, repo_url, entry).await
}

#[tauri::command]
fn cancel_extension_batch(state: State<'_, AppState>) {
    state.ext_batch_cancel.store(true, Ordering::Relaxed);
}

#[tauri::command]
async fn update_all_extensions(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    media_type: Option<String>,
    refresh_repos: Option<bool>,
) -> Result<BatchUpdateResultDto, String> {
    state.ext_batch_cancel.store(false, Ordering::Relaxed);
    let pending = check_extension_updates(state.clone(), refresh_repos.unwrap_or(true)).await?;
    let filter_mt = media_type.as_deref().map(|s| s.trim().to_ascii_lowercase()).filter(|s| !s.is_empty() && s != "all");
    let targets: Vec<_> = pending
        .into_iter()
        .filter(|upd| {
            if let Some(ref want) = filter_mt {
                let ext_mt = infer_extension_media_type(&upd.pkg_name, &upd.repo_url, "", &upd.entry.media_type);
                &ext_mt == want
            } else {
                true
            }
        })
        .collect();
    let total = targets.len();
    let mut updated = Vec::new();
    let mut failed = Vec::new();
    for (idx, upd) in targets.into_iter().enumerate() {
        if state.ext_batch_cancel.load(Ordering::Relaxed) {
            let _ = app.emit("ext-batch-progress", json!({
                "total": total,
                "completed": updated.len(),
                "failed": failed.len(),
                "currentName": "",
                "cancelled": true,
                "done": true,
            }));
            break;
        }
        let _ = app.emit("ext-batch-progress", json!({
            "total": total,
            "completed": updated.len(),
            "failed": failed.len(),
            "currentName": upd.name,
            "index": idx,
            "cancelled": false,
            "done": false,
        }));
        match perform_safe_extension_update(&state, upd.repo_url, upd.entry).await {
            Ok(ext) => updated.push(ext.pkg_name),
            Err(err) => failed.push((upd.pkg_name, err)),
        }
    }
    let _ = app.emit("ext-batch-progress", json!({
        "total": total,
        "completed": updated.len(),
        "failed": failed.len(),
        "currentName": "",
        "cancelled": state.ext_batch_cancel.load(Ordering::Relaxed),
        "done": true,
    }));
    Ok(BatchUpdateResultDto { updated, failed })
}

#[tauri::command]
async fn update_selected_extensions(
    state: State<'_, AppState>,
    pkg_names: Vec<String>,
) -> Result<BatchUpdateResultDto, String> {
    let wanted: std::collections::HashSet<String> = pkg_names.into_iter().collect();
    let pending = check_extension_updates(state.clone(), false).await?;
    let mut updated = Vec::new();
    let mut failed = Vec::new();
    for upd in pending {
        if !wanted.contains(&upd.pkg_name) {
            continue;
        }
        match perform_safe_extension_update(&state, upd.repo_url, upd.entry).await {
            Ok(ext) => updated.push(ext.pkg_name),
            Err(err) => failed.push((upd.pkg_name, err)),
        }
    }
    Ok(BatchUpdateResultDto { updated, failed })
}

#[tauri::command]
fn list_tracker_accounts(state: State<'_, AppState>) -> Result<Vec<TrackerAccountDto>, String> {
    state.db.list_tracker_accounts()
}

#[tauri::command]
fn save_tracker_account(
    state: State<'_, AppState>,
    service_id: String,
    service_name: String,
    username: String,
    token: Option<String>,
) -> Result<(), String> {
    if let Some(tok) = token {
        if !tok.trim().is_empty() {
            let sid = service_id.trim().to_ascii_lowercase();
            save_local_secret(&state.data_root.join("vault"), &format!("tracker_{sid}_token"), tok.trim())?;
        }
    }
    state.db.upsert_tracker_account(&service_id, &service_name, username.trim(), true)
}

#[tauri::command]
fn disconnect_tracker_account(state: State<'_, AppState>, service_id: String) -> Result<(), String> {
    let sid = service_id.trim().to_ascii_lowercase();
    crate::trackers::clear_tracker_secrets(&state.data_root.join("vault"), &sid);
    state.db.delete_tracker_account(&sid)
}

#[tauri::command]
fn list_work_trackers(
    state: State<'_, AppState>,
    work_key: String,
) -> Result<Vec<WorkTrackerDto>, String> {
    state.db.list_work_trackers(&work_key)
}

#[tauri::command]
fn upsert_work_tracker(
    state: State<'_, AppState>,
    item: WorkTrackerDto,
) -> Result<(), String> {
    state.db.upsert_work_tracker(&item)
}

#[tauri::command]
fn remove_work_tracker(
    state: State<'_, AppState>,
    work_key: String,
    service_id: String,
) -> Result<(), String> {
    state.db.delete_work_tracker(&work_key, &service_id)
}

#[tauri::command]
async fn fetch_extension_icon(state: State<'_, AppState>, url: String) -> Result<String, String> {
    let cache_dir = state.data_root.join("cache").join("icons");
    fetch_icon_data_url_cached(&url, Some(&cache_dir), 15).await
}

fn emit_new_achievements(app: &tauri::AppHandle, db: &AppDb) {
    if let Ok(new_unlocks) = profile::evaluate_and_collect_new_unlocks(db, false) {
        if !new_unlocks.is_empty() {
            let _ = app.emit("nox-achievement-unlocked", &new_unlocks);
        }
    }
}

#[tauri::command]
fn record_reading_history(app: tauri::AppHandle, state: State<'_, AppState>, item: HistoryEntryDto) -> Result<(), String> {
    // R10-AD2-14: Backend defensive gate — never persist history while Incognito Mode is active.
    if is_incognito_setting_on(&state.db) {
        return Ok(());
    }
    let mut clean = item;
    clean.cover_url = normalize_cover_for_db(clean.cover_url, &state.cache);
    state.db.record_history(&clean)?;
    emit_new_achievements(&app, &state.db);
    Ok(())
}

#[tauri::command]
fn list_reading_history(
    state: State<'_, AppState>,
    content_type: Option<String>,
) -> Result<Vec<HistoryEntryDto>, String> {
    let mut items = state.db.list_history(content_type.as_deref())?;
    let missing_indices: Vec<usize> = items
        .iter()
        .enumerate()
        .filter(|(_, it)| it.cover_url.as_deref().map(str::trim).unwrap_or("").is_empty())
        .map(|(i, _)| i)
        .collect();
    if !missing_indices.is_empty() {
        let keys: Vec<(&str, &str, &str)> = missing_indices
            .iter()
            .map(|&i| (items[i].content_type.as_str(), items[i].manga_url.as_str(), items[i].manga_title.as_str()))
            .collect();
        let cover_map = state.db.lookup_covers_for_items(&keys);
        for i in missing_indices {
            let k = (
                items[i].content_type.clone(),
                items[i].manga_url.clone(),
                items[i].manga_title.clone(),
            );
            if let Some(c) = cover_map.get(&k) {
                items[i].cover_url = Some(c.clone());
            }
        }
    }
    for it in &mut items {
        // R10-AD2-01: Serve lightweight thumbnails (`noxthumb://`) on list/history rows to keep scroll at 60-144 Hz.
        it.cover_url = hydrate_cover_for_ui(it.cover_url.take(), true);
    }
    Ok(items)
}

#[tauri::command]
fn delete_history_item(
    state: State<'_, AppState>,
    content_type: String,
    source_pkg: String,
    manga_url: String,
) -> Result<(), String> {
    state.db.delete_history_item(&content_type, &source_pkg, &manga_url)
}

#[tauri::command]
fn list_reading_history_paged(
    state: State<'_, AppState>,
    content_type: Option<String>,
    query: Option<String>,
    limit: Option<i64>,
    offset: Option<i64>,
) -> Result<db::HistoryPageDto, String> {
    let mut page = state.db.list_history_paged(
        content_type.as_deref(),
        query.as_deref(),
        limit.unwrap_or(100),
        offset.unwrap_or(0),
    )?;
    for it in &mut page.items {
        it.cover_url = hydrate_cover_for_ui(it.cover_url.take(), true);
    }
    Ok(page)
}

#[tauri::command]
fn delete_history_item_all(
    state: State<'_, AppState>,
    content_type: String,
    source_pkg: String,
    manga_url: String,
) -> Result<usize, String> {
    state.db.delete_history_item_all(&content_type, &source_pkg, &manga_url)
}

#[tauri::command]
fn list_library_updates(
    state: State<'_, AppState>,
    content_type: Option<String>,
    source_id: Option<i64>,
    unread_only: Option<bool>,
    bookmarked_only: Option<bool>,
    limit: Option<i64>,
    offset: Option<i64>,
) -> Result<Vec<db::LibraryUpdateDto>, String> {
    let mut rows = state.db.list_library_updates(
        content_type.as_deref(),
        source_id,
        unread_only.unwrap_or(false),
        bookmarked_only.unwrap_or(false),
        limit.unwrap_or(200),
        offset.unwrap_or(0),
    )?;
    for r in &mut rows {
        r.cover_url = hydrate_cover_for_ui(r.cover_url.take(), true);
    }
    Ok(rows)
}

#[tauri::command]
fn upsert_library_updates(
    state: State<'_, AppState>,
    items: Vec<db::LibraryUpdateDto>,
) -> Result<usize, String> {
    state.db.upsert_library_updates(&items)
}

#[tauri::command]
fn sync_library_work_chapters(
    state: State<'_, AppState>,
    stable_id: String,
    content_type: String,
    source_id: serde_json::Value,
    source_name: String,
    work_url: String,
    work_title: String,
    cover_url: Option<String>,
    chapters: Vec<db::LibraryChapterRef>,
    seed_only: Option<bool>,
) -> Result<db::SyncLibraryChaptersResult, String> {
    let parsed_source_id: i64 = match &source_id {
        serde_json::Value::String(s) => s.trim().parse::<i64>().unwrap_or(0),
        serde_json::Value::Number(n) => n.as_i64().unwrap_or(0),
        _ => 0,
    };
    state.db.sync_library_work_chapters(
        &stable_id,
        &content_type,
        parsed_source_id,
        &source_name,
        &work_url,
        &work_title,
        cover_url.as_deref(),
        &chapters,
        seed_only.unwrap_or(false),
    )
}

#[tauri::command]
fn set_updates_read(
    state: State<'_, AppState>,
    ids: Vec<String>,
    read: bool,
) -> Result<usize, String> {
    state.db.set_updates_read(&ids, read)
}

#[tauri::command]
fn set_updates_bookmarked(
    state: State<'_, AppState>,
    ids: Vec<String>,
    bookmarked: bool,
) -> Result<usize, String> {
    state.db.set_updates_bookmarked(&ids, bookmarked)
}

#[tauri::command]
fn clear_library_updates(state: State<'_, AppState>) -> Result<usize, String> {
    state.db.clear_library_updates()
}

#[tauri::command]
fn rename_library_category(
    state: State<'_, AppState>,
    old_name: String,
    new_name: String,
) -> Result<usize, String> {
    state.db.rename_library_category(&old_name, &new_name)
}

#[tauri::command]
fn delete_library_category(
    state: State<'_, AppState>,
    name: String,
) -> Result<usize, String> {
    state.db.delete_library_category(&name)
}

#[tauri::command]
fn clear_history(state: State<'_, AppState>, content_type: Option<String>) -> Result<usize, String> {
    state.db.clear_history(content_type.as_deref())
}

#[tauri::command]
fn get_chapter_progress(
    state: State<'_, AppState>,
    content_type: String,
    source_pkg: String,
    manga_url: String,
    chapter_url: String,
) -> Result<Option<ChapterProgressDto>, String> {
    state.db.get_chapter_progress(&content_type, &source_pkg, &manga_url, &chapter_url)
}

#[tauri::command]
async fn upsert_chapter_progress(app: tauri::AppHandle, state: State<'_, AppState>, progress: ChapterProgressDto) -> Result<(), String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || {
        // R10-AD2-14: Backend defensive gate — never persist reading/playback progress in Incognito Mode.
        if is_incognito_setting_on(&db) {
            return Ok(());
        }
        let mut normalized = progress;
        if normalized.source_pkg.trim().is_empty() {
            normalized.source_pkg = "local".to_string();
        }
        db.upsert_chapter_progress(&normalized)?;
        let _ = db.recompute_library_chapters_read(&normalized.content_type, &normalized.manga_url, false);
        emit_new_achievements(&app, &db);
        Ok(())
    })
    .await
    .map_err(|e| format!("Falha salvando progresso do capítulo: {e}"))?
}

#[tauri::command]
fn set_chapter_read_state(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    progress: ChapterProgressDto,
) -> Result<Value, String> {
    if is_incognito_setting_on(&state.db) {
        return Ok(json!({ "persisted": false, "incognitoSkipped": true }));
    }
    let mut normalized = progress;
    if normalized.source_pkg.trim().is_empty() {
        normalized.source_pkg = "local".to_string();
    }
    state.db.set_chapter_progress_explicit(&normalized)?;
    let _ = state.db.recompute_library_chapters_read(&normalized.content_type, &normalized.manga_url, true);
    emit_new_achievements(&app, &state.db);
    Ok(json!({ "persisted": true, "incognitoSkipped": false }))
}

#[tauri::command]
fn batch_set_chapters_read(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    items: Vec<ChapterProgressDto>,
) -> Result<Value, String> {
    if is_incognito_setting_on(&state.db) {
        return Ok(json!({ "updated": 0, "incognitoSkipped": true }));
    }
    let updated = state.db.batch_set_chapters_read(&items)?;
    emit_new_achievements(&app, &state.db);
    Ok(json!({ "updated": updated, "incognitoSkipped": false }))
}

#[tauri::command]
fn get_work_detail_state_bundle(
    state: State<'_, AppState>,
    content_type: String,
    source_pkg: String,
    manga_url: String,
    work_title: Option<String>,
    chapters: Option<Vec<String>>,
) -> Result<Value, String> {
    let pkg = if source_pkg.trim().is_empty() { "local" } else { source_pkg.trim() };
    let progress = state.db.list_chapter_progress_for_work(&content_type, pkg, &manga_url)?;
    let work_key = format!("{pkg}|{manga_url}");
    let detail_key = format!("{content_type}|{pkg}|{manga_url}");
    let bookmarks_raw = state.db.get_setting(&format!("chapter.bookmarks.{work_key}"))?;
    let bookmarks: Value = bookmarks_raw
        .as_deref()
        .and_then(|s| serde_json::from_str(s).ok())
        .unwrap_or_else(|| json!([]));
    let notes_raw = state.db.get_setting(&format!("work.notes.{detail_key}"))?;
    let notes = notes_raw
        .as_deref()
        .and_then(|s| serde_json::from_str::<String>(s).ok())
        .unwrap_or_default();
    let prefs_raw = state.db.get_setting(&format!("work.detailPrefs.{detail_key}"))?;
    let detail_prefs: Value = prefs_raw
        .as_deref()
        .and_then(|s| serde_json::from_str(s).ok())
        .unwrap_or(Value::Null);
    let interval_raw = state.db.get_setting(&format!("work.fetchInterval.{detail_key}"))?;
    let fetch_interval_days: Value = interval_raw
        .as_deref()
        .and_then(|s| serde_json::from_str(s).ok())
        .unwrap_or(Value::Null);
    let translated_chapters = if content_type != "anime" && content_type != "streaming" {
        if let (Some(wt), Some(chs)) = (work_title.as_deref(), chapters.as_ref()) {
            if !wt.trim().is_empty() && !chs.is_empty() {
                let cfg = crate::storage::load_config(&state.data_root);
                let tr_dir = crate::storage::effective_downloads_root(&cfg).join("translations");
                list_translated_chapters_in_dir(&tr_dir, wt, chs)
            } else {
                Vec::new()
            }
        } else {
            Vec::new()
        }
    } else {
        Vec::new()
    };
    Ok(json!({
        "progress": progress,
        "bookmarks": bookmarks,
        "notes": notes,
        "detailPrefs": detail_prefs,
        "fetchIntervalDays": fetch_interval_days,
        "translatedChapters": translated_chapters,
    }))
}

#[tauri::command]
fn set_work_notes(state: State<'_, AppState>, work_key: String, notes: String) -> Result<(), String> {
    let val = serde_json::to_string(&notes).map_err(|e| e.to_string())?;
    state.db.set_setting(&format!("work.notes.{work_key}"), &val)
}

#[tauri::command]
fn set_work_detail_prefs(state: State<'_, AppState>, work_key: String, prefs: Value) -> Result<(), String> {
    let val = serde_json::to_string(&prefs).map_err(|e| e.to_string())?;
    state.db.set_setting(&format!("work.detailPrefs.{work_key}"), &val)
}

#[tauri::command]
fn set_work_fetch_interval(state: State<'_, AppState>, work_key: String, days: Option<i64>) -> Result<(), String> {
    let val = serde_json::to_string(&days).map_err(|e| e.to_string())?;
    state.db.set_setting(&format!("work.fetchInterval.{work_key}"), &val)
}

fn validate_cover_bytes(bytes: &[u8]) -> Result<&'static str, String> {
    if bytes.len() < 32 || bytes.len() > 20 * 1024 * 1024 {
        return Err(format!("Tamanho inválido para capa ({} bytes)", bytes.len()));
    }
    let head = String::from_utf8_lossy(&bytes[..bytes.len().min(96)]).to_ascii_lowercase();
    if head.contains("<!doctype") || head.contains("<html") {
        return Err("Servidor retornou HTML em vez de imagem".into());
    }
    let detected = crate::cache::detect_image_mime(bytes);
    if detected == "application/octet-stream" {
        return Err("Bytes recebidos não correspondem a uma imagem suportada".into());
    }
    if detected != "image/avif" && GlobalCacheManager::image_dimensions_header(bytes).is_none() {
        return Err("Imagem corrompida ou truncada".into());
    }
    Ok(detected)
}

fn library_item_to_json(item: LibraryItemDto, has_custom_cover: bool) -> Value {
    let mut v = serde_json::to_value(item).unwrap_or_else(|_| json!({}));
    if let Some(obj) = v.as_object_mut() {
        obj.insert("hasCustomCover".to_string(), Value::Bool(has_custom_cover));
    }
    v
}

#[tauri::command]
async fn save_work_cover_to_file(state: State<'_, AppState>, cover_url: String, suggested_name: String) -> Result<String, String> {
    let clean_name: String = suggested_name
        .chars()
        .map(|c| if c.is_alphanumeric() || c == '-' || c == '_' || c == ' ' { c } else { '_' })
        .collect();
    let stem = clean_name.trim().chars().take(80).collect::<String>();
    let stem = if stem.is_empty() { "nox_cover".to_string() } else { stem };
    let cfg = crate::storage::load_config(&state.data_root);
    let out_dir = crate::storage::effective_downloads_root(&cfg).join("covers");
    std::fs::create_dir_all(&out_dir).map_err(|e| format!("Falha ao criar pasta de capas: {e}"))?;
    let trimmed = cover_url.trim();
    // R23.1: Always strip ?v=/# fragments and save ONLY full-resolution bytes from `covers/` (never silently downgrade to `thumbs`).
    let blob_opt: Option<CachedBlob> = if let Some(key) = extract_cover_hash(trimmed) {
        state.cache.get_sync("covers", key)
    } else if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        let resp = state
            .http_client
            .get(trimmed)
            .timeout(std::time::Duration::from_secs(12))
            .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            .header("Accept", "image/avif,image/webp,image/png,image/*,*/*;q=0.8")
            .send()
            .await
            .map_err(|e| format!("Falha ao baixar capa original: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!("Falha ao baixar capa original: HTTP {}", resp.status()));
        }
        let bytes = resp.bytes().await.map_err(|e| e.to_string())?.to_vec();
        let mime = validate_cover_bytes(&bytes)?.to_string();
        Some(CachedBlob { mime, bytes })
    } else {
        None
    };
    if let Some(blob) = blob_opt {
        let ext = match blob.mime.as_str() {
            "image/png" => "png",
            "image/webp" => "webp",
            "image/gif" => "gif",
            "image/avif" => "avif",
            _ => "jpg",
        };
        let dest = out_dir.join(format!("{stem}.{ext}"));
        std::fs::write(&dest, &blob.bytes).map_err(|e| format!("Erro salvando capa: {e}"))?;
        return Ok(dest.to_string_lossy().to_string());
    }
    Err("Não foi possível localizar os bytes originais em resolução integral desta capa para salvar.".into())
}

#[tauri::command]
fn list_chapter_progress(
    state: State<'_, AppState>,
    content_type: String,
    source_pkg: String,
    manga_url: String,
) -> Result<Vec<ChapterProgressDto>, String> {
    let pkg = if source_pkg.trim().is_empty() { "local" } else { source_pkg.trim() };
    state.db.list_chapter_progress_for_work(&content_type, pkg, &manga_url)
}

#[tauri::command]
fn cache_get_stats(state: State<'_, AppState>) -> crate::cache::CacheStatsDto {
    state.cache.stats(state.db.count_metadata_cache())
}

#[tauri::command]
fn cache_clear(state: State<'_, AppState>, category: String) -> Result<u64, String> {
    let mut freed = state.cache.clear_category(&category);
    if category == "metadata" || category == "all" || category == "all_cache" {
        let rows = state.db.clear_metadata_cache()?;
        freed += (rows as u64) * 1024;
    }
    Ok(freed)
}

#[tauri::command]
fn metadata_cache_get(state: State<'_, AppState>, cache_key: String) -> Result<Option<Value>, String> {
    let Some((payload, fetched_at_ms, ttl_sec)) = state.db.get_metadata_cache(&cache_key)? else {
        state.cache.record_category_event("extension_meta", false, false, 0);
        return Ok(None);
    };
    let age_sec = (chrono::Utc::now().timestamp_millis() - fetched_at_ms).max(0) / 1000;
    let stale = age_sec > ttl_sec;
    state.cache.record_category_event("extension_meta", true, stale, payload.len() as u64);
    let parsed: Value = serde_json::from_str(&payload).unwrap_or(Value::Null);
    Ok(Some(json!({
        "payload": parsed,
        "stale": stale,
        "ageSec": age_sec,
    })))
}

#[tauri::command]
fn metadata_cache_set(
    state: State<'_, AppState>,
    cache_key: String,
    kind: String,
    payload: Value,
    ttl_sec: Option<i64>,
) -> Result<(), String> {
    state.db.set_metadata_cache(&cache_key, &kind, &payload.to_string(), ttl_sec.unwrap_or(900))
}

#[tauri::command]
fn remove_library_item(state: State<'_, AppState>, stable_id: String) -> Result<(), String> {
    state.db.remove_library_item(&stable_id)
}

#[tauri::command]
fn open_external_url(url: String) -> Result<(), String> {
    let parsed = url::Url::parse(url.trim()).map_err(|e| format!("URL inválida: {e}"))?;
    if parsed.scheme() != "https" && parsed.scheme() != "http" {
        return Err("Somente links HTTP/HTTPS podem ser abertos externamente.".into());
    }
    let clean = parsed.to_string();
    #[cfg(target_os = "linux")]
    {
        std::process::Command::new("xdg-open")
            .arg(&clean)
            .spawn()
            .map_err(|e| format!("Falha ao abrir navegador: {e}"))?;
    }
    #[cfg(target_os = "windows")]
    {
        use std::os::windows::process::CommandExt;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        std::process::Command::new("rundll32.exe")
            .creation_flags(CREATE_NO_WINDOW)
            .args(["url.dll,FileProtocolHandler", &clean])
            .spawn()
            .map_err(|e| format!("Falha ao abrir navegador: {e}"))?;
    }
    Ok(())
}

#[tauri::command]
async fn get_keiyoushi_status(state: State<'_, AppState>) -> Result<Value, String> {
    let workers = state.bridge.active_workers().await;
    Ok(json!({
        "installed": true,
        "embedded": true,
        "versionCode": 1000,
        "versionName": "1.0.0-embedded-nox",
        "upstreamCommit": "fb99f1a20c929420fafa512671674a277cbd3c72",
        "license": "Apache-2.0",
        "module": "webviewpatch (api 1-2)",
        "requestedWithState": "applied",
        "activeWorkers": workers.len(),
        "status": "Integrado ao Project Nox — Funcionando corretamente"
    }))
}

#[tauri::command]
fn list_installed_extensions(
    state: State<'_, AppState>,
    media_type: Option<String>,
) -> Result<Vec<InstalledExtension>, String> {
    state.db.list_extensions_by_media(media_type.as_deref())
}

fn is_novel_js_extension(entry: &RepoExtension) -> bool {
    entry.media_type.eq_ignore_ascii_case("novel")
        || entry.apk_url.to_ascii_lowercase().ends_with(".js")
        || entry.pkg_name.starts_with("lnreader.")
}

async fn fetch_sources_from_bridge(
    state: &AppState,
    trust_origin: &str,
    jar_name: &str,
    #[cfg_attr(target_os = "linux", allow(unused_variables))]
    jar_path: &std::path::Path,
    pkg_name: &str,
    ext_class: &str,
    fallback_name: &str,
) -> Vec<RepoSource> {
    #[cfg(target_os = "linux")]
    let container_jar = format!("/ext/{jar_name}");
    #[cfg(not(target_os = "linux"))]
    let container_jar = jar_path.to_string_lossy().to_string();
    match state
        .bridge
        .call_rpc(
            trust_origin,
            "load_extension",
            json!({
                "jarPath": container_jar,
                "packageName": pkg_name,
                "extensionClass": ext_class
            }),
        )
        .await
    {
        Ok(resp) => resp
            .get("sources")
            .and_then(|v| v.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|s| {
                        let id = s.get("id")?.as_str()?.to_string();
                        let name = s
                            .get("name")
                            .and_then(|v| v.as_str())
                            .unwrap_or(fallback_name)
                            .to_string();
                        let lang = s
                            .get("lang")
                            .and_then(|v| v.as_str())
                            .unwrap_or("all")
                            .to_string();
                        let base_url = s
                            .get("baseUrl")
                            .and_then(|v| v.as_str())
                            .unwrap_or("")
                            .to_string();
                        let supports_latest = s.get("supportsLatest").and_then(|v| v.as_bool());
                        Some(RepoSource {
                            id,
                            name,
                            lang,
                            base_url,
                            supports_latest,
                        })
                    })
                    .collect::<Vec<_>>()
            })
            .unwrap_or_default(),
        Err(_) => vec![],
    }
}

#[tauri::command]
async fn install_extension(
    state: State<'_, AppState>,
    repo_url: String,
    entry: RepoExtension,
) -> Result<InstalledExtension, String> {
    let _pkg_guard = acquire_pkg_lock(&state, &entry.pkg_name).await;
    if !state.bridge.sandbox.available {
        return Err(format!(
            "Execução de extensões bloqueada (fail-closed): {}",
            state.bridge.sandbox.detail
        ));
    }
    let res = state.bridge.ensure_resources()?;
    let res = &res;

    let existing_opt = state.db.get_extension(&entry.pkg_name).ok();
    let trust_origin = existing_opt
        .as_ref()
        .map(|e| e.trust_origin.clone())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| trust_origin_for(&repo_url, &entry.pkg_name));
    let repo_signing_key = state
        .db
        .list_repos(None)
        .unwrap_or_default()
        .into_iter()
        .find(|r| r.url == repo_url)
        .map(|r| r.signing_key)
        .unwrap_or_default();
    if let Some(ref existing) = existing_opt {
        if !crate::db::is_installed_compatible_with_repo(existing, &repo_url, &repo_signing_key) {
            return Err(format!(
                "SIGNATURE_CONFLICT::Já existe uma versão local/de desenvolvimento ou com assinatura diferente instalada para \"{}\". Remova a versão atual manualmente antes de instalar a versão oficial.",
                entry.name
            ));
        }
    }
    let origin_hash = BridgeManager::origin_hash(&trust_origin);
    let tmp_dir = state.data_root.join("tmp").join(&origin_hash);
    std::fs::create_dir_all(&tmp_dir).map_err(|e| format!("Erro criando tmp: {e}"))?;
    let nonce = chrono::Utc::now().timestamp_nanos_opt().unwrap_or(0);

    let timeout = std::env::var("NOX_HTTP_TIMEOUT_SEC")
        .ok()
        .and_then(|v| v.parse::<u64>().ok())
        .unwrap_or(45);
    let ext_dir = state.bridge.ext_jars_dir(&origin_hash);
    std::fs::create_dir_all(&ext_dir).map_err(|e| format!("Erro criando dir ext: {e}"))?;
    let safe_pkg = entry
        .pkg_name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
        .collect::<String>();

    // LNReader Light Novel plugins are JS scripts (not Android APKs). Validate URL, bound size, write atomically.
    if is_novel_js_extension(&entry) {
        let parsed_url = crate::repo::validate_repo_url(&entry.apk_url)?;
        let client = reqwest::Client::builder()
            .dns_resolver(std::sync::Arc::new(crate::dns_resolver::NoxDnsResolver))
            .timeout(std::time::Duration::from_secs(timeout))
            .user_agent("ProjectNox-Desktop/0.4.1")
            .build()
            .map_err(|e| format!("Erro criando cliente HTTP para plugin JS: {e}"))?;
        let mut resp = client
            .get(parsed_url)
            .send()
            .await
            .map_err(|e| format!("Falha ao baixar plugin de novel: {e}"))?;
        if !resp.status().is_success() {
            return Err(format!(
                "Falha ao baixar plugin de novel: HTTP {}",
                resp.status().as_u16()
            ));
        }
        const MAX_NOVEL_JS_BYTES: usize = 8 * 1024 * 1024;
        let mut bytes = Vec::new();
        while let Some(chunk) = resp.chunk().await.map_err(|e| format!("Erro lendo plugin JS: {e}"))? {
            if bytes.len() + chunk.len() > MAX_NOVEL_JS_BYTES {
                return Err("Plugin de novel excede o limite de segurança (8 MB).".into());
            }
            bytes.extend_from_slice(&chunk);
        }
        validate_novel_js_bytes(&bytes)?;
        use sha2::{Digest, Sha256};
        let js_sha = hex::encode(Sha256::digest(&bytes));
        let js_path = ext_dir.join(format!("{safe_pkg}.js"));
        let staging_js = ext_dir.join(format!("{safe_pkg}.staging.{nonce}.js"));
        let backup_js = ext_dir.join(format!("{safe_pkg}.bak.{nonce}.js"));
        std::fs::write(&staging_js, &bytes)
            .map_err(|e| format!("Erro gravando staging JS em disco: {e}"))?;
        let had_backup = if js_path.is_file() {
            let _ = std::fs::remove_file(&backup_js);
            std::fs::rename(&js_path, &backup_js).is_ok()
        } else {
            false
        };
        if let Err(e) = std::fs::rename(&staging_js, &js_path) {
            if had_backup {
                let _ = std::fs::rename(&backup_js, &js_path);
            }
            let _ = std::fs::remove_file(&staging_js);
            return Err(format!("Falha ao instalar plugin JS atomicamente: {e}"));
        }
        state.bridge.unload_worker("__novel_rhino__").await;

        let icons_dir = state.data_root.join("icons");
        let _ = std::fs::create_dir_all(&icons_dir);
        let mut persisted_icon_path = existing_opt.as_ref().map(|e| e.icon_path.clone()).unwrap_or_default();
        if !entry.icon_url.is_empty() {
            let cache_dir = state.data_root.join("cache").join("icons");
            if let Ok(data_url) = fetch_icon_data_url_cached(&entry.icon_url, Some(&cache_dir), 15).await {
                if let Some((header, b64)) = data_url.split_once(",") {
                    use base64::Engine;
                    if let Ok(raw_bytes) = base64::engine::general_purpose::STANDARD.decode(b64) {
                        let ext_suffix = if header.contains("webp") { "webp" } else { "png" };
                        let dest = icons_dir.join(format!("{safe_pkg}.{ext_suffix}"));
                        if std::fs::write(&dest, raw_bytes).is_ok() {
                            persisted_icon_path = dest.to_string_lossy().to_string();
                        }
                    }
                }
            }
        }
        let installed = InstalledExtension {
            pkg_name: entry.pkg_name,
            name: entry.name,
            version_name: entry.version_name,
            version_code: entry.version_code.max(1),
            apk_sha256: js_sha,
            trust_origin,
            jar_path: js_path.to_string_lossy().to_string(),
            ext_class: "novel-js".to_string(),
            repo_url: if !repo_url.trim().is_empty() {
                repo_url
            } else {
                entry.repo_url
            },
            icon_url: entry.icon_url,
            icon_path: persisted_icon_path,
            media_type: "novel".to_string(),
            is_nsfw: entry.is_nsfw,
            bridge_sha256: state.bridge.current_bridge_sha256(),
            converter_version: 3,
            signature_sha256: "NOVEL_REPO".to_string(),
            is_debuggable: false,
            install_origin: "repo".into(),
            sources: entry.sources,
            installed_at: chrono::Utc::now().to_rfc3339(),
        };
        if let Err(db_err) = state.db.upsert_extension(&installed) {
            if had_backup {
                let _ = std::fs::rename(&backup_js, &js_path);
            } else {
                let _ = std::fs::remove_file(&js_path);
            }
            return Err(db_err);
        }
        let _ = std::fs::remove_file(&backup_js);
        return Ok(installed);
    }

    let apk_path = tmp_dir.join(format!("input_{nonce}.apk"));
    let apk_sha = download_apk_to_file(&entry.apk_url, &apk_path, timeout).await?;
    let staging_jar_name = format!("{safe_pkg}.staging.{nonce}.jar");
    let staging_meta_name = format!("{safe_pkg}.staging.{nonce}.meta.json");
    let jar_name = format!("{safe_pkg}.jar");
    let meta_name = format!("{safe_pkg}.meta.json");

    // Offline sandboxed conversion into staging files (never overwrites live JAR on Windows/Linux before verify).
    #[cfg(target_os = "windows")]
    {
        let res_c = res.clone();
        let apk_c = apk_path.clone();
        let ext_c = ext_dir.clone();
        let jn = staging_jar_name.clone();
        let mn = staging_meta_name.clone();
        let conv = tokio::task::spawn_blocking(move || {
            crate::win_appcontainer::run_convert_in_appcontainer(&res_c, &apk_c, &ext_c, &jn, &mn)
        })
        .await
        .map_err(|e| format!("Falha thread conversão AppContainer: {e}"))?;
        if let Err(e) = conv {
            let _ = std::fs::remove_file(&apk_path);
            let _ = std::fs::remove_file(ext_dir.join(&staging_jar_name));
            let _ = std::fs::remove_file(ext_dir.join(&staging_meta_name));
            return Err(e);
        }
    }
    #[cfg(not(target_os = "windows"))]
    {
        let mut cmd = build_convert_command(
            res,
            &state.bridge.sandbox,
            &apk_path,
            &ext_dir,
            &staging_jar_name,
            &staging_meta_name,
        )?;
        cmd.stdout(Stdio::piped()).stderr(Stdio::piped());
        let out = cmd
            .output()
            .await
            .map_err(|e| format!("Falha ao executar conversor DEX→JAR isolado: {e}"))?;
        if !out.status.success() {
            let _ = std::fs::remove_file(&apk_path);
            let _ = std::fs::remove_file(ext_dir.join(&staging_jar_name));
            let _ = std::fs::remove_file(ext_dir.join(&staging_meta_name));
            let stderr = String::from_utf8_lossy(&out.stderr);
            return Err(format!(
                "Conversão DEX→JAR falhou (exit {:?}): {}",
                out.status.code(),
                stderr.chars().take(400).collect::<String>()
            ));
        }
    }

    let staging_jar = ext_dir.join(&staging_jar_name);
    let staging_meta = ext_dir.join(&staging_meta_name);
    let meta_raw = std::fs::read_to_string(&staging_meta).map_err(|e| {
        let _ = std::fs::remove_file(&apk_path);
        let _ = std::fs::remove_file(&staging_jar);
        let _ = std::fs::remove_file(&staging_meta);
        format!("Erro lendo metadados da extensão convertida: {e}")
    })?;
    let meta: ConvertedMeta = serde_json::from_str(&meta_raw).map_err(|e| {
        let _ = std::fs::remove_file(&apk_path);
        let _ = std::fs::remove_file(&staging_jar);
        let _ = std::fs::remove_file(&staging_meta);
        format!("Metadados inválidos: {e}")
    })?;
    let jar_path = ext_dir.join(&jar_name);
    let meta_path = ext_dir.join(&meta_name);
    let backup_jar = ext_dir.join(format!("{safe_pkg}.bak.{nonce}.jar"));
    let backup_meta = ext_dir.join(format!("{safe_pkg}.bak.{nonce}.meta.json"));

    // Unload any active worker for this origin before swapping JAR (prevents Windows sharing violation).
    state.bridge.unload_worker(&trust_origin).await;
    let had_backup_jar = if jar_path.is_file() {
        let _ = std::fs::remove_file(&backup_jar);
        std::fs::rename(&jar_path, &backup_jar).is_ok()
    } else {
        false
    };
    let had_backup_meta = if meta_path.is_file() {
        let _ = std::fs::remove_file(&backup_meta);
        std::fs::rename(&meta_path, &backup_meta).is_ok()
    } else {
        false
    };
    if let Err(e) = std::fs::rename(&staging_jar, &jar_path) {
        if had_backup_jar {
            let _ = std::fs::rename(&backup_jar, &jar_path);
        }
        if had_backup_meta {
            let _ = std::fs::rename(&backup_meta, &meta_path);
        }
        let _ = std::fs::remove_file(&apk_path);
        let _ = std::fs::remove_file(&staging_meta);
        return Err(format!("Falha no swap atômico da extensão: {e}"));
    }
    let _ = std::fs::rename(&staging_meta, &meta_path);

    // Load ONCE inside isolated worker and read exact runtime source.id list directly (no duplicate URLClassLoader).
    #[cfg(target_os = "linux")]
    let container_jar = format!("/ext/{jar_name}");
    #[cfg(not(target_os = "linux"))]
    let container_jar = jar_path.to_string_lossy().to_string();
    let load_res = state
        .bridge
        .call_rpc(
            &trust_origin,
            "load_extension",
            json!({
                "jarPath": container_jar,
                "packageName": meta.package_name,
                "extensionClass": meta.extension_class
            }),
        )
        .await;
    let load_val = match load_res {
        Ok(v) => v,
        Err(e) => {
            state.bridge.unload_worker(&trust_origin).await;
            if had_backup_jar {
                let _ = std::fs::rename(&backup_jar, &jar_path);
            } else {
                let _ = std::fs::remove_file(&jar_path);
            }
            if had_backup_meta {
                let _ = std::fs::rename(&backup_meta, &meta_path);
            } else {
                let _ = std::fs::remove_file(&meta_path);
            }
            let _ = std::fs::remove_file(&apk_path);
            return Err(e);
        }
    };

    let cached_apk = ext_dir.join(format!("{safe_pkg}.apk"));
    let _ = std::fs::copy(&apk_path, &cached_apk);
    let _ = std::fs::remove_file(&apk_path);

    let sources: Vec<RepoSource> = if !entry.sources.is_empty() {
        entry.sources
    } else {
        load_val
            .get("sources")
            .and_then(|v| v.as_array())
            .map(|arr| {
                arr.iter()
                    .filter_map(|s| {
                        let id = s.get("id")?.as_str()?.to_string();
                        let name = s.get("name").and_then(|v| v.as_str()).unwrap_or(&entry.name).to_string();
                        let lang = s.get("lang").and_then(|v| v.as_str()).unwrap_or("all").to_string();
                        let base_url = s.get("baseUrl").and_then(|v| v.as_str()).unwrap_or("").to_string();
                        let supports_latest = s.get("supportsLatest").and_then(|v| v.as_bool());
                        Some(RepoSource { id, name, lang, base_url, supports_latest })
                    })
                    .collect::<Vec<_>>()
            })
            .unwrap_or_default()
    };

    // Persist local icon so Fontes/Busca/Favoritos/Historico NEVER fall back to generic icon.
    // Inside Linux Bubblewrap, ApkConverter sees out_dir as `/out`, so map `/out/<file>` back to `ext_dir/<file>`!
    let icons_dir = state.data_root.join("icons");
    let _ = std::fs::create_dir_all(&icons_dir);
    // Clean any stale icon from a previous version of this package
    for old_ext in ["png", "webp", "jpg", "jpeg"] {
        let old_p = icons_dir.join(format!("{safe_pkg}.{old_ext}"));
        if old_p.is_file() {
            let _ = std::fs::remove_file(old_p);
        }
    }
    let mut persisted_icon_path = String::new();
    if let Some(ref extracted) = meta.icon_path {
        let mapped = if let Some(rel) = extracted.strip_prefix("/out/") {
            ext_dir.join(rel)
        } else {
            PathBuf::from(extracted)
        };
        let fallback_name = PathBuf::from(extracted)
            .file_name()
            .map(|n| ext_dir.join(n));
        let ep = if mapped.is_file() {
            Some(mapped)
        } else {
            fallback_name.filter(|p| p.is_file())
        };
        if let Some(src_icon) = ep {
            let ext_suffix = src_icon.extension().and_then(|e| e.to_str()).unwrap_or("png");
            let dest = icons_dir.join(format!("{safe_pkg}.{ext_suffix}"));
            if std::fs::copy(&src_icon, &dest).is_ok() {
                persisted_icon_path = dest.to_string_lossy().to_string();
            }
        }
    }
    if persisted_icon_path.is_empty() && !entry.icon_url.is_empty() {
        let cache_dir = state.data_root.join("cache").join("icons");
        if let Ok(data_url) = fetch_icon_data_url_cached(&entry.icon_url, Some(&cache_dir), 15).await {
            if let Some((header, b64)) = data_url.split_once(",") {
                use base64::Engine;
                if let Ok(raw_bytes) = base64::engine::general_purpose::STANDARD.decode(b64) {
                    let ext_suffix = if header.contains("webp") { "webp" } else { "png" };
                    let dest = icons_dir.join(format!("{safe_pkg}.{ext_suffix}"));
                    if std::fs::write(&dest, raw_bytes).is_ok() {
                        persisted_icon_path = dest.to_string_lossy().to_string();
                    }
                }
            }
        }
    }

    let resolved_media = infer_extension_media_type(&meta.package_name, &repo_url, &meta.extension_class, &entry.media_type);
    let resolved_nsfw = meta.nsfw != 0 || meta.content_warning >= 2 || entry.is_nsfw;
    let installed = InstalledExtension {
        pkg_name: meta.package_name,
        name: entry.name,
        version_name: if meta.version_name.is_empty() {
            entry.version_name
        } else {
            meta.version_name
        },
        version_code: entry.version_code.max(meta.version_code),
        apk_sha256: if meta.apk_sha256.is_empty() {
            apk_sha
        } else {
            meta.apk_sha256
        },
        trust_origin,
        jar_path: jar_path.to_string_lossy().to_string(),
        ext_class: meta.extension_class,
        repo_url,
        icon_url: entry.icon_url,
        icon_path: persisted_icon_path,
        media_type: resolved_media,
        is_nsfw: resolved_nsfw,
        bridge_sha256: if !state.bridge.current_bridge_sha256().is_empty() {
            state.bridge.current_bridge_sha256()
        } else {
            meta.bridge_sha256
        },
        converter_version: meta.converter_version.max(3),
        signature_sha256: meta.signing_cert_sha256,
        is_debuggable: meta.is_debuggable,
        install_origin: "repo".into(),
        sources,
        installed_at: chrono::Utc::now().to_rfc3339(),
    };
    if let Err(db_err) = state.db.upsert_extension(&installed) {
        if had_backup_jar {
            let _ = std::fs::rename(&backup_jar, &jar_path);
        } else {
            let _ = std::fs::remove_file(&jar_path);
        }
        if had_backup_meta {
            let _ = std::fs::rename(&backup_meta, &meta_path);
        } else {
            let _ = std::fs::remove_file(&meta_path);
        }
        return Err(db_err);
    }
    let _ = std::fs::remove_file(&backup_jar);
    let _ = std::fs::remove_file(&backup_meta);
    Ok(installed)
}

#[tauri::command]
async fn import_local_extension(
    state: State<'_, AppState>,
    file_path: String,
    media_type: Option<String>,
) -> Result<InstalledExtension, String> {
    let src = PathBuf::from(file_path.trim());
    if !src.is_file() {
        return Err(format!("Arquivo não encontrado: {}", src.display()));
    }
    let ext_lower = src
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    let forced_media = media_type.unwrap_or_default().to_ascii_lowercase();

    if ext_lower == "js" || forced_media == "novel" {
        const MAX_NOVEL_JS_BYTES: u64 = 8 * 1024 * 1024;
        let meta_fs = std::fs::metadata(&src).map_err(|e| format!("Erro lendo metadados do JS: {e}"))?;
        if meta_fs.len() > MAX_NOVEL_JS_BYTES {
            return Err("Plugin JS local excede o limite de segurança (8 MB).".into());
        }
        let bytes = std::fs::read(&src).map_err(|e| format!("Erro lendo plugin JS: {e}"))?;
        validate_novel_js_bytes(&bytes)?;
        use sha2::{Digest, Sha256};
        let js_sha = hex::encode(Sha256::digest(&bytes));
        let stem = src
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("local_novel")
            .chars()
            .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
            .collect::<String>();
        let js_text = String::from_utf8_lossy(&bytes);
        let extract_field = |key: &str| -> Option<String> {
            for line in js_text.lines() {
                let t = line.trim();
                let t = t.strip_prefix("this.").unwrap_or(t);
                let Some(rest) = t.strip_prefix(key) else {
                    continue;
                };
                let rest = rest.trim_start();
                let Some(rest) = rest.strip_prefix(':').or_else(|| rest.strip_prefix('=')) else {
                    continue;
                };
                let rest = rest.trim_start();
                let quote = match rest.chars().next() {
                    Some(q @ ('"' | '\'' | '`')) => q,
                    _ => continue,
                };
                let inner = &rest[quote.len_utf8()..];
                if let Some(end) = inner.find(quote) {
                    let val = inner[..end].trim();
                    if !val.is_empty() {
                        return Some(val.to_string());
                    }
                }
            }
            None
        };
        let raw_ext_id = extract_field("id").unwrap_or_else(|| stem.clone());
        let ext_id: String = raw_ext_id
            .chars()
            .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
            .collect();
        let ext_id = if ext_id.is_empty() { stem.clone() } else { ext_id };
        let pkg_name = format!("novel.{ext_id}");
        let _pkg_guard = acquire_pkg_lock(&state, &pkg_name).await;
        if let Ok(existing) = state.db.get_extension(&pkg_name) {
            if existing.install_origin != "manual_local" {
                return Err(format!(
                    "SIGNATURE_CONFLICT::Já existe a versão oficial instalada para \"{}\". Remova a versão instalada manualmente antes de importar este plugin local.",
                    existing.name
                ));
            }
        }
        let trust_origin = format!("local:{pkg_name}");
        let origin_hash = BridgeManager::origin_hash(&trust_origin);
        let ext_dir = state.bridge.ext_jars_dir(&origin_hash);
        std::fs::create_dir_all(&ext_dir).map_err(|e| format!("Erro criando dir ext: {e}"))?;
        let nonce = chrono::Utc::now().timestamp_nanos_opt().unwrap_or(0);
        let dest_js = ext_dir.join(format!("{ext_id}.js"));
        let staging_js = ext_dir.join(format!("{ext_id}.staging.{nonce}.js"));
        let backup_js = ext_dir.join(format!("{ext_id}.bak.{nonce}.js"));
        std::fs::write(&staging_js, &bytes).map_err(|e| format!("Erro salvando staging JS: {e}"))?;
        state.bridge.unload_worker("__novel_rhino__").await;
        let had_backup = if dest_js.is_file() {
            let _ = std::fs::remove_file(&backup_js);
            std::fs::rename(&dest_js, &backup_js).is_ok()
        } else {
            false
        };
        if let Err(e) = std::fs::rename(&staging_js, &dest_js) {
            if had_backup {
                let _ = std::fs::rename(&backup_js, &dest_js);
            }
            let _ = std::fs::remove_file(&staging_js);
            return Err(format!("Swap atômico do plugin JS local falhou: {e}"));
        }
        let ext_name = extract_field("name").unwrap_or_else(|| ext_id.clone());
        let ext_site = extract_field("site").unwrap_or_default();
        let ext_lang = extract_field("lang").unwrap_or_else(|| "all".into());
        let installed = InstalledExtension {
            pkg_name: pkg_name.clone(),
            name: ext_name.clone(),
            version_name: "local-dev".into(),
            version_code: 0,
            apk_sha256: js_sha,
            trust_origin,
            jar_path: dest_js.to_string_lossy().to_string(),
            ext_class: "novel-js".into(),
            repo_url: "local://manual".into(),
            icon_url: String::new(),
            icon_path: String::new(),
            media_type: "novel".into(),
            is_nsfw: false,
            bridge_sha256: state.bridge.current_bridge_sha256(),
            converter_version: 3,
            signature_sha256: String::new(),
            is_debuggable: true,
            install_origin: "manual_local".into(),
            sources: vec![RepoSource {
                id: crate::repo::compute_novel_source_id(&ext_id, &ext_lang).to_string(),
                name: ext_name,
                lang: ext_lang,
                base_url: ext_site,
                supports_latest: Some(true),
            }],
            installed_at: chrono::Utc::now().to_rfc3339(),
        };
        if let Err(db_err) = state.db.upsert_extension(&installed) {
            if had_backup {
                let _ = std::fs::rename(&backup_js, &dest_js);
            } else {
                let _ = std::fs::remove_file(&dest_js);
            }
            return Err(db_err);
        }
        let _ = std::fs::remove_file(&backup_js);
        return Ok(installed);
    }

    if ext_lower != "apk" {
        return Err("Formato não suportado. Selecione um arquivo .apk (Mangá/Anime) ou .js (Light Novel).".into());
    }
    if !state.bridge.sandbox.available {
        return Err(format!(
            "Execução de extensões bloqueada (fail-closed): {}",
            state.bridge.sandbox.detail
        ));
    }
    let res = state.bridge.ensure_resources()?;
    let res = &res;
    let stem = src
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("local_ext")
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
        .collect::<String>();
    let nonce = chrono::Utc::now().timestamp_nanos_opt().unwrap_or(0);
    let tmp_dir = state.data_root.join("tmp").join(format!("manual_{stem}_{nonce}"));
    std::fs::create_dir_all(&tmp_dir).map_err(|e| format!("Erro criando tmp: {e}"))?;
    let local_apk = tmp_dir.join("manual.apk");
    std::fs::copy(&src, &local_apk).map_err(|e| format!("Erro copiando APK: {e}"))?;
    let jar_name = format!("{stem}.jar");
    let meta_name = format!("{stem}.meta.json");

    #[cfg(target_os = "windows")]
    {
        let res_c = res.clone();
        let apk_c = local_apk.clone();
        let ext_c = tmp_dir.clone();
        let jn = jar_name.clone();
        let mn = meta_name.clone();
        let conv = tokio::task::spawn_blocking(move || {
            crate::win_appcontainer::run_convert_in_appcontainer(&res_c, &apk_c, &ext_c, &jn, &mn)
        })
        .await
        .map_err(|e| format!("Falha thread conversão AppContainer: {e}"))?;
        conv?;
    }
    #[cfg(not(target_os = "windows"))]
    {
        let mut cmd = build_convert_command(res, &state.bridge.sandbox, &local_apk, &tmp_dir, &jar_name, &meta_name)?;
        cmd.stdout(Stdio::piped()).stderr(Stdio::piped());
        let out = cmd.output().await.map_err(|e| format!("Falha conversor local: {e}"))?;
        if !out.status.success() {
            let _ = std::fs::remove_dir_all(&tmp_dir);
            return Err(format!("Conversão falhou: {}", String::from_utf8_lossy(&out.stderr).chars().take(300).collect::<String>()));
        }
    }
    let meta_raw = std::fs::read_to_string(tmp_dir.join(&meta_name)).map_err(|e| {
        let _ = std::fs::remove_dir_all(&tmp_dir);
        format!("Metadados ausentes: {e}")
    })?;
    let meta: ConvertedMeta = serde_json::from_str(&meta_raw).map_err(|e| {
        let _ = std::fs::remove_dir_all(&tmp_dir);
        format!("Metadados inválidos: {e}")
    })?;
    let _pkg_guard = acquire_pkg_lock(&state, &meta.package_name).await;
    if let Ok(existing) = state.db.get_extension(&meta.package_name) {
        let same_sig = !existing.signature_sha256.is_empty()
            && !meta.signing_cert_sha256.is_empty()
            && existing.signature_sha256.eq_ignore_ascii_case(&meta.signing_cert_sha256);
        if !same_sig || existing.is_debuggable != meta.is_debuggable {
            let _ = std::fs::remove_dir_all(&tmp_dir);
            return Err(format!(
                "SIGNATURE_CONFLICT::Já existe outra versão instalada para \"{}\". Remova a versão instalada manualmente antes de importar este APK.",
                meta.package_name
            ));
        }
    }
    let trust_origin = format!("local:{}", meta.package_name);
    let origin_hash = BridgeManager::origin_hash(&trust_origin);
    let ext_dir = state.bridge.ext_jars_dir(&origin_hash);
    std::fs::create_dir_all(&ext_dir).map_err(|e| {
        let _ = std::fs::remove_dir_all(&tmp_dir);
        format!("Erro criando dir ext: {e}")
    })?;
    let safe_pkg: String = meta
        .package_name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
        .collect();
    let final_jar = ext_dir.join(format!("{safe_pkg}.jar"));
    let final_meta = ext_dir.join(format!("{safe_pkg}.meta.json"));
    let staging_jar = ext_dir.join(format!("{safe_pkg}.staging.{nonce}.jar"));
    let staging_meta = ext_dir.join(format!("{safe_pkg}.staging.{nonce}.meta.json"));
    let backup_jar = ext_dir.join(format!("{safe_pkg}.bak.{nonce}.jar"));
    let backup_meta = ext_dir.join(format!("{safe_pkg}.bak.{nonce}.meta.json"));
    std::fs::copy(tmp_dir.join(&jar_name), &staging_jar).map_err(|e| {
        let _ = std::fs::remove_dir_all(&tmp_dir);
        format!("Erro copiando jar staging: {e}")
    })?;
    std::fs::copy(tmp_dir.join(&meta_name), &staging_meta).map_err(|e| {
        let _ = std::fs::remove_file(&staging_jar);
        let _ = std::fs::remove_dir_all(&tmp_dir);
        format!("Erro copiando meta staging: {e}")
    })?;
    state.bridge.unload_worker(&trust_origin).await;
    let had_backup_jar = if final_jar.is_file() {
        let _ = std::fs::remove_file(&backup_jar);
        std::fs::rename(&final_jar, &backup_jar).is_ok()
    } else {
        false
    };
    let had_backup_meta = if final_meta.is_file() {
        let _ = std::fs::remove_file(&backup_meta);
        std::fs::rename(&final_meta, &backup_meta).is_ok()
    } else {
        false
    };
    if let Err(e) = std::fs::rename(&staging_jar, &final_jar) {
        if had_backup_jar {
            let _ = std::fs::rename(&backup_jar, &final_jar);
        }
        if had_backup_meta {
            let _ = std::fs::rename(&backup_meta, &final_meta);
        }
        let _ = std::fs::remove_file(&staging_jar);
        let _ = std::fs::remove_file(&staging_meta);
        let _ = std::fs::remove_dir_all(&tmp_dir);
        return Err(format!("Swap atômico do APK local falhou: {e}"));
    }
    let _ = std::fs::rename(&staging_meta, &final_meta);
    let _ = std::fs::copy(&local_apk, ext_dir.join(format!("{safe_pkg}.apk")));
    let _ = std::fs::remove_dir_all(&tmp_dir);

    let resolved_media = if forced_media == "anime" || forced_media == "manga" {
        forced_media
    } else {
        infer_extension_media_type(&meta.package_name, "local://manual", &meta.extension_class, "manga")
    };
    let resolved_name = state
        .db
        .load_repo_catalog_caches(Some(&resolved_media))
        .ok()
        .and_then(|cats| {
            cats.into_iter().find_map(|raw| {
                serde_json::from_str::<RepoCatalog>(&raw).ok().and_then(|cat| {
                    cat.extensions
                        .into_iter()
                        .find(|e| e.pkg_name == meta.package_name)
                        .map(|e| e.name)
                })
            })
        })
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| meta.package_name.rsplit('.').next().unwrap_or(&meta.package_name).to_string());
    let final_jar_name = format!("{safe_pkg}.jar");
    let local_sources = if state.bridge.sandbox.available {
        fetch_sources_from_bridge(
            &state,
            &trust_origin,
            &final_jar_name,
            &final_jar,
            &meta.package_name,
            &meta.extension_class,
            &resolved_name,
        )
        .await
    } else {
        vec![]
    };
    let installed = InstalledExtension {
        pkg_name: meta.package_name.clone(),
        name: resolved_name,
        version_name: meta.version_name,
        version_code: meta.version_code,
        apk_sha256: meta.apk_sha256,
        trust_origin,
        jar_path: final_jar.to_string_lossy().to_string(),
        ext_class: meta.extension_class,
        repo_url: "local://manual".into(),
        icon_url: String::new(),
        icon_path: String::new(),
        media_type: resolved_media,
        is_nsfw: meta.nsfw != 0 || meta.content_warning >= 2,
        bridge_sha256: state.bridge.current_bridge_sha256(),
        converter_version: meta.converter_version.max(3),
        signature_sha256: meta.signing_cert_sha256,
        is_debuggable: meta.is_debuggable,
        install_origin: "manual_local".into(),
        sources: local_sources,
        installed_at: chrono::Utc::now().to_rfc3339(),
    };
    if let Err(db_err) = state.db.upsert_extension(&installed) {
        if had_backup_jar {
            let _ = std::fs::rename(&backup_jar, &final_jar);
        } else {
            let _ = std::fs::remove_file(&final_jar);
        }
        if had_backup_meta {
            let _ = std::fs::rename(&backup_meta, &final_meta);
        } else {
            let _ = std::fs::remove_file(&final_meta);
        }
        return Err(db_err);
    }
    let _ = std::fs::remove_file(&backup_jar);
    let _ = std::fs::remove_file(&backup_meta);
    Ok(installed)
}

#[tauri::command]
async fn remove_extension(state: State<'_, AppState>, pkg_name: String) -> Result<(), String> {
    let _pkg_guard = acquire_pkg_lock(&state, &pkg_name).await;
    let safe_pkg: String = pkg_name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
        .collect();
    if let Ok(ext) = state.db.get_extension(&pkg_name) {
        // Unload active JVM worker BEFORE deleting files so Windows never fails with sharing violation.
        if ext.media_type.eq_ignore_ascii_case("novel") || ext.ext_class == "novel-js" {
            state.bridge.unload_worker("__novel_rhino__").await;
        } else if !ext.trust_origin.is_empty() {
            state.bridge.unload_worker(&ext.trust_origin).await;
        }
        let jar_p = std::path::PathBuf::from(&ext.jar_path);
        remove_file_retry(&jar_p).await;
        if let Some(parent) = jar_p.parent() {
            remove_file_retry(&parent.join(format!("{safe_pkg}.meta.json"))).await;
            remove_file_retry(&parent.join(format!("{safe_pkg}.apk"))).await;
            for old_ext in ["png", "webp", "jpg", "jpeg"] {
                remove_file_retry(&parent.join(format!("{safe_pkg}.icon.{old_ext}"))).await;
            }
        }
        if !ext.icon_path.is_empty() {
            remove_file_retry(std::path::Path::new(&ext.icon_path)).await;
        }
    }
    let icons_dir = state.data_root.join("icons");
    for old_ext in ["png", "webp", "jpg", "jpeg"] {
        remove_file_retry(&icons_dir.join(format!("{safe_pkg}.{old_ext}"))).await;
    }
    state.db.remove_extension(&pkg_name)
}

fn reconvert_lock_for(pkg_name: &str) -> std::sync::Arc<tokio::sync::Mutex<()>> {
    static LOCKS: std::sync::OnceLock<
        std::sync::Mutex<std::collections::HashMap<String, std::sync::Arc<tokio::sync::Mutex<()>>>>,
    > = std::sync::OnceLock::new();
    let map = LOCKS.get_or_init(|| std::sync::Mutex::new(std::collections::HashMap::new()));
    let mut guard = map.lock().unwrap_or_else(|e| e.into_inner());
    guard
        .entry(pkg_name.to_string())
        .or_insert_with(|| std::sync::Arc::new(tokio::sync::Mutex::new(())))
        .clone()
}

fn error_suggests_reconvert(msg: &str) -> bool {
    msg.contains("[SOURCE_INCOMPATIBLE_RUNTIME]")
        || msg.contains("java.lang.VerifyError")
        || msg.contains("VerifyError")
        || msg.contains("java.lang.LinkageError")
        || msg.contains("Bad <init> method call")
}

async fn maybe_auto_reconvert_extension(state: &AppState, ext: InstalledExtension) -> InstalledExtension {
    maybe_auto_reconvert_extension_inner(state, ext, false).await.0
}

async fn maybe_auto_reconvert_extension_inner(
    state: &AppState,
    ext: InstalledExtension,
    force: bool,
) -> (InstalledExtension, bool) {
    let cur_sha = state.bridge.current_bridge_sha256();
    if cur_sha.is_empty() {
        return (ext, false);
    }
    if !force && ext.bridge_sha256 == cur_sha && ext.converter_version >= 3 {
        return (ext, false);
    }
    let pkg_lock = reconvert_lock_for(&ext.pkg_name);
    let _guard = pkg_lock.lock().await;
    // Double-check DB inside per-package lock so concurrent callers don't reconvert twice.
    let mut ext = state.db.get_extension(&ext.pkg_name).unwrap_or(ext);
    if !force && ext.bridge_sha256 == cur_sha && ext.converter_version >= 3 {
        return (ext, false);
    }
    let Some(res) = state.bridge.current_resources() else {
        return (ext, false);
    };
    let res = &res;
    let jar_path = PathBuf::from(&ext.jar_path);
    let Some(ext_dir) = jar_path.parent() else {
        return (ext, false);
    };
    let safe_pkg: String = ext
        .pkg_name
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
        .collect();
    let cached_apk = ext_dir.join(format!("{safe_pkg}.apk"));
    let mut downloaded_fallback = false;
    let apk_to_use = if cached_apk.is_file() {
        Some(cached_apk.clone())
    } else {
        // Fallback: re-download APK from cached catalog if user installed prior to APK caching
        let catalogs = state.db.load_repo_catalog_caches(None).unwrap_or_default();
        let mut found_url = None;
        for raw in catalogs {
            if let Ok(cat) = serde_json::from_str::<RepoCatalog>(&raw) {
                if !ext.repo_url.is_empty() && !cat.repo_url.is_empty() && cat.repo_url != ext.repo_url {
                    continue;
                }
                if let Some(entry) = cat.extensions.into_iter().find(|e| e.pkg_name == ext.pkg_name) {
                    if !entry.apk_url.is_empty() && crate::repo::validate_repo_url(&entry.apk_url).is_ok() {
                        found_url = Some(entry.apk_url);
                        break;
                    }
                }
            }
        }
        if let Some(url) = found_url {
            let timeout = std::env::var("NOX_HTTP_TIMEOUT_SEC")
                .ok()
                .and_then(|v| v.parse::<u64>().ok())
                .unwrap_or(30);
            if download_apk_to_file(&url, &cached_apk, timeout).await.is_ok() {
                downloaded_fallback = true;
                Some(cached_apk.clone())
            } else {
                None
            }
        } else {
            None
        }
    };
    let Some(apk_path) = apk_to_use else {
        return (ext, false);
    };
    let staging_jar_name = format!("{safe_pkg}.reconv.jar");
    let staging_meta_name = format!("{safe_pkg}.reconv.meta.json");
    let final_jar_name = jar_path
        .file_name()
        .and_then(|s| s.to_str())
        .map(|s| s.to_string())
        .unwrap_or_else(|| format!("{safe_pkg}.jar"));
    let final_meta_name = format!("{safe_pkg}.meta.json");

    #[cfg(target_os = "windows")]
    let conv_ok = {
        let res_c = res.clone();
        let apk_c = apk_path.clone();
        let ext_c = ext_dir.to_path_buf();
        let jn = staging_jar_name.clone();
        let mn = staging_meta_name.clone();
        tokio::task::spawn_blocking(move || {
            crate::win_appcontainer::run_convert_in_appcontainer(&res_c, &apk_c, &ext_c, &jn, &mn)
        })
        .await
        .map(|r| r.is_ok())
        .unwrap_or(false)
    };
    #[cfg(not(target_os = "windows"))]
    let conv_ok = {
        match build_convert_command(res, &state.bridge.sandbox, &apk_path, ext_dir, &staging_jar_name, &staging_meta_name) {
            Ok(mut cmd) => {
                cmd.stdout(Stdio::piped()).stderr(Stdio::piped());
                cmd.output().await.map(|o| o.status.success()).unwrap_or(false)
            }
            Err(_) => false,
        }
    };
    let staging_jar = ext_dir.join(&staging_jar_name);
    let staging_meta = ext_dir.join(&staging_meta_name);
    if !conv_ok || !staging_jar.is_file() {
        let _ = std::fs::remove_file(&staging_jar);
        let _ = std::fs::remove_file(&staging_meta);
        if downloaded_fallback {
            let _ = std::fs::remove_file(&cached_apk);
        }
        return (ext, false);
    }
    // Verify signing certificate matches previously installed extension before swapping JAR.
    if !ext.signature_sha256.is_empty() && ext.signature_sha256 != "NOVEL_REPO" {
        let cert_ok = std::fs::read_to_string(&staging_meta)
            .ok()
            .and_then(|s| serde_json::from_str::<serde_json::Value>(&s).ok())
            .and_then(|v| v.get("signingCertSha256").and_then(|x| x.as_str()).map(str::to_string))
            .map(|new_cert| new_cert.eq_ignore_ascii_case(&ext.signature_sha256))
            .unwrap_or(false);
        if !cert_ok {
            let _ = std::fs::remove_file(&staging_jar);
            let _ = std::fs::remove_file(&staging_meta);
            if downloaded_fallback {
                let _ = std::fs::remove_file(&cached_apk);
            }
            return (ext, false);
        }
    }
    state.bridge.unload_worker(&ext.trust_origin).await;
    let final_jar = ext_dir.join(&final_jar_name);
    let backup_jar = ext_dir.join(format!("{safe_pkg}.jar.bak"));
    let _ = std::fs::remove_file(&backup_jar);
    let had_bak = final_jar.is_file() && std::fs::rename(&final_jar, &backup_jar).is_ok();
    if std::fs::rename(&staging_jar, &final_jar).is_err() {
        if had_bak {
            let _ = std::fs::rename(&backup_jar, &final_jar);
        }
        let _ = std::fs::remove_file(&staging_meta);
        return (ext, false);
    }
    let _ = std::fs::rename(&staging_meta, ext_dir.join(&final_meta_name));
    let _ = std::fs::remove_file(&backup_jar);
    ext.bridge_sha256 = cur_sha.clone();
    ext.converter_version = 3;
    let _ = state.db.upsert_extension(&ext);
    (ext, true)
}

async fn call_ext(
    state: &AppState,
    pkg_name: &str,
    method: &str,
    params: Value,
) -> Result<Value, String> {
    call_ext_with_timeout(state, pkg_name, method, params, None).await
}

fn bridge_schicksal_push_mutex() -> &'static tokio::sync::Mutex<()> {
    static SLOT: std::sync::OnceLock<tokio::sync::Mutex<()>> = std::sync::OnceLock::new();
    SLOT.get_or_init(|| tokio::sync::Mutex::new(()))
}

fn last_pushed_schicksal_fingerprint() -> &'static std::sync::Mutex<Option<String>> {
    static SLOT: std::sync::OnceLock<std::sync::Mutex<Option<String>>> = std::sync::OnceLock::new();
    SLOT.get_or_init(|| std::sync::Mutex::new(None))
}

async fn push_schicksal_auth_to_bridge(
    state: &AppState,
    auth: Option<(&schicksal_auth::SchicksalSessionSecret, &schicksal_auth::SchicksalProfileMeta)>,
) {
    let gen_before = schicksal_auth::auth_generation().load(Ordering::SeqCst);
    let _guard = bridge_schicksal_push_mutex().lock().await;
    let Ok(ext) = state.db.get_extension(schicksal_auth::OFFICIAL_SCHICKSAL_PKG) else {
        return;
    };
    let Ok(jar_name) = BridgeManager::jar_filename(std::path::Path::new(&ext.jar_path)) else {
        return;
    };
    // Re-read vault/db if auth generation changed while waiting so stale push never overrides logout/switch.
    let gen_now = schicksal_auth::auth_generation().load(Ordering::SeqCst);
    let vault_dir = state.data_root.join("vault");
    let current_pair = if gen_now != gen_before {
        schicksal_auth::load_session_secret(&vault_dir, &state.db)
            .map(|s| (s, schicksal_auth::load_profile_meta(&state.db).unwrap_or_default()))
    } else {
        auth.map(|(s, m)| (s.clone(), m.clone()))
    };
    let (method, payload, next_fp) = match current_pair {
        Some((sec, meta)) => (
            "set_nox_host_auth",
            schicksal_auth::build_bridge_auth_payload(&sec, &meta),
            format!("on:{}:{}", sec.fingerprint(), meta.last_verified_epoch_ms),
        ),
        None => (
            "clear_nox_host_auth",
            json!({
                "sourceId": schicksal_auth::OFFICIAL_SCHICKSAL_SOURCE_ID,
                "baseUrl": schicksal_auth::schicksal_base_url(),
            }),
            "off".to_string(),
        ),
    };
    let ok = state
        .bridge
        .ensure_loaded_and_call_with_timeout(
            &ext.trust_origin,
            &jar_name,
            &ext.pkg_name,
            &ext.ext_class,
            method,
            payload,
            Some(12),
        )
        .await
        .is_ok();
    if ok && schicksal_auth::auth_generation().load(Ordering::SeqCst) == gen_now {
        if let Ok(mut g) = last_pushed_schicksal_fingerprint().lock() {
            *g = Some(next_fp);
        }
    }
}

async fn sync_schicksal_rotation_from_bridge(
    state: &AppState,
    trust_origin: &str,
    jar_name: &str,
    pkg_name: &str,
    ext_class: &str,
    expected_access_token: &str,
) {
    let res = state
        .bridge
        .ensure_loaded_and_call_with_timeout(
            trust_origin,
            jar_name,
            pkg_name,
            ext_class,
            "get_nox_host_auth",
            json!({}),
            Some(5),
        )
        .await;
    if let Ok(v) = res {
        let access = v.get("accessToken").and_then(|x| x.as_str()).unwrap_or("");
        let refresh = v.get("refreshToken").and_then(|x| x.as_str()).unwrap_or("");
        let exp = v.get("expiresAtEpochMs").and_then(|x| x.as_i64()).unwrap_or(0);
        let vault_dir = state.data_root.join("vault");
        if schicksal_auth::persist_rotated_from_bridge(
            &vault_dir,
            &state.db,
            expected_access_token,
            access,
            refresh,
            exp,
        )
        .await
        .unwrap_or(false)
        {
            if let Some(sec) = schicksal_auth::load_session_secret(&vault_dir, &state.db) {
                let meta = schicksal_auth::load_profile_meta(&state.db).unwrap_or_default();
                if let Ok(mut g) = last_pushed_schicksal_fingerprint().lock() {
                    *g = Some(format!("on:{}:{}", sec.fingerprint(), meta.last_verified_epoch_ms));
                }
            }
        }
    }
}

async fn call_ext_with_timeout(
    state: &AppState,
    pkg_name: &str,
    method: &str,
    params: Value,
    custom_timeout_sec: Option<u64>,
) -> Result<Value, String> {
    if pkg_name == "__novel_rhino__" {
        return state
            .bridge
            .call_rpc_with_timeout("__novel_rhino__", method, params, custom_timeout_sec)
            .await;
    }
    let ext = state.db.get_extension(pkg_name)?;
    let ext = maybe_auto_reconvert_extension(state, ext).await;
    let jar_name = BridgeManager::jar_filename(std::path::Path::new(&ext.jar_path))?;
    let is_schicksal_call = schicksal_auth::is_schicksal_source(pkg_name, "")
        && !matches!(
            method,
            "set_nox_host_auth"
                | "clear_nox_host_auth"
                | "get_nox_host_auth"
                | "fetch_cover"
                | "fetch_image"
                | "fetch_page_image"
        );
    let mut expected_schicksal_access: Option<String> = None;
    if is_schicksal_call {
        let _guard = bridge_schicksal_push_mutex().lock().await;
        let vault_dir = state.data_root.join("vault");
        let gen_now = schicksal_auth::auth_generation().load(Ordering::SeqCst);
        if let Some(sec) = schicksal_auth::load_session_secret(&vault_dir, &state.db) {
            expected_schicksal_access = Some(sec.access_token.clone());
            let meta = schicksal_auth::load_profile_meta(&state.db).unwrap_or_default();
            let fp = format!("on:{}:{}", sec.fingerprint(), meta.last_verified_epoch_ms);
            let needs_push = last_pushed_schicksal_fingerprint()
                .lock()
                .ok()
                .map(|g| g.as_deref() != Some(fp.as_str()))
                .unwrap_or(true);
            if needs_push {
                let payload = schicksal_auth::build_bridge_auth_payload(&sec, &meta);
                let ok = state
                    .bridge
                    .ensure_loaded_and_call_with_timeout(
                        &ext.trust_origin,
                        &jar_name,
                        &ext.pkg_name,
                        &ext.ext_class,
                        "set_nox_host_auth",
                        payload,
                        Some(10),
                    )
                    .await
                    .is_ok();
                if ok && schicksal_auth::auth_generation().load(Ordering::SeqCst) == gen_now {
                    if let Ok(mut g) = last_pushed_schicksal_fingerprint().lock() {
                        *g = Some(fp);
                    }
                }
            }
        }
    }
    let first_res = state
        .bridge
        .ensure_loaded_and_call_with_timeout(
            &ext.trust_origin,
            &jar_name,
            &ext.pkg_name,
            &ext.ext_class,
            method,
            params.clone(),
            custom_timeout_sec,
        )
        .await;
    if let Some(ref expected) = expected_schicksal_access {
        sync_schicksal_rotation_from_bridge(
            state,
            &ext.trust_origin,
            &jar_name,
            &ext.pkg_name,
            &ext.ext_class,
            expected,
        )
        .await;
    }
    match first_res {
        Ok(v) => Ok(v),
        Err(err) if error_suggests_reconvert(&err) => {
            let (reconv_ext, did_reconvert) = maybe_auto_reconvert_extension_inner(state, ext, true).await;
            if did_reconvert {
                let new_jar_name = BridgeManager::jar_filename(std::path::Path::new(&reconv_ext.jar_path))?;
                state
                    .bridge
                    .ensure_loaded_and_call_with_timeout(
                        &reconv_ext.trust_origin,
                        &new_jar_name,
                        &reconv_ext.pkg_name,
                        &reconv_ext.ext_class,
                        method,
                        params,
                        custom_timeout_sec,
                    )
                    .await
            } else {
                Err(err)
            }
        }
        Err(err) => Err(err),
    }
}

fn feed_timeout_ms_to_bridge_sec(timeout_ms: Option<u64>) -> Option<u64> {
    timeout_ms.map(|ms| ((ms.saturating_add(999)) / 1000).clamp(5, 130) + 2)
}

#[tauri::command]
async fn search_manga(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    query: String,
    page: i32,
    filters: Option<Value>,
    timeout_ms: Option<u64>,
) -> Result<Value, String> {
    let mut params = json!({ "sourceId": source_id, "query": query, "page": page });
    if let Some(f) = filters.filter(|v| v.is_array()) {
        params["filters"] = f;
    }
    let res = call_ext_with_timeout(
        &state,
        &pkg_name,
        "search_manga",
        params,
        feed_timeout_ms_to_bridge_sec(timeout_ms),
    )
    .await?;
    state.cache.record_category_event("catalog_lists", false, true, res.to_string().len() as u64);
    Ok(res)
}

fn session_cache_fingerprint(state: &AppState, pkg_name: &str) -> String {
    if pkg_name.is_empty() || pkg_name.starts_with("novel:") {
        return "none".to_string();
    }
    let Ok(ext) = state.db.get_extension(pkg_name) else {
        return "none".to_string();
    };
    let origin_hash = BridgeManager::origin_hash(&ext.trust_origin);
    let ck_path = state
        .bridge
        .sandbox_data_dir(&origin_hash)
        .join("files")
        .join("cookies.json");
    match std::fs::metadata(ck_path) {
        Ok(m) if m.is_file() && m.len() > 40 => {
            let mtime = m
                .modified()
                .ok()
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_secs())
                .unwrap_or(0);
            format!("{mtime}:{}", m.len())
        }
        _ => "none".to_string(),
    }
}

fn is_session_or_challenge_error(err: &str) -> bool {
    let low = err.to_ascii_lowercase();
    low.contains("source_cloudflare_interactive")
        || low.contains("auth_or_challenge_required")
        || low.contains("cloudflare")
        || low.contains("turnstile")
        || low.contains("captcha")
        || low.contains("http 401")
        || low.contains("http error 401")
        || low.contains("http 403")
        || low.contains("http error 403")
}

#[tauri::command]
async fn manga_popular(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    page: i32,
    force_refresh: Option<bool>,
    timeout_ms: Option<u64>,
) -> Result<Value, String> {
    let fp = session_cache_fingerprint(&state, &pkg_name);
    let cache_key = GlobalCacheManager::hash_key(
        "manga_popular",
        &format!("{pkg_name}\n{source_id}\n{page}\n{fp}"),
    );
    let params = json!({ "sourceId": source_id, "page": page });
    call_with_metadata_cache_swr_timeout(
        &app,
        &state,
        &cache_key,
        "manga_popular",
        "catalog_lists",
        META_TTL_CATALOG_SEC,
        force_refresh.unwrap_or(false),
        pkg_name,
        "manga_popular",
        params,
        feed_timeout_ms_to_bridge_sec(timeout_ms),
    )
    .await
}

#[tauri::command]
async fn manga_latest(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    page: i32,
    force_refresh: Option<bool>,
    timeout_ms: Option<u64>,
) -> Result<Value, String> {
    let fp = session_cache_fingerprint(&state, &pkg_name);
    let cache_key = GlobalCacheManager::hash_key(
        "manga_latest",
        &format!("{pkg_name}\n{source_id}\n{page}\n{fp}"),
    );
    let params = json!({ "sourceId": source_id, "page": page });
    call_with_metadata_cache_swr_timeout(
        &app,
        &state,
        &cache_key,
        "manga_latest",
        "catalog_lists",
        META_TTL_CATALOG_SEC,
        force_refresh.unwrap_or(false),
        pkg_name,
        "manga_latest",
        params,
        feed_timeout_ms_to_bridge_sec(timeout_ms),
    )
    .await
}

#[tauri::command]
async fn get_source_filters(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    media_type: String,
) -> Result<Value, String> {
    call_ext(&state, &pkg_name, "get_filters", json!({ "sourceId": source_id, "mediaType": media_type })).await
}

const META_TTL_DETAILS_SEC: i64 = 21600;
const META_TTL_CHAPTERS_SEC: i64 = 3600;
const META_TTL_CATALOG_SEC: i64 = 300;

async fn call_with_metadata_cache_swr(
    app: &tauri::AppHandle,
    state: &AppState,
    cache_key: &str,
    kind: &str,
    metric_cat: &str,
    ttl_sec: i64,
    force_refresh: bool,
    pkg_name: String,
    method: &'static str,
    params: Value,
) -> Result<Value, String> {
    call_with_metadata_cache_swr_timeout(
        app,
        state,
        cache_key,
        kind,
        metric_cat,
        ttl_sec,
        force_refresh,
        pkg_name,
        method,
        params,
        None,
    )
    .await
}

#[allow(clippy::too_many_arguments)]
async fn call_with_metadata_cache_swr_timeout(
    app: &tauri::AppHandle,
    state: &AppState,
    cache_key: &str,
    kind: &str,
    metric_cat: &str,
    ttl_sec: i64,
    force_refresh: bool,
    pkg_name: String,
    method: &'static str,
    params: Value,
    custom_timeout_sec: Option<u64>,
) -> Result<Value, String> {
    let cached = state.db.get_metadata_cache(cache_key).ok().flatten();
    if !force_refresh {
        if let Some((payload, fetched_at_ms, stored_ttl)) = &cached {
            let age_sec = (chrono::Utc::now().timestamp_millis() - *fetched_at_ms).max(0) / 1000;
            let effective_ttl = if *stored_ttl > 0 { *stored_ttl } else { ttl_sec };
            if let Ok(parsed) = serde_json::from_str::<Value>(payload) {
                if !parsed.is_null() {
                    state.cache.record_category_event(metric_cat, true, false, payload.len() as u64);
                    if age_sec > effective_ttl {
                        // True SWR: return stale payload immediately and revalidate in background via singleflight.
                        let should_spawn = {
                            let mut flights = state.meta_in_flight.lock().await;
                            if flights.contains_key(cache_key) {
                                false
                            } else {
                                flights.insert(cache_key.to_string(), Arc::new(tokio::sync::Notify::new()));
                                true
                            }
                        };
                        if should_spawn {
                            let app_bg = app.clone();
                            let ck_bg = cache_key.to_string();
                            let kind_bg = kind.to_string();
                            let mc_bg = metric_cat.to_string();
                            tauri::async_runtime::spawn(async move {
                                let st_bg = tauri::Manager::state::<AppState>(&app_bg);
                                if let Ok(res) = call_ext(&st_bg, &pkg_name, method, params).await {
                                    if let Ok(payload_str) = serde_json::to_string(&res) {
                                        let _ = st_bg.db.set_metadata_cache(&ck_bg, &kind_bg, &payload_str, ttl_sec);
                                        st_bg.cache.record_category_event(&mc_bg, false, true, payload_str.len() as u64);
                                    }
                                }
                                let mut flights = st_bg.meta_in_flight.lock().await;
                                if let Some(n) = flights.remove(&ck_bg) {
                                    n.notify_waiters();
                                }
                            });
                        }
                    }
                    return Ok(parsed);
                }
            }
        }
    }

    // Cache miss or forced refresh: deduplicate concurrent cold fetches via singleflight.
    let (notify, is_leader) = {
        let mut flights = state.meta_in_flight.lock().await;
        if let Some(existing) = flights.get(cache_key) {
            (existing.clone(), false)
        } else {
            let n = Arc::new(tokio::sync::Notify::new());
            flights.insert(cache_key.to_string(), n.clone());
            (n, true)
        }
    };
    if !is_leader {
        notify.notified().await;
        if let Ok(Some((payload, _, _))) = state.db.get_metadata_cache(cache_key) {
            if let Ok(parsed) = serde_json::from_str::<Value>(&payload) {
                if !parsed.is_null() {
                    state.cache.record_category_event(metric_cat, true, false, payload.len() as u64);
                    return Ok(parsed);
                }
            }
        }
    }

    let res = call_ext_with_timeout(state, &pkg_name, method, params, custom_timeout_sec).await;
    if is_leader {
        let mut flights = state.meta_in_flight.lock().await;
        if let Some(n) = flights.remove(cache_key) {
            n.notify_waiters();
        }
    }
    match res {
        Ok(val) => {
            if !is_empty_catalog_payload(&val) {
                if let Ok(payload_str) = serde_json::to_string(&val) {
                    let _ = state.db.set_metadata_cache(cache_key, kind, &payload_str, ttl_sec);
                    state.cache.record_category_event(metric_cat, false, true, payload_str.len() as u64);
                }
            }
            Ok(val)
        }
        Err(err) => {
            if !force_refresh && !is_session_or_challenge_error(&err) {
                if let Some((payload, _, _)) = cached {
                    if let Ok(parsed) = serde_json::from_str::<Value>(&payload) {
                        if !parsed.is_null() {
                            state.cache.record_category_event(metric_cat, true, true, payload.len() as u64);
                            return Ok(parsed);
                        }
                    }
                }
            }
            Err(err)
        }
    }
}

async fn call_with_metadata_cache<F, Fut>(
    state: &AppState,
    cache_key: &str,
    kind: &str,
    metric_cat: &str,
    ttl_sec: i64,
    force_refresh: bool,
    fetcher: F,
) -> Result<Value, String>
where
    F: FnOnce() -> Fut,
    Fut: std::future::Future<Output = Result<Value, String>>,
{
    let cached = state.db.get_metadata_cache(cache_key).ok().flatten();
    if !force_refresh {
        if let Some((payload, fetched_at_ms, stored_ttl)) = &cached {
            let age_sec = (chrono::Utc::now().timestamp_millis() - *fetched_at_ms).max(0) / 1000;
            let effective_ttl = if *stored_ttl > 0 { *stored_ttl } else { ttl_sec };
            if age_sec <= effective_ttl {
                if let Ok(parsed) = serde_json::from_str::<Value>(payload) {
                    if !parsed.is_null() {
                        state.cache.record_category_event(metric_cat, true, false, payload.len() as u64);
                        return Ok(parsed);
                    }
                }
            }
        }
    }

    // Cache miss, expired entry, or forced refresh: deduplicate concurrent fetches via singleflight.
    let (notify, is_leader) = {
        let mut flights = state.meta_in_flight.lock().await;
        if let Some(existing) = flights.get(cache_key) {
            (existing.clone(), false)
        } else {
            let n = Arc::new(tokio::sync::Notify::new());
            flights.insert(cache_key.to_string(), n.clone());
            (n, true)
        }
    };
    if !is_leader {
        notify.notified().await;
        if let Ok(Some((payload, _, _))) = state.db.get_metadata_cache(cache_key) {
            if let Ok(parsed) = serde_json::from_str::<Value>(&payload) {
                if !parsed.is_null() {
                    state.cache.record_category_event(metric_cat, true, false, payload.len() as u64);
                    return Ok(parsed);
                }
            }
        }
    }

    let res = fetcher().await;
    if is_leader {
        let mut flights = state.meta_in_flight.lock().await;
        if let Some(n) = flights.remove(cache_key) {
            n.notify_waiters();
        }
    }
    match res {
        Ok(val) => {
            if let Ok(payload_str) = serde_json::to_string(&val) {
                let _ = state.db.set_metadata_cache(cache_key, kind, &payload_str, ttl_sec);
                state.cache.record_category_event(metric_cat, false, true, payload_str.len() as u64);
            }
            Ok(val)
        }
        Err(err) => {
            if let Some((payload, _, _)) = cached {
                if let Ok(parsed) = serde_json::from_str::<Value>(&payload) {
                    if !parsed.is_null() {
                        state.cache.record_category_event(metric_cat, true, true, payload.len() as u64);
                        return Ok(parsed);
                    }
                }
            }
            Err(err)
        }
    }
}

#[tauri::command]
async fn get_manga_details(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    manga_url: String,
    title: String,
    memo_json: Option<String>,
    force_refresh: Option<bool>,
) -> Result<Value, String> {
    let fp = session_cache_fingerprint(&state, &pkg_name);
    let cache_key = GlobalCacheManager::hash_key(
        "manga_details",
        &format!("{pkg_name}\n{source_id}\n{manga_url}\n{fp}"),
    );
    let mut params = json!({ "sourceId": source_id, "mangaUrl": manga_url, "title": title });
    if let Some(m) = memo_json.filter(|s| !s.is_empty()) {
        params["memoJson"] = json!(m);
    }
    call_with_metadata_cache_swr(
        &app,
        &state,
        &cache_key,
        "manga_details",
        "work_details",
        META_TTL_DETAILS_SEC,
        force_refresh.unwrap_or(false),
        pkg_name,
        "manga_details",
        params,
    )
    .await
}

#[tauri::command]
async fn get_chapter_list(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    manga_url: String,
    title: String,
    memo_json: Option<String>,
    force_refresh: Option<bool>,
) -> Result<Value, String> {
    let fp = session_cache_fingerprint(&state, &pkg_name);
    let cache_key = GlobalCacheManager::hash_key(
        "chapter_list",
        &format!("{pkg_name}\n{source_id}\n{manga_url}\n{fp}"),
    );
    let mut params = json!({ "sourceId": source_id, "mangaUrl": manga_url, "title": title });
    if let Some(m) = memo_json.filter(|s| !s.is_empty()) {
        params["memoJson"] = json!(m);
    }
    call_with_metadata_cache_swr(
        &app,
        &state,
        &cache_key,
        "chapter_list",
        "chapters_episodes",
        META_TTL_CHAPTERS_SEC,
        force_refresh.unwrap_or(false),
        pkg_name,
        "chapter_list",
        params,
    )
    .await
}

#[tauri::command]
async fn get_page_list(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    chapter_url: String,
    chapter_name: String,
    memo_json: Option<String>,
) -> Result<Value, String> {
    let mut params = json!({ "sourceId": source_id, "chapterUrl": chapter_url, "chapterName": chapter_name });
    if let Some(m) = memo_json.filter(|s| !s.is_empty()) {
        params["memoJson"] = json!(m);
    }
    call_ext(&state, &pkg_name, "page_list", params).await
}

#[tauri::command]
async fn fetch_page_image(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    page: PageInput,
) -> Result<PageImageDto, String> {
    use base64::Engine;
    let cache_key = GlobalCacheManager::hash_key(
        "page",
        &format!("{source_id}\n{}\n{}", page.url, page.image_url),
    );
    let page_url = page.url.clone();
    let img_url = page.image_url.clone();
    let p_idx = page.index;
    let blob = state
        .cache
        .get_or_fetch("pages", &cache_key, || {
            let st = &state;
            let pkg = pkg_name.clone();
            let sid = source_id.clone();
            async move {
                let val = call_ext(
                    st,
                    &pkg,
                    "fetch_image",
                    json!({
                        "sourceId": sid,
                        "index": p_idx,
                        "url": page_url,
                        "imageUrl": img_url,
                    }),
                )
                .await?;
                let mime = val.get("mime").and_then(|v| v.as_str()).unwrap_or("image/jpeg").to_string();
                let b64 = val.get("dataBase64").and_then(|v| v.as_str()).unwrap_or("");
                let bytes = base64::engine::general_purpose::STANDARD
                    .decode(b64)
                    .map_err(|e| format!("Imagem inválida: {e}"))?;
                Ok(CachedBlob { mime, bytes })
            }
        })
        .await?;
    let size = blob.bytes.len() as u64;
    Ok(PageImageDto {
        mime: blob.mime,
        size,
        image_url: page.image_url,
        data_base64: base64::engine::general_purpose::STANDARD.encode(blob.bytes),
    })
}

#[tauri::command]
async fn resolve_page_url(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    page: PageInput,
) -> Result<String, String> {
    use base64::Engine;
    let cache_key = GlobalCacheManager::hash_key(
        "page",
        &format!("{source_id}\n{}\n{}", page.url, page.image_url),
    );
    let page_url = page.url.clone();
    let img_url = page.image_url.clone();
    let p_idx = page.index;
    let _ = state
        .cache
        .get_or_fetch("pages", &cache_key, || {
            let st = &state;
            let pkg = pkg_name.clone();
            let sid = source_id.clone();
            async move {
                let val = call_ext(
                    st,
                    &pkg,
                    "fetch_image",
                    json!({
                        "sourceId": sid,
                        "index": p_idx,
                        "url": page_url,
                        "imageUrl": img_url,
                    }),
                )
                .await?;
                let mime = val.get("mime").and_then(|v| v.as_str()).unwrap_or("image/jpeg").to_string();
                let b64 = val.get("dataBase64").and_then(|v| v.as_str()).unwrap_or("");
                let bytes = base64::engine::general_purpose::STANDARD
                    .decode(b64)
                    .map_err(|e| format!("Imagem inválida: {e}"))?;
                Ok(CachedBlob { mime, bytes })
            }
        })
        .await?;
    Ok(media_proto_url("noxpage", &cache_key))
}

#[tauri::command]
fn get_reader_http_base(state: State<'_, AppState>) -> String {
    state.reader_http.base_url()
}

#[tauri::command]
async fn resolve_page_http(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    page: PageInput,
    max_slice_height: Option<u32>,
) -> Result<reader_http::ReaderPageRefDto, String> {
    use base64::Engine;
    let cache_key = GlobalCacheManager::hash_key(
        "page",
        &format!("{source_id}\n{}\n{}", page.url, page.image_url),
    );
    let page_url = page.url.clone();
    let img_url = page.image_url.clone();
    let p_idx = page.index;
    let _ = state
        .cache
        .get_or_fetch("pages", &cache_key, || {
            let st = &state;
            let pkg = pkg_name.clone();
            let sid = source_id.clone();
            async move {
                let val = call_ext(
                    st,
                    &pkg,
                    "fetch_image",
                    json!({
                        "sourceId": sid,
                        "index": p_idx,
                        "url": page_url,
                        "imageUrl": img_url,
                    }),
                )
                .await?;
                let mime = val.get("mime").and_then(|v| v.as_str()).unwrap_or("image/jpeg").to_string();
                let b64 = val.get("dataBase64").and_then(|v| v.as_str()).unwrap_or("");
                let bytes = base64::engine::general_purpose::STANDARD
                    .decode(b64)
                    .map_err(|e| format!("Imagem inválida: {e}"))?;
                Ok(CachedBlob { mime, bytes })
            }
        })
        .await?;
    let srv = state.reader_http.clone();
    let name = if page.url.is_empty() { format!("page_{p_idx}") } else { page.url };
    tokio::task::spawn_blocking(move || srv.build_page_ref(p_idx.max(0) as usize, name, &cache_key, max_slice_height))
        .await
        .map_err(|e| format!("Falha ao preparar página do leitor: {e}"))
}

#[tauri::command]
async fn open_offline_chapter_refs(
    state: State<'_, AppState>,
    path: String,
    max_slice_height: Option<u32>,
) -> Result<Vec<reader_http::ReaderPageRefDto>, String> {
    let srv = state.reader_http.clone();
    tokio::task::spawn_blocking(move || {
        let p = std::path::Path::new(&path);
        if !p.exists() {
            return Err(format!("Capítulo offline não encontrado: {}", p.display()));
        }
        let mut refs = Vec::new();
        let p_ext = p
            .extension()
            .and_then(|e| e.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        if p.is_file() && matches!(p_ext.as_str(), "cbz" | "zip") {
            let mtime = std::fs::metadata(p)
                .ok()
                .and_then(|m| m.modified().ok())
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_secs())
                .unwrap_or(0);
            let f = std::fs::File::open(p).map_err(|e| e.to_string())?;
            let mut zip = zip::ZipArchive::new(f).map_err(|e| format!("Arquivo CBZ/ZIP inválido: {e}"))?;
            let mut names = Vec::new();
            for i in 0..zip.len() {
                if let Ok(e) = zip.by_index(i) {
                    let n = e.name().to_string();
                    let ext = std::path::Path::new(&n)
                        .extension()
                        .and_then(|x| x.to_str())
                        .unwrap_or("");
                    if !e.is_dir() && reader_http::is_supported_image_ext(ext) && !n.contains("..") && !n.starts_with('/') && !n.contains('\\') {
                        names.push(n);
                    }
                }
            }
            names.sort_by(|a, b| nox_core_domain::natural_cmp(a, b));
            let cbz_pb = p.to_path_buf();
            for (idx, n) in names.into_iter().enumerate() {
                let key = GlobalCacheManager::hash_key("offline_cbz", &format!("{path}\n{mtime}\n{n}"));
                if let Some(cached) = srv.get_cached_offline_ref(idx, &n, &key) {
                    refs.push(cached);
                    continue;
                }
                let ext = std::path::Path::new(&n)
                    .extension()
                    .and_then(|x| x.to_str())
                    .unwrap_or("jpg");
                let mime = reader_http::mime_for_ext(ext).to_string();
                let src = reader_http::OfflinePageSource::CbzEntry {
                    path: cbz_pb.clone(),
                    entry_name: n.clone(),
                    mime,
                };
                let dto = srv.register_offline_page(idx, n.clone(), &key, src, max_slice_height, || {
                    zip.by_name(&n).ok()
                });
                refs.push(dto);
            }
            return Ok(refs);
        }
        if p.is_dir() {
            let mut files = Vec::new();
            for ent in std::fs::read_dir(p).map_err(|e| e.to_string())?.flatten() {
                let fp = ent.path();
                let ext = fp
                    .extension()
                    .and_then(|x| x.to_str())
                    .unwrap_or("")
                    .to_string();
                if fp.is_file() && reader_http::is_supported_image_ext(&ext) {
                    files.push(fp);
                }
            }
            files.sort_by(|a, b| {
                nox_core_domain::natural_cmp(
                    &a.file_name().unwrap_or_default().to_string_lossy(),
                    &b.file_name().unwrap_or_default().to_string_lossy(),
                )
            });
            for (idx, fp) in files.into_iter().enumerate() {
                let fname = fp.file_name().unwrap_or_default().to_string_lossy().into_owned();
                let mtime = std::fs::metadata(&fp)
                    .ok()
                    .and_then(|m| m.modified().ok())
                    .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                    .map(|d| d.as_secs())
                    .unwrap_or(0);
                let key = GlobalCacheManager::hash_key(
                    "offline_dir",
                    &format!("{}\n{mtime}", fp.display()),
                );
                if let Some(cached) = srv.get_cached_offline_ref(idx, &fname, &key) {
                    refs.push(cached);
                    continue;
                }
                let ext = fp.extension().and_then(|x| x.to_str()).unwrap_or("jpg");
                let mime = reader_http::mime_for_ext(ext).to_string();
                let src = reader_http::OfflinePageSource::File {
                    path: fp.clone(),
                    mime,
                };
                let dto = srv.register_offline_page(idx, fname, &key, src, max_slice_height, || {
                    std::fs::File::open(&fp).ok()
                });
                refs.push(dto);
            }
            return Ok(refs);
        }
        Err("Formato offline não suportado para leitura de páginas.".into())
    })
    .await
    .map_err(|e| format!("Falha ao abrir capítulo offline: {e}"))?
}

#[tauri::command]
fn trim_reader_ram_cache(state: State<'_, AppState>) {
    state.reader_http.trim_ram_cache();
}

#[tauri::command]
async fn fetch_cover_image(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    url: String,
) -> Result<PageImageDto, String> {
    use base64::Engine;
    let clean_url = url.trim();
    if clean_url.is_empty() {
        return Err("URL de capa vazia".into());
    }
    if let Some(k) = extract_cover_hash(clean_url) {
        if let Some(blob) = state.cache.get_sync("covers", k) {
            return Ok(PageImageDto {
                mime: blob.mime,
                size: blob.bytes.len() as u64,
                image_url: clean_url.to_string(),
                data_base64: base64::engine::general_purpose::STANDARD.encode(blob.bytes),
            });
        }
    }
    let cache_key = GlobalCacheManager::hash_key(&source_id, clean_url);
    let url_owned = clean_url.to_string();
    let blob = state
        .cache
        .get_or_fetch("covers", &cache_key, || {
            let st = &state;
            let pkg = pkg_name.clone();
            let sid = source_id.clone();
            let u = url_owned.clone();
            async move {
                let mt = st.db.get_extension(&pkg).ok().map(|e| e.media_type).unwrap_or_else(|| "manga".into());
                let val = call_ext(st, &pkg, "fetch_cover", json!({ "sourceId": sid, "url": u, "mediaType": mt })).await?;
                let mime = val.get("mime").and_then(|v| v.as_str()).unwrap_or("image/jpeg").to_string();
                let b64 = val.get("dataBase64").and_then(|v| v.as_str()).unwrap_or("");
                let bytes = base64::engine::general_purpose::STANDARD
                    .decode(b64)
                    .map_err(|e| format!("Capa inválida: {e}"))?;
                Ok(CachedBlob { mime, bytes })
            }
        })
        .await?;
    Ok(PageImageDto {
        mime: blob.mime,
        size: blob.bytes.len() as u64,
        image_url: clean_url.to_string(),
        data_base64: base64::engine::general_purpose::STANDARD.encode(blob.bytes),
    })
}

pub fn unwrap_disguised_segment(bytes: &[u8]) -> &[u8] {
    if bytes.len() < 188 * 3 {
        return bytes;
    }
    let looks_disguised = (bytes.len() >= 8 && &bytes[..8] == b"\x89PNG\r\n\x1a\n")
        || (bytes.len() >= 6 && (&bytes[..6] == b"GIF87a" || &bytes[..6] == b"GIF89a"))
        || (bytes.len() >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF);
    if !looks_disguised {
        return bytes;
    }
    let max_scan = bytes.len().saturating_sub(188 * 2 + 1).min(128 * 1024);
    for i in 0..=max_scan {
        if bytes[i] == 0x47 && bytes[i + 188] == 0x47 && bytes[i + 376] == 0x47 {
            return &bytes[i..];
        }
    }
    bytes
}

fn sandbox_has_cookies(state: &AppState, pkg_name: &str) -> bool {
    if pkg_name.is_empty() || pkg_name.starts_with("novel:") {
        return false;
    }
    let Ok(ext) = state.db.get_extension(pkg_name) else {
        return false;
    };
    let origin_hash = BridgeManager::origin_hash(&ext.trust_origin);
    let ck_path = state
        .bridge
        .sandbox_data_dir(&origin_hash)
        .join("files")
        .join("cookies.json");
    std::fs::metadata(ck_path)
        .map(|m| m.is_file() && m.len() > 40)
        .unwrap_or(false)
}

#[tauri::command]
async fn resolve_cover_url(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    url: String,
    thumb: Option<bool>,
    upgrade_if_better: Option<bool>,
    referer: Option<String>,
) -> Result<String, String> {
    use base64::Engine;
    let use_thumb = thumb.unwrap_or(false);
    let clean_url = url.trim();
    if clean_url.is_empty() {
        return Err("URL de capa vazia".into());
    }
    if let Some(key) = extract_cover_hash(clean_url) {
        if state.cache.has_key("covers", key) {
            return Ok(media_proto_url(if use_thumb { "noxthumb" } else { "noxcover" }, key));
        }
        return Err("Capa em cache local não encontrada".into());
    }
    if clean_url.starts_with("data:") {
        if let Some(nox_uri) = state.cache.offload_data_uri_cover(clean_url) {
            let k = nox_uri.trim_start_matches("noxcover://");
            return Ok(media_proto_url(if use_thumb { "noxthumb" } else { "noxcover" }, k));
        }
    }
    let cache_key = GlobalCacheManager::hash_key(&source_id, clean_url);
    let force_upgrade = upgrade_if_better.unwrap_or(false);
    if !force_upgrade && state.cache.has_key("covers", &cache_key) {
        state.cache.record_category_event("covers", true, false, 0);
        return Ok(media_proto_url(if use_thumb { "noxthumb" } else { "noxcover" }, &cache_key));
    }
    let explicit_referer = referer
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());
    let (ext_mt, source_base_url) = if pkg_name.is_empty() || pkg_name.starts_with("novel:") || source_id == "novel" || source_id == "streaming" {
        (
            if source_id == "streaming" { "streaming".to_string() } else { "novel".to_string() },
            explicit_referer.clone().unwrap_or_default(),
        )
    } else {
        state
            .db
            .get_extension(&pkg_name)
            .ok()
            .map(|e| {
                let b = explicit_referer
                    .clone()
                    .unwrap_or_else(|| {
                        e.sources
                            .iter()
                            .find(|s| s.id == source_id)
                            .or_else(|| e.sources.first())
                            .map(|s| s.base_url.clone())
                            .unwrap_or_default()
                    });
                (e.media_type, b)
            })
            .unwrap_or_else(|| ("manga".into(), explicit_referer.clone().unwrap_or_default()))
    };
    let bridge_only_key = format!("{pkg_name}:{source_id}");
    let has_cookies = sandbox_has_cookies(&state, &pkg_name);
    let is_bridge_only = has_cookies
        || state
            .bridge_only_cover_sources
            .lock()
            .map(|g| g.contains(&bridge_only_key))
            .unwrap_or(false);
    let is_direct_http_blocked = |err: &str| {
        err.contains("HTTP 401")
            || err.contains("HTTP 403")
            || err.contains("não-imagem")
            || err.contains("HTML")
    };
    let try_direct_http_cover = |cli: reqwest::Client, raw_target: String, src_base: String| async move {
        let target = if raw_target.starts_with("//") {
            format!("https:{raw_target}")
        } else {
            raw_target
        };
        let referer = if !src_base.trim().is_empty() {
            let trimmed = src_base.trim().trim_end_matches('/');
            format!("{trimmed}/")
        } else {
            url::Url::parse(&target)
                .ok()
                .and_then(|pu| pu.host_str().map(|h| format!("{}://{h}/", pu.scheme())))
                .unwrap_or_default()
        };
        let mut req = cli
            .get(&target)
            .timeout(std::time::Duration::from_secs(5))
            .header("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            .header("Accept", "image/avif,image/webp,image/png,image/*,*/*;q=0.8");
        if !referer.is_empty() {
            req = req.header("Referer", referer);
        }
        let resp = req.send().await.map_err(|e| e.to_string())?;
        if !resp.status().is_success() {
            return Err(format!("HTTP {}", resp.status()));
        }
        let raw_mime = resp
            .headers()
            .get("content-type")
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .split(';')
            .next()
            .unwrap_or("")
            .trim()
            .to_ascii_lowercase();
        if raw_mime.contains("text/html") || raw_mime.contains("application/json") || raw_mime.contains("text/plain") {
            return Err(format!("Conteúdo não-imagem para capa ({raw_mime})"));
        }
        if let Some(cl) = resp.content_length() {
            if cl > 20 * 1024 * 1024 {
                return Err("Capa excede limite de 20 MB".into());
            }
        }
        let bytes = resp.bytes().await.map_err(|e| e.to_string())?.to_vec();
        let mime = validate_cover_bytes(&bytes)?.to_string();
        Ok::<CachedBlob, String>(CachedBlob { mime, bytes })
    };

    if force_upgrade && state.cache.has_key("covers", &cache_key) {
        // Progressive upgrade: HTTP direct keep-alive first, fallback to JVM bridge, only replace when strictly higher res.
        let direct_opt = if !is_bridge_only {
            try_direct_http_cover(state.http_client.clone(), clean_url.to_string(), source_base_url.clone()).await
        } else {
            Err("bridge_only".into())
        };
        let fetched = match direct_opt {
            Ok(blob) => Some((blob.mime, blob.bytes)),
            Err(http_err) => {
                if is_direct_http_blocked(&http_err) {
                    if let Ok(mut g) = state.bridge_only_cover_sources.lock() {
                        g.insert(bridge_only_key.clone());
                    }
                }
                if pkg_name.is_empty() || pkg_name.starts_with("novel:") || source_id == "novel" || source_id == "streaming" {
                    None
                } else {
                    call_ext(&state, &pkg_name, "fetch_cover", json!({ "sourceId": source_id, "url": clean_url, "mediaType": ext_mt })).await.ok().and_then(|val| {
                        let b64 = val.get("dataBase64").and_then(|v| v.as_str()).unwrap_or("");
                        let bytes = base64::engine::general_purpose::STANDARD.decode(b64).ok()?;
                        let mime = validate_cover_bytes(&bytes).ok()?.to_string();
                        Some((mime, bytes))
                    })
                }
            }
        };
        let mut upgraded_version: Option<usize> = None;
        if let Some((mime, bytes)) = fetched {
            if state.cache.put_cover_if_higher_res(&cache_key, &mime, &bytes).unwrap_or(false) {
                upgraded_version = Some(bytes.len());
            }
        }
        let base_url = media_proto_url(if use_thumb { "noxthumb" } else { "noxcover" }, &cache_key);
        return Ok(match upgraded_version {
            Some(v) => format!("{base_url}?v={v}"),
            None => base_url,
        });
    }
    let url_owned = clean_url.to_string();
    let shared_http = state.http_client.clone();
    let bridge_only_set = state.bridge_only_cover_sources.clone();
    let _ = state
        .cache
        .get_or_fetch("covers", &cache_key, || {
            let st = &state;
            let pkg = pkg_name.clone();
            let sid = source_id.clone();
            let u = url_owned.clone();
            let cli = shared_http.clone();
            let src_base = source_base_url.clone();
            let mt = ext_mt.clone();
            let bo_key = bridge_only_key.clone();
            let bo_set = bridge_only_set.clone();
            async move {
                let try_bridge_cover = || async {
                    let val = call_ext(st, &pkg, "fetch_cover", json!({ "sourceId": sid, "url": u, "mediaType": mt })).await?;
                    let b64 = val.get("dataBase64").and_then(|v| v.as_str()).unwrap_or("");
                    let bytes = base64::engine::general_purpose::STANDARD
                        .decode(b64)
                        .map_err(|e| format!("Capa inválida: {e}"))?;
                    let mime = validate_cover_bytes(&bytes)?.to_string();
                    Ok::<CachedBlob, String>(CachedBlob { mime, bytes })
                };

                if pkg.is_empty() || pkg.starts_with("novel:") || sid == "novel" || sid == "streaming" {
                    return try_direct_http_cover(cli, u, src_base).await;
                }
                let use_bridge_first = is_bridge_only
                    || bo_set.lock().map(|g| g.contains(&bo_key)).unwrap_or(false);
                if use_bridge_first {
                    return match try_bridge_cover().await {
                        Ok(blob) => Ok(blob),
                        Err(_) => try_direct_http_cover(cli, u, src_base).await,
                    };
                }
                // Fast path: direct HTTP keep-alive with source Referer (zero JVM bridge hop / zero Base64 IPC).
                match try_direct_http_cover(cli, u.clone(), src_base).await {
                    Ok(blob) => Ok(blob),
                    Err(http_err) => {
                        if is_direct_http_blocked(&http_err) {
                            if let Ok(mut g) = bo_set.lock() {
                                g.insert(bo_key);
                            }
                        }
                        match try_bridge_cover().await {
                            Ok(blob) => Ok(blob),
                            Err(_) => Err(http_err),
                        }
                    }
                }
            }
        })
        .await?;
    Ok(media_proto_url(if use_thumb { "noxthumb" } else { "noxcover" }, &cache_key))
}

#[tauri::command]
async fn get_bridge_status(state: State<'_, AppState>) -> Result<BridgeStatusDto, String> {
    let workers = state.bridge.active_workers().await;
    let (jre_path, bridge_jar_path) = match state.bridge.current_resources() {
        Some(r) => (
            r.jre_java.to_string_lossy().to_string(),
            r.bridge_jar.to_string_lossy().to_string(),
        ),
        None => ("<ausente>".into(), "<ausente>".into()),
    };
    Ok(BridgeStatusDto {
        sandbox_available: state.bridge.sandbox.available,
        sandbox_detail: state.bridge.sandbox.detail.clone(),
        active_workers: workers,
        jre_path,
        bridge_jar_path,
    })
}

#[tauri::command]
async fn get_installed_extension_icon(
    state: State<'_, AppState>,
    pkg_name: String,
) -> Result<String, String> {
    let ext = state.db.get_extension(&pkg_name)?;
    if !ext.icon_path.is_empty() {
        let p = std::path::Path::new(&ext.icon_path);
        if p.is_file() {
            if let Ok(bytes) = std::fs::read(p) {
                state.cache.record_category_event("icons", true, false, bytes.len() as u64);
                use base64::Engine;
                let mime = if ext.icon_path.ends_with(".webp") { "image/webp" } else { "image/png" };
                return Ok(format!("data:{mime};base64,{}", base64::engine::general_purpose::STANDARD.encode(bytes)));
            }
        }
    }
    if !ext.icon_url.is_empty() {
        let cache_dir = state.data_root.join("cache").join("icons");
        if let Ok(data_url) = fetch_icon_data_url_cached(&ext.icon_url, Some(&cache_dir), 15).await {
            if let Some((header, b64)) = data_url.split_once(",") {
                use base64::Engine;
                if let Ok(raw_bytes) = base64::engine::general_purpose::STANDARD.decode(b64) {
                    let safe_pkg: String = pkg_name
                        .chars()
                        .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
                        .collect();
                    let ext_suffix = if header.contains("webp") { "webp" } else { "png" };
                    let icons_dir = state.data_root.join("icons");
                    let _ = std::fs::create_dir_all(&icons_dir);
                    let dest = icons_dir.join(format!("{safe_pkg}.{ext_suffix}"));
                    let _ = std::fs::write(&dest, raw_bytes);
                }
            }
            return Ok(data_url);
        }
    }
    Ok(String::new())
}

#[tauri::command]
async fn get_source_preferences(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
) -> Result<Value, String> {
    let mt = state.db.get_extension(&pkg_name).ok().map(|e| e.media_type).unwrap_or_else(|| "manga".into());
    let res = call_ext(
        &state,
        &pkg_name,
        "get_source_preferences",
        json!({ "sourceId": source_id, "mediaType": mt }),
    )
    .await?;
    state.cache.record_category_event("source_prefs", true, false, res.to_string().len() as u64);
    Ok(res)
}

#[tauri::command]
async fn set_source_preference(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    key: String,
    pref_type: String,
    value: Value,
) -> Result<Value, String> {
    let mt = state.db.get_extension(&pkg_name).ok().map(|e| e.media_type).unwrap_or_else(|| "manga".into());
    let res = call_ext(
        &state,
        &pkg_name,
        "set_source_preference",
        json!({ "sourceId": source_id, "mediaType": mt, "key": key, "type": pref_type, "value": value }),
    )
    .await?;
    // Changing mirror/quality/language/NSFW prefs must invalidate stale cached catalogs/details.
    let _ = state.db.clear_metadata_cache();
    Ok(res)
}

#[tauri::command]
async fn reset_source_preferences(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
) -> Result<Value, String> {
    let mt = state
        .db
        .get_extension(&pkg_name)
        .ok()
        .map(|e| e.media_type)
        .unwrap_or_else(|| "manga".into());
    let res = call_ext(
        &state,
        &pkg_name,
        "reset_source_preferences",
        json!({ "sourceId": source_id, "mediaType": mt }),
    )
    .await?;
    let _ = state.db.clear_metadata_cache();
    Ok(res)
}

#[tauri::command]
async fn open_source_webview(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    source_id: String,
    url: String,
    title: String,
    user_agent: Option<String>,
) -> Result<String, String> {
    let incognito = is_incognito_setting_on(&state.db);
    webview::open_isolated_webview_async(&app, &state.data_root, &source_id, &url, &title, user_agent.as_deref(), incognito).await
}

#[tauri::command]
fn save_local_perf_diagnostic(state: State<'_, AppState>, report: Value) -> Result<String, String> {
    let dir = state.data_root.join("diagnostics");
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    let ts = chrono::Utc::now().format("%Y%m%d_%H%M%S").to_string();
    let path = dir.join(format!("perf-diag-{ts}.json"));
    let enriched = json!({
        "schema": "nox-local-perf-diag-v1",
        "timestampUtc": chrono::Utc::now().to_rfc3339(),
        "os": std::env::consts::OS,
        "arch": std::env::consts::ARCH,
        "envFlags": {
            "waylandDisplaySet": std::env::var("WAYLAND_DISPLAY").map(|v| !v.is_empty()).unwrap_or(false),
            "displaySet": std::env::var("DISPLAY").map(|v| !v.is_empty()).unwrap_or(false),
            "gdkBackend": std::env::var("GDK_BACKEND").unwrap_or_default(),
            "webkitDisableDmabuf": std::env::var("WEBKIT_DISABLE_DMABUF_RENDERER").unwrap_or_default(),
            "webkitUseSkia": std::env::var("WEBKIT_USE_SKIA_FOR_COMPOSITION").unwrap_or_default(),
            "webkitForceSandbox": std::env::var("WEBKIT_FORCE_SANDBOX").unwrap_or_default(),
            "appImage": std::env::var("APPIMAGE").is_ok(),
        },
        "metrics": report,
    });
    let text = serde_json::to_string_pretty(&enriched).map_err(|e| e.to_string())?;
    std::fs::write(&path, text).map_err(|e| e.to_string())?;
    Ok(path.to_string_lossy().into_owned())
}

#[tauri::command]
fn showcase_get_snapshot(app: tauri::AppHandle, state: State<'_, AppState>) -> Result<profile::ShowcaseSnapshot, String> {
    emit_new_achievements(&app, &state.db);
    let snap = profile::build_showcase_snapshot(&state.db)?;
    state.cache.record_category_event("showcase_assets", true, false, 0);
    Ok(snap)
}

#[tauri::command]
fn showcase_save_profile(
    state: State<'_, AppState>,
    profile_data: profile::ShowcaseProfile,
) -> Result<profile::ShowcaseProfile, String> {
    profile::save_profile(&state.db, profile_data)
}

#[tauri::command]
fn showcase_reset_profile(
    state: State<'_, AppState>,
) -> Result<profile::ShowcaseProfile, String> {
    profile::reset_profile(&state.db)
}

#[tauri::command]
fn showcase_record_event(app: tauri::AppHandle, state: State<'_, AppState>, event_id: String) -> Result<(), String> {
    // R10-AD2-14: Suspend XP/achievement tracking while Incognito Mode is active.
    if is_incognito_setting_on(&state.db) {
        return Ok(());
    }
    profile::record_event(&state.db, &event_id)?;
    emit_new_achievements(&app, &state.db);
    Ok(())
}

#[tauri::command]
fn showcase_record_metric(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    metric_key: String,
    event_key: String,
    delta: i64,
    distinct_token: Option<String>,
) -> Result<(), String> {
    if is_incognito_setting_on(&state.db) {
        return Ok(());
    }
    profile::record_metric(&state.db, &metric_key, &event_key, delta, distinct_token.as_deref())?;
    emit_new_achievements(&app, &state.db);
    Ok(())
}

#[tauri::command]
async fn pick_image_as_data_url(
    kind: String, // "background" | "avatar" | "banner"
    state: State<'_, AppState>,
) -> Result<Option<Value>, String> {
    let picked = tokio::task::spawn_blocking(move || -> Result<Option<PathBuf>, String> {
        #[cfg(target_os = "linux")]
        {
            let out = std::process::Command::new("zenity")
                .args(["--file-selection", "--title=Selecionar imagem", "--file-filter=Imagens | *.png *.jpg *.jpeg *.webp *.gif"])
                .output();
            if let Ok(o) = out {
                if o.status.success() {
                    let s = String::from_utf8_lossy(&o.stdout).trim().to_string();
                    if !s.is_empty() {
                        return Ok(Some(PathBuf::from(s)));
                    }
                }
                return Ok(None);
            }
            let out2 = std::process::Command::new("kdialog")
                .args(["--getopenfilename", ".", "*.png *.jpg *.jpeg *.webp *.gif"])
                .output();
            if let Ok(o) = out2 {
                if o.status.success() {
                    let s = String::from_utf8_lossy(&o.stdout).trim().to_string();
                    if !s.is_empty() {
                        return Ok(Some(PathBuf::from(s)));
                    }
                }
            }
            Ok(None)
        }
        #[cfg(target_os = "windows")]
        {
            use std::os::windows::process::CommandExt;
            const CREATE_NO_WINDOW: u32 = 0x0800_0000;
            let script = r#"Add-Type -AssemblyName System.Windows.Forms; $d = New-Object System.Windows.Forms.OpenFileDialog; $d.Filter = 'Imagens|*.png;*.jpg;*.jpeg;*.webp;*.gif'; if ($d.ShowDialog() -eq 'OK') { Write-Output $d.FileName }"#;
            let out = std::process::Command::new("powershell.exe")
                .creation_flags(CREATE_NO_WINDOW)
                .args(["-NoProfile", "-STA", "-Command", script])
                .output()
                .map_err(|e| format!("Falha abrindo seletor de imagens: {e}"))?;
            if out.status.success() {
                let s = String::from_utf8_lossy(&out.stdout).trim().to_string();
                if !s.is_empty() {
                    return Ok(Some(PathBuf::from(s)));
                }
            }
            Ok(None)
        }
    })
    .await
    .map_err(|e| e.to_string())??;

    let Some(src) = picked else {
        return Ok(None);
    };
    let meta = std::fs::metadata(&src).map_err(|e| format!("Erro lendo imagem: {e}"))?;
    if meta.len() > 24 * 1024 * 1024 {
        return Err("Imagem excede o limite de 24 MB.".into());
    }
    let bytes = std::fs::read(&src).map_err(|e| format!("Erro lendo arquivo: {e}"))?;
    let (ext, mime) = if bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a") {
        ("gif", "image/gif")
    } else if bytes.starts_with(b"\x89PNG") {
        ("png", "image/png")
    } else if bytes.starts_with(b"\xFF\xD8\xFF") {
        ("jpg", "image/jpeg")
    } else if bytes.starts_with(b"RIFF") && bytes.len() > 12 && &bytes[8..12] == b"WEBP" {
        ("webp", "image/webp")
    } else {
        return Err("Formato de imagem não suportado (use PNG, JPEG, WebP ou GIF).".into());
    };
    let folder = match kind.as_str() {
        "avatar" | "banner" => state.data_root.join("showcase"),
        _ => state.data_root.join("backgrounds"),
    };
    std::fs::create_dir_all(&folder).map_err(|e| e.to_string())?;
    // Downscale oversized static images (>2560px max edge) preserving exact aspect ratio and alpha channel
    // so custom wallpapers do not balloon RAM or IPC base64 payloads. Validate all static and GIF files
    // strictly so corrupted payloads with valid magic headers are rejected clearly.
    let (out_bytes, out_ext, out_mime) = if ext != "gif" {
        let img = image::load_from_memory(&bytes)
            .map_err(|e| format!("Imagem inválida ou corrompida: {e}"))?;
        let max_edge: u32 = match kind.as_str() {
            "avatar" => 1024,
            _ => 2560,
        };
        if img.width() > max_edge || img.height() > max_edge {
            let resized = img.resize(max_edge, max_edge, image::imageops::FilterType::Lanczos3);
            let mut buf = std::io::Cursor::new(Vec::new());
            let (enc_ok, chosen_ext, chosen_mime) = if ext == "jpg" {
                (
                    resized.to_rgb8().write_to(&mut buf, image::ImageFormat::Jpeg).is_ok(),
                    "jpg",
                    "image/jpeg",
                )
            } else {
                (
                    resized.write_to(&mut buf, image::ImageFormat::Png).is_ok(),
                    "png",
                    "image/png",
                )
            };
            if enc_ok {
                (buf.into_inner(), chosen_ext, chosen_mime)
            } else {
                (bytes, ext, mime)
            }
        } else {
            (bytes, ext, mime)
        }
    } else {
        // Verify GIF decodes cleanly (header + at least first frame) before accepting
        let gif_valid = {
            let decoder = image::codecs::gif::GifDecoder::new(std::io::Cursor::new(&bytes))
                .map_err(|e| format!("GIF inválido ou corrompido: {e}"))?;
            let _ = image::ImageDecoder::dimensions(&decoder);
            use image::AnimationDecoder;
            let mut frames = decoder.into_frames();
            frames.next().and_then(|r| r.ok()).is_some()
        };
        if !gif_valid {
            return Err("GIF inválido ou sem quadros decodificáveis.".into());
        }
        (bytes, ext, mime)
    };
    let dest = folder.join(format!("{kind}.{out_ext}"));
    std::fs::write(&dest, &out_bytes).map_err(|e| e.to_string())?;
    use base64::Engine;
    let data_url = format!("data:{out_mime};base64,{}", base64::engine::general_purpose::STANDARD.encode(&out_bytes));
    Ok(Some(json!({
        "path": dest.to_string_lossy().to_string(),
        "ext": out_ext,
        "dataUrl": data_url,
        "isGif": out_ext == "gif",
    })))
}

#[tauri::command]
async fn resolve_local_image_http(state: State<'_, AppState>, path: String) -> Result<String, String> {
    if path.trim().is_empty() {
        return Ok(String::new());
    }
    let data_root = state.data_root.clone();
    let rh = state.reader_http.clone();
    tokio::task::spawn_blocking(move || {
        let p = std::path::Path::new(&path);
        if !p.is_file() {
            return Ok(String::new());
        }
        let base_dir = PathBuf::from(&crate::storage::load_config(&data_root).base_dir);
        let allowed_roots = vec![data_root, base_dir];
        let safe_path = match crate::local_source::ensure_canonical_under_any_root(&allowed_roots, p) {
            Ok(sp) => sp,
            Err(_) => return Ok(String::new()),
        };
        let ext = safe_path.extension().and_then(|s| s.to_str()).unwrap_or("");
        if !reader_http::is_supported_image_ext(ext) {
            return Ok(String::new());
        }
        let meta = std::fs::metadata(&safe_path).ok();
        let mtime_ms = meta
            .as_ref()
            .and_then(|m| m.modified().ok())
            .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
            .map(|d| d.as_millis())
            .unwrap_or(0);
        let len = meta.as_ref().map(|m| m.len()).unwrap_or(0);
        if len == 0 || len > 24 * 1024 * 1024 {
            return Ok(String::new());
        }
        let key = crate::cache::GlobalCacheManager::hash_key(
            "local_img",
            &format!("{}:{len}:{mtime_ms}", safe_path.to_string_lossy()),
        );
        let mime = reader_http::mime_for_ext(ext).to_string();
        let src = reader_http::OfflinePageSource::File {
            path: safe_path,
            mime,
        };
        let dto = rh.register_offline_page(0, String::new(), &key, src, None, || None::<std::io::Empty>);
        Ok(dto.url)
    })
    .await
    .map_err(|e| format!("Falha interna ao registrar imagem local: {e}"))?
}

#[tauri::command]
async fn load_local_image_data_url(state: State<'_, AppState>, path: String) -> Result<String, String> {
    if path.trim().is_empty() {
        return Ok(String::new());
    }
    let data_root = state.data_root.clone();
    tokio::task::spawn_blocking(move || {
        let p = std::path::Path::new(&path);
        if !p.is_file() {
            return Ok(String::new());
        }
        let base_dir = PathBuf::from(&crate::storage::load_config(&data_root).base_dir);
        let allowed_roots = vec![data_root, base_dir];
        let safe_path = match crate::local_source::ensure_canonical_under_any_root(&allowed_roots, p) {
            Ok(sp) => sp,
            Err(_) => return Ok(String::new()),
        };
        let bytes = match std::fs::read(&safe_path) {
            Ok(b) => b,
            Err(_) => return Ok(String::new()),
        };
        if bytes.is_empty() || bytes.len() > 24 * 1024 * 1024 {
            return Ok(String::new());
        }
        let mime = if bytes.starts_with(b"GIF87a") || bytes.starts_with(b"GIF89a") {
            let valid = image::codecs::gif::GifDecoder::new(std::io::Cursor::new(&bytes))
                .ok()
                .and_then(|d| {
                    use image::AnimationDecoder;
                    d.into_frames().next().and_then(|r| r.ok())
                })
                .is_some();
            if !valid {
                return Ok(String::new());
            }
            "image/gif"
        } else if bytes.starts_with(b"\x89PNG") {
            if image::load_from_memory(&bytes).is_err() {
                return Ok(String::new());
            }
            "image/png"
        } else if bytes.starts_with(b"\xFF\xD8\xFF") {
            if image::load_from_memory(&bytes).is_err() {
                return Ok(String::new());
            }
            "image/jpeg"
        } else if bytes.starts_with(b"RIFF") && bytes.len() > 12 && &bytes[8..12] == b"WEBP" {
            if image::load_from_memory(&bytes).is_err() {
                return Ok(String::new());
            }
            "image/webp"
        } else {
            return Ok(String::new());
        };
        use base64::Engine;
        Ok(format!("data:{mime};base64,{}", base64::engine::general_purpose::STANDARD.encode(&bytes)))
    })
    .await
    .map_err(|e| format!("Falha carregando imagem local: {e}"))?
}

#[tauri::command]
fn remove_local_image(state: State<'_, AppState>, path: String) -> Result<(), String> {
    if !path.is_empty() {
        let p = std::path::Path::new(&path);
        if p.is_file() {
            // Security invariant: NEVER delete arbitrary files or user originals outside app-managed image dirs.
            let allowed_roots = vec![
                state.data_root.join("profile"),
                state.data_root.join("covers"),
                state.data_root.join("cache"),
                state.data_root.join("icons"),
            ];
            let safe = crate::local_source::ensure_canonical_under_any_root(&allowed_roots, p)?;
            let _ = std::fs::remove_file(safe);
        }
    }
    Ok(())
}

#[tauri::command]
async fn anime_popular(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    page: i32,
    force_refresh: Option<bool>,
    timeout_ms: Option<u64>,
) -> Result<Value, String> {
    let fp = session_cache_fingerprint(&state, &pkg_name);
    let cache_key = GlobalCacheManager::hash_key(
        "anime_popular",
        &format!("{pkg_name}\n{source_id}\n{page}\n{fp}"),
    );
    call_with_metadata_cache_swr_timeout(
        &app,
        &state,
        &cache_key,
        "anime_popular",
        "catalog_lists",
        META_TTL_CATALOG_SEC,
        force_refresh.unwrap_or(false),
        pkg_name,
        "anime_popular",
        json!({ "sourceId": source_id, "page": page }),
        feed_timeout_ms_to_bridge_sec(timeout_ms),
    )
    .await
}

#[tauri::command]
async fn anime_search(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    page: i32,
    query: String,
    filters: Option<Value>,
    timeout_ms: Option<u64>,
) -> Result<Value, String> {
    let mut params = json!({ "sourceId": source_id, "page": page, "query": query });
    if let Some(f) = filters.filter(|v| v.is_array()) {
        params["filters"] = f;
    }
    let res = call_ext_with_timeout(
        &state,
        &pkg_name,
        "anime_search",
        params,
        feed_timeout_ms_to_bridge_sec(timeout_ms),
    )
    .await?;
    state.cache.record_category_event("catalog_lists", false, true, res.to_string().len() as u64);
    Ok(res)
}

#[tauri::command]
async fn anime_latest(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    page: i32,
    force_refresh: Option<bool>,
    timeout_ms: Option<u64>,
) -> Result<Value, String> {
    let fp = session_cache_fingerprint(&state, &pkg_name);
    let cache_key = GlobalCacheManager::hash_key(
        "anime_latest",
        &format!("{pkg_name}\n{source_id}\n{page}\n{fp}"),
    );
    call_with_metadata_cache_swr_timeout(
        &app,
        &state,
        &cache_key,
        "anime_latest",
        "catalog_lists",
        META_TTL_CATALOG_SEC,
        force_refresh.unwrap_or(false),
        pkg_name,
        "anime_latest",
        json!({ "sourceId": source_id, "page": page }),
        feed_timeout_ms_to_bridge_sec(timeout_ms),
    )
    .await
}

#[tauri::command]
async fn anime_details(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    url: String,
    force_refresh: Option<bool>,
) -> Result<Value, String> {
    let fp = session_cache_fingerprint(&state, &pkg_name);
    let cache_key = GlobalCacheManager::hash_key(
        "anime_details",
        &format!("{pkg_name}\n{source_id}\n{url}\n{fp}"),
    );
    call_with_metadata_cache_swr(
        &app,
        &state,
        &cache_key,
        "anime_details",
        "work_details",
        META_TTL_DETAILS_SEC,
        force_refresh.unwrap_or(false),
        pkg_name,
        "anime_details",
        json!({ "sourceId": source_id, "url": url }),
    )
    .await
}

#[tauri::command]
async fn anime_episodes(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    url: String,
    force_refresh: Option<bool>,
) -> Result<Value, String> {
    let fp = session_cache_fingerprint(&state, &pkg_name);
    let cache_key = GlobalCacheManager::hash_key(
        "anime_episodes",
        &format!("{pkg_name}\n{source_id}\n{url}\n{fp}"),
    );
    call_with_metadata_cache_swr(
        &app,
        &state,
        &cache_key,
        "anime_episodes",
        "chapters_episodes",
        META_TTL_CHAPTERS_SEC,
        force_refresh.unwrap_or(false),
        pkg_name,
        "anime_episodes",
        json!({ "sourceId": source_id, "url": url }),
    )
    .await
}

#[tauri::command]
async fn anime_videos(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    url: String,
    all_hosters: Option<bool>,
    force_refresh: Option<bool>,
) -> Result<Value, String> {
    let t0 = std::time::Instant::now();
    let force = force_refresh.unwrap_or(false);
    // Bridge keeps a short 60s TTL singleflight cache; force_refresh bypasses on error retry.
    let res = call_ext(
        &state,
        &pkg_name,
        "anime_videos",
        json!({
            "sourceId": source_id,
            "url": url,
            "allHosters": all_hosters.unwrap_or(false),
            "forceRefresh": force,
        }),
    )
    .await?;
    let payload_len = res.to_string().len() as u64;
    let elapsed_ms = t0.elapsed().as_millis();
    eprintln!(
        "[NoxPerf][anime_videos] pkg={pkg_name} source={source_id} force={force} took={elapsed_ms}ms bytes={payload_len}"
    );
    state.cache.record_category_event("video_links", false, true, payload_len);
    Ok(res)
}

fn resolve_novel_js_path(
    db: &AppDb,
    js_path: Option<&str>,
    plugin_url: Option<&str>,
    pkg_name: Option<&str>,
    site: Option<&str>,
) -> String {
    if let Some(p) = js_path.map(str::trim).filter(|s| !s.is_empty()) {
        if std::path::Path::new(p).is_file() {
            return p.to_string();
        }
    }
    if let Some(pkg) = pkg_name.map(str::trim).filter(|s| !s.is_empty()) {
        if let Ok(ext) = db.get_extension(pkg) {
            if !ext.jar_path.is_empty() && std::path::Path::new(&ext.jar_path).is_file() {
                return ext.jar_path;
            }
        }
    }
    let site_host = site
        .and_then(|s| reqwest::Url::parse(s.trim()).ok())
        .and_then(|u| u.host_str().map(|h| h.to_ascii_lowercase()));
    let purl = plugin_url.map(str::trim).unwrap_or("");
    if let Ok(exts) = db.list_extensions() {
        let novel_exts: Vec<_> = exts
            .into_iter()
            .filter(|e| e.media_type == "novel" || e.ext_class == "novel-js")
            .filter(|e| !e.jar_path.is_empty() && std::path::Path::new(&e.jar_path).is_file())
            .collect();
        if let Some(ref host) = site_host {
            if let Some(m) = novel_exts.iter().find(|e| {
                e.sources.iter().any(|s| {
                    reqwest::Url::parse(s.base_url.trim())
                        .ok()
                        .and_then(|u| u.host_str().map(|h| h.to_ascii_lowercase()))
                        .as_deref()
                        == Some(host.as_str())
                })
            }) {
                return m.jar_path.clone();
            }
        }
        if !purl.is_empty() {
            let matches: Vec<_> = novel_exts.iter().filter(|e| e.repo_url == purl).collect();
            if matches.len() == 1 {
                return matches[0].jar_path.clone();
            }
        }
    }
    String::new()
}

pub(crate) fn sanitize_novel_plugin_url(purl: &str) -> String {
    let trimmed = purl.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    let clean = trimmed
        .split('#')
        .next()
        .unwrap_or(trimmed)
        .split('?')
        .next()
        .unwrap_or(trimmed)
        .trim()
        .to_ascii_lowercase();
    if clean.ends_with(".pb") || clean.ends_with(".pb.gz") || clean.ends_with(".json") {
        String::new()
    } else {
        trimmed.to_string()
    }
}

pub(crate) fn is_stale_staged_novel_js(fname: &str, stem: &str, staged_name: &str) -> bool {
    if fname == staged_name || fname.contains(".staging.") {
        return false;
    }
    let prefix = format!("{stem}_");
    let Some(rest) = fname.strip_prefix(&prefix) else {
        return false;
    };
    let Some(hash_part) = rest.strip_suffix(".js") else {
        return false;
    };
    hash_part.len() == 16 && hash_part.chars().all(|c| c.is_ascii_hexdigit())
}

pub(crate) fn read_validated_pdf_bytes(
    data_root: &std::path::Path,
    base_dir: &std::path::Path,
    raw_path: &str,
) -> Result<Vec<u8>, String> {
    const MAX_PDF_BYTES: u64 = 150 * 1024 * 1024;
    let trimmed = raw_path.trim();
    if trimmed.is_empty() {
        return Err("Caminho do PDF vazio.".into());
    }
    let target_canon = std::fs::canonicalize(trimmed)
        .map_err(|e| format!("Arquivo PDF não encontrado ou inacessível: {e}"))?;
    if !target_canon.is_file() {
        return Err("O caminho informado não é um arquivo válido.".into());
    }
    let allowed_roots: Vec<std::path::PathBuf> = [
        data_root.join("cache").join("novel_documents"),
        base_dir.join("localnovel"),
    ]
    .into_iter()
    .filter_map(|p| std::fs::canonicalize(p).ok())
    .collect();
    if !allowed_roots.iter().any(|r| target_canon.starts_with(r)) {
        return Err("Acesso negado: o arquivo PDF está fora dos diretórios permitidos.".into());
    }
    let meta = std::fs::metadata(&target_canon)
        .map_err(|e| format!("Falha ao ler metadados do PDF: {e}"))?;
    if meta.len() > MAX_PDF_BYTES {
        return Err("O arquivo PDF excede o limite máximo permitido (150 MB).".into());
    }
    let bytes = std::fs::read(&target_canon)
        .map_err(|e| format!("Falha ao ler bytes do PDF: {e}"))?;
    if !bytes.starts_with(b"%PDF-") {
        return Err("O arquivo informado não é um PDF válido (cabeçalho ausente).".into());
    }
    Ok(bytes)
}

#[tauri::command]
fn read_cached_novel_document_bytes(
    state: State<'_, AppState>,
    path: String,
) -> Result<tauri::ipc::Response, String> {
    let cfg = storage::load_config(&state.data_root);
    let base_dir = std::path::PathBuf::from(cfg.base_dir);
    let bytes = read_validated_pdf_bytes(&state.data_root, &base_dir, &path)?;
    Ok(tauri::ipc::Response::new(bytes))
}

pub(crate) fn stage_novel_js_for_worker(bridge: &BridgeManager, host_js_path: &str) -> String {
    const MAX_NOVEL_JS_BYTES: u64 = 8 * 1024 * 1024;
    let p_str = host_js_path.trim();
    if p_str.is_empty() {
        return String::new();
    }
    let src = std::path::Path::new(p_str);
    let is_js = src
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| e.eq_ignore_ascii_case("js"))
        .unwrap_or(false);
    if !is_js || !src.is_file() {
        return String::new();
    }
    let Ok(src_canon) = std::fs::canonicalize(src) else {
        return String::new();
    };
    let Ok(data_root_canon) = std::fs::canonicalize(&bridge.data_root) else {
        return String::new();
    };
    if !src_canon.starts_with(&data_root_canon) {
        return String::new();
    }
    let Ok(meta) = std::fs::metadata(&src_canon) else {
        return String::new();
    };
    if meta.len() == 0 || meta.len() > MAX_NOVEL_JS_BYTES {
        return String::new();
    }
    let Ok(bytes) = std::fs::read(&src_canon) else {
        return String::new();
    };
    use sha2::{Digest, Sha256};
    let hash_hex = hex::encode(Sha256::digest(&bytes));
    let sha16 = &hash_hex[..16];
    let stem_raw = src.file_stem().and_then(|s| s.to_str()).unwrap_or("plugin");
    let stem: String = stem_raw
        .chars()
        .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
        .take(64)
        .collect();
    let stem = if stem.is_empty() { "plugin".to_string() } else { stem };
    let staged_name = format!("{stem}_{sha16}.js");
    let rhino_dir = bridge.ext_jars_dir(&BridgeManager::origin_hash("__novel_rhino__"));
    if std::fs::create_dir_all(&rhino_dir).is_err() {
        return String::new();
    }
    let staged_path = rhino_dir.join(&staged_name);
    let needs_write = std::fs::metadata(&staged_path)
        .map(|m| m.len() != bytes.len() as u64)
        .unwrap_or(true);
    if needs_write {
        let nonce = chrono::Utc::now().timestamp_nanos_opt().unwrap_or(0);
        let tmp_path = rhino_dir.join(format!("{stem}_{sha16}.staging.{nonce}.js"));
        if std::fs::write(&tmp_path, &bytes).is_err() {
            return String::new();
        }
        #[cfg(windows)]
        if staged_path.exists() {
            let _ = std::fs::remove_file(&staged_path);
        }
        if std::fs::rename(&tmp_path, &staged_path).is_err() {
            let _ = std::fs::remove_file(&tmp_path);
            return String::new();
        }
    }
    if let Ok(entries) = std::fs::read_dir(&rhino_dir) {
        for entry in entries.flatten() {
            let fname = entry.file_name().to_string_lossy().to_string();
            if is_stale_staged_novel_js(&fname, &stem, &staged_name) {
                let _ = std::fs::remove_file(entry.path());
            }
        }
    }
    #[cfg(target_os = "linux")]
    {
        format!("/ext/{staged_name}")
    }
    #[cfg(not(target_os = "linux"))]
    {
        crate::sandbox::strip_win_verbatim(&staged_path)
            .to_string_lossy()
            .to_string()
    }
}

#[tauri::command]
async fn novel_popular(
    state: State<'_, AppState>,
    plugin_url: Option<String>,
    js_path: Option<String>,
    pkg_name: Option<String>,
    site: Option<String>,
    page: Option<i32>,
    filters: Option<Value>,
    timeout_ms: Option<u64>,
) -> Result<Value, String> {
    let purl = plugin_url.unwrap_or_default();
    let safe_purl = sanitize_novel_plugin_url(&purl);
    let site_str = site.unwrap_or_default();
    let resolved_js = resolve_novel_js_path(
        &state.db,
        js_path.as_deref(),
        Some(&purl),
        pkg_name.as_deref(),
        Some(&site_str),
    );
    let worker_js = stage_novel_js_for_worker(&state.bridge, &resolved_js);
    let mut params = json!({
        "jsPath": worker_js,
        "pluginUrl": safe_purl,
        "site": site_str,
        "page": page.unwrap_or(1)
    });
    if let Some(f) = filters.filter(|v| v.is_array()) {
        params["filters"] = f;
    }
    let res = state
        .bridge
        .call_rpc_with_timeout(
            "__novel_rhino__",
            "novel_popular",
            params,
            feed_timeout_ms_to_bridge_sec(timeout_ms),
        )
        .await?;
    state.cache.record_category_event("catalog_lists", false, true, res.to_string().len() as u64);
    Ok(res)
}

#[tauri::command]
async fn novel_latest(
    state: State<'_, AppState>,
    plugin_url: Option<String>,
    js_path: Option<String>,
    pkg_name: Option<String>,
    site: Option<String>,
    page: Option<i32>,
    filters: Option<Value>,
    timeout_ms: Option<u64>,
) -> Result<Value, String> {
    let purl = plugin_url.unwrap_or_default();
    let safe_purl = sanitize_novel_plugin_url(&purl);
    let site_str = site.unwrap_or_default();
    let resolved_js = resolve_novel_js_path(
        &state.db,
        js_path.as_deref(),
        Some(&purl),
        pkg_name.as_deref(),
        Some(&site_str),
    );
    let worker_js = stage_novel_js_for_worker(&state.bridge, &resolved_js);
    let mut params = json!({
        "jsPath": worker_js,
        "pluginUrl": safe_purl,
        "site": site_str,
        "page": page.unwrap_or(1)
    });
    if let Some(f) = filters.filter(|v| v.is_array()) {
        params["filters"] = f;
    }
    let res = state
        .bridge
        .call_rpc_with_timeout(
            "__novel_rhino__",
            "novel_latest",
            params,
            feed_timeout_ms_to_bridge_sec(timeout_ms),
        )
        .await?;
    state.cache.record_category_event("catalog_lists", false, true, res.to_string().len() as u64);
    Ok(res)
}

#[tauri::command]
async fn novel_filters(
    state: State<'_, AppState>,
    plugin_url: Option<String>,
    js_path: Option<String>,
    pkg_name: Option<String>,
    site: Option<String>,
) -> Result<Value, String> {
    let purl = plugin_url.unwrap_or_default();
    let safe_purl = sanitize_novel_plugin_url(&purl);
    let site_str = site.unwrap_or_default();
    let resolved_js = resolve_novel_js_path(
        &state.db,
        js_path.as_deref(),
        Some(&purl),
        pkg_name.as_deref(),
        Some(&site_str),
    );
    let worker_js = stage_novel_js_for_worker(&state.bridge, &resolved_js);
    state
        .bridge
        .call_rpc_with_timeout(
            "__novel_rhino__",
            "novel_filters",
            json!({
                "jsPath": worker_js,
                "pluginUrl": safe_purl,
                "site": site_str,
            }),
            Some(15),
        )
        .await
}

#[tauri::command]
async fn novel_search(
    state: State<'_, AppState>,
    plugin_url: Option<String>,
    js_path: Option<String>,
    pkg_name: Option<String>,
    site: Option<String>,
    query: String,
    page: Option<i32>,
    filters: Option<Value>,
    timeout_ms: Option<u64>,
) -> Result<Value, String> {
    let purl = plugin_url.unwrap_or_default();
    let safe_purl = sanitize_novel_plugin_url(&purl);
    let site_str = site.unwrap_or_default();
    let resolved_js = resolve_novel_js_path(
        &state.db,
        js_path.as_deref(),
        Some(&purl),
        pkg_name.as_deref(),
        Some(&site_str),
    );
    let worker_js = stage_novel_js_for_worker(&state.bridge, &resolved_js);
    let mut params = json!({
        "jsPath": worker_js,
        "pluginUrl": safe_purl,
        "site": site_str,
        "query": query,
        "page": page.unwrap_or(1)
    });
    if let Some(f) = filters.filter(|v| v.is_array()) {
        params["filters"] = f;
    }
    let res = state
        .bridge
        .call_rpc_with_timeout(
            "__novel_rhino__",
            "novel_search",
            params,
            feed_timeout_ms_to_bridge_sec(timeout_ms),
        )
        .await?;
    state.cache.record_category_event("catalog_lists", false, true, res.to_string().len() as u64);
    Ok(res)
}

#[tauri::command]
async fn novel_details(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    plugin_url: Option<String>,
    js_path: Option<String>,
    pkg_name: Option<String>,
    url: String,
    path: Option<String>,
    force_refresh: Option<bool>,
) -> Result<Value, String> {
    let purl = plugin_url.unwrap_or_default();
    let safe_purl = sanitize_novel_plugin_url(&purl);
    let path_str = path.unwrap_or_default();
    let resolved_js = resolve_novel_js_path(
        &state.db,
        js_path.as_deref(),
        Some(&purl),
        pkg_name.as_deref(),
        Some(&url),
    );
    let worker_js = stage_novel_js_for_worker(&state.bridge, &resolved_js);
    let cache_key = GlobalCacheManager::hash_key(
        "novel_details",
        &format!("{worker_js}\n{safe_purl}\n{url}\n{path_str}"),
    );
    call_with_metadata_cache_swr(
        &app,
        &state,
        &cache_key,
        "novel_details",
        "work_details",
        META_TTL_DETAILS_SEC,
        force_refresh.unwrap_or(false),
        "__novel_rhino__".to_string(),
        "novel_details",
        json!({ "jsPath": worker_js, "pluginUrl": safe_purl, "url": url, "path": path_str }),
    )
    .await
}

#[tauri::command]
async fn novel_chapter_content(
    state: State<'_, AppState>,
    plugin_url: Option<String>,
    js_path: Option<String>,
    pkg_name: Option<String>,
    url: String,
    path: Option<String>,
) -> Result<Value, String> {
    let purl = plugin_url.unwrap_or_default();
    let safe_purl = sanitize_novel_plugin_url(&purl);
    let resolved_js = resolve_novel_js_path(
        &state.db,
        js_path.as_deref(),
        Some(&purl),
        pkg_name.as_deref(),
        Some(&url),
    );
    let worker_js = stage_novel_js_for_worker(&state.bridge, &resolved_js);
    let mut res = state
        .bridge
        .call_rpc(
            "__novel_rhino__",
            "novel_chapter_content",
            json!({ "jsPath": worker_js, "pluginUrl": safe_purl, "url": url, "path": path.unwrap_or_default() }),
        )
        .await?;
    // AD6-02 / Desktop parity: handle <div data-nox-document="epub|pdf" ...> markers from LNReader plugins.
    let raw_html = res.get("html").and_then(|v| v.as_str()).unwrap_or("");
    if let Some(marker) = crate::storage::parse_novel_document_marker(raw_html) {
        let cookie_resp = state
            .bridge
            .call_rpc("__novel_rhino__", "get_cookies", json!({ "url": marker.url }))
            .await
            .ok();
        let ref_cookie_resp = if let Some(ref rurl) = marker.referer {
            state
                .bridge
                .call_rpc("__novel_rhino__", "get_cookies", json!({ "url": rurl }))
                .await
                .ok()
        } else {
            None
        };
        let cookie_hdr = cookie_resp
            .as_ref()
            .and_then(|v| v.get("cookieHeader"))
            .and_then(|v| v.as_str())
            .filter(|s| !s.trim().is_empty())
            .map(str::to_string);
        let ua_hdr = cookie_resp
            .as_ref()
            .and_then(|v| v.get("userAgent"))
            .and_then(|v| v.as_str())
            .filter(|s| !s.trim().is_empty())
            .map(str::to_string)
            .or_else(|| {
                ref_cookie_resp
                    .as_ref()
                    .and_then(|v| v.get("userAgent"))
                    .and_then(|v| v.as_str())
                    .filter(|s| !s.trim().is_empty())
                    .map(str::to_string)
            });
        let doc_path = crate::storage::download_novel_document_cached(
            &state.data_root,
            &marker,
            cookie_hdr.as_deref(),
            ua_hdr.as_deref(),
        )
        .await?;
        let extracted_text = if marker.kind == "epub" {
            crate::storage::read_offline_novel_text(&doc_path.to_string_lossy()).unwrap_or_else(|e| {
                format!("EPUB salvo em: {}\n(Não foi possível extrair texto automático: {e})", doc_path.display())
            })
        } else {
            "Documento PDF pronto no leitor integrado.".to_string()
        };
        if let Some(obj) = res.as_object_mut() {
            obj.insert("text".into(), json!(extracted_text));
            obj.insert("documentKind".into(), json!(marker.kind));
            obj.insert("documentFilename".into(), json!(marker.filename));
            obj.insert("documentPath".into(), json!(doc_path.to_string_lossy().to_string()));
            obj.insert("charCount".into(), json!(extracted_text.len()));
            obj.insert("runtime".into(), json!("rhino-lnreader-js+document-bridge"));
        }
    }
    state.cache.record_category_event("novel_chapters", false, true, res.to_string().len() as u64);
    Ok(res)
}

#[tauri::command]
fn tracker_list_catalog(state: State<'_, AppState>) -> Vec<crate::trackers::TrackerCatalogItem> {
    let list = crate::trackers::tracker_catalog();
    state.cache.record_category_event("tracker_catalogs", true, false, (list.len() as u64) * 64);
    list
}

#[tauri::command]
async fn tracker_start_oauth(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    service_id: String,
) -> Result<crate::trackers::OAuthStartResult, String> {
    let vault_dir = state.data_root.join("vault");
    let app_clone = app.clone();
    let db_path = state.data_root.join("nox_desktop.db");
    crate::trackers::start_browser_oauth(&service_id, vault_dir, move |auth| {
        if let Ok(db) = AppDb::open(&db_path) {
            let _ = db.upsert_tracker_account(&auth.service_id, &auth.service_name, &auth.username, true);
        }
        let _ = app_clone.emit("tracker-auth-updated", &auth);
    })
    .await
}

#[tauri::command]
async fn tracker_complete_token(
    state: State<'_, AppState>,
    service_id: String,
    service_name: String,
    raw_input: String,
    username_hint: Option<String>,
) -> Result<crate::trackers::TrackerAuthResult, String> {
    let vault_dir = state.data_root.join("vault");
    let res = crate::trackers::complete_token_login(
        &service_id,
        &service_name,
        &raw_input,
        username_hint.as_deref().unwrap_or(""),
        &vault_dir,
    )
    .await?;
    state.db.upsert_tracker_account(&res.service_id, &res.service_name, &res.username, true)?;
    Ok(res)
}

#[tauri::command]
async fn tracker_login_credentials(
    state: State<'_, AppState>,
    service_id: String,
    username: String,
    password: String,
) -> Result<crate::trackers::TrackerAuthResult, String> {
    let vault_dir = state.data_root.join("vault");
    let res = crate::trackers::login_credentials(&service_id, &username, &password, &vault_dir).await?;
    state.db.upsert_tracker_account(&res.service_id, &res.service_name, &res.username, true)?;
    Ok(res)
}

#[tauri::command]
async fn tracker_anilist_search(
    state: State<'_, AppState>,
    query: String,
    media_type: String,
) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    let res = crate::trackers::anilist_search_media(&query, &media_type, &vault_dir).await?;
    state.cache.record_category_event("tracker_search", false, true, res.to_string().len() as u64);
    Ok(res)
}

#[tauri::command]
async fn tracker_anilist_update(
    state: State<'_, AppState>,
    media_id: i64,
    status: String,
    progress: i64,
    score: Option<f64>,
) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    crate::trackers::anilist_update_progress(media_id, &status, progress, score, &vault_dir).await
}

#[tauri::command]
async fn tracker_search_media(
    state: State<'_, AppState>,
    service_id: String,
    query: String,
    media_type: String,
) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    crate::trackers::tracker_search_media(&service_id, &query, &media_type, &vault_dir).await
}

#[tauri::command]
async fn tracker_push_progress(
    state: State<'_, AppState>,
    service_id: String,
    remote_id: String,
    media_type: String,
    status: String,
    progress: i64,
    score: Option<f64>,
) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    crate::trackers::tracker_push_progress(&service_id, &remote_id, &media_type, &status, progress, score, &vault_dir).await
}

#[tauri::command]
async fn tracker_verify_account(
    state: State<'_, AppState>,
    service_id: String,
) -> Result<crate::trackers::TrackerAccountStatus, String> {
    let vault_dir = state.data_root.join("vault");
    let st = crate::trackers::verify_tracker_account(&service_id, &vault_dir).await;
    if st.valid && !st.username.is_empty() {
        let _ = state.db.upsert_tracker_account(&st.service_id, &st.service_name, &st.username, true);
    }
    Ok(st)
}

#[tauri::command]
async fn tracker_refresh_token(
    state: State<'_, AppState>,
    service_id: String,
) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    let _ = crate::trackers::refresh_tracker_token(&service_id, &vault_dir).await?;
    let st = crate::trackers::verify_tracker_account(&service_id, &vault_dir).await;
    if st.valid && !st.username.is_empty() {
        let _ = state.db.upsert_tracker_account(&st.service_id, &st.service_name, &st.username, true);
    }
    Ok(json!({ "ok": true, "status": st }))
}

#[tauri::command]
async fn tracker_pull_entry(
    state: State<'_, AppState>,
    service_id: String,
    remote_id: String,
    media_type: String,
) -> Result<crate::trackers::RemoteTrackEntry, String> {
    let vault_dir = state.data_root.join("vault");
    crate::trackers::tracker_pull_entry(&service_id, &remote_id, &media_type, &vault_dir).await
}

#[tauri::command]
fn tracker_has_public_client_id(
    state: State<'_, AppState>,
    service_id: String,
) -> Result<bool, String> {
    let vault_dir = state.data_root.join("vault");
    Ok(crate::trackers::resolve_public_client_id(&vault_dir, &service_id).is_some())
}

#[tauri::command]
fn tracker_save_client_id(
    state: State<'_, AppState>,
    service_id: String,
    client_id: String,
) -> Result<(), String> {
    let vault_dir = state.data_root.join("vault");
    crate::trackers::save_tracker_client_id(&vault_dir, &service_id, &client_id)
}

#[tauri::command]
async fn tracker_device_start(
    state: State<'_, AppState>,
    service_id: String,
    client_id: Option<String>,
) -> Result<crate::trackers::DeviceFlowStartResult, String> {
    let vault_dir = state.data_root.join("vault");
    crate::trackers::device_flow_start(&service_id, client_id.as_deref(), &vault_dir).await
}

#[tauri::command]
async fn tracker_device_poll(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    service_id: String,
    device_code: String,
) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    let res = crate::trackers::device_flow_poll(&service_id, &device_code, &vault_dir).await?;
    if res.get("status").and_then(|v| v.as_str()) == Some("authorized") {
        if let Some(auth) = res.get("auth") {
            let sid = auth.get("serviceId").and_then(|v| v.as_str()).unwrap_or(&service_id);
            let sname = auth.get("serviceName").and_then(|v| v.as_str()).unwrap_or(sid);
            let uname = auth.get("username").and_then(|v| v.as_str()).unwrap_or("Conectado");
            let _ = state.db.upsert_tracker_account(sid, sname, uname, true);
            let _ = app.emit("tracker-auth-updated", auth);
        }
    }
    Ok(res)
}

#[tauri::command]
async fn tracker_start_webview_session_login(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    service_id: String,
) -> Result<Value, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let (login_url, cookie_url, display_name) = match sid.as_str() {
        "ranobedb" => ("https://ranobedb.org/login", "https://ranobedb.org", "RanobeDB"),
        "novellist" => ("https://www.novellist.co/login", "https://www.novellist.co", "NovelList"),
        "novelupdates" => ("https://www.novelupdates.com/login/", "https://www.novelupdates.com", "NovelUpdates"),
        _ => return Err(format!("Login WebView de sessão não configurado para '{sid}'.")),
    };
    let parsed = url::Url::parse(login_url).map_err(|e| e.to_string())?;
    let label = format!("nox_session_{sid}");
    if let Some(existing) = tauri::Manager::get_webview_window(&app, &label) {
        let _ = existing.close();
    }
    let win = tauri::WebviewWindowBuilder::new(&app, &label, tauri::WebviewUrl::External(parsed))
        .title(format!("Entrar em {display_name}"))
        .inner_size(560.0, 720.0)
        .center()
        .build()
        .map_err(|e| format!("Falha abrindo janela de login {display_name}: {e}"))?;

    let app_bg = app.clone();
    let vault_dir = state.data_root.join("vault");
    let db_path = state.data_root.join("nox_desktop.db");
    let sid_bg = sid.clone();
    let lbl_bg = label.clone();
    let name_bg = display_name.to_string();
    let ck_url = url::Url::parse(cookie_url).map_err(|e| e.to_string())?;

    tauri::async_runtime::spawn(async move {
        let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(240);
        while tokio::time::Instant::now() < deadline {
            tokio::time::sleep(std::time::Duration::from_millis(1200)).await;
            let Some(w) = tauri::Manager::get_webview_window(&app_bg, &lbl_bg) else {
                break;
            };
            let Ok(cookies) = w.cookies_for_url(ck_url.clone()) else { continue };
            let raw_header = cookies
                .iter()
                .map(|c| format!("{}={}", c.name(), c.value()))
                .collect::<Vec<_>>()
                .join("; ");
            let extracted = match sid_bg.as_str() {
                "ranobedb" => {
                    if cookies.iter().any(|c| c.name() == "auth_session" && !c.value().is_empty()) {
                        crate::trackers::normalize_ranobedb_cookie(&raw_header)
                    } else {
                        None
                    }
                }
                "novelupdates" => {
                    let auth_cookies: Vec<String> = cookies
                        .iter()
                        .filter(|c| {
                            let n = c.name();
                            (n.starts_with("wordpress_logged_in") || n.starts_with("wordpress_sec"))
                                && !c.value().is_empty()
                        })
                        .map(|c| format!("{}={}", c.name(), c.value()))
                        .collect();
                    if auth_cookies.iter().any(|p| p.starts_with("wordpress_logged_in")) {
                        Some(auth_cookies.join("; "))
                    } else {
                        None
                    }
                }
                "novellist" => {
                    let single = cookies.iter().find(|c| c.name() == "novellist").map(|c| c.value().to_string());
                    let mut chunks: Vec<(usize, String)> = cookies
                        .iter()
                        .filter_map(|c| {
                            let idx = c.name().strip_prefix("novellist.")?.parse::<usize>().ok()?;
                            Some((idx, c.value().to_string()))
                        })
                        .collect();
                    chunks.sort_by_key(|(i, _)| *i);
                    let joined = single.unwrap_or_else(|| chunks.into_iter().map(|(_, v)| v).collect::<String>());
                    if joined.is_empty() {
                        None
                    } else {
                        crate::trackers::normalize_novellist_token(&joined)
                    }
                }
                _ => None,
            };
            if let Some(tok) = extracted {
                match crate::trackers::complete_token_login(&sid_bg, &name_bg, &tok, "Sessão ativa", &vault_dir).await {
                    Ok(auth) => {
                        if let Ok(db) = AppDb::open(&db_path) {
                            let _ = db.upsert_tracker_account(&auth.service_id, &auth.service_name, &auth.username, true);
                        }
                        let _ = app_bg.emit("tracker-auth-updated", &auth);
                        let _ = w.close();
                        break;
                    }
                    Err(e) => {
                        let _ = app_bg.emit("tracker-auth-error", json!({ "serviceId": sid_bg, "error": e }));
                        tokio::time::sleep(std::time::Duration::from_secs(3)).await;
                    }
                }
            }
        }
    });
    let _ = win;
    Ok(json!({ "opened": true, "serviceId": sid, "loginUrl": login_url }))
}

#[tauri::command]
async fn tracker_start_webview_oauth(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    service_id: String,
) -> Result<Value, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let (auth_url_str, verifier, expected_state, redirect_uri) =
        crate::trackers::oauth_authorize_url_with_state(&sid)?;
    let auth_url = url::Url::parse(&auth_url_str).map_err(|e| e.to_string())?;
    let label = format!("nox_oauth_{sid}");
    if let Some(existing) = tauri::Manager::get_webview_window(&app, &label) {
        let _ = existing.close();
    }
    let app_cb = app.clone();
    let label_cb = label.clone();
    let sid_cb = sid.clone();
    let vault_dir = state.data_root.join("vault");
    let db_path = state.data_root.join("nox_desktop.db");
    let done_flag = Arc::new(AtomicBool::new(false));
    let done_cb = done_flag.clone();

    let display_name = match sid.as_str() {
        "anilist" => "AniList",
        "mal" => "MyAnimeList",
        "comick" => "ComicK",
        "mangabaka" => "MangaBaka",
        _ => &sid,
    };
    let display_owned = display_name.to_string();

    let allowed_scheme_hosts: Vec<(&'static str, &'static str)> = match sid.as_str() {
        "anilist" => vec![("nox", "anilist-auth"), ("mihon", "anilist-auth")],
        "mal" => vec![("nox", "mal-auth"), ("mihon", "myanimelist-auth")],
        "comick" => vec![("app.mihon", "comick-auth"), ("org.projectnox.nox", "comick-auth")],
        "mangabaka" => vec![("mihon", "mangabaka-auth"), ("nox", "mangabaka-auth")],
        _ => vec![],
    };

    tauri::WebviewWindowBuilder::new(&app, &label, tauri::WebviewUrl::External(auth_url))
        .title(format!("Conectar {display_name}"))
        .inner_size(520.0, 680.0)
        .center()
        .on_navigation(move |url| {
            let scheme = url.scheme().to_ascii_lowercase();
            let host = url.host_str().unwrap_or("").to_ascii_lowercase();
            let matches_redirect = allowed_scheme_hosts
                .iter()
                .any(|(sc, h)| scheme == *sc && host == *h);
            let is_anilist_fragment = sid_cb == "anilist"
                && url
                    .fragment()
                    .map(|f| url::form_urlencoded::parse(f.as_bytes()).any(|(k, _)| k == "access_token"))
                    .unwrap_or(false);
            if !matches_redirect && !is_anilist_fragment {
                return true;
            }
            if done_cb.swap(true, Ordering::SeqCst) {
                return false;
            }
            let s_owned = url.as_str().to_string();
            let mut params: std::collections::HashMap<String, String> = url
                .query_pairs()
                .map(|(k, v)| (k.into_owned(), v.into_owned()))
                .collect();
            if let Some(frag) = url.fragment() {
                for (k, v) in url::form_urlencoded::parse(frag.as_bytes()) {
                    params.entry(k.into_owned()).or_insert_with(|| v.into_owned());
                }
            }
            let app_t = app_cb.clone();
            let lbl_t = label_cb.clone();
            let sid_t = sid_cb.clone();
            let name_t = display_owned.clone();
            let v_t = vault_dir.clone();
            let dbp_t = db_path.clone();
            let ver_t = verifier.clone();
            let st_t = expected_state.clone();
            let redir_t = redirect_uri.clone();
            tauri::async_runtime::spawn(async move {
                let auth_res = if let Some(err_val) = params.get("error").filter(|e| !e.trim().is_empty()) {
                    let desc = params.get("error_description").cloned().unwrap_or_else(|| err_val.clone());
                    Err(format!("Autorização cancelada ou negada: {desc}"))
                } else if !st_t.is_empty() && params.get("state").map(String::as_str) != Some(st_t.as_str()) {
                    Err(format!("Falha de segurança (state OAuth inválido) em {name_t}. Tente novamente."))
                } else if sid_t == "anilist" {
                    match params.get("access_token").filter(|t| !t.trim().is_empty()) {
                        Some(tok) => crate::trackers::complete_token_login("anilist", "AniList", tok, "", &v_t).await,
                        None => crate::trackers::complete_token_login("anilist", "AniList", &s_owned, "", &v_t).await,
                    }
                } else if sid_t == "mal" {
                    match params.get("code").filter(|c| !c.trim().is_empty()) {
                        Some(code) => crate::trackers::exchange_mal_code(code, &ver_t, &redir_t, &v_t).await,
                        None => Err("Código OAuth ausente na URL de retorno do MyAnimeList.".into()),
                    }
                } else if sid_t == "comick" {
                    match params.get("code").filter(|c| !c.trim().is_empty()) {
                        Some(code) => crate::trackers::exchange_comick_code(code, &ver_t, &redir_t, &v_t).await,
                        None => Err("Código OAuth ausente na URL de retorno do ComicK.".into()),
                    }
                } else if sid_t == "mangabaka" {
                    match params.get("code").filter(|c| !c.trim().is_empty()) {
                        Some(code) => crate::trackers::exchange_mangabaka_code(code, &ver_t, &redir_t, &v_t).await,
                        None => Err("Código OAuth ausente na URL de retorno do MangaBaka.".into()),
                    }
                } else {
                    crate::trackers::complete_token_login(&sid_t, &name_t, &s_owned, "", &v_t).await
                };
                match auth_res {
                    Ok(auth) => {
                        if let Ok(db) = AppDb::open(&dbp_t) {
                            let _ = db.upsert_tracker_account(&auth.service_id, &auth.service_name, &auth.username, true);
                        }
                        let _ = app_t.emit("tracker-auth-updated", &auth);
                    }
                    Err(err) => {
                        let _ = app_t.emit("tracker-auth-error", json!({ "serviceId": sid_t, "error": err }));
                    }
                }
                if let Some(w) = tauri::Manager::get_webview_window(&app_t, &lbl_t) {
                    let _ = w.close();
                }
            });
            false
        })
        .build()
        .map_err(|e| format!("Falha abrindo janela OAuth: {e}"))?;

    Ok(json!({ "opened": true, "serviceId": sid, "authorizeUrl": auth_url_str }))
}

#[tauri::command]
fn get_saved_searches(state: State<'_, AppState>) -> Result<Value, String> {
    let raw = state.db.get_setting("feed.savedSearches")?.unwrap_or_else(|| "[]".into());
    Ok(serde_json::from_str(&raw).unwrap_or_else(|_| json!([])))
}

#[tauri::command]
fn set_saved_searches(state: State<'_, AppState>, items: Value) -> Result<(), String> {
    state.db.set_setting("feed.savedSearches", &items.to_string())
}

#[tauri::command]
fn source_webview_action(
    app: tauri::AppHandle,
    source_id: String,
    action: String,
    url: Option<String>,
) -> Result<(), String> {
    webview::webview_action(&app, &source_id, &action, url.as_deref())
}

fn is_novel_js_ext_meta(pkg_name: &str, media_type: &str, ext_class: &str, jar_path: &str) -> bool {
    pkg_name == "__novel_rhino__"
        || media_type.eq_ignore_ascii_case("novel")
        || ext_class == "novel-js"
        || jar_path.to_ascii_lowercase().ends_with(".js")
}

fn is_novel_js_package(state: &AppState, pkg_name: &str) -> bool {
    if pkg_name == "__novel_rhino__" {
        return true;
    }
    state
        .db
        .get_extension(pkg_name)
        .ok()
        .is_some_and(|ext| is_novel_js_ext_meta(&ext.pkg_name, &ext.media_type, &ext.ext_class, &ext.jar_path))
}

#[tauri::command]
async fn sync_webview_cookies(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    url: String,
) -> Result<Value, String> {
    let (cookies, ua_opt) = webview::collect_cookies_and_ua_for_url(&app, &source_id, &url)?;
    let count = cookies.len();
    let mut payload = json!({ "url": url, "cookies": cookies });
    if let Some(ref ua) = ua_opt {
        payload["userAgent"] = json!(ua);
    }
    let res = if is_novel_js_package(&state, &pkg_name) {
        state
            .bridge
            .call_rpc("__novel_rhino__", "set_cookies", payload)
            .await?
    } else {
        let ext_res = call_ext(&state, &pkg_name, "set_cookies", payload.clone()).await?;
        // Also mirror cookies/UA into the shared Light Novel Rhino worker so interactive WebView verification works immediately for novels.
        let _ = state.bridge.call_rpc("__novel_rhino__", "set_cookies", payload).await;
        ext_res
    };
    let stored = res.get("stored").and_then(|v| v.as_u64()).unwrap_or(0);
    if stored > 0 {
        if let Ok(mut g) = state.bridge_only_cover_sources.lock() {
            g.insert(format!("{pkg_name}:{source_id}"));
        }
    }
    Ok(json!({
        "ok": true,
        "collected": count,
        "stored": stored,
        "userAgentSynced": ua_opt.is_some()
    }))
}

#[tauri::command]
async fn schicksal_auth_status(state: State<'_, AppState>) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    match schicksal_auth::verify_session_live(&state.http_client, &vault_dir, &state.db).await {
        Ok((sec, meta)) => {
            push_schicksal_auth_to_bridge(&state, Some((&sec, &meta))).await;
            Ok(json!({ "connected": true, "hasSession": true, "state": "connected", "profile": meta }))
        }
        Err(err) => {
            if schicksal_auth::load_session_secret(&vault_dir, &state.db).is_none() {
                push_schicksal_auth_to_bridge(&state, None).await;
            }
            let ui_state = match err.kind {
                "disconnected" => "disconnected",
                "expired" => "expired",
                _ => "connection_error",
            };
            Ok(json!({
                "connected": false,
                "hasSession": schicksal_auth::load_session_secret(&vault_dir, &state.db).is_some(),
                "state": ui_state,
                "errorKind": err.kind,
                "error": err.message,
            }))
        }
    }
}

#[tauri::command]
async fn schicksal_login_credentials(
    state: State<'_, AppState>,
    identifier: String,
    password: String,
    totp_code: Option<String>,
) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    let res = schicksal_auth::login_with_credentials(
        &state.http_client,
        &vault_dir,
        &state.db,
        &identifier,
        &password,
        totp_code.as_deref(),
    )
    .await?;
    if res.get("connected").and_then(|v| v.as_bool()) == Some(true) {
        if let Some(sec) = schicksal_auth::load_session_secret(&vault_dir, &state.db) {
            let meta = schicksal_auth::load_profile_meta(&state.db).unwrap_or_default();
            push_schicksal_auth_to_bridge(&state, Some((&sec, &meta))).await;
        }
    }
    Ok(res)
}

#[tauri::command]
async fn schicksal_recover_password(
    state: State<'_, AppState>,
    identifier: String,
) -> Result<Value, String> {
    schicksal_auth::request_password_recovery(&state.http_client, &identifier).await
}

#[tauri::command]
async fn schicksal_device_auth_start(state: State<'_, AppState>) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    schicksal_auth::start_device_auth(&state.http_client, &vault_dir, &state.db).await
}

#[tauri::command]
async fn schicksal_device_auth_poll(state: State<'_, AppState>) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    let res = schicksal_auth::poll_device_auth(&state.http_client, &vault_dir, &state.db).await?;
    if res.get("status").and_then(|v| v.as_str()) == Some("authorized") {
        if let Some(sec) = schicksal_auth::load_session_secret(&vault_dir, &state.db) {
            let meta = schicksal_auth::load_profile_meta(&state.db).unwrap_or_default();
            push_schicksal_auth_to_bridge(&state, Some((&sec, &meta))).await;
        }
    }
    Ok(res)
}

#[tauri::command]
async fn schicksal_device_auth_cancel(state: State<'_, AppState>) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    schicksal_auth::cancel_device_auth(&vault_dir, &state.db);
    Ok(json!({ "ok": true }))
}

#[tauri::command]
async fn schicksal_logout(state: State<'_, AppState>) -> Result<Value, String> {
    let vault_dir = state.data_root.join("vault");
    schicksal_auth::revoke_and_logout(&state.http_client, &vault_dir, &state.db).await;
    push_schicksal_auth_to_bridge(&state, None).await;
    Ok(json!({ "ok": true, "connected": false, "state": "disconnected" }))
}

#[tauri::command]
async fn check_source_session(
    state: State<'_, AppState>,
    pkg_name: String,
    url: String,
) -> Result<Value, String> {
    let trimmed = url.trim();
    if pkg_name.trim().is_empty() && trimmed.is_empty() {
        return Ok(json!({ "hasSession": false, "count": 0 }));
    }
    if schicksal_auth::is_schicksal_source(&pkg_name, trimmed) {
        let vault_dir = state.data_root.join("vault");
        return match schicksal_auth::verify_session_live(&state.http_client, &vault_dir, &state.db).await {
            Ok((sec, meta)) => {
                push_schicksal_auth_to_bridge(&state, Some((&sec, &meta))).await;
                Ok(json!({ "hasSession": true, "count": 1, "authMode": "mihon_v1_bearer", "state": "connected", "profile": meta }))
            }
            Err(err) => {
                if schicksal_auth::load_session_secret(&vault_dir, &state.db).is_none() {
                    push_schicksal_auth_to_bridge(&state, None).await;
                }
                Ok(json!({ "hasSession": false, "count": 0, "authMode": "mihon_v1_bearer", "errorKind": err.kind, "error": err.message }))
            }
        };
    }
    if trimmed.is_empty() {
        return Ok(json!({ "hasSession": false, "count": 0 }));
    }
    let cookie_res = if is_novel_js_package(&state, &pkg_name) {
        state
            .bridge
            .call_rpc("__novel_rhino__", "get_cookies", json!({ "url": trimmed }))
            .await
    } else {
        call_ext(&state, &pkg_name, "get_cookies", json!({ "url": trimmed })).await
    };
    match cookie_res {
        Ok(res) => {
            let count = res.get("count").and_then(|v| v.as_u64()).unwrap_or(0);
            Ok(json!({ "hasSession": count > 0, "count": count }))
        }
        Err(_) => Ok(json!({ "hasSession": false, "count": 0 })),
    }
}

#[tauri::command]
async fn clear_source_cookies(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    url: String,
) -> Result<Value, String> {
    let _ = webview::clear_webview_profile_for_url(&app, &state.data_root, &source_id, Some(&url));
    if let Ok(mut g) = state.bridge_only_cover_sources.lock() {
        g.remove(&format!("{pkg_name}:{source_id}"));
    }
    let _ = state.db.clear_metadata_cache();
    if is_novel_js_package(&state, &pkg_name) {
        state
            .bridge
            .call_rpc("__novel_rhino__", "clear_cookies", json!({ "url": url }))
            .await
    } else {
        call_ext(&state, &pkg_name, "clear_cookies", json!({ "url": url })).await
    }
}

#[tauri::command]
async fn get_bridge_diagnostics(state: State<'_, AppState>) -> Result<Vec<String>, String> {
    Ok(state.bridge.recent_diagnostics().await)
}

#[tauri::command]
async fn test_sandbox_sentinel(
    state: State<'_, AppState>,
    pkg_name: String,
    host_path: String,
) -> Result<Value, String> {
    let ext = state.db.get_extension(&pkg_name)?;
    state.bridge.probe_sentinel(&ext.trust_origin, &host_path).await
}

// --- Marco 3: Library, External Repos (Ponto 7), Local Folder, Player, OCR/Trans, Sync, Integrations, Auto-Update ---

fn list_library_inner(state: &AppState, content_type: Option<&str>) -> Result<Vec<LibraryItemDto>, String> {
    let mut items = state.db.list_library_items(content_type)?;
    let missing_indices: Vec<usize> = items
        .iter()
        .enumerate()
        .filter(|(_, it)| it.cover_url.as_deref().map(str::trim).unwrap_or("").is_empty())
        .map(|(i, _)| i)
        .collect();
    if !missing_indices.is_empty() {
        let keys: Vec<(&str, &str, &str)> = missing_indices
            .iter()
            .map(|&i| (items[i].content_type.as_str(), items[i].url.as_str(), items[i].title.as_str()))
            .collect();
        let cover_map = state.db.lookup_covers_for_items(&keys);
        for i in missing_indices {
            let k = (
                items[i].content_type.clone(),
                items[i].url.clone(),
                items[i].title.clone(),
            );
            if let Some(c) = cover_map.get(&k) {
                items[i].cover_url = Some(c.clone());
            }
        }
    }
    for it in &mut items {
        // R10-AD2-01: Serve lightweight thumbnails (`noxthumb://`) on list/history rows to keep scroll at 60-144 Hz.
        it.cover_url = hydrate_cover_for_ui(it.cover_url.take(), true);
    }
    Ok(items)
}

#[tauri::command]
fn list_library(state: State<'_, AppState>, content_type: Option<String>) -> Result<Vec<Value>, String> {
    let custom_ids = state.db.list_custom_cover_ids().unwrap_or_default();
    let items = list_library_inner(&state, content_type.as_deref())?;
    Ok(items
        .into_iter()
        .map(|it| {
            let hc = custom_ids.contains(&it.stable_id);
            library_item_to_json(it, hc)
        })
        .collect())
}

#[tauri::command]
fn bootstrap_app_state(state: State<'_, AppState>) -> Result<Value, String> {
    let settings = state.db.get_all_settings()?;
    let custom_ids = state.db.list_custom_cover_ids().unwrap_or_default();
    let library: Vec<Value> = list_library_inner(&state, None)?
        .into_iter()
        .map(|it| {
            let hc = custom_ids.contains(&it.stable_id);
            library_item_to_json(it, hc)
        })
        .collect();
    let extensions = state.db.list_extensions_by_media(None)?;
    let repos = state.db.list_repos(None)?;
    Ok(json!({
        "settings": settings,
        "library": library,
        "extensions": extensions,
        "repos": repos,
    }))
}

#[tauri::command]
async fn cancel_bridge_request(
    state: State<'_, AppState>,
    method: Option<String>,
    tag: Option<String>,
) -> Result<usize, String> {
    let method_filter = method
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty());
    let tag_filter = tag
        .as_deref()
        .map(str::trim)
        .filter(|s| !s.is_empty());
    Ok(state
        .bridge
        .cancel_active_requests_tagged(method_filter, tag_filter)
        .await)
}

#[tauri::command]
fn edit_library_item_metadata(
    state: State<'_, AppState>,
    stable_id: String,
    title: String,
    author: Option<String>,
    category: Option<String>,
) -> Result<Value, String> {
    let mut updated = state.db.edit_library_item_metadata(
        &stable_id,
        &title,
        author.as_deref(),
        category.as_deref(),
    )?;
    let has_custom = state.db.is_custom_cover(&updated.stable_id);
    updated.cover_url = hydrate_cover_for_ui(updated.cover_url.take(), true);
    Ok(library_item_to_json(updated, has_custom))
}

#[tauri::command]
fn set_library_custom_cover(
    state: State<'_, AppState>,
    stable_id: String,
    file_path: String,
) -> Result<Value, String> {
    use sha2::{Digest, Sha256};
    let clean_path = file_path.trim();
    if clean_path.is_empty() {
        return Err("Caminho da imagem vazio.".into());
    }
    let meta = std::fs::metadata(clean_path).map_err(|e| format!("Não foi possível ler o arquivo: {e}"))?;
    if !meta.is_file() || meta.len() == 0 || meta.len() > 20 * 1024 * 1024 {
        return Err("Arquivo de capa inválido ou excede 20 MB.".into());
    }
    let bytes = std::fs::read(clean_path).map_err(|e| format!("Erro lendo imagem: {e}"))?;
    let mime = validate_cover_bytes(&bytes)?;
    if mime != "image/avif" {
        if let Some((w, h)) = GlobalCacheManager::image_dimensions_header(&bytes) {
            if (w as u64) * (h as u64) > 40_000_000 {
                return Err(format!("Imagem excede limite seguro de 40 MP ({w}x{h})."));
            }
        }
    }
    // Content-addressed key automatically busts WebKit/WebView2 caches on cover replacement.
    let key = hex::encode(Sha256::digest(&bytes));
    state.cache.put_cover_with_thumb(&key, mime, &bytes)?;
    let nox_uri = format!("noxcover://{key}");
    let mut updated = state.db.update_library_item_cover(&stable_id, &nox_uri)?;
    updated.cover_url = hydrate_cover_for_ui(updated.cover_url.take(), false);
    Ok(library_item_to_json(updated, true))
}

#[tauri::command]
fn set_library_custom_cover_data_url(
    state: State<'_, AppState>,
    stable_id: String,
    data_url: String,
) -> Result<Value, String> {
    use base64::Engine as _;
    use sha2::{Digest, Sha256};
    let trimmed = data_url.trim();
    let b64_part = trimmed
        .split_once(";base64,")
        .map(|(_, b)| b)
        .ok_or_else(|| "Formato data URL inválido.".to_string())?;
    let bytes = base64::engine::general_purpose::STANDARD
        .decode(b64_part.trim())
        .map_err(|e| format!("Falha ao decodificar imagem: {e}"))?;
    let mime = validate_cover_bytes(&bytes)?;
    if mime != "image/avif" {
        if let Some((w, h)) = GlobalCacheManager::image_dimensions_header(&bytes) {
            if (w as u64) * (h as u64) > 40_000_000 {
                return Err(format!("Imagem excede limite seguro de 40 MP ({w}x{h})."));
            }
        }
    }
    let key = hex::encode(Sha256::digest(&bytes));
    state.cache.put_cover_with_thumb(&key, mime, &bytes)?;
    let nox_uri = format!("noxcover://{key}");
    let mut updated = state.db.update_library_item_cover(&stable_id, &nox_uri)?;
    updated.cover_url = hydrate_cover_for_ui(updated.cover_url.take(), false);
    Ok(library_item_to_json(updated, true))
}

#[tauri::command]
fn reset_library_custom_cover(
    state: State<'_, AppState>,
    stable_id: String,
) -> Result<Value, String> {
    let mut updated = state.db.reset_library_item_cover(&stable_id)?;
    updated.cover_url = hydrate_cover_for_ui(updated.cover_url.take(), false);
    Ok(library_item_to_json(updated, false))
}

#[tauri::command]
async fn upgrade_work_cover_if_better(
    state: State<'_, AppState>,
    stable_id: Option<String>,
    pkg_name: String,
    source_id: String,
    current_cover_url: Option<String>,
    candidate_cover_url: String,
    referer: Option<String>,
) -> Result<Value, String> {
    let cand = candidate_cover_url.trim().to_string();
    if cand.is_empty() {
        return Ok(json!({ "upgraded": false }));
    }
    if let Some(ref sid_key) = stable_id {
        if !sid_key.is_empty() && state.db.is_custom_cover(sid_key) {
            return Ok(json!({ "upgraded": false, "skippedCustom": true }));
        }
    }
    let prev_key = current_cover_url.as_deref().and_then(|u| {
        extract_cover_hash(u)
            .map(str::to_string)
            .or_else(|| {
                let t = u.trim();
                if t.is_empty() { None } else { Some(GlobalCacheManager::hash_key(&source_id, t)) }
            })
    });
    let prev_dims = prev_key.as_deref().and_then(|k| state.cache.cover_dimensions(k));
    let prev_area = prev_dims.map(|(w, h)| (w as u64) * (h as u64)).unwrap_or(0);

    let resolved_url = resolve_cover_url(
        state.clone(),
        pkg_name,
        source_id.clone(),
        cand.clone(),
        Some(false),
        Some(true),
        referer,
    )
    .await?;
    let cand_key = extract_cover_hash(&resolved_url).map(str::to_string);
    let cand_dims = cand_key.as_deref().and_then(|k| state.cache.cover_dimensions(k));
    let cand_area = cand_dims.map(|(w, h)| (w as u64) * (h as u64)).unwrap_or(0);
    let is_upgrade = cand_area > prev_area || (prev_area == 0 && cand_key.is_some());

    let mut updated_item_json = Value::Null;
    if is_upgrade {
        if let (Some(ref sid_key), Some(ref ck)) = (&stable_id, &cand_key) {
            if !sid_key.is_empty() {
                let db_cover = format!("noxcover://{ck}");
                let orig_http = if cand.starts_with("http://") || cand.starts_with("https://") {
                    Some(cand.as_str())
                } else {
                    None
                };
                if let Ok(Some(mut dto)) = state.db.upgrade_library_item_source_cover(sid_key, &db_cover, orig_http) {
                    dto.cover_url = hydrate_cover_for_ui(dto.cover_url.take(), false);
                    updated_item_json = library_item_to_json(dto, false);
                }
            }
        }
    }
    Ok(json!({
        "upgraded": is_upgrade,
        "coverUrl": resolved_url,
        "width": cand_dims.map(|d| d.0),
        "height": cand_dims.map(|d| d.1),
        "prevWidth": prev_dims.map(|d| d.0),
        "prevHeight": prev_dims.map(|d| d.1),
        "updatedItem": updated_item_json,
    }))
}

#[tauri::command]
fn get_cover_info(state: State<'_, AppState>, cover_url: String) -> Result<Value, String> {
    let trimmed = cover_url.trim();
    let Some(key) = extract_cover_hash(trimmed) else {
        return Ok(json!({ "found": false, "raw": trimmed }));
    };
    let full = state.cache.cover_metadata("covers", key);
    let thumb = state.cache.cover_metadata("thumbs", key);
    let is_thumb_req = trimmed.contains("noxthumb");
    let chosen = if is_thumb_req { thumb.as_ref().or(full.as_ref()) } else { full.as_ref().or(thumb.as_ref()) };
    Ok(json!({
        "found": chosen.is_some(),
        "key": key,
        "requestedBucket": if is_thumb_req { "thumbs" } else { "covers" },
        "width": chosen.map(|x| x.0),
        "height": chosen.map(|x| x.1),
        "bytes": chosen.map(|x| x.2),
        "mime": chosen.map(|x| x.3.clone()),
        "hasFull": full.is_some(),
        "fullWidth": full.as_ref().map(|x| x.0),
        "fullHeight": full.as_ref().map(|x| x.1),
        "fullBytes": full.as_ref().map(|x| x.2),
        "hasThumb": thumb.is_some(),
        "thumbWidth": thumb.as_ref().map(|x| x.0),
        "thumbHeight": thumb.as_ref().map(|x| x.1),
        "thumbBytes": thumb.as_ref().map(|x| x.2),
    }))
}

#[tauri::command]
fn upsert_library_item(app: tauri::AppHandle, state: State<'_, AppState>, item: LibraryItemDto) -> Result<(), String> {
    let mut clean = item;
    if clean.original_cover_url.as_deref().map(str::trim).unwrap_or("").is_empty() {
        if let Some(ref c) = clean.cover_url {
            if c.starts_with("http://") || c.starts_with("https://") {
                clean.original_cover_url = Some(c.clone());
            }
        }
    }
    clean.cover_url = normalize_cover_for_db(clean.cover_url, &state.cache);
    state.db.upsert_library_item(&clean)?;
    emit_new_achievements(&app, &state.db);
    Ok(())
}

#[tauri::command]
fn find_library_duplicates(
    state: State<'_, AppState>,
    content_type: Option<String>,
) -> Result<Vec<crate::db::DuplicateGroupDto>, String> {
    let mut groups = state.db.find_library_duplicates(content_type.as_deref())?;
    for g in &mut groups {
        for it in &mut g.items {
            it.cover_url = hydrate_cover_for_ui(it.cover_url.take(), true);
        }
    }
    Ok(groups)
}

#[tauri::command]
#[allow(clippy::too_many_arguments)]
fn migrate_library_work(
    state: State<'_, AppState>,
    old_stable_id: String,
    old_source_pkg: String,
    old_url: String,
    new_item: LibraryItemDto,
    new_source_pkg: String,
    migrate_progress: Option<bool>,
    migrate_history: Option<bool>,
    migrate_category: Option<bool>,
    migrate_trackers: Option<bool>,
    keep_old_copy: Option<bool>,
) -> Result<Value, String> {
    let mut clean = new_item;
    clean.cover_url = normalize_cover_for_db(clean.cover_url, &state.cache);
    state.db.migrate_library_work(
        &old_stable_id,
        &old_source_pkg,
        &old_url,
        &clean,
        &new_source_pkg,
        migrate_progress.unwrap_or(true),
        migrate_history.unwrap_or(true),
        migrate_category.unwrap_or(true),
        migrate_trackers.unwrap_or(true),
        keep_old_copy.unwrap_or(false),
    )
}

#[tauri::command]
fn list_external_repos(state: State<'_, AppState>) -> Result<Vec<ExternalRepoDto>, String> {
    state.db.list_external_repos()
}

#[tauri::command]
async fn add_external_repo(
    state: State<'_, AppState>,
    url: String,
    forced_format: Option<String>,
) -> Result<ExternalRepoDto, String> {
    let (safe_url, detected, body) = fetch_and_detect_repo(&url).await.map_err(|e| e.to_string())?;
    let effective = match forced_format.as_deref() {
        Some("stremio") => ExternalRepoFormat::Stremio,
        Some("nuvio_js") => ExternalRepoFormat::NuvioJs,
        Some("cloudstream") => ExternalRepoFormat::Cloudstream,
        Some("aniyomi") => ExternalRepoFormat::Aniyomi,
        _ => detected,
    };
    let dto = match effective {
        ExternalRepoFormat::Stremio => {
            let m = parse_stremio_manifest(&safe_url, &body).map_err(|e| e.to_string())?;
            let canon = canonicalize_stremio_url(&m.manifest_url).unwrap_or_else(|_| m.manifest_url.clone());
            if let Ok(existing) = state.db.list_external_repos() {
                if existing.iter().any(|r| {
                    r.format == "Stremio"
                        && canonicalize_stremio_url(&r.url).unwrap_or_else(|_| r.url.clone()) == canon
                }) {
                    return Err("Este addon Stremio já está instalado (URL duplicada).".into());
                }
            }
            ExternalRepoDto {
                id: format!("stremio:{}", m.id.to_lowercase()),
                name: m.name,
                format: "Stremio".into(),
                url: canon,
                enabled: true,
                item_count: m.catalogs.len() as i64,
                added_at: chrono::Utc::now().to_rfc3339(),
            }
        }
        ExternalRepoFormat::NuvioJs => {
            let repo_id = format!("nuvio:{}", compute_external_source_id(ExternalRepoFormat::NuvioJs, &safe_url));
            let (name, plugins) = fetch_nuvio_repo_plugins(&repo_id, &safe_url, Some(&body))
                .await
                .map_err(|e| e.to_string())?;
            let count = plugins.len() as i64;
            let dto = ExternalRepoDto {
                id: repo_id.clone(),
                name,
                format: "Nuvio JS".into(),
                url: safe_url,
                enabled: true,
                item_count: count,
                added_at: chrono::Utc::now().to_rfc3339(),
            };
            state.db.upsert_external_repo(&dto)?;
            let cache_dtos = plugins.into_iter().map(plugin_entry_to_dto).collect::<Vec<_>>();
            let _ = state.db.replace_external_repo_cache(&repo_id, &cache_dtos);
            return Ok(dto);
        }
        ExternalRepoFormat::Cloudstream => {
            let repo_id = format!("cloudstream:{}", compute_external_source_id(ExternalRepoFormat::Cloudstream, &safe_url));
            let (name, plugins) = fetch_cloudstream_repo_plugins(&repo_id, &safe_url, Some(&body))
                .await
                .map_err(|e| e.to_string())?;
            let count = plugins.len() as i64;
            let dto = ExternalRepoDto {
                id: repo_id.clone(),
                name,
                format: "CloudStream".into(),
                url: safe_url,
                enabled: true,
                item_count: count,
                added_at: chrono::Utc::now().to_rfc3339(),
            };
            state.db.upsert_external_repo(&dto)?;
            let cache_dtos = plugins.into_iter().map(plugin_entry_to_dto).collect::<Vec<_>>();
            let _ = state.db.replace_external_repo_cache(&repo_id, &cache_dtos);
            return Ok(dto);
        }
        ExternalRepoFormat::Aniyomi => ExternalRepoDto {
            id: format!("aniyomi:{safe_url}"),
            name: "Aniyomi Index".into(),
            format: "Aniyomi".into(),
            url: safe_url,
            enabled: true,
            item_count: 0,
            added_at: chrono::Utc::now().to_rfc3339(),
        },
    };
    state.db.upsert_external_repo(&dto)?;
    Ok(dto)
}

#[tauri::command]
fn toggle_external_repo(state: State<'_, AppState>, id: String, enabled: bool) -> Result<(), String> {
    state.db.toggle_external_repo(&id, enabled)
}

#[tauri::command]
fn remove_external_repo(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.db.remove_external_repo(&id)
}

#[tauri::command]
fn validate_nuvio_script(source: String) -> Result<(), String> {
    validate_nuvio_js_source(&source).map_err(|e| e.to_string())
}

#[tauri::command]
async fn run_nuvio_js(source: String, call_expr: String) -> Result<Value, String> {
    tokio::task::spawn_blocking(move || {
        execute_nuvio_js_sandboxed(&source, &call_expr).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| format!("Falha interna ao executar plugin Nuvio JS: {e}"))?
}

fn plugin_entry_to_dto(e: ExternalRepoPluginEntry) -> ExternalRepoPluginDto {
    let sid = e.source_id;
    ExternalRepoPluginDto {
        id: e.id,
        repo_id: e.repo_id,
        format: e.format,
        internal_name: e.internal_name,
        name: e.name,
        version: e.version,
        url: e.url,
        icon_url: e.icon_url,
        description: e.description,
        language: e.language,
        tv_types: e.tv_types,
        authors: e.authors,
        file_hash: e.file_hash,
        file_size: e.file_size,
        status: e.status,
        is_nsfw: e.is_nsfw,
        source_id: sid,
        source_id_str: sid.to_string(),
    }
}

#[tauri::command]
async fn list_external_repo_plugins(
    state: State<'_, AppState>,
    repo_id: Option<String>,
    refresh: Option<bool>,
) -> Result<Vec<ExternalRepoPluginDto>, String> {
    let want_refresh = refresh.unwrap_or(false);
    if !want_refresh {
        let cached = state.db.list_external_repo_cache(repo_id.as_deref())?;
        if !cached.is_empty() {
            return Ok(cached);
        }
    }
    let repos = state.db.list_external_repos()?;
    for repo in repos {
        if let Some(ref rid) = repo_id {
            if repo.id != *rid { continue; }
        }
        if repo.format == "CloudStream" {
            if let Ok((name, plugins)) = fetch_cloudstream_repo_plugins(&repo.id, &repo.url, None).await {
                let dtos = plugins.into_iter().map(plugin_entry_to_dto).collect::<Vec<_>>();
                let _ = state.db.replace_external_repo_cache(&repo.id, &dtos);
                let mut updated = repo.clone();
                updated.name = name;
                updated.item_count = dtos.len() as i64;
                let _ = state.db.upsert_external_repo(&updated);
            }
        } else if repo.format == "Nuvio JS" {
            if let Ok((name, plugins)) = fetch_nuvio_repo_plugins(&repo.id, &repo.url, None).await {
                let dtos = plugins.into_iter().map(plugin_entry_to_dto).collect::<Vec<_>>();
                let _ = state.db.replace_external_repo_cache(&repo.id, &dtos);
                let mut updated = repo.clone();
                updated.name = name;
                updated.item_count = dtos.len() as i64;
                let _ = state.db.upsert_external_repo(&updated);
            }
        }
    }
    state.db.list_external_repo_cache(repo_id.as_deref())
}

#[tauri::command]
async fn install_external_plugin(
    state: State<'_, AppState>,
    repo_id: String,
    plugin_id: String,
) -> Result<InstalledExternalPluginDto, String> {
    let entries = state.db.list_external_repo_cache(Some(&repo_id))?;
    let entry = entries
        .into_iter()
        .find(|p| p.id == plugin_id)
        .ok_or_else(|| "Plugin não encontrado no cache do repositório.".to_string())?;
    let safe_url = nox_core_external::validate_external_url(&entry.url).map_err(|e| e.to_string())?;
    let resp = state
        .http_client
        .get(&safe_url)
        .send()
        .await
        .map_err(|e| format!("Falha baixando plugin: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("HTTP {} baixando plugin {}", resp.status().as_u16(), entry.name));
    }
    let bytes = resp.bytes().await.map_err(|e| e.to_string())?;
    if bytes.is_empty() || (bytes.len() as u64) > nox_core_external::MAX_PLUGIN_BYTES {
        return Err("Tamanho do plugin inválido ou excede limite de segurança.".into());
    }
    use sha2::{Digest, Sha256};
    let actual_sha = hex::encode(Sha256::digest(&bytes));
    let expected_sha = normalize_sha256_hex(&entry.file_hash);
    if !expected_sha.is_empty() && actual_sha != expected_sha {
        return Err(format!(
            "SHA-256 divergente para {}: esperado {}, obtido {}.",
            entry.name,
            &expected_sha[..expected_sha.len().min(12)],
            &actual_sha[..actual_sha.len().min(12)]
        ));
    }
    let plugins_dir = state.data_root.join("external_plugins");
    std::fs::create_dir_all(&plugins_dir).map_err(|e| e.to_string())?;
    let id_hash = BridgeManager::origin_hash(&entry.id);
    let safe_name = format!("{}_{}", crate::storage::sanitize_segment(&entry.internal_name), &id_hash[..8.min(id_hash.len())]);
    let nonce = chrono::Utc::now().timestamp_nanos_opt().unwrap_or(0);

    let (local_path, plugin_class, provider_names, has_main_page, supports_search, is_resolver_only, supported_types, main_pages) = if entry.format == "CloudStream" {
        let cs3_path = plugins_dir.join(format!("{safe_name}.cs3"));
        let staging_cs3 = plugins_dir.join(format!("{safe_name}.staging.{nonce}.cs3"));
        std::fs::write(&staging_cs3, &bytes).map_err(|e| e.to_string())?;
        let info = validate_cs3_archive(&staging_cs3).map_err(|e| {
            let _ = std::fs::remove_file(&staging_cs3);
            e.to_string()
        })?;
        if info.has_native_libs {
            let _ = std::fs::remove_file(&staging_cs3);
            return Err("Plugin .cs3 contém bibliotecas nativas (.so) e foi bloqueado pelo sandbox.".into());
        }
        let load_res = load_cs3_into_bridge(&state, &staging_cs3, &info).await.map_err(|e| {
            let _ = std::fs::remove_file(&staging_cs3);
            e
        })?;
        let pa = load_res
            .get("addedProviders")
            .or_else(|| load_res.get("providers"))
            .and_then(|x| x.as_array())
            .filter(|a| !a.is_empty())
            .or_else(|| load_res.get("providers").and_then(|x| x.as_array()));
        let Some(arr) = pa.filter(|a| !a.is_empty()) else {
            let _ = std::fs::remove_file(&staging_cs3);
            return Err(format!(
                "O plugin {} foi baixado, mas não registrou nenhum provedor compatível.",
                entry.name
            ));
        };
        let names: Vec<String> = arr
            .iter()
            .filter_map(|p| p.get("name").and_then(|x| x.as_str()).map(|s| s.trim().to_string()))
            .filter(|s| !s.is_empty())
            .collect();
        let first_p = &arr[0];
        let has_mp = first_p.get("hasMainPage").and_then(|v| v.as_bool()).unwrap_or(true);
        let sup_search = first_p.get("supportsSearch").and_then(|v| v.as_bool()).unwrap_or(true);
        let resolver_only = first_p.get("isResolverOnly").and_then(|v| v.as_bool()).unwrap_or(false);
        let sup_types: Vec<String> = first_p
            .get("supportedTypes")
            .and_then(|v| v.as_array())
            .map(|a| a.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
            .unwrap_or_else(|| entry.tv_types.clone());
        let main_pgs: Vec<Value> = first_p
            .get("mainPages")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let pnames = if names.is_empty() { vec![entry.name.clone()] } else { names };
        let bak_cs3 = plugins_dir.join(format!("{safe_name}.bak.{nonce}.cs3"));
        let had_bak = cs3_path.is_file() && std::fs::rename(&cs3_path, &bak_cs3).is_ok();
        if let Err(e) = std::fs::rename(&staging_cs3, &cs3_path) {
            if had_bak {
                let _ = std::fs::rename(&bak_cs3, &cs3_path);
            }
            let _ = std::fs::remove_file(&staging_cs3);
            return Err(format!("Falha substituindo plugin .cs3 (versão anterior mantida): {e}"));
        }
        let _ = std::fs::remove_file(&bak_cs3);
        (cs3_path.to_string_lossy().into_owned(), info.plugin_class_name, pnames, has_mp, sup_search, resolver_only, sup_types, main_pgs)
    } else if entry.format == "Nuvio JS" {
        let src = String::from_utf8_lossy(&bytes).into_owned();
        validate_nuvio_js_source(&src).map_err(|e| e.to_string())?;
        let js_path = plugins_dir.join(format!("{safe_name}.js"));
        let staging_js = plugins_dir.join(format!("{safe_name}.staging.{nonce}.js"));
        std::fs::write(&staging_js, src.as_bytes()).map_err(|e| e.to_string())?;
        let bak_js = plugins_dir.join(format!("{safe_name}.bak.{nonce}.js"));
        let had_bak = js_path.is_file() && std::fs::rename(&js_path, &bak_js).is_ok();
        if let Err(e) = std::fs::rename(&staging_js, &js_path) {
            if had_bak {
                let _ = std::fs::rename(&bak_js, &js_path);
            }
            let _ = std::fs::remove_file(&staging_js);
            return Err(format!("Falha substituindo plugin Nuvio JS: {e}"));
        }
        let _ = std::fs::remove_file(&bak_js);
        let has_catalog = src.contains("getCatalog") || src.contains("getHome");
        let has_search = src.contains("function search") || src.contains("search:") || src.contains("search =");
        let resolver_only = !has_catalog && !has_search;
        (js_path.to_string_lossy().into_owned(), String::new(), vec![entry.name.clone()], has_catalog, has_search, resolver_only, entry.tv_types.clone(), vec![])
    } else {
        return Err(format!("Formato de plugin não suportado para instalação direta: {}", entry.format));
    };

    let dto = InstalledExternalPluginDto {
        id: entry.id,
        repo_id: entry.repo_id,
        format: entry.format,
        internal_name: entry.internal_name,
        name: entry.name,
        version: entry.version,
        source_url: safe_url,
        local_path,
        plugin_class,
        provider_names,
        sha256: actual_sha,
        language: entry.language,
        icon_url: entry.icon_url,
        description: entry.description,
        enabled: true,
        source_id: entry.source_id,
        source_id_str: entry.source_id.to_string(),
        installed_at: chrono::Utc::now().to_rfc3339(),
        has_main_page,
        supports_search,
        is_resolver_only,
        supported_types,
        main_pages,
    };
    state.db.upsert_installed_external_plugin(&dto)?;
    Ok(dto)
}

#[tauri::command]
fn list_installed_external_plugins(state: State<'_, AppState>) -> Result<Vec<InstalledExternalPluginDto>, String> {
    state.db.list_installed_external_plugins()
}

#[tauri::command]
fn toggle_external_plugin(state: State<'_, AppState>, id: String, enabled: bool) -> Result<(), String> {
    state.db.toggle_installed_external_plugin(&id, enabled)
}

#[tauri::command]
async fn uninstall_external_plugin(state: State<'_, AppState>, id: String) -> Result<(), String> {
    let existing = state
        .db
        .list_installed_external_plugins()
        .unwrap_or_default()
        .into_iter()
        .find(|p| p.id == id);
    if let Some(p) = existing {
        if p.format == "CloudStream" && !p.plugin_class.is_empty() {
            let origin = format!("cs3:{}", p.plugin_class);
            let origin_hash = BridgeManager::origin_hash(&origin);
            state.bridge.unload_worker(&origin).await;
            let _ = std::fs::remove_dir_all(state.bridge.ext_jars_dir(&origin_hash));
        }
    }
    if let Some(path) = state.db.remove_installed_external_plugin(&id)? {
        if !path.is_empty() {
            let _ = std::fs::remove_file(&path);
        }
    }
    Ok(())
}

#[tauri::command]
async fn check_external_plugin_updates(state: State<'_, AppState>) -> Result<Vec<Value>, String> {
    let installed = state.db.list_installed_external_plugins()?;
    let cached = state.db.list_external_repo_cache(None)?;
    let mut updates = Vec::new();
    for inst in installed {
        if let Some(avail) = cached.iter().find(|c| c.id == inst.id || (c.repo_id == inst.repo_id && c.internal_name == inst.internal_name)) {
            let inst_vc = inst.version.trim().parse::<i64>().unwrap_or(0);
            let avail_vc = avail.version.trim().parse::<i64>().unwrap_or(0);
            if is_extension_update_available(inst_vc, &inst.version, avail_vc, &avail.version) {
                updates.push(json!({
                    "id": inst.id,
                    "repoId": inst.repo_id,
                    "name": inst.name,
                    "format": inst.format,
                    "installedVersion": inst.version,
                    "availableVersion": avail.version,
                }));
            }
        }
    }
    Ok(updates)
}

async fn load_cs3_into_bridge(
    state: &AppState,
    cs3_path: &std::path::Path,
    info: &nox_core_external::ValidatedCs3,
) -> Result<Value, String> {
    let res = state.bridge.ensure_resources()?;
    if !state.bridge.sandbox.available {
        return Err(state.bridge.sandbox.detail.clone());
    }
    let cur_bridge_sha = state.bridge.current_bridge_sha256();
    let origin = format!("cs3:{}", info.plugin_class_name);
    let origin_hash = BridgeManager::origin_hash(&origin);
    let out_dir = state.bridge.ext_jars_dir(&origin_hash);
    std::fs::create_dir_all(&out_dir).map_err(|e| e.to_string())?;
    let jar_name = "plugin.jar";
    let meta_name = "meta.json";
    let jar_file = out_dir.join(jar_name);
    let meta_file = out_dir.join(meta_name);
    let jar_cache_valid = jar_file.is_file()
        && meta_file.is_file()
        && std::fs::read_to_string(&meta_file)
            .ok()
            .and_then(|s| serde_json::from_str::<Value>(&s).ok())
            .map(|m| {
                m.get("apkSha256").and_then(|v| v.as_str()).unwrap_or("") == info.sha256
                    && (cur_bridge_sha.is_empty()
                        || m.get("bridgeSha256").and_then(|v| v.as_str()).unwrap_or("") == cur_bridge_sha)
            })
            .unwrap_or(false);
    if !jar_cache_valid {
        // Unload active worker before overwriting plugin.jar to avoid Windows file locks.
        state.bridge.unload_worker(&origin).await;
        #[cfg(target_os = "windows")]
        {
            let res_c = res.clone();
            let p_c = cs3_path.to_path_buf();
            let out_c = out_dir.clone();
            tokio::task::spawn_blocking(move || {
                crate::win_appcontainer::run_convert_in_appcontainer(&res_c, &p_c, &out_c, jar_name, meta_name)
            })
            .await
            .map_err(|e| format!("Falha thread conversão .cs3 AppContainer: {e}"))??;
        }
        #[cfg(not(target_os = "windows"))]
        {
            let mut cmd = build_convert_command(&res, &state.bridge.sandbox, cs3_path, &out_dir, jar_name, meta_name)?;
            cmd.stdout(Stdio::piped()).stderr(Stdio::piped());
            let output = cmd.output().await.map_err(|e| format!("Falha convertendo .cs3: {e}"))?;
            if !output.status.success() {
                let err = String::from_utf8_lossy(&output.stderr);
                return Err(format!("Conversão .cs3 falhou: {}", err.chars().take(300).collect::<String>()));
            }
        }
    }
    #[cfg(target_os = "linux")]
    let container_jar = format!("/ext/{jar_name}");
    #[cfg(not(target_os = "linux"))]
    let container_jar = jar_file.to_string_lossy().into_owned();
    state
        .bridge
        .call_rpc(
            &origin,
            "cs3_load",
            json!({
                "jarPath": container_jar,
                "pluginClass": info.plugin_class_name,
            }),
        )
        .await
}

fn is_cs3_not_loaded_error(err: &str) -> bool {
    err.contains("CS3_PROVIDER_NOT_LOADED") || err.contains("No CloudStream provider loaded")
}

async fn ensure_cs3_loaded_for_origin(state: &AppState, origin: &str) -> Result<Value, String> {
    let plugin_class = origin.strip_prefix("cs3:").unwrap_or(origin);
    let installed = state.db.list_installed_external_plugins()?;
    let plugin = installed
        .into_iter()
        .find(|p| p.format == "CloudStream" && p.plugin_class == plugin_class)
        .ok_or_else(|| "Fonte CloudStream não instalada neste perfil.".to_string())?;
    let cs3_path = PathBuf::from(&plugin.local_path);
    if !cs3_path.is_file() {
        return Err("Arquivo do plugin CloudStream não encontrado. Reinstale a fonte em Extensões.".into());
    }
    let info = validate_cs3_archive(&cs3_path).map_err(|e| e.to_string())?;
    if info.has_native_libs {
        return Err("Plugin .cs3 contém bibliotecas nativas (.so) e foi bloqueado pelo sandbox.".into());
    }
    let res = load_cs3_into_bridge(state, &cs3_path, &info).await?;
    Ok(res)
}

async fn call_cs3_rpc(
    state: &AppState,
    origin: &str,
    method: &str,
    params: Value,
) -> Result<Value, String> {
    match state.bridge.call_rpc(origin, method, params.clone()).await {
        Ok(val) => Ok(val),
        Err(err) if is_cs3_not_loaded_error(&err) => {
            ensure_cs3_loaded_for_origin(state, origin).await?;
            state.bridge.call_rpc(origin, method, params).await
        }
        Err(err) => Err(err),
    }
}

#[tauri::command]
async fn cs3_provider_info(
    state: State<'_, AppState>,
    origin: String,
    provider: Option<String>,
) -> Result<Value, String> {
    let params = json!({ "provider": provider.unwrap_or_default() });
    let info = state.bridge.call_rpc(&origin, "cs3_provider_info", params.clone()).await;
    match info {
        Ok(v) if v.get("loaded").and_then(|x| x.as_bool()).unwrap_or(false) => Ok(v),
        _ => {
            ensure_cs3_loaded_for_origin(&state, &origin).await?;
            state.bridge.call_rpc(&origin, "cs3_provider_info", params).await
        }
    }
}

#[tauri::command]
async fn cs3_home(
    state: State<'_, AppState>,
    origin: String,
    provider: String,
    page: Option<i32>,
    name: Option<String>,
    data: Option<String>,
) -> Result<Value, String> {
    call_cs3_rpc(
        &state,
        &origin,
        "cs3_home",
        json!({
            "provider": provider,
            "page": page.unwrap_or(1),
            "name": name.unwrap_or_default(),
            "data": data.unwrap_or_default(),
        }),
    )
    .await
}

#[tauri::command]
async fn nuvio_execute_plugin(
    state: State<'_, AppState>,
    plugin_id: String,
    tmdb_id: String,
    media_type: String,
    season: Option<i32>,
    episode: Option<i32>,
    settings_json: Option<String>,
) -> Result<Value, String> {
    let list = state.db.list_installed_external_plugins()?;
    let plugin = list
        .into_iter()
        .find(|p| p.id == plugin_id && p.format == "Nuvio JS")
        .ok_or_else(|| "Plugin Nuvio JS não instalado.".to_string())?;
    let source = std::fs::read_to_string(&plugin.local_path)
        .map_err(|e| format!("Erro lendo plugin JS local: {e}"))?;
    let tmdb_key = state.db.get_setting("external.tmdbApiKey").ok().flatten().and_then(|raw| serde_json::from_str::<String>(&raw).ok());
    let scraper_id = plugin.internal_name.clone();
    tokio::task::spawn_blocking(move || {
        execute_nuvio_plugin(
            &source,
            &scraper_id,
            &tmdb_id,
            &media_type,
            season,
            episode,
            settings_json.as_deref(),
            tmdb_key.as_deref(),
        )
        .map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| format!("Falha worker Nuvio JS: {e}"))?
}

fn load_nuvio_plugin_context(
    state: &AppState,
    plugin_id: &str,
) -> Result<(String, String, Option<String>, Option<String>), String> {
    let list = state.db.list_installed_external_plugins()?;
    let plugin = list
        .into_iter()
        .find(|p| p.id == plugin_id && p.format == "Nuvio JS")
        .ok_or_else(|| "Plugin Nuvio JS não instalado.".to_string())?;
    let source = std::fs::read_to_string(&plugin.local_path)
        .map_err(|e| format!("Erro lendo plugin JS local: {e}"))?;
    let tmdb_key = state
        .db
        .get_setting("external.tmdbApiKey")
        .ok()
        .flatten()
        .and_then(|raw| serde_json::from_str::<String>(&raw).ok());
    let settings_json = state
        .db
        .get_setting(&format!("external.nuvioSettings.{plugin_id}"))
        .ok()
        .flatten();
    Ok((source, plugin.internal_name, settings_json, tmdb_key))
}

#[tauri::command]
async fn nuvio_catalog(
    state: State<'_, AppState>,
    plugin_id: String,
    page: Option<i32>,
) -> Result<Value, String> {
    let (source, scraper_id, settings_json, tmdb_key) = load_nuvio_plugin_context(&state, &plugin_id)?;
    tokio::task::spawn_blocking(move || {
        execute_nuvio_catalog(
            &source,
            &scraper_id,
            page,
            settings_json.as_deref(),
            tmdb_key.as_deref(),
        )
        .map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| format!("Falha worker Nuvio JS catálogo: {e}"))?
}

#[tauri::command]
async fn nuvio_search(
    state: State<'_, AppState>,
    plugin_id: String,
    query: String,
    page: Option<i32>,
) -> Result<Value, String> {
    let (source, scraper_id, settings_json, tmdb_key) = load_nuvio_plugin_context(&state, &plugin_id)?;
    tokio::task::spawn_blocking(move || {
        execute_nuvio_search(
            &source,
            &scraper_id,
            &query,
            page,
            settings_json.as_deref(),
            tmdb_key.as_deref(),
        )
        .map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| format!("Falha worker Nuvio JS busca: {e}"))?
}

#[tauri::command]
async fn nuvio_meta(
    state: State<'_, AppState>,
    plugin_id: String,
    item_id: String,
    media_type: String,
) -> Result<Value, String> {
    let (source, scraper_id, settings_json, tmdb_key) = load_nuvio_plugin_context(&state, &plugin_id)?;
    tokio::task::spawn_blocking(move || {
        execute_nuvio_meta(
            &source,
            &scraper_id,
            &item_id,
            &media_type,
            settings_json.as_deref(),
            tmdb_key.as_deref(),
        )
        .map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| format!("Falha worker Nuvio JS detalhes: {e}"))?
}

#[tauri::command]
async fn nuvio_aggregate_streams(
    state: State<'_, AppState>,
    tmdb_id: String,
    media_type: String,
    season: Option<i32>,
    episode: Option<i32>,
) -> Result<Value, String> {
    let plugins: Vec<_> = state
        .db
        .list_installed_external_plugins()?
        .into_iter()
        .filter(|p| p.enabled && p.format == "Nuvio JS")
        .collect();
    if plugins.is_empty() || tmdb_id.trim().is_empty() {
        return Ok(Value::Array(Vec::new()));
    }
    let tmdb_key = state
        .db
        .get_setting("external.tmdbApiKey")
        .ok()
        .flatten()
        .and_then(|raw| serde_json::from_str::<String>(&raw).ok());
    let mut set = tokio::task::JoinSet::new();
    for plugin in plugins {
        let settings_json = state
            .db
            .get_setting(&format!("external.nuvioSettings.{}", plugin.id))
            .ok()
            .flatten();
        let tid = tmdb_id.clone();
        let mt = media_type.clone();
        let tk = tmdb_key.clone();
        set.spawn(async move {
            let Ok(source) = std::fs::read_to_string(&plugin.local_path) else { return None };
            let sid = plugin.internal_name.clone();
            let fut = tokio::task::spawn_blocking(move || {
                execute_nuvio_plugin(&source, &sid, &tid, &mt, season, episode, settings_json.as_deref(), tk.as_deref()).ok()
            });
            let val = tokio::time::timeout(std::time::Duration::from_secs(12), fut).await.ok()?.ok()??;
            let arr = val.as_array()?;
            let mut out = Vec::new();
            for s in arr {
                let mut v = s.clone();
                if let Some(obj) = v.as_object_mut() {
                    obj.entry("addonName").or_insert_with(|| json!(plugin.name));
                    obj.entry("addonId").or_insert_with(|| json!(plugin.id));
                    obj.entry("ecosystem").or_insert_with(|| json!("Nuvio JS"));
                }
                out.push(v);
            }
            Some(out)
        });
    }
    let mut all_streams: Vec<Value> = Vec::new();
    while let Some(res) = set.join_next().await {
        if let Ok(Some(mut chunk)) = res {
            all_streams.append(&mut chunk);
        }
    }
    Ok(Value::Array(all_streams))
}

#[tauri::command]
async fn stremio_aggregate_streams(
    state: State<'_, AppState>,
    content_type: String,
    video_id: String,
    exclude_manifest_url: Option<String>,
) -> Result<Value, String> {
    let repos: Vec<_> = state
        .db
        .list_external_repos()?
        .into_iter()
        .filter(|r| r.enabled && r.format == "Stremio")
        .collect();
    if repos.is_empty() {
        return Ok(Value::Array(Vec::new()));
    }
    let excl = exclude_manifest_url
        .as_deref()
        .map(|u| canonicalize_stremio_url(u).unwrap_or_else(|_| u.trim().to_string()))
        .unwrap_or_default();
    let mut set = tokio::task::JoinSet::new();
    for repo in repos {
        let canon = canonicalize_stremio_url(&repo.url).unwrap_or_else(|_| repo.url.clone());
        if !excl.is_empty() && canon == excl {
            continue;
        }
        let ct = content_type.clone();
        let vid = video_id.clone();
        set.spawn(async move {
            let task = async move {
                let (safe_url, body) = {
                    let cache = stremio_manifest_cache();
                    let guard = cache.lock().await;
                    if let Some((ts, su, b)) = guard.get(&repo.url) {
                        if ts.elapsed() < std::time::Duration::from_secs(900) {
                            Some((su.clone(), b.clone()))
                        } else {
                            None
                        }
                    } else {
                        None
                    }
                }
                .unwrap_or_else(|| (String::new(), String::new()));
                let (safe_url, body) = if !safe_url.is_empty() {
                    (safe_url, body)
                } else {
                    let (su, _fmt, b) = fetch_and_detect_repo(&repo.url).await.ok()?;
                    let mut guard = stremio_manifest_cache().lock().await;
                    guard.insert(repo.url.clone(), (std::time::Instant::now(), su.clone(), b.clone()));
                    (su, b)
                };
                let manifest = parse_stremio_manifest(&safe_url, &body).ok()?;
                if !is_resource_supported(&manifest, "stream", &ct, Some(&vid)) {
                    return None;
                }
                let streams = fetch_stremio_streams(&repo.url, &ct, &vid).await.ok()?;
                let mut out = Vec::new();
                for s in streams {
                    if let Ok(mut v) = serde_json::to_value(s) {
                        v["addonName"] = json!(repo.name);
                        v["addonId"] = json!(repo.id);
                        v["ecosystem"] = json!("Stremio");
                        out.push(v);
                    }
                }
                Some(out)
            };
            tokio::time::timeout(std::time::Duration::from_secs(6), task).await.ok().flatten()
        });
    }
    let mut all_streams: Vec<Value> = Vec::new();
    while let Some(res) = set.join_next().await {
        if let Ok(Some(mut chunk)) = res {
            all_streams.append(&mut chunk);
        }
    }
    Ok(Value::Array(all_streams))
}

fn stremio_manifest_cache() -> &'static tokio::sync::Mutex<std::collections::HashMap<String, (std::time::Instant, String, String)>> {
    static CACHE: std::sync::OnceLock<tokio::sync::Mutex<std::collections::HashMap<String, (std::time::Instant, String, String)>>> = std::sync::OnceLock::new();
    CACHE.get_or_init(|| tokio::sync::Mutex::new(std::collections::HashMap::new()))
}

#[tauri::command]
async fn stremio_aggregate_subtitles(
    state: State<'_, AppState>,
    content_type: String,
    video_id: String,
) -> Result<Value, String> {
    let repos: Vec<_> = state
        .db
        .list_external_repos()?
        .into_iter()
        .filter(|r| r.enabled && r.format == "Stremio")
        .collect();
    if repos.is_empty() {
        return Ok(Value::Array(Vec::new()));
    }
    let mut set = tokio::task::JoinSet::new();
    for repo in repos {
        let ct = content_type.clone();
        let vid = video_id.clone();
        set.spawn(async move {
            let task = async move {
                let (safe_url, body) = {
                    let cache = stremio_manifest_cache();
                    let guard = cache.lock().await;
                    if let Some((ts, su, b)) = guard.get(&repo.url) {
                        if ts.elapsed() < std::time::Duration::from_secs(900) {
                            Some((su.clone(), b.clone()))
                        } else {
                            None
                        }
                    } else {
                        None
                    }
                }
                .unwrap_or_else(|| (String::new(), String::new()));
                let (safe_url, body) = if !safe_url.is_empty() {
                    (safe_url, body)
                } else {
                    let (su, _fmt, b) = fetch_and_detect_repo(&repo.url).await.ok()?;
                    let mut guard = stremio_manifest_cache().lock().await;
                    guard.insert(repo.url.clone(), (std::time::Instant::now(), su.clone(), b.clone()));
                    (su, b)
                };
                let manifest = parse_stremio_manifest(&safe_url, &body).ok()?;
                if !is_resource_supported(&manifest, "subtitles", &ct, Some(&vid)) {
                    return None;
                }
                let subs = fetch_stremio_subtitles(&repo.url, &ct, &vid).await.ok()?;
                let mut out = Vec::new();
                for sub in subs {
                    if let Ok(mut v) = serde_json::to_value(sub) {
                        v["addonName"] = json!(repo.name);
                        out.push(v);
                    }
                }
                Some(out)
            };
            tokio::time::timeout(std::time::Duration::from_secs(4), task).await.ok().flatten()
        });
    }
    let mut all_subs: Vec<Value> = Vec::new();
    while let Some(res) = set.join_next().await {
        if let Ok(Some(mut chunk)) = res {
            all_subs.append(&mut chunk);
        }
    }
    Ok(Value::Array(all_subs))
}

#[tauri::command]
async fn stremio_catalog(
    manifest_url: String,
    content_type: String,
    catalog_id: String,
    search_query: Option<String>,
    skip: Option<u32>,
    genre: Option<String>,
) -> Result<Value, String> {
    let items = fetch_stremio_catalog_filtered(
        &manifest_url,
        &content_type,
        &catalog_id,
        search_query.as_deref(),
        skip,
        genre.as_deref(),
    )
    .await
    .map_err(|e| e.to_string())?;
    serde_json::to_value(items).map_err(|e| e.to_string())
}

#[tauri::command]
async fn stremio_meta(
    manifest_url: String,
    content_type: String,
    item_id: String,
) -> Result<Value, String> {
    let meta = fetch_stremio_meta(&manifest_url, &content_type, &item_id)
        .await
        .map_err(|e| e.to_string())?;
    serde_json::to_value(meta).map_err(|e| e.to_string())
}

#[tauri::command]
async fn stremio_manifest(manifest_url: String) -> Result<Value, String> {
    let (safe_url, _fmt, body) = fetch_and_detect_repo(&manifest_url).await.map_err(|e| e.to_string())?;
    let m = parse_stremio_manifest(&safe_url, &body).map_err(|e| e.to_string())?;
    serde_json::to_value(m).map_err(|e| e.to_string())
}

#[tauri::command]
async fn stremio_subtitles(
    manifest_url: String,
    content_type: String,
    video_id: String,
) -> Result<Value, String> {
    let subs = fetch_stremio_subtitles(&manifest_url, &content_type, &video_id)
        .await
        .map_err(|e| e.to_string())?;
    serde_json::to_value(subs).map_err(|e| e.to_string())
}

#[tauri::command]
async fn stremio_streams(
    manifest_url: String,
    content_type: String,
    video_id: String,
) -> Result<Value, String> {
    let streams = fetch_stremio_streams(&manifest_url, &content_type, &video_id)
        .await
        .map_err(|e| e.to_string())?;
    serde_json::to_value(streams).map_err(|e| e.to_string())
}

#[tauri::command]
fn inspect_cs3_file(path: String) -> Result<Value, String> {
    let v = validate_cs3_archive(std::path::Path::new(&path)).map_err(|e| e.to_string())?;
    serde_json::to_value(v).map_err(|e| e.to_string())
}

#[tauri::command]
async fn cs3_load_plugin(
    state: State<'_, AppState>,
    cs3_path: String,
) -> Result<Value, String> {
    let p = PathBuf::from(&cs3_path);
    let info = validate_cs3_archive(&p).map_err(|e| e.to_string())?;
    if info.has_native_libs {
        return Err("Plugin .cs3 contém bibliotecas nativas .so e foi bloqueado pela política de sandbox.".into());
    }
    let res = state.bridge.ensure_resources()?;
    let sandbox = crate::sandbox::check_sandbox();
    if !sandbox.available {
        return Err(sandbox.detail);
    }
    let origin = format!("cs3:{}", info.plugin_class_name);
    let origin_hash = BridgeManager::origin_hash(&origin);
    let out_dir = state.bridge.ext_jars_dir(&origin_hash);
    std::fs::create_dir_all(&out_dir).map_err(|e| e.to_string())?;
    let jar_name = "plugin.jar";
    let meta_name = "meta.json";
    #[cfg(target_os = "windows")]
    {
        let res_c = res.clone();
        let p_c = p.clone();
        let out_c = out_dir.clone();
        tokio::task::spawn_blocking(move || {
            crate::win_appcontainer::run_convert_in_appcontainer(&res_c, &p_c, &out_c, jar_name, meta_name)
        })
        .await
        .map_err(|e| format!("Falha thread conversão .cs3 AppContainer: {e}"))??;
    }
    #[cfg(not(target_os = "windows"))]
    {
        let mut cmd = build_convert_command(&res, &sandbox, &p, &out_dir, jar_name, meta_name)?;
        cmd.stdout(Stdio::piped()).stderr(Stdio::piped());
        let output = cmd.output().await.map_err(|e| format!("Falha convertendo .cs3: {e}"))?;
        if !output.status.success() {
            let err = String::from_utf8_lossy(&output.stderr);
            return Err(format!("Conversão .cs3 falhou: {}", err.chars().take(300).collect::<String>()));
        }
    }
    #[cfg(target_os = "linux")]
    let container_jar = format!("/ext/{jar_name}");
    #[cfg(not(target_os = "linux"))]
    let container_jar = out_dir.join(jar_name).to_string_lossy().into_owned();
    state
        .bridge
        .call_rpc(
            &origin,
            "cs3_load",
            json!({
                "jarPath": container_jar,
                "pluginClass": info.plugin_class_name,
            }),
        )
        .await
}

#[tauri::command]
async fn cs3_search(
    state: State<'_, AppState>,
    origin: String,
    provider: String,
    query: String,
) -> Result<Value, String> {
    call_cs3_rpc(
        &state,
        &origin,
        "cs3_search",
        json!({ "provider": provider, "query": query }),
    )
    .await
}

#[tauri::command]
async fn cs3_load_details(
    state: State<'_, AppState>,
    origin: String,
    provider: String,
    url: String,
) -> Result<Value, String> {
    call_cs3_rpc(
        &state,
        &origin,
        "cs3_load_details",
        json!({ "provider": provider, "url": url }),
    )
    .await
}

#[tauri::command]
async fn cs3_extract_links(
    state: State<'_, AppState>,
    origin: String,
    provider: String,
    data: String,
) -> Result<Value, String> {
    call_cs3_rpc(
        &state,
        &origin,
        "cs3_extract_links",
        json!({ "provider": provider, "data": data }),
    )
    .await
}

#[tauri::command]
async fn torrent_get_policy(state: State<'_, AppState>) -> Result<nox_core_torrent::TorrentPolicy, String> {
    Ok(state.torrent.get_policy().await)
}

#[tauri::command]
async fn torrent_set_policy(
    state: State<'_, AppState>,
    policy: nox_core_torrent::TorrentPolicy,
) -> Result<nox_core_torrent::TorrentPolicy, String> {
    state.torrent.set_policy(policy).await
}

#[tauri::command]
async fn torrent_start_stream(
    state: State<'_, AppState>,
    request: nox_core_torrent::TorrentStreamRequest,
) -> Result<nox_core_torrent::TorrentStreamInfo, String> {
    state.torrent.start_stream(request).await
}

#[tauri::command]
async fn torrent_list_sessions(state: State<'_, AppState>) -> Result<Vec<nox_core_torrent::TorrentStreamInfo>, String> {
    Ok(state.torrent.list_sessions().await)
}

#[tauri::command]
async fn torrent_list_files(
    state: State<'_, AppState>,
    info_hash: String,
) -> Result<Vec<nox_core_torrent::TorrentFileInfo>, String> {
    state.torrent.list_files(&info_hash).await
}

#[tauri::command]
async fn torrent_stop_stream(
    state: State<'_, AppState>,
    info_hash: String,
) -> Result<(), String> {
    state.torrent.stop_stream(&info_hash).await
}

#[tauri::command]
async fn torrent_stop_all(state: State<'_, AppState>) -> Result<(), String> {
    state.torrent.stop_all().await;
    Ok(())
}

#[tauri::command]
async fn torrent_cleanup_cache(state: State<'_, AppState>) -> Result<u64, String> {
    state.torrent.cleanup_cache().await
}

fn parse_debrid_provider(id: &str) -> Result<nox_core_external::debrid::DebridProviderId, String> {
    match id.trim().to_ascii_lowercase().as_str() {
        "torbox" => Ok(nox_core_external::debrid::DebridProviderId::Torbox),
        "real_debrid" | "real-debrid" | "realdebrid" => Ok(nox_core_external::debrid::DebridProviderId::RealDebrid),
        "alldebrid" | "all-debrid" => Ok(nox_core_external::debrid::DebridProviderId::Alldebrid),
        "premiumize" => Ok(nox_core_external::debrid::DebridProviderId::Premiumize),
        "debrid_link" | "debrid-link" | "debridlink" => Ok(nox_core_external::debrid::DebridProviderId::DebridLink),
        other => Err(format!("Provedor Debrid desconhecido: {other}")),
    }
}

fn debrid_vault_key(provider: nox_core_external::debrid::DebridProviderId) -> String {
    format!("debrid_{}_api_key", provider.id())
}

#[derive(serde::Serialize)]
#[serde(rename_all = "camelCase")]
struct DebridProviderStatusDto {
    id: String,
    display_name: String,
    official_docs_url: String,
    supports_instant_cache: bool,
    instant_cache_note: String,
    configured: bool,
}

#[tauri::command]
fn debrid_list_providers(state: State<'_, AppState>) -> Result<Vec<DebridProviderStatusDto>, String> {
    let vault_dir = state.data_root.join("vault");
    let mut out = Vec::with_capacity(nox_core_external::debrid::DebridProviderId::ALL.len());
    for p in nox_core_external::debrid::DebridProviderId::ALL {
        let configured = load_local_secret(&vault_dir, &debrid_vault_key(p))
            .ok()
            .flatten()
            .map(|s| !s.trim().is_empty())
            .unwrap_or(false);
        out.push(DebridProviderStatusDto {
            id: p.id().to_string(),
            display_name: p.display_name().to_string(),
            official_docs_url: p.official_docs_url().to_string(),
            supports_instant_cache: p.supports_instant_cache(),
            instant_cache_note: p.instant_cache_note().to_string(),
            configured,
        });
    }
    Ok(out)
}

#[tauri::command]
fn debrid_save_key(state: State<'_, AppState>, provider_id: String, api_key: String) -> Result<(), String> {
    let provider = parse_debrid_provider(&provider_id)?;
    let trimmed = api_key.trim();
    if trimmed.is_empty() {
        return Err("A chave de API não pode ficar vazia.".into());
    }
    save_local_secret(&state.data_root.join("vault"), &debrid_vault_key(provider), trimmed)
}

#[tauri::command]
fn debrid_delete_key(state: State<'_, AppState>, provider_id: String) -> Result<(), String> {
    let provider = parse_debrid_provider(&provider_id)?;
    delete_local_secret(&state.data_root.join("vault"), &debrid_vault_key(provider))
}

#[tauri::command]
async fn debrid_check_account(
    state: State<'_, AppState>,
    provider_id: String,
    api_key_override: Option<String>,
    base_url_override: Option<String>,
) -> Result<nox_core_external::debrid::DebridAccountInfo, String> {
    let provider = parse_debrid_provider(&provider_id)?;
    let vault_dir = state.data_root.join("vault");
    let key = match api_key_override.filter(|s| !s.trim().is_empty()) {
        Some(k) => k,
        None => load_local_secret(&vault_dir, &debrid_vault_key(provider))?
            .filter(|s| !s.trim().is_empty())
            .ok_or_else(|| "Nenhuma chave configurada para este provedor Debrid.".to_string())?,
    };
    tokio::task::spawn_blocking(move || {
        let mut client = nox_core_external::debrid::DebridClient::new(std::time::Duration::from_secs(15))
            .map_err(|e| e.to_string())?;
        if let Some(u) = base_url_override.filter(|s| !s.trim().is_empty()) {
            let parsed = url::Url::parse(u.trim()).map_err(|_| "base_url_override inválida".to_string())?;
            let host = parsed.host_str().unwrap_or("");
            if !matches!(host, "127.0.0.1" | "localhost" | "::1") {
                return Err("Override de endpoint Debrid permitido apenas para localhost em testes.".into());
            }
            client.set_base_override(provider, u);
        }
        client.check_account(provider, &key).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn debrid_check_cached(
    state: State<'_, AppState>,
    provider_id: String,
    hashes: Vec<String>,
) -> Result<std::collections::HashMap<String, bool>, String> {
    let provider = parse_debrid_provider(&provider_id)?;
    let vault_dir = state.data_root.join("vault");
    let key = load_local_secret(&vault_dir, &debrid_vault_key(provider))?
        .filter(|s| !s.trim().is_empty())
        .ok_or_else(|| "Nenhuma chave configurada para este provedor Debrid.".to_string())?;
    tokio::task::spawn_blocking(move || {
        let client = nox_core_external::debrid::DebridClient::new(std::time::Duration::from_secs(15))
            .map_err(|e| e.to_string())?;
        client.check_cached(provider, &key, &hashes).map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
async fn debrid_resolve_magnet(
    state: State<'_, AppState>,
    provider_id: String,
    magnet: String,
    season: Option<u32>,
    episode: Option<u32>,
    preferred_file_id: Option<String>,
) -> Result<nox_core_external::debrid::DebridResolvedStream, String> {
    let provider = parse_debrid_provider(&provider_id)?;
    let vault_dir = state.data_root.join("vault");
    let key = load_local_secret(&vault_dir, &debrid_vault_key(provider))?
        .filter(|s| !s.trim().is_empty())
        .ok_or_else(|| "Nenhuma chave configurada para este provedor Debrid.".to_string())?;
    tokio::task::spawn_blocking(move || {
        let client = nox_core_external::debrid::DebridClient::new(std::time::Duration::from_secs(20))
            .map_err(|e| e.to_string())?;
        let session = client
            .add_magnet_and_list_files(provider, &key, &magnet)
            .map_err(|e| e.to_string())?;
        let chosen = nox_core_external::debrid::select_episode_file(
            &session.files,
            season,
            episode,
            preferred_file_id.as_deref(),
        )
        .ok_or_else(|| "Nenhum arquivo de vídeo compatível encontrado no magnet.".to_string())?;
        let res = client
            .resolve_file_download(provider, &key, &session.torrent_id, chosen)
            .map_err(|e| e.to_string());
        if res.is_err() && provider == nox_core_external::debrid::DebridProviderId::RealDebrid {
            let _ = client.cleanup_real_debrid_torrent(&key, &session.torrent_id);
        }
        res
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
fn mpv_set_render_size(state: State<'_, AppState>, width: usize, height: usize) {
    state.mpv.set_render_size(width, height);
}

#[tauri::command]
async fn mpv_prewarm(state: State<'_, AppState>) -> Result<bool, String> {
    let mpv = state.mpv.clone();
    tokio::task::spawn_blocking(move || mpv.ensure_initialized())
        .await
        .map_err(|e| e.to_string())??;
    Ok(true)
}

#[tauri::command]
fn scan_local_folder(state: State<'_, AppState>, custom_path: Option<String>) -> Result<Vec<LocalItem>, String> {
    if let Some(p) = custom_path {
        let root = PathBuf::from(p);
        if !root.exists() {
            return Err("Pasta local configurada não está disponível.".into());
        }
        return scan_unified_local_folder(&root);
    }
    let base = PathBuf::from(&crate::storage::load_config(&state.data_root).base_dir);
    if !base.exists() || !base.is_dir() {
        return Err(format!(
            "Armazenamento local indisponível ou desconectado: {}",
            base.display()
        ));
    }
    let mut seen = std::collections::HashSet::new();
    let mut all = Vec::new();
    for sub in ["local", "localanime", "localnovel", "localstreaming"] {
        let dir = base.join(sub);
        if !dir.exists() {
            let _ = std::fs::create_dir(&dir);
        }
        if let Ok(items) = scan_unified_local_folder(&dir) {
            for item in items {
                if seen.insert(item.path.clone()) {
                    all.push(item);
                }
            }
        }
    }
    all.sort_by(|a, b| {
        nox_core_domain::natural_cmp(
            a.work_title.as_deref().unwrap_or(&a.title),
            b.work_title.as_deref().unwrap_or(&b.title),
        )
        .then_with(|| nox_core_domain::natural_cmp(&a.title, &b.title))
    });
    Ok(all)
}

#[tauri::command]
fn list_local_archive(state: State<'_, AppState>, path: String, _root_override: Option<String>) -> Result<Vec<String>, String> {
    // Always enforce canonical containment under configured local media roots (ignore untrusted root_override).
    let base = PathBuf::from(&crate::storage::load_config(&state.data_root).base_dir);
    let allowed_roots = vec![
        base.join("local"),
        base.join("localanime"),
        base.join("localnovel"),
        base.join("localstreaming"),
    ];
    let safe = crate::local_source::ensure_canonical_under_any_root(&allowed_roots, std::path::Path::new(&path))?;
    list_archive_entries_safe(&safe)
}

#[tauri::command]
fn sanitize_novel_markup(raw_html: String) -> String {
    sanitize_novel_html(&raw_html)
}

#[tauri::command]
fn get_player_capabilities() -> PlayerCapabilities {
    detect_player_capabilities()
}

#[tauri::command]
async fn play_with_mpv(req: PlayRequest) -> Result<String, String> {
    launch_mpv(req).await
}

#[tauri::command]
fn mpv_get_status(state: State<'_, AppState>) -> EmbeddedPlayerStatus {
    state.mpv.status()
}

#[tauri::command]
fn mpv_load(
    state: State<'_, AppState>,
    source: String,
    title: String,
    start_seconds: Option<f64>,
    subtitle_paths: Option<Vec<String>>,
    headers: Option<std::collections::HashMap<String, String>>,
) -> Result<EmbeddedPlayerStatus, String> {
    let subs = subtitle_paths.unwrap_or_default();
    let hdrs = headers.unwrap_or_default();
    let st = state
        .mpv
        .load(&source, &title, start_seconds.unwrap_or(0.0), &subs, &hdrs)?;
    if let Ok(all_prefs) = state.db.get_all_settings() {
        state.mpv.apply_preferences_if_changed(&all_prefs);
    }
    Ok(st)
}

#[tauri::command]
fn mpv_command_action(
    state: State<'_, AppState>,
    action: String,
    value: String,
) -> Result<EmbeddedPlayerStatus, String> {
    state.mpv.action(&action, &value)
}

#[tauri::command]
fn mpv_get_frame(state: State<'_, AppState>, last_seq: Option<u64>) -> tauri::ipc::Response {
    if let Some(ls) = last_seq {
        let Some((seq, w, h, rgba)) = state.mpv.snapshot_frame_since(ls) else {
            return tauri::ipc::Response::new(Vec::new());
        };
        let mut out = Vec::with_capacity(16 + rgba.len());
        out.extend_from_slice(&seq.to_le_bytes());
        out.extend_from_slice(&(w as u32).to_le_bytes());
        out.extend_from_slice(&(h as u32).to_le_bytes());
        out.extend_from_slice(&rgba);
        return tauri::ipc::Response::new(out);
    }
    let (w, h, rgba) = state.mpv.snapshot_frame();
    if w == 0 || h == 0 || rgba.is_empty() {
        return tauri::ipc::Response::new(Vec::new());
    }
    let seq = state.mpv.current_frame_seq();
    let mut out = Vec::with_capacity(16 + rgba.len());
    out.extend_from_slice(&seq.to_le_bytes());
    out.extend_from_slice(&(w as u32).to_le_bytes());
    out.extend_from_slice(&(h as u32).to_le_bytes());
    out.extend_from_slice(&rgba);
    tauri::ipc::Response::new(out)
}

#[tauri::command]
fn cancel_update_download(state: State<'_, AppState>) {
    state.update_cancel.store(true, Ordering::SeqCst);
}

#[tauri::command]
fn relaunch_after_update(app: tauri::AppHandle) {
    app.restart();
}

#[tauri::command]
async fn download_and_apply_update(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    manifest_url: String,
    pubkey_b64: String,
    allow_prerelease: bool,
    target_override: Option<String>,
) -> Result<Value, String> {
    state.update_cancel.store(false, Ordering::SeqCst);
    let url = if manifest_url.trim().is_empty() {
        std::env::var("NOX_UPDATE_MANIFEST_URL").unwrap_or_else(|_| DEFAULT_UPDATE_MANIFEST_URL.into())
    } else {
        manifest_url
    };
    fn is_allowed_update_url(raw: &str) -> bool {
        let Ok(parsed) = url::Url::parse(raw.trim()) else { return false };
        match parsed.scheme() {
            "https" => true,
            "http" => matches!(parsed.host_str(), Some("127.0.0.1") | Some("localhost") | Some("::1")),
            _ => false,
        }
    }
    if !is_allowed_update_url(&url) {
        return Err("URL do manifesto de atualização deve usar HTTPS (ou localhost em testes locais).".into());
    }
    if pubkey_b64.trim().is_empty() {
        return Err("Chave pública Ed25519 obrigatória para aplicar atualização.".into());
    }
    let client = &state.http_client;
    let resp = client
        .get(&url)
        .timeout(std::time::Duration::from_secs(120))
        .send()
        .await
        .map_err(|e| format!("Falha de rede verificando atualização: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("Servidor retornou HTTP {}", resp.status().as_u16()));
    }
    let manifest: UpdateManifest = resp
        .json()
        .await
        .map_err(|e| format!("Manifesto inválido: {e}"))?;
    let target = current_target_key();
    let check = evaluate_manifest(env!("CARGO_PKG_VERSION"), &target, &manifest, allow_prerelease)?;
    if !check.update_available {
        return Err(check.status);
    }
    let asset = check.asset.ok_or("Sem pacote compatível para esta plataforma")?;
    if !is_allowed_update_url(&asset.url) {
        return Err("URL do pacote de atualização deve usar HTTPS (ou localhost em testes locais).".into());
    }
    let mut bin_resp = client
        .get(&asset.url)
        .timeout(std::time::Duration::from_secs(120))
        .send()
        .await
        .map_err(|e| format!("Falha baixando atualização: {e}"))?;
    if !bin_resp.status().is_success() {
        return Err(format!("Falha no download (HTTP {})", bin_resp.status().as_u16()));
    }
    let total = bin_resp.content_length().or(asset.size_bytes).unwrap_or(0);
    let mut buf: Vec<u8> = Vec::with_capacity((total as usize).min(256 * 1024 * 1024));
    while let Some(chunk) = bin_resp
        .chunk()
        .await
        .map_err(|e| format!("Download interrompido: {e}"))?
    {
        if state.update_cancel.load(Ordering::SeqCst) {
            return Err("Atualização cancelada pelo usuário.".into());
        }
        buf.extend_from_slice(&chunk);
        let pct = if total > 0 {
            ((buf.len() as f64 / total as f64) * 100.0).min(100.0)
        } else {
            0.0
        };
        let _ = app.emit("update-progress", json!({ "downloaded": buf.len(), "total": total, "percent": pct }));
    }

    let is_windows_installer = cfg!(target_os = "windows") && asset.url.to_lowercase().ends_with(".exe");
    let target_path = if let Some(ov) = target_override.filter(|s| !s.trim().is_empty()) {
        PathBuf::from(ov)
    } else if is_windows_installer {
        state.data_root.join("updates").join("Project-Nox-Setup.exe")
    } else if let Ok(appimage) = std::env::var("APPIMAGE") {
        PathBuf::from(appimage)
    } else {
        std::env::current_exe().map_err(|e| e.to_string())?
    };
    if let Some(parent) = target_path.parent() {
        let _ = std::fs::create_dir_all(parent);
    }

    let sha = crate::updater::apply_verified_update_atomic(
        &target_path,
        &buf,
        &asset,
        &pubkey_b64,
    )?;

    #[cfg(target_os = "windows")]
    if is_windows_installer {
        // Silent full-bundle NSIS upgrade updating exe, jre/, bridge JAR, libmpv-2.dll, tdjson.dll, ocr/
        let _ = std::process::Command::new(&target_path).arg("/S").spawn();
    }

    Ok(json!({
        "applied": true,
        "newVersion": check.latest_version,
        "sha256": sha,
        "targetPath": target_path.to_string_lossy(),
        "sizeBytes": buf.len(),
        "fullBundleInstaller": is_windows_installer,
    }))
}

#[tauri::command]
fn detect_language_smart(
    sample_text: String,
    target_lang: String,
    force_translate: Option<bool>,
) -> LanguageDetectionVerdict {
    crate::translation::detect_chapter_language_with_force(
        &sample_text,
        &target_lang,
        force_translate.unwrap_or(false),
    )
}

#[tauri::command]
fn list_ai_providers() -> Vec<TranslationProviderInfo> {
    list_validated_providers()
}

#[tauri::command]
fn save_api_secret(state: State<'_, AppState>, key: String, value: String) -> Result<(), String> {
    save_local_secret(&state.data_root.join("vault"), &key, &value)
}

#[tauri::command]
fn has_api_secret(state: State<'_, AppState>, key: String) -> Result<bool, String> {
    Ok(load_local_secret(&state.data_root.join("vault"), &key)?.is_some())
}

#[tauri::command]
fn discord_update_presence(
    state: State<'_, AppState>,
    app_id: String,
    payload: DiscordPresencePayload,
) -> Result<SanitizedDiscordActivity, String> {
    let eff = crate::integrations::resolve_discord_app_id(&app_id);
    state.discord_ipc.update_presence(eff, &payload)
}

#[tauri::command]
fn discord_ipc_status(
    state: State<'_, AppState>,
    app_id: Option<String>,
) -> Result<DiscordIpcStatusSnapshot, String> {
    let eff = crate::integrations::resolve_discord_app_id(app_id.as_deref().unwrap_or(""));
    Ok(state.discord_ipc.probe_status(eff))
}

#[tauri::command]
fn discord_clear_presence(state: State<'_, AppState>) -> Result<Value, String> {
    state.discord_ipc.clear_activity();
    Ok(json!({ "ok": true }))
}

#[tauri::command]
fn discord_oauth_status(state: State<'_, AppState>) -> Result<Value, String> {
    let account = crate::integrations::load_discord_connected_account(&state.db);
    let vault_dir = state.data_root.join("vault");
    let has_token = crate::integrations::has_discord_oauth_token(&state.db, &vault_dir);
    Ok(json!({
        "connected": account.is_some() && has_token,
        "account": account,
        "redirectUri": crate::integrations::DISCORD_OAUTH_REDIRECT_URI,
    }))
}

#[tauri::command]
fn discord_oauth_cancel(state: State<'_, AppState>) -> Result<Value, String> {
    state.discord_oauth_cancel.store(true, Ordering::SeqCst);
    Ok(json!({ "ok": true }))
}

#[tauri::command]
fn discord_oauth_disconnect(state: State<'_, AppState>) -> Result<Value, String> {
    state.discord_oauth_cancel.store(true, Ordering::SeqCst);
    let vault_dir = state.data_root.join("vault");
    crate::integrations::clear_discord_oauth_with_vault(&state.db, &vault_dir);
    Ok(json!({ "ok": true, "connected": false }))
}

#[tauri::command]
async fn discord_oauth_start(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    app_id: Option<String>,
) -> Result<Value, String> {
    use tauri::Emitter;
    let eff_app_id = crate::integrations::resolve_discord_app_id(app_id.as_deref().unwrap_or("")).to_string();
    state.discord_oauth_cancel.store(true, Ordering::SeqCst);
    tokio::time::sleep(std::time::Duration::from_millis(60)).await;
    state.discord_oauth_cancel.store(false, Ordering::SeqCst);

    let listener = tokio::net::TcpListener::bind(format!("127.0.0.1:{}", crate::integrations::DISCORD_OAUTH_REDIRECT_PORT))
        .await
        .map_err(|e| format!("Porta local {} indisponível ({e}). Feche outro processo usando essa porta e tente novamente.", crate::integrations::DISCORD_OAUTH_REDIRECT_PORT))?;

    let (verifier, challenge, oauth_state) = crate::integrations::generate_discord_pkce_and_state();
    let authorize_url = crate::integrations::build_discord_authorize_url(
        &eff_app_id,
        crate::integrations::DISCORD_OAUTH_REDIRECT_URI,
        &oauth_state,
        &challenge,
    );
    let _ = open_external_url(authorize_url.clone());

    let cancel_flag = state.discord_oauth_cancel.clone();
    let http = state.http_client.clone();
    let db = state.db.clone();
    let vault_dir = state.data_root.join("vault");
    let app_clone = app.clone();
    tauri::async_runtime::spawn(async move {
        let outcome = match crate::integrations::wait_for_discord_oauth_callback(
            listener,
            oauth_state,
            cancel_flag,
            180,
        )
        .await
        {
            Ok(code) => crate::integrations::exchange_discord_oauth_code_and_save_vault(
                &http,
                &db,
                &vault_dir,
                &eff_app_id,
                crate::integrations::DISCORD_OAUTH_REDIRECT_URI,
                &code,
                &verifier,
            )
            .await
            .map(|account| json!({ "status": "connected", "connected": true, "account": account })),
            Err(err) => Err(err),
        };
        match outcome {
            Ok(payload) => {
                let _ = app_clone.emit("nox-discord-oauth", payload);
            }
            Err(err) => {
                let _ = app_clone.emit("nox-discord-oauth", json!({ "status": "error", "connected": false, "error": err }));
            }
        }
    });

    Ok(json!({
        "ok": true,
        "status": "awaiting_browser",
        "authorizeUrl": authorize_url,
        "redirectUri": crate::integrations::DISCORD_OAUTH_REDIRECT_URI,
    }))
}

fn ensure_tdlib_ready_if_session_exists(state: &AppState) -> crate::telegram::TdlibProbe {
    let mut probe = state.tdlib.probe();
    if probe.library_loaded && probe.session_db_present && !probe.authenticated {
        let vault = state.data_root.join("vault");
        let api_id = state
            .db
            .get_setting("tg.apiId")
            .ok()
            .flatten()
            .and_then(|v| serde_json::from_str::<String>(&v).ok())
            .and_then(|s| s.trim().parse::<i32>().ok())
            .filter(|&id| id > 0)
            .unwrap_or(2040);
        let api_hash = load_local_secret(&vault, "telegram_api_hash")
            .ok()
            .flatten()
            .filter(|s| !s.trim().is_empty())
            .unwrap_or_else(|| "b18441a1ff607e10a989891a5462e627".to_string());
        let _ = state.tdlib.start_session(api_id, &api_hash);
        probe = state.tdlib.probe();
    }
    probe
}

#[tauri::command]
fn telegram_status(state: State<'_, AppState>) -> crate::telegram::TdlibProbe {
    let _ = crate::telegram::load_persisted_state_summary(&state.db);
    ensure_tdlib_ready_if_session_exists(&state)
}

#[tauri::command]
fn telegram_start_session(
    state: State<'_, AppState>,
    api_id: Option<i32>,
    api_hash: Option<String>,
) -> Result<Value, String> {
    let vault = state.data_root.join("vault");
    let resolved_id = api_id
        .filter(|&id| id > 0)
        .or_else(|| {
            state
                .db
                .get_setting("tg.apiId")
                .ok()
                .flatten()
                .and_then(|v| serde_json::from_str::<String>(&v).ok())
                .and_then(|s| s.trim().parse::<i32>().ok())
                .filter(|&id| id > 0)
        })
        .unwrap_or(2040);
    let resolved_hash = api_hash
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .or_else(|| {
            load_local_secret(&vault, "telegram_api_hash")
                .ok()
                .flatten()
                .map(|s| s.trim().to_string())
                .filter(|s| !s.is_empty())
        })
        .unwrap_or_else(|| "b18441a1ff607e10a989891a5462e627".to_string());
    state.tdlib.start_session(resolved_id, &resolved_hash)
}

#[tauri::command]
fn telegram_send(state: State<'_, AppState>, request: Value) -> Result<(), String> {
    state.tdlib.send(request)
}

#[tauri::command]
fn telegram_poll(state: State<'_, AppState>, timeout_ms: Option<u64>) -> Option<Value> {
    let sec = (timeout_ms.unwrap_or(200) as f64) / 1000.0;
    state.tdlib.poll(sec.clamp(0.05, 5.0))
}

#[tauri::command]
fn telegram_plan_upload(
    mode: crate::telegram::TelegramUploadMode,
    translation_succeeded: bool,
    skipped_same_language: bool,
    topic_mode: Option<crate::telegram::TelegramTopicMode>,
    message_thread_id: Option<i64>,
) -> crate::telegram::TelegramTransferPlan {
    crate::telegram::plan_cloud_upload_with_topic(
        mode,
        translation_succeeded,
        skipped_same_language,
        topic_mode.unwrap_or(crate::telegram::TelegramTopicMode::Manual),
        message_thread_id,
    )
}

#[tauri::command]
fn telegram_cloud_account_limits(state: State<'_, AppState>) -> crate::telegram_cloud::AccountLimitsDto {
    let probe = ensure_tdlib_ready_if_session_exists(&state);
    let is_prem = if probe.authenticated { state.tdlib.is_premium() } else { false };
    let has_bot = load_local_secret(&state.data_root.join("vault"), "telegram_bot_token")
        .ok()
        .flatten()
        .or_else(|| load_local_secret(&state.data_root, "telegram_bot_token").ok().flatten())
        .map(|s| !s.trim().is_empty())
        .unwrap_or(false);
    crate::telegram_cloud::resolve_account_limits(probe.authenticated, is_prem, has_bot)
}

#[tauri::command]
fn telegram_cloud_list_items(
    state: State<'_, AppState>,
    media_type: Option<String>,
) -> Result<Vec<crate::telegram_cloud::CloudItemDto>, String> {
    state.db.list_tg_cloud_items(media_type.as_deref())
}

#[tauri::command]
fn telegram_cloud_list_queue(
    state: State<'_, AppState>,
) -> Result<Vec<crate::telegram_cloud::CloudQueueJobDto>, String> {
    state.db.list_tg_cloud_queue()
}

#[tauri::command]
fn telegram_cloud_cancel_job(state: State<'_, AppState>, job_id: String) -> Result<bool, String> {
    let active = state.tg_cloud_rt.cancel(&job_id);
    if let Ok(mut jobs) = state.db.list_tg_cloud_queue() {
        if let Some(j) = jobs.iter_mut().find(|x| x.id == job_id) {
            j.status = "CANCELLED".into();
            j.error_msg = "Cancelado pelo usuário. Arquivo local preservado.".into();
            j.updated_at = chrono::Utc::now().to_rfc3339();
            let _ = state.db.upsert_tg_cloud_job(j);
        }
    }
    Ok(active)
}

#[tauri::command]
fn telegram_cloud_delete_item(state: State<'_, AppState>, item_id: String) -> Result<bool, String> {
    Ok(state.db.delete_tg_cloud_item(&item_id)?.is_some())
}

#[tauri::command]
async fn telegram_cloud_enqueue_upload(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    media_type: String,
    work_title: String,
    item_name: String,
    variant: Option<String>,
    local_path: String,
    chat_id: Option<i64>,
    topic_id: Option<i64>,
    delete_local_after_verify: Option<bool>,
    translation_pending: Option<bool>,
) -> Result<crate::telegram_cloud::CloudQueueJobDto, String> {
    use crate::telegram_cloud::{
        can_delete_local_after_upload, compute_file_sha256_streaming,
        format_upload_caption, format_upload_filename, homonymous_topic_title,
        normalize_title_key, resolve_account_limits, send_document_bot_api_streaming,
        validate_single_file_upload, work_topic_title, CloudItemDto, CloudMediaType,
        CloudQueueJobDto, StagedUploadFile,
    };

    let media = CloudMediaType::from_str_lossy(&media_type);
    let var_norm = if matches!(media, CloudMediaType::Anime | CloudMediaType::Streaming) {
        "ORIGINAL".to_string()
    } else {
        match variant.as_deref().unwrap_or("ORIGINAL").to_ascii_uppercase().as_str() {
            "TRANSLATED" => "TRANSLATED".to_string(),
            _ => "ORIGINAL".to_string(),
        }
    };
    let path = PathBuf::from(&local_path);
    let file_meta = tokio::fs::metadata(&path)
        .await
        .map_err(|e| format!("Arquivo local não encontrado: {e}"))?;
    let total_bytes = file_meta.len();
    let bot_token = load_local_secret(&state.data_root.join("vault"), "telegram_bot_token")
        .ok()
        .flatten()
        .or_else(|| load_local_secret(&state.data_root, "telegram_bot_token").ok().flatten())
        .unwrap_or_default();
    let td_probe = ensure_tdlib_ready_if_session_exists(&state);
    let is_prem = if td_probe.authenticated { state.tdlib.is_premium() } else { false };
    let limits = resolve_account_limits(td_probe.authenticated, is_prem, !bot_token.trim().is_empty());
    let file_ext = validate_single_file_upload(media, &path, total_bytes, &limits)?;

    let eff_chat = chat_id.filter(|&c| c != 0).unwrap_or_else(|| {
        let key = match media {
            CloudMediaType::Manga => "tg.mangaChatId",
            CloudMediaType::Anime => "tg.animeChatId",
            CloudMediaType::Novel => "tg.novelChatId",
            CloudMediaType::Streaming => "tg.streamingChatId",
        };
        state.db.get_setting(key)
            .ok().flatten()
            .and_then(|v| serde_json::from_str::<String>(&v).ok())
            .and_then(|s| s.trim().parse::<i64>().ok())
            .filter(|&c| c != 0)
            .or_else(|| {
                state.db.get_setting("tg.chatId")
                    .ok().flatten()
                    .and_then(|v| serde_json::from_str::<String>(&v).ok())
                    .and_then(|s| s.trim().parse::<i64>().ok())
            })
            .unwrap_or(0)
    });
    if eff_chat == 0 {
        return Err("Configure um Grupo / Canal de destino no Telegram Cloud antes de enviar.".into());
    }
    let path_hash = path.clone();
    let (sha256, _) = tokio::task::spawn_blocking(move || compute_file_sha256_streaming(&path_hash))
        .await
        .map_err(|e| e.to_string())??;
    if state.db.has_tg_cloud_duplicate(media.as_str(), &work_title, &item_name, &var_norm, &sha256) {
        return Err("Este arquivo já foi enviado e verificado no Telegram Cloud (duplicata evitada).".into());
    }

    let now = chrono::Utc::now().to_rfc3339();
    let job_id = format!("tgjob-{}-{}", media.as_str().to_lowercase(), &sha256[..12.min(sha256.len())]);
    let _fname = path.file_name().and_then(|s| s.to_str()).unwrap_or("arquivo").to_string();
    let mut job = CloudQueueJobDto {
        id: job_id.clone(),
        direction: "UPLOAD".into(),
        media_type: media.as_str().into(),
        work_title: work_title.clone(),
        item_name: item_name.clone(),
        variant: var_norm.clone(),
        local_path: local_path.clone(),
        chat_id: eff_chat,
        topic_id: topic_id.unwrap_or(0),
        status: "UPLOADING".into(),
        progress_bytes: 0,
        total_bytes,
        sha256: sha256.clone(),
        retry_count: 0,
        error_msg: String::new(),
        updated_at: now.clone(),
    };
    state.db.upsert_tg_cloud_job(&job)?;
    let cancel_flag = state.tg_cloud_rt.register(&job_id);
    let _ = app.emit("telegram-cloud-progress", &job);

    let naming_mode = state
        .db
        .get_setting("tg.namingMode")
        .ok()
        .flatten()
        .and_then(|v| serde_json::from_str::<String>(&v).ok())
        .unwrap_or_else(|| "AUTO_ORGANIZED".into());
    let raw_fname = path.file_name().and_then(|s| s.to_str()).unwrap_or("arquivo").to_string();
    let is_tr = var_norm == "TRANSLATED";
    let upload_filename = if naming_mode == "PRESERVE_ORIGINAL" {
        if is_tr {
            let dot = raw_fname.rfind('.').unwrap_or(raw_fname.len());
            format!("{} - Traduzido{}", &raw_fname[..dot], &raw_fname[dot..])
        } else {
            raw_fname.clone()
        }
    } else if naming_mode == "CUSTOM_TEMPLATE" {
        let tpl = state
            .db
            .get_setting("tg.namingTemplate")
            .ok()
            .flatten()
            .and_then(|v| serde_json::from_str::<String>(&v).ok())
            .unwrap_or_else(|| "{title} - {chapter}.{ext}".into());
        let expanded = tpl
            .replace("{title}", &crate::telegram_cloud::fs_safe_component(&work_title))
            .replace("{chapter}", &crate::telegram_cloud::fs_safe_component(&item_name))
            .replace("{ext}", &file_ext);
        let safe = crate::telegram_cloud::fs_safe_component(&expanded);
        let base_fn = if safe.to_ascii_lowercase().ends_with(&format!(".{file_ext}")) {
            safe
        } else {
            format!("{safe}.{file_ext}")
        };
        if is_tr {
            let dot = base_fn.rfind('.').unwrap_or(base_fn.len());
            format!("{} - Traduzido{}", &base_fn[..dot], &base_fn[dot..])
        } else {
            base_fn
        }
    } else {
        format_upload_filename(media, &work_title, &item_name, &file_ext, is_tr)
    };
    let clean_topic_label = work_topic_title(media, &work_title);
    let homonymous_topic_label = homonymous_topic_title(media, &work_title);
    let normalized_clean = normalize_title_key(&clean_topic_label);
    let normalized_homonymous = normalize_title_key(&homonymous_topic_label);
    let normalized_work = normalize_title_key(&work_title);

    // Load media-scoped ownership from DB items and persisted work destinations so legacy topics
    // are reused cleanly and real homonymous collisions never mix media.
    let existing_items = state.db.list_tg_cloud_items(None).unwrap_or_default();
    let dest_raw = state.db.get_setting("tg.cloudWorkDestinationsJson").ok().flatten().unwrap_or_default();
    let work_dests: Vec<Value> = serde_json::from_str::<String>(&dest_raw)
        .ok()
        .and_then(|s| serde_json::from_str(&s).ok())
        .or_else(|| serde_json::from_str(&dest_raw).ok())
        .unwrap_or_default();
    let topic_claimed_by_other = |tid: i64| -> bool {
        if tid <= 0 {
            return false;
        }
        let by_item = existing_items.iter().any(|it| {
            it.chat_id == eff_chat
                && it.topic_id == tid
                && CloudMediaType::from_str_lossy(&it.media_type) != media
        });
        let by_dest = work_dests.iter().any(|d| {
            let dc = d.get("chatId").and_then(|v| v.as_str()).and_then(|s| s.parse::<i64>().ok()).unwrap_or(0);
            let dt = d.get("topicId").and_then(|v| v.as_i64()).unwrap_or(0);
            let dm = d.get("mediaType").and_then(|v| v.as_str()).unwrap_or("MANGA");
            dc == eff_chat && dt == tid && CloudMediaType::from_str_lossy(dm) != media
        });
        by_item || by_dest
    };

    let mut eff_topic_id = topic_id.filter(|&t| t > 0);
    // 1. Reuse existing topic bound to this exact (chat, mediaType, workTitle) first (preserves legacy topics!).
    if eff_topic_id.is_none() {
        if let Some(tid) = existing_items.iter().find_map(|it| {
            if it.chat_id == eff_chat
                && it.topic_id > 0
                && CloudMediaType::from_str_lossy(&it.media_type) == media
                && normalize_title_key(&it.work_title) == normalized_work
            {
                Some(it.topic_id)
            } else {
                None
            }
        }) {
            eff_topic_id = Some(tid);
        }
    }
    if eff_topic_id.is_none() {
        if let Some(tid) = work_dests.iter().find_map(|d| {
            let dc = d.get("chatId").and_then(|v| v.as_str()).and_then(|s| s.parse::<i64>().ok()).unwrap_or(0);
            let dt = d.get("topicId").and_then(|v| v.as_i64()).unwrap_or(0);
            let dm = d.get("mediaType").and_then(|v| v.as_str()).unwrap_or("MANGA");
            let dtitle = d.get("mangaTitle").and_then(|v| v.as_str()).unwrap_or("");
            if dc == eff_chat && dt > 0 && CloudMediaType::from_str_lossy(dm) == media && normalize_title_key(dtitle) == normalized_work {
                Some(dt)
            } else {
                None
            }
        }) {
            eff_topic_id = Some(tid);
        }
    }
    let mut resolved_topic_title = clean_topic_label.clone();
    if eff_topic_id.is_none() {
        let known_raw = state.db.get_setting("tg.cloudKnownTopicsJson").ok().flatten().unwrap_or_default();
        let mut known_map: serde_json::Map<String, Value> = serde_json::from_str::<String>(&known_raw)
            .ok()
            .and_then(|s| serde_json::from_str(&s).ok())
            .or_else(|| serde_json::from_str(&known_raw).ok())
            .unwrap_or_default();
        let chat_key = eff_chat.to_string();
        let mut clean_collision = false;
        if let Some(arr) = known_map.get(&chat_key).and_then(|v| v.as_array()) {
            for entry in arr {
                let t = entry.get("title").and_then(|v| v.as_str()).unwrap_or("");
                let tid = entry.get("topicId").and_then(|v| v.as_i64()).unwrap_or(0);
                let nt = normalize_title_key(t);
                if tid > 0 && nt == normalized_clean {
                    if topic_claimed_by_other(tid) {
                        clean_collision = true;
                    } else {
                        eff_topic_id = Some(tid);
                        resolved_topic_title = t.to_string();
                        break;
                    }
                }
            }
            if eff_topic_id.is_none() && clean_collision {
                for entry in arr {
                    let t = entry.get("title").and_then(|v| v.as_str()).unwrap_or("");
                    let tid = entry.get("topicId").and_then(|v| v.as_i64()).unwrap_or(0);
                    if tid > 0 && normalize_title_key(t) == normalized_homonymous && !topic_claimed_by_other(tid) {
                        eff_topic_id = Some(tid);
                        resolved_topic_title = t.to_string();
                        break;
                    }
                }
            }
        }
        let is_forum = state.db.get_setting("tg.cloudChatIsForum")
            .ok().flatten()
            .and_then(|v| serde_json::from_str::<bool>(&v).ok())
            .unwrap_or(false);
        let topic_mode = state.db.get_setting("tg.topicMode")
            .ok().flatten()
            .and_then(|v| serde_json::from_str::<String>(&v).ok())
            .unwrap_or_default();
        if eff_topic_id.is_none() && is_forum && topic_mode != "MANUAL" {
            let mut desired = if topic_mode == "AUTO_BY_MEDIA" {
                media.media_topic_name(is_tr).to_string()
            } else if clean_collision {
                homonymous_topic_label.clone()
            } else {
                clean_topic_label.clone()
            };
            let mut matched_existing_tid: Option<i64> = None;
            if td_probe.authenticated {
                if let Ok(remote_topics) = state.tdlib.get_forum_topics(eff_chat) {
                    if !remote_topics.is_empty() {
                        let arr = known_map
                            .entry(chat_key.clone())
                            .or_insert_with(|| json!([]));
                        if let Some(list) = arr.as_array_mut() {
                            for (tid, title) in &remote_topics {
                                let exists = list
                                    .iter()
                                    .any(|e| e.get("topicId").and_then(|v| v.as_i64()) == Some(*tid));
                                if !exists {
                                    list.push(json!({ "topicId": tid, "title": title, "isClosed": false }));
                                }
                            }
                        }
                        let norm_desired = normalize_title_key(&desired);
                        for (tid, title) in &remote_topics {
                            if *tid > 0 && normalize_title_key(title) == norm_desired {
                                if topic_mode == "AUTO_BY_WORK" && topic_claimed_by_other(*tid) {
                                    clean_collision = true;
                                } else {
                                    matched_existing_tid = Some(*tid);
                                    resolved_topic_title = title.clone();
                                    break;
                                }
                            }
                        }
                        if matched_existing_tid.is_none() && clean_collision && topic_mode == "AUTO_BY_WORK" {
                            desired = homonymous_topic_label.clone();
                            for (tid, title) in &remote_topics {
                                if *tid > 0 && normalize_title_key(title) == normalized_homonymous && !topic_claimed_by_other(*tid) {
                                    matched_existing_tid = Some(*tid);
                                    resolved_topic_title = title.clone();
                                    break;
                                }
                            }
                        }
                        if let Ok(serialized) = serde_json::to_string(&Value::Object(known_map.clone())) {
                            if let Ok(val_json) = serde_json::to_string(&serialized) {
                                let _ = state.db.set_setting("tg.cloudKnownTopicsJson", &val_json);
                            }
                        }
                    }
                }
            }
            if let Some(existing_tid) = matched_existing_tid {
                eff_topic_id = Some(existing_tid);
            } else {
                let mut created_tid_opt: Option<i64> = None;
                if !bot_token.trim().is_empty() {
                    if let Ok(Some(tid)) = crate::telegram_cloud::create_forum_topic_bot_api(
                        &state.http_client,
                        "https://api.telegram.org",
                        &bot_token,
                        eff_chat,
                        &desired,
                    ).await {
                        created_tid_opt = Some(tid);
                    }
                }
                if created_tid_opt.is_none() && td_probe.authenticated {
                    if let Ok(tid) = state.tdlib.create_forum_topic(eff_chat, &desired) {
                        created_tid_opt = Some(tid);
                    }
                }
                if let Some(created_tid) = created_tid_opt {
                    eff_topic_id = Some(created_tid);
                    resolved_topic_title = desired.clone();
                    let entry = json!({ "topicId": created_tid, "title": desired, "isClosed": false });
                    match known_map.get_mut(&chat_key).and_then(|v| v.as_array_mut()) {
                        Some(arr) => arr.push(entry),
                        None => { known_map.insert(chat_key, json!([entry])); }
                    }
                    if let Ok(serialized) = serde_json::to_string(&Value::Object(known_map)) {
                        if let Ok(val_json) = serde_json::to_string(&serialized) {
                            let _ = state.db.set_setting("tg.cloudKnownTopicsJson", &val_json);
                        }
                    }
                }
            }
        }
    }
    job.topic_id = eff_topic_id.unwrap_or(0);
    let _ = resolved_topic_title;
    let formatted_caption = format_upload_caption(media, &work_title, &item_name, is_tr);
    let staged_upload = StagedUploadFile::stage(&path, &upload_filename, &state.data_root.join("tmp_tg_stage"))?;
    let staged_path_str = staged_upload.path.to_string_lossy().to_string();

    let result: Result<(i64, String, u64), String> = if cancel_flag.load(Ordering::SeqCst) {
        Err("Cancelado pelo usuário.".into())
    } else if !td_probe.authenticated && !bot_token.trim().is_empty() {
        send_document_bot_api_streaming(
            &state.http_client,
            "https://api.telegram.org",
            &bot_token,
            eff_chat,
            eff_topic_id,
            &staged_upload.path,
            &upload_filename,
            &formatted_caption.text,
            formatted_caption.bold_len_utf16,
        )
        .await
    } else if td_probe.authenticated {
        // Ensure supergroup/forum chat is loaded in TDLib before dispatching sendMessage.
        state.tdlib.ensure_chat_loaded(eff_chat)?;
        // Dispatch single local file directly via TDLib inputFileLocal (zero RAM load, zero splitting, native bold entity).
        let req = crate::telegram::build_send_document_request(
            eff_chat,
            eff_topic_id,
            &staged_path_str,
            &formatted_caption.text,
            formatted_caption.bold_len_utf16,
        );
        let init_msg = state.tdlib.send_and_wait(req, 30.0)?;
        let old_msg_id = init_msg.get("id").and_then(|v| v.as_i64()).unwrap_or(0);
        let init_type = init_msg.get("@type").and_then(|v| v.as_str()).unwrap_or("");
        if init_type == "error" {
            let em = init_msg.get("message").and_then(|v| v.as_str()).unwrap_or("falha TDLib");
            return Err(format!("Falha TDLib: {em}"));
        }
        let mut msg_id = 0i64;
        let mut remote_fid = String::new();
        let mut remote_size = 0u64;
        if init_type == "message" && init_msg.get("sending_state").map(|v| v.is_null()).unwrap_or(true) {
            msg_id = old_msg_id;
            remote_fid = init_msg
                .pointer("/content/document/document/remote/id")
                .or_else(|| init_msg.pointer("/content/video/video/remote/id"))
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_string();
            remote_size = init_msg
                .pointer("/content/document/document/size")
                .or_else(|| init_msg.pointer("/content/video/video/size"))
                .and_then(|v| v.as_u64())
                .unwrap_or(0);
        }
        let timeout_secs = (total_bytes / (64 * 1024)).max(900).min(5400);
        let deadline = std::time::Instant::now() + std::time::Duration::from_secs(timeout_secs);
        let mut last_emit = std::time::Instant::now() - std::time::Duration::from_secs(1);
        while msg_id == 0 {
            tokio::task::yield_now().await;
            if cancel_flag.load(Ordering::SeqCst) {
                if old_msg_id > 0 {
                    let _ = state.tdlib.send(json!({
                        "@type": "deleteMessages",
                        "chat_id": eff_chat,
                        "message_ids": [old_msg_id],
                        "revoke": true
                    }));
                }
                break;
            }
            if std::time::Instant::now() >= deadline {
                break;
            }
            if let Some(ev) = state.tdlib.poll(0.25) {
                match ev.get("@type").and_then(|v| v.as_str()).unwrap_or("") {
                    "updateFile" => {
                        if let Some(up) = ev.pointer("/file/remote/uploaded_size").and_then(|v| v.as_u64()) {
                            job.progress_bytes = up.min(total_bytes);
                            if last_emit.elapsed() >= std::time::Duration::from_millis(400) || up >= total_bytes {
                                last_emit = std::time::Instant::now();
                                job.updated_at = chrono::Utc::now().to_rfc3339();
                                let _ = app.emit("telegram-cloud-progress", &job);
                            }
                        }
                    }
                    "updateMessageSendSucceeded" => {
                        let ev_old = ev.get("old_message_id").and_then(|v| v.as_i64()).unwrap_or(0);
                        let ev_chat = ev.pointer("/message/chat_id").and_then(|v| v.as_i64()).unwrap_or(0);
                        if (old_msg_id > 0 && ev_old == old_msg_id) || (old_msg_id == 0 && ev_chat == eff_chat) {
                            msg_id = ev.pointer("/message/id").and_then(|v| v.as_i64()).unwrap_or(0);
                            remote_fid = ev
                                .pointer("/message/content/document/document/remote/id")
                                .or_else(|| ev.pointer("/message/content/video/video/remote/id"))
                                .and_then(|v| v.as_str())
                                .unwrap_or("")
                                .to_string();
                            let sz = ev
                                .pointer("/message/content/document/document/size")
                                .or_else(|| ev.pointer("/message/content/video/video/size"))
                                .and_then(|v| v.as_u64())
                                .unwrap_or(0);
                            let exp_sz = ev
                                .pointer("/message/content/document/document/expected_size")
                                .or_else(|| ev.pointer("/message/content/video/video/expected_size"))
                                .and_then(|v| v.as_u64())
                                .unwrap_or(0);
                            remote_size = sz.max(exp_sz);
                            break;
                        }
                    }
                    "updateMessageSendFailed" => {
                        let ev_old = ev.get("old_message_id").and_then(|v| v.as_i64()).unwrap_or(0);
                        let ev_chat = ev.pointer("/message/chat_id").and_then(|v| v.as_i64()).unwrap_or(0);
                        if (old_msg_id > 0 && ev_old == old_msg_id) || (old_msg_id == 0 && ev_chat == eff_chat) {
                            let em = ev.get("error_message").and_then(|v| v.as_str()).unwrap_or("falha TDLib");
                            state.tg_cloud_rt.finish(&job_id);
                            job.status = "FAILED".into();
                            job.error_msg = em.to_string();
                            job.updated_at = chrono::Utc::now().to_rfc3339();
                            let _ = state.db.upsert_tg_cloud_job(&job);
                            let _ = app.emit("telegram-cloud-progress", &job);
                            return Err(format!("Falha TDLib: {em}"));
                        }
                    }
                    _ => {}
                }
            }
        }
        if msg_id > 0 {
            Ok((msg_id, remote_fid, if remote_size > 0 { remote_size } else { total_bytes }))
        } else if cancel_flag.load(Ordering::SeqCst) {
            Err("Cancelado pelo usuário.".into())
        } else {
            Err("Tempo limite aguardando confirmação da TDLib. Arquivo local preservado.".into())
        }
    } else {
        Err("Conecte sua conta Telegram (TDLib) ou informe um token do bot nas configurações.".into())
    };
    state.tg_cloud_rt.finish(&job_id);

    match result {
        Ok((msg_id, remote_fid, confirmed_size)) => {
            let integrity_ok = confirmed_size == total_bytes && msg_id > 0;
            let item = CloudItemDto {
                id: format!("{}-{}-{}", media.as_str().to_lowercase(), msg_id, &sha256[..8.min(sha256.len())]),
                media_type: media.as_str().into(),
                work_title,
                item_name,
                variant: var_norm,
                file_name: upload_filename,
                file_ext,
                size_bytes: confirmed_size,
                sha256,
                chat_id: eff_chat,
                topic_id: eff_topic_id.unwrap_or(0),
                message_id: msg_id,
                file_id: 0,
                remote_file_id: remote_fid,
                created_at: chrono::Utc::now().to_rfc3339(),
            };
            state.db.upsert_tg_cloud_item(&item)?;
            job.status = "DONE".into();
            job.progress_bytes = confirmed_size;
            job.updated_at = chrono::Utc::now().to_rfc3339();
            state.db.upsert_tg_cloud_job(&job)?;
            let _ = app.emit("telegram-cloud-progress", &job);
            if can_delete_local_after_upload(
                delete_local_after_verify.unwrap_or(false),
                true,
                msg_id > 0,
                integrity_ok,
                translation_pending.unwrap_or(false),
            ) {
                let _ = tokio::fs::remove_file(&path).await;
            }
            Ok(job)
        }
        Err(err) => {
            job.status = if cancel_flag.load(Ordering::SeqCst) { "CANCELLED".into() } else { "FAILED".into() };
            job.error_msg = err.clone();
            job.updated_at = chrono::Utc::now().to_rfc3339();
            let _ = state.db.upsert_tg_cloud_job(&job);
            let _ = app.emit("telegram-cloud-progress", &job);
            Err(err)
        }
    }
}

#[tauri::command]
async fn telegram_cloud_restore_item(
    state: State<'_, AppState>,
    item_id: String,
) -> Result<String, String> {
    use crate::telegram_cloud::{download_document_bot_api_streaming, CloudMediaType};
    let item = state
        .db
        .list_tg_cloud_items(None)?
        .into_iter()
        .find(|i| i.id == item_id)
        .ok_or_else(|| "Item não encontrado no índice do Telegram Cloud.".to_string())?;
    let media = CloudMediaType::from_str_lossy(&item.media_type);
    let cfg = crate::storage::load_config(&state.data_root);
    let dl_root = crate::storage::effective_downloads_root(&cfg);
    let sub = match media {
        CloudMediaType::Manga => "mangas",
        CloudMediaType::Anime => "animes",
        CloudMediaType::Novel => "novels",
        CloudMediaType::Streaming => "streaming",
    };
    let safe_work: String = item.work_title.chars().map(|c| if "/\\:*?\"<>|".contains(c) { '_' } else { c }).collect();
    let safe_file: String = item.file_name.chars().map(|c| if "/\\:*?\"<>|".contains(c) { '_' } else { c }).collect();
    let dest = dl_root.join(sub).join("telegram-cloud").join(safe_work).join(safe_file);

    let bot_token = load_local_secret(&state.data_root.join("vault"), "telegram_bot_token")
        .ok()
        .flatten()
        .or_else(|| load_local_secret(&state.data_root, "telegram_bot_token").ok().flatten())
        .unwrap_or_default();
    let td_probe = ensure_tdlib_ready_if_session_exists(&state);
    if td_probe.authenticated && (!item.remote_file_id.trim().is_empty() || (item.chat_id != 0 && item.message_id > 0)) {
        // Real TDLib restore (supports >20 MB up to 2 GB / 4 GB Premium single files, zero RAM load).
        let mut requested_dl_id: Option<i64> = None;
        let mut local_dl_path = String::new();
        if !item.remote_file_id.trim().is_empty() {
            if let Ok(rf) = state.tdlib.send_and_wait(
                json!({
                    "@type": "getRemoteFile",
                    "remote_file_id": item.remote_file_id,
                    "file_type": { "@type": "fileTypeDocument" }
                }),
                15.0,
            ) {
                if rf.get("@type").and_then(|v| v.as_str()) == Some("file") {
                    if let Some(fid) = rf.get("id").and_then(|v| v.as_i64()).filter(|&id| id > 0) {
                        requested_dl_id = Some(fid);
                        if rf.pointer("/local/is_downloading_completed").and_then(|v| v.as_bool()).unwrap_or(false) {
                            let lp = rf.pointer("/local/path").and_then(|v| v.as_str()).unwrap_or("");
                            if !lp.is_empty() && std::path::Path::new(lp).is_file() {
                                local_dl_path = lp.to_string();
                            } else {
                                // Evict stale/deleted temp staging path cached by TDLib after upload.
                                let _ = state.tdlib.send_and_wait(
                                    json!({ "@type": "deleteFile", "file_id": fid }),
                                    5.0,
                                );
                            }
                        }
                    }
                }
            }
        }
        // Cross-platform fallback via getMessage(chat_id, message_id)
        if requested_dl_id.is_none() && item.chat_id != 0 && item.message_id > 0 {
            if let Ok((fid, _)) = state.tdlib.get_message_document_file(item.chat_id, item.message_id) {
                if fid > 0 {
                    requested_dl_id = Some(fid);
                }
            }
        }
        let fid = requested_dl_id.ok_or_else(|| "Não foi possível resolver o arquivo remoto via TDLib.".to_string())?;
        if local_dl_path.is_empty() {
            let _ = state.tdlib.send(json!({
                "@type": "downloadFile",
                "file_id": fid,
                "priority": 32,
                "offset": 0,
                "limit": 0,
                "synchronous": false
            }));
            let timeout_secs = (item.size_bytes / (64 * 1024)).max(900).min(5400);
            let deadline = std::time::Instant::now() + std::time::Duration::from_secs(timeout_secs);
            while std::time::Instant::now() < deadline {
                tokio::task::yield_now().await;
                if let Some(ev) = state.tdlib.poll(0.25) {
                    if ev.get("@type").and_then(|v| v.as_str()) == Some("updateFile") {
                        let ev_fid = ev.pointer("/file/id").and_then(|v| v.as_i64());
                        if ev_fid == Some(fid)
                            && ev.pointer("/file/local/is_downloading_completed").and_then(|v| v.as_bool()).unwrap_or(false)
                        {
                            if let Some(lp) = ev.pointer("/file/local/path").and_then(|v| v.as_str()) {
                                if !lp.is_empty() && std::path::Path::new(lp).is_file() {
                                    local_dl_path = lp.to_string();
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        }
        if local_dl_path.is_empty() {
            return Err("Tempo limite aguardando restauração TDLib.".into());
        }
        let src_p = PathBuf::from(&local_dl_path);
        let src_clone = src_p.clone();
        let (actual_sha, actual_size) = tokio::task::spawn_blocking(move || {
            crate::telegram_cloud::compute_file_sha256_streaming(&src_clone)
        }).await.map_err(|e| e.to_string())??;
        if item.size_bytes > 0 && actual_size != item.size_bytes {
            return Err(format!("Tamanho restaurado divergente: esperado={} B, obtido={actual_size} B.", item.size_bytes));
        }
        if !item.sha256.trim().is_empty() && !actual_sha.eq_ignore_ascii_case(item.sha256.trim()) {
            return Err("SHA-256 restaurado via TDLib diverge do registro original.".into());
        }
        if let Some(parent) = dest.parent() {
            tokio::fs::create_dir_all(parent).await.map_err(|e| e.to_string())?;
        }
        tokio::fs::copy(&src_p, &dest).await.map_err(|e| e.to_string())?;
        return Ok(dest.to_string_lossy().into_owned());
    }
    if !bot_token.trim().is_empty() && item.size_bytes <= crate::telegram_cloud::BOT_API_MAX_GETFILE_BYTES {
        download_document_bot_api_streaming(
            &state.http_client,
            "https://api.telegram.org",
            &bot_token,
            &item.remote_file_id,
            &dest,
            item.size_bytes,
            &item.sha256,
        )
        .await?;
        return Ok(dest.to_string_lossy().into_owned());
    }
    Err("Conecte a conta TDLib para restaurar arquivos acima de 20 MB sem particionamento.".into())
}

#[tauri::command]
async fn telegram_cloud_retry_job(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    job_id: String,
) -> Result<crate::telegram_cloud::CloudQueueJobDto, String> {
    let job = state
        .db
        .list_tg_cloud_queue()?
        .into_iter()
        .find(|j| j.id == job_id)
        .ok_or_else(|| "Job não encontrado na fila.".to_string())?;
    telegram_cloud_enqueue_upload(
        app,
        state,
        job.media_type,
        job.work_title,
        job.item_name,
        Some(job.variant),
        job.local_path,
        Some(job.chat_id),
        Some(job.topic_id),
        Some(false),
        Some(false),
    )
    .await
}

#[tauri::command]
fn telegram_cloud_sync_index(
    state: State<'_, AppState>,
    remote_index_json: Option<String>,
) -> Result<serde_json::Value, String> {
    let mut imported = 0usize;
    if let Some(raw) = remote_index_json.filter(|s| !s.trim().is_empty()) {
        let works = crate::telegram_cloud::parse_android_cloud_index(&raw)?;
        for w in works {
            let mt = crate::telegram_cloud::CloudMediaType::from_str_lossy(&w.media_type);
            for ch in w.chapters {
                let variant = if ch.is_translated && !matches!(mt, crate::telegram_cloud::CloudMediaType::Anime | crate::telegram_cloud::CloudMediaType::Streaming) { "TRANSLATED" } else { "ORIGINAL" };
                if !state.db.has_tg_cloud_duplicate(mt.as_str(), &w.title, &ch.name, variant, &ch.sha256) {
                    let ext = if !ch.file_ext.is_empty() {
                        ch.file_ext.clone()
                    } else {
                        PathBuf::from(&ch.file_name).extension().and_then(|s| s.to_str()).unwrap_or(match mt {
                            crate::telegram_cloud::CloudMediaType::Anime | crate::telegram_cloud::CloudMediaType::Streaming => "mkv",
                            crate::telegram_cloud::CloudMediaType::Novel => "html",
                            crate::telegram_cloud::CloudMediaType::Manga => "cbz",
                        }).to_string()
                    };
                    let dto = crate::telegram_cloud::CloudItemDto {
                        id: format!("sync-{}-{}-{}", mt.as_str().to_lowercase(), ch.message_id, ch.date),
                        media_type: mt.as_str().into(),
                        work_title: w.title.clone(),
                        item_name: ch.name,
                        variant: variant.into(),
                        file_name: if ch.file_name.is_empty() { format!("{}.{ext}", w.title) } else { ch.file_name },
                        file_ext: ext,
                        size_bytes: ch.file_size_bytes,
                        sha256: ch.sha256,
                        chat_id: ch.chat_id,
                        topic_id: ch.topic_id,
                        message_id: ch.message_id,
                        file_id: ch.file_id,
                        remote_file_id: ch.remote_file_id,
                        created_at: chrono::Utc::now().to_rfc3339(),
                    };
                    state.db.upsert_tg_cloud_item(&dto)?;
                    imported += 1;
                }
            }
        }
    }
    let exported_json = state.db.export_android_cloud_index_json()?;
    Ok(json!({ "imported": imported, "indexJson": exported_json }))
}

#[tauri::command]
fn telegram_cloud_export_index(state: State<'_, AppState>) -> Result<String, String> {
    state.db.export_android_cloud_index_json()
}

#[tauri::command]
fn ocr_probe(state: State<'_, AppState>) -> OcrProbeDto {
    state.ocr.probe()
}

fn resolve_ocr_image_bytes(cache: &GlobalCacheManager, raw: &str) -> Result<Vec<u8>, String> {
    use base64::Engine;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("Imagem vazia para OCR/tradução.".into());
    }
    let lower = trimmed.to_ascii_lowercase();
    if let Some(key) = reader_http::extract_reader_http_key(trimmed) {
        return cache
            .get_sync("pages", &key)
            .map(|b| b.bytes)
            .ok_or_else(|| format!("Página não encontrada no cache local ({key})."));
    }
    if lower.starts_with("noxpage://")
        || lower.starts_with("http://noxpage.localhost/")
        || lower.starts_with("https://noxpage.localhost/")
    {
        let uri: tauri::http::Uri = trimmed
            .parse()
            .map_err(|e| format!("URI noxpage inválida: {e}"))?;
        let key = extract_proto_key(&uri);
        return cache
            .get_sync("pages", &key)
            .map(|b| b.bytes)
            .ok_or_else(|| format!("Página não encontrada no cache local ({key})."));
    }
    if lower.starts_with("noxcover://")
        || lower.starts_with("http://noxcover.localhost/")
        || lower.starts_with("https://noxcover.localhost/")
    {
        let uri: tauri::http::Uri = trimmed
            .parse()
            .map_err(|e| format!("URI noxcover inválida: {e}"))?;
        let key = extract_proto_key(&uri);
        return cache
            .get_sync("covers", &key)
            .map(|b| b.bytes)
            .ok_or_else(|| format!("Capa não encontrada no cache local ({key})."));
    }
    let b64 = if let Some(rest) = trimmed.strip_prefix("data:") {
        rest.split_once(',')
            .map(|(_, data)| data)
            .ok_or_else(|| "Data URL inválida para OCR/tradução.".to_string())?
    } else {
        trimmed
    };
    base64::engine::general_purpose::STANDARD
        .decode(b64.trim())
        .map_err(|e| format!("Base64 de imagem inválido: {e}"))
}

fn resolve_ocr_image_base64(cache: &GlobalCacheManager, raw: &str) -> Result<String, String> {
    use base64::Engine;
    let bytes = resolve_ocr_image_bytes(cache, raw)?;
    Ok(base64::engine::general_purpose::STANDARD.encode(bytes))
}

#[tauri::command]
async fn ocr_recognize_page(
    state: State<'_, AppState>,
    image_base64: String,
    is_rtl: bool,
) -> Result<Vec<nox_core_ocr::TextRegion>, String> {
    use base64::Engine;
    use sha2::{Digest, Sha256};
    let img_bytes = resolve_ocr_image_bytes(&state.cache, &image_base64)?;
    let img_sha = hex::encode(Sha256::digest(&img_bytes));
    let cache_key = GlobalCacheManager::hash_key("ocr_rec", &format!("{img_sha}:{is_rtl}"));
    if let Some(blob) = state.cache.get_sync("translations", &cache_key) {
        if let Ok(regions) = serde_json::from_slice::<Vec<nox_core_ocr::TextRegion>>(&blob.bytes) {
            return Ok(regions);
        }
    }
    let b64 = base64::engine::general_purpose::STANDARD.encode(&img_bytes);
    let ocr = state.ocr.clone();
    let cache = state.cache.clone();
    let regions = tokio::task::spawn_blocking(move || ocr.recognize_base64(&b64, is_rtl))
        .await
        .map_err(|e| format!("Falha worker OCR: {e}"))??;
    if let Ok(raw_json) = serde_json::to_vec(&regions) {
        cache.record_category_event("translations", false, true, raw_json.len() as u64);
        let _ = cache.put_sync("translations", &cache_key, "application/json", &raw_json);
    }
    Ok(regions)
}

#[tauri::command]
async fn ocr_translate_batch(
    state: State<'_, AppState>,
    request: nox_core_ocr::TranslationRequest,
    prefs: Option<crate::ocr_service::TranslationPrefsOverride>,
) -> Result<nox_core_ocr::TranslationResult, String> {
    let vault = state.data_root.join("vault");
    state
        .ocr
        .translate_batch_with_prefs(request, Some(&vault), prefs)
        .await
}

#[tauri::command]
async fn ocr_render_page(
    state: State<'_, AppState>,
    image_base64: String,
    regions: Vec<nox_core_ocr::TextRegion>,
    use_arabic_font: bool,
    options: Option<nox_core_ocr::renderer::RenderOptions>,
) -> Result<String, String> {
    use base64::Engine;
    use sha2::{Digest, Sha256};
    let img_bytes = resolve_ocr_image_bytes(&state.cache, &image_base64)?;
    let img_sha = hex::encode(Sha256::digest(&img_bytes));
    let opts_json = serde_json::to_string(&options).unwrap_or_default();
    let regs_json = serde_json::to_string(&regions).unwrap_or_default();
    let cache_key = GlobalCacheManager::hash_key(
        "ocr_rnd",
        &format!("{img_sha}:{use_arabic_font}:{opts_json}:{regs_json}"),
    );
    if let Some(blob) = state.cache.get_sync("translations", &cache_key) {
        return Ok(base64::engine::general_purpose::STANDARD.encode(&blob.bytes));
    }
    let b64 = base64::engine::general_purpose::STANDARD.encode(&img_bytes);
    let ocr = state.ocr.clone();
    let cache = state.cache.clone();
    let rendered_b64 = tokio::task::spawn_blocking(move || {
        ocr.render_base64_with_options(&b64, &regions, use_arabic_font, options)
    })
    .await
    .map_err(|e| format!("Falha worker render: {e}"))??;
    if let Ok(png_bytes) = base64::engine::general_purpose::STANDARD.decode(rendered_b64.trim()) {
        cache.record_category_event("translations", false, true, png_bytes.len() as u64);
        let _ = cache.put_sync("translations", &cache_key, "image/png", &png_bytes);
    }
    Ok(rendered_b64)
}

#[tauri::command]
fn ocr_export_cbz(
    state: State<'_, AppState>,
    pages: Vec<(String, String)>,
    dest_path: String,
) -> Result<u64, String> {
    let resolved = resolve_managed_cbz_path(&state.data_root, &dest_path)?;
    let mut normalized = Vec::with_capacity(pages.len());
    for (name, raw) in pages {
        normalized.push((name, resolve_ocr_image_base64(&state.cache, &raw)?));
    }
    state.ocr.export_cbz_base64(normalized, &resolved.to_string_lossy())
}

#[tauri::command]
fn ocr_export_cbz_managed(
    state: State<'_, AppState>,
    pages: Vec<(String, String)>,
    file_name: String,
) -> Result<Value, String> {
    let resolved = resolve_managed_cbz_path(&state.data_root, &file_name)?;
    let mut normalized = Vec::with_capacity(pages.len());
    for (name, raw) in pages {
        normalized.push((name, resolve_ocr_image_base64(&state.cache, &raw)?));
    }
    let bytes = state.ocr.export_cbz_base64(normalized, &resolved.to_string_lossy())?;
    Ok(json!({ "bytes": bytes, "path": resolved.to_string_lossy() }))
}

fn sanitize_tr_token(raw: &str) -> String {
    raw.trim()
        .chars()
        .map(|c| {
            if c.is_alphanumeric() || matches!(c, '_' | '-' | '.') {
                c.to_ascii_lowercase()
            } else {
                '_'
            }
        })
        .collect::<String>()
        .trim_matches('_')
        .to_string()
}

fn match_translation_artifact(file_name: &str, work_tok: &str, chapter_tok: &str) -> bool {
    let low = sanitize_tr_token(file_name);
    if chapter_tok.is_empty() {
        return false;
    }
    let matches_work = work_tok.is_empty() || low.contains(work_tok);
    if !matches_work {
        return false;
    }
    let mut search_from = 0usize;
    let tok_ends_digit = chapter_tok.as_bytes().last().map(|b| b.is_ascii_digit()).unwrap_or(false);
    while let Some(rel) = low[search_from..].find(chapter_tok) {
        let pos = search_from + rel;
        let end = pos + chapter_tok.len();
        let next_b = low.as_bytes().get(end).copied();
        let boundary_ok = if tok_ends_digit {
            !matches!(next_b, Some(b) if b.is_ascii_digit())
        } else {
            true
        };
        if boundary_ok {
            return true;
        }
        search_from = pos + 1;
    }
    false
}

pub(crate) fn list_translated_chapters_in_dir(
    tr_dir: &std::path::Path,
    work_title: &str,
    chapters: &[String],
) -> Vec<Value> {
    if !tr_dir.is_dir() {
        return Vec::new();
    }
    let work_tok = sanitize_tr_token(work_title);
    let files: Vec<(String, u64)> = walkdir::WalkDir::new(tr_dir)
        .max_depth(3)
        .into_iter()
        .filter_map(|e| e.ok())
        .filter(|e| e.file_type().is_file())
        .filter_map(|e| {
            let name = e.file_name().to_string_lossy().to_string();
            let norm = sanitize_tr_token(&name);
            if !work_tok.is_empty() && !norm.contains(&work_tok) {
                return None;
            }
            let sz = e.metadata().map(|m| m.len()).unwrap_or(0);
            Some((name, sz))
        })
        .collect();
    if files.is_empty() {
        return Vec::new();
    }
    let mut out = Vec::new();
    for ch in chapters {
        let ch_tok = sanitize_tr_token(ch);
        if ch_tok.is_empty() {
            continue;
        }
        let mut bytes: u64 = 0;
        let mut count: u64 = 0;
        for (fname, sz) in &files {
            if match_translation_artifact(fname, &work_tok, &ch_tok) {
                bytes += *sz;
                count += 1;
            }
        }
        if count > 0 {
            out.push(json!({ "chapter": ch, "bytes": bytes, "filesCount": count }));
        }
    }
    out
}

/// Removes ONLY translated artifacts inside `tr_dir` for the selected chapters.
/// Never touches original downloaded chapters, library, history, covers, or OCR models.
pub(crate) fn delete_translations_in_dir(
    tr_dir: &std::path::Path,
    work_title: &str,
    chapters: &[String],
) -> Value {
    let work_tok = sanitize_tr_token(work_title);
    let mut deleted_count: u64 = 0;
    let mut freed_bytes: u64 = 0;
    let mut failed_items: Vec<String> = Vec::new();
    if !tr_dir.is_dir() {
        return json!({
            "deletedCount": 0,
            "freedBytes": 0,
            "failedItems": [],
        });
    }
    let all_files: Vec<std::path::PathBuf> = walkdir::WalkDir::new(tr_dir)
        .max_depth(3)
        .into_iter()
        .filter_map(|e| e.ok())
        .filter(|e| e.file_type().is_file())
        .map(|e| e.into_path())
        .collect();
    for ch in chapters {
        let ch_tok = sanitize_tr_token(ch);
        if ch_tok.is_empty() {
            continue;
        }
        let mut removed_any = false;
        for fp in &all_files {
            let fname = fp.file_name().map(|s| s.to_string_lossy().to_string()).unwrap_or_default();
            if !match_translation_artifact(&fname, &work_tok, &ch_tok) {
                continue;
            }
            // Extra safety guard: canonicalize must stay strictly inside `tr_dir`
            if let (Ok(root_c), Ok(fp_c)) = (std::fs::canonicalize(tr_dir), std::fs::canonicalize(fp)) {
                if !fp_c.starts_with(&root_c) {
                    failed_items.push(format!("{ch}: fora da pasta de traduções"));
                    continue;
                }
            }
            let sz = std::fs::metadata(fp).map(|m| m.len()).unwrap_or(0);
            match std::fs::remove_file(fp) {
                Ok(_) => {
                    freed_bytes += sz;
                    removed_any = true;
                }
                Err(e) => {
                    failed_items.push(format!("{ch}: {e}"));
                }
            }
        }
        if removed_any {
            deleted_count += 1;
        }
    }
    json!({
        "deletedCount": deleted_count,
        "freedBytes": freed_bytes,
        "failedItems": failed_items,
    })
}

#[tauri::command]
fn list_work_translated_chapters(
    state: State<'_, AppState>,
    work_title: String,
    chapters: Vec<String>,
) -> Result<Vec<Value>, String> {
    let cfg = crate::storage::load_config(&state.data_root);
    let tr_dir = crate::storage::effective_downloads_root(&cfg).join("translations");
    Ok(list_translated_chapters_in_dir(&tr_dir, &work_title, &chapters))
}

#[tauri::command]
fn delete_translations_batch(
    state: State<'_, AppState>,
    work_title: String,
    chapters: Vec<String>,
    clear_translation_cache: Option<bool>,
) -> Result<Value, String> {
    let cfg = crate::storage::load_config(&state.data_root);
    let tr_dir = crate::storage::effective_downloads_root(&cfg).join("translations");
    let res = delete_translations_in_dir(&tr_dir, &work_title, &chapters);
    if clear_translation_cache.unwrap_or(false) {
        let _ = state.cache.clear_category("translations");
    }
    Ok(res)
}

#[tauri::command]
fn translation_queue_enqueue(
    state: State<'_, AppState>,
    req: translation_queue::EnqueueTranslationRequest,
) -> Result<translation_queue::TranslationQueueJobDto, String> {
    state.tr_queue.enqueue(req)
}

#[tauri::command]
fn translation_queue_list(
    state: State<'_, AppState>,
) -> Result<Vec<translation_queue::TranslationQueueJobDto>, String> {
    state.tr_queue.list_queue()
}

#[tauri::command]
fn translation_queue_set_state(
    state: State<'_, AppState>,
    id: String,
    next_state: Option<String>,
    #[allow(non_snake_case)]
    state_arg: Option<String>,
    error_msg: Option<String>,
) -> Result<(), String> {
    let target = next_state.or(state_arg).ok_or_else(|| "Estado ausente.".to_string())?;
    state.tr_queue.update_state(&id, &target, error_msg.as_deref())
}

#[tauri::command]
fn translation_queue_mark_page(
    state: State<'_, AppState>,
    id: String,
    page_index: i64,
    total_pages: i64,
) -> Result<(), String> {
    state.tr_queue.mark_page_completed(&id, page_index, total_pages)
}

fn validate_stage_job_id(job_id: &str) -> Result<String, String> {
    let trimmed = job_id.trim();
    if trimmed.is_empty() || trimmed.len() > 128 {
        return Err("ID de tarefa inválido para cache de tradução.".into());
    }
    if !trimmed
        .bytes()
        .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_' || b == b'.')
        || trimmed.contains("..")
    {
        return Err("ID de tarefa contém caracteres não permitidos.".into());
    }
    Ok(trimmed.to_string())
}

fn stage_page_path(data_root: &std::path::Path, job_id: &str, page_index: i64) -> Result<PathBuf, String> {
    if page_index < 0 || page_index > 100_000 {
        return Err("Índice de página inválido.".into());
    }
    let safe_id = validate_stage_job_id(job_id)?;
    Ok(data_root
        .join("translation_staging")
        .join(safe_id)
        .join(format!("{page_index:05}.bin")))
}

#[tauri::command]
fn translation_stage_write_page(
    state: State<'_, AppState>,
    job_id: String,
    page_index: i64,
    ext: String,
    data_base64: String,
) -> Result<String, String> {
    let clean_ext = match ext.trim().to_ascii_lowercase().as_str() {
        "png" | "jpg" | "jpeg" | "webp" => ext.trim().to_ascii_lowercase(),
        _ => "png".to_string(),
    };
    let p = stage_page_path(&state.data_root, &job_id, page_index)?;
    if let Some(parent) = p.parent() {
        std::fs::create_dir_all(parent)
            .map_err(|e| format!("Falha criando cache de página traduzida: {e}"))?;
    }
    let payload = json!({ "ext": clean_ext, "dataBase64": data_base64 }).to_string();
    std::fs::write(&p, payload.as_bytes())
        .map_err(|e| format!("Falha salvando página traduzida em disco: {e}"))?;
    Ok(p.to_string_lossy().into_owned())
}

#[tauri::command]
fn translation_stage_read_page(
    state: State<'_, AppState>,
    job_id: String,
    page_index: i64,
) -> Result<Option<Value>, String> {
    let p = stage_page_path(&state.data_root, &job_id, page_index)?;
    if !p.is_file() {
        return Ok(None);
    }
    let raw = std::fs::read_to_string(&p)
        .map_err(|e| format!("Falha lendo página traduzida em cache: {e}"))?;
    let val: Value = serde_json::from_str(&raw)
        .map_err(|e| format!("Cache de página traduzida corrompido: {e}"))?;
    Ok(Some(val))
}

#[tauri::command]
fn translation_stage_clear(state: State<'_, AppState>, job_id: String) -> Result<bool, String> {
    let safe_id = validate_stage_job_id(&job_id)?;
    let dir = state.data_root.join("translation_staging").join(safe_id);
    if dir.is_dir() {
        std::fs::remove_dir_all(&dir)
            .map_err(|e| format!("Falha limpando cache da tarefa: {e}"))?;
        return Ok(true);
    }
    Ok(false)
}

#[tauri::command]
fn translation_queue_pause_all(state: State<'_, AppState>) -> Result<usize, String> {
    state.tr_queue.pause_all()
}

#[tauri::command]
fn translation_queue_resume_all(state: State<'_, AppState>) -> Result<usize, String> {
    state.tr_queue.resume_all()
}

#[tauri::command]
fn translation_queue_retry_failed(state: State<'_, AppState>) -> Result<usize, String> {
    state.tr_queue.retry_failed()
}

#[tauri::command]
fn translation_queue_cancel_all(state: State<'_, AppState>) -> Result<usize, String> {
    state.tr_queue.cancel_all()
}

#[tauri::command]
fn translation_queue_clear_completed(state: State<'_, AppState>) -> Result<usize, String> {
    state.tr_queue.clear_completed()
}

#[tauri::command]
fn translation_queue_move(
    state: State<'_, AppState>,
    id: String,
    delta: i64,
) -> Result<(), String> {
    state.tr_queue.move_job(&id, delta)
}

#[tauri::command]
fn translation_queue_move_top(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.tr_queue.move_to_top(&id)
}

#[tauri::command]
fn translation_history_list(
    state: State<'_, AppState>,
) -> Result<Vec<translation_queue::TranslationHistoryDto>, String> {
    state.tr_queue.list_history()
}

#[tauri::command]
fn translation_history_remove(state: State<'_, AppState>, id: String) -> Result<bool, String> {
    state.tr_queue.remove_history(&id)
}

#[tauri::command]
fn translation_history_clear(state: State<'_, AppState>) -> Result<usize, String> {
    state.tr_queue.clear_history()
}

#[tauri::command]
fn scan_verified_translations(
    state: State<'_, AppState>,
    works: Vec<(String, usize)>,
) -> Result<Vec<translation_queue::WorkTranslationStatusDto>, String> {
    let cfg = crate::storage::load_config(&state.data_root);
    let tr_dir = crate::storage::effective_downloads_root(&cfg).join("translations");
    state.tr_queue.scan_verified_translations(&tr_dir, &works)
}

#[tauri::command]
fn get_translation_storage_breakdown(
    state: State<'_, AppState>,
) -> Result<translation_queue::TranslationStorageBreakdownDto, String> {
    let cfg = crate::storage::load_config(&state.data_root);
    let tr_dir = crate::storage::effective_downloads_root(&cfg).join("translations");
    let ocr_cache = state.data_root.join("cache").join("ocr");
    let models_dir = state.data_root.join("ocr_models");
    let jobs = state.tr_queue.list_queue().unwrap_or_default();
    Ok(translation_queue::get_translation_storage_breakdown(
        &tr_dir, &ocr_cache, &models_dir, &jobs,
    ))
}

#[tauri::command]
fn cleanup_translation_storage(
    state: State<'_, AppState>,
    target: String,
) -> Result<Value, String> {
    let cfg = crate::storage::load_config(&state.data_root);
    let tr_dir = crate::storage::effective_downloads_root(&cfg).join("translations");
    let ocr_cache = state.data_root.join("cache").join("ocr");
    translation_queue::cleanup_translation_storage(&tr_dir, &ocr_cache, &target)
}

#[tauri::command]
fn translation_set_active_media(state: State<'_, AppState>, active: bool) -> Result<(), String> {
    state.tr_queue.set_active_media_or_reader(active);
    Ok(())
}

#[tauri::command]
fn translation_queue_safe_concurrency(
    state: State<'_, AppState>,
    configured: usize,
) -> Result<usize, String> {
    Ok(state.tr_queue.compute_safe_concurrency(configured))
}

fn resolve_managed_cbz_path(data_root: &std::path::Path, raw: &str) -> Result<std::path::PathBuf, String> {
    let trimmed = raw.trim();
    let cfg = crate::storage::load_config(data_root);
    let tr_dir = crate::storage::effective_downloads_root(&cfg).join("translations");
    let use_managed = trimmed.is_empty()
        || trimmed.starts_with("/tmp/")
        || (!trimmed.contains('/') && !trimmed.contains('\\'));
    let path = if use_managed {
        let base_name = std::path::Path::new(trimmed)
            .file_name()
            .and_then(|s| s.to_str())
            .filter(|s| !s.is_empty())
            .unwrap_or("nox_chapter_traduzido.cbz");
        let sanitized: String = base_name
            .chars()
            .map(|c| if c.is_alphanumeric() || matches!(c, '_' | '-' | '.' | ' ') { c } else { '_' })
            .collect();
        let final_name = if sanitized.to_ascii_lowercase().ends_with(".cbz") {
            sanitized
        } else {
            format!("{sanitized}.cbz")
        };
        std::fs::create_dir_all(&tr_dir)
            .map_err(|e| format!("Falha criando pasta de traduções {}: {e}", tr_dir.display()))?;
        tr_dir.join(final_name)
    } else {
        let p = std::path::PathBuf::from(trimmed);
        if let Some(parent) = p.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        p
    };
    Ok(path)
}

#[tauri::command]
fn ocr_detect_language(
    state: State<'_, AppState>,
    sample_text: String,
    target_lang: String,
    hint_lang: Option<String>,
    source_override: Option<String>,
    force_translate: Option<bool>,
) -> nox_core_ocr::LanguageVerdict {
    state.ocr.detect_language_with_override(
        &sample_text,
        &target_lang,
        hint_lang.as_deref(),
        source_override.as_deref(),
        force_translate.unwrap_or(false),
    )
}

#[tauri::command]
fn verify_backup_file(path: String) -> Result<u64, String> {
    validate_backup_archive(std::path::Path::new(&path))
}

#[tauri::command]
async fn optimize_memory_now(state: State<'_, AppState>) -> Result<Value, String> {
    let mut freed = state.cache.trim_ram_caches();
    freed += state.cache.clear_category("temp");
    let before_workers = state.bridge.active_workers().await.len();
    state.bridge.shutdown_all().await;
    let vac = state
        .db
        .maybe_vacuum_if_needed(&state.data_root.join("nox_desktop.db"))
        .unwrap_or_else(|e| json!({ "vacuumed": false, "error": e }));
    Ok(json!({
        "freedBytes": freed,
        "unloadedWorkers": before_workers,
        "vacuum": vac,
    }))
}

#[tauri::command]
fn get_library_stats(state: State<'_, AppState>) -> Result<Value, String> {
    let db_stats = state.db.stats_summary()?;
    let cache_stats = state.cache.stats(state.db.count_metadata_cache());
    let storage = crate::storage::get_status(&state.data_root);
    Ok(json!({
        "db": db_stats,
        "cache": cache_stats,
        "storage": storage,
    }))
}

#[tauri::command]
fn export_full_backup(state: State<'_, AppState>, dest_path: Option<String>) -> Result<Value, String> {
    let payload = state.db.export_backup_payload_with_roots(&state.data_root)?;
    let bytes = serde_json::to_vec_pretty(&payload).map_err(|e| e.to_string())?;
    let target = if let Some(dp) = dest_path.filter(|s| !s.trim().is_empty()) {
        PathBuf::from(dp.trim())
    } else {
        let storage_st = crate::storage::get_status(&state.data_root);
        let dir = PathBuf::from(&storage_st.config.base_dir).join("autobackup");
        let _ = std::fs::create_dir_all(&dir);
        let ts = chrono::Utc::now().format("%Y%m%d_%H%M%S");
        dir.join(format!("project-nox-backup-{ts}.noxbackup.json"))
    };
    if let Some(parent) = target.parent() {
        std::fs::create_dir_all(parent).map_err(|e| format!("Falha criando pasta de backup: {e}"))?;
    }
    std::fs::write(&target, &bytes).map_err(|e| format!("Falha salvando backup: {e}"))?;
    Ok(json!({
        "path": target.to_string_lossy(),
        "bytes": bytes.len(),
        "libraryCount": payload.get("library").and_then(|v| v.as_array()).map(|a| a.len()).unwrap_or(0),
        "historyCount": payload.get("history").and_then(|v| v.as_array()).map(|a| a.len()).unwrap_or(0),
        "settingsCount": payload.get("settings").and_then(|v| v.as_object()).map(|o| o.len()).unwrap_or(0),
    }))
}

#[tauri::command]
fn import_full_backup(state: State<'_, AppState>, path: String) -> Result<Value, String> {
    let trimmed = path.trim();
    if trimmed.is_empty() {
        return Err("Informe o caminho do arquivo de backup.".into());
    }
    let p = PathBuf::from(trimmed);
    let raw = std::fs::read(&p).map_err(|e| format!("Falha lendo arquivo de backup: {e}"))?;
    let db_path = state.data_root.join("nox_desktop.db");
    if tachibk::is_tachibk_path_or_bytes(trimmed, &raw) {
        return tachibk::import_tachibk(&state.db, &raw, &db_path);
    }
    let val: Value = serde_json::from_slice(&raw).map_err(|e| format!("JSON de backup inválido: {e}"))?;
    let mut res = state.db.import_backup_payload(&val, &db_path)?;
    if let Ok(all) = state.db.get_all_settings() {
        apply_network_settings(&all);
    }
    if let Some(obj) = res.as_object_mut() {
        obj.insert("kind".into(), json!("noxbackup_restored"));
    }
    Ok(res)
}

#[tauri::command]
fn mpv_apply_prefs(state: State<'_, AppState>) -> Result<(), String> {
    if let Ok(all) = state.db.get_all_settings() {
        state.mpv.apply_preferences(&all);
    }
    Ok(())
}

#[tauri::command]
fn mpv_diagnostics(state: State<'_, AppState>) -> Value {
    state.mpv.diagnostics()
}

#[tauri::command]
fn export_sanitized_diagnostics(state: State<'_, AppState>) -> Value {
    let cur_sha = state.bridge.current_bridge_sha256();
    startup_guard::collect_sanitized_env_diagnostics(
        &state.data_root,
        env!("CARGO_PKG_VERSION"),
        &cur_sha,
        state.mpv.diagnostics(),
        &state.bridge.sandbox.detail,
    )
}

#[tauri::command]
fn components_list(state: State<'_, AppState>) -> Vec<components::ComponentStatusDto> {
    components::list_components(&state.data_root)
}

#[tauri::command]
fn list_optional_components(state: State<'_, AppState>) -> Vec<components::ComponentStatusDto> {
    components_list(state)
}

#[tauri::command]
fn components_cancel(state: State<'_, AppState>, id: String) -> Result<bool, String> {
    let map = state
        .component_cancels
        .lock()
        .map_err(|_| "Lock de cancelamento corrompido")?;
    if let Some(flag) = map.get(&id) {
        flag.store(true, Ordering::SeqCst);
        return Ok(true);
    }
    Ok(false)
}

#[tauri::command]
fn components_set_declined(state: State<'_, AppState>, id: String, declined: bool) -> Result<(), String> {
    components::set_component_declined_once(&state.data_root, &id, declined)
}

#[tauri::command]
async fn components_install_or_resume(
    app: tauri::AppHandle,
    state: State<'_, AppState>,
    id: String,
) -> Result<components::ComponentStatusDto, String> {
    let spec = components::builtin_optional_components()
        .into_iter()
        .find(|c| c.id == id)
        .ok_or_else(|| format!("Componente desconhecido: {id}"))?;
    let cancel = Arc::new(AtomicBool::new(false));
    {
        let mut map = state
            .component_cancels
            .lock()
            .map_err(|_| "Lock de cancelamento corrompido")?;
        map.insert(id.clone(), cancel.clone());
    }
    struct CancelGuard {
        map: Arc<std::sync::Mutex<std::collections::HashMap<String, Arc<AtomicBool>>>>,
        id: String,
    }
    impl Drop for CancelGuard {
        fn drop(&mut self) {
            if let Ok(mut map) = self.map.lock() {
                map.remove(&self.id);
            }
        }
    }
    let _guard = CancelGuard {
        map: state.component_cancels.clone(),
        id: id.clone(),
    };
    let app_for_evt = app.clone();
    let on_progress = move |evt: components::ComponentProgressEvent| {
        let _ = app_for_evt.emit("component-progress", &evt);
    };
    components::install_or_resume_component_with_progress(
        &state.data_root,
        &spec,
        cancel,
        Some(&on_progress),
    )
    .await
}

#[tauri::command]
fn components_repair(state: State<'_, AppState>, id: String) -> Result<components::ComponentStatusDto, String> {
    components::repair_component(&state.data_root, &id)
}

#[tauri::command]
fn components_remove(state: State<'_, AppState>, id: String) -> Result<(), String> {
    components::remove_component(&state.data_root, &id)
}

fn apply_network_settings(all: &std::collections::HashMap<String, String>) {
    if let Some(raw) = all.get("network.dohProvider") {
        if let Ok(p) = serde_json::from_str::<i32>(raw) {
            crate::dns_resolver::set_doh_provider(p);
        }
    }
    if let Some(raw) = all.get("network.defaultUserAgent") {
        if let Ok(ua) = serde_json::from_str::<String>(raw) {
            crate::dns_resolver::set_default_user_agent(ua);
        }
    }
}

#[tauri::command]
fn nox_sync_overview(state: State<'_, AppState>) -> Result<NoxSyncOverviewDto, String> {
    state.sync.overview()
}

#[tauri::command]
fn nox_sync_renew_code(state: State<'_, AppState>) -> Result<NoxSyncOverviewDto, String> {
    state.sync.renew_code()
}

#[tauri::command]
fn nox_sync_scan_lan(state: State<'_, AppState>) -> Result<Vec<DiscoveryPeer>, String> {
    state.sync.scan_lan()
}

#[tauri::command]
fn nox_sync_revoke_peer(state: State<'_, AppState>, device_id: String) -> Result<(), String> {
    state.sync.revoke_peer(&device_id)
}

#[tauri::command]
async fn nox_sync_pair_peer(
    state: State<'_, AppState>,
    host: String,
    port: u16,
    code: String,
) -> Result<crate::sync_service::NoxSyncPeerDto, String> {
    state.sync.pair_peer(&host, port, &code).await
}

#[tauri::command]
fn nox_sync_submit_first_choice(
    state: State<'_, AppState>,
    local_choice: String,
    remote_choice: String,
    remote_peer_id: Option<String>,
    remote_platform: Option<String>,
) -> Result<Value, String> {
    state.sync.evaluate_first_choice(
        &local_choice,
        &remote_choice,
        remote_peer_id.as_deref(),
        remote_platform.as_deref(),
    )
}

#[tauri::command]
fn nox_sync_list_snapshots(state: State<'_, AppState>) -> Vec<crate::sync_service::NoxSyncSnapshotDto> {
    state.sync.list_snapshots()
}

#[tauri::command]
fn nox_sync_restore_snapshot(state: State<'_, AppState>, snapshot_id: String) -> Result<(), String> {
    state.sync.restore_snapshot(&snapshot_id)
}

#[tauri::command]
fn preview_backup_import(state: State<'_, AppState>, path: String) -> Result<Value, String> {
    let trimmed = path.trim();
    if trimmed.is_empty() {
        return Err("Informe o caminho do arquivo de backup.".into());
    }
    let raw = std::fs::read(trimmed).map_err(|e| format!("Falha lendo arquivo de backup: {e}"))?;
    if tachibk::is_tachibk_path_or_bytes(trimmed, &raw) {
        let prev = tachibk::preview_tachibk(&state.db, &raw)?;
        let _ = profile::record_metric(&state.db, "dl_preview_ok", &format!("preview:{}", trimmed.len()), 1, None);
        return Ok(prev);
    }
    let val: Value = serde_json::from_slice(&raw).map_err(|e| format!("JSON de backup inválido: {e}"))?;
    let mut prev = state.db.preview_backup_import_with_roots(&val, &state.data_root)?;
    if let Some(obj) = prev.as_object_mut() {
        obj.insert("previewOk".into(), json!(true));
    }
    Ok(prev)
}

#[tauri::command]
fn nox_sync_preview_diff(state: State<'_, AppState>, peer_id: String) -> Result<Value, String> {
    state.sync.preview_sync_diff(&peer_id)
}

#[tauri::command]
fn nox_sync_rollback_pre_sync(state: State<'_, AppState>) -> Result<(), String> {
    state.sync.rollback_pre_sync_backup()
}

#[tauri::command]
fn export_encrypted_cred_bundle(
    state: State<'_, AppState>,
    secret_keys: Vec<String>,
    passphrase: String,
) -> Result<String, String> {
    let refs: Vec<&str> = secret_keys.iter().map(|s| s.as_str()).collect();
    crate::cred_bundle::export_encrypted_cred_bundle(&state.data_root.join("vault"), &refs, &passphrase)
}

#[tauri::command]
fn import_encrypted_cred_bundle(
    state: State<'_, AppState>,
    bundle_json: String,
    passphrase: String,
) -> Result<usize, String> {
    crate::cred_bundle::import_encrypted_cred_bundle(&state.data_root.join("vault"), &bundle_json, &passphrase)
}

#[tauri::command]
async fn nox_sync_execute_sync(
    state: State<'_, AppState>,
    peer_id: String,
    selection: Option<nox_core_domain::SyncCategorySelection>,
) -> Result<Value, String> {
    state
        .sync
        .execute_sync_with_peer(&peer_id, selection.unwrap_or_default())
        .await
}

#[tauri::command]
async fn check_for_updates(state: State<'_, AppState>, manifest_url: String, allow_prerelease: bool) -> Result<UpdateCheckResult, String> {
    let resp = state
        .http_client
        .get(&manifest_url)
        .timeout(std::time::Duration::from_secs(12))
        .send()
        .await
        .map_err(|e| format!("Falha de rede verificando atualização: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("Servidor de atualização retornou HTTP {}", resp.status()));
    }
    let manifest: UpdateManifest = resp.json().await.map_err(|e| format!("Manifesto de atualização inválido: {e}"))?;
    state.cache.record_category_event("update_manifests", false, true, 512);
    let target = current_target_key();
    evaluate_manifest(env!("CARGO_PKG_VERSION"), &target, &manifest, allow_prerelease)
}

#[tauri::command]
async fn check_official_updates(state: State<'_, AppState>, channel: Option<String>) -> Result<Value, String> {
    let allow_pre = matches!(channel.as_deref(), Some("preview") | Some("beta") | Some("prerelease"));
    let resp = state
        .http_client
        .get("https://api.github.com/repos/ProjectNox-org/project-nox-app/releases?per_page=10")
        .timeout(std::time::Duration::from_secs(12))
        .header("User-Agent", "ProjectNox-Desktop/0.4.1")
        .send()
        .await
        .map_err(|e| format!("Não foi possível verificar atualizações agora: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("GitHub retornou HTTP {} ao consultar versões.", resp.status()));
    }
    let releases: Vec<Value> = resp.json().await.map_err(|e| format!("Resposta inválida: {e}"))?;
    state.cache.record_category_event("update_manifests", false, true, (releases.len() as u64) * 256);
    let cur = env!("CARGO_PKG_VERSION");
    let chosen = releases.into_iter().find(|r| {
        let draft = r.get("draft").and_then(|v| v.as_bool()).unwrap_or(false);
        let pre = r.get("prerelease").and_then(|v| v.as_bool()).unwrap_or(false);
        !draft && (allow_pre || !pre)
    });
    let Some(rel) = chosen else {
        return Ok(json!({
            "updateAvailable": false,
            "currentVersion": cur,
            "latestVersion": cur,
            "channel": if allow_pre { "preview" } else { "stable" },
            "status": "Você já está usando a versão mais recente.",
            "notes": "",
            "releaseUrl": "https://github.com/ProjectNox-org/project-nox-app/releases",
        }));
    };
    let tag = rel.get("tag_name").and_then(|v| v.as_str()).unwrap_or(cur);
    let clean_tag = tag.trim_start_matches('v').split('-').next().unwrap_or(tag);
    let parse_v = |s: &str| -> (u64, u64, u64) {
        let mut it = s.trim_start_matches('v').split('.').map(|p| p.split('-').next().unwrap_or("0").parse::<u64>().unwrap_or(0));
        (it.next().unwrap_or(0), it.next().unwrap_or(0), it.next().unwrap_or(0))
    };
    let has_update = parse_v(clean_tag) > parse_v(cur);
    let skipped_ver = state
        .db
        .get_setting("update.skippedVersion")
        .ok()
        .flatten()
        .and_then(|raw| serde_json::from_str::<String>(&raw).ok().or(Some(raw)))
        .map(|s| s.trim().trim_matches('"').to_string())
        .unwrap_or_default();
    let is_skipped = has_update && !skipped_ver.is_empty() && (skipped_ver == tag || skipped_ver == clean_tag);
    let assets = rel.get("assets").and_then(|v| v.as_array()).cloned().unwrap_or_default();
    let target_hint = if cfg!(target_os = "windows") { ".exe" } else { ".AppImage" };
    let matching_asset = assets.iter().find(|a| {
        a.get("name").and_then(|v| v.as_str()).map(|n| n.ends_with(target_hint)).unwrap_or(false)
    });
    Ok(json!({
        "updateAvailable": has_update && !is_skipped,
        "skipped": is_skipped,
        "skippedVersion": skipped_ver,
        "currentVersion": cur,
        "latestVersion": tag,
        "channel": if allow_pre { "preview" } else { "stable" },
        "status": if is_skipped {
            format!("Versão {tag} ignorada (redefina em Configurações).")
        } else if has_update {
            format!("Nova versão disponível: {tag}")
        } else {
            format!("Você já está na versão mais recente (v{cur}).")
        },
        "notes": rel.get("body").and_then(|v| v.as_str()).unwrap_or(""),
        "releaseUrl": rel.get("html_url").and_then(|v| v.as_str()).unwrap_or("https://github.com/ProjectNox-org/project-nox-app/releases"),
        "assetUrl": matching_asset.and_then(|a| a.get("browser_download_url")).and_then(|v| v.as_str()),
        "assetName": matching_asset.and_then(|a| a.get("name")).and_then(|v| v.as_str()),
        "hasDesktopAsset": matching_asset.is_some(),
    }))
}

#[tauri::command]
fn get_all_app_settings(state: State<'_, AppState>) -> Result<std::collections::HashMap<String, String>, String> {
    state.db.get_all_settings()
}

#[tauri::command]
fn get_app_setting(state: State<'_, AppState>, key: String) -> Result<Option<String>, String> {
    state.db.get_setting(&key)
}

#[tauri::command]
async fn set_app_setting(state: State<'_, AppState>, key: String, value_json: String) -> Result<(), String> {
    let db = state.db.clone();
    tokio::task::spawn_blocking(move || {
        let canonical = if key == "reader.splitDoublePages" {
            "reader.dualPageSplit".to_string()
        } else {
            key
        };
        db.set_setting(&canonical, &value_json)?;
        if canonical == "network.dohProvider" {
            if let Ok(p) = serde_json::from_str::<i32>(&value_json) {
                crate::dns_resolver::set_doh_provider(p);
            }
        } else if canonical == "network.defaultUserAgent" {
            if let Ok(ua) = serde_json::from_str::<String>(&value_json) {
                crate::dns_resolver::set_default_user_agent(ua);
            }
        }
        Ok(())
    })
    .await
    .map_err(|e| format!("Falha salvando configuração: {e}"))?
}

#[tauri::command]
fn reset_app_settings_to_defaults(state: State<'_, AppState>) -> Result<usize, String> {
    let removed = state.db.reset_app_settings_to_defaults()?;
    crate::dns_resolver::set_doh_provider(0);
    crate::dns_resolver::set_default_user_agent(String::new());
    Ok(removed)
}

#[tauri::command]
async fn detect_page_crop_margins(
    state: State<'_, AppState>,
    page_url: String,
) -> Result<crate::reader_http::PageCropMarginsDto, String> {
    let key = crate::reader_http::extract_reader_http_key(&page_url)
        .ok_or_else(|| "URL da página não pertence ao cache local do leitor.".to_string())?;
    let rh = state.reader_http.clone();
    tokio::task::spawn_blocking(move || rh.detect_crop_margins_for_key(&key))
        .await
        .map_err(|e| format!("Falha na tarefa de detecção de margens: {e}"))?
}

#[tauri::command]
fn tts_get_status(app: tauri::AppHandle) -> crate::tts_engine::TtsStatusDto {
    let rdir = tauri::Manager::path(&app).resource_dir().ok();
    crate::tts_engine::get_status(rdir.as_deref())
}

#[tauri::command]
async fn tts_list_voices(app: tauri::AppHandle) -> Vec<crate::tts_engine::TtsVoiceDto> {
    let rdir = tauri::Manager::path(&app).resource_dir().ok();
    crate::tts_engine::list_voices(rdir.as_deref()).await
}

#[tauri::command]
async fn tts_synthesize_wav(
    app: tauri::AppHandle,
    text: String,
    lang: String,
    rate: f32,
    voice: Option<String>,
) -> Result<crate::tts_engine::TtsAudioDto, String> {
    let rdir = tauri::Manager::path(&app).resource_dir().ok();
    crate::tts_engine::synthesize_wav(rdir.as_deref(), &text, &lang, rate, voice.as_deref()).await
}

#[tauri::command]
fn extract_cover_palette(state: State<'_, AppState>, cover_url: String) -> crate::cache::CoverPaletteDto {
    state.cache.extract_cover_palette(&cover_url)
}

#[tauri::command]
fn smart_cache_status(state: State<'_, AppState>) -> crate::cache::NoxSmartCacheStatusDto {
    let mode = state
        .db
        .get_setting("cache.smartMode")
        .ok()
        .flatten()
        .map(|s| s.trim_matches('"').to_string())
        .unwrap_or_else(|| "auto".to_string());
    let data_saver = state
        .db
        .get_setting("cache.dataSaver")
        .ok()
        .flatten()
        .map(|s| s.trim() == "true")
        .unwrap_or(false);
    let (total_mb, avail_mb) = crate::cache::read_system_ram_mb();
    let cores = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4);
    crate::cache::compute_smart_cache_status(&mode, data_saver, total_mb, avail_mb, cores)
}

#[tauri::command]
fn smart_cache_configure(
    state: State<'_, AppState>,
    mode: String,
    data_saver: bool,
) -> Result<crate::cache::NoxSmartCacheStatusDto, String> {
    let (total_mb, avail_mb) = crate::cache::read_system_ram_mb();
    let cores = std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4);
    let status = crate::cache::compute_smart_cache_status(&mode, data_saver, total_mb, avail_mb, cores);
    let _ = state.db.set_setting("cache.smartMode", &serde_json::to_string(&status.mode).unwrap_or_else(|_| "\"auto\"".into()));
    let _ = state.db.set_setting("cache.dataSaver", if data_saver { "true" } else { "false" });
    state.cache.apply_ram_budgets(
        status.cover_ram_budget_mb,
        status.thumb_ram_budget_mb,
        status.page_ram_budget_mb,
    );
    Ok(status)
}

#[tauri::command]
fn player_set_always_on_top(app: tauri::AppHandle, enabled: bool) -> Result<(), String> {
    if let Some(win) = tauri::Manager::get_webview_window(&app, "main") {
        win.set_always_on_top(enabled).map_err(|e| e.to_string())?;
    }
    Ok(())
}

#[tauri::command]
fn storage_get_status(state: State<'_, AppState>) -> crate::storage::StorageStatusDto {
    crate::storage::get_status(&state.data_root)
}

#[tauri::command]
async fn storage_pick_folder(title: Option<String>, initial_dir: Option<String>) -> Option<String> {
    crate::storage::pick_folder_native(
        title.as_deref().unwrap_or("Selecionar pasta de armazenamento"),
        initial_dir.as_deref(),
    )
    .await
}

#[tauri::command]
fn storage_complete_onboarding(
    state: State<'_, AppState>,
    base_dir: String,
    save_as_cbz: Option<bool>,
) -> Result<crate::storage::StorageStatusDto, String> {
    let trimmed = base_dir.trim();
    if trimmed.is_empty() {
        return Err("Informe um diretório válido.".into());
    }
    let bp = PathBuf::from(trimmed);
    let st = crate::storage::probe_storage_dir(&bp);
    if st != crate::storage::StorageState::Ok {
        return Err(format!("Diretório indisponível ou sem permissão de escrita: {trimmed}"));
    }
    crate::storage::ensure_android_layout(&bp)?;
    let mut cfg = crate::storage::load_config(&state.data_root);
    cfg.base_dir = bp.to_string_lossy().into_owned();
    cfg.onboarding_done = true;
    if let Some(cbz) = save_as_cbz {
        cfg.save_as_cbz = cbz;
    }
    crate::storage::save_config(&state.data_root, &cfg)?;
    let _ = state.db.set_setting("storage.onboardingDone", "true");
    Ok(crate::storage::get_status(&state.data_root))
}

#[tauri::command]
async fn storage_change_directory(
    state: State<'_, AppState>,
    target_kind: String,
    new_dir: String,
    mode: crate::storage::MigrationMode,
) -> Result<crate::storage::MigrationResultDto, String> {
    let dr = state.data_root.clone();
    tokio::task::spawn_blocking(move || crate::storage::change_directory(&dr, &target_kind, &new_dir, mode))
        .await
        .map_err(|e| format!("Falha na thread de migração: {e}"))?
}

#[tauri::command]
fn storage_set_cbz_mode(state: State<'_, AppState>, save_as_cbz: bool) -> Result<crate::storage::StorageStatusDto, String> {
    let mut cfg = crate::storage::load_config(&state.data_root);
    cfg.save_as_cbz = save_as_cbz;
    crate::storage::save_config(&state.data_root, &cfg)?;
    Ok(crate::storage::get_status(&state.data_root))
}

#[tauri::command]
fn storage_restore_defaults(state: State<'_, AppState>) -> Result<crate::storage::StorageStatusDto, String> {
    let def = crate::storage::recommended_default_base_dir();
    crate::storage::ensure_android_layout(&def)?;
    let mut cfg = crate::storage::load_config(&state.data_root);
    cfg.base_dir = def.to_string_lossy().into_owned();
    cfg.downloads_override_dir = None;
    cfg.onboarding_done = true;
    crate::storage::save_config(&state.data_root, &cfg)?;
    let _ = state.db.set_setting("storage.onboardingDone", "true");
    Ok(crate::storage::get_status(&state.data_root))
}

#[tauri::command]
fn storage_open_folder(state: State<'_, AppState>, which: Option<String>, custom_path: Option<String>) -> Result<(), String> {
    let cfg = crate::storage::load_config(&state.data_root);
    let target = if let Some(cp) = custom_path.filter(|s| !s.trim().is_empty()) {
        PathBuf::from(cp)
    } else {
        match which.as_deref().unwrap_or("downloads") {
            "base" => PathBuf::from(&cfg.base_dir),
            "anime" | "animes" => PathBuf::from(&cfg.base_dir).join("animes"),
            "novel" | "novels" => PathBuf::from(&cfg.base_dir).join("novels"),
            "backups" | "autobackup" => PathBuf::from(&cfg.base_dir).join("autobackup"),
            "translations" => PathBuf::from(&cfg.base_dir).join("translations"),
            "local" => PathBuf::from(&cfg.base_dir).join("local"),
            _ => crate::storage::effective_downloads_root(&cfg),
        }
    };
    crate::storage::open_in_file_manager(&target)
}

#[tauri::command]
fn storage_index_downloads(state: State<'_, AppState>) -> Vec<crate::storage::IndexedDownloadDto> {
    let cfg = crate::storage::load_config(&state.data_root);
    crate::storage::index_existing_downloads(&cfg)
}

#[tauri::command]
fn storage_recover_migration(state: State<'_, AppState>) -> Result<String, String> {
    crate::storage::recover_interrupted_migration(&state.data_root)
}

#[tauri::command]
fn storage_preview_migration(
    state: State<'_, AppState>,
    new_dir: String,
) -> Result<crate::storage::MigrationPreviewDto, String> {
    crate::storage::preview_directory_migration(&state.data_root, &new_dir)
}

#[tauri::command]
async fn storage_set_unified_dir(
    state: State<'_, AppState>,
    new_dir: String,
    mode: crate::storage::MigrationMode,
) -> Result<crate::storage::MigrationResultDto, String> {
    let dr = state.data_root.clone();
    tokio::task::spawn_blocking(move || {
        let res = crate::storage::change_directory(&dr, "base", &new_dir, mode)?;
        let mut cfg = crate::storage::load_config(&dr);
        cfg.downloads_override_dir = None;
        let _ = crate::storage::save_config(&dr, &cfg);
        Ok(res)
    })
    .await
    .map_err(|e| format!("Falha na thread de migração: {e}"))?
}

#[tauri::command]
fn list_work_downloaded_chapters(
    state: State<'_, AppState>,
    media_type: String,
    source_name: String,
    work_title: String,
    chapters: Vec<String>,
) -> Vec<Value> {
    let cfg = crate::storage::load_config(&state.data_root);
    crate::storage::list_work_downloaded_chapters(&cfg, &media_type, &source_name, &work_title, &chapters)
}

#[tauri::command]
fn delete_chapter_downloads_batch(
    state: State<'_, AppState>,
    media_type: String,
    source_name: String,
    work_title: String,
    chapters: Vec<String>,
) -> Value {
    let cfg = crate::storage::load_config(&state.data_root);
    crate::storage::delete_chapter_downloads_batch(&cfg, &media_type, &source_name, &work_title, &chapters)
}

#[tauri::command]
fn resolve_offline_media(
    state: State<'_, AppState>,
    media_type: String,
    source_name: String,
    work_title: String,
    item_name: String,
    item_url: String,
) -> Option<crate::storage::OfflineMediaMatch> {
    let cfg = crate::storage::load_config(&state.data_root);
    crate::storage::resolve_offline_chapter_or_episode(&cfg, &media_type, &source_name, &work_title, &item_name, &item_url)
}

#[tauri::command]
async fn download_enqueue(
    state: State<'_, AppState>,
    request: EnqueueDownloadRequest,
) -> Result<DownloadEventPayload, String> {
    state.downloads.enqueue(request).await
}

#[tauri::command]
async fn download_enqueue_batch(
    state: State<'_, AppState>,
    requests: Vec<EnqueueDownloadRequest>,
) -> Result<Vec<DownloadEventPayload>, String> {
    state.downloads.enqueue_batch(requests).await
}

#[tauri::command]
async fn download_pause(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.downloads.pause(&id).await
}

#[tauri::command]
async fn download_resume(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.downloads.resume(&id).await
}

#[tauri::command]
async fn download_pause_all(state: State<'_, AppState>) -> Result<(), String> {
    state.downloads.pause_all().await;
    Ok(())
}

#[tauri::command]
async fn download_resume_all(state: State<'_, AppState>) -> Result<(), String> {
    state.downloads.resume_all().await;
    Ok(())
}

#[tauri::command]
async fn download_cancel(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.downloads.cancel(&id).await
}

#[tauri::command]
async fn download_cancel_all(state: State<'_, AppState>) -> Result<usize, String> {
    Ok(state.downloads.cancel_all().await)
}

#[tauri::command]
async fn download_reorder(state: State<'_, AppState>, ids: Vec<String>) -> Result<Vec<downloads::DownloadEventPayload>, String> {
    Ok(state.downloads.reorder(ids).await)
}

#[tauri::command]
async fn download_retry(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.downloads.retry(&id).await
}

#[tauri::command]
async fn download_clear_done(state: State<'_, AppState>) -> Result<(), String> {
    state.downloads.clear_done().await;
    Ok(())
}

#[tauri::command]
async fn download_remove_task(state: State<'_, AppState>, id: String) -> Result<(), String> {
    state.downloads.remove_task(&id).await;
    Ok(())
}

#[tauri::command]
async fn download_queue_snapshot(state: State<'_, AppState>) -> Result<Vec<DownloadEventPayload>, String> {
    Ok(state.downloads.snapshot().await)
}

const DOWNLOAD_MAX_ATTEMPTS: usize = 3;
const DOWNLOAD_BACKOFF_MS: &[u64] = &[500, 1500, 3000];
const DOWNLOAD_MAX_CONCURRENT_PAGES: usize = 4;
const DOWNLOAD_MAX_CONCURRENT_CHAPTERS: usize = 2;

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct BulkChapterItem {
    chapter_name: String,
    chapter_url: String,
}

#[derive(Clone)]
struct DownloadContext {
    bridge: Arc<BridgeManager>,
    cache: Arc<GlobalCacheManager>,
    in_flight_downloads: Arc<tokio::sync::Mutex<std::collections::HashSet<String>>>,
    data_root: PathBuf,
    trust_origin: String,
    jar_name: String,
    ext_pkg_name: String,
    ext_class: String,
    source_id: String,
    source_name: String,
    media_type: String,
    work_title: String,
    save_as_cbz: Option<bool>,
}

struct DownloadKeyGuard {
    set: Arc<tokio::sync::Mutex<std::collections::HashSet<String>>>,
    key: String,
}

impl Drop for DownloadKeyGuard {
    fn drop(&mut self) {
        if self.key.is_empty() {
            return;
        }
        let key = std::mem::take(&mut self.key);
        if let Ok(mut g) = self.set.try_lock() {
            g.remove(&key);
            return;
        }
        let set = self.set.clone();
        if let Ok(rt) = tokio::runtime::Handle::try_current() {
            rt.spawn(async move {
                set.lock().await.remove(&key);
            });
        }
    }
}

pub(crate) fn is_transient_download_error(err: &str) -> bool {
    let low = err.to_lowercase();
    for perm in [
        "http 400",
        "http error 400",
        "http 401",
        "http error 401",
        "http 403",
        "http error 403",
        "http 404",
        "http error 404",
        "http 410",
        "http error 410",
        "auth_required",
        "auth_or_challenge_required",
        "nenhuma página",
        "inválida",
        "invalido",
        "inválido",
        "permissão",
        "permissao",
        "espaço",
        "espaco",
        "já está em andamento",
        "ja esta em andamento",
        "página html",
        "url da imagem vazia",
        "url da imagem ausente",
    ] {
        if low.contains(perm) {
            return false;
        }
    }
    for tok in low.split(|c: char| !c.is_ascii_alphanumeric()) {
        if matches!(tok, "400" | "401" | "403" | "404" | "410") {
            return false;
        }
    }
    for tr in [
        "408",
        "425",
        "429",
        "500",
        "502",
        "503",
        "504",
        "timeout",
        "timed out",
        "connection reset",
        "broken pipe",
        "unexpected eof",
        "eof",
        "temporarily unavailable",
        "dns",
        "try again",
        "getclass()",
        "null object reference",
    ] {
        if low.contains(tr) {
            return true;
        }
    }
    false
}

async fn run_with_transient_retry<T, F, Fut>(
    max_attempts: usize,
    backoffs_ms: &[u64],
    mut op: F,
) -> Result<(T, u32), String>
where
    F: FnMut() -> Fut,
    Fut: std::future::Future<Output = Result<T, String>>,
{
    let attempts = max_attempts.max(1);
    let mut retries_used: u32 = 0;
    let mut last_err = String::new();
    for attempt in 0..attempts {
        match op().await {
            Ok(val) => return Ok((val, retries_used)),
            Err(e) => {
                let can_retry = attempt + 1 < attempts && is_transient_download_error(&e);
                if !can_retry {
                    return Err(e);
                }
                retries_used += 1;
                last_err = e;
                let delay = backoffs_ms
                    .get(attempt)
                    .copied()
                    .or_else(|| backoffs_ms.last().copied())
                    .unwrap_or(500);
                if delay > 0 {
                    tokio::time::sleep(std::time::Duration::from_millis(delay)).await;
                }
            }
        }
    }
    Err(last_err)
}

async fn build_download_context(
    state: &AppState,
    pkg_name: &str,
    source_id: String,
    source_name: String,
    media_type: String,
    work_title: String,
    save_as_cbz: Option<bool>,
) -> Result<DownloadContext, String> {
    let ext = state.db.get_extension(pkg_name)?;
    let ext = maybe_auto_reconvert_extension(state, ext).await;
    let jar_name = BridgeManager::jar_filename(std::path::Path::new(&ext.jar_path))?;
    Ok(DownloadContext {
        bridge: state.bridge.clone(),
        cache: state.cache.clone(),
        in_flight_downloads: state.in_flight_downloads.clone(),
        data_root: state.data_root.clone(),
        trust_origin: ext.trust_origin,
        jar_name,
        ext_pkg_name: ext.pkg_name,
        ext_class: ext.ext_class,
        source_id,
        source_name,
        media_type,
        work_title,
        save_as_cbz,
    })
}

async fn download_chapter_offline_with_ctx(
    ctx: DownloadContext,
    chapter_name: String,
    chapter_url: String,
) -> Result<Value, String> {
    let dedup_key = format!("{}:{}:{}", ctx.media_type, ctx.source_id, chapter_url);
    {
        let mut active = ctx.in_flight_downloads.lock().await;
        if !active.insert(dedup_key.clone()) {
            return Err("Download já está em andamento para este capítulo.".into());
        }
    }
    let _key_guard = DownloadKeyGuard {
        set: ctx.in_flight_downloads.clone(),
        key: dedup_key,
    };

    let (pages_val, list_retries) = run_with_transient_retry(
        DOWNLOAD_MAX_ATTEMPTS,
        DOWNLOAD_BACKOFF_MS,
        || {
            let bridge = ctx.bridge.clone();
            let trust = ctx.trust_origin.clone();
            let jar = ctx.jar_name.clone();
            let pkg = ctx.ext_pkg_name.clone();
            let cls = ctx.ext_class.clone();
            let sid = ctx.source_id.clone();
            let cu = chapter_url.clone();
            let cn = chapter_name.clone();
            async move {
                bridge
                    .ensure_loaded_and_call(
                        &trust,
                        &jar,
                        &pkg,
                        &cls,
                        "page_list",
                        json!({
                            "sourceId": sid,
                            "chapterUrl": cu,
                            "chapterName": cn,
                        }),
                    )
                    .await
            }
        },
    )
    .await?;

    let pages_arr = pages_val
        .get("pages")
        .and_then(|v| v.as_array())
        .ok_or("Lista de páginas inválida")?
        .clone();
    if pages_arr.is_empty() {
        return Err("Nenhuma página retornada pela fonte.".into());
    }

    let total_pages = pages_arr.len();
    let sem = Arc::new(tokio::sync::Semaphore::new(DOWNLOAD_MAX_CONCURRENT_PAGES));
    let mut join_set = tokio::task::JoinSet::new();

    for (idx, p) in pages_arr.into_iter().enumerate() {
        let p_url = p.get("url").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let p_img = p.get("imageUrl").and_then(|v| v.as_str()).unwrap_or("").to_string();
        let sem = sem.clone();
        let ctx_p = ctx.clone();
        join_set.spawn(async move {
            let _permit = sem
                .acquire()
                .await
                .map_err(|_| "Semáforo de download cancelado.".to_string())?;
            let (dto, page_retries) = run_with_transient_retry(
                DOWNLOAD_MAX_ATTEMPTS,
                DOWNLOAD_BACKOFF_MS,
                || {
                    let bridge = ctx_p.bridge.clone();
                    let cache = ctx_p.cache.clone();
                    let trust = ctx_p.trust_origin.clone();
                    let jar = ctx_p.jar_name.clone();
                    let pkg = ctx_p.ext_pkg_name.clone();
                    let cls = ctx_p.ext_class.clone();
                    let sid = ctx_p.source_id.clone();
                    let page_url = p_url.clone();
                    let img_url = p_img.clone();
                    async move {
                        use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
                        let cache_key = GlobalCacheManager::hash_key(
                            "page",
                            &format!("{sid}\n{page_url}\n{img_url}"),
                        );
                        let blob = cache
                            .get_or_fetch("pages", &cache_key, || async move {
                                let val = bridge
                                    .ensure_loaded_and_call(
                                        &trust,
                                        &jar,
                                        &pkg,
                                        &cls,
                                        "fetch_image",
                                        json!({
                                            "sourceId": sid,
                                            "index": idx as i32,
                                            "url": page_url,
                                            "imageUrl": img_url,
                                        }),
                                    )
                                    .await?;
                                let mime = val
                                    .get("mime")
                                    .and_then(|v| v.as_str())
                                    .unwrap_or("image/jpeg")
                                    .to_string();
                                let b64 = val
                                    .get("dataBase64")
                                    .and_then(|v| v.as_str())
                                    .unwrap_or("");
                                let bytes = B64
                                    .decode(b64)
                                    .map_err(|e| format!("Imagem inválida p{}: {e}", idx + 1))?;
                                if bytes.is_empty() {
                                    return Err(format!("Imagem vazia retornada na página {}", idx + 1));
                                }
                                Ok(CachedBlob { mime, bytes })
                            })
                            .await?;
                        if blob.bytes.is_empty() {
                            return Err(format!("Imagem vazia retornada na página {}", idx + 1));
                        }
                        let ext = match blob.mime.as_str() {
                            "image/png" => "png",
                            "image/webp" => "webp",
                            "image/gif" => "gif",
                            _ => "jpg",
                        };
                        Ok((ext.to_string(), blob.bytes))
                    }
                },
            )
            .await?;
            Ok::<(usize, (String, Vec<u8>), u32), String>((idx, dto, page_retries))
        });
    }

    let mut ordered: Vec<Option<(String, Vec<u8>)>> = vec![None; total_pages];
    let mut total_retries = list_retries;
    while let Some(joined) = join_set.join_next().await {
        match joined {
            Ok(Ok((idx, page_data, page_retries))) => {
                total_retries += page_retries;
                ordered[idx] = Some(page_data);
            }
            Ok(Err(e)) => {
                join_set.abort_all();
                return Err(e);
            }
            Err(e) => {
                join_set.abort_all();
                return Err(format!("Tarefa de download interrompida: {e}"));
            }
        }
    }

    let mut downloaded: Vec<(String, Vec<u8>)> = Vec::with_capacity(total_pages);
    for (idx, slot) in ordered.into_iter().enumerate() {
        let item = slot.ok_or_else(|| format!("Página {} ausente após download.", idx + 1))?;
        if item.1.is_empty() {
            return Err(format!("Página {} está vazia após download.", idx + 1));
        }
        downloaded.push(item);
    }

    let cfg = crate::storage::load_config(&ctx.data_root);
    let as_cbz = ctx.save_as_cbz.unwrap_or(cfg.save_as_cbz);
    let saved_path = crate::storage::save_chapter_pages(
        &cfg,
        &ctx.media_type,
        &ctx.source_name,
        &ctx.work_title,
        &chapter_name,
        &downloaded,
        as_cbz,
    )?;
    Ok(json!({
        "savedPath": saved_path.to_string_lossy(),
        "pagesCount": downloaded.len(),
        "isCbz": as_cbz,
        "retriesUsed": total_retries,
    }))
}

#[tauri::command]
async fn download_chapter_offline(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    source_name: String,
    media_type: String,
    work_title: String,
    chapter_name: String,
    chapter_url: String,
    save_as_cbz: Option<bool>,
) -> Result<Value, String> {
    let ctx = build_download_context(
        &state,
        &pkg_name,
        source_id,
        source_name,
        media_type,
        work_title,
        save_as_cbz,
    )
    .await?;
    download_chapter_offline_with_ctx(ctx, chapter_name, chapter_url).await
}

#[tauri::command]
async fn download_chapters_bulk(
    state: State<'_, AppState>,
    pkg_name: String,
    source_id: String,
    source_name: String,
    media_type: String,
    work_title: String,
    chapters: Vec<BulkChapterItem>,
    save_as_cbz: Option<bool>,
) -> Result<Value, String> {
    if chapters.is_empty() {
        return Ok(json!({
            "total": 0,
            "succeeded": 0,
            "failed": 0,
            "items": [],
        }));
    }
    let ctx = build_download_context(
        &state,
        &pkg_name,
        source_id,
        source_name,
        media_type,
        work_title,
        save_as_cbz,
    )
    .await?;
    let total = chapters.len();
    let sem = Arc::new(tokio::sync::Semaphore::new(DOWNLOAD_MAX_CONCURRENT_CHAPTERS));
    let mut join_set = tokio::task::JoinSet::new();

    for (idx, item) in chapters.into_iter().enumerate() {
        let sem = sem.clone();
        let ctx_c = ctx.clone();
        join_set.spawn(async move {
            let _permit = sem.acquire().await;
            let res = download_chapter_offline_with_ctx(
                ctx_c,
                item.chapter_name.clone(),
                item.chapter_url.clone(),
            )
            .await;
            let row = match res {
                Ok(val) => json!({
                    "chapterName": item.chapter_name,
                    "chapterUrl": item.chapter_url,
                    "ok": true,
                    "error": Value::Null,
                    "savedPath": val.get("savedPath").cloned().unwrap_or(Value::Null),
                    "pagesCount": val.get("pagesCount").cloned().unwrap_or(json!(0)),
                    "isCbz": val.get("isCbz").cloned().unwrap_or(Value::Null),
                    "retriesUsed": val.get("retriesUsed").cloned().unwrap_or(json!(0)),
                }),
                Err(e) => json!({
                    "chapterName": item.chapter_name,
                    "chapterUrl": item.chapter_url,
                    "ok": false,
                    "error": e,
                    "savedPath": Value::Null,
                    "pagesCount": 0,
                    "isCbz": Value::Null,
                    "retriesUsed": 0,
                }),
            };
            (idx, row)
        });
    }

    let mut ordered: Vec<Option<Value>> = vec![None; total];
    while let Some(joined) = join_set.join_next().await {
        if let Ok((idx, row)) = joined {
            ordered[idx] = Some(row);
        }
    }
    let items: Vec<Value> = ordered
        .into_iter()
        .flatten()
        .collect();
    let succeeded = items.iter().filter(|v| v.get("ok").and_then(|x| x.as_bool()) == Some(true)).count();
    let failed = items.len().saturating_sub(succeeded);
    Ok(json!({
        "total": total,
        "succeeded": succeeded,
        "failed": failed,
        "items": items,
    }))
}

#[tauri::command]
fn read_offline_chapter(path: String) -> Result<Vec<crate::storage::OfflinePageDto>, String> {
    crate::storage::read_offline_chapter_pages(&path)
}

#[tauri::command]
fn read_offline_novel_text(path: String) -> Result<String, String> {
    crate::storage::read_offline_novel_text(&path)
}

#[tauri::command]
fn inspect_local_ebook(state: State<'_, AppState>, path: String) -> Result<nox_core_ebook::EbookMetadata, String> {
    let cache_root = state.data_root.join("ebook_cache");
    nox_core_ebook::inspect_ebook(std::path::Path::new(&path), &cache_root).map_err(|e| e.to_string())
}

#[tauri::command]
async fn read_ebook_chapter(
    state: State<'_, AppState>,
    path: String,
    chapter_index: usize,
) -> Result<nox_core_ebook::EbookChapter, String> {
    let cache_root = state.data_root.join("ebook_cache");
    tokio::task::spawn_blocking(move || {
        nox_core_ebook::load_ebook_chapter(std::path::Path::new(&path), chapter_index, &cache_root)
            .map_err(|e| e.to_string())
    })
    .await
    .map_err(|e| format!("Falha ao ler capítulo do ebook: {e}"))?
}

#[tauri::command]
fn search_ebook_chapters(
    state: State<'_, AppState>,
    path: String,
    query: String,
) -> Result<Vec<nox_core_ebook::EbookSearchHit>, String> {
    let cache_root = state.data_root.join("ebook_cache");
    nox_core_ebook::search_ebook_text(std::path::Path::new(&path), &query, &cache_root)
        .map_err(|e| e.to_string())
}

#[tauri::command]
fn take_pending_open_files(state: State<'_, AppState>) -> Vec<String> {
    if let Ok(mut guard) = state.pending_open_files.lock() {
        std::mem::take(&mut *guard)
    } else {
        Vec::new()
    }
}

#[tauri::command]
fn import_local_book(
    state: State<'_, AppState>,
    source_path: String,
    add_to_library: bool,
) -> Result<Value, String> {
    let src = std::path::Path::new(&source_path);
    if !src.is_file() {
        return Err("Arquivo de livro não encontrado.".into());
    }
    let ext = src
        .extension()
        .and_then(|s| s.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    if !matches!(ext.as_str(), "epub" | "mobi" | "azw" | "azw3" | "prc" | "html" | "htm" | "txt") {
        return Err(format!("Formato não suportado para importação de livro: .{ext}"));
    }
    let cache_root = state.data_root.join("ebook_cache");
    let meta = nox_core_ebook::inspect_ebook(src, &cache_root).map_err(|e| e.to_string())?;
    let base_dir = PathBuf::from(&crate::storage::load_config(&state.data_root).base_dir);
    let dest_dir = base_dir.join("localnovel");
    std::fs::create_dir_all(&dest_dir).map_err(|e| format!("Erro criando pasta localnovel: {e}"))?;
    let raw_stem = src
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("Livro");
    let clean_stem: String = raw_stem
        .chars()
        .map(|c| match c {
            '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|' | '\0' => '_',
            _ => c,
        })
        .collect::<String>()
        .trim()
        .to_string();
    let stem = if clean_stem.is_empty() { "Livro".to_string() } else { clean_stem };
    let mut dest_path = dest_dir.join(format!("{stem}.{ext}"));
    let mut suffix = 2usize;
    let src_canon = std::fs::canonicalize(src).ok();
    while dest_path.exists() {
        if src_canon.is_some() && std::fs::canonicalize(&dest_path).ok() == src_canon {
            break;
        }
        dest_path = dest_dir.join(format!("{stem} ({suffix}).{ext}"));
        suffix += 1;
    }
    if src_canon.is_none() || std::fs::canonicalize(&dest_path).ok() != src_canon {
        std::fs::copy(src, &dest_path).map_err(|e| format!("Erro copiando livro original: {e}"))?;
    }
    let dest_str = crate::local_source::strip_verbatim_prefix(&dest_path);
    let cover_url = meta.cover_path.clone();
    if add_to_library {
        let portable_roots = nox_core_domain::paths::LocalPathRoots {
            base: base_dir.to_string_lossy().into_owned(),
            downloads: base_dir.join("downloads").to_string_lossy().into_owned(),
            profile: state.data_root.join("profile").to_string_lossy().into_owned(),
            backups: base_dir.join("autobackup").to_string_lossy().into_owned(),
        };
        let portable_url = nox_core_domain::paths::normalize_cross_platform_path(&dest_str, Some(&portable_roots));
        use sha2::{Digest, Sha256};
        let mut h = Sha256::new();
        h.update(portable_url.as_bytes());
        let id_hex = hex::encode(h.finalize());
        let dto = LibraryItemDto {
            stable_id: format!("local:novel:{}", &id_hex[..16]),
            content_type: "novel".into(),
            source_id: 0,
            url: portable_url,
            title: if meta.title.trim().is_empty() { stem } else { meta.title.clone() },
            author: if meta.author.trim().is_empty() { None } else { Some(meta.author.clone()) },
            cover_url: cover_url.clone(),
            original_cover_url: cover_url.clone(),
            category: "Default".into(),
            favorite: true,
            chapters_read: 0,
            chapters_total: meta.chapter_count as i64,
            updated_at: chrono::Utc::now().to_rfc3339(),
        };
        state.db.upsert_library_item(&dto)?;
    }
    Ok(json!({
        "path": dest_str,
        "title": meta.title,
        "author": meta.author,
        "format": meta.format,
        "chapterCount": meta.chapter_count,
        "coverPath": meta.cover_path,
        "addedToLibrary": add_to_library,
    }))
}

#[tauri::command]
fn get_app_info() -> Value {
    json!({
        "version": env!("CARGO_PKG_VERSION"),
        "target": current_target_key(),
        "supportUrl": "https://livepix.gg/projectnox",
        "strictJvmVerification": true,
    })
}

pub fn run() {
    // Must happen BEFORE any libmpv / GTK float parsing under non-C locales (pt_BR, en_CA, etc.)
    mpv_ffi::ensure_c_numeric_locale();

    let data_root = dirs::data_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("project-nox-desktop");
    let _ = std::fs::create_dir_all(&data_root);
    startup_guard::init_startup_logging(&data_root);
    startup_guard::log_step(&data_root, "locale", "C numeric locale set");
    let prev_crashed = startup_guard::begin_startup_attempt(&data_root);
    let gpu_mode = startup_guard::configure_windows_webview2_fallback(&data_root, prev_crashed);
    startup_guard::log_step(&data_root, "gpu_mode", &gpu_mode);
    #[cfg(target_os = "windows")]
    if startup_guard::detect_webview2_runtime().is_none() {
        let msg = "Microsoft Edge WebView2 Runtime não foi encontrado neste Windows. Instale o WebView2 Evergreen Runtime (https://developer.microsoft.com/pt-br/microsoft-edge/webview2/) e abra o Project Nox novamente.";
        startup_guard::log_step(&data_root, "webview2_check", "MISSING");
        startup_guard::show_fatal_dialog("Project Nox — WebView2 ausente", msg);
        return;
    }
    let runtime_dir = std::env::var("XDG_RUNTIME_DIR").unwrap_or_else(|_| data_root.to_string_lossy().to_string());
    let lock_path = PathBuf::from(runtime_dir).join("project-nox-desktop.lock");
    let instance_guard = SingleInstanceGuard::acquire(&lock_path).ok();
    startup_guard::log_step(&data_root, "single_instance", if instance_guard.is_some() { "acquired" } else { "already_locked_or_unavailable" });

    let db_path = data_root.join("nox_desktop.db");
    let db = match AppDb::open(&db_path) {
        Ok(d) => {
            startup_guard::log_step(&data_root, "sqlite_open", "ok");
            d
        }
        Err(e) => {
            let msg = format!("Falha ao inicializar banco SQLite local: {e}");
            startup_guard::log_step(&data_root, "sqlite_open", &msg);
            startup_guard::show_fatal_dialog("Project Nox — Erro de banco", &msg);
            return;
        }
    };
    let tr_queue = Arc::new(
        translation_queue::TranslationQueueService::open_shared(db.shared_conn())
            .expect("Falha inicializando fila de traduções SQLite"),
    );
    let cache = Arc::new(GlobalCacheManager::new(&data_root));
    if let Ok(summary) = db.repair_legacy_history_once(&db_path, &cache) {
        if summary.get("skipped").and_then(|v| v.as_bool()) == Some(false) {
            eprintln!("[NOX] Legacy history repair completed: {summary}");
        }
    }
    let db_for_bg_maint = db.clone();
    let db_path_for_bg_maint = db_path.clone();
    if let Ok(all_settings) = db.get_all_settings() {
        apply_network_settings(&all_settings);
    }
    let sync = match DesktopSyncService::open(&data_root) {
        Ok(s) => {
            startup_guard::log_step(&data_root, "sync_open", "ok");
            Arc::new(s)
        }
        Err(e) => {
            let msg = format!("Falha ao inicializar Nox Sync: {e}");
            startup_guard::log_step(&data_root, "sync_open", &msg);
            startup_guard::show_fatal_dialog("Project Nox — Erro Nox Sync", &msg);
            return;
        }
    };
    let db_for_migration = db.clone();
    let sync_for_setup = sync.clone();
    let sync_for_exit = sync.clone();
    let data_root_for_setup = data_root.clone();
    let data_root_for_exit_log = data_root.clone();
    let resources = resolve_resources().ok();
    let bridge = Arc::new(BridgeManager::new(data_root.clone(), resources));
    let bridge_for_setup = bridge.clone();
    let bridge_for_exit = bridge.clone();
    let data_root_for_wv = data_root.clone();
    let wv_rpc_slot: Arc<tokio::sync::Mutex<Option<Arc<webview_rpc::WebViewRpcServer>>>> =
        Arc::new(tokio::sync::Mutex::new(None));
    let wv_rpc_for_setup = wv_rpc_slot.clone();
    let wv_rpc_for_exit = wv_rpc_slot.clone();
    let mpv = Arc::new(EmbeddedMpvController::new());
    mpv.set_shaders_dir(data_root.join("components").join("anime4k-shaders"));
    let ocr = Arc::new(DesktopOcrService::with_vault_dir(data_root.join("vault")));
    let tdlib = Arc::new(telegram::TdlibClient::new(data_root.join("tdlib_session")));
    let tg_cloud_rt = Arc::new(telegram_cloud::TelegramCloudRuntime::new());
    let torrent = Arc::new(nox_core_torrent::TorrentSessionManager::new(data_root.join("torrent_cache")));
    let torrent_for_exit = torrent.clone();
    let http_client = crate::dns_resolver::build_nox_http_client(15, 8)
        .unwrap_or_else(|_| reqwest::Client::new());
    let downloads = Arc::new(DownloadManager::new(
        db.clone(),
        cache.clone(),
        bridge.clone(),
        http_client.clone(),
        data_root.clone(),
    ));
    let downloads_for_setup = downloads.clone();
    let component_cancels = Arc::new(std::sync::Mutex::new(std::collections::HashMap::new()));
    let in_flight_downloads = Arc::new(tokio::sync::Mutex::new(std::collections::HashSet::new()));
    let bridge_only_cover_sources = Arc::new(std::sync::Mutex::new(std::collections::HashSet::new()));
    let meta_in_flight = Arc::new(tokio::sync::Mutex::new(std::collections::HashMap::new()));
    let update_cancel = Arc::new(AtomicBool::new(false));
    let ext_batch_cancel = Arc::new(AtomicBool::new(false));
    let discord_oauth_cancel_flag = Arc::new(AtomicBool::new(false));
    let discord_ipc = Arc::new(DiscordIpcManager::new());
    let discord_ipc_for_exit = discord_ipc.clone();
    let pending_open_files_vec: Vec<String> = std::env::args()
        .skip(1)
        .filter(|arg| {
            if arg.starts_with('-') {
                return false;
            }
            let p = std::path::Path::new(arg);
            if !p.is_file() {
                return false;
            }
            matches!(
                p.extension().and_then(|s| s.to_str()).unwrap_or("").to_ascii_lowercase().as_str(),
                "epub" | "mobi" | "azw" | "azw3" | "prc" | "html" | "htm" | "txt" | "pdf"
            )
        })
        .collect();
    let pending_open_files = Arc::new(std::sync::Mutex::new(pending_open_files_vec));
    let mpv_for_proto = mpv.clone();
    let mpv_for_exit = mpv.clone();
    let cache_for_covers = cache.clone();
    let cache_for_thumbs = cache.clone();
    let cache_for_pages = cache.clone();
    let (reader_http, reader_http_listener) =
        reader_http::ReaderHttpServer::bind_sync(cache.clone()).expect("bind reader http");
    let reader_http_for_setup = reader_http.clone();
    let mut reader_http_listener_opt = Some(reader_http_listener);

        let app = match tauri::Builder::default()
        .setup(move |app| {
            if let Ok(rdir) = tauri::Manager::path(app).resource_dir() {
                bridge_for_setup.set_resource_hint(rdir);
            }
            // R13-P2 §13.2: Migrate legacy reader.splitDoublePages -> canonical reader.dualPageSplit
            if db_for_migration.get_setting("reader.dualPageSplit").ok().flatten().is_none() {
                if let Some(old_val) = db_for_migration.get_setting("reader.splitDoublePages").ok().flatten() {
                    let _ = db_for_migration.set_setting("reader.dualPageSplit", &old_val);
                }
            }
            sync_for_setup.start_background();
            let db_bg = db_for_bg_maint.clone();
            let db_path_bg = db_path_for_bg_maint.clone();
            tauri::async_runtime::spawn_blocking(move || {
                let _ = db_bg.mark_interrupted_tg_jobs_queued();
                if let Ok(vac) = db_bg.maybe_vacuum_if_needed(&db_path_bg) {
                    if vac.get("vacuumed").and_then(|v| v.as_bool()) == Some(true) {
                        eprintln!("[NOX] Conditional VACUUM completed: {vac}");
                    }
                }
            });
            if let Some(l) = reader_http_listener_opt.take() {
                reader_http_for_setup.spawn_accept_loop(l);
            }
            let app_handle_wv = app.handle().clone();
            let dl_handle = app.handle().clone();
            let dl_mgr = downloads_for_setup.clone();
            let dr_wv = data_root_for_wv.clone();
            let b_wv = bridge_for_setup.clone();
            let slot_wv = wv_rpc_for_setup.clone();
            tauri::async_runtime::spawn(async move {
                dl_mgr.attach_app_handle(dl_handle).await;
                match webview_rpc::WebViewRpcServer::start(app_handle_wv, dr_wv).await {
                    Ok(srv) => {
                        b_wv.set_webview_rpc_config(srv.config());
                        b_wv.set_webview_rpc_server(srv.clone());
                        *slot_wv.lock().await = Some(srv);
                    }
                    Err(e) => eprintln!("[NOX] WebView RPC server disabled: {e}"),
                }
            });
            #[cfg(target_os = "windows")]
            if let Some(win) = app.get_webview_window("main") {
                if let Ok(hwnd) = win.hwnd() {
                    let dark: i32 = 1;
                    unsafe {
                        let _ = windows_sys::Win32::Graphics::Dwm::DwmSetWindowAttribute(
                            hwnd.0 as _,
                            20, // DWMWA_USE_IMMERSIVE_DARK_MODE
                            (&dark as *const i32) as *const _,
                            std::mem::size_of::<i32>() as u32,
                        );
                    }
                }
            }
            #[cfg(target_os = "linux")]
            if let Some(win) = tauri::Manager::get_webview_window(app, "main") {
                let _ = win.with_webview(|wv| {
                    use webkit2gtk::{HardwareAccelerationPolicy, SettingsExt, WebViewExt};
                    if let Some(settings) = WebViewExt::settings(&wv.inner()) {
                        settings.set_hardware_acceleration_policy(HardwareAccelerationPolicy::Always);
                    }
                });
            }
            // Clamp initial window size/position safely within primary monitor work area (fixes Win11 1280x800 taskbar clip!)
            // R10-18: Center & clamp AFTER show() so Arch/Openbox/Wayland WMs honor the final geometry instead of Y=342px offset.
            if let Some(win) = tauri::Manager::get_webview_window(app, "main") {
                let mut expected_px: Option<(u32, u32)> = None;
                if let Ok(Some(mon)) = win.current_monitor() {
                    let sf = mon.scale_factor();
                    let lw = (mon.size().width as f64 / sf).round();
                    let lh = (mon.size().height as f64 / sf).round();
                    let target_w = 1200.0_f64.min((lw - 24.0).max(860.0));
                    let target_h = 660.0_f64.min((lh - 72.0).max(520.0));
                    expected_px = Some((
                        (target_w * sf).round().max(1.0) as u32,
                        (target_h * sf).round().max(1.0) as u32,
                    ));
                    let _ = win.set_size(tauri::LogicalSize::new(target_w, target_h));
                }
                // R10-18: Compute centered physical coordinates from the known target size (not stale
                // pre-map GTK/X11 outer_size() ~40x30 which pinned top-left to (620, 345) under Openbox).
                let position_centered = |w: &tauri::WebviewWindow| {
                    if let Ok(Some(mon)) = w.current_monitor() {
                        let work = mon.work_area();
                        let (exp_w, exp_h) = expected_px.unwrap_or((1200, 660));
                        let sz = w.outer_size().ok();
                        let w_px = sz.map(|s| s.width).unwrap_or(0).max(exp_w);
                        let h_px = sz.map(|s| s.height).unwrap_or(0).max(exp_h);
                        let max_x = work.position.x + (work.size.width as i32 - w_px as i32).max(0);
                        let max_y = work.position.y + (work.size.height as i32 - h_px as i32).max(0);
                        let cx = work.position.x + ((work.size.width as i32 - w_px as i32) / 2).max(0);
                        let cy = work.position.y + ((work.size.height as i32 - h_px as i32) / 2).max(0);
                        let _ = w.set_position(tauri::PhysicalPosition::new(
                            cx.clamp(work.position.x, max_x),
                            cy.clamp(work.position.y, max_y),
                        ));
                    }
                };
                position_centered(&win);
                let _ = win.show();
                position_centered(&win);
                #[cfg(target_os = "linux")]
                if std::env::var("WAYLAND_DISPLAY").map(|v| v.is_empty()).unwrap_or(true) {
                    let app_recenter = app.handle().clone();
                    let win_recenter = win.clone();
                    std::thread::spawn(move || {
                        std::thread::sleep(std::time::Duration::from_millis(160));
                        let _ = app_recenter.run_on_main_thread(move || {
                            if let (Ok(Some(mon)), Ok(outer), Ok(inner)) = (
                                win_recenter.current_monitor(),
                                win_recenter.outer_size(),
                                win_recenter.inner_size(),
                            ) {
                                // Only adjust once WM has reparented the window with frame/titlebar extents.
                                let work = mon.work_area();
                                let w_px = outer.width.max(inner.width);
                                let h_px = outer.height.max(inner.height);
                                let max_x = work.position.x + (work.size.width as i32 - w_px as i32).max(0);
                                let max_y = work.position.y + (work.size.height as i32 - h_px as i32).max(0);
                                let cx = (work.position.x + ((work.size.width as i32 - w_px as i32) / 2).max(0))
                                    .clamp(work.position.x, max_x);
                                let cy = (work.position.y + ((work.size.height as i32 - h_px as i32) / 2).max(0))
                                    .clamp(work.position.y, max_y);
                                let cur = win_recenter.outer_position().ok();
                                let moved = cur
                                    .map(|p| (p.x - cx).abs() > 2 || (p.y - cy).abs() > 2)
                                    .unwrap_or(true);
                                if moved && (outer.height > inner.height || outer.width > inner.width) {
                                    let _ = win_recenter.set_position(tauri::PhysicalPosition::new(cx, cy));
                                }
                            }
                        });
                    });
                }
                let dr_win_ev = data_root_for_setup.clone();
                let app_for_close = app.handle().clone();
                win.on_window_event(move |ev| {
                    if matches!(ev, tauri::WindowEvent::CloseRequested { .. } | tauri::WindowEvent::Destroyed) {
                        startup_guard::log_step(&dr_win_ev, "main_window_event", &format!("{ev:?}"));
                        if matches!(ev, tauri::WindowEvent::CloseRequested { .. }) {
                            for (lbl, w) in tauri::Manager::webview_windows(&app_for_close) {
                                if lbl != "main" {
                                    let _ = w.destroy();
                                }
                            }
                        }
                    }
                });
                let _ = win.set_focus();
            }
            startup_guard::log_step(&data_root_for_setup, "window_ready", "ok");
            startup_guard::mark_startup_ready(&data_root_for_setup);
            let _ = app;
            Ok(())
        })
        .register_uri_scheme_protocol("noxvideo", move |_ctx, _req| {
            let (w, h, rgba) = mpv_for_proto.snapshot_frame();
            if w == 0 || h == 0 || rgba.is_empty() {
                return tauri::http::Response::builder()
                    .status(204)
                    .header("Access-Control-Allow-Origin", "*")
                    .body(Vec::new())
                    .unwrap();
            }
            tauri::http::Response::builder()
                .status(200)
                .header("Content-Type", "application/octet-stream")
                .header("Access-Control-Allow-Origin", "*")
                .header("X-Width", w.to_string())
                .header("X-Height", h.to_string())
                .header("Cache-Control", "no-store")
                .body(rgba)
                .unwrap()
        })
        .register_uri_scheme_protocol("noxcover", move |_ctx, req| {
            let key = extract_proto_key(req.uri());
            if let Some(blob) = cache_for_covers.get_sync("covers", &key) {
                return tauri::http::Response::builder()
                    .status(200)
                    .header("Content-Type", blob.mime)
                    .header("Cache-Control", "public, max-age=31536000, immutable")
                    .header("Access-Control-Allow-Origin", "*")
                    .body(blob.bytes)
                    .unwrap();
            }
            tauri::http::Response::builder()
                .status(404)
                .header("Access-Control-Allow-Origin", "*")
                .body(Vec::new())
                .unwrap()
        })
        .register_uri_scheme_protocol("noxthumb", move |_ctx, req| {
            let key = extract_proto_key(req.uri());
            if let Some(blob) = cache_for_thumbs.get_or_make_thumb_sync(&key) {
                return tauri::http::Response::builder()
                    .status(200)
                    .header("Content-Type", blob.mime)
                    .header("Cache-Control", "public, max-age=31536000, immutable")
                    .header("Access-Control-Allow-Origin", "*")
                    .body(blob.bytes)
                    .unwrap();
            }
            tauri::http::Response::builder()
                .status(404)
                .header("Access-Control-Allow-Origin", "*")
                .body(Vec::new())
                .unwrap()
        })
        .register_uri_scheme_protocol("noxpage", move |_ctx, req| {
            let key = extract_proto_key(req.uri());
            if let Some(blob) = cache_for_pages.get_sync("pages", &key) {
                return tauri::http::Response::builder()
                    .status(200)
                    .header("Content-Type", blob.mime)
                    .header("Cache-Control", "public, max-age=31536000, immutable")
                    .header("Access-Control-Allow-Origin", "*")
                    .body(blob.bytes)
                    .unwrap();
            }
            tauri::http::Response::builder()
                .status(404)
                .header("Access-Control-Allow-Origin", "*")
                .body(Vec::new())
                .unwrap()
        })
        .manage(AppState {
            db,
            cache,
            bridge,
            reader_http,
            sync,
            mpv,
            ocr,
            tr_queue,
            tdlib,
            tg_cloud_rt,
            torrent,
            downloads,
            http_client,
            component_cancels,
            in_flight_downloads,
            bridge_only_cover_sources,
            meta_in_flight,
            pkg_locks: Arc::new(tokio::sync::Mutex::new(std::collections::HashMap::new())),
            update_cancel,
            ext_batch_cancel,
            discord_oauth_cancel: discord_oauth_cancel_flag,
            discord_ipc,
            pending_open_files,
            data_root,
            _instance_guard: instance_guard,
        })
        .invoke_handler(tauri::generate_handler![
            add_or_fetch_repo,
            list_extension_repos,
            remove_extension_repo,
            toggle_extension_repo,
            edit_extension_repo,
            refresh_extension_repo,
            import_extension_repos,
            get_cached_repo_catalogs,
            fetch_extension_icon,
            get_installed_extension_icon,
            list_installed_extensions,
            install_extension,
            import_local_extension,
            remove_extension,
            check_extension_updates,
            update_extension,
            update_all_extensions,
            cancel_extension_batch,
            update_selected_extensions,
            list_tracker_accounts,
            save_tracker_account,
            disconnect_tracker_account,
            list_work_trackers,
            upsert_work_tracker,
            remove_work_tracker,
            tracker_list_catalog,
            tracker_start_oauth,
            tracker_complete_token,
            tracker_login_credentials,
            tracker_anilist_search,
            tracker_anilist_update,
            tracker_start_webview_oauth,
            tracker_start_webview_session_login,
            tracker_verify_account,
            tracker_refresh_token,
            tracker_pull_entry,
            tracker_has_public_client_id,
            tracker_save_client_id,
            tracker_device_start,
            tracker_device_poll,
            tracker_search_media,
            tracker_push_progress,
            search_manga,
            get_manga_details,
            get_chapter_list,
            get_page_list,
            fetch_page_image,
            resolve_page_url,
            get_reader_http_base,
            resolve_page_http,
            open_offline_chapter_refs,
            trim_reader_ram_cache,
            fetch_cover_image,
            resolve_cover_url,
            get_source_preferences,
            set_source_preference,
            reset_source_preferences,
            open_source_webview,
            source_webview_action,
            sync_webview_cookies,
            check_source_session,
            schicksal_auth_status,
            schicksal_login_credentials,
            schicksal_recover_password,
            schicksal_device_auth_start,
            schicksal_device_auth_poll,
            schicksal_device_auth_cancel,
            schicksal_logout,
            clear_source_cookies,
            get_bridge_status,
            get_bridge_diagnostics,
            get_keiyoushi_status,
            test_sandbox_sentinel,
            list_library,
            upsert_library_item,
            edit_library_item_metadata,
            set_library_custom_cover,
            set_library_custom_cover_data_url,
            reset_library_custom_cover,
            upgrade_work_cover_if_better,
            get_cover_info,
            remove_library_item,
            find_library_duplicates,
            migrate_library_work,
            record_reading_history,
            list_reading_history,
            list_reading_history_paged,
            delete_history_item,
            delete_history_item_all,
            list_library_updates,
            upsert_library_updates,
            set_updates_read,
            set_updates_bookmarked,
            clear_library_updates,
            rename_library_category,
            delete_library_category,
            clear_history,
            get_chapter_progress,
            upsert_chapter_progress,
            set_chapter_read_state,
            batch_set_chapters_read,
            get_work_detail_state_bundle,
            set_work_notes,
            set_work_detail_prefs,
            set_work_fetch_interval,
            save_work_cover_to_file,
            list_chapter_progress,
            cache_get_stats,
            cache_clear,
            metadata_cache_get,
            metadata_cache_set,
            list_external_repos,
            add_external_repo,
            toggle_external_repo,
            remove_external_repo,
            list_external_repo_plugins,
            install_external_plugin,
            list_installed_external_plugins,
            toggle_external_plugin,
            uninstall_external_plugin,
            check_external_plugin_updates,
            validate_nuvio_script,
            run_nuvio_js,
            nuvio_execute_plugin,
            nuvio_catalog,
            nuvio_search,
            nuvio_meta,
            nuvio_aggregate_streams,
            stremio_manifest,
            stremio_catalog,
            stremio_meta,
            stremio_streams,
            stremio_subtitles,
            stremio_aggregate_streams,
            stremio_aggregate_subtitles,
            inspect_cs3_file,
            cs3_load_plugin,
            cs3_provider_info,
            cs3_home,
            cs3_search,
            cs3_load_details,
            cs3_extract_links,
            torrent_get_policy,
            torrent_set_policy,
            torrent_start_stream,
            torrent_list_files,
            torrent_stop_stream,
            torrent_stop_all,
            torrent_list_sessions,
            torrent_cleanup_cache,
            debrid_list_providers,
            debrid_save_key,
            debrid_delete_key,
            debrid_check_account,
            debrid_check_cached,
            debrid_resolve_magnet,
            mpv_set_render_size,
            mpv_prewarm,
            scan_local_folder,
            list_local_archive,
            sanitize_novel_markup,
            get_player_capabilities,
            play_with_mpv,
            mpv_get_status,
            mpv_load,
            mpv_command_action,
            mpv_get_frame,
            mpv_apply_prefs,
            mpv_diagnostics,
            export_sanitized_diagnostics,
            components_list,
            list_optional_components,
            components_cancel,
            components_set_declined,
            components_install_or_resume,
            components_repair,
            components_remove,
            optimize_memory_now,
            get_library_stats,
            export_full_backup,
            import_full_backup,
            preview_backup_import,
            export_encrypted_cred_bundle,
            import_encrypted_cred_bundle,
            download_and_apply_update,
            cancel_update_download,
            relaunch_after_update,
            detect_language_smart,
            list_ai_providers,
            save_api_secret,
            has_api_secret,
            discord_update_presence,
            discord_ipc_status,
            discord_clear_presence,
            discord_oauth_status,
            discord_oauth_start,
            discord_oauth_cancel,
            discord_oauth_disconnect,
            telegram_status,
            telegram_start_session,
            telegram_send,
            telegram_poll,
            telegram_plan_upload,
            telegram_cloud_account_limits,
            telegram_cloud_list_items,
            telegram_cloud_list_queue,
            telegram_cloud_cancel_job,
            telegram_cloud_delete_item,
            telegram_cloud_enqueue_upload,
            telegram_cloud_restore_item,
            telegram_cloud_retry_job,
            telegram_cloud_sync_index,
            telegram_cloud_export_index,
            ocr_probe,
            ocr_recognize_page,
            ocr_translate_batch,
            ocr_render_page,
            ocr_export_cbz,
            ocr_export_cbz_managed,
            list_work_translated_chapters,
            delete_translations_batch,
            translation_queue_enqueue,
            translation_queue_list,
            translation_queue_set_state,
            translation_queue_mark_page,
            translation_stage_write_page,
            translation_stage_read_page,
            translation_stage_clear,
            translation_queue_pause_all,
            translation_queue_resume_all,
            translation_queue_retry_failed,
            translation_queue_cancel_all,
            translation_queue_clear_completed,
            translation_queue_move,
            translation_queue_move_top,
            translation_history_list,
            translation_history_remove,
            translation_history_clear,
            scan_verified_translations,
            get_translation_storage_breakdown,
            cleanup_translation_storage,
            translation_set_active_media,
            translation_queue_safe_concurrency,
            ocr_detect_language,
            verify_backup_file,
            nox_sync_overview,
            nox_sync_renew_code,
            nox_sync_scan_lan,
            nox_sync_revoke_peer,
            nox_sync_pair_peer,
            nox_sync_submit_first_choice,
            nox_sync_list_snapshots,
            nox_sync_restore_snapshot,
            nox_sync_preview_diff,
            nox_sync_rollback_pre_sync,
            nox_sync_execute_sync,
            check_for_updates,
            check_official_updates,
            get_all_app_settings,
            get_app_setting,
            set_app_setting,
            reset_app_settings_to_defaults,
            detect_page_crop_margins,
            tts_get_status,
            tts_list_voices,
            tts_synthesize_wav,
            extract_cover_palette,
            smart_cache_status,
            smart_cache_configure,
            player_set_always_on_top,
            bootstrap_app_state,
            cancel_bridge_request,
            storage_get_status,
            storage_pick_folder,
            storage_complete_onboarding,
            storage_change_directory,
            storage_set_cbz_mode,
            storage_restore_defaults,
            storage_open_folder,
            storage_index_downloads,
            storage_recover_migration,
            storage_preview_migration,
            storage_set_unified_dir,
            list_work_downloaded_chapters,
            delete_chapter_downloads_batch,
            resolve_offline_media,
            download_enqueue,
            download_enqueue_batch,
            download_pause,
            download_resume,
            download_pause_all,
            download_resume_all,
            download_cancel,
            download_cancel_all,
            download_reorder,
            download_retry,
            download_clear_done,
            download_remove_task,
            download_queue_snapshot,
            download_chapter_offline,
            download_chapters_bulk,
            read_offline_chapter,
            read_offline_novel_text,
            inspect_local_ebook,
            read_ebook_chapter,
            search_ebook_chapters,
            import_local_book,
            take_pending_open_files,
            get_app_info,
            open_external_url,
            showcase_get_snapshot,
            showcase_save_profile,
            showcase_reset_profile,
            showcase_record_event,
            showcase_record_metric,
            save_local_perf_diagnostic,
            pick_image_as_data_url,
            resolve_local_image_http,
            load_local_image_data_url,
            remove_local_image,
            anime_popular,
            anime_search,
            anime_latest,
            anime_details,
            anime_episodes,
            anime_videos,
            manga_popular,
            manga_latest,
            get_source_filters,
            novel_popular,
            novel_latest,
            novel_filters,
            novel_search,
            novel_details,
            novel_chapter_content,
            read_cached_novel_document_bytes,
            sync_library_work_chapters,
            get_saved_searches,
            set_saved_searches,
        ])
        .build(tauri::generate_context!()) {
            Ok(a) => a,
            Err(e) => {
                let msg = format!("Erro ao construir aplicação Tauri: {e}");
                startup_guard::log_step(&data_root_for_exit_log, "tauri_build", &msg);
                startup_guard::show_fatal_dialog("Project Nox — Erro de inicialização", &msg);
                return;
            }
        };
    app.run(move |_app_handle, event| {
            if matches!(event, RunEvent::Exit | RunEvent::ExitRequested { .. }) {
                startup_guard::log_step(&data_root_for_exit_log, "run_event", &format!("{event:?}"));
                let b = bridge_for_exit.clone();
                let m = mpv_for_exit.clone();
                let tor = torrent_for_exit.clone();
                let sy = sync_for_exit.clone();
                let wv = wv_rpc_for_exit.clone();
                let di = discord_ipc_for_exit.clone();
                tauri::async_runtime::block_on(async move {
                    di.clear_and_disconnect();
                    sy.stop_background();
                    m.shutdown();
                    tor.stop_all().await;
                    b.shutdown_all().await;
                    if let Some(srv) = wv.lock().await.take() {
                        srv.shutdown().await;
                    }
                });
            }
        });
}

#[cfg(test)]
mod download_tests {
    use super::*;
    use std::sync::atomic::AtomicUsize;

    #[test]
    fn transient_error_classification_respects_permanent_vs_retryable() {
        assert!(!is_transient_download_error("HTTP 400 Bad Request"));
        assert!(!is_transient_download_error("HTTP 401 Unauthorized"));
        assert!(!is_transient_download_error("HTTP 403 Forbidden"));
        assert!(!is_transient_download_error("HTTP error 404"));
        assert!(!is_transient_download_error("HTTP 410 Gone"));
        assert!(!is_transient_download_error("AUTH_REQUIRED: login necessário"));
        assert!(!is_transient_download_error("Nenhuma página retornada pela fonte."));
        assert!(!is_transient_download_error("Imagem inválida p2"));
        assert!(!is_transient_download_error("Sem permissão de escrita"));
        assert!(!is_transient_download_error("Sem espaço em disco"));
        assert!(!is_transient_download_error("Download já está em andamento para este capítulo."));

        assert!(is_transient_download_error("HTTP 408 Request Timeout"));
        assert!(is_transient_download_error("HTTP 425 Too Early"));
        assert!(is_transient_download_error("HTTP 429 Too Many Requests"));
        assert!(is_transient_download_error("HTTP 500 Internal Server Error"));
        assert!(is_transient_download_error("HTTP 502 Bad Gateway"));
        assert!(is_transient_download_error("HTTP 503 Service Unavailable"));
        assert!(is_transient_download_error("HTTP 504 Gateway Timeout"));
        assert!(is_transient_download_error("operation timed out"));
        assert!(is_transient_download_error("Connection reset by peer"));
        assert!(is_transient_download_error("broken pipe"));
        assert!(is_transient_download_error("unexpected eof"));
        assert!(is_transient_download_error("temporarily unavailable"));
        assert!(is_transient_download_error("failed dns lookup"));
        assert!(is_transient_download_error("please try again"));
        assert!(is_transient_download_error(
            "Attempt to invoke virtual method 'java.lang.Class java.lang.Object.getClass()' on a null object reference"
        ));
    }

    #[tokio::test]
    async fn run_with_transient_retry_recovers_and_stops_on_permanent() {
        let hits = Arc::new(AtomicUsize::new(0));
        let hits_c = hits.clone();
        let (val, retries) = run_with_transient_retry(3, &[0, 0, 0], move || {
            let h = hits_c.clone();
            async move {
                let n = h.fetch_add(1, Ordering::SeqCst);
                if n == 0 {
                    Err("Attempt to invoke virtual method 'java.lang.Class java.lang.Object.getClass()' on a null object reference".into())
                } else {
                    Ok("ok")
                }
            }
        })
        .await
        .expect("should recover on second attempt");
        assert_eq!(val, "ok");
        assert_eq!(retries, 1);
        assert_eq!(hits.load(Ordering::SeqCst), 2);

        let perm_hits = Arc::new(AtomicUsize::new(0));
        let perm_c = perm_hits.clone();
        let err = run_with_transient_retry(3, &[0, 0, 0], move || {
            let h = perm_c.clone();
            async move {
                h.fetch_add(1, Ordering::SeqCst);
                Err::<&str, String>("HTTP 404 Not Found".into())
            }
        })
        .await
        .unwrap_err();
        assert!(err.contains("404"));
        assert_eq!(perm_hits.load(Ordering::SeqCst), 1, "must not retry permanent 404");

        let perm403_hits = Arc::new(AtomicUsize::new(0));
        let perm403_c = perm403_hits.clone();
        let err403 = run_with_transient_retry(3, &[0, 0, 0], move || {
            let h = perm403_c.clone();
            async move {
                h.fetch_add(1, Ordering::SeqCst);
                Err::<&str, String>("HTTP 403 Forbidden".into())
            }
        })
        .await
        .unwrap_err();
        assert!(err403.contains("403"));
        assert_eq!(perm403_hits.load(Ordering::SeqCst), 1, "must not retry permanent 403");
    }

    #[test]
    fn ocr_image_resolver_supports_noxpage_noxcover_data_url_and_translations_cache() {
        use base64::Engine;
        let tmp = tempfile::TempDir::new().unwrap();
        let cache = GlobalCacheManager::new(tmp.path());
        let page_bytes = b"\x89PNG\r\n\x1a\nfake-page-bytes";
        let cover_bytes = b"\x89PNG\r\n\x1a\nfake-cover-bytes";
        let p_key = GlobalCacheManager::hash_key("page", "src:1:p0");
        let c_key = GlobalCacheManager::hash_key("cover", "src:1:c0");
        cache.put_sync("pages", &p_key, "image/png", page_bytes).unwrap();
        cache.put_sync("covers", &c_key, "image/png", cover_bytes).unwrap();

        assert_eq!(
            resolve_ocr_image_bytes(&cache, &format!("noxpage://localhost/{p_key}")).unwrap(),
            page_bytes
        );
        assert_eq!(
            resolve_ocr_image_bytes(&cache, &format!("http://noxpage.localhost/{p_key}")).unwrap(),
            page_bytes
        );
        assert_eq!(
            resolve_ocr_image_bytes(&cache, &format!("noxcover://localhost/{c_key}")).unwrap(),
            cover_bytes
        );
        let data_url = format!(
            "data:image/png;base64,{}",
            base64::engine::general_purpose::STANDARD.encode(page_bytes)
        );
        assert_eq!(resolve_ocr_image_bytes(&cache, &data_url).unwrap(), page_bytes);
        let raw_b64 = base64::engine::general_purpose::STANDARD.encode(cover_bytes);
        assert_eq!(resolve_ocr_image_bytes(&cache, &raw_b64).unwrap(), cover_bytes);

        let tr_key = GlobalCacheManager::hash_key("ocr_rec", "sample:false");
        cache.put_sync("translations", &tr_key, "application/json", b"[]").unwrap();
        assert_eq!(cache.stats(0).translations_count, 1);
        assert!(cache.get_sync("translations", &tr_key).is_some());
        assert!(cache.clear_category("translations") > 0);
        assert_eq!(cache.stats(0).translations_count, 0);
        assert_eq!(cache.stats(0).pages_count, 1, "clearing translations must preserve pages");
    }

    #[test]
    fn adendo08_batch_delete_translations_preserves_all_originals_and_unselected() {
        use sha2::{Digest, Sha256};
        let tmp = tempfile::TempDir::new().unwrap();
        let orig_dir = tmp.path().join("manga").join("TestSource").join("MyManga");
        let tr_dir = tmp.path().join("translations");
        std::fs::create_dir_all(&orig_dir).unwrap();
        std::fs::create_dir_all(&tr_dir).unwrap();

        let mut orig_hashes = std::collections::HashMap::new();
        for i in 1..=10 {
            let orig_path = orig_dir.join(format!("MyManga_cap_{i:02}.cbz"));
            let payload = format!("ORIGINAL-CHAPTER-{i:02}-CONTENT-BYTES").into_bytes();
            std::fs::write(&orig_path, &payload).unwrap();
            orig_hashes.insert(orig_path, hex::encode(Sha256::digest(&payload)));

            let tr_path = tr_dir.join(format!("mymanga_cap_{i:02}_traduzido.cbz"));
            std::fs::write(&tr_path, format!("TRANSLATED-{i:02}").as_bytes()).unwrap();
        }

        let all_chs: Vec<String> = (1..=10).map(|i| format!("cap_{i:02}")).collect();
        let before = list_translated_chapters_in_dir(&tr_dir, "MyManga", &all_chs);
        assert_eq!(before.len(), 10);

        let to_del = vec!["cap_01".to_string(), "cap_02".to_string(), "cap_03".to_string()];
        let res = delete_translations_in_dir(&tr_dir, "MyManga", &to_del);
        assert_eq!(res["deletedCount"], 3);
        assert!(res["freedBytes"].as_u64().unwrap() > 0);
        assert_eq!(res["failedItems"].as_array().unwrap().len(), 0);

        let after = list_translated_chapters_in_dir(&tr_dir, "MyManga", &all_chs);
        assert_eq!(after.len(), 7, "7 unselected translations must remain intact");

        // Spaces in work title and chapter names must match sanitized tokens too
        let sp_path = tr_dir.join("QA_Independence_Test_Cap 1_traduzido.cbz");
        std::fs::write(&sp_path, b"TRANSLATED-SPACED-CAP-1").unwrap();
        let sp_before = list_translated_chapters_in_dir(&tr_dir, "QA_Independence_Test", &["Cap 1".to_string()]);
        assert_eq!(sp_before.len(), 1, "spaced chapter name must match translated CBZ");
        let sp_del = delete_translations_in_dir(&tr_dir, "QA_Independence_Test", &["Cap 1".to_string()]);
        assert_eq!(sp_del["deletedCount"], 1);
        let sp_after = list_translated_chapters_in_dir(&tr_dir, "QA_Independence_Test", &["Cap 1".to_string()]);
        assert!(sp_after.is_empty());

        for (p, expected_sha) in &orig_hashes {
            let actual = hex::encode(Sha256::digest(std::fs::read(p).unwrap()));
            assert_eq!(&actual, expected_sha, "original chapter {} must be byte-identical", p.display());
        }
    }

    #[test]
    fn detects_novel_js_extension_entries_without_affecting_apks() {
        let mk = |pkg: &str, url: &str, mt: &str| RepoExtension {
            name: "Test".into(),
            pkg_name: pkg.into(),
            apk_url: url.into(),
            icon_url: String::new(),
            version_name: "1.0.0".into(),
            version_code: 1,
            lang: "pt-BR".into(),
            is_nsfw: false,
            is_private: false,
            repo_url: String::new(),
            repo_name: String::new(),
            media_type: mt.into(),
            sources: vec![],
        };
        assert!(is_novel_js_extension(&mk("lnreader.centralnovel", "https://example.com/a.js", "novel")));
        assert!(validate_novel_js_bytes(b"module.exports = { id: 'x', popularNovels: async function(){ return []; } };").is_ok());
        assert!(validate_novel_js_bytes(b"<!doctype html><html><body>blocked</body></html>").is_err());
        assert!(validate_novel_js_bytes(b"too short").is_err());
        assert!(is_novel_js_extension(&mk("custom.novel", "https://example.com/plugin.JS", "manga")));
        assert!(is_novel_js_extension(&mk("lnreader.illusia", "https://example.com/bundle", "manga")));
        assert!(!is_novel_js_extension(&mk("eu.kanade.tachiyomi.extension.pt.mangadex", "https://example.com/m.apk", "manga")));
        assert!(!is_novel_js_extension(&mk("eu.kanade.tachiyomi.animeextension.pt.animesfhd", "https://example.com/a.apk", "anime")));
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{ImageFormat, Rgb, RgbImage};
    use std::io::Cursor;

    fn make_test_png(width: u32, height: u32, rgb: [u8; 3]) -> Vec<u8> {
        let img = RgbImage::from_fn(width, height, |_, _| Rgb(rgb));
        let mut buf = Cursor::new(Vec::new());
        img.write_to(&mut buf, ImageFormat::Png).unwrap();
        buf.into_inner()
    }

    #[test]
    fn unwrap_disguised_segment_strips_fake_image_headers_and_preserves_non_ts_buffers() {
        let mut ts = vec![0x11u8; 188 * 3];
        ts[0] = 0x47;
        ts[188] = 0x47;
        ts[376] = 0x47;
        ts[1] = 0x22;

        // PNG falso antes de pacotes MPEG-TS (0x47 a cada 188 bytes).
        // O byte 'G' do cabeçalho PNG também é 0x47, mas os offsets +188/+376 caem em 0x11.
        let mut disguised_png = vec![0x00u8; 64];
        disguised_png[..8].copy_from_slice(b"\x89PNG\r\n\x1a\n");
        disguised_png.extend_from_slice(&ts);
        assert_eq!(unwrap_disguised_segment(&disguised_png), &ts[..]);

        // JPEG falso antes de MPEG-TS também deve ser desembrulhado.
        let mut disguised_jpg = vec![0x00u8; 40];
        disguised_jpg[..3].copy_from_slice(&[0xFF, 0xD8, 0xFF]);
        disguised_jpg.extend_from_slice(&ts);
        assert_eq!(unwrap_disguised_segment(&disguised_jpg), &ts[..]);

        // PNG falso sem assinatura MPEG-TS preserva o buffer integral.
        let mut png_without_ts = vec![0x00u8; 64];
        png_without_ts[..8].copy_from_slice(b"\x89PNG\r\n\x1a\n");
        png_without_ts.resize(64 + 188 * 3, 0x55u8);
        assert_eq!(unwrap_disguised_segment(&png_without_ts), &png_without_ts[..]);

        // Buffer sem cabeçalho de imagem disfarçada não sofre corte mesmo com bytes 0x47.
        let mut plain_buffer = vec![0x00u8; 64];
        plain_buffer.extend_from_slice(&ts);
        assert_eq!(unwrap_disguised_segment(&plain_buffer), &plain_buffer[..]);

        // Buffer menor que 3 pacotes TS retorna intacto.
        let mut short_png = vec![0x00u8; 188 * 3 - 1];
        short_png[..8].copy_from_slice(b"\x89PNG\r\n\x1a\n");
        assert_eq!(unwrap_disguised_segment(&short_png), &short_png[..]);
    }

    #[test]
    fn extract_cover_hash_parses_known_schemes_and_rejects_invalid_inputs() {
        let hash = "0123456789abcdef0123456789ABCDEF";
        assert_eq!(extract_cover_hash(&format!("noxcover://localhost/{hash}")), Some(hash));
        assert_eq!(extract_cover_hash(&format!("noxthumb://localhost/{hash}")), Some(hash));
        assert_eq!(extract_cover_hash(&format!("http://noxcover.localhost/{hash}")), Some(hash));
        assert_eq!(extract_cover_hash(&format!("http://noxthumb.localhost/{hash}")), Some(hash));
        assert_eq!(extract_cover_hash(&format!("  noxcover://{hash}/extra  ")), Some(hash));
        assert_eq!(extract_cover_hash(&format!("noxthumb://{hash}")), Some(hash));
        assert_eq!(extract_cover_hash(&format!("noxcover://localhost/{hash}?v=98765")), Some(hash));
        assert_eq!(extract_cover_hash(&format!("http://noxcover.localhost/{hash}?v=42#top")), Some(hash));

        assert_eq!(extract_cover_hash("noxcover://localhost/"), None);
        assert_eq!(extract_cover_hash("noxcover://not-hex"), None);
        assert_eq!(extract_cover_hash("https://example.com/cover.jpg"), None);
        assert_eq!(extract_cover_hash("data:image/png;base64,AAAA"), None);
        assert_eq!(extract_cover_hash(""), None);
    }

    #[test]
    fn validate_cover_bytes_rejects_html_and_corrupt_and_accepts_png() {
        assert!(validate_cover_bytes(b"<!doctype html><html><body>blocked</body></html>").is_err());
        assert!(validate_cover_bytes(b"tiny").is_err());
        assert!(validate_cover_bytes(&vec![0xFFu8; 64]).is_err());
        let valid_png = make_test_png(100, 150, [147, 51, 234]);
        assert_eq!(validate_cover_bytes(&valid_png).unwrap(), "image/png");
    }

    #[test]
    fn put_cover_if_higher_res_blocks_downgrade_and_accepts_upgrade() {
        let tmp = tempfile::TempDir::new().unwrap();
        let cache = GlobalCacheManager::new(tmp.path());
        let key = GlobalCacheManager::hash_key("cover", "progressive-upgrade-test");

        let png_200x300 = make_test_png(200, 300, [147, 51, 234]);
        let png_100x150 = make_test_png(100, 150, [251, 191, 36]);
        let png_200x300_alt = make_test_png(200, 300, [20, 20, 28]);
        let png_400x600 = make_test_png(400, 600, [120, 80, 220]);

        assert!(cache.put_cover_if_higher_res(&key, "image/png", &png_200x300).unwrap());
        assert_eq!(cache.cover_dimensions(&key), Some((200, 300)));
        assert_eq!(cache.get_sync("covers", &key).unwrap().bytes, png_200x300);

        // Downgrade e mesma resolução devem ser rejeitados preservando a capa original 200x300.
        assert!(!cache.put_cover_if_higher_res(&key, "image/png", &png_100x150).unwrap());
        assert!(!cache.put_cover_if_higher_res(&key, "image/png", &png_200x300_alt).unwrap());
        assert_eq!(cache.cover_dimensions(&key), Some((200, 300)));
        assert_eq!(cache.get_sync("covers", &key).unwrap().bytes, png_200x300);

        // Upgrade para 400x600 deve substituir a capa e atualizar as dimensões.
        assert!(cache.put_cover_if_higher_res(&key, "image/png", &png_400x600).unwrap());
        assert_eq!(cache.cover_dimensions(&key), Some((400, 600)));
        assert_eq!(cache.get_sync("covers", &key).unwrap().bytes, png_400x600);
    }

    #[test]
    fn translation_stage_write_read_clear_and_rejects_traversal() {
        let tmp = tempfile::TempDir::new().unwrap();
        let data_root = tmp.path();
        assert!(stage_page_path(data_root, "../escape", 0).is_err());
        assert!(stage_page_path(data_root, "ok/bad", 0).is_err());
        assert!(stage_page_path(data_root, "job_1", -1).is_err());
        let p = stage_page_path(data_root, "job-r15_01", 2).unwrap();
        std::fs::create_dir_all(p.parent().unwrap()).unwrap();
        let payload = serde_json::json!({"ext":"png","dataBase64":"iVBORw0KGgo="}).to_string();
        std::fs::write(&p, payload.as_bytes()).unwrap();
        assert!(p.is_file());
        let parsed: serde_json::Value = serde_json::from_str(&std::fs::read_to_string(&p).unwrap()).unwrap();
        assert_eq!(parsed["ext"], "png");
        assert_eq!(parsed["dataBase64"], "iVBORw0KGgo=");
        let dir = data_root.join("translation_staging").join("job-r15_01");
        std::fs::remove_dir_all(&dir).unwrap();
        assert!(!p.exists());
    }

    #[test]
    fn sanitize_novel_plugin_url_blocks_catalog_indexes() {
        assert_eq!(
            sanitize_novel_plugin_url("https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/repo/index.pb"),
            ""
        );
        assert_eq!(
            sanitize_novel_plugin_url("https://example.org/repo/index.pb.gz?v=1#top"),
            ""
        );
        assert_eq!(
            sanitize_novel_plugin_url("https://example.org/plugins.min.json?rev=2"),
            ""
        );
        assert_eq!(
            sanitize_novel_plugin_url("https://example.org/plugins/pt-br/novelmania.js?v=2"),
            "https://example.org/plugins/pt-br/novelmania.js?v=2"
        );
    }

    #[test]
    fn stage_novel_js_for_worker_copies_into_rhino_sandbox_dir() {
        let tmp = tempfile::TempDir::new().unwrap();
        let outside_tmp = tempfile::TempDir::new().unwrap();
        let ext_dir = tmp.path().join("extensions").join("test");
        std::fs::create_dir_all(&ext_dir).unwrap();
        let src = ext_dir.join("CentralNovel[lightnovelwp].js");
        let body = b"exports.default = { id: 'centralnovel', name: 'Central Novel' };";
        std::fs::write(&src, body).unwrap();
        let bridge = BridgeManager::new(tmp.path().to_path_buf(), None);
        let staged = stage_novel_js_for_worker(&bridge, &src.to_string_lossy());
        assert!(staged.ends_with(".js"), "expected .js path, got {staged}");
        assert!(staged.contains("CentralNovel_lightnovelwp_"), "expected sanitized stem, got {staged}");
        #[cfg(target_os = "linux")]
        assert!(staged.starts_with("/ext/"), "expected /ext/ path inside bwrap, got {staged}");
        let rhino_dir = bridge.ext_jars_dir(&BridgeManager::origin_hash("__novel_rhino__"));
        let filename = staged.rsplit('/').next().unwrap();
        let host_staged = rhino_dir.join(filename);
        assert!(host_staged.is_file(), "staged file missing on host: {}", host_staged.display());
        assert_eq!(std::fs::read(&host_staged).unwrap(), body);

        // Updating plugin content replaces staged hash and prunes stale file
        let body2 = b"exports.default = { id: 'centralnovel', name: 'Central Novel v2' };";
        std::fs::write(&src, body2).unwrap();
        let staged2 = stage_novel_js_for_worker(&bridge, &src.to_string_lossy());
        assert_ne!(staged, staged2, "updated content must produce a new staged hash");
        assert!(!host_staged.exists(), "stale staged file should be pruned");
        let filename2 = staged2.rsplit('/').next().unwrap();
        assert_eq!(std::fs::read(rhino_dir.join(filename2)).unwrap(), body2);

        // Rejects JS outside data_root and non-.js files inside data_root
        let outside_js = outside_tmp.path().join("evil.js");
        std::fs::write(&outside_js, b"exports.default = {};").unwrap();
        assert_eq!(stage_novel_js_for_worker(&bridge, &outside_js.to_string_lossy()), "");

        let non_js = ext_dir.join("secret.txt");
        std::fs::write(&non_js, b"not js").unwrap();
        assert_eq!(stage_novel_js_for_worker(&bridge, &non_js.to_string_lossy()), "");

        assert_eq!(stage_novel_js_for_worker(&bridge, ""), "");
        assert_eq!(stage_novel_js_for_worker(&bridge, "/nonexistent/plugin.js"), "");
    }

    #[test]
    fn r281_is_stale_staged_novel_js_matches_only_exact_hex_hash() {
        assert!(is_stale_staged_novel_js(
            "novel_0123456789abcdef.js",
            "novel",
            "novel_fedcba9876543210.js"
        ));
        assert!(!is_stale_staged_novel_js(
            "novel_br_0123456789abcdef.js",
            "novel",
            "novel_fedcba9876543210.js"
        ));
        assert!(!is_stale_staged_novel_js(
            "novel_0123456789abcdef.staging.1.js",
            "novel",
            "novel_fedcba9876543210.js"
        ));
        assert!(!is_stale_staged_novel_js(
            "novel_current1234567.js",
            "novel",
            "novel_current1234567.js"
        ));
    }

    #[test]
    fn r281_read_validated_pdf_bytes_enforces_roots_and_magic() {
        let data_tmp = tempfile::TempDir::new().unwrap();
        let base_tmp = tempfile::TempDir::new().unwrap();
        let outside_tmp = tempfile::TempDir::new().unwrap();

        let cache_dir = data_tmp.path().join("cache").join("novel_documents").join("abc");
        let local_dir = base_tmp.path().join("localnovel");
        std::fs::create_dir_all(&cache_dir).unwrap();
        std::fs::create_dir_all(&local_dir).unwrap();

        let pdf_bytes = b"%PDF-1.4\n1 0 obj<<>>endobj\n%%EOF\n";
        let cached_pdf = cache_dir.join("cached.pdf");
        let local_pdf = local_dir.join("local.pdf");
        let fake_pdf = cache_dir.join("fake.pdf");
        let outside_pdf = outside_tmp.path().join("evil.pdf");

        std::fs::write(&cached_pdf, pdf_bytes).unwrap();
        std::fs::write(&local_pdf, pdf_bytes).unwrap();
        std::fs::write(&fake_pdf, b"<html>not a pdf</html>").unwrap();
        std::fs::write(&outside_pdf, pdf_bytes).unwrap();

        // Allowed roots + valid magic
        assert_eq!(
            read_validated_pdf_bytes(data_tmp.path(), base_tmp.path(), &cached_pdf.to_string_lossy()).unwrap(),
            pdf_bytes
        );
        assert_eq!(
            read_validated_pdf_bytes(data_tmp.path(), base_tmp.path(), &local_pdf.to_string_lossy()).unwrap(),
            pdf_bytes
        );
        // Rejects non-PDF content
        assert!(
            read_validated_pdf_bytes(data_tmp.path(), base_tmp.path(), &fake_pdf.to_string_lossy()).is_err()
        );
        // Rejects path outside allowed roots
        assert!(
            read_validated_pdf_bytes(data_tmp.path(), base_tmp.path(), &outside_pdf.to_string_lossy()).is_err()
        );
    }

    #[test]
    fn r281_is_novel_js_ext_meta_routes_light_novels_to_shared_rhino() {
        assert!(is_novel_js_ext_meta("__novel_rhino__", "manga", "SomeClass", "/ext/a.jar"));
        assert!(is_novel_js_ext_meta("novel.drivedepobre", "novel", "novel-js", "/ext/novel.drivedepobre.js"));
        assert!(is_novel_js_ext_meta("novel.foo", "NOVEL", "other", "/ext/foo"));
        assert!(is_novel_js_ext_meta("novel.bar", "unknown", "novel-js", "/ext/bar"));
        assert!(is_novel_js_ext_meta("novel.baz", "unknown", "other", "/ext/baz.JS"));
        assert!(!is_novel_js_ext_meta("eu.kanade.tachiyomi.extension.pt.toonlivre", "manga", "eu.kanade.Foo", "/ext/toonlivre.jar"));
        assert!(!is_novel_js_ext_meta("eu.kanade.tachiyomi.animeextension.pt.amuy", "anime", "eu.kanade.Bar", "/ext/amuy.jar"));
    }
}
