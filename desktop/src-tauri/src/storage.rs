//! Desktop Storage & Downloads Manager (Adendo 6 — exact Android v0.4.0 / Mihon parity).
//!
//! Directory layout under `base_dir` (user-selectable, e.g. `~/Project Nox`):
//! - `downloads/<Source>/<Work>/<Chapter>` (or `<Chapter>.cbz`) — Mangás
//! - `animes/<Source>/<Work>/<Episode>` — Animes
//! - `novels/<Source>/<Work>/<Chapter>` — Light Novels
//! - `local/`, `localanime/`, `localnovel/` — Local user media
//! - `autobackup/`, `translations/`, `exports/`, `mpv/{scripts,script-opts,shaders,fonts}/`
//!
//! SECURITY GUARANTEE: Credentials (`vault/`), `tdlib_session/`, `nox_sync/`, `nox_desktop.db`,
//! `sandbox/`, and `extensions/` NEVER enter `base_dir` or `downloads_override_dir`; they remain
//! strictly inside the private application `data_root`.

use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Mutex;
use walkdir::WalkDir;
use zip::write::SimpleFileOptions;
use zip::{ZipArchive, ZipWriter};

static TEMP_NONCE: AtomicU64 = AtomicU64::new(1);
static CHAPTER_SWAP_LOCK: Mutex<()> = Mutex::new(());

struct TempCleanupGuard {
    path: PathBuf,
    active: bool,
}

impl Drop for TempCleanupGuard {
    fn drop(&mut self) {
        if !self.active {
            return;
        }
        if self.path.is_dir() {
            let _ = std::fs::remove_dir_all(&self.path);
        } else if self.path.exists() {
            let _ = std::fs::remove_file(&self.path);
        }
    }
}

