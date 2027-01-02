//! Desktop Nox Sync service wrapping `nox-core-sync`.
//! - Persists Ed25519 identity key inside the AES-GCM vault across restarts.
//! - Starts TCP listener (port 49210, fallback ephemeral) and mDNS advertiser automatically.
//! - Keeps `CipherChannel` alive for both `PairStart` and `ResumeStart` sessions.
//! - Bridges real `nox_desktop.db` (`AppDb`) data & binary profile assets with granular `SyncCategorySelection`,
//!   strict 0-apply idempotency, WAL-safe pre-sync backup, and rollback.

use crate::db::{
    AppDb, ChapterProgressDto, ExternalRepoDto, HistoryEntryDto, LibraryItemDto,
    LocalPathTokenRoots, WorkTrackerDto,
};
use crate::integrations::{load_local_secret, save_local_secret};
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use nox_core_domain::{
    sanitize_repo_url, sanitize_shared_prefs, CategoryRecord, ChapterOrEpisodeProgress,
    ContentType, ExtensionRef, HistoryRecord, ProfileSyncPayload, ReadStateChange, RepoRef,
    RevisionMeta, SharedPreferencesPatch, SourcePrefRecord, SyncCategorySelection, WorkKey,
    WorkRecord, WorkTrackerRecord,
};
use nox_core_sync::{
    detect_case_collision, discover_lan_peers, evaluate_bilateral_decision,
    list_lan_ipv4_candidates, pair_as_initiator, pair_as_responder_with_start,
    recv_and_apply_delta_batch, recv_media_resumable, resume_as_initiator, resume_as_responder,
    safe_join_media_path, send_delta_batch, send_media_resumable, BilateralResolution,
    DeltaPayloadData, DeviceIdentity, DiscoveryPeer, FirstSyncChoice, FirstSyncDecision,
    FirstSyncScope, MdnsAdvertiser, PairingCode, PlainHandshakeMsg, QrPairingPayload, SyncStore,
    UdpBeaconResponder,
};
use serde::Serialize;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Duration;
use tokio::net::{TcpListener, TcpStream};

const PROFILE_ASSET_BASES: &[&str] = &["avatar", "banner", "wallpaper"];
const PROFILE_ASSET_EXTS: &[&str] = &["png", "jpg", "jpeg", "gif", "webp"];
const MAX_MEDIA_FILES_PER_SYNC: usize = 64;
const MAX_PROFILE_ASSET_BYTES: u64 = 16 * 1024 * 1024;
const EXT_REPO_PREFIX: &str = "ext::";

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct NoxSyncPeerDto {
    pub device_id: String,
    pub display_name: String,
    pub platform: String,
    pub last_host: String,
    pub last_port: u16,
    pub first_sync_done: bool,
    pub revoked: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct NoxSyncSnapshotDto {
    pub snapshot_id: String,
    pub file_name: String,
    pub size_bytes: u64,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct NoxSyncOverviewDto {
    pub device_id: String,
    pub display_name: String,
    pub fingerprint_short: String,
    pub lan_ips: Vec<String>,
    pub pairing_code: String,
    pub pairing_expires_at_ms: i64,
    pub qr_uri: String,
    pub pending_outbox: u64,
    pub total_xp: i64,
    pub trusted_peers: Vec<NoxSyncPeerDto>,
    pub listen_port: u16,
    pub mdns_active: bool,
    pub last_sync_at: Option<String>,
}

pub fn desktop_display_name() -> String {
    if cfg!(target_os = "windows") {
        "Project Nox Windows".into()
    } else if cfg!(target_os = "macos") {
        "Project Nox macOS".into()
    } else {
        "Project Nox Linux".into()
    }
}

pub fn desktop_platform_id() -> &'static str {
    if cfg!(target_os = "windows") {
        "windows"
    } else if cfg!(target_os = "macos") {
        "macos"
    } else {
        "linux"
    }
}

fn parse_ct(s: &str) -> ContentType {
    match s.trim().to_ascii_lowercase().as_str() {
        "anime" => ContentType::Anime,
        "novel" => ContentType::Novel,
        "streaming" => ContentType::Streaming,
        _ => ContentType::Manga,
    }
}

fn parse_rfc3339_ms(s: &str) -> Option<i64> {
    if s.trim().is_empty() {
        return None;
    }
    chrono::DateTime::parse_from_rfc3339(s)
        .ok()
        .map(|d| d.timestamp_millis())
}

fn is_source_pref_key(key: &str) -> bool {
    key.starts_with("srcpref.") || key.starts_with("source_pref.")
}

fn is_sync_internal_key(key: &str) -> bool {
    key.starts_with("sync.last_outbound_")
        || key == "sync.lastSyncTimestamp"
        || key == "sync.lastSyncAt"
        || key == "sync.pending_extensions"
        || key == "sync.remote_connected_services_hint"
        || key == "extensions.reinstall_queue"
        || key == "nox_showcase_profile_v1"
        || key == "library.categories"
        || key == "tr.ocrPcServerUrl"
        || key == "tr.localModelsPath"
        || key == "ui.customBgPath"
        || key == "appearance.customBackground"
        || key.starts_with("schicksal.")
}

fn pref_matches_selection(key: &str, sel: &SyncCategorySelection) -> bool {
    let k = key.to_ascii_lowercase();
    if k.contains("accent") {
        return sel.accent_colors;
    }
    if k.starts_with("reader.")
        || k.starts_with("tr.")
        || k.contains("translate")
        || k.contains("ocr_")
        || k.starts_with("pref_reader_")
        || k == "show_translations"
        || k == "pref_enable_transitions_key"
        || k == "pref_show_page_number_key"
        || k == "fullscreen"
        || k == "pref_auto_webtoon"
        || k == "pref_default_reading_mode_key"
        || k == "pref_image_scale_type_key"
        || k == "pref_zoom_start_key"
        || k == "crop_borders"
        || k == "crop_borders_webtoon"
        || k == "webtoon_side_padding"
    {
        return sel.reader_prefs;
    }
    if k.starts_with("player.")
        || k.starts_with("player_")
        || k == "pref_preserve_watching_position"
        || k == "pref_progress_preference"
        || k == "pref_enable_skip_intro"
        || k == "pref_player_speed"
    {
        return sel.player_prefs;
    }
    if k.starts_with("feed.")
        || k == "pref_hide_feed_tab"
        || k == "pref_feed_sections"
        || k == "pref_feed_show_saved_searches"
        || k == "pref_feed_timeout_seconds"
        || k == "pref_saved_searches"
    {
        return sel.feed_saved_searches;
    }
    sel.appearance_theme
}

fn progress_matches_selection(ct: ContentType, sel: &SyncCategorySelection) -> bool {
    match ct {
        ContentType::Anime => sel.progress_anime,
        ContentType::Streaming => sel.progress_anime || sel.progress,
        ContentType::Novel => sel.progress_novel,
        ContentType::Manga => sel.progress_manga,
    }
}

fn map_incoming_pref_key(key: &str) -> String {
    match key {
        "theme_mode" | "app_theme" | "pref_theme_mode_key" => "ui.theme".to_string(),
        "pref_app_theme" => "ui.themePreset".to_string(),
        "pref_app_layout_style" => "ui.layout".to_string(),
        "pref_app_background_style" => "ui.backgroundStyle".to_string(),
        "pref_app_background_animations" => "ui.backgroundAnimationsEnabled".to_string(),
        "glass_enabled" => "ui.glassEnabled".to_string(),
        "ambient_effect" | "pref_ambient_effect" => "ui.ambientEffect".to_string(),
        "ambient_intensity" | "pref_ambient_intensity" => "ui.ambientIntensity".to_string(),
        "pref_nox_ambient_enabled" => "ui.noxAmbientEnabled".to_string(),
        "pref_nox_ambient_intensity" => "ui.noxAmbientIntensity".to_string(),
        "profile_effects" => "ui.profileEffects".to_string(),
        "pref_custom_accent_hex" => "ui.accentPrimaryHex".to_string(),
        "pref_custom_secondary_accent_hex" => "ui.accentSecondaryHex".to_string(),
        "pref_hide_mangas" => "ui.hideMangas".to_string(),
        "pref_hide_animes" => "ui.hideAnimes".to_string(),
        "pref_hide_novels" => "ui.hideNovels".to_string(),
        "pref_hide_streaming" => "ui.hideStreaming".to_string(),
        "pref_feed_timeout_seconds" => "feed.timeoutSeconds".to_string(),
        "pref_feed_show_saved_searches" => "feed.showSavedSearches".to_string(),
        "auto_translate_after_download" => "tr.autoTranslateAfterDownload".to_string(),
        "nox_live_translate_online" => "tr.liveTranslateOnline".to_string(),
        "auto_translate_novels" => "tr.autoTranslateNovels".to_string(),
        "pref_filter_translated" => "lib.filterTranslated".to_string(),
        "downloads_dir" => "storage.downloadsDir".to_string(),
        "base_dir" | "storage_root" => "storage.rootDir".to_string(),
        "custom_background" => "appearance.customBackground".to_string(),
        other => other.to_string(),
    }
}

fn stage_desktop_wallpaper_for_sync(db: &AppDb, data_root: &Path) {
    let raw = db
        .get_setting("ui.customBgPath")
        .ok()
        .flatten()
        .or_else(|| db.get_setting("appearance.customBackground").ok().flatten())
        .and_then(|s| serde_json::from_str::<String>(&s).ok().or(Some(s.trim_matches('"').to_string())))
        .unwrap_or_default();
    let prof_dir = data_root.join("profile");
    if raw.trim().is_empty() {
        return;
    }
    let src = Path::new(raw.trim());
    if !src.is_file() {
        return;
    }
    let ext = src
        .extension()
        .and_then(|e| e.to_str())
        .map(|s| s.to_ascii_lowercase())
        .unwrap_or_default();
    if !PROFILE_ASSET_EXTS.contains(&ext.as_str()) {
        return;
    }
    let Ok(meta) = std::fs::symlink_metadata(src) else {
        return;
    };
    if !meta.file_type().is_file() || meta.len() == 0 || meta.len() > MAX_PROFILE_ASSET_BYTES {
        return;
    }
    let _ = std::fs::create_dir_all(&prof_dir);
    let dst = prof_dir.join(format!("wallpaper.{ext}"));
    if src != dst {
        for old_ext in PROFILE_ASSET_EXTS {
            if *old_ext != ext.as_str() {
                let _ = std::fs::remove_file(prof_dir.join(format!("wallpaper.{old_ext}")));
            }
        }
        let same = sha256_file_bytes(src) == sha256_file_bytes(&dst);
        if !same {
            let _ = std::fs::copy(src, &dst);
        }
    }
}

fn parse_source_pref_key(full_key: &str) -> (ContentType, String, String) {
    let stripped = full_key
        .strip_prefix("srcpref.")
        .or_else(|| full_key.strip_prefix("source_pref."))
        .unwrap_or(full_key);
    let parts: Vec<&str> = stripped.splitn(3, '.').collect();
    if parts.len() == 3 && matches!(parts[0], "manga" | "anime" | "novel" | "streaming") {
        (parse_ct(parts[0]), parts[1].to_string(), full_key.to_string())
    } else if parts.len() >= 2 {
        (ContentType::Manga, parts[0].to_string(), full_key.to_string())
    } else {
        (ContentType::Manga, "global".to_string(), full_key.to_string())
    }
}

fn find_profile_asset(data_root: &Path, base: &str) -> Option<String> {
    let prof_dir = data_root.join("profile");
    for ext in PROFILE_ASSET_EXTS {
        let candidate = prof_dir.join(format!("{base}.{ext}"));
        if candidate.is_file() {
            return Some(format!("profile/{base}.{ext}"));
        }
    }
    None
}

fn list_existing_profile_assets(data_root: &Path) -> Vec<String> {
    PROFILE_ASSET_BASES
        .iter()
        .filter_map(|base| find_profile_asset(data_root, base))
        .collect()
}

fn is_allowed_profile_asset_rel(rel: &str) -> bool {
    let norm = rel.replace('\\', "/");
    let Some(fname) = norm.strip_prefix("profile/") else {
        return false;
    };
    if fname.contains('/') || fname.contains("..") {
        return false;
    }
    let Some((base, ext)) = fname.rsplit_once('.') else {
        return false;
    };
    PROFILE_ASSET_BASES.contains(&base)
        && PROFILE_ASSET_EXTS
            .iter()
            .any(|allowed| allowed.eq_ignore_ascii_case(ext))
}

fn sha256_file_bytes(path: &Path) -> Option<String> {
    let bytes = std::fs::read(path).ok()?;
    Some(hex::encode(Sha256::digest(&bytes)))
}

fn copy_validated_profile_asset(
    data_root: &Path,
    media_root: &Path,
    received_path: &Path,
) -> Result<Option<String>, String> {
    let rel_path = received_path
        .strip_prefix(media_root)
        .map_err(|_| "Caminho de mídia fora de sync_media".to_string())?;
    let rel = rel_path.to_string_lossy().replace('\\', "/");
    if !is_allowed_profile_asset_rel(&rel) {
        return Ok(None);
    }
    let meta = std::fs::symlink_metadata(received_path).map_err(|e| e.to_string())?;
    if !meta.file_type().is_file() || meta.len() > MAX_PROFILE_ASSET_BYTES {
        return Ok(None);
    }

    let prof_dir = data_root.join("profile");
    std::fs::create_dir_all(&prof_dir).map_err(|e| e.to_string())?;
    let mut existing_rels = Vec::new();
    if let Ok(rd) = std::fs::read_dir(&prof_dir) {
        for entry in rd.flatten() {
            if let Some(name) = entry.file_name().to_str() {
                existing_rels.push(format!("profile/{name}"));
            }
        }
    }
    if detect_case_collision(&existing_rels, &rel) {
        return Err(format!("Colisão de maiúsculas/minúsculas em {rel}"));
    }

    let target = safe_join_media_path(data_root, &rel).map_err(|e| e.to_string())?;
    if target.is_file() {
        if let (Some(a), Some(b)) = (sha256_file_bytes(&target), sha256_file_bytes(received_path)) {
            if a == b {
                return Ok(None);
            }
        }
    }
    let tmp = target.with_extension("asset.tmp");
    std::fs::copy(received_path, &tmp).map_err(|e| e.to_string())?;
    if let Ok(f) = std::fs::File::open(&tmp) {
        let _ = f.sync_all();
    }
    std::fs::rename(&tmp, &target).map_err(|e| e.to_string())?;
    Ok(Some(rel))
}

fn json_values_equal(existing_raw: Option<&str>, incoming: &serde_json::Value) -> bool {
    let Some(raw) = existing_raw else {
        return false;
    };
    if let Ok(existing_val) = serde_json::from_str::<serde_json::Value>(raw) {
        return &existing_val == incoming;
    }
    match incoming {
        serde_json::Value::String(s) => raw == s,
        _ => false,
    }
}

fn load_or_create_identity(data_root: &Path, device_id: String) -> DeviceIdentity {
    let vault_dir = data_root.join("vault");
    if let Ok(Some(b64)) = load_local_secret(&vault_dir, "sync_identity_key") {
        if let Ok(bytes) = B64.decode(b64.trim()) {
            if let Ok(arr) = <[u8; 32]>::try_from(bytes.as_slice()) {
                return DeviceIdentity::from_secret_bytes(device_id, arr);
            }
        }
    }
    let id = DeviceIdentity::generate(device_id);
    let _ = save_local_secret(&vault_dir, "sync_identity_key", &B64.encode(id.secret_bytes()));
    id
}

fn compute_delta_content_digest(delta: &DeltaPayloadData) -> String {
    let mut h = Sha256::new();
    let feed_json = |h: &mut Sha256, tag: &[u8], val: serde_json::Value| {
        h.update(tag);
        h.update(b":");
        if let Ok(b) = serde_json::to_vec(&val) {
            h.update(&b);
        }
        h.update(b"\n");
    };
    // Strip volatile revision metadata so digest reflects pure semantic content.
    let zero_rev = |r: &RevisionMeta| RevisionMeta {
        lamport: 0,
        updated_at_ms: 0,
        updated_by_device: String::new(),
        deleted: r.deleted,
    };
    for w in &delta.works {
        let mut c = w.clone();
        c.revision = zero_rev(&c.revision);
        feed_json(&mut h, b"w", serde_json::to_value(c).unwrap_or_default());
    }
    for cat in &delta.categories {
        let mut c = cat.clone();
        c.revision = zero_rev(&c.revision);
        feed_json(&mut h, b"c", serde_json::to_value(c).unwrap_or_default());
    }
    for p in &delta.progress {
        let mut c = p.clone();
        c.last_read_at_ms = 0;
        c.revision = zero_rev(&c.revision);
        feed_json(&mut h, b"p", serde_json::to_value(c).unwrap_or_default());
    }
    for hi in &delta.history {
        let mut c = hi.clone();
        c.revision = zero_rev(&c.revision);
        feed_json(&mut h, b"h", serde_json::to_value(c).unwrap_or_default());
    }
    for xp in &delta.xp_events {
        feed_json(&mut h, b"xp", serde_json::to_value(xp).unwrap_or_default());
    }
    for r in &delta.repos {
        let mut c = r.clone();
        c.revision = zero_rev(&c.revision);
        feed_json(&mut h, b"r", serde_json::to_value(c).unwrap_or_default());
    }
    for e in &delta.extensions {
        let mut c = e.clone();
        c.revision = zero_rev(&c.revision);
        feed_json(&mut h, b"e", serde_json::to_value(c).unwrap_or_default());
    }
    if let Some(prefs) = &delta.prefs {
        feed_json(&mut h, b"pr", serde_json::to_value(&prefs.entries).unwrap_or_default());
    }
    if let Some(prof) = &delta.profile {
        let mut c = prof.clone();
        c.updated_at_ms = 0;
        feed_json(&mut h, b"pf", serde_json::to_value(c).unwrap_or_default());
    }
    for sp in &delta.source_prefs {
        let mut c = sp.clone();
        c.revision = zero_rev(&c.revision);
        feed_json(&mut h, b"sp", serde_json::to_value(c).unwrap_or_default());
    }
    for t in &delta.work_trackers {
        let mut c = t.clone();
        c.revision = zero_rev(&c.revision);
        feed_json(&mut h, b"t", serde_json::to_value(c).unwrap_or_default());
    }
    hex::encode(h.finalize())
}

fn stamp_delta_revisions(
    delta: &mut DeltaPayloadData,
    lamport: u64,
    fallback_ts_ms: i64,
    device_id: &str,
) {
    let stamp = |r: &mut RevisionMeta| {
        r.lamport = lamport;
        if r.updated_at_ms <= 0 {
            r.updated_at_ms = fallback_ts_ms;
        }
        r.updated_by_device = device_id.to_string();
    };
    for w in &mut delta.works {
        stamp(&mut w.revision);
    }
    for c in &mut delta.categories {
        stamp(&mut c.revision);
    }
    for p in &mut delta.progress {
        stamp(&mut p.revision);
        if p.last_read_at_ms <= 0 {
            p.last_read_at_ms = fallback_ts_ms;
        }
    }
    for h in &mut delta.history {
        stamp(&mut h.revision);
    }
    for r in &mut delta.repos {
        stamp(&mut r.revision);
    }
    for e in &mut delta.extensions {
        stamp(&mut e.revision);
    }
    if let Some(prefs) = &mut delta.prefs {
        if let Some(rev) = &mut prefs.revision {
            stamp(rev);
        }
    }
    if let Some(prof) = &mut delta.profile {
        if prof.updated_at_ms <= 0 {
            prof.updated_at_ms = fallback_ts_ms;
        }
    }
    for sp in &mut delta.source_prefs {
        stamp(&mut sp.revision);
    }
    for t in &mut delta.work_trackers {
        stamp(&mut t.revision);
    }
}

/// Computes an outbound delta with a stable Lamport clock and fallback timestamp so repeated
/// exports of unchanged local data never churn `SyncStore` LWW metadata.
fn export_stable_outbound_delta(
    db: &AppDb,
    data_root: &Path,
    device_id: &str,
    store: &SyncStore,
    selection: &SyncCategorySelection,
) -> (u64, DeltaPayloadData) {
    let mut delta = export_app_db_delta_with_store(db, data_root, device_id, 0, selection, Some(store));
    let digest = compute_delta_content_digest(&delta);
    let prev_digest = db.get_setting("sync.last_outbound_digest").ok().flatten();
    let prev_lamport = db
        .get_setting("sync.last_outbound_lamport")
        .ok()
        .flatten()
        .and_then(|s| s.parse::<u64>().ok())
        .unwrap_or(0);
    let prev_ts = db
        .get_setting("sync.last_outbound_ts_ms")
        .ok()
        .flatten()
        .and_then(|s| s.parse::<i64>().ok())
        .unwrap_or(0);

    let (lamport, batch_ts, is_fresh) =
        if prev_digest.as_deref() == Some(digest.as_str()) && prev_lamport > 0 {
            (prev_lamport, prev_ts, false)
        } else {
            let l = store.next_lamport().unwrap_or(prev_lamport.max(1));
            let ts = chrono::Utc::now().timestamp_millis();
            let _ = db.set_setting("sync.last_outbound_digest", &digest);
            let _ = db.set_setting("sync.last_outbound_lamport", &l.to_string());
            let _ = db.set_setting("sync.last_outbound_ts_ms", &ts.to_string());
            (l, ts, true)
        };
    stamp_delta_revisions(&mut delta, lamport, batch_ts, device_id);
    if is_fresh {
        mirror_outbound_to_store(store, &delta, lamport);
    }
    (lamport, delta)
}

/// Mirrors freshly-exported local entities into `SyncStore` at the outgoing Lamport revision
/// (without bumping the clock or enqueueing outbox) so echoed peer categories/prefs never
/// trigger spurious inserts on the next sync.
fn mirror_outbound_to_store(store: &SyncStore, delta: &DeltaPayloadData, lamport: u64) {
    let sel = delta.selection.clone().unwrap_or_default();
    if sel.library {
        for w in &delta.works {
            let _ = store.put_work(w, false);
        }
    }
    if sel.categories {
        for c in &delta.categories {
            let _ = store.put_category(c, false);
        }
    }
    if sel.progress {
        for p in &delta.progress {
            let _ = store.put_progress(p, false);
        }
    }
    if sel.history {
        for h in &delta.history {
            let _ = store.put_history(h, false);
        }
    }
    if sel.profile_xp {
        if let Some(ref prof) = delta.profile {
            let rev = RevisionMeta {
                lamport,
                updated_at_ms: prof.updated_at_ms,
                updated_by_device: String::new(),
                deleted: false,
            };
            let _ = store.put_profile(prof, &rev, false);
        }
    }
    if sel.repos_extensions {
        for r in &delta.repos {
            let _ = store.put_repo(r, false);
        }
        for e in &delta.extensions {
            let _ = store.put_extension(e, false);
        }
    }
    if sel.preferences {
        if let Some(ref prefs) = delta.prefs {
            let _ = store.put_shared_prefs(prefs);
        }
    }
    if sel.source_prefs {
        for sp in &delta.source_prefs {
            let _ = store.put_source_pref(sp, false);
        }
    }
    if sel.trackers {
        for wt in &delta.work_trackers {
            let _ = store.put_work_tracker(wt, false);
        }
    }
}

/// Refreshes the cached outbound digest after applying a peer's echoed state so absorbing the
/// peer's own data does not trigger a spurious Lamport bump on the very next sync.
fn refresh_outbound_digest_if_initialized(
    db: &AppDb,
    data_root: &Path,
    device_id: &str,
    store: &SyncStore,
    selection: &SyncCategorySelection,
) {
    let prev_lamport = db
        .get_setting("sync.last_outbound_lamport")
        .ok()
        .flatten()
        .and_then(|s| s.parse::<u64>().ok())
        .unwrap_or(0);
    if prev_lamport == 0 {
        return;
    }
    let delta = export_app_db_delta_with_store(db, data_root, device_id, 0, selection, Some(store));
    let digest = compute_delta_content_digest(&delta);
    let _ = db.set_setting("sync.last_outbound_digest", &digest);
}

fn collect_connected_services_hint(db: &AppDb) -> Vec<String> {
    let mut names = std::collections::BTreeSet::new();
    if let Ok(accounts) = db.list_tracker_accounts() {
        for acc in accounts {
            if acc.connected && !acc.service_name.trim().is_empty() {
                names.insert(acc.service_name.trim().to_string());
            }
        }
    }
    // Telegram Cloud hint without ever reading api_hash/token/session
    if let Ok(Some(raw)) = db.get_setting("telegram.cloudEnabled") {
        if raw.trim() == "true" {
            names.insert("Telegram".to_string());
        }
    }
    names.into_iter().collect()
}

fn sanitize_connected_services_hint(raw: &[String]) -> Vec<String> {
    let mut out = std::collections::BTreeSet::new();
    for item in raw {
        let trimmed = item.trim();
        if trimmed.is_empty() || trimmed.len() > 48 {
            continue;
        }
        let lower = trimmed.to_ascii_lowercase();
        if lower.contains("token")
            || lower.contains("secret")
            || lower.contains("password")
            || lower.contains("bearer")
            || lower.contains("api_key")
            || lower.contains("api_hash")
            || lower.contains("session")
            || lower.contains("cookie")
            || trimmed.contains(':')
            || trimmed.contains('=')
        {
            continue;
        }
        out.insert(trimmed.to_string());
    }
    out.into_iter().collect()
}

pub fn export_app_db_delta(
    db: &AppDb,
    data_root: &Path,
    device_id: &str,
    lamport: u64,
    selection: &SyncCategorySelection,
) -> DeltaPayloadData {
    export_app_db_delta_with_store(db, data_root, device_id, lamport, selection, None)
}

pub fn export_app_db_delta_with_store(
    db: &AppDb,
    data_root: &Path,
    device_id: &str,
    lamport: u64,
    selection: &SyncCategorySelection,
    store: Option<&SyncStore>,
) -> DeltaPayloadData {
    let mk_rev = |ts_ms: i64| RevisionMeta {
        lamport,
        updated_at_ms: ts_ms,
        updated_by_device: device_id.to_string(),
        deleted: false,
    };

    let roots = LocalPathTokenRoots::from_data_root(data_root);
    let mut delta = DeltaPayloadData {
        selection: Some(selection.clone()),
        ..Default::default()
    };

    if selection.library {
        if let Ok(items) = db.list_library_items(None) {
            delta.works = items
                .into_iter()
                .map(|it| {
                    let ts = parse_rfc3339_ms(&it.updated_at).unwrap_or(0);
                    WorkRecord {
                        key: WorkKey::new(parse_ct(&it.content_type), it.source_id, &it.url),
                        title: it.title,
                        author: it.author,
                        artist: None,
                        description: None,
                        cover_url: it.cover_url,
                        custom_cover_ref: None,
                        status: 0,
                        favorite: it.favorite,
                        category_ids: vec![it.category],
                        genres: vec![],
                        source_name: String::new(),
                        source_lang: String::new(),
                        revision: mk_rev(ts),
                    }
                })
                .collect();
        }
    }

    if selection.categories {
        if let Ok(Some(raw)) = db.get_setting("library.categories") {
            if let Ok(cats) = serde_json::from_str::<Vec<String>>(&raw) {
                delta.categories = cats
                    .into_iter()
                    .enumerate()
                    .map(|(i, name)| CategoryRecord {
                        id: format!("cat_{}", name.to_lowercase().replace(' ', "_")),
                        content_type: ContentType::Manga,
                        name,
                        sort_order: i as i32,
                        flags: 0,
                        revision: mk_rev(0),
                    })
                    .collect();
            }
        }
    }

    let ext_source_lookup: BTreeMap<String, i64> = db
        .list_extensions()
        .unwrap_or_default()
        .into_iter()
        .filter_map(|e| {
            let sid = e
                .sources
                .iter()
                .find_map(|s| s.id.parse::<i64>().ok())?;
            Some((e.pkg_name, sid))
        })
        .collect();

    if selection.progress {
        if let Ok(list) = db.list_all_chapter_progress() {
            delta.progress = list
                .into_iter()
                .filter_map(|p| {
                    let meta = db.lookup_library_meta_for_url(&p.manga_url);
                    let ct = meta
                        .as_ref()
                        .map(|(c, _)| parse_ct(c))
                        .unwrap_or_else(|| parse_ct(&p.content_type));
                    if !progress_matches_selection(ct, selection) {
                        return None;
                    }
                    let source_id = meta
                        .map(|(_, sid)| sid)
                        .or_else(|| ext_source_lookup.get(&p.source_pkg).copied())
                        .unwrap_or(0);
                    let ts = parse_rfc3339_ms(&p.read_at).unwrap_or(0);
                    Some(ChapterOrEpisodeProgress {
                        work_key: WorkKey::new(ct, source_id, &p.manga_url),
                        item_url: p.chapter_url,
                        name: p.chapter_name,
                        number: 0.0,
                        scanlator: Some(p.source_pkg),
                        read_or_watched: p.completed,
                        bookmark: false,
                        last_page_or_ms: if matches!(ct, ContentType::Anime | ContentType::Streaming) {
                            (p.position_sec * 1000.0).round() as i64
                        } else {
                            p.page_index
                        },
                        total_pages_or_ms: if matches!(ct, ContentType::Anime | ContentType::Streaming) {
                            (p.duration_sec * 1000.0).round() as i64
                        } else {
                            0
                        },
                        novel_pos: None,
                        change_kind: if p.completed {
                            ReadStateChange::ExplicitMarkRead
                        } else {
                            ReadStateChange::ProgressUpdate
                        },
                        last_read_at_ms: ts,
                        revision: mk_rev(ts),
                    })
                })
                .collect();
        }
    }

    if selection.history {
        if let Ok(list) = db.list_all_history(None) {
            delta.history = list
                .into_iter()
                .map(|h| {
                    let seen_ms = parse_rfc3339_ms(&h.read_at).unwrap_or(0);
                    HistoryRecord {
                        work_key: WorkKey::new(
                            parse_ct(&h.content_type),
                            h.source_id.parse::<i64>().unwrap_or(0),
                            &h.manga_url,
                        ),
                        item_url: h.chapter_url,
                        seen_at_ms: seen_ms,
                        duration_ms: (h.duration_sec * 1000.0).round() as i64,
                        revision: mk_rev(seen_ms),
                    }
                })
                .collect();
        }
    }

    if selection.repos_extensions {
        if let Ok(repos) = db.list_repos(None) {
            for r in repos {
                let Some(clean_url) = sanitize_repo_url(&r.url) else {
                    continue;
                };
                let ts = parse_rfc3339_ms(&r.added_at).unwrap_or(0);
                delta.repos.push(RepoRef {
                    id: clean_url.clone(),
                    name: r.name,
                    format: r.format,
                    url: clean_url,
                    enabled: true,
                    revision: mk_rev(ts),
                });
            }
        }
        if let Ok(ext_repos) = db.list_external_repos() {
            for r in ext_repos {
                let Some(clean_url) = sanitize_repo_url(&r.url) else {
                    continue;
                };
                let ts = parse_rfc3339_ms(&r.added_at).unwrap_or(0);
                delta.repos.push(RepoRef {
                    id: format!("{EXT_REPO_PREFIX}{}", r.id),
                    name: r.name,
                    format: r.format,
                    url: clean_url,
                    enabled: r.enabled,
                    revision: mk_rev(ts),
                });
            }
        }
        if let Ok(exts) = db.list_extensions() {
            delta.extensions = exts
                .into_iter()
                .filter_map(|e| {
                    let clean_repo = sanitize_repo_url(&e.repo_url)?;
                    let ts = parse_rfc3339_ms(&e.installed_at).unwrap_or(0);
                    Some(ExtensionRef {
                        pkg_name: e.pkg_name,
                        content_type: parse_ct(&e.media_type),
                        source_ids: e
                            .sources
                            .iter()
                            .filter_map(|s| s.id.parse::<i64>().ok())
                            .collect(),
                        repo_url: clean_repo,
                        version_name: e.version_name,
                        enabled: true,
                        revision: mk_rev(ts),
                    })
                })
                .collect();
        }
    }

    if selection.preferences || selection.source_prefs {
        if let Ok(all) = db.get_all_settings() {
            let mut entries = BTreeMap::new();
            let mut src_prefs = Vec::new();
            for (k, v) in all {
                if AppDb::is_secret_setting_key(&k) || is_sync_internal_key(&k) {
                    continue;
                }
                if is_source_pref_key(&k) {
                    if selection.source_prefs {
                        let (ct, source_pkg, canon_key) = parse_source_pref_key(&k);
                        src_prefs.push(SourcePrefRecord {
                            source_pkg,
                            content_type: ct,
                            key: canon_key,
                            value_json: v,
                            revision: mk_rev(0),
                        });
                    }
                    continue;
                }
                if selection.preferences && pref_matches_selection(&k, selection) {
                    let norm_v = roots.normalize_value(&k, &v);
                    entries.insert(
                        k,
                        serde_json::from_str(&norm_v)
                            .unwrap_or_else(|_| serde_json::Value::String(norm_v)),
                    );
                }
            }
            if selection.preferences {
                let mut safe = sanitize_shared_prefs(&entries);
                for (desk_k, and_k) in [
                    ("ui.hideMangas", "pref_hide_mangas"),
                    ("ui.hideAnimes", "pref_hide_animes"),
                    ("ui.hideNovels", "pref_hide_novels"),
                    ("ui.hideStreaming", "pref_hide_streaming"),
                ] {
                    if let Some(val) = safe.get(desk_k).cloned() {
                        safe.entry(and_k.to_string()).or_insert(val);
                    }
                }
                delta.prefs = Some(SharedPreferencesPatch {
                    entries: safe,
                    revision: Some(mk_rev(0)),
                });
            }
            if selection.source_prefs {
                src_prefs.sort_by(|a, b| a.key.cmp(&b.key));
                delta.source_prefs = src_prefs;
            }
        }
    }

    if selection.profile_xp {
        // Stage active desktop custom wallpaper (PNG/JPG/JPEG/GIF/WebP) into profile/wallpaper.<ext>
        stage_desktop_wallpaper_for_sync(db, data_root);
        // Pure read-only load (`build_showcase_snapshot` mutates `nox_gamification_longest_streak` as a side effect!)
        let prof = crate::profile::load_profile(db);
        let avatar_rel = find_profile_asset(data_root, "avatar");
        let banner_rel = find_profile_asset(data_root, "banner");
        let wallpaper_rel = find_profile_asset(data_root, "wallpaper");
        let longest_streak = db
            .get_setting("nox_gamification_longest_streak")
            .ok()
            .flatten()
            .and_then(|s| s.parse::<i64>().ok())
            .unwrap_or(0);
        let unlocked_at = crate::profile::load_unlocked_at(db);
        let connected_services_hint = collect_connected_services_hint(db);
        delta.profile = Some(ProfileSyncPayload {
            nickname: prof.display_name,
            bio: prof.bio,
            avatar_rel_path: avatar_rel,
            banner_rel_path: banner_rel,
            wallpaper_rel_path: wallpaper_rel,
            privacy_hide_nsfw: !prof.show_stats,
            updated_at_ms: 0,
            featured_achievements: prof.featured_achievements,
            show_name: prof.show_name,
            show_bio: prof.show_bio,
            show_avatar: prof.show_avatar,
            show_stats: prof.show_stats,
            show_level_xp: prof.show_level_xp,
            show_achievements: prof.show_achievements,
            gamification_enabled: prof.gamification_enabled,
            longest_streak,
            unlocked_at,
            connected_services_hint,
        });
        if selection.achievements_xp {
            if let Some(s) = store {
                if let Ok(events) = s.list_xp_events() {
                    delta.xp_events = events;
                }
            }
        }
    }

    if selection.trackers {
        if let Ok(trackers) = db.list_all_work_trackers() {
            delta.work_trackers = trackers
                .into_iter()
                .map(|t| {
                    let meta = db.lookup_library_meta_for_url(&t.work_key);
                    let (ct, source_id) = meta
                        .map(|(c, sid)| (parse_ct(&c), sid))
                        .unwrap_or((ContentType::Manga, 0));
                    let ts = parse_rfc3339_ms(&t.updated_at).unwrap_or(0);
                    WorkTrackerRecord {
                        work_key: WorkKey::new(ct, source_id, &t.work_key),
                        service_id: t.service_id,
                        remote_id: t.remote_id,
                        remote_title: t.remote_title,
                        status: t.status,
                        progress: t.progress,
                        total_units: t.total_units,
                        score: t.score,
                        started_at: t.started_at,
                        finished_at: t.finished_at,
                        revision: mk_rev(ts),
                    }
                })
                .collect();
        }
    }

    delta
}

pub fn apply_delta_to_app_db(
    db: &AppDb,
    delta: &DeltaPayloadData,
    selection: &SyncCategorySelection,
) -> usize {
    apply_delta_to_app_db_with_context(db, None, None, delta, selection)
}

fn format_epoch_ms_rfc3339(ms: i64) -> String {
    chrono::DateTime::from_timestamp_millis(ms)
        .map(|dt| dt.to_rfc3339())
        .unwrap_or_else(|| chrono::Utc::now().to_rfc3339())
}

fn is_incoming_newer_lww(incoming_ms: i64, existing_updated_at: &str) -> bool {
    if incoming_ms <= 0 {
        return true;
    }
    let Some(local_ms) = parse_rfc3339_ms(existing_updated_at) else {
        return true;
    };
    if local_ms <= 0 {
        return true;
    }
    incoming_ms > local_ms
}

pub fn apply_delta_to_app_db_with_context(
    db: &AppDb,
    data_root: Option<&Path>,
    store: Option<&SyncStore>,
    delta: &DeltaPayloadData,
    selection: &SyncCategorySelection,
) -> usize {
    let mut applied = 0usize;
    let roots = data_root.map(LocalPathTokenRoots::from_data_root);

    if selection.library {
        let mut existing_lib: BTreeMap<String, LibraryItemDto> = BTreeMap::new();
        let mut existing_by_logical: BTreeMap<(String, i64, String), String> = BTreeMap::new();
        for it in db.list_library_items(None).unwrap_or_default() {
            let lkey = (
                it.content_type.clone(),
                it.source_id,
                nox_core_domain::normalize_relative_or_abs_url(&it.url),
            );
            existing_by_logical.entry(lkey).or_insert_with(|| it.stable_id.clone());
            existing_lib.insert(it.stable_id.clone(), it);
        }
        for w in &delta.works {
            let mut ct = w.key.content_type.as_str().to_string();
            // R10-13 (Dom Casmurro): Defensive guard — local ebook files must never be downgraded to manga.
            let url_lower = w.key.normalized_url.to_ascii_lowercase();
            let is_local_ebook = w.key.source_id == 0
                && [".epub", ".mobi", ".azw", ".azw3", ".prc", ".pdf", ".txt", ".html", ".htm"]
                    .iter()
                    .any(|ext| url_lower.ends_with(ext));
            if is_local_ebook && ct == "manga" {
                ct = "novel".to_string();
            }
            let ct = ct.as_str();
            let default_sid = w.key.stable_id();
            let logical_key = (ct.to_string(), w.key.source_id, w.key.normalized_url.clone());
            let matched_sid = if existing_lib.contains_key(&default_sid) {
                Some(default_sid.clone())
            } else {
                existing_by_logical.get(&logical_key).cloned()
            };
            if w.revision.deleted {
                if let Some(del_sid) = matched_sid {
                    let allow_delete = existing_lib
                        .get(&del_sid)
                        .map(|cur| is_incoming_newer_lww(w.revision.updated_at_ms, &cur.updated_at))
                        .unwrap_or(true);
                    if allow_delete && db.remove_library_item(&del_sid).is_ok() {
                        existing_lib.remove(&del_sid);
                        existing_by_logical.remove(&logical_key);
                        applied += 1;
                    }
                }
                continue;
            }
            let target_sid = matched_sid.unwrap_or(default_sid);
            let cat = w
                .category_ids
                .first()
                .cloned()
                .unwrap_or_else(|| "Default".into());
            if let Some(cur) = existing_lib.get(&target_sid) {
                if cur.content_type == ct
                    && cur.source_id == w.key.source_id
                    && cur.url == w.key.normalized_url
                    && cur.title == w.title
                    && cur.author == w.author
                    && cur.cover_url == w.cover_url
                    && cur.category == cat
                    && cur.favorite == w.favorite
                {
                    continue;
                }
                if w.revision.updated_at_ms > 0 && !is_incoming_newer_lww(w.revision.updated_at_ms, &cur.updated_at) {
                    continue;
                }
            }
            let existing_counts = existing_lib
                .get(&target_sid)
                .map(|c| (c.chapters_read, c.chapters_total))
                .unwrap_or((0, 0));
            let preserved_updated_at = if w.revision.updated_at_ms > 0 {
                format_epoch_ms_rfc3339(w.revision.updated_at_ms)
            } else {
                chrono::Utc::now().to_rfc3339()
            };
            let dto = LibraryItemDto {
                stable_id: target_sid.clone(),
                content_type: ct.to_string(),
                source_id: w.key.source_id,
                url: w.key.normalized_url.clone(),
                title: w.title.clone(),
                author: w.author.clone(),
                cover_url: w.cover_url.clone(),
                original_cover_url: w.cover_url.clone().filter(|u| u.starts_with("http://") || u.starts_with("https://")),
                category: cat,
                favorite: w.favorite,
                chapters_read: existing_counts.0,
                chapters_total: existing_counts.1,
                updated_at: preserved_updated_at,
            };
            if db.upsert_library_item(&dto).is_ok() {
                existing_lib.insert(target_sid.clone(), dto);
                existing_by_logical.insert(logical_key, target_sid);
                applied += 1;
            }
        }
    }

    if selection.categories && !delta.categories.is_empty() {
        let mut merged: Vec<String> = db
            .get_setting("library.categories")
            .ok()
            .flatten()
            .and_then(|raw| serde_json::from_str::<Vec<String>>(&raw).ok())
            .unwrap_or_default();
        let mut seen: HashSet<String> = merged.iter().cloned().collect();
        let mut added = 0usize;
        for cat in &delta.categories {
            let name = cat.name.trim();
            if !name.is_empty() && seen.insert(name.to_string()) {
                merged.push(name.to_string());
                added += 1;
            }
        }
        if added > 0 {
            if let Ok(js) = serde_json::to_string(&merged) {
                if db.set_setting("library.categories", &js).is_ok() {
                    applied += added;
                }
            }
        }
    }

    if selection.progress {
        let mut touched_progress_works: BTreeMap<(String, String), bool> = BTreeMap::new();
        for p in &delta.progress {
            if !progress_matches_selection(p.work_key.content_type, selection) {
                continue;
            }
            let ct = p.work_key.content_type.as_str();
            let source_pkg = p.scanlator.clone().unwrap_or_else(|| "sync".into());
            let is_video = ct == "anime" || ct == "streaming";
            let page_index = if is_video { 0 } else { p.last_page_or_ms };
            let position_sec = if is_video {
                (p.last_page_or_ms as f64) / 1000.0
            } else {
                0.0
            };
            let duration_sec = if is_video {
                (p.total_pages_or_ms as f64) / 1000.0
            } else {
                0.0
            };
            let existing = db
                .get_chapter_progress(ct, &source_pkg, &p.work_key.normalized_url, &p.item_url)
                .ok()
                .flatten();
            let is_explicit_unread = p.change_kind == ReadStateChange::ExplicitMarkUnreadReset;
            if let Some(ref cur) = existing {
                let effective_completed = if is_explicit_unread {
                    false
                } else {
                    cur.completed || p.read_or_watched
                };
                let effective_dur = if duration_sec > 0.0 {
                    duration_sec
                } else {
                    cur.duration_sec
                };
                if cur.chapter_name == p.name
                    && cur.page_index == page_index
                    && (cur.position_sec * 1000.0).round() as i64
                        == (position_sec * 1000.0).round() as i64
                    && (cur.duration_sec * 1000.0).round() as i64
                        == (effective_dur * 1000.0).round() as i64
                    && cur.completed == effective_completed
                {
                    continue;
                }
                if !is_explicit_unread && p.revision.updated_at_ms > 0 {
                    if let Some(local_ms) = parse_rfc3339_ms(&cur.read_at) {
                        if p.revision.updated_at_ms < local_ms {
                            continue;
                        }
                    }
                }
            }
            let dto = ChapterProgressDto {
                content_type: ct.to_string(),
                source_pkg,
                manga_url: p.work_key.normalized_url.clone(),
                chapter_url: p.item_url.clone(),
                chapter_name: p.name.clone(),
                page_index,
                position_sec,
                duration_sec,
                completed: p.read_or_watched && !is_explicit_unread,
                read_at: if p.revision.updated_at_ms > 0 {
                    format_epoch_ms_rfc3339(p.revision.updated_at_ms)
                } else {
                    chrono::Utc::now().to_rfc3339()
                },
            };
            let write_res = if is_explicit_unread {
                db.reset_chapter_progress_completed(&dto)
            } else {
                db.upsert_chapter_progress(&dto)
            };
            if write_res.is_ok() {
                let entry = touched_progress_works
                    .entry((ct.to_string(), p.work_key.normalized_url.clone()))
                    .or_insert(false);
                *entry |= is_explicit_unread;
                applied += 1;
            }
        }
        for ((ct, manga_url), has_explicit_unread) in touched_progress_works {
            let _ = db.recompute_library_chapters_read(&ct, &manga_url, has_explicit_unread);
        }
    }

    if selection.history {
        let existing_history = db.list_all_history(None).unwrap_or_default();
        for h in &delta.history {
            let ct = h.work_key.content_type.as_str();
            let manga_url = h.work_key.normalized_url.trim();
            if manga_url.is_empty() || h.item_url.trim().is_empty() {
                continue;
            }
            let already_matches = existing_history.iter().any(|cur| {
                cur.content_type == ct
                    && cur.manga_url == manga_url
                    && cur.chapter_url == h.item_url
                    && (cur.duration_sec * 1000.0).round() as i64 == h.duration_ms
            });
            if already_matches {
                continue;
            }
            let manga_title = db
                .lookup_library_title_for_url(ct, manga_url)
                .or_else(|| {
                    delta
                        .works
                        .iter()
                        .find(|w| {
                            w.key.content_type == h.work_key.content_type
                                && w.key.normalized_url == manga_url
                                && !w.title.trim().is_empty()
                        })
                        .map(|w| w.title.clone())
                })
                .or_else(|| {
                    manga_url
                        .trim_end_matches('/')
                        .rsplit('/')
                        .find(|seg| !seg.is_empty())
                        .map(|s| s.to_string())
                })
                .unwrap_or_else(|| h.item_url.clone());
            let matching_prog = delta.progress.iter().find(|p| {
                p.work_key.content_type == h.work_key.content_type
                    && p.work_key.normalized_url == manga_url
                    && p.item_url == h.item_url
            });
            let resolved_pkg = matching_prog
                .and_then(|p| p.scanlator.clone())
                .filter(|s| !s.trim().is_empty())
                .or_else(|| db.lookup_history_source_pkg(ct, manga_url, &h.item_url))
                .unwrap_or_else(|| "sync".into());
            let (ch_name, page_index, pos_sec, dur_sec) = if let Some(p) = matching_prog {
                let name = if !p.name.trim().is_empty() {
                    p.name.clone()
                } else {
                    h.item_url.clone()
                };
                if ct == "anime" || ct == "streaming" {
                    let dur = if p.total_pages_or_ms > 0 {
                        (p.total_pages_or_ms as f64) / 1000.0
                    } else {
                        (h.duration_ms as f64) / 1000.0
                    };
                    (name, 0, (p.last_page_or_ms as f64) / 1000.0, dur)
                } else {
                    (name, p.last_page_or_ms, 0.0, (h.duration_ms as f64) / 1000.0)
                }
            } else {
                (h.item_url.clone(), 0, 0.0, (h.duration_ms as f64) / 1000.0)
            };
            let dto = HistoryEntryDto {
                content_type: ct.to_string(),
                manga_title,
                manga_url: manga_url.to_string(),
                chapter_name: ch_name,
                chapter_url: h.item_url.clone(),
                source_pkg: resolved_pkg,
                source_id: h.work_key.source_id.to_string(),
                cover_url: db.lookup_cover_for_work(ct, manga_url, ""),
                page_index,
                position_sec: pos_sec,
                duration_sec: dur_sec,
                read_at: chrono::DateTime::from_timestamp_millis(h.seen_at_ms)
                    .map(|d| d.to_rfc3339())
                    .unwrap_or_else(|| chrono::Utc::now().to_rfc3339()),
            };
            if db.record_history(&dto).is_ok() {
                applied += 1;
            }
        }
    }

    if selection.repos_extensions {
        let existing_repos: BTreeMap<String, crate::db::ExtensionRepoMeta> = db
            .list_repos(None)
            .unwrap_or_default()
            .into_iter()
            .map(|r| (r.url.clone(), r))
            .collect();
        let existing_ext_repos: BTreeMap<String, ExternalRepoDto> = db
            .list_external_repos()
            .unwrap_or_default()
            .into_iter()
            .map(|r| (r.id.clone(), r))
            .collect();
        for r in &delta.repos {
            let Some(clean_url) = sanitize_repo_url(&r.url) else {
                continue;
            };
            if let Some(ext_id) = r.id.strip_prefix(EXT_REPO_PREFIX) {
                if let Some(cur) = existing_ext_repos.get(ext_id) {
                    if cur.name == r.name
                        && cur.format == r.format
                        && cur.url == clean_url
                        && cur.enabled == r.enabled
                    {
                        continue;
                    }
                }
                let item_count = existing_ext_repos
                    .get(ext_id)
                    .map(|c| c.item_count)
                    .unwrap_or(0);
                let dto = ExternalRepoDto {
                    id: ext_id.to_string(),
                    name: r.name.clone(),
                    format: r.format.clone(),
                    url: clean_url,
                    enabled: r.enabled,
                    item_count,
                    added_at: chrono::Utc::now().to_rfc3339(),
                };
                if db.upsert_external_repo(&dto).is_ok() {
                    applied += 1;
                }
            } else {
                let media_type = crate::db::infer_extension_media_type("", &clean_url, "", &r.format);
                if let Some(cur) = existing_repos.get(&clean_url) {
                    if cur.name == r.name && cur.format == r.format {
                        continue;
                    }
                }
                let (signing_key, ext_count) = existing_repos
                    .get(&clean_url)
                    .map(|c| (c.signing_key.clone(), c.extension_count.max(0) as usize))
                    .unwrap_or_else(|| (String::new(), 0));
                if db
                    .upsert_repo_full(&clean_url, &r.name, &r.format, &signing_key, &media_type, ext_count)
                    .is_ok()
                {
                    applied += 1;
                }
            }
        }

        if !delta.extensions.is_empty() {
            let local_installed: BTreeMap<String, crate::db::InstalledExtension> = db
                .list_extensions()
                .unwrap_or_default()
                .into_iter()
                .filter(|e| !e.jar_path.trim().is_empty() && Path::new(&e.jar_path).is_file())
                .map(|e| (e.pkg_name.clone(), e))
                .collect();
            let mut pending: Vec<serde_json::Value> = db
                .get_setting("sync.pending_extensions")
                .ok()
                .flatten()
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or_default();
            let mut pending_changed = 0usize;
            for ext in &delta.extensions {
                let Some(clean_repo) = sanitize_repo_url(&ext.repo_url) else {
                    continue;
                };
                // Never clobber real locally installed JARs.
                if local_installed.contains_key(&ext.pkg_name) {
                    continue;
                }
                let entry = serde_json::json!({
                    "pkgName": ext.pkg_name,
                    "contentType": ext.content_type.as_str(),
                    "sourceIds": ext.source_ids,
                    "repoUrl": clean_repo,
                    "versionName": ext.version_name,
                    "enabled": ext.enabled,
                    "status": "synced_pending",
                });
                if let Some(slot) = pending
                    .iter_mut()
                    .find(|v| v.get("pkgName").and_then(|x| x.as_str()) == Some(&ext.pkg_name))
                {
                    if *slot != entry {
                        *slot = entry;
                        pending_changed += 1;
                    }
                } else {
                    pending.push(entry);
                    pending_changed += 1;
                }
            }
            if pending_changed > 0 {
                if let Ok(js) = serde_json::to_string(&pending) {
                    if db.set_setting("sync.pending_extensions", &js).is_ok() {
                        applied += pending_changed;
                    }
                }
            }
        }
    }

    if selection.preferences {
        if let Some(patch) = &delta.prefs {
            let safe = sanitize_shared_prefs(&patch.entries);
            for (raw_k, raw_v) in safe {
                let k = map_incoming_pref_key(&raw_k);
                if AppDb::is_secret_setting_key(&k)
                    || is_source_pref_key(&k)
                    || is_sync_internal_key(&k)
                    || !pref_matches_selection(&k, selection)
                {
                    continue;
                }
                let resolved_val = if let Some(s) = raw_v.as_str() {
                    if LocalPathTokenRoots::is_path_setting_key(&k) {
                        if let Some(ref r) = roots {
                            let Some(res) = r.resolve_plain_path(s) else {
                                continue;
                            };
                            serde_json::Value::String(res)
                        } else if s.starts_with("{nox_") || s.starts_with('/') || s.starts_with("\\\\") {
                            continue;
                        } else {
                            raw_v
                        }
                    } else {
                        raw_v
                    }
                } else {
                    raw_v
                };
                let existing_raw = db.get_setting(&k).ok().flatten();
                if json_values_equal(existing_raw.as_deref(), &resolved_val) {
                    continue;
                }
                if let Ok(raw) = serde_json::to_string(&resolved_val) {
                    if db.set_setting(&k, &raw).is_ok() {
                        applied += 1;
                    }
                }
            }
            // Adendo 12 Sec. 4: never leave all 4 primary categories hidden after sync.
            let is_hidden = |k: &str| {
                db.get_setting(k)
                    .ok()
                    .flatten()
                    .and_then(|s| serde_json::from_str::<bool>(&s).ok())
                    .unwrap_or(false)
            };
            if is_hidden("ui.hideMangas")
                && is_hidden("ui.hideAnimes")
                && is_hidden("ui.hideNovels")
                && is_hidden("ui.hideStreaming")
            {
                let _ = db.set_setting("ui.hideMangas", "false");
            }
        }
    }

    if selection.source_prefs {
        for sp in &delta.source_prefs {
            let full_key = if is_source_pref_key(&sp.key) {
                sp.key.clone()
            } else {
                format!("srcpref.{}.{}.{}", sp.content_type.as_str(), sp.source_pkg, sp.key)
            };
            if AppDb::is_secret_setting_key(&sp.key) || AppDb::is_secret_setting_key(&full_key) {
                continue;
            }
            let existing = db.get_setting(&full_key).ok().flatten();
            if existing.as_deref() == Some(sp.value_json.as_str()) {
                continue;
            }
            if db.set_setting(&full_key, &sp.value_json).is_ok() {
                applied += 1;
            }
        }
    }

    if selection.profile_xp {
        if let Some(prof) = &delta.profile {
            let mut cur = crate::profile::load_profile(db);
            let mut changed = false;
            if !prof.nickname.trim().is_empty() && cur.display_name != prof.nickname {
                cur.display_name = prof.nickname.clone();
                changed = true;
            }
            if !prof.bio.is_empty() && cur.bio != prof.bio {
                cur.bio = prof.bio.clone();
                changed = true;
            }
            if !prof.featured_achievements.is_empty()
                && cur.featured_achievements != prof.featured_achievements
            {
                cur.featured_achievements = prof.featured_achievements.clone();
                changed = true;
            }
            if cur.show_name != prof.show_name {
                cur.show_name = prof.show_name;
                changed = true;
            }
            if cur.show_bio != prof.show_bio {
                cur.show_bio = prof.show_bio;
                changed = true;
            }
            if cur.show_avatar != prof.show_avatar {
                cur.show_avatar = prof.show_avatar;
                changed = true;
            }
            let want_show_stats = prof.show_stats && !prof.privacy_hide_nsfw;
            if cur.show_stats != want_show_stats {
                cur.show_stats = want_show_stats;
                changed = true;
            }
            if cur.show_level_xp != prof.show_level_xp {
                cur.show_level_xp = prof.show_level_xp;
                changed = true;
            }
            if cur.show_achievements != prof.show_achievements {
                cur.show_achievements = prof.show_achievements;
                changed = true;
            }
            if cur.gamification_enabled != prof.gamification_enabled {
                cur.gamification_enabled = prof.gamification_enabled;
                changed = true;
            }
            if let Some(dr) = data_root {
                for (rel_opt, slot) in [
                    (&prof.avatar_rel_path, &mut cur.avatar_path),
                    (&prof.banner_rel_path, &mut cur.banner_path),
                ] {
                    if let Some(rel) = rel_opt.as_deref() {
                        if is_allowed_profile_asset_rel(rel) && dr.join(rel).is_file() && slot != rel {
                            *slot = rel.to_string();
                            changed = true;
                        }
                    }
                }
            }
            if changed && crate::profile::save_profile(db, cur).is_ok() {
                applied += 1;
            }
            // Keep max longest streak across devices
            let stored_longest = db
                .get_setting("nox_gamification_longest_streak")
                .ok()
                .flatten()
                .and_then(|s| s.parse::<i64>().ok())
                .unwrap_or(0);
            if prof.longest_streak > stored_longest {
                if db
                    .set_setting("nox_gamification_longest_streak", &prof.longest_streak.to_string())
                    .is_ok()
                {
                    applied += 1;
                }
            }
            // Merge achievement unlock timestamps silently (earliest timestamp wins, zero dup XP/pop-up)
            if !prof.unlocked_at.is_empty() {
                let before = crate::profile::load_unlocked_at(db);
                if crate::profile::mark_synced_achievements_notified(db, &prof.unlocked_at).is_ok() {
                    let after = crate::profile::load_unlocked_at(db);
                    if after != before {
                        applied += 1;
                    }
                }
            }
            // Store ONLY service names (never tokens/secrets) so UI can offer 1-click official reconnect
            if !prof.connected_services_hint.is_empty() {
                let clean_hints = sanitize_connected_services_hint(&prof.connected_services_hint);
                if !clean_hints.is_empty() {
                    if let Ok(raw) = serde_json::to_string(&clean_hints) {
                        let prev = db.get_setting("sync.remote_connected_services_hint").ok().flatten();
                        if prev.as_deref() != Some(raw.as_str()) {
                            if db.set_setting("sync.remote_connected_services_hint", &raw).is_ok() {
                                applied += 1;
                            }
                        }
                    }
                }
            }
        }
        if let Some(s) = store {
            for xp in &delta.xp_events {
                if let Ok(true) = s.put_xp_event(xp, false) {
                    applied += 1;
                }
            }
        }
    }

    if selection.trackers {
        for t in &delta.work_trackers {
            let existing = db
                .list_work_trackers(&t.work_key.normalized_url)
                .unwrap_or_default()
                .into_iter()
                .find(|cur| cur.service_id == t.service_id);
            if let Some(ref cur) = existing {
                if cur.remote_title == t.remote_title
                    && cur.remote_id == t.remote_id
                    && cur.status == t.status
                    && cur.progress == t.progress
                    && cur.total_units == t.total_units
                    && (cur.score * 1000.0).round() as i64 == (t.score * 1000.0).round() as i64
                    && cur.started_at == t.started_at
                    && cur.finished_at == t.finished_at
                {
                    continue;
                }
            }
            let dto = WorkTrackerDto {
                id: format!("{}::{}", t.work_key.normalized_url, t.service_id),
                work_key: t.work_key.normalized_url.clone(),
                service_id: t.service_id.clone(),
                remote_title: t.remote_title.clone(),
                remote_id: t.remote_id.clone(),
                status: t.status.clone(),
                progress: t.progress,
                total_units: t.total_units,
                score: t.score,
                started_at: t.started_at.clone(),
                finished_at: t.finished_at.clone(),
                updated_at: chrono::Utc::now().to_rfc3339(),
            };
            if db.upsert_work_tracker(&dto).is_ok() {
                applied += 1;
            }
        }
    }

    applied
}

async fn recv_media_batch(
    stream: &mut TcpStream,
    ch: &mut nox_core_sync::CipherChannel,
    store: &SyncStore,
    data_root: &Path,
    db: Option<&AppDb>,
    first_timeout: Duration,
) -> usize {
    let media_root = data_root.join("sync_media");
    let _ = std::fs::create_dir_all(&media_root);
    let mut received_rels = Vec::new();
    for i in 0..MAX_MEDIA_FILES_PER_SYNC {
        let timeout = if i == 0 {
            first_timeout
        } else {
            Duration::from_millis(1200)
        };
        let Ok(Ok(saved_path)) =
            tokio::time::timeout(timeout, recv_media_resumable(stream, ch, store, &media_root)).await
        else {
            break;
        };
        if let Ok(Some(rel)) = copy_validated_profile_asset(data_root, &media_root, &saved_path) {
            received_rels.push(rel);
        }
    }
    if let Some(app_db) = db {
        if !received_rels.is_empty() {
            let mut prof = crate::profile::load_profile(app_db);
            let mut changed = false;
            for rel in &received_rels {
                if rel.starts_with("profile/avatar.") && prof.avatar_path != *rel {
                    prof.avatar_path = rel.clone();
                    changed = true;
                } else if rel.starts_with("profile/banner.") && prof.banner_path != *rel {
                    prof.banner_path = rel.clone();
                    changed = true;
                } else if rel.starts_with("profile/wallpaper.") {
                    let abs = data_root.join(rel);
                    if abs.is_file() {
                        let abs_str = abs.to_string_lossy().to_string();
                        if let Ok(json_path) = serde_json::to_string(&abs_str) {
                            let _ = app_db.set_setting("ui.customBgPath", &json_path);
                            let _ = app_db.set_setting("appearance.customBackground", &json_path);
                        }
                    }
                }
            }
            if changed {
                let _ = crate::profile::save_profile(app_db, prof);
            }
        }
    }
    received_rels.len()
}

async fn send_profile_media_batch(
    stream: &mut TcpStream,
    ch: &mut nox_core_sync::CipherChannel,
    data_root: &Path,
) -> usize {
    let mut sent = 0usize;
    for rel in list_existing_profile_assets(data_root) {
        let fp = data_root.join(&rel);
        if fp.is_file() {
            let tid = format!("media_{}", rel.replace('/', "_"));
            if send_media_resumable(stream, ch, &tid, &rel, &fp).await.is_ok() {
                sent += 1;
            }
        }
    }
    sent
}

pub async fn handle_sync_session(
    mut stream: TcpStream,
    store: Arc<SyncStore>,
    identity: Arc<DeviceIdentity>,
    active_code: Arc<Mutex<PairingCode>>,
    display_name: String,
    platform: String,
    peer_addr: String,
    peer_port: u16,
    data_root: PathBuf,
    db_path: PathBuf,
) -> Option<(usize, u64)> {
    let first_raw = tokio::time::timeout(
        Duration::from_secs(10),
        nox_core_sync::protocol::read_frame(&mut stream),
    )
    .await
    .ok()?
    .ok()?;
    let start_msg = serde_json::from_slice::<PlainHandshakeMsg>(&first_raw).ok()?;
    let now_ms = chrono::Utc::now().timestamp_millis();
    let (peer, mut ch) = match &start_msg {
        PlainHandshakeMsg::PairStart { .. } => {
            let code = active_code.lock().ok().map(|c| c.clone())?;
            pair_as_responder_with_start(
                &mut stream,
                &identity,
                &display_name,
                &platform,
                &store,
                &code,
                &peer_addr,
                peer_port,
                now_ms,
                start_msg,
            )
            .await
            .ok()?
        }
        PlainHandshakeMsg::ResumeStart { .. } => {
            resume_as_responder(&mut stream, &identity, &store, start_msg)
                .await
                .ok()?
        }
        _ => return None,
    };

    let mut total_app_applied = 0usize;
    let mut total_store_applied = 0u64;
    let mut last_sel = SyncCategorySelection::default();
    let mut pre_sync_snapshot_taken = false;
    while let Ok(Ok((_bid, store_applied, is_final, rx))) = tokio::time::timeout(
        Duration::from_secs(30),
        recv_and_apply_delta_batch(&mut stream, &mut ch, &store),
    )
    .await
    {
        total_store_applied += store_applied;
        let sel = rx.selection.clone().unwrap_or_default();
        last_sel = sel.clone();
        if let Ok(app_db) = AppDb::open(&db_path) {
            if !pre_sync_snapshot_taken {
                let _ = store.create_safety_snapshot("pre_incoming_sync");
                if db_path.is_file() {
                    let _ = app_db.create_wal_safe_backup(
                        &db_path,
                        &db_path.with_extension("db.pre_sync.bak"),
                    );
                }
                pre_sync_snapshot_taken = true;
            }
            total_app_applied +=
                apply_delta_to_app_db_with_context(&app_db, Some(&data_root), Some(&store), &rx, &sel);
            if is_final {
                let (lamport, reply) =
                    export_stable_outbound_delta(&app_db, &data_root, &identity.device_id, &store, &sel);
                let _ = send_delta_batch(
                    &mut stream,
                    &mut ch,
                    "resp_echo",
                    &identity.device_id,
                    lamport,
                    reply,
                    true,
                )
                .await;
                let _ = store.mark_first_sync_done(&peer.device_id);
                break;
            }
        } else if is_final {
            break;
        }
    }

    if last_sel.media_assets {
        let app_db_opt = AppDb::open(&db_path).ok();
        let _ = recv_media_batch(
            &mut stream,
            &mut ch,
            &store,
            &data_root,
            app_db_opt.as_ref(),
            Duration::from_millis(1200),
        )
        .await;
        if let Some(ref app_db) = app_db_opt {
            refresh_outbound_digest_if_initialized(
                app_db,
                &data_root,
                &identity.device_id,
                &store,
                &last_sel,
            );
        }
        let _ = send_profile_media_batch(&mut stream, &mut ch, &data_root).await;
    }

    Some((total_app_applied, total_store_applied))
}

pub struct DesktopSyncService {
    pub store: Arc<SyncStore>,
    pub identity: Arc<DeviceIdentity>,
    pub active_code: Arc<Mutex<PairingCode>>,
    pub listen_port: Arc<Mutex<u16>>,
    pub snapshot_dir: PathBuf,
    pub data_root: PathBuf,
    pub db_path: PathBuf,
    mdns: Mutex<Option<MdnsAdvertiser>>,
    udp_beacon: Mutex<Option<UdpBeaconResponder>>,
    server_task: Mutex<Option<tauri::async_runtime::JoinHandle<()>>>,
}

impl DesktopSyncService {
    pub fn open(data_root: &Path) -> Result<Self, String> {
        let sync_dir = data_root.join("nox_sync");
        let snapshot_dir = sync_dir.join("snapshots");
        std::fs::create_dir_all(&snapshot_dir).map_err(|e| e.to_string())?;
        let store = Arc::new(
            SyncStore::open(&sync_dir.join("sync.db"), &snapshot_dir).map_err(|e| e.to_string())?,
        );
        let id_path = sync_dir.join("device_id.txt");
        let device_id = if id_path.is_file() {
            std::fs::read_to_string(&id_path)
                .unwrap_or_else(|_| "desk_nox".into())
                .trim()
                .to_string()
        } else {
            let gen = format!("desk_{}", &uuid_hex_short());
            let _ = std::fs::write(&id_path, &gen);
            gen
        };
        let identity = Arc::new(load_or_create_identity(data_root, device_id));
        let active_code = Arc::new(Mutex::new(PairingCode::generate(6)));
        Ok(Self {
            store,
            identity,
            active_code,
            listen_port: Arc::new(Mutex::new(49210)),
            snapshot_dir,
            data_root: data_root.to_path_buf(),
            db_path: data_root.join("nox_desktop.db"),
            mdns: Mutex::new(None),
            udp_beacon: Mutex::new(None),
            server_task: Mutex::new(None),
        })
    }

    /// Starts TCP listener (49210 or ephemeral fallback) and mDNS advertiser automatically.
    /// Keeps the encrypted `CipherChannel` alive for both `PairStart` and `ResumeStart`.
    pub fn start_background(&self) {
        let store = self.store.clone();
        let identity = self.identity.clone();
        let active_code = self.active_code.clone();
        let port_slot = self.listen_port.clone();
        let data_root = self.data_root.clone();
        let db_path = self.db_path.clone();
        let display = desktop_display_name();
        let plat = desktop_platform_id().to_string();

        let std_listener = std::net::TcpListener::bind("0.0.0.0:49210")
            .or_else(|_| std::net::TcpListener::bind("0.0.0.0:0"));
        let Ok(std_listener) = std_listener else {
            return;
        };
        let _ = std_listener.set_nonblocking(true);
        let bound_port = std_listener.local_addr().map(|a| a.port()).unwrap_or(49210);
        *port_slot.lock().unwrap() = bound_port;

        let lan_ips = list_lan_ipv4_candidates();
        let peer_info = DiscoveryPeer {
            device_id: identity.device_id.clone(),
            display_name: display.clone(),
            platform: plat.clone(),
            protocol_version: 1,
            fingerprint_short: identity.fingerprint_short(),
            host: lan_ips.first().cloned().unwrap_or_else(|| "127.0.0.1".into()),
            port: bound_port,
            capabilities: vec!["delta".into(), "media".into(), "bilateral".into(), "resume".into()],
        };
        if let Ok(adv) = MdnsAdvertiser::start(&peer_info) {
            *self.mdns.lock().unwrap() = Some(adv);
        }
        if let Ok(udp) = UdpBeaconResponder::start(&peer_info) {
            *self.udp_beacon.lock().unwrap() = Some(udp);
        }

        let handle = tauri::async_runtime::spawn(async move {
            let Ok(listener) = TcpListener::from_std(std_listener) else {
                return;
            };
            loop {
                let Ok((stream, peer_addr)) = listener.accept().await else {
                    break;
                };
                let store_c = store.clone();
                let id_c = identity.clone();
                let code_c = active_code.clone();
                let disp_c = display.clone();
                let plat_c = plat.clone();
                let dr_c = data_root.clone();
                let dbp_c = db_path.clone();
                tokio::spawn(async move {
                    let _ = handle_sync_session(
                        stream,
                        store_c,
                        id_c,
                        code_c,
                        disp_c,
                        plat_c,
                        peer_addr.ip().to_string(),
                        peer_addr.port(),
                        dr_c,
                        dbp_c,
                    )
                    .await;
                });
            }
        });
        *self.server_task.lock().unwrap() = Some(handle);
    }

    pub fn stop_background(&self) {
        if let Some(h) = self.server_task.lock().ok().and_then(|mut g| g.take()) {
            h.abort();
        }
        if let Some(adv) = self.mdns.lock().ok().and_then(|mut g| g.take()) {
            adv.stop();
        }
        if let Some(udp) = self.udp_beacon.lock().ok().and_then(|mut g| g.take()) {
            udp.stop();
        }
    }

    pub fn overview(&self) -> Result<NoxSyncOverviewDto, String> {
        let now_ms = chrono::Utc::now().timestamp_millis();
        let code = {
            let mut guard = self.active_code.lock().map_err(|_| "lock poisoned")?;
            if guard.expires_at_ms <= now_ms + 5_000 {
                *guard = PairingCode::generate(6);
            }
            guard.clone()
        };
        let port = *self.listen_port.lock().unwrap();
        let display_name = desktop_display_name();
        let lan_ips = list_lan_ipv4_candidates();
        let host = lan_ips.first().cloned().unwrap_or_else(|| "127.0.0.1".into());
        let qr = QrPairingPayload {
            version: 1,
            device_id: self.identity.device_id.clone(),
            display_name: display_name.clone(),
            host,
            port,
            code: code.code.clone(),
            expires_at_ms: code.expires_at_ms,
        };
        let peers = self
            .store
            .list_trusted_peers()
            .map_err(|e| e.to_string())?
            .into_iter()
            .map(|p| NoxSyncPeerDto {
                device_id: p.device_id,
                display_name: p.display_name,
                platform: p.platform,
                last_host: p.last_host,
                last_port: p.last_port,
                first_sync_done: p.first_sync_done,
                revoked: p.revoked,
            })
            .collect();
        let mdns_active = self.mdns.lock().ok().map(|g| g.is_some()).unwrap_or(false);
        let last_sync_at = crate::db::AppDb::open(&self.db_path)
            .ok()
            .and_then(|db| db.get_setting("sync.lastSyncAt").ok().flatten())
            .filter(|s| !s.trim().is_empty());
        Ok(NoxSyncOverviewDto {
            device_id: self.identity.device_id.clone(),
            display_name,
            fingerprint_short: self.identity.fingerprint_short(),
            lan_ips,
            pairing_code: code.code,
            pairing_expires_at_ms: code.expires_at_ms,
            qr_uri: qr.to_uri(),
            pending_outbox: self.store.pending_outbox_count().unwrap_or(0),
            total_xp: self.store.total_xp().unwrap_or(0),
            trusted_peers: peers,
            listen_port: port,
            mdns_active,
            last_sync_at,
        })
    }

    pub async fn pair_peer(&self, host: &str, port: u16, code: &str) -> Result<NoxSyncPeerDto, String> {
        let addr = format!("{}:{}", host.trim(), port);
        let mut stream = tokio::time::timeout(Duration::from_secs(8), TcpStream::connect(&addr))
            .await
            .map_err(|_| "Tempo esgotado conectando ao dispositivo".to_string())?
            .map_err(|e| format!("Falha conectando em {addr}: {e}"))?;
        let now_ms = chrono::Utc::now().timestamp_millis();
        let (peer, _chan) = pair_as_initiator(
            &mut stream,
            &self.identity,
            &desktop_display_name(),
            desktop_platform_id(),
            &self.store,
            code.trim(),
            host.trim(),
            port,
            now_ms,
        )
        .await
        .map_err(|e| format!("Falha no pareamento PAKE: {e}"))?;
        Ok(NoxSyncPeerDto {
            device_id: peer.device_id,
            display_name: peer.display_name,
            platform: peer.platform,
            last_host: peer.last_host,
            last_port: peer.last_port,
            first_sync_done: peer.first_sync_done,
            revoked: peer.revoked,
        })
    }

    /// Restores the WAL-safe `.db.pre_sync.bak` created prior to the last sync run.
    pub fn rollback_pre_sync_backup(&self) -> Result<(), String> {
        let bak_path = self.db_path.with_extension("db.pre_sync.bak");
        if !bak_path.is_file() {
            return Err("Nenhum backup pré-sync encontrado.".into());
        }
        let app_db = AppDb::open(&self.db_path)?;
        app_db.restore_from_backup_file(&bak_path, &self.db_path)
    }

    /// Returns local counts, cached peer/store summary and diff indicators, pending outbox, and pre-sync backup status.
    pub fn preview_sync_diff(&self, peer_id: &str) -> Result<serde_json::Value, String> {
        let app_db = AppDb::open(&self.db_path)?;
        let local_works = app_db.list_library_items(None)?;
        let local_progress = app_db.list_all_chapter_progress()?;
        let local_history = app_db.list_all_history(None)?;
        let local_repos = app_db.list_repos(None)?;
        let local_ext_repos = app_db.list_external_repos()?;
        let local_extensions = app_db.list_extensions()?;
        let local_trackers = app_db.list_all_work_trackers()?;
        let local_categories: Vec<String> = app_db
            .get_setting("library.categories")?
            .and_then(|s| serde_json::from_str(&s).ok())
            .unwrap_or_default();

        let store_summary = self
            .store
            .build_summary(&self.identity.device_id, &desktop_display_name())
            .map_err(|e| e.to_string())?;
        let store_work_ids: HashSet<String> = self
            .store
            .list_works(false)
            .unwrap_or_default()
            .into_iter()
            .map(|w| w.key.stable_id())
            .collect();
        let local_work_ids: HashSet<String> =
            local_works.iter().map(|w| w.stable_id.clone()).collect();
        let works_only_local = local_work_ids.difference(&store_work_ids).count();
        let works_only_store = store_work_ids.difference(&local_work_ids).count();

        let bak_path = self.db_path.with_extension("db.pre_sync.bak");
        let bak_bytes = std::fs::metadata(&bak_path).map(|m| m.len()).unwrap_or(0);
        let peer = self.store.get_trusted_peer(peer_id).ok().flatten();

        Ok(serde_json::json!({
            "peerId": peer_id,
            "peerFound": peer.is_some(),
            "peerDisplayName": peer.as_ref().map(|p| p.display_name.clone()),
            "peerPlatform": peer.as_ref().map(|p| p.platform.clone()),
            "pendingOutbox": self.store.pending_outbox_count().unwrap_or(0),
            "hasPreSyncBackup": bak_path.is_file(),
            "preSyncBackupPath": bak_path.to_string_lossy(),
            "preSyncBackupBytes": bak_bytes,
            "localCounts": {
                "library": local_works.len(),
                "categories": local_categories.len(),
                "progress": local_progress.len(),
                "history": local_history.len(),
                "repos": local_repos.len(),
                "externalRepos": local_ext_repos.len(),
                "extensions": local_extensions.len(),
                "trackers": local_trackers.len(),
            },
            "cachedStoreSummary": store_summary,
            "diff": {
                "worksOnlyInLocal": works_only_local,
                "worksOnlyInCachedStore": works_only_store,
                "progressDelta": (local_progress.len() as i64) - (store_summary.progress_count as i64),
                "historyDelta": (local_history.len() as i64) - (store_summary.history_count as i64),
                "reposDelta": ((local_repos.len() + local_ext_repos.len()) as i64) - (store_summary.repo_count as i64),
            }
        }))
    }

    /// Executes a real resumed encrypted TCP delta sync with a paired peer, honoring granular categories.
    pub async fn execute_sync_with_peer(
        &self,
        peer_id: &str,
        selection: SyncCategorySelection,
    ) -> Result<serde_json::Value, String> {
        let peer = self
            .store
            .get_trusted_peer(peer_id)
            .map_err(|e| e.to_string())?
            .ok_or_else(|| "Dispositivo não encontrado ou não pareado.".to_string())?;
        if peer.revoked {
            return Err("Dispositivo revogado.".into());
        }
        let snap = self
            .store
            .create_safety_snapshot("pre_execute_sync")
            .map_err(|e| format!("Falha criando snapshot pré-sync: {e}"))?;
        let app_db = AppDb::open(&self.db_path)?;
        if self.db_path.is_file() {
            let _ = app_db.create_wal_safe_backup(
                &self.db_path,
                &self.db_path.with_extension("db.pre_sync.bak"),
            )?;
        }

        let addr = format!("{}:{}", peer.last_host, peer.last_port);
        let mut stream = match tokio::time::timeout(Duration::from_secs(6), TcpStream::connect(&addr)).await {
            Ok(Ok(s)) => s,
            first_err => {
                // Auto-reconnect on LAN IP change via mDNS + UDP broadcast fallback.
                let discovered = discover_lan_peers(Duration::from_millis(1800)).unwrap_or_default();
                if let Some(live) = discovered.into_iter().find(|d| d.device_id == peer_id) {
                    let live_addr = format!("{}:{}", live.host, live.port);
                    let s = tokio::time::timeout(Duration::from_secs(6), TcpStream::connect(&live_addr))
                        .await
                        .map_err(|_| format!("Tempo esgotado conectando em {live_addr}"))?
                        .map_err(|e| format!("Falha conectando em {live_addr}: {e}"))?;
                    let now_ms = chrono::Utc::now().timestamp_millis();
                    let _ = self.store.update_peer_endpoint(peer_id, &live.host, live.port, now_ms);
                    s
                } else {
                    match first_err {
                        Ok(Err(e)) => return Err(format!("Falha conectando em {addr}: {e}")),
                        Err(_) => return Err(format!("Tempo esgotado conectando em {addr}")),
                        Ok(Ok(_)) => unreachable!(),
                    }
                }
            }
        };
        let (_p, mut ch) = resume_as_initiator(&mut stream, &self.identity, &self.store, peer_id)
            .await
            .map_err(|e| format!("Falha retomando sessão criptografada: {e}"))?;

        let (lamport, outbound) = export_stable_outbound_delta(
            &app_db,
            &self.data_root,
            &self.identity.device_id,
            &self.store,
            &selection,
        );
        let sent_works = outbound.works.len();
        let sent_progress = outbound.progress.len();
        let batch_id = format!("sync_{}", chrono::Utc::now().timestamp_millis());
        send_delta_batch(&mut stream, &mut ch, &batch_id, &self.identity.device_id, lamport, outbound, true)
            .await
            .map_err(|e| format!("Falha enviando delta: {e}"))?;

        let mut received_applied = 0usize;
        let mut store_received_applied = 0u64;
        let mut sync_errors: Vec<String> = Vec::new();
        match tokio::time::timeout(
            Duration::from_secs(15),
            recv_and_apply_delta_batch(&mut stream, &mut ch, &self.store),
        )
        .await
        {
            Ok(Ok((_bid, store_app, _fin, rx))) => {
                store_received_applied = store_app;
                received_applied = apply_delta_to_app_db_with_context(
                    &app_db,
                    Some(&self.data_root),
                    Some(&self.store),
                    &rx,
                    &selection,
                );
                refresh_outbound_digest_if_initialized(
                    &app_db,
                    &self.data_root,
                    &self.identity.device_id,
                    &self.store,
                    &selection,
                );
            }
            Ok(Err(e)) => {
                sync_errors.push(format!("Falha recebendo resposta de delta: {e}"));
            }
            Err(_) => {
                sync_errors.push("Tempo esgotado aguardando confirmação de delta do dispositivo remoto.".to_string());
            }
        }

        let mut media_sent = 0usize;
        let mut media_received = 0usize;
        if selection.media_assets {
            media_sent = send_profile_media_batch(&mut stream, &mut ch, &self.data_root).await;
            media_received = recv_media_batch(
                &mut stream,
                &mut ch,
                &self.store,
                &self.data_root,
                Some(&app_db),
                Duration::from_millis(3000),
            )
            .await;
            if media_received > 0 {
                refresh_outbound_digest_if_initialized(
                    &app_db,
                    &self.data_root,
                    &self.identity.device_id,
                    &self.store,
                    &selection,
                );
            }
        }

        let partial_failure = !sync_errors.is_empty();
        let synced_at_iso = chrono::Utc::now().to_rfc3339();
        let synced_at_ms = chrono::Utc::now().timestamp_millis();
        if !partial_failure {
            let _ = self.store.mark_first_sync_done(peer_id);
            let _ = app_db.set_setting("sync.lastSyncTimestamp", &synced_at_ms.to_string());
            let _ = app_db.set_setting("sync.lastSyncAt", &synced_at_iso);
        }
        Ok(serde_json::json!({
            "ok": !partial_failure,
            "partialFailure": partial_failure,
            "errors": sync_errors,
            "peerId": peer_id,
            "lastSyncTimestamp": synced_at_ms,
            "lastSyncAt": synced_at_iso,
            "snapshotId": snap.snapshot_id,
            "sentWorks": sent_works,
            "sentProgress": sent_progress,
            "receivedApplied": received_applied,
            "storeReceivedApplied": store_received_applied,
            "mediaTransferred": media_sent,
            "mediaReceived": media_received,
        }))
    }

    pub fn evaluate_first_choice(
        &self,
        local_choice: &str,
        remote_choice: &str,
        remote_peer_id: Option<&str>,
        remote_platform: Option<&str>,
    ) -> Result<serde_json::Value, String> {
        let trusted = self.store.list_trusted_peers().unwrap_or_default();
        let matched_peer = remote_peer_id
            .and_then(|id| trusted.iter().find(|p| p.device_id == id && !p.revoked))
            .or_else(|| trusted.iter().find(|p| !p.revoked));
        let peer_id = remote_peer_id
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.to_string())
            .or_else(|| matched_peer.map(|p| p.device_id.clone()))
            .unwrap_or_else(|| "peer_remote".to_string());
        let peer_plat = remote_platform
            .filter(|s| !s.trim().is_empty())
            .map(|s| s.to_ascii_lowercase())
            .or_else(|| matched_peer.map(|p| p.platform.to_ascii_lowercase()))
            .unwrap_or_else(|| "android".to_string());

        let (android_peer_id, desktop_peer_id, phone_is_b) = if peer_plat == "android" {
            (peer_id.clone(), self.identity.device_id.clone(), true)
        } else {
            (self.identity.device_id.clone(), peer_id.clone(), false)
        };

        let parse = |s: &str| match s.trim().to_lowercase().as_str() {
            "local" | "pc" | "desktop" | "use_local" | "device_a" => {
                if phone_is_b { Ok(FirstSyncChoice::PreferDeviceA) } else { Ok(FirstSyncChoice::PreferDeviceB) }
            }
            "remote" | "phone" | "celular" | "android" | "use_remote" | "device_b" => {
                if phone_is_b { Ok(FirstSyncChoice::PreferDeviceB) } else { Ok(FirstSyncChoice::PreferDeviceA) }
            }
            "merge" | "unificar" | "unify" => Ok(FirstSyncChoice::Unify),
            other => Err(format!("Escolha inválida: {other}")),
        };
        let a_choice = parse(local_choice)?;
        let b_choice = parse(remote_choice)?;
        let snap = self
            .store
            .create_safety_snapshot("pre_first_sync")
            .map_err(|e| format!("Falha criando snapshot pré-sync: {e}"))?;
        let sid = format!("sess_{}", chrono::Utc::now().timestamp_millis());
        let da = FirstSyncDecision {
            session_id: sid.clone(),
            peer_a_id: self.identity.device_id.clone(),
            peer_b_id: peer_id.clone(),
            rev_a: self.store.current_lamport().unwrap_or(0).to_string(),
            rev_b: "0".into(),
            scope: FirstSyncScope::FullLibrary,
            choice: a_choice,
            decided_by_device: self.identity.device_id.clone(),
        };
        let db = FirstSyncDecision {
            choice: b_choice,
            decided_by_device: peer_id,
            ..da.clone()
        };
        let res = evaluate_bilateral_decision(&da, &db).map_err(|e| e.to_string())?;
        Ok(match res {
            BilateralResolution::Converged(c) => serde_json::json!({
                "agreed": true,
                "resolution": format!("{c:?}"),
                "preferredPeerId": match c {
                    FirstSyncChoice::PreferDeviceA => serde_json::Value::String(da.peer_a_id.clone()),
                    FirstSyncChoice::PreferDeviceB => serde_json::Value::String(da.peer_b_id.clone()),
                    FirstSyncChoice::Unify => serde_json::Value::Null,
                },
                "androidPeerId": android_peer_id,
                "desktopPeerId": desktop_peer_id,
                "snapshotId": snap.snapshot_id,
                "lockedOnDivergence": false,
            }),
            BilateralResolution::BlockedDivergence { .. } => serde_json::json!({
                "agreed": false,
                "resolution": serde_json::Value::Null,
                "snapshotId": snap.snapshot_id,
                "lockedOnDivergence": true,
            }),
        })
    }

    pub fn list_snapshots(&self) -> Vec<NoxSyncSnapshotDto> {
        let mut out = Vec::new();
        if let Ok(rd) = std::fs::read_dir(&self.snapshot_dir) {
            for e in rd.flatten() {
                let p = e.path();
                if p.extension().and_then(|x| x.to_str()) == Some("sqlite") {
                    let fname = e.file_name().to_string_lossy().into_owned();
                    let sid = fname.trim_end_matches(".sqlite").to_string();
                    let sz = e.metadata().map(|m| m.len()).unwrap_or(0);
                    out.push(NoxSyncSnapshotDto {
                        snapshot_id: sid,
                        file_name: fname,
                        size_bytes: sz,
                    });
                }
            }
        }
        out.sort_by(|a, b| b.snapshot_id.cmp(&a.snapshot_id));
        out
    }

    pub fn restore_snapshot(&self, snapshot_id: &str) -> Result<(), String> {
        self.store
            .restore_snapshot(snapshot_id)
            .map_err(|e| format!("Erro restaurando snapshot: {e}"))
    }

    pub fn renew_code(&self) -> Result<NoxSyncOverviewDto, String> {
        let fresh = PairingCode::generate(6);
        *self.active_code.lock().map_err(|_| "lock poisoned")? = fresh;
        self.overview()
    }

    pub fn scan_lan(&self) -> Result<Vec<DiscoveryPeer>, String> {
        let my_id = self.identity.device_id.as_str();
        let peers = discover_lan_peers(Duration::from_millis(1200))?;
        Ok(peers.into_iter().filter(|p| p.device_id != my_id).collect())
    }

    pub fn revoke_peer(&self, device_id: &str) -> Result<(), String> {
        self.store
            .mark_peer_revoked(device_id)
            .map_err(|e| e.to_string())
    }
}