const MIN_MIGRATION_HEADROOM_BYTES: u64 = 50 * 1024 * 1024;
const WRITE_PROBE_NAME: &str = ".nox_write_probe";
const CONFIG_FILE_NAME: &str = "storage_config.json";
const JOURNAL_FILE_NAME: &str = "migration_journal.json";

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum StorageState {
    Ok,
    PermissionLost,
    NotAvailable,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StorageConfig {
    pub onboarding_done: bool,
    pub base_dir: String,
    #[serde(default)]
    pub downloads_override_dir: Option<String>,
    #[serde(default)]
    pub save_as_cbz: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StorageUsageBreakdown {
    pub manga_bytes: u64,
    pub anime_bytes: u64,
    pub novel_bytes: u64,
    #[serde(default)]
    pub streaming_bytes: u64,
    pub translations_bytes: u64,
    pub backups_bytes: u64,
    pub local_bytes: u64,
    pub total_nox_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct StorageStatusDto {
    pub config: StorageConfig,
    pub recommended_default_dir: String,
    pub effective_downloads_dir: String,
    pub state: StorageState,
    pub downloads_state: StorageState,
    pub available_bytes: u64,
    pub total_disk_bytes: u64,
    pub usage: StorageUsageBreakdown,
    pub pending_journal: Option<MigrationJournal>,
    pub private_data_root: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum MigrationMode {
    MigrateMove,
    KeepPrevious,
    NewDownloadsOnly,
    IndexExisting,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MigrationJournal {
    pub target_kind: String, // "base" | "downloads"
    pub from_dir: String,
    pub to_dir: String,
    pub mode: MigrationMode,
    pub phase: String, // "copying" | "verifying" | "deleting_originals" | "done"
    pub files_copied: usize,
    pub files_verified: usize,
    pub files_deduped: usize,
    pub conflicts_renamed: usize,
    pub started_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MigrationResultDto {
    pub mode: MigrationMode,
    pub new_dir: String,
    pub files_copied: usize,
    pub files_verified: usize,
    pub files_deduped: usize,
    pub conflicts_renamed: usize,
    pub bytes_transferred: u64,
    pub originals_deleted: bool,
    pub detail: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MigrationPreviewDto {
    pub from_dir: String,
    pub to_dir: String,
    pub files_count: usize,
    pub total_bytes: u64,
    pub available_bytes: u64,
    pub enough_space: bool,
    pub conflicts_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadSidecarMeta {
    pub media_type: String,
    pub source_id: String,
    pub source_name: String,
    pub work_title: String,
    pub item_name: String,
    pub item_url: String,
    #[serde(default)]
    pub subtitle_paths: Vec<String>,
    #[serde(default)]
    pub size_bytes: u64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OfflineMediaMatch {
    pub media_type: String,
    pub path: String,
    pub item_name: String,
    pub item_url: String,
    pub size_bytes: u64,
    pub subtitle_paths: Vec<String>,
    pub is_archive: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct IndexedDownloadDto {
    pub media_type: String, // "manga" | "anime" | "novel" | "streaming"
    pub source_name: String,
    pub work_title: String,
    pub chapter_name: String,
    pub path: String,
    pub is_archive: bool,
    pub size_bytes: u64,
    pub page_count: usize,
    #[serde(default)]
    pub item_url: Option<String>,
    #[serde(default)]
    pub subtitle_paths: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct OfflinePageDto {
    pub index: usize,
    pub name: String,
    pub mime: String,
    pub data_base64: String,
}

pub fn recommended_default_base_dir() -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        if let Some(docs) = dirs::document_dir() {
            return docs.join("Project Nox");
        }
    }
    dirs::home_dir()
        .unwrap_or_else(|| PathBuf::from("."))
        .join("Project Nox")
}

/// Preserves Unicode letters, accents, and spaces while stripping OS-forbidden path characters
/// and escaping Windows reserved device names (`CON`, `PRN`, `AUX`, `NUL`, `COM1..9`, `LPT1..9`).
pub fn sanitize_segment(raw: &str) -> String {
    let cleaned: String = raw
        .chars()
        .map(|c| match c {
            '\0' | '/' | '\\' | ':' | '*' | '?' | '"' | '<' | '>' | '|' => '_',
            c if c.is_control() => '_',
            c => c,
        })
        .collect();
    let trimmed = cleaned.trim().trim_matches('.');
    let no_traversal = trimmed.replace("..", "_");
    let final_s = no_traversal.trim_end_matches(['.', ' ']).to_string();
    if final_s.is_empty() {
        return "Sem Nome".into();
    }
    let truncated: String = final_s.chars().take(120).collect();
    let stem = truncated.split('.').next().unwrap_or(&truncated).to_ascii_uppercase();
    let is_win_reserved = matches!(
        stem.as_str(),
        "CON"
            | "PRN"
            | "AUX"
            | "NUL"
            | "COM1"
            | "COM2"
            | "COM3"
            | "COM4"
            | "COM5"
            | "COM6"
            | "COM7"
            | "COM8"
            | "COM9"
            | "LPT1"
            | "LPT2"
            | "LPT3"
            | "LPT4"
            | "LPT5"
            | "LPT6"
            | "LPT7"
            | "LPT8"
            | "LPT9"
    );
    if is_win_reserved {
        format!("_{truncated}")
    } else {
        truncated
    }
}

pub fn load_config(data_root: &Path) -> StorageConfig {
    let p = data_root.join(CONFIG_FILE_NAME);
    if let Ok(raw) = std::fs::read_to_string(&p) {
        if let Ok(cfg) = serde_json::from_str::<StorageConfig>(&raw) {
            if !cfg.base_dir.trim().is_empty() {
                return cfg;
            }
        }
    }
    StorageConfig {
        onboarding_done: false,
        base_dir: recommended_default_base_dir().to_string_lossy().into_owned(),
        downloads_override_dir: None,
        save_as_cbz: false,
    }
}

pub fn save_config(data_root: &Path, cfg: &StorageConfig) -> Result<(), String> {
    std::fs::create_dir_all(data_root).map_err(|e| format!("Erro criando data_root: {e}"))?;
    let dst = data_root.join(CONFIG_FILE_NAME);
    let tmp = data_root.join(format!("{CONFIG_FILE_NAME}.tmp"));
    let json = serde_json::to_string_pretty(cfg).map_err(|e| e.to_string())?;
    std::fs::write(&tmp, json.as_bytes()).map_err(|e| format!("Erro gravando storage_config: {e}"))?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        let _ = std::fs::set_permissions(&tmp, std::fs::Permissions::from_mode(0o600));
    }
    std::fs::rename(&tmp, &dst).map_err(|e| format!("Erro renomeando storage_config: {e}"))?;
    Ok(())
}

pub fn effective_downloads_root(cfg: &StorageConfig) -> PathBuf {
    if let Some(ov) = cfg.downloads_override_dir.as_deref().filter(|s| !s.trim().is_empty()) {
        PathBuf::from(ov)
    } else {
        PathBuf::from(&cfg.base_dir).join("downloads")
    }
}

pub fn media_root_dir(cfg: &StorageConfig, media_type: &str) -> PathBuf {
    match media_type.to_ascii_lowercase().as_str() {
        "anime" => PathBuf::from(&cfg.base_dir).join("animes"),
        "novel" => PathBuf::from(&cfg.base_dir).join("novels"),
        "streaming" => PathBuf::from(&cfg.base_dir).join("streaming"),
        _ => effective_downloads_root(cfg),
    }
}

pub fn sidecar_path_for(target: &Path) -> PathBuf {
    let fname = target.file_name().and_then(|s| s.to_str()).unwrap_or("item");
    target.with_file_name(format!("{fname}.noxmeta.json"))
}

pub fn write_download_sidecar(target: &Path, meta: &DownloadSidecarMeta) {
    let sp = sidecar_path_for(target);
    if let Ok(json) = serde_json::to_string_pretty(meta) {
        let tmp = sp.with_extension("json.tmp");
        if std::fs::write(&tmp, json.as_bytes()).is_ok() {
            let _ = std::fs::rename(&tmp, &sp);
        }
    }
}

pub fn read_download_sidecar(target: &Path) -> Option<DownloadSidecarMeta> {
    let raw = std::fs::read_to_string(sidecar_path_for(target)).ok()?;
    serde_json::from_str(&raw).ok()
}

pub fn path_size_bytes(target: &Path) -> u64 {
    if target.is_file() {
        target.metadata().map(|m| m.len()).unwrap_or(0)
    } else if target.is_dir() {
        dir_size_bytes(target)
    } else {
        0
    }
}

pub fn preview_directory_migration(data_root: &Path, new_dir_raw: &str) -> Result<MigrationPreviewDto, String> {
    let cfg = load_config(data_root);
    let from = PathBuf::from(&cfg.base_dir);
    let to = PathBuf::from(new_dir_raw.trim());
    if to.as_os_str().is_empty() {
        return Err("Pasta de destino vazia.".into());
    }
    if let (Ok(cf), Ok(ct)) = (std::fs::canonicalize(&from), std::fs::canonicalize(&to)) {
        if cf != ct && (ct.starts_with(&cf) || cf.starts_with(&ct)) {
            return Err("A pasta de destino não pode ficar dentro da pasta atual nem conter a pasta atual.".into());
        }
    }
    let (avail, _) = disk_space_for(&to);
    let mut files_count = 0usize;
    let mut total_bytes = 0u64;
    let mut conflicts_count = 0usize;
    if from.is_dir() && from != to {
        for entry in WalkDir::new(&from).into_iter().filter_map(|e| e.ok()) {
            if !entry.file_type().is_file() { continue; }
            let src = entry.path();
            if src.file_name().and_then(|n| n.to_str()) == Some(WRITE_PROBE_NAME) { continue; }
            if src.extension().and_then(|e| e.to_str()) == Some("noxtmp") { continue; }
            files_count += 1;
            total_bytes += src.metadata().map(|m| m.len()).unwrap_or(0);
            if let Ok(rel) = src.strip_prefix(&from) {
                if to.join(rel).exists() {
                    conflicts_count += 1;
                }
            }
        }
    }
    let enough_space = avail == 0 || avail >= total_bytes.saturating_add(MIN_MIGRATION_HEADROOM_BYTES);
    Ok(MigrationPreviewDto {
        from_dir: from.to_string_lossy().into_owned(),
        to_dir: to.to_string_lossy().into_owned(),
        files_count,
        total_bytes,
        available_bytes: avail,
        enough_space,
        conflicts_count,
    })
}

pub fn resolve_offline_chapter_or_episode(
    cfg: &StorageConfig,
    media_type: &str,
    source_name: &str,
    work_title: &str,
    item_name: &str,
    item_url: &str,
) -> Option<OfflineMediaMatch> {
    let root = media_root_dir(cfg, media_type);
    let work_dir = root.join(sanitize_segment(source_name)).join(sanitize_segment(work_title));
    if !work_dir.is_dir() {
        return None;
    }
    let target_seg = sanitize_segment(item_name);
    let target_url = item_url.trim();
    let entries = std::fs::read_dir(&work_dir).ok()?;
    let mut name_match: Option<OfflineMediaMatch> = None;
    for ent in entries.flatten() {
        let cp = ent.path();
        let fname = ent.file_name().to_string_lossy().into_owned();
        if fname.ends_with(".noxmeta.json") || fname.ends_with(".noxtmp") || fname.starts_with('.') {
            continue;
        }
        let ext = cp.extension().and_then(|x| x.to_str()).unwrap_or("").to_ascii_lowercase();
        let is_valid = if cp.is_dir() {
            std::fs::read_dir(&cp)
                .ok()
                .map(|rd| rd.flatten().any(|f| f.path().is_file() && f.metadata().map(|m| m.len()).unwrap_or(0) > 0))
                .unwrap_or(false)
        } else if cp.is_file() {
            let sz = cp.metadata().map(|m| m.len()).unwrap_or(0);
            match ext.as_str() {
                "cbz" | "epub" => sz > 64 && std::fs::File::open(&cp).ok().and_then(|f| ZipArchive::new(f).ok()).map(|z| !z.is_empty()).unwrap_or(false),
                "mobi" | "azw" | "azw3" | "prc" => sz > 128,
                "mp4" | "mkv" | "webm" | "ts" => sz > 1024,
                "html" | "htm" | "txt" => sz > 0,
                _ => false,
            }
        } else {
            false
        };
        if !is_valid {
            continue;
        }
        let sc = read_download_sidecar(&cp);
        let sz = path_size_bytes(&cp);
        let candidate = OfflineMediaMatch {
            media_type: media_type.to_ascii_lowercase(),
            path: cp.to_string_lossy().into_owned(),
            item_name: sc.as_ref().map(|m| m.item_name.clone()).unwrap_or_else(|| {
                cp.file_stem().and_then(|s| s.to_str()).unwrap_or(&fname).to_string()
            }),
            item_url: sc.as_ref().map(|m| m.item_url.clone()).unwrap_or_default(),
            size_bytes: sz,
            subtitle_paths: sc.as_ref().map(|m| m.subtitle_paths.clone()).unwrap_or_default(),
            is_archive: cp.is_file(),
        };
        if !target_url.is_empty() && sc.as_ref().map(|m| m.item_url.trim() == target_url).unwrap_or(false) {
            return Some(candidate);
        }
        let stem = cp.file_stem().and_then(|s| s.to_str()).unwrap_or(&fname);
        if name_match.is_none() && (fname == target_seg || stem == target_seg) {
            name_match = Some(candidate);
        }
    }
    name_match
}

pub fn list_work_downloaded_chapters(
    cfg: &StorageConfig,
    media_type: &str,
    source_name: &str,
    work_title: &str,
    chapters: &[String],
) -> Vec<serde_json::Value> {
    let mut out = Vec::new();
    for ch in chapters {
        if let Some(m) = resolve_offline_chapter_or_episode(cfg, media_type, source_name, work_title, ch, "") {
            out.push(serde_json::json!({
                "chapter": ch,
                "path": m.path,
                "sizeBytes": m.size_bytes,
                "itemUrl": m.item_url,
            }));
        }
    }
    out
}

/// Deletes ONLY downloaded chapter/episode artifacts under the work folder.
/// NEVER touches `translations/`, library entries, history, or covers.
pub fn delete_chapter_downloads_batch(
    cfg: &StorageConfig,
    media_type: &str,
    source_name: &str,
    work_title: &str,
    chapters: &[String],
) -> serde_json::Value {
    let root = media_root_dir(cfg, media_type);
    let work_dir = root.join(sanitize_segment(source_name)).join(sanitize_segment(work_title));
    let mut deleted = 0u64;
    let mut freed_bytes = 0u64;
    let mut failed: Vec<String> = Vec::new();
    if work_dir.is_dir() {
        for ch in chapters {
            if let Some(m) = resolve_offline_chapter_or_episode(cfg, media_type, source_name, work_title, ch, "") {
                let p = PathBuf::from(&m.path);
                let sz = m.size_bytes;
                let rm = if p.is_dir() { std::fs::remove_dir_all(&p) } else { std::fs::remove_file(&p) };
                match rm {
                    Ok(()) => {
                        deleted += 1;
                        freed_bytes += sz;
                        let _ = std::fs::remove_file(sidecar_path_for(&p));
                        for sub in m.subtitle_paths {
                            let _ = std::fs::remove_file(sub);
                        }
                    }
                    Err(e) => failed.push(format!("{ch}: {e}")),
                }
            }
        }
    }
    serde_json::json!({
        "deletedCount": deleted,
        "freedBytes": freed_bytes,
        "failed": failed,
    })
}

pub fn ensure_android_layout(base_dir: &Path) -> Result<(), String> {
    for rel in [
        "downloads",
        "animes",
        "novels",
        "streaming",
        "local",
        "localanime",
        "localnovel",
        "localstreaming",
        "autobackup",
        "translations",
        "exports",
        "mpv/scripts",
        "mpv/script-opts",
        "mpv/shaders",
        "mpv/fonts",
    ] {
        std::fs::create_dir_all(base_dir.join(rel))
            .map_err(|e| format!("Falha criando subpasta '{rel}' em {}: {e}", base_dir.display()))?;
    }
    Ok(())
}

/// Real write-probe matching Android `StorageManager.canCreateEntry`.
/// Does NOT silently create directories under an unmounted parent path.
pub fn probe_storage_dir(path: &Path) -> StorageState {
    if path.as_os_str().is_empty() {
        return StorageState::NotAvailable;
    }
    if !path.exists() {
        return StorageState::NotAvailable;
    }
    if !path.is_dir() {
        return StorageState::NotAvailable;
    }
    let probe = path.join(WRITE_PROBE_NAME);
    let wrote = std::fs::File::create(&probe)
        .and_then(|mut f| f.write_all(b"1").and_then(|_| f.sync_all()))
        .is_ok();
    let _ = std::fs::remove_file(&probe);
    if wrote {
        StorageState::Ok
    } else {
        StorageState::PermissionLost
    }
}

pub fn dir_size_bytes(path: &Path) -> u64 {
    if !path.is_dir() {
        return 0;
    }
    WalkDir::new(path)
        .into_iter()
        .filter_map(|e| e.ok())
        .filter(|e| e.file_type().is_file())
        .filter_map(|e| e.metadata().ok().map(|m| m.len()))
        .sum()
}

#[cfg(unix)]
pub fn disk_space_for(path: &Path) -> (u64, u64) {
    use std::ffi::CString;
    let probe = if path.exists() {
        path.to_path_buf()
    } else {
        path.ancestors().find(|p| p.exists()).unwrap_or(Path::new("/")).to_path_buf()
    };
    let Ok(cpath) = CString::new(probe.to_string_lossy().as_bytes()) else {
        return (0, 0);
    };
    unsafe {
        let mut st: libc::statvfs = std::mem::zeroed();
        if libc::statvfs(cpath.as_ptr(), &mut st) == 0 {
            let avail = (st.f_bavail as u64).saturating_mul(st.f_frsize as u64);
            let total = (st.f_blocks as u64).saturating_mul(st.f_frsize as u64);
            (avail, total)
        } else {
            (0, 0)
        }
    }
}

#[cfg(target_os = "windows")]
pub fn disk_space_for(path: &Path) -> (u64, u64) {
    use std::os::windows::ffi::OsStrExt;
    let probe = if path.exists() {
        path.to_path_buf()
    } else {
        path.ancestors().find(|p| p.exists()).unwrap_or(Path::new("C:\\")).to_path_buf()
    };
    let wide: Vec<u16> = probe.as_os_str().encode_wide().chain(std::iter::once(0)).collect();
    let mut avail: u64 = 0;
    let mut total: u64 = 0;
    let mut free: u64 = 0;
    unsafe {
        if windows_sys::Win32::Storage::FileSystem::GetDiskFreeSpaceExW(
            wide.as_ptr(),
            &mut avail,
            &mut total,
            &mut free,
        ) != 0
        {
            return (avail, total);
        }
    }
    (0, 0)
}

#[cfg(not(any(unix, target_os = "windows")))]
pub fn disk_space_for(_path: &Path) -> (u64, u64) {
    (0, 0)
}

pub fn load_journal(data_root: &Path) -> Option<MigrationJournal> {
    let p = data_root.join(JOURNAL_FILE_NAME);
    let raw = std::fs::read_to_string(&p).ok()?;
    serde_json::from_str(&raw).ok()
}

fn save_journal(data_root: &Path, j: &MigrationJournal) -> Result<(), String> {
    let p = data_root.join(JOURNAL_FILE_NAME);
    let tmp = data_root.join(format!("{JOURNAL_FILE_NAME}.tmp"));
    let json = serde_json::to_string_pretty(j).map_err(|e| e.to_string())?;
    std::fs::write(&tmp, json.as_bytes()).map_err(|e| e.to_string())?;
    std::fs::rename(&tmp, &p).map_err(|e| e.to_string())?;
    Ok(())
}

fn clear_journal(data_root: &Path) {
    let _ = std::fs::remove_file(data_root.join(JOURNAL_FILE_NAME));
}

pub fn get_status(data_root: &Path) -> StorageStatusDto {
    let cfg = load_config(data_root);
    let base = PathBuf::from(&cfg.base_dir);
    let eff_dl = effective_downloads_root(&cfg);
    let state = probe_storage_dir(&base);
    let downloads_state = probe_storage_dir(&eff_dl);
    let (avail, total) = disk_space_for(&eff_dl);

    let manga_bytes = dir_size_bytes(&eff_dl);
    let anime_bytes = dir_size_bytes(&base.join("animes"));
    let novel_bytes = dir_size_bytes(&base.join("novels"));
    let streaming_bytes = dir_size_bytes(&base.join("streaming"));
    let translations_bytes = dir_size_bytes(&base.join("translations"));
    let backups_bytes = dir_size_bytes(&base.join("autobackup"));
    let local_bytes = dir_size_bytes(&base.join("local"))
        + dir_size_bytes(&base.join("localanime"))
        + dir_size_bytes(&base.join("localnovel"));

    let pending_journal = load_journal(data_root).filter(|j| j.phase != "done");

    StorageStatusDto {
        config: cfg,
        recommended_default_dir: recommended_default_base_dir().to_string_lossy().into_owned(),
        effective_downloads_dir: eff_dl.to_string_lossy().into_owned(),
        state,
        downloads_state,
        available_bytes: avail,
        total_disk_bytes: total,
        usage: StorageUsageBreakdown {
            manga_bytes,
            anime_bytes,
            novel_bytes,
            streaming_bytes,
            translations_bytes,
            backups_bytes,
            local_bytes,
            total_nox_bytes: manga_bytes
                + anime_bytes
                + novel_bytes
                + streaming_bytes
                + translations_bytes
                + backups_bytes
                + local_bytes,
        },
        pending_journal,
        private_data_root: data_root.to_string_lossy().into_owned(),
    }
}

fn sha256_file(path: &Path) -> Result<String, String> {
    let mut f = std::fs::File::open(path).map_err(|e| format!("Erro abrindo {}: {e}", path.display()))?;
    let mut h = Sha256::new();
    let mut buf = [0u8; 64 * 1024];
    loop {
        let n = f.read(&mut buf).map_err(|e| e.to_string())?;
        if n == 0 {
            break;
        }
        h.update(&buf[..n]);
    }
    Ok(hex::encode(h.finalize()))
}

fn conflict_path(dst: &Path) -> PathBuf {
    let parent = dst.parent().unwrap_or(Path::new("."));
    let stem = dst.file_stem().and_then(|s| s.to_str()).unwrap_or("arquivo");
    let ext = dst.extension().and_then(|s| s.to_str()).unwrap_or("");
    for i in 1..=999 {
        let name = if ext.is_empty() {
            if i == 1 {
                format!("{stem} (conflito)")
            } else {
                format!("{stem} (conflito {i})")
            }
        } else if i == 1 {
            format!("{stem} (conflito).{ext}")
        } else {
            format!("{stem} (conflito {i}).{ext}")
        };
        let cand = parent.join(name);
        if !cand.exists() {
            return cand;
        }
    }
    parent.join(format!("{stem}_conflito"))
}

/// Safely migrates files from `from_dir` to `to_dir` using copy -> SHA-256 verify -> optional delete.
/// Never deletes ANY original before ALL files in the batch pass integrity verification.
pub fn change_directory(
    data_root: &Path,
    target_kind: &str,
    new_dir_raw: &str,
    mode: MigrationMode,
) -> Result<MigrationResultDto, String> {
    let new_dir = PathBuf::from(new_dir_raw.trim());
    if new_dir.as_os_str().is_empty() {
        return Err("Caminho de destino vazio.".into());
    }
    let state = probe_storage_dir(&new_dir);
    if state != StorageState::Ok {
        return Err(format!(
            "Diretório indisponível ou sem permissão de escrita: {}",
            new_dir.display()
        ));
    }

    let mut cfg = load_config(data_root);
    let old_dir = if target_kind == "downloads" {
        effective_downloads_root(&cfg)
    } else {
        PathBuf::from(&cfg.base_dir)
    };
    if let (Ok(cf), Ok(ct)) = (std::fs::canonicalize(&old_dir), std::fs::canonicalize(&new_dir)) {
        if cf != ct && (ct.starts_with(&cf) || cf.starts_with(&ct)) {
            return Err("A pasta de destino não pode ficar dentro da pasta atual nem conter a pasta atual.".into());
        }
    }

    if target_kind == "base" {
        ensure_android_layout(&new_dir)?;
    }

    if mode != MigrationMode::MigrateMove || old_dir == new_dir || !old_dir.is_dir() {
        if target_kind == "downloads" {
            cfg.downloads_override_dir = Some(new_dir.to_string_lossy().into_owned());
        } else {
            cfg.base_dir = new_dir.to_string_lossy().into_owned();
        }
        cfg.onboarding_done = true;
        save_config(data_root, &cfg)?;
        let indexed_count = index_existing_downloads(&cfg).len();
        return Ok(MigrationResultDto {
            mode,
            new_dir: new_dir.to_string_lossy().into_owned(),
            files_copied: 0,
            files_verified: 0,
            files_deduped: 0,
            conflicts_renamed: 0,
            bytes_transferred: 0,
            originals_deleted: false,
            detail: match mode {
                MigrationMode::KeepPrevious => "Novo diretório ativo. Arquivos anteriores mantidos intactos.".into(),
                MigrationMode::NewDownloadsOnly => "Novos downloads usarão o novo diretório.".into(),
                MigrationMode::IndexExisting => format!("Diretório reconhecido ({indexed_count} downloads indexados)."),
                MigrationMode::MigrateMove => "Diretório atualizado.".into(),
            },
        });
    }

    // Pre-flight space check
    let needed = dir_size_bytes(&old_dir);
    let (avail, _) = disk_space_for(&new_dir);
    if avail > 0 && avail < needed.saturating_add(MIN_MIGRATION_HEADROOM_BYTES) {
        return Err(format!(
            "Espaço insuficiente no destino: necessário ~{} MB (+50 MB margem), disponível {} MB.",
            needed / (1024 * 1024),
            avail / (1024 * 1024)
        ));
    }

    let mut journal = MigrationJournal {
        target_kind: target_kind.into(),
        from_dir: old_dir.to_string_lossy().into_owned(),
        to_dir: new_dir.to_string_lossy().into_owned(),
        mode,
        phase: "copying".into(),
        files_copied: 0,
        files_verified: 0,
        files_deduped: 0,
        conflicts_renamed: 0,
        started_at: chrono::Utc::now().to_rfc3339(),
    };
    save_journal(data_root, &journal)?;

    let mut verified_originals: Vec<PathBuf> = Vec::new();
    let mut bytes_transferred = 0u64;

    for entry in WalkDir::new(&old_dir).into_iter().filter_map(|e| e.ok()) {
        if !entry.file_type().is_file() {
            continue;
        }
        let src = entry.path();
        if src.file_name().and_then(|n| n.to_str()) == Some(WRITE_PROBE_NAME) {
            continue;
        }
        if src.extension().and_then(|e| e.to_str()) == Some("noxtmp") {
            continue;
        }
        let Ok(rel) = src.strip_prefix(&old_dir) else {
            continue;
        };
        let mut dst = new_dir.join(rel);
        if let Some(parent) = dst.parent() {
            std::fs::create_dir_all(parent).map_err(|e| format!("Falha criando pasta destino: {e}"))?;
        }
        let src_sha = sha256_file(src)?;
        if dst.is_file() {
            let dst_sha = sha256_file(&dst)?;
            if dst_sha == src_sha {
                journal.files_deduped += 1;
                journal.files_verified += 1;
                verified_originals.push(src.to_path_buf());
                continue;
            }
            dst = conflict_path(&dst);
            journal.conflicts_renamed += 1;
        }
        let tmp = dst.with_extension(format!(
            "{}noxtmp",
            dst.extension().map(|e| format!("{}.", e.to_string_lossy())).unwrap_or_default()
        ));
        std::fs::copy(src, &tmp).map_err(|e| format!("Erro copiando {}: {e}", src.display()))?;
        let tmp_sha = sha256_file(&tmp)?;
        if tmp_sha != src_sha {
            let _ = std::fs::remove_file(&tmp);
            return Err(format!("Falha de integridade SHA-256 em {}; originais preservados.", src.display()));
        }
        std::fs::rename(&tmp, &dst).map_err(|e| format!("Erro finalizando {}: {e}", dst.display()))?;
        bytes_transferred += src.metadata().map(|m| m.len()).unwrap_or(0);
        journal.files_copied += 1;
        journal.files_verified += 1;
        verified_originals.push(src.to_path_buf());
    }

    journal.phase = "deleting_originals".into();
    save_journal(data_root, &journal)?;

    // ALL copies passed SHA-256 verification — safe to remove verified originals now.
    for orig in &verified_originals {
        let _ = std::fs::remove_file(orig);
    }

    if target_kind == "downloads" {
        cfg.downloads_override_dir = Some(new_dir.to_string_lossy().into_owned());
    } else {
        cfg.base_dir = new_dir.to_string_lossy().into_owned();
    }
    cfg.onboarding_done = true;
    save_config(data_root, &cfg)?;

    journal.phase = "done".into();
    clear_journal(data_root);

    Ok(MigrationResultDto {
        mode,
        new_dir: new_dir.to_string_lossy().into_owned(),
        files_copied: journal.files_copied,
        files_verified: journal.files_verified,
        files_deduped: journal.files_deduped,
        conflicts_renamed: journal.conflicts_renamed,
        bytes_transferred,
        originals_deleted: true,
        detail: format!(
            "Migração concluída com verificação SHA-256 ({} copiados, {} deduplicados, {} conflitos preservados).",
            journal.files_copied, journal.files_deduped, journal.conflicts_renamed
        ),
    })
}

/// Cleans leftover `.noxtmp` partial files and resolves any interrupted migration journal safely.
/// Originals are NEVER deleted during recovery.
pub fn recover_interrupted_migration(data_root: &Path) -> Result<String, String> {
    let mut cleaned = 0usize;
    if let Some(j) = load_journal(data_root) {
        let to = PathBuf::from(&j.to_dir);
        if to.is_dir() {
            for e in WalkDir::new(&to).into_iter().filter_map(|x| x.ok()) {
                if e.file_type().is_file()
                    && e.path().extension().and_then(|x| x.to_str()) == Some("noxtmp")
                {
                    if std::fs::remove_file(e.path()).is_ok() {
                        cleaned += 1;
                    }
                }
            }
        }
        clear_journal(data_root);
        return Ok(format!(
            "Recuperação concluída: {cleaned} arquivo(s) parcial(is) removido(s); originais em '{}' preservados.",
            j.from_dir
        ));
    }
    Ok("Nenhuma migração interrompida encontrada.".into())
}

/// Saves downloaded chapter pages directly in human-accessible Android folder layout:
/// `<downloads_root>/<Source>/<Work>/<Chapter>/001.<ext>` OR `<Chapter>.cbz`.
pub fn save_chapter_pages(
    cfg: &StorageConfig,
    media_type: &str,
    source_name: &str,
    work_title: &str,
    chapter_name: &str,
    pages: &[(String, Vec<u8>)],
    save_as_cbz: bool,
) -> Result<PathBuf, String> {
    if pages.is_empty() {
        return Err("Nenhuma página para salvar.".into());
    }
    for (idx, (_, bytes)) in pages.iter().enumerate() {
        if bytes.is_empty() {
            return Err(format!("Página {} está vazia e não pode ser salva.", idx + 1));
        }
    }

    let root = match media_type.to_lowercase().as_str() {
        "anime" => PathBuf::from(&cfg.base_dir).join("animes"),
        "novel" => PathBuf::from(&cfg.base_dir).join("novels"),
        _ => effective_downloads_root(cfg),
    };
    let work_dir = root
        .join(sanitize_segment(source_name))
        .join(sanitize_segment(work_title));
    std::fs::create_dir_all(&work_dir).map_err(|e| format!("Erro criando pasta da obra: {e}"))?;
    let ch_seg = sanitize_segment(chapter_name);
    let pid = std::process::id();
    let nonce = TEMP_NONCE.fetch_add(1, Ordering::Relaxed);

    if save_as_cbz {
        let dst = work_dir.join(format!("{ch_seg}.cbz"));
        let tmp = work_dir.join(format!("{ch_seg}.cbz.noxtmp.{pid}.{nonce}"));
        let mut guard = TempCleanupGuard { path: tmp.clone(), active: true };
        let f = std::fs::File::create(&tmp).map_err(|e| e.to_string())?;
        let mut zw = ZipWriter::new(f);
        let opts = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
        for (idx, (ext, bytes)) in pages.iter().enumerate() {
            let entry_name = format!("{:03}.{}", idx + 1, ext.trim_start_matches('.'));
            zw.start_file(entry_name, opts).map_err(|e| e.to_string())?;
            zw.write_all(bytes).map_err(|e| e.to_string())?;
        }
        let mut f = zw.finish().map_err(|e| e.to_string())?;
        f.flush().map_err(|e| e.to_string())?;
        f.sync_all().map_err(|e| e.to_string())?;
        drop(f);
        std::fs::rename(&tmp, &dst).map_err(|e| e.to_string())?;
        guard.active = false;
        Ok(dst)
    } else {
        let ch_dir = work_dir.join(&ch_seg);
        let tmp_dir = work_dir.join(format!("{ch_seg}.noxtmp.{pid}.{nonce}"));
        std::fs::create_dir_all(&tmp_dir).map_err(|e| e.to_string())?;
        let mut tmp_guard = TempCleanupGuard { path: tmp_dir.clone(), active: true };
        for (idx, (ext, bytes)) in pages.iter().enumerate() {
            let fname = format!("{:03}.{}", idx + 1, ext.trim_start_matches('.'));
            let p = tmp_dir.join(&fname);
            let mut f = std::fs::File::create(&p).map_err(|e| e.to_string())?;
            f.write_all(bytes).map_err(|e| e.to_string())?;
            f.flush().map_err(|e| e.to_string())?;
            let _ = f.sync_all();
        }
        let _swap_guard = CHAPTER_SWAP_LOCK
            .lock()
            .unwrap_or_else(|e| e.into_inner());
        if ch_dir.exists() {
            let old_tmp = work_dir.join(format!("{ch_seg}.noxold.{pid}.{nonce}"));
            let mut old_guard = TempCleanupGuard { path: old_tmp.clone(), active: false };
            std::fs::rename(&ch_dir, &old_tmp)
                .map_err(|e| format!("Falha ao preparar substituição da pasta do capítulo: {e}"))?;
            old_guard.active = true;
            if let Err(e) = std::fs::rename(&tmp_dir, &ch_dir) {
                let _ = std::fs::rename(&old_tmp, &ch_dir);
                old_guard.active = false;
                return Err(format!("Falha ao substituir pasta do capítulo: {e}"));
            }
            tmp_guard.active = false;
        } else {
            std::fs::rename(&tmp_dir, &ch_dir).map_err(|e| e.to_string())?;
            tmp_guard.active = false;
        }
        Ok(ch_dir)
    }
}

fn is_media_ext(ext: &str) -> bool {
    matches!(
        ext.to_ascii_lowercase().as_str(),
        "jpg" | "jpeg" | "png" | "webp" | "avif" | "gif"
    )
}

fn mime_for_ext(ext: &str) -> &'static str {
    match ext.to_ascii_lowercase().as_str() {
        "png" => "image/png",
        "webp" => "image/webp",
        "gif" => "image/gif",
        "avif" => "image/avif",
        _ => "image/jpeg",
    }
}

/// Scans `downloads/`, `animes/`, and `novels/` recognizing folders, `.cbz`, `.epub`, `.mp4`, `.mkv`.
pub fn index_existing_downloads(cfg: &StorageConfig) -> Vec<IndexedDownloadDto> {
    let mut out = Vec::new();
    let roots = [
        ("manga", effective_downloads_root(cfg)),
        ("anime", PathBuf::from(&cfg.base_dir).join("animes")),
        ("novel", PathBuf::from(&cfg.base_dir).join("novels")),
        ("streaming", PathBuf::from(&cfg.base_dir).join("streaming")),
    ];
    for (mtype, root) in roots {
        if !root.is_dir() {
            continue;
        }
        let Ok(sources) = std::fs::read_dir(&root) else { continue };
        for s_ent in sources.flatten() {
            if !s_ent.path().is_dir() { continue; }
            let source_name = s_ent.file_name().to_string_lossy().into_owned();
            let Ok(works) = std::fs::read_dir(s_ent.path()) else { continue };
            for w_ent in works.flatten() {
                if !w_ent.path().is_dir() { continue; }
                let work_title = w_ent.file_name().to_string_lossy().into_owned();
                let Ok(chapters) = std::fs::read_dir(w_ent.path()) else { continue };
                for c_ent in chapters.flatten() {
                    let cp = c_ent.path();
                    let cname = c_ent.file_name().to_string_lossy().into_owned();
                    if cname.ends_with(".noxmeta.json") || cname.ends_with(".noxtmp") || cname.starts_with('.') {
                        continue;
                    }
                    if cp.is_dir() {
                        let mut count = 0usize;
                        let mut bytes = 0u64;
                        if let Ok(files) = std::fs::read_dir(&cp) {
                            for fe in files.flatten() {
                                let ext = fe.path().extension().and_then(|x| x.to_str()).unwrap_or("").to_string();
                                if fe.path().is_file() && is_media_ext(&ext) {
                                    count += 1;
                                    bytes += fe.metadata().map(|m| m.len()).unwrap_or(0);
                                }
                            }
                        }
                        if count > 0 {
                            let sc = read_download_sidecar(&cp);
                            out.push(IndexedDownloadDto {
                                media_type: mtype.into(),
                                source_name: source_name.clone(),
                                work_title: work_title.clone(),
                                chapter_name: sc.as_ref().map(|m| m.item_name.clone()).unwrap_or(cname),
                                path: cp.to_string_lossy().into_owned(),
                                is_archive: false,
                                size_bytes: bytes,
                                page_count: count,
                                item_url: sc.as_ref().map(|m| m.item_url.clone()).filter(|s| !s.is_empty()),
                                subtitle_paths: sc.as_ref().map(|m| m.subtitle_paths.clone()).unwrap_or_default(),
                            });
                        }
                    } else if cp.is_file() {
                        let ext = cp.extension().and_then(|x| x.to_str()).unwrap_or("").to_ascii_lowercase();
                        if matches!(ext.as_str(), "cbz" | "epub" | "mobi" | "azw" | "azw3" | "prc" | "txt" | "html" | "htm" | "mp4" | "mkv" | "webm" | "ts") {
                            let bytes = cp.metadata().map(|m| m.len()).unwrap_or(0);
                            let page_count = if ext == "cbz" {
                                std::fs::File::open(&cp)
                                    .ok()
                                    .and_then(|f| ZipArchive::new(f).ok())
                                    .map(|z| z.len())
                                    .unwrap_or(0)
                            } else {
                                1
                            };
                            let sc = read_download_sidecar(&cp);
                            out.push(IndexedDownloadDto {
                                media_type: mtype.into(),
                                source_name: source_name.clone(),
                                work_title: work_title.clone(),
                                chapter_name: sc.as_ref().map(|m| m.item_name.clone()).unwrap_or(cname),
                                path: cp.to_string_lossy().into_owned(),
                                is_archive: true,
                                size_bytes: bytes,
                                page_count,
                                item_url: sc.as_ref().map(|m| m.item_url.clone()).filter(|s| !s.is_empty()),
                                subtitle_paths: sc.as_ref().map(|m| m.subtitle_paths.clone()).unwrap_or_default(),
                            });
                        }
                    }
                }
            }
        }
    }
    out.sort_by(|a, b| {
        nox_core_domain::natural_cmp(&a.work_title, &b.work_title)
            .then_with(|| nox_core_domain::natural_cmp(&a.chapter_name, &b.chapter_name))
    });
    out
}

pub fn read_offline_chapter_pages(path_raw: &str) -> Result<Vec<OfflinePageDto>, String> {
    let p = Path::new(path_raw);
    if !p.exists() {
        return Err(format!("Capítulo offline não encontrado: {}", p.display()));
    }
    let ext_low = p.extension().and_then(|e| e.to_str()).unwrap_or("").to_ascii_lowercase();
    if p.is_file() && matches!(ext_low.as_str(), "cbz" | "zip") {
        let f = std::fs::File::open(p).map_err(|e| e.to_string())?;
        let mut zip = ZipArchive::new(f).map_err(|e| format!("Arquivo CBZ/ZIP inválido: {e}"))?;
        let mut names = Vec::new();
        for i in 0..zip.len() {
            if let Ok(e) = zip.by_index(i) {
                let n = e.name().to_string();
                let ext = Path::new(&n).extension().and_then(|x| x.to_str()).unwrap_or("");
                if !e.is_dir() && is_media_ext(ext) && !n.contains("..") && !n.starts_with('/') && !n.contains('\\') {
                    names.push(n);
                }
            }
        }
        names.sort_by(|a, b| nox_core_domain::natural_cmp(a, b));
        let mut pages = Vec::with_capacity(names.len());
        for (idx, n) in names.into_iter().enumerate() {
            let mut e = zip.by_name(&n).map_err(|e| e.to_string())?;
            let mut buf = Vec::new();
            e.read_to_end(&mut buf).map_err(|e| e.to_string())?;
            let ext = Path::new(&n).extension().and_then(|x| x.to_str()).unwrap_or("jpg");
            pages.push(OfflinePageDto {
                index: idx,
                name: n.clone(),
                mime: mime_for_ext(ext).into(),
                data_base64: B64.encode(buf),
            });
        }
        return Ok(pages);
    }
    if p.is_dir() {
        let mut files = Vec::new();
        for ent in std::fs::read_dir(p).map_err(|e| e.to_string())?.flatten() {
            let fp = ent.path();
            let ext = fp.extension().and_then(|x| x.to_str()).unwrap_or("").to_string();
            if fp.is_file() && is_media_ext(&ext) {
                files.push(fp);
            }
        }
        files.sort_by(|a, b| {
            nox_core_domain::natural_cmp(
                &a.file_name().unwrap_or_default().to_string_lossy(),
                &b.file_name().unwrap_or_default().to_string_lossy(),
            )
        });
        let mut pages = Vec::with_capacity(files.len());
        for (idx, fp) in files.into_iter().enumerate() {
            let buf = std::fs::read(&fp).map_err(|e| e.to_string())?;
            let ext = fp.extension().and_then(|x| x.to_str()).unwrap_or("jpg");
            pages.push(OfflinePageDto {
                index: idx,
                name: fp.file_name().unwrap_or_default().to_string_lossy().into_owned(),
                mime: mime_for_ext(ext).into(),
                data_base64: B64.encode(buf),
            });
        }
        return Ok(pages);
    }
    Err("Formato offline não suportado para leitura de páginas.".into())
}

const MAX_OFFLINE_NOVEL_BYTES: u64 = 32 * 1024 * 1024;

fn decode_basic_html_entities(s: &str) -> String {
    let mut out = s
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")
        .replace("&nbsp;", " ")
        .replace("&#160;", " ");
    // Numeric decimal entities &#NNN;
    let mut idx = 0;
    while let Some(rel) = out[idx..].find("&#") {
        let start = idx + rel;
        let Some(semi_rel) = out[start..].find(';') else { break };
        let end = start + semi_rel;
        if end - start > 10 {
            idx = start + 2;
            continue;
        }
        let body = &out[start + 2..end];
        let parsed = if let Some(hex) = body.strip_prefix('x').or_else(|| body.strip_prefix('X')) {
            u32::from_str_radix(hex, 16).ok()
        } else {
            body.parse::<u32>().ok()
        };
        if let Some(ch) = parsed.and_then(char::from_u32) {
            let mut buf = [0u8; 4];
            let rep = ch.encode_utf8(&mut buf);
            out.replace_range(start..=end, rep);
            idx = start + rep.len();
        } else {
            idx = end + 1;
        }
    }
    out
}

fn novel_html_to_plain_text(raw: &str) -> String {
    let clean = crate::local_source::sanitize_novel_html(raw);
    let mut buf = String::with_capacity(clean.len());
    let chars: Vec<char> = clean.chars().collect();
    let mut i = 0;
    while i < chars.len() {
        if chars[i] == '<' {
            if let Some(end_rel) = chars[i + 1..].iter().position(|&c| c == '>') {
                let tag_raw: String = chars[i + 1..i + 1 + end_rel].iter().collect();
                let tag = tag_raw.trim().to_ascii_lowercase();
                let tag_name = tag
                    .trim_start_matches('/')
                    .split(|c: char| c.is_whitespace() || c == '/')
                    .next()
                    .unwrap_or("");
                let is_block = matches!(
                    tag_name,
                    "p" | "br" | "div" | "h1" | "h2" | "h3" | "h4" | "h5" | "h6" | "li" | "blockquote" | "hr"
                );
                if is_block && (tag.starts_with('/') || tag_name == "br" || tag_name == "hr") {
                    buf.push_str("\n\n");
                }
                i += end_rel + 2;
                continue;
            }
        }
        buf.push(chars[i]);
        i += 1;
    }
    let decoded = decode_basic_html_entities(&buf).replace("\r\n", "\n").replace('\r', "\n");
    let mut paragraphs = Vec::new();
    for line in decoded.split('\n') {
        let trimmed = line.trim();
        if !trimmed.is_empty() {
            paragraphs.push(trimmed.to_string());
        }
    }
    paragraphs.join("\n\n")
}

fn extract_xml_attr(tag: &str, attr: &str) -> Option<String> {
    let needle = format!("{attr}=");
    let lower = tag.to_ascii_lowercase();
    let pos = lower.find(&needle)?;
    let rest = tag[pos + needle.len()..].trim_start();
    let quote = rest.chars().next()?;
    if quote != '"' && quote != '\'' {
        return None;
    }
    let inner = &rest[1..];
    let end = inner.find(quote)?;
    Some(inner[..end].to_string())
}

fn resolve_epub_relative(base_dir: &str, href: &str) -> String {
    let clean_href = href.split('#').next().unwrap_or(href).trim();
    let joined = if base_dir.is_empty() || clean_href.starts_with('/') {
        clean_href.trim_start_matches('/').to_string()
    } else {
        format!("{}/{clean_href}", base_dir.trim_end_matches('/'))
    };
    let mut parts: Vec<&str> = Vec::new();
    for seg in joined.split('/') {
        if seg.is_empty() || seg == "." {
            continue;
        }
        if seg == ".." {
            parts.pop();
        } else {
            parts.push(seg);
        }
    }
    parts.join("/")
}

fn extract_epub_spine_order(archive_path: &Path, entries: &[String]) -> Vec<String> {
    let mut ordered = Vec::new();
    let entry_set: std::collections::HashSet<&str> = entries.iter().map(|s| s.as_str()).collect();
    if entry_set.contains("META-INF/container.xml") {
        if let Ok(cbytes) = crate::local_source::read_archive_entry_safe(archive_path, "META-INF/container.xml") {
            let cxml = String::from_utf8_lossy(&cbytes);
            if let Some(root_pos) = cxml.to_ascii_lowercase().find("<rootfile") {
                if let Some(gt) = cxml[root_pos..].find('>') {
                    let root_tag = &cxml[root_pos..=root_pos + gt];
                    if let Some(opf_path) = extract_xml_attr(root_tag, "full-path") {
                        let opf_dir = opf_path.rsplit_once('/').map(|(d, _)| d).unwrap_or("");
                        if let Ok(obytes) = crate::local_source::read_archive_entry_safe(archive_path, &opf_path) {
                            let oxml = String::from_utf8_lossy(&obytes);
                            let mut manifest: std::collections::HashMap<String, String> = std::collections::HashMap::new();
                            let mut scan = 0;
                            let olow = oxml.to_ascii_lowercase();
                            while let Some(rel) = olow[scan..].find("<item") {
                                let start = scan + rel;
                                let after = olow.as_bytes().get(start + 5).copied().unwrap_or(b' ');
                                if !(after.is_ascii_whitespace() || after == b'>' || after == b'/') {
                                    scan = start + 5;
                                    continue;
                                }
                                let Some(gt_rel) = oxml[start..].find('>') else { break };
                                let tag = &oxml[start..=start + gt_rel];
                                if let (Some(id), Some(href)) = (extract_xml_attr(tag, "id"), extract_xml_attr(tag, "href")) {
                                    let resolved = resolve_epub_relative(opf_dir, &href);
                                    if entry_set.contains(resolved.as_str()) {
                                        manifest.insert(id, resolved);
                                    }
                                }
                                scan = start + gt_rel + 1;
                            }
                            let mut sscan = 0;
                            while let Some(rel) = olow[sscan..].find("<itemref") {
                                let start = sscan + rel;
                                let Some(gt_rel) = oxml[start..].find('>') else { break };
                                let tag = &oxml[start..=start + gt_rel];
                                if let Some(idref) = extract_xml_attr(tag, "idref") {
                                    if let Some(target) = manifest.get(&idref) {
                                        let low_t = target.to_ascii_lowercase();
                                        if low_t.ends_with(".xhtml") || low_t.ends_with(".html") || low_t.ends_with(".htm") {
                                            ordered.push(target.clone());
                                        }
                                    }
                                }
                                sscan = start + gt_rel + 1;
                            }
                        }
                    }
                }
            }
        }
    }
    if ordered.is_empty() {
        let mut fallback: Vec<String> = entries
            .iter()
            .filter(|e| {
                let low = e.to_ascii_lowercase();
                low.ends_with(".xhtml") || low.ends_with(".html") || low.ends_with(".htm")
            })
            .cloned()
            .collect();
        fallback.sort();
        let filtered: Vec<String> = fallback
            .iter()
            .filter(|e| {
                let name = Path::new(e.as_str())
                    .file_name()
                    .and_then(|n| n.to_str())
                    .unwrap_or("")
                    .to_ascii_lowercase();
                !matches!(name.as_str(), "nav.xhtml" | "toc.xhtml" | "nav.html" | "toc.html")
            })
            .cloned()
            .collect();
        ordered = if filtered.is_empty() { fallback } else { filtered };
    }
    ordered
}

pub fn read_offline_novel_text(path_raw: &str) -> Result<String, String> {
    let p = Path::new(path_raw);
    if !p.exists() || !p.is_file() {
        return Err(format!("Arquivo offline da novel não encontrado: {}", p.display()));
    }
    let meta = std::fs::metadata(p).map_err(|e| format!("Erro lendo metadados: {e}"))?;
    let ext = p
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_ascii_lowercase();
    if !matches!(ext.as_str(), "mobi" | "azw" | "azw3" | "prc") && meta.len() > MAX_OFFLINE_NOVEL_BYTES {
        return Err("Arquivo da novel excede o limite de segurança (32 MiB).".into());
    }
    match ext.as_str() {
        "mobi" | "azw" | "azw3" | "prc" => {
            let cache_root = dirs::data_dir()
                .unwrap_or_else(std::env::temp_dir)
                .join("project-nox-desktop")
                .join("ebook_cache");
            let book = nox_core_ebook::inspect_ebook(p, &cache_root).map_err(|e| e.to_string())?;
            let mut parts = Vec::with_capacity(book.chapter_count.min(300));
            let mut total_bytes = 0usize;
            for idx in 0..book.chapter_count {
                let ch = nox_core_ebook::load_ebook_chapter(p, idx, &cache_root).map_err(|e| e.to_string())?;
                total_bytes = total_bytes.saturating_add(ch.text.len());
                if total_bytes as u64 > MAX_OFFLINE_NOVEL_BYTES {
                    break;
                }
                if !ch.text.trim().is_empty() {
                    parts.push(ch.text);
                }
            }
            if parts.is_empty() {
                return Err("O livro não possui texto legível.".into());
            }
            Ok(parts.join("\n\n---\n\n"))
        }
        "txt" => {
            let bytes = std::fs::read(p).map_err(|e| format!("Erro lendo TXT: {e}"))?;
            Ok(String::from_utf8_lossy(&bytes).replace("\r\n", "\n").replace('\r', "\n"))
        }
        "html" | "htm" => {
            let bytes = std::fs::read(p).map_err(|e| format!("Erro lendo HTML: {e}"))?;
            let raw = String::from_utf8_lossy(&bytes);
            Ok(novel_html_to_plain_text(&raw))
        }
        "epub" => {
            let entries = crate::local_source::list_archive_entries_safe(p)?;
            let chapters = extract_epub_spine_order(p, &entries);
            if chapters.is_empty() {
                return Err("Nenhum capítulo HTML/XHTML encontrado dentro do EPUB.".into());
            }
            let mut parts = Vec::with_capacity(chapters.len());
            let mut total_bytes = 0usize;
            for ch in chapters {
                let bytes = crate::local_source::read_archive_entry_safe(p, &ch)?;
                total_bytes = total_bytes.saturating_add(bytes.len());
                if total_bytes as u64 > MAX_OFFLINE_NOVEL_BYTES {
                    break;
                }
                let txt = novel_html_to_plain_text(&String::from_utf8_lossy(&bytes));
                if !txt.trim().is_empty() {
                    parts.push(txt);
                }
            }
            if parts.is_empty() {
                return Err("O arquivo EPUB não possui texto legível.".into());
            }
            Ok(parts.join("\n\n---\n\n"))
        }
        _ => Err(format!("Formato offline de novel não suportado: .{ext}")),
    }
}

pub async fn pick_folder_native(title: &str, initial_dir: Option<&str>) -> Option<String> {
    let title_owned = title.to_string();
    let init_owned = initial_dir.map(|s| s.to_string());
    tokio::task::spawn_blocking(move || {
        #[cfg(target_os = "linux")]
        {
            // Try zenity (GNOME/GTK/Hyprland/XFCE), then kdialog (KDE), keeping zero GTK3 crate conflict.
            let mut z = std::process::Command::new("zenity");
            z.args(["--file-selection", "--directory", "--title", &title_owned]);
            if let Some(d) = init_owned.as_deref().filter(|s| Path::new(s).exists()) {
                z.arg(format!("--filename={}/", d.trim_end_matches('/')));
            }
            if let Ok(out) = z.output() {
                if out.status.success() {
                    let s = String::from_utf8_lossy(&out.stdout).trim().to_string();
                    if !s.is_empty() {
                        return Some(s);
                    }
                }
            }
            let mut k = std::process::Command::new("kdialog");
            k.arg("--getexistingdirectory");
            k.arg(init_owned.as_deref().unwrap_or("."));
            k.args(["--title", &title_owned]);
            if let Ok(out) = k.output() {
                if out.status.success() {
                    let s = String::from_utf8_lossy(&out.stdout).trim().to_string();
                    if !s.is_empty() {
                        return Some(s);
                    }
                }
            }
            None
        }
        #[cfg(target_os = "windows")]
        {
            use std::os::windows::process::CommandExt;
            const CREATE_NO_WINDOW: u32 = 0x0800_0000;
            let safe_title = title_owned.replace('\'', "''");
            let safe_init = init_owned
                .as_deref()
                .unwrap_or("")
                .replace('\'', "''");
            let script = format!(
                "Add-Type -AssemblyName System.Windows.Forms; \
                 $d = New-Object System.Windows.Forms.FolderBrowserDialog; \
                 $d.Description = '{safe_title}'; \
                 if ('{safe_init}' -ne '' -and (Test-Path '{safe_init}')) {{ $d.SelectedPath = '{safe_init}' }}; \
                 if ($d.ShowDialog() -eq 'OK') {{ Write-Output $d.SelectedPath }}"
            );
            let out = std::process::Command::new("powershell")
                .creation_flags(CREATE_NO_WINDOW)
                .args(["-NoProfile", "-STA", "-Command", &script])
                .output()
                .ok()?;
            if out.status.success() {
                let s = String::from_utf8_lossy(&out.stdout).trim().to_string();
                if !s.is_empty() {
                    return Some(s);
                }
            }
            None
        }
        #[cfg(not(any(target_os = "linux", target_os = "windows")))]
        {
            let _ = (title_owned, init_owned);
            None
        }
    })
    .await
    .ok()
    .flatten()
}

pub fn open_in_file_manager(path: &Path) -> Result<(), String> {
    if !path.exists() {
        std::fs::create_dir_all(path).map_err(|e| format!("Pasta inacessível: {e}"))?;
    }
    #[cfg(target_os = "windows")]
    let status = std::process::Command::new("explorer.exe").arg(path).spawn();
    #[cfg(target_os = "linux")]
    let status = std::process::Command::new("xdg-open").arg(path).spawn();
    #[cfg(not(any(target_os = "windows", target_os = "linux")))]
    let status = std::process::Command::new("open").arg(path).spawn();
    status.map(|_| ()).map_err(|e| format!("Falha abrindo gerenciador de arquivos: {e}"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unicode_spaces_and_android_layout_and_secret_separation() {
        let tmp = tempfile::tempdir().unwrap();
        let data_root = tmp.path().join("private_data");
        let base_dir = tmp.path().join("Project Nox Café 日本語");
        ensure_android_layout(&base_dir).unwrap();
        assert_eq!(probe_storage_dir(&base_dir), StorageState::Ok);
        // Secrets must NEVER live under base_dir
        assert!(!base_dir.join("vault").exists());
        assert!(!base_dir.join("nox_sync").exists());
        assert!(!base_dir.join("tdlib_session").exists());

        let cfg = StorageConfig {
            onboarding_done: true,
            base_dir: base_dir.to_string_lossy().into_owned(),
            downloads_override_dir: None,
            save_as_cbz: false,
        };
        save_config(&data_root, &cfg).unwrap();

        let saved_dir = save_chapter_pages(
            &cfg,
            "manga",
            "Astratoons (PT-BR)",
            "Mangá Ação: Café?",
            "Capítulo 01",
            &[("png".into(), b"FAKEPNG1".to_vec()), ("png".into(), b"FAKEPNG2".to_vec())],
            false,
        )
        .unwrap();
        assert!(saved_dir.is_dir());
        let saved_cbz = save_chapter_pages(
            &cfg,
            "manga",
            "Astratoons (PT-BR)",
            "Mangá Ação: Café?",
            "Capítulo 02",
            &[("png".into(), b"CBZPNG".to_vec())],
            true,
        )
        .unwrap();
        assert!(saved_cbz.is_file());

        let indexed = index_existing_downloads(&cfg);
        assert_eq!(indexed.len(), 2);
        let pages_dir = read_offline_chapter_pages(&saved_dir.to_string_lossy()).unwrap();
        assert_eq!(pages_dir.len(), 2);
        let pages_cbz = read_offline_chapter_pages(&saved_cbz.to_string_lossy()).unwrap();
        assert_eq!(pages_cbz.len(), 1);
    }

    #[test]
    fn migration_sha256_dedupe_conflict_and_interrupted_recovery() {
        let tmp = tempfile::tempdir().unwrap();
        let data_root = tmp.path().join("private");
        std::fs::create_dir_all(&data_root).unwrap();
        let old_dl = tmp.path().join("old_dl");
        let new_dl = tmp.path().join("new_dl");
        std::fs::create_dir_all(old_dl.join("Src/Work/Ch1")).unwrap();
        std::fs::create_dir_all(new_dl.join("Src/Work/Ch1")).unwrap();
        std::fs::write(old_dl.join("Src/Work/Ch1/001.png"), b"SAME_CONTENT").unwrap();
        std::fs::write(new_dl.join("Src/Work/Ch1/001.png"), b"SAME_CONTENT").unwrap();
        std::fs::write(old_dl.join("Src/Work/Ch1/002.png"), b"OLD_VERSION").unwrap();
        std::fs::write(new_dl.join("Src/Work/Ch1/002.png"), b"NEW_DIFFERENT").unwrap();
        std::fs::write(old_dl.join("Src/Work/Ch1/003.png"), b"UNIQUE_FILE").unwrap();

        let cfg = StorageConfig {
            onboarding_done: true,
            base_dir: tmp.path().join("base").to_string_lossy().into_owned(),
            downloads_override_dir: Some(old_dl.to_string_lossy().into_owned()),
            save_as_cbz: false,
        };
        save_config(&data_root, &cfg).unwrap();

        let res = change_directory(&data_root, "downloads", &new_dl.to_string_lossy(), MigrationMode::MigrateMove).unwrap();
        assert_eq!(res.files_deduped, 1);
        assert_eq!(res.conflicts_renamed, 1);
        assert_eq!(res.files_copied, 2); // 002 conflict copy + 003 unique
        assert!(res.originals_deleted);
        assert!(new_dl.join("Src/Work/Ch1/003.png").is_file());
        assert!(new_dl.join("Src/Work/Ch1/002 (conflito).png").is_file());
        assert!(!old_dl.join("Src/Work/Ch1/003.png").exists());

        // Simulate interrupted migration journal + .noxtmp leftover
        let leftover = new_dl.join("Src/Work/Ch1/004.png.noxtmp");
        std::fs::write(&leftover, b"PARTIAL").unwrap();
        save_journal(
            &data_root,
            &MigrationJournal {
                target_kind: "downloads".into(),
                from_dir: old_dl.to_string_lossy().into_owned(),
                to_dir: new_dl.to_string_lossy().into_owned(),
                mode: MigrationMode::MigrateMove,
                phase: "copying".into(),
                files_copied: 0,
                files_verified: 0,
                files_deduped: 0,
                conflicts_renamed: 0,
                started_at: "2026-12-23T00:00:00Z".into(),
            },
        )
        .unwrap();
        let rec = recover_interrupted_migration(&data_root).unwrap();
        assert!(rec.contains("1 arquivo(s)"));
        assert!(!leftover.exists());
        assert!(load_journal(&data_root).is_none());
    }

    #[test]
    fn save_chapter_pages_rejects_empty_chapter_and_empty_page() {
        let tmp = tempfile::tempdir().unwrap();
        let cfg = StorageConfig {
            onboarding_done: true,
            base_dir: tmp.path().join("base").to_string_lossy().into_owned(),
            downloads_override_dir: None,
            save_as_cbz: false,
        };
        assert!(save_chapter_pages(&cfg, "manga", "Src", "Work", "Ch Empty", &[], false).is_err());
        assert!(save_chapter_pages(
            &cfg,
            "manga",
            "Src",
            "Work",
            "Ch Bad",
            &[("jpg".into(), b"OK".to_vec()), ("jpg".into(), Vec::new())],
            true
        )
        .is_err());
        assert!(save_chapter_pages(
            &cfg,
            "manga",
            "Src",
            "Work",
            "Ch Bad Dir",
            &[("png".into(), Vec::new())],
            false
        )
        .is_err());
        assert!(!effective_downloads_root(&cfg).exists());
    }

    #[test]
    fn save_chapter_pages_concurrent_distinct_and_same_chapter_zero_debris() {
        for as_cbz in [false, true] {
            let tmp = tempfile::tempdir().unwrap();
            let cfg = std::sync::Arc::new(StorageConfig {
                onboarding_done: true,
                base_dir: tmp.path().join("base").to_string_lossy().into_owned(),
                downloads_override_dir: None,
                save_as_cbz: as_cbz,
            });
            let mut handles = Vec::new();
            // 8 concurrent different chapters
            for i in 0..8 {
                let c = cfg.clone();
                handles.push(std::thread::spawn(move || {
                    let pages = vec![
                        ("png".into(), format!("CH{i}-P1").into_bytes()),
                        ("jpg".into(), format!("CH{i}-P2").into_bytes()),
                    ];
                    save_chapter_pages(&c, "manga", "Cerise", "Obra Teste", &format!("Ch {i:02}"), &pages, as_cbz)
                        .expect("distinct concurrent save must succeed")
                }));
            }
            // 4 concurrent saves to the exact same chapter
            for j in 0..4 {
                let c = cfg.clone();
                handles.push(std::thread::spawn(move || {
                    let pages = vec![
                        ("png".into(), format!("SAME-{j}-P1").into_bytes()),
                        ("png".into(), format!("SAME-{j}-P2").into_bytes()),
                        ("webp".into(), format!("SAME-{j}-P3").into_bytes()),
                    ];
                    save_chapter_pages(&c, "manga", "Cerise", "Obra Teste", "Ch Same", &pages, as_cbz)
                        .expect("same-chapter concurrent save must succeed")
                }));
            }
            let paths: Vec<PathBuf> = handles.into_iter().map(|h| h.join().unwrap()).collect();
            for p in &paths {
                let read_back = read_offline_chapter_pages(&p.to_string_lossy()).expect("saved output must be readable");
                assert!(read_back.len() == 2 || read_back.len() == 3);
            }
            let work_dir = effective_downloads_root(&cfg).join("Cerise").join("Obra Teste");
            for entry in WalkDir::new(&work_dir).into_iter().flatten() {
                let name = entry.file_name().to_string_lossy();
                assert!(!name.contains(".noxtmp"), "leftover noxtmp found: {name}");
                assert!(!name.contains(".noxold"), "leftover noxold found: {name}");
            }
            // Verify distinct chapters all contain expected payloads
            for i in 0..8 {
                let path = if as_cbz {
                    work_dir.join(format!("Ch {i:02}.cbz"))
                } else {
                    work_dir.join(format!("Ch {i:02}"))
                };
                let pages = read_offline_chapter_pages(&path.to_string_lossy()).unwrap();
                assert_eq!(pages.len(), 2);
                assert_eq!(B64.decode(&pages[0].data_base64).unwrap(), format!("CH{i}-P1").as_bytes());
                assert_eq!(B64.decode(&pages[1].data_base64).unwrap(), format!("CH{i}-P2").as_bytes());
            }
            // Verify same-chapter output isn't mixed across writers
            let same_path = if as_cbz {
                work_dir.join("Ch Same.cbz")
            } else {
                work_dir.join("Ch Same")
            };
            let same_pages = read_offline_chapter_pages(&same_path.to_string_lossy()).unwrap();
            assert_eq!(same_pages.len(), 3);
            let p1 = String::from_utf8(B64.decode(&same_pages[0].data_base64).unwrap()).unwrap();
            let p2 = String::from_utf8(B64.decode(&same_pages[1].data_base64).unwrap()).unwrap();
            let p3 = String::from_utf8(B64.decode(&same_pages[2].data_base64).unwrap()).unwrap();
            let writer_prefix = p1.strip_suffix("-P1").expect("valid p1 marker");
            assert_eq!(p2, format!("{writer_prefix}-P2"));
            assert_eq!(p3, format!("{writer_prefix}-P3"));
        }
    }

    #[test]
    fn read_offline_novel_supports_txt_html_epub_and_blocks_zip_slip() {
        let tmp = tempfile::tempdir().unwrap();
        let txt_path = tmp.path().join("cap1.txt");
        std::fs::write(&txt_path, "Capítulo 1\r\n\r\nOlá mundo com acentuação!").unwrap();
        let txt = read_offline_novel_text(&txt_path.to_string_lossy()).unwrap();
        assert!(txt.contains("Capítulo 1"));
        assert!(!txt.contains('\r'));

        let html_path = tmp.path().join("cap2.html");
        std::fs::write(
            &html_path,
            "<html><body><h1>Título</h1><script>alert(1)</script><p>Primeiro &amp; segundo parágrafo.</p><p>Linha final.</p></body></html>",
        )
        .unwrap();
        let html = read_offline_novel_text(&html_path.to_string_lossy()).unwrap();
        assert!(html.contains("Título"));
        assert!(html.contains("Primeiro & segundo parágrafo."));
        assert!(html.contains("Linha final."));
        assert!(!html.to_lowercase().contains("alert(1)"));

        let epub_path = tmp.path().join("vol1.epub");
        {
            let f = std::fs::File::create(&epub_path).unwrap();
            let mut z = zip::ZipWriter::new(f);
            let opt = zip::write::SimpleFileOptions::default();
            z.start_file("META-INF/container.xml", opt).unwrap();
            z.write_all(br#"<container><rootfiles><rootfile full-path="OEBPS/content.opf"/></rootfiles></container>"#).unwrap();
            z.start_file("OEBPS/content.opf", opt).unwrap();
            z.write_all(br#"<package><manifest><item id="c2" href="ch2.xhtml"/><item id="c1" href="ch1.xhtml"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>"#).unwrap();
            z.start_file("OEBPS/ch1.xhtml", opt).unwrap();
            z.write_all(br#"<html><body><p>Ordem Um</p></body></html>"#).unwrap();
            z.start_file("OEBPS/ch2.xhtml", opt).unwrap();
            z.write_all(br#"<html><body><p>Ordem Dois</p></body></html>"#).unwrap();
            z.finish().unwrap();
        }
        let epub_txt = read_offline_novel_text(&epub_path.to_string_lossy()).unwrap();
        let p1 = epub_txt.find("Ordem Um").expect("ch1 present");
        let p2 = epub_txt.find("Ordem Dois").expect("ch2 present");
        assert!(p1 < p2, "EPUB spine ordering must be respected");

        let bad_epub = tmp.path().join("evil.epub");
        {
            let f = std::fs::File::create(&bad_epub).unwrap();
            let mut z = zip::ZipWriter::new(f);
            let opt = zip::write::SimpleFileOptions::default();
            z.start_file("../evil.xhtml", opt).unwrap();
            z.write_all(br#"<p>nope</p>"#).unwrap();
            z.finish().unwrap();
        }
        assert!(read_offline_novel_text(&bad_epub.to_string_lossy()).is_err());
    }

    #[test]
    fn novel_document_marker_parses_sanitizes_and_validates_magic() {
        let html = r#"<div data-nox-document="epub" data-url="https://drivedepobre.download/dl?sig=1&amp;exp=2" data-filename="../../bad:book?.epub" data-referer="https://drivedepobre.com/"><p>Fallback</p></div>"#;
        let m = parse_novel_document_marker(html).expect("valid marker");
        assert_eq!(m.kind, "epub");
        assert_eq!(m.url, "https://drivedepobre.download/dl?sig=1&exp=2");
        assert_eq!(m.filename, "bad_book_.epub");
        assert_eq!(m.referer.as_deref(), Some("https://drivedepobre.com/"));

        assert!(parse_novel_document_marker(r#"<div data-nox-document="epub" data-url="file:///etc/passwd"></div>"#).is_none());
        assert!(parse_novel_document_marker(r#"<div data-nox-document="pdf" data-url="javascript:alert(1)"></div>"#).is_none());
        assert!(parse_novel_document_marker(r#"<div data-nox-document="mobi" data-url="https://ex.com/a.mobi"></div>"#).is_none());
        assert!(parse_novel_document_marker("<p>Normal chapter</p>").is_none());

        assert!(is_valid_novel_doc_magic(&[0x50, 0x4B, 0x03, 0x04, 0x00], "epub"));
        assert!(!is_valid_novel_doc_magic(b"<!DOCTYPE html>", "epub"));
        assert!(is_valid_novel_doc_magic(b"%PDF-1.7\n", "pdf"));
        assert!(!is_valid_novel_doc_magic(&[0x50, 0x4B, 0x03, 0x04], "pdf"));
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NovelDocumentMarker {
    pub kind: String,
    pub url: String,
    pub filename: String,
    pub referer: Option<String>,
}

const MAX_NOVEL_DOCUMENT_BYTES: u64 = 150 * 1024 * 1024;

fn decode_html_entities_simple(input: &str) -> String {
    if !input.contains('&') {
        return input.to_string();
    }
    input
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
}

fn sanitize_novel_doc_filename(raw: &str, kind: &str) -> String {
    let base = raw
        .rsplit(['/', '\\'])
        .next()
        .unwrap_or("document")
        .replace("..", "")
        .chars()
        .map(|c| {
            if matches!(c, '\\' | '/' | ':' | '*' | '?' | '"' | '<' | '>' | '|') || c.is_control() {
                '_'
            } else {
                c
            }
        })
        .collect::<String>()
        .trim()
        .trim_matches('.')
        .chars()
        .take(120)
        .collect::<String>();
    let name = if base.is_empty() { "document".to_string() } else { base };
    let ext = format!(".{kind}");
    if name.to_ascii_lowercase().ends_with(&ext) {
        name
    } else {
        let stem = name.rsplit_once('.').map(|(s, _)| s).filter(|s| !s.is_empty()).unwrap_or(&name);
        format!("{stem}{ext}")
    }
}

pub fn is_valid_novel_doc_magic(header: &[u8], kind: &str) -> bool {
    match kind {
        "epub" => header.len() >= 4 && header[..4] == [0x50, 0x4B, 0x03, 0x04],
        "pdf" => header.len() >= 5 && &header[..5] == b"%PDF-",
        _ => false,
    }
}

fn extract_html_attr(tag: &str, name: &str) -> Option<String> {
    let lower = tag.to_ascii_lowercase();
    let needle = format!("{name}=");
    let mut search_from = 0usize;
    while let Some(rel) = lower[search_from..].find(&needle) {
        let pos = search_from + rel;
        let prev_ok = pos == 0 || tag.as_bytes()[pos - 1].is_ascii_whitespace();
        if prev_ok {
            let rest = tag[pos + needle.len()..].trim_start();
            let val = if let Some(after_q) = rest.strip_prefix('"') {
                after_q.split_once('"').map(|(v, _)| v)
            } else if let Some(after_q) = rest.strip_prefix('\'') {
                after_q.split_once('\'').map(|(v, _)| v)
            } else {
                rest.split(|c: char| c.is_ascii_whitespace() || c == '>').next()
            };
            if let Some(v) = val {
                return Some(decode_html_entities_simple(v).trim().to_string());
            }
        }
        search_from = pos + needle.len();
    }
    None
}

pub fn parse_novel_document_marker(raw_html: &str) -> Option<NovelDocumentMarker> {
    if raw_html.trim().is_empty() {
        return None;
    }
    let lower = raw_html.to_ascii_lowercase();
    let marker_pos = lower.find("data-nox-document")?;
    let div_start = lower[..marker_pos].rfind("<div")?;
    let div_end_rel = raw_html[div_start..].find('>')?;
    let tag = &raw_html[div_start..=div_start + div_end_rel];

    let kind = extract_html_attr(tag, "data-nox-document")?.to_ascii_lowercase();
    if kind != "epub" && kind != "pdf" {
        return None;
    }
    let url_str = extract_html_attr(tag, "data-url")?;
    let parsed_url = reqwest::Url::parse(&url_str).ok()?;
    if !matches!(parsed_url.scheme(), "http" | "https") {
        return None;
    }
    let fallback_name = parsed_url
        .path_segments()
        .and_then(|mut s| s.rfind(|seg| !seg.is_empty()))
        .unwrap_or("document");
    let raw_name = extract_html_attr(tag, "data-filename")
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| fallback_name.to_string());
    let filename = sanitize_novel_doc_filename(&raw_name, &kind);
    let referer = extract_html_attr(tag, "data-referer")
        .and_then(|r| reqwest::Url::parse(&r).ok())
        .filter(|u| matches!(u.scheme(), "http" | "https"))
        .map(|u| u.to_string());
    Some(NovelDocumentMarker {
        kind,
        url: parsed_url.to_string(),
        filename,
        referer,
    })
}

pub async fn download_novel_document_cached(
    data_root: &Path,
    marker: &NovelDocumentMarker,
    cookie_header: Option<&str>,
    user_agent: Option<&str>,
) -> Result<PathBuf, String> {
    let root = data_root.join("cache").join("novel_documents");
    let _ = std::fs::create_dir_all(&root);
    let mut hasher = Sha256::new();
    hasher.update(format!("{}:{}", marker.url, marker.kind).as_bytes());
    let key = hex::encode(hasher.finalize());
    let entry_dir = root.join(&key[..24]);
    let _ = std::fs::create_dir_all(&entry_dir);
    let target = entry_dir.join(&marker.filename);

    if target.is_file() {
        if let Ok(mut f) = std::fs::File::open(&target) {
            let mut hdr = [0u8; 8];
            if let Ok(n) = f.read(&mut hdr) {
                if is_valid_novel_doc_magic(&hdr[..n], &marker.kind) {
                    return Ok(target);
                }
            }
        }
    }

    let tmp = entry_dir.join(format!("{}.part", marker.filename));
    let client = reqwest::Client::builder()
        .dns_resolver(std::sync::Arc::new(crate::dns_resolver::NoxDnsResolver))
        .timeout(std::time::Duration::from_secs(90))
        .redirect(reqwest::redirect::Policy::limited(10))
        .build()
        .map_err(|e| format!("Falha criando cliente HTTP: {e}"))?;
    let accept = if marker.kind == "epub" {
        "application/epub+zip,application/octet-stream;q=0.9,*/*;q=0.5"
    } else {
        "application/pdf,application/octet-stream;q=0.9,*/*;q=0.5"
    };
    let mut req = client.get(&marker.url).header("Accept", accept);
    if let Some(r) = marker.referer.as_deref() {
        req = req.header("Referer", r);
    }
    if let Some(c) = cookie_header.filter(|s| !s.trim().is_empty()) {
        req = req.header("Cookie", c);
    }
    if let Some(ua) = user_agent.filter(|s| !s.trim().is_empty()) {
        req = req.header("User-Agent", ua);
    }

    let resp = req.send().await.map_err(|e| format!("Falha baixando documento: {e}"))?;
    let code = resp.status().as_u16();
    if code == 403 && (resp.headers().contains_key("x-antibot") || resp.headers().contains_key("cf-mitigated")) {
        return Err("Verificação anti-bot/Cloudflare necessária. Abra a fonte no WebView, conclua a verificação e tente novamente.".into());
    }
    if matches!(code, 401 | 403 | 410) {
        return Err(format!("Link temporário expirado ou bloqueado (HTTP {code}). Tente novamente ou abra a fonte no WebView."));
    }
    if code == 202 {
        return Err("O arquivo ainda está sendo processado pelo servidor. Tente novamente em alguns minutos.".into());
    }
    if !resp.status().is_success() {
        return Err(format!("Falha ao baixar documento (HTTP {code})."));
    }
    if let Some(len) = resp.content_length() {
        if len > MAX_NOVEL_DOCUMENT_BYTES {
            return Err("Documento excede o limite máximo permitido (150 MB).".into());
        }
    }
    let ct = resp
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_ascii_lowercase();
    if ct.contains("text/html") {
        return Err(format!(
            "O servidor retornou uma página HTML em vez do arquivo {}. Abra a fonte no WebView e tente novamente.",
            marker.kind.to_ascii_uppercase()
        ));
    }

    let bytes = resp.bytes().await.map_err(|e| format!("Erro lendo documento: {e}"))?;
    if bytes.len() as u64 > MAX_NOVEL_DOCUMENT_BYTES {
        return Err("Documento excede o limite máximo permitido (150 MB).".into());
    }
    if !is_valid_novel_doc_magic(&bytes, &marker.kind) {
        return Err(format!(
            "O arquivo baixado não é um {} válido.",
            marker.kind.to_ascii_uppercase()
        ));
    }
    std::fs::write(&tmp, &bytes).map_err(|e| format!("Erro gravando documento: {e}"))?;
    if target.exists() {
        let _ = std::fs::remove_file(&target);
    }
    std::fs::rename(&tmp, &target).map_err(|e| {
        let _ = std::fs::remove_file(&tmp);
        format!("Erro finalizando documento: {e}")
    })?;
    Ok(target)
}