fn uuid_hex_short() -> String {
    use rand::RngCore;
    let mut b = [0u8; 6];
    rand::rngs::OsRng.fill_bytes(&mut b);
    hex::encode(b)
}

#[cfg(test)]
mod tests {
    use super::*;
    use nox_core_domain::XpEvent;
    use tempfile::TempDir;

    #[test]
    fn identity_persists_across_restarts() {
        let tmp = TempDir::new().unwrap();
        let s1 = DesktopSyncService::open(tmp.path()).unwrap();
        let pk1 = s1.identity.public_key_b64();
        let id1 = s1.identity.device_id.clone();
        drop(s1);
        let s2 = DesktopSyncService::open(tmp.path()).unwrap();
        assert_eq!(s2.identity.device_id, id1);
        assert_eq!(s2.identity.public_key_b64(), pk1);
    }

    #[test]
    fn first_sync_prioritizes_android_phone_and_supports_all_3_modes() {
        let tmp = TempDir::new().unwrap();
        let svc = DesktopSyncService::open(tmp.path()).unwrap();

        let r_phone = svc
            .evaluate_first_choice("phone", "phone", Some("phone_1"), Some("android"))
            .unwrap();
        assert_eq!(r_phone["agreed"], true);
        assert_eq!(r_phone["preferredPeerId"], "phone_1");
        assert_eq!(r_phone["androidPeerId"], "phone_1");

        let r_pc = svc
            .evaluate_first_choice("pc", "pc", Some("phone_1"), Some("android"))
            .unwrap();
        assert_eq!(r_pc["agreed"], true);
        assert_eq!(r_pc["preferredPeerId"], svc.identity.device_id);

        let r_merge = svc
            .evaluate_first_choice("merge", "merge", Some("phone_1"), Some("android"))
            .unwrap();
        assert_eq!(r_merge["agreed"], true);
        assert!(r_merge["preferredPeerId"].is_null());

        let r_div = svc
            .evaluate_first_choice("phone", "pc", Some("phone_1"), Some("android"))
            .unwrap();
        assert_eq!(r_div["agreed"], false);
        assert_eq!(r_div["lockedOnDivergence"], true);

        let r_swap = svc
            .evaluate_first_choice("phone", "phone", Some("desk_2"), Some("windows"))
            .unwrap();
        assert_eq!(r_swap["agreed"], true);
        assert_eq!(r_swap["preferredPeerId"], svc.identity.device_id);
    }

    #[tokio::test]
    async fn real_tcp_resume_syncs_app_db_granularly() {
        let tmp_a = TempDir::new().unwrap();
        let tmp_b = TempDir::new().unwrap();
        let svc_a = DesktopSyncService::open(tmp_a.path()).unwrap();
        let svc_b = DesktopSyncService::open(tmp_b.path()).unwrap();

        let db_a = AppDb::open(&svc_a.db_path).unwrap();
        db_a.upsert_library_item(&LibraryItemDto {
            stable_id: "s1".into(),
            content_type: "manga".into(),
            source_id: 77,
            url: "/m/frieren".into(),
            title: "Frieren".into(),
            author: Some("Yamada".into()),
            cover_url: Some("noxcover://abc".into()),
            original_cover_url: None,
            category: "Lendo".into(),
            favorite: true,
            chapters_read: 10,
            chapters_total: 120,
            updated_at: String::new(),
        }).unwrap();
        db_a.set_setting("ui.theme", "\"amoled\"").unwrap();
        db_a.set_setting("tg.botToken", "\"NEVER_SYNC\"").unwrap();

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let b_id = svc_b.identity.clone();
        let b_store = svc_b.store.clone();
        let b_code = svc_b.active_code.lock().unwrap().clone();
        let b_dbp = svc_b.db_path.clone();
        let b_dr = svc_b.data_root.clone();

        let srv = tokio::spawn(async move {
            let (mut s1, p1) = listener.accept().await.unwrap();
            let raw1 = nox_core_sync::protocol::read_frame(&mut s1).await.unwrap();
            let hs1: PlainHandshakeMsg = serde_json::from_slice(&raw1).unwrap();
            let _ = pair_as_responder_with_start(
                &mut s1, &b_id, "B", "linux", &b_store, &b_code,
                &p1.ip().to_string(), p1.port(), chrono::Utc::now().timestamp_millis(), hs1,
            ).await.unwrap();
            drop(s1);

            let (mut s2, _) = listener.accept().await.unwrap();
            let raw2 = nox_core_sync::protocol::read_frame(&mut s2).await.unwrap();
            let hs2: PlainHandshakeMsg = serde_json::from_slice(&raw2).unwrap();
            let (_, mut ch2) = resume_as_responder(&mut s2, &b_id, &b_store, hs2).await.unwrap();
            let (_, _, _, rx) = recv_and_apply_delta_batch(&mut s2, &mut ch2, &b_store).await.unwrap();
            let app_db_b = AppDb::open(&b_dbp).unwrap();
            let sel = rx.selection.clone().unwrap_or_default();
            let applied = apply_delta_to_app_db_with_context(&app_db_b, Some(&b_dr), Some(&b_store), &rx, &sel);
            let (lam, reply) = export_stable_outbound_delta(&app_db_b, &b_dr, &b_id.device_id, &b_store, &sel);
            send_delta_batch(&mut s2, &mut ch2, "r1", &b_id.device_id, lam, reply, true).await.unwrap();
            applied
        });

        let code_str = svc_b.active_code.lock().unwrap().code.clone();
        let peer = svc_a.pair_peer("127.0.0.1", addr.port(), &code_str).await.unwrap();
        let mut sel = SyncCategorySelection::default();
        sel.media_assets = false;
        let res = svc_a.execute_sync_with_peer(&peer.device_id, sel).await.unwrap();
        let applied_b = srv.await.unwrap();
        assert_eq!(res["ok"], true);
        assert_eq!(res["sentWorks"], 1);
        assert!(applied_b >= 2);
        let db_b = AppDb::open(&svc_b.db_path).unwrap();
        assert_eq!(db_b.list_library_items(Some("manga")).unwrap()[0].title, "Frieren");
        assert!(db_b.get_setting("tg.botToken").unwrap().is_none());
    }

    #[tokio::test]
    async fn real_tcp_resume_second_sync_is_strictly_zero_apply() {
        let tmp_a = TempDir::new().unwrap();
        let tmp_b = TempDir::new().unwrap();
        let svc_a = DesktopSyncService::open(tmp_a.path()).unwrap();
        let svc_b = DesktopSyncService::open(tmp_b.path()).unwrap();

        let db_a = AppDb::open(&svc_a.db_path).unwrap();
        db_a.upsert_library_item(&LibraryItemDto {
            stable_id: WorkKey::new(ContentType::Anime, 42, "/anime/dandadan").stable_id(),
            content_type: "anime".into(),
            source_id: 42,
            url: "/anime/dandadan".into(),
            title: "Dandadan".into(),
            author: Some("Tatsu".into()),
            cover_url: Some("https://example.org/cover.png".into()),
            original_cover_url: Some("https://example.org/cover.png".into()),
            category: "Assistindo".into(),
            favorite: true,
            chapters_read: 3,
            chapters_total: 12,
            updated_at: String::new(),
        })
        .unwrap();
        db_a.set_setting("library.categories", "[\"Lendo\",\"Assistindo\"]").unwrap();
        db_a.upsert_chapter_progress(&ChapterProgressDto {
            content_type: "anime".into(),
            source_pkg: "pkg.anime".into(),
            manga_url: "/anime/dandadan".into(),
            chapter_url: "/anime/dandadan/ep-1".into(),
            chapter_name: "Ep 1".into(),
            page_index: 0,
            position_sec: 125.0,
            duration_sec: 1440.0,
            completed: false,
            read_at: String::new(),
        })
        .unwrap();
        db_a.record_history(&HistoryEntryDto {
            content_type: "anime".into(),
            manga_title: "Dandadan".into(),
            manga_url: "/anime/dandadan".into(),
            chapter_name: "Ep 1".into(),
            chapter_url: "/anime/dandadan/ep-1".into(),
            source_pkg: "pkg.anime".into(),
            source_id: "42".into(),
            cover_url: None,
            page_index: 0,
            position_sec: 125.0,
            duration_sec: 1440.0,
            read_at: String::new(),
        })
        .unwrap();
        db_a.upsert_repo_full("https://example.org/repo.json", "Repo A", "keiyoushi", "k", "manga", 1)
            .unwrap();
        db_a.upsert_external_repo(&ExternalRepoDto {
            id: "ext_demo".into(),
            name: "Ext Demo".into(),
            format: "lnreader".into(),
            url: "https://example.org/novels.json".into(),
            enabled: true,
            item_count: 5,
            added_at: String::new(),
        })
        .unwrap();
        db_a.set_setting("srcpref.anime.pkg.anime.quality", "\"1080p\"").unwrap();
        db_a.set_setting("srcpref.anime.pkg.anime.token", "\"SECRET\"").unwrap();
        db_a.upsert_work_tracker(&WorkTrackerDto {
            id: "/anime/dandadan::anilist".into(),
            work_key: "/anime/dandadan".into(),
            service_id: "anilist".into(),
            remote_title: "DAN DA DAN".into(),
            remote_id: "171018".into(),
            status: "watching".into(),
            progress: 1,
            total_units: 12,
            score: 9.0,
            started_at: String::new(),
            finished_at: String::new(),
            updated_at: String::new(),
        })
        .unwrap();
        svc_a
            .store
            .put_xp_event(
                &XpEvent {
                    event_id: "xp_ep1".into(),
                    kind: "episode".into(),
                    delta_xp: 25,
                    occurred_at_ms: 1_700_000_000_000,
                    device_id: svc_a.identity.device_id.clone(),
                },
                false,
            )
            .unwrap();

        // Create .gif and .webp profile assets and register avatar_path as the app does on upload
        let prof_a = svc_a.data_root.join("profile");
        std::fs::create_dir_all(&prof_a).unwrap();
        std::fs::write(prof_a.join("avatar.gif"), b"GIF89a-demo-avatar").unwrap();
        std::fs::write(prof_a.join("wallpaper.webp"), b"RIFF-demo-wallpaper").unwrap();
        let mut p_a = crate::profile::load_profile(&db_a);
        p_a.avatar_path = "profile/avatar.gif".into();
        crate::profile::save_profile(&db_a, p_a).unwrap();

        // Seed peer B with an existing category to verify merge preserves order
        let db_b = AppDb::open(&svc_b.db_path).unwrap();
        db_b.set_setting("library.categories", "[\"Favoritos\"]").unwrap();
        db_b.set_setting("ui.theme", "\"obsidian\"").unwrap();

        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let b_id = svc_b.identity.clone();
        let b_store = svc_b.store.clone();
        let b_code = svc_b.active_code.clone();
        let b_dbp = svc_b.db_path.clone();
        let b_dr = svc_b.data_root.clone();

        let srv = tokio::spawn(async move {
            // 1) pair, 2) first sync, 3) second sync
            let mut results = Vec::new();
            for _ in 0..3 {
                let (stream, paddr) = listener.accept().await.unwrap();
                let r = handle_sync_session(
                    stream,
                    b_store.clone(),
                    b_id.clone(),
                    b_code.clone(),
                    "B".into(),
                    "linux".into(),
                    paddr.ip().to_string(),
                    paddr.port(),
                    b_dr.clone(),
                    b_dbp.clone(),
                )
                .await;
                results.push(r);
            }
            results
        });

        let code_str = svc_b.active_code.lock().unwrap().code.clone();
        let peer = svc_a.pair_peer("127.0.0.1", addr.port(), &code_str).await.unwrap();

        let res1 = svc_a
            .execute_sync_with_peer(&peer.device_id, SyncCategorySelection::default())
            .await
            .unwrap();
        assert_eq!(res1["ok"], true);
        assert_eq!(res1["mediaTransferred"], 2);
        assert!(svc_a.db_path.with_extension("db.pre_sync.bak").is_file());

        // Second consecutive sync with zero changes must apply 0 on both AppDb and SyncStore
        let res2 = svc_a
            .execute_sync_with_peer(&peer.device_id, SyncCategorySelection::default())
            .await
            .unwrap();
        assert_eq!(res2["receivedApplied"], 0, "2nd sync initiator AppDb applied: {res2}");
        assert_eq!(res2["storeReceivedApplied"], 0, "2nd sync initiator SyncStore applied: {res2}");

        let srv_res = srv.await.unwrap();
        let (b_app_1, b_store_1) = srv_res[1].unwrap();
        let (b_app_2, b_store_2) = srv_res[2].unwrap();
        assert!(b_app_1 > 0, "1st sync responder AppDb should apply > 0");
        assert!(b_store_1 > 0, "1st sync responder SyncStore should apply > 0");
        assert_eq!(b_app_2, 0, "2nd sync responder AppDb must apply 0");
        assert_eq!(b_store_2, 0, "2nd sync responder SyncStore must apply 0");

        // Verify parity, category order merge, secret exclusion, real source_id/content_type, and media assets
        let db_b_after = AppDb::open(&svc_b.db_path).unwrap();
        let cats: Vec<String> =
            serde_json::from_str(&db_b_after.get_setting("library.categories").unwrap().unwrap()).unwrap();
        assert_eq!(cats, vec!["Favoritos", "Lendo", "Assistindo"]);
        assert_eq!(db_b_after.list_repos(None).unwrap().len(), 1);
        assert_eq!(db_b_after.list_external_repos().unwrap().len(), 1);
        assert_eq!(
            db_b_after.get_setting("srcpref.anime.pkg.anime.quality").unwrap().as_deref(),
            Some("\"1080p\"")
        );
        assert!(db_b_after.get_setting("srcpref.anime.pkg.anime.token").unwrap().is_none());
        assert_eq!(svc_b.store.total_xp().unwrap(), 25);
        assert_eq!(
            std::fs::read(svc_b.data_root.join("profile/avatar.gif")).unwrap(),
            b"GIF89a-demo-avatar"
        );
        assert_eq!(
            std::fs::read(svc_b.data_root.join("profile/wallpaper.webp")).unwrap(),
            b"RIFF-demo-wallpaper"
        );
        let delta_b = export_app_db_delta_with_store(
            &db_b_after,
            &svc_b.data_root,
            &svc_b.identity.device_id,
            1,
            &SyncCategorySelection::default(),
            Some(&svc_b.store),
        );
        assert_eq!(delta_b.work_trackers[0].work_key.content_type, ContentType::Anime);
        assert_eq!(delta_b.work_trackers[0].work_key.source_id, 42);
        assert_eq!(delta_b.progress[0].work_key.content_type, ContentType::Anime);
        assert_eq!(delta_b.progress[0].work_key.source_id, 42);

        // Verify preview_sync_diff and rollback_pre_sync_backup
        let preview = svc_a.preview_sync_diff(&peer.device_id).unwrap();
        assert_eq!(preview["hasPreSyncBackup"], true);
        assert_eq!(preview["localCounts"]["library"], 1);
        assert!(svc_a.rollback_pre_sync_backup().is_ok());
    }

    #[test]
    fn profile_sync_roundtrips_extended_fields_silences_popups_and_blocks_secrets() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db_a = AppDb::open(&tmp.path().join("a.db")).unwrap();
        let db_b = AppDb::open(&tmp.path().join("b.db")).unwrap();
        let dr_a = tmp.path().join("dr_a");
        let dr_b = tmp.path().join("dr_b");
        std::fs::create_dir_all(&dr_a).unwrap();
        std::fs::create_dir_all(&dr_b).unwrap();

        let mut prof = crate::profile::load_profile(&db_a);
        prof.display_name = "Awerkori".into();
        prof.featured_achievements = vec!["first_chapter".into()];
        prof.show_bio = false;
        prof.show_achievements = true;
        prof.gamification_enabled = true;
        crate::profile::save_profile(&db_a, prof).unwrap();
        db_a.set_setting("nox_gamification_longest_streak", "14").unwrap();
        db_a.set_setting("ui.accentPrimaryHex", "\"#7c3aed\"").unwrap();
        db_a.set_setting("ui.accentSecondaryHex", "\"#f472b6\"").unwrap();
        db_a.set_setting("feed.enabledSources", "[\"src1\"]").unwrap();
        db_a.set_setting("feed.timeoutSeconds", "60").unwrap();
        db_a.set_setting("feed.sections", "[{\"id\":\"s1\",\"mediaType\":\"manga\",\"pkgName\":\"pkg\",\"sourceId\":\"1\",\"sourceName\":\"Test\",\"kind\":\"latest\"}]").unwrap();
        db_a.set_setting("tracker.anilist.token", "\"SUPER_SECRET_DO_NOT_SYNC\"").unwrap();
        db_a.upsert_tracker_account("anilist", "AniList", "demo_user", true).unwrap();

        let mut ua = BTreeMap::new();
        ua.insert("first_chapter".to_string(), 1_700_000_000_000i64);
        crate::profile::save_unlocked_at(&db_a, &ua).unwrap();

        let sel = SyncCategorySelection::default();
        let delta = export_app_db_delta_with_store(&db_a, &dr_a, "dev_a", 1, &sel, None);
        let p = delta.profile.as_ref().expect("profile payload");
        assert_eq!(p.featured_achievements, vec!["first_chapter".to_string()]);
        assert!(!p.show_bio);
        assert_eq!(p.longest_streak, 14);
        assert_eq!(p.unlocked_at.get("first_chapter"), Some(&1_700_000_000_000));
        assert_eq!(p.connected_services_hint, vec!["AniList".to_string()]);
        let prefs = &delta.prefs.as_ref().unwrap().entries;
        assert!(prefs.contains_key("ui.accentPrimaryHex"));
        assert!(prefs.contains_key("ui.accentSecondaryHex"));
        assert!(prefs.contains_key("feed.enabledSources"));
        assert!(prefs.contains_key("feed.timeoutSeconds"));
        assert!(prefs.contains_key("feed.sections"));
        assert!(!prefs.contains_key("tracker.anilist.token"));

        let applied = apply_delta_to_app_db_with_context(&db_b, Some(&dr_b), None, &delta, &sel);
        assert!(applied >= 5);
        let prof_b = crate::profile::load_profile(&db_b);
        assert_eq!(prof_b.display_name, "Awerkori");
        assert_eq!(prof_b.featured_achievements, vec!["first_chapter".to_string()]);
        assert!(!prof_b.show_bio);
        assert_eq!(db_b.get_setting("nox_gamification_longest_streak").unwrap().as_deref(), Some("14"));
        assert_eq!(db_b.get_setting("ui.accentSecondaryHex").unwrap().as_deref(), Some("\"#f472b6\""));
        assert!(db_b.get_setting("tracker.anilist.token").unwrap().is_none());
        let hints_b: Vec<String> = serde_json::from_str(
            &db_b.get_setting("sync.remote_connected_services_hint").unwrap().unwrap(),
        )
        .unwrap();
        assert_eq!(hints_b, vec!["AniList".to_string()]);
        assert_eq!(
            crate::profile::load_unlocked_at(&db_b).get("first_chapter"),
            Some(&1_700_000_000_000)
        );
        // Secret-looking hints must be stripped cleanly
        assert!(sanitize_connected_services_hint(&["AniList".into(), "token=abc".into(), "foo:bar".into()])
            == vec!["AniList".to_string()]);
    }

    #[test]
    fn apply_delta_recomputes_chapters_read_and_handles_explicit_unread() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db = AppDb::open(&tmp.path().join("recompute.db")).unwrap();
        let key = WorkKey::new(ContentType::Manga, 0, "/sync/berserk");
        db.upsert_library_item(&LibraryItemDto {
            stable_id: key.stable_id(),
            content_type: "manga".into(),
            source_id: 0,
            url: key.normalized_url.clone(),
            title: "Berserk".into(),
            author: Some("Miura".into()),
            cover_url: None,
            original_cover_url: None,
            category: "Favoritos".into(),
            favorite: true,
            chapters_read: 0,
            chapters_total: 10,
            updated_at: chrono::Utc::now().to_rfc3339(),
        })
        .unwrap();

        let mk_prog = |url: &str, name: &str, read: bool, kind: ReadStateChange| {
            ChapterOrEpisodeProgress {
                work_key: key.clone(),
                item_url: url.into(),
                name: name.into(),
                number: 1.0,
                scanlator: Some("local".into()),
                read_or_watched: read,
                bookmark: false,
                last_page_or_ms: 10,
                total_pages_or_ms: 0,
                novel_pos: None,
                change_kind: kind,
                last_read_at_ms: 1_700_000_000_000,
                revision: RevisionMeta {
                    lamport: 1,
                    updated_at_ms: 1_700_000_000_000,
                    updated_by_device: "dev_a".into(),
                    deleted: false,
                },
            }
        };

        let sel = SyncCategorySelection::default();
        let delta_add = DeltaPayloadData {
            progress: vec![
                mk_prog("/sync/berserk/ch-1", "Cap 1", true, ReadStateChange::ExplicitMarkRead),
                mk_prog("/sync/berserk/ch-2", "Cap 2", true, ReadStateChange::ExplicitMarkRead),
                mk_prog("/sync/berserk/ch-3", "Cap 3", true, ReadStateChange::ExplicitMarkRead),
            ],
            ..Default::default()
        };
        apply_delta_to_app_db_with_context(&db, None, None, &delta_add, &sel);
        let items = db.list_library_items(Some("manga")).unwrap();
        assert_eq!(items[0].chapters_read, 3);

        let delta_unread = DeltaPayloadData {
            progress: vec![mk_prog(
                "/sync/berserk/ch-3",
                "Cap 3",
                false,
                ReadStateChange::ExplicitMarkUnreadReset,
            )],
            ..Default::default()
        };
        apply_delta_to_app_db_with_context(&db, None, None, &delta_unread, &sel);
        let items_after = db.list_library_items(Some("manga")).unwrap();
        assert_eq!(items_after[0].chapters_read, 2);
    }

    #[test]
    fn apply_delta_matches_desktop_formatted_stable_id_without_duplicating() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db = AppDb::open(&tmp.path().join("dedup.db")).unwrap();
        // Exact format written by App.svelte:504,3127
        db.upsert_library_item(&LibraryItemDto {
            stable_id: "manga:0:/sync/berserk".into(),
            content_type: "manga".into(),
            source_id: 0,
            url: "/sync/berserk".into(),
            title: "Berserk".into(),
            author: Some("Miura".into()),
            cover_url: None,
            original_cover_url: None,
            category: "Lendo".into(),
            favorite: true,
            chapters_read: 5,
            chapters_total: 380,
            updated_at: format_epoch_ms_rfc3339(1_700_000_000_000),
        })
        .unwrap();

        let key = WorkKey::new(ContentType::Manga, 0, "/sync/berserk");
        assert_ne!(key.stable_id(), "manga:0:/sync/berserk");
        let sel = SyncCategorySelection::default();
        let delta_upd = DeltaPayloadData {
            works: vec![WorkRecord {
                key: key.clone(),
                title: "Berserk Atualizado".into(),
                author: Some("Kentaro Miura".into()),
                artist: None,
                description: None,
                cover_url: None,
                custom_cover_ref: None,
                status: 0,
                favorite: true,
                category_ids: vec!["Favoritos".into()],
                genres: vec![],
                source_name: String::new(),
                source_lang: String::new(),
                revision: RevisionMeta {
                    lamport: 2,
                    updated_at_ms: 1_700_000_001_000,
                    updated_by_device: "dev_a".into(),
                    deleted: false,
                },
            }],
            ..Default::default()
        };
        apply_delta_to_app_db_with_context(&db, None, None, &delta_upd, &sel);
        let after_upd = db.list_library_items(Some("manga")).unwrap();
        assert_eq!(after_upd.len(), 1, "must not duplicate existing desktop stable_id");
        assert_eq!(after_upd[0].stable_id, "manga:0:/sync/berserk");
        assert_eq!(after_upd[0].title, "Berserk Atualizado");
        assert_eq!(after_upd[0].category, "Favoritos");
        assert_eq!(after_upd[0].chapters_read, 5);

        let delta_del = DeltaPayloadData {
            works: vec![WorkRecord {
                key,
                title: "Berserk Atualizado".into(),
                author: None,
                artist: None,
                description: None,
                cover_url: None,
                custom_cover_ref: None,
                status: 0,
                favorite: false,
                category_ids: vec![],
                genres: vec![],
                source_name: String::new(),
                source_lang: String::new(),
                revision: RevisionMeta {
                    lamport: 3,
                    updated_at_ms: 1_700_000_002_000,
                    updated_by_device: "dev_a".into(),
                    deleted: true,
                },
            }],
            ..Default::default()
        };
        apply_delta_to_app_db_with_context(&db, None, None, &delta_del, &sel);
        assert!(db.list_library_items(Some("manga")).unwrap().is_empty());
    }

    #[test]
    fn apply_delta_lww_preserves_timestamps_rejects_stale_and_restores_newer() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db = AppDb::open(&tmp.path().join("lww.db")).unwrap();
        let key = WorkKey::new(ContentType::Manga, 1, "/lww/vagabond");
        let sel = SyncCategorySelection::default();
        let mk_work = |title: &str, ms: i64, deleted: bool, dev: &str| DeltaPayloadData {
            works: vec![WorkRecord {
                key: key.clone(),
                title: title.into(),
                author: Some("Takehiko Inoue".into()),
                artist: None,
                description: None,
                cover_url: None,
                custom_cover_ref: None,
                status: 0,
                favorite: !deleted,
                category_ids: vec!["Favoritos".into()],
                genres: vec![],
                source_name: String::new(),
                source_lang: String::new(),
                revision: RevisionMeta {
                    lamport: (ms / 1000).max(1) as u64,
                    updated_at_ms: ms,
                    updated_by_device: dev.into(),
                    deleted,
                },
            }],
            ..Default::default()
        };

        // 1. Initial write preserves exact remote timestamp.
        apply_delta_to_app_db_with_context(&db, None, None, &mk_work("Vagabond", 1_735_000_010_000, false, "and_a"), &sel);
        let cur = db.list_library_items(Some("manga")).unwrap();
        assert_eq!(parse_rfc3339_ms(&cur[0].updated_at), Some(1_735_000_010_000));

        // 2. Stale rename, equal-ms replay & stale delete are ignored (out-of-order safety).
        apply_delta_to_app_db_with_context(&db, None, None, &mk_work("Stale Title", 1_735_000_005_000, false, "desk_b"), &sel);
        apply_delta_to_app_db_with_context(&db, None, None, &mk_work("Equal Ms Replay", 1_735_000_010_000, false, "desk_b"), &sel);
        apply_delta_to_app_db_with_context(&db, None, None, &mk_work("Vagabond", 1_735_000_009_000, true, "desk_b"), &sel);
        let after_stale = db.list_library_items(Some("manga")).unwrap();
        assert_eq!(after_stale.len(), 1);
        assert_eq!(after_stale[0].title, "Vagabond");
        assert_eq!(parse_rfc3339_ms(&after_stale[0].updated_at), Some(1_735_000_010_000));

        // 3. Newer delete succeeds; newer restore brings it back.
        apply_delta_to_app_db_with_context(&db, None, None, &mk_work("Vagabond", 1_735_000_020_000, true, "desk_b"), &sel);
        assert!(db.list_library_items(Some("manga")).unwrap().is_empty());
        apply_delta_to_app_db_with_context(&db, None, None, &mk_work("Vagabond Deluxe", 1_735_000_030_000, false, "and_a"), &sel);
        let restored = db.list_library_items(Some("manga")).unwrap();
        assert_eq!(restored.len(), 1);
        assert_eq!(restored[0].title, "Vagabond Deluxe");
        assert_eq!(parse_rfc3339_ms(&restored[0].updated_at), Some(1_735_000_030_000));
    }

    #[test]
    fn r206_sync_streaming_roundtrip_preserves_type_and_playback_seconds() {
        let tmp_a = tempfile::TempDir::new().unwrap();
        let tmp_b = tempfile::TempDir::new().unwrap();
        let db_a = AppDb::open(&tmp_a.path().join("a.db")).unwrap();
        let db_b = AppDb::open(&tmp_b.path().join("b.db")).unwrap();

        let wk = WorkKey::new(ContentType::Streaming, 101, "/s1");
        db_a.upsert_library_item(&LibraryItemDto {
            stable_id: wk.stable_id(),
            content_type: "streaming".into(),
            source_id: 101,
            url: "/s1".into(),
            title: "Lab Series Delta".into(),
            author: Some("Studio".into()),
            cover_url: None,
            original_cover_url: None,
            category: "Default".into(),
            favorite: true,
            chapters_read: 0,
            chapters_total: 12,
            updated_at: "2027-01-01T00:00:00Z".into(),
        })
        .unwrap();
        db_a.record_history(&HistoryEntryDto {
            content_type: "streaming".into(),
            manga_title: "Lab Series Delta".into(),
            manga_url: "/s1".into(),
            chapter_name: "Ep 1".into(),
            chapter_url: "/s1/ep/1".into(),
            source_pkg: "lab.stream".into(),
            source_id: "101".into(),
            cover_url: None,
            page_index: 0,
            position_sec: 123.5,
            duration_sec: 1500.0,
            read_at: "2027-01-01T00:05:00Z".into(),
        })
        .unwrap();

        let sel = SyncCategorySelection::default();
        let delta = export_app_db_delta(&db_a, tmp_a.path(), "dev_a", 1, &sel);
        assert_eq!(delta.works.len(), 1);
        assert_eq!(delta.works[0].key.content_type, ContentType::Streaming);
        assert_eq!(delta.progress.len(), 1);
        assert_eq!(delta.progress[0].work_key.content_type, ContentType::Streaming);
        assert_eq!(delta.progress[0].last_page_or_ms, 123_500);
        assert_eq!(delta.progress[0].total_pages_or_ms, 1_500_000);
        assert_eq!(delta.history.len(), 1);
        assert_eq!(delta.history[0].work_key.content_type, ContentType::Streaming);

        let mut only_anime_off = SyncCategorySelection::default();
        only_anime_off.progress_anime = false;
        only_anime_off.progress = false;
        assert!(!progress_matches_selection(ContentType::Streaming, &only_anime_off));
        assert!(progress_matches_selection(ContentType::Streaming, &sel));

        apply_delta_to_app_db_with_context(&db_b, None, None, &delta, &sel);
        let libs_b = db_b.list_library_items(Some("streaming")).unwrap();
        assert_eq!(libs_b.len(), 1);
        let hist_b = db_b.list_all_history(Some("streaming")).unwrap();
        assert_eq!(hist_b.len(), 1);
        assert!((hist_b[0].position_sec - 123.5).abs() < 0.01);
        assert!((hist_b[0].duration_sec - 1500.0).abs() < 0.01);
        let prog_b = db_b.list_all_chapter_progress().unwrap();
        assert_eq!(prog_b.len(), 1);
        assert_eq!(prog_b[0].content_type, "streaming");
        assert!((prog_b[0].position_sec - 123.5).abs() < 0.01);
        assert!((prog_b[0].duration_sec - 1500.0).abs() < 0.01);
    }
}
