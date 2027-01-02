use crate::telegram_cloud::{compute_file_sha256_streaming, CloudItemDto, CloudQueueJobDto};
use crate::repo::RepoSource;
use rusqlite::{params, Connection, OpenFlags};
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::Mutex;

pub(crate) const DB_SCHEMA_VERSION: i64 = 6;

pub const PATH_SETTING_KEYS: &[&str] = &[
    "storage.rootDir",
    "storage.downloadsDir",
    "storage.baseDir",
    "storage.backupsDir",
    "appearance.customBackground",
    "ui.customBgPath",
    "profile.avatarPath",
    "profile.bannerPath",
    "profile.wallpaperPath",
];

/// Local directory roots delegating to `nox_core_domain::paths` for portable `{nox_*}` tokens.
#[derive(Debug, Clone)]
pub struct LocalPathTokenRoots {
    pub nox_base: PathBuf,
    pub nox_downloads: PathBuf,
    pub nox_profile: PathBuf,
    pub nox_backups: PathBuf,
}

impl LocalPathTokenRoots {
    pub fn from_data_root(data_root: &Path) -> Self {
        let cfg = crate::storage::load_config(data_root);
        let nox_base = PathBuf::from(&cfg.base_dir);
        let nox_downloads = crate::storage::effective_downloads_root(&cfg);
        let nox_profile = data_root.join("profile");
        let nox_backups = nox_base.join("autobackup");
        Self {
            nox_base,
            nox_downloads,
            nox_profile,
            nox_backups,
        }
    }

    pub fn to_domain_roots(&self) -> nox_core_domain::paths::LocalPathRoots {
        nox_core_domain::paths::LocalPathRoots {
            base: self.nox_base.to_string_lossy().into_owned(),
            downloads: self.nox_downloads.to_string_lossy().into_owned(),
            profile: self.nox_profile.to_string_lossy().into_owned(),
            backups: self.nox_backups.to_string_lossy().into_owned(),
        }
    }

    pub fn is_path_setting_key(key: &str) -> bool {
        PATH_SETTING_KEYS.contains(&key)
    }

    fn is_foreign_absolute_path(s: &str) -> bool {
        let t = s.trim();
        if t.starts_with('/') || t.starts_with("\\\\") {
            return true;
        }
        let bytes = t.as_bytes();
        if bytes.len() >= 3
            && bytes[0].is_ascii_alphabetic()
            && bytes[1] == b':'
            && (bytes[2] == b'/' || bytes[2] == b'\\')
        {
            return true;
        }
        let lower = t.to_ascii_lowercase();
        lower.starts_with("content://") || lower.starts_with("file://")
    }

    /// Replaces matching local or well-known cross-platform roots with `{nox_*}` logical tokens.
    pub fn normalize_value(&self, key: &str, raw: &str) -> String {
        if !Self::is_path_setting_key(key) {
            return raw.to_string();
        }
        let (is_json_str, inner) = match serde_json::from_str::<String>(raw) {
            Ok(s) => (true, s),
            Err(_) => (false, raw.to_string()),
        };
        let transformed = self.normalize_plain_path(&inner);
        if is_json_str {
            serde_json::to_string(&transformed).unwrap_or(transformed)
        } else {
            transformed
        }
    }

    pub fn normalize_plain_path(&self, raw_path: &str) -> String {
        if raw_path.trim().is_empty() {
            return String::new();
        }
        let roots = self.to_domain_roots();
        nox_core_domain::paths::normalize_cross_platform_path(raw_path, Some(&roots))
    }

    /// Resolves `{nox_*}` logical tokens to local paths; returns `None` for unmapped foreign
    /// absolute paths, unknown tokens, or unsafe traversal components.
    pub fn resolve_value(&self, key: &str, raw: &str) -> Option<String> {
        if !Self::is_path_setting_key(key) {
            return Some(raw.to_string());
        }
        let (is_json_str, inner) = match serde_json::from_str::<String>(raw) {
            Ok(s) => (true, s),
            Err(_) => {
                if let Ok(val) = serde_json::from_str::<serde_json::Value>(raw) {
                    if !val.is_string() {
                        return Some(raw.to_string());
                    }
                }
                (false, raw.to_string())
            }
        };
        let resolved = self.resolve_plain_path(&inner)?;
        if is_json_str {
            serde_json::to_string(&resolved).ok()
        } else {
            Some(resolved)
        }
    }

    pub fn resolve_plain_path(&self, raw_path: &str) -> Option<String> {
        let trimmed = raw_path.trim();
        if trimmed.is_empty() {
            return Some(String::new());
        }
        let lower = trimmed.to_ascii_lowercase();
        if lower.starts_with("content://") || lower.starts_with("file://") {
            return None;
        }
        let roots = self.to_domain_roots();
        nox_core_domain::paths::resolve_cross_platform_path(trimmed, &roots, cfg!(windows))
    }
}

fn sanitize_ext_for_backup(ext: &InstalledExtension) -> serde_json::Value {
    serde_json::json!({
        "pkgName": ext.pkg_name,
        "name": ext.name,
        "versionName": ext.version_name,
        "versionCode": ext.version_code,
        "apkSha256": ext.apk_sha256,
        "trustOrigin": ext.trust_origin,
        "jarPath": "",
        "extClass": ext.ext_class,
        "repoUrl": nox_core_domain::sanitize_repo_url(&ext.repo_url).unwrap_or_default(),
        "iconUrl": ext.icon_url,
        "iconPath": "",
        "mediaType": ext.media_type,
        "isNsfw": ext.is_nsfw,
        "bridgeSha256": ext.bridge_sha256,
        "converterVersion": ext.converter_version,
        "signatureSha256": ext.signature_sha256,
        "isDebuggable": ext.is_debuggable,
        "installOrigin": ext.install_origin,
        "sources": ext.sources,
        "installedAt": ext.installed_at,
        "status": "synced_pending",
    })
}

fn default_install_origin() -> String {
    "repo".to_string()
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InstalledExtension {
    pub pkg_name: String,
    pub name: String,
    pub version_name: String,
    pub version_code: i64,
    pub apk_sha256: String,
    pub trust_origin: String,
    pub jar_path: String,
    pub ext_class: String,
    pub repo_url: String,
    #[serde(default)]
    pub icon_url: String,
    #[serde(default)]
    pub icon_path: String,
    #[serde(default = "default_media_type")]
    pub media_type: String,
    #[serde(default)]
    pub is_nsfw: bool,
    #[serde(default)]
    pub bridge_sha256: String,
    #[serde(default)]
    pub converter_version: i64,
    #[serde(default)]
    pub signature_sha256: String,
    #[serde(default)]
    pub is_debuggable: bool,
    #[serde(default = "default_install_origin")]
    pub install_origin: String,
    pub sources: Vec<RepoSource>,
    pub installed_at: String,
}

/// Checks whether an installed extension is cryptographically/origin compatible with a repository entry.
/// A debuggable or differently-signed local build MUST stay independent from the official repo entry.
pub fn is_installed_compatible_with_repo(
    inst: &InstalledExtension,
    repo_url: &str,
    repo_signing_key: &str,
) -> bool {
    if inst.is_debuggable {
        return false;
    }
    let inst_sig = inst.signature_sha256.trim().to_ascii_lowercase();
    let repo_sig = repo_signing_key.trim().to_ascii_lowercase();
    if !repo_sig.is_empty() && !inst_sig.is_empty() {
        return inst_sig == repo_sig;
    }
    if inst.install_origin == "manual_local" {
        return false;
    }
    if !repo_url.trim().is_empty() && !inst.repo_url.trim().is_empty() {
        return inst.repo_url.trim() == repo_url.trim();
    }
    false
}

/// Returns true only when `avail` is genuinely newer than `inst`.
/// Prevents infinite update loops on Aniyomi v2 indexes where `anime.pb` encodes
/// `version_code = lib_ver * 100000 + manifest_vc` (e.g. `1600007`) while the APK
/// `AndroidManifest.xml` reports `versionCode = 7` for the exact same `version_name` (`16.7`).
/// Also compares major `libVersion` component (matching Android `ExtensionManager.kt:725-748`).
pub fn parse_semver_parts(raw: &str) -> Option<Vec<i64>> {
    let trimmed = raw.trim().trim_start_matches(|c| c == 'v' || c == 'V');
    if trimmed.is_empty() {
        return None;
    }
    let core = trimmed.split(&['-', '+'][..]).next().unwrap_or(trimmed);
    let parts: Result<Vec<i64>, _> = core
        .split('.')
        .map(|p| p.trim().parse::<i64>())
        .collect();
    parts.ok().filter(|v| !v.is_empty() && v.iter().all(|x| *x >= 0))
}

pub fn is_extension_update_available(inst_vc: i64, inst_vn: &str, avail_vc: i64, avail_vn: &str) -> bool {
    let iv = inst_vn.trim();
    let av = avail_vn.trim();
    if !iv.is_empty() && !av.is_empty() {
        if iv == av {
            // For non-Aniyomi codes, a higher versionCode with identical versionName can still be a hotfix.
            let is_aniyomi_pair = avail_vc >= 100_000 && inst_vc < 100_000 && (avail_vc % 100_000) == inst_vc;
            return !is_aniyomi_pair && avail_vc > inst_vc;
        }
        // Compare semantic dot components with zero-padding (e.g. "1.2" vs "1.2.1", "1.0.9" vs "1.0.10")
        if let (Some(ip), Some(ap)) = (parse_semver_parts(iv), parse_semver_parts(av)) {
            let max_len = ip.len().max(ap.len());
            for i in 0..max_len {
                let a_val = *ap.get(i).unwrap_or(&0);
                let i_val = *ip.get(i).unwrap_or(&0);
                if a_val != i_val {
                    return a_val > i_val;
                }
            }
            // Same numeric core: prerelease (e.g. "1.4.2-beta") sorts below release ("1.4.2").
            let i_pre = iv.split_once('-').map(|(_, r)| r.split('+').next().unwrap_or(r));
            let a_pre = av.split_once('-').map(|(_, r)| r.split('+').next().unwrap_or(r));
            return match (i_pre, a_pre) {
                (Some(_), None) => true,
                (None, Some(_)) => false,
                (Some(ipr), Some(apr)) => apr > ipr,
                (None, None) => false,
            };
        }
    }
    if avail_vc <= inst_vc {
        return false;
    }
    // Aniyomi encoded code: lib * 100000 + manifest_vc
    if avail_vc >= 100_000 && inst_vc < 100_000 && (avail_vc % 100_000) == inst_vc {
        return false;
    }
    // Compare normalized manifest codes if both are in different lib bands with same lib major
    if avail_vc >= 100_000 && inst_vc >= 100_000 {
        let a_lib = avail_vc / 100_000;
        let i_lib = inst_vc / 100_000;
        if a_lib != i_lib {
            return a_lib > i_lib;
        }
        return (avail_vc % 100_000) > (inst_vc % 100_000);
    }
    true
}

fn default_media_type() -> String {
    "manga".to_string()
}

pub fn infer_extension_media_type(pkg_name: &str, repo_url: &str, ext_class: &str, hint: &str) -> String {
    let pkg = pkg_name.to_ascii_lowercase();
    let repo = repo_url.to_ascii_lowercase();
    let cls = ext_class.to_ascii_lowercase();
    let h = hint.trim().to_ascii_lowercase();
    if h == "streaming" {
        "streaming".to_string()
    } else if pkg.contains("animeextension") || repo.contains("anime-extensoes") || cls.contains("animeextension") || h == "anime" {
        "anime".to_string()
    } else if repo.contains("novel-extensoes") || repo.contains("novel-fonte-extensoes") || repo.contains("lnreader") || cls == "novel-js" || h == "novel" {
        "novel".to_string()
    } else if cls == "streaming"
        || cls == "stremio"
        || pkg == "streaming"
        || pkg.starts_with("streaming:")
        || pkg.starts_with("streaming.")
        || pkg.starts_with("stremio:")
        || pkg.starts_with("stremio.")
        || pkg.starts_with("lab.stream")
        || repo.contains("streaming")
    {
        "streaming".to_string()
    } else {
        "manga".to_string()
    }
}

#[derive(Clone)]
pub struct AppDb {
    conn: std::sync::Arc<Mutex<Connection>>,
}

impl AppDb {
    pub fn shared_conn(&self) -> std::sync::Arc<Mutex<Connection>> {
        self.conn.clone()
    }
    pub fn open(path: &Path) -> Result<Self, String> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent).map_err(|e| format!("Erro criando diretório DB: {e}"))?;
        }
        let conn = Connection::open(path).map_err(|e| format!("Erro abrindo SQLite: {e}"))?;
        let _ = conn.execute_batch("PRAGMA mmap_size = 268435456;");
        conn.execute_batch(
            "PRAGMA journal_mode = WAL;
            PRAGMA synchronous = NORMAL;
            PRAGMA busy_timeout = 5000;
            PRAGMA cache_size = -16000;
            PRAGMA temp_store = MEMORY;
            CREATE TABLE IF NOT EXISTS extension_repos (
                url TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                format TEXT NOT NULL,
                signing_key TEXT NOT NULL,
                media_type TEXT NOT NULL DEFAULT 'manga',
                extension_count INTEGER NOT NULL DEFAULT 0,
                added_at TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1
            );
            CREATE TABLE IF NOT EXISTS repo_catalog_cache (
                repo_url TEXT PRIMARY KEY,
                media_type TEXT NOT NULL DEFAULT 'manga',
                catalog_json TEXT NOT NULL,
                updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS reading_history (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                content_type TEXT NOT NULL,
                manga_title TEXT NOT NULL,
                manga_url TEXT NOT NULL,
                chapter_name TEXT NOT NULL,
                chapter_url TEXT NOT NULL,
                source_pkg TEXT NOT NULL,
                source_id TEXT NOT NULL,
                cover_url TEXT,
                page_index INTEGER NOT NULL DEFAULT 0,
                position_sec REAL NOT NULL DEFAULT 0,
                duration_sec REAL NOT NULL DEFAULT 0,
                read_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS chapter_progress (
                content_type TEXT NOT NULL,
                source_pkg TEXT NOT NULL,
                manga_url TEXT NOT NULL,
                chapter_url TEXT NOT NULL,
                chapter_name TEXT NOT NULL DEFAULT '',
                page_index INTEGER NOT NULL DEFAULT 0,
                position_sec REAL NOT NULL DEFAULT 0,
                duration_sec REAL NOT NULL DEFAULT 0,
                completed INTEGER NOT NULL DEFAULT 0,
                read_at TEXT NOT NULL,
                PRIMARY KEY (content_type, source_pkg, manga_url, chapter_url)
            );
            CREATE TABLE IF NOT EXISTS metadata_cache (
                cache_key TEXT PRIMARY KEY,
                kind TEXT NOT NULL,
                payload_json TEXT NOT NULL,
                fetched_at_ms INTEGER NOT NULL,
                ttl_sec INTEGER NOT NULL DEFAULT 900
            );
            CREATE INDEX IF NOT EXISTS idx_history_type_read_at ON reading_history(content_type, read_at DESC);
            CREATE INDEX IF NOT EXISTS idx_chapter_progress_work ON chapter_progress(content_type, source_pkg, manga_url);
            CREATE INDEX IF NOT EXISTS idx_chapter_progress_work_read ON chapter_progress(content_type, source_pkg, manga_url, read_at DESC);
            CREATE INDEX IF NOT EXISTS idx_meta_cache_kind_fetched ON metadata_cache(kind, fetched_at_ms);
            CREATE TABLE IF NOT EXISTS installed_extensions (
                pkg_name TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                version_name TEXT NOT NULL,
                version_code INTEGER NOT NULL,
                apk_sha256 TEXT NOT NULL,
                trust_origin TEXT NOT NULL,
                jar_path TEXT NOT NULL,
                ext_class TEXT NOT NULL,
                repo_url TEXT NOT NULL,
                sources_json TEXT NOT NULL,
                installed_at TEXT NOT NULL,
                icon_url TEXT NOT NULL DEFAULT '',
                icon_path TEXT NOT NULL DEFAULT '',
                media_type TEXT NOT NULL DEFAULT 'manga',
                is_nsfw INTEGER NOT NULL DEFAULT 0
            );
            CREATE TABLE IF NOT EXISTS library_items (
                stable_id TEXT PRIMARY KEY,
                content_type TEXT NOT NULL,
                source_id INTEGER NOT NULL,
                url TEXT NOT NULL,
                title TEXT NOT NULL,
                author TEXT,
                cover_url TEXT,
                original_cover_url TEXT,
                has_custom_cover INTEGER NOT NULL DEFAULT 0,
                category TEXT NOT NULL DEFAULT 'Default',
                favorite INTEGER NOT NULL DEFAULT 1,
                chapters_read INTEGER NOT NULL DEFAULT 0,
                chapters_total INTEGER NOT NULL DEFAULT 0,
                updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS external_repos (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                format TEXT NOT NULL,
                url TEXT NOT NULL,
                enabled INTEGER NOT NULL DEFAULT 1,
                item_count INTEGER NOT NULL DEFAULT 0,
                added_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS external_repo_catalog_cache (
                id TEXT PRIMARY KEY,
                repo_id TEXT NOT NULL,
                format TEXT NOT NULL,
                internal_name TEXT NOT NULL,
                name TEXT NOT NULL,
                version TEXT NOT NULL,
                url TEXT NOT NULL,
                icon_url TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                language TEXT NOT NULL DEFAULT 'en',
                tv_types_json TEXT NOT NULL DEFAULT '[]',
                authors_json TEXT NOT NULL DEFAULT '[]',
                file_hash TEXT NOT NULL DEFAULT '',
                file_size INTEGER NOT NULL DEFAULT 0,
                status INTEGER NOT NULL DEFAULT 1,
                is_nsfw INTEGER NOT NULL DEFAULT 0,
                source_id INTEGER NOT NULL DEFAULT 0,
                updated_at TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_ext_repo_cache_repo ON external_repo_catalog_cache(repo_id);
            CREATE TABLE IF NOT EXISTS installed_external_plugins (
                id TEXT PRIMARY KEY,
                repo_id TEXT NOT NULL DEFAULT '',
                format TEXT NOT NULL,
                internal_name TEXT NOT NULL,
                name TEXT NOT NULL,
                version TEXT NOT NULL,
                source_url TEXT NOT NULL,
                local_path TEXT NOT NULL DEFAULT '',
                plugin_class TEXT NOT NULL DEFAULT '',
                provider_names_json TEXT NOT NULL DEFAULT '[]',
                sha256 TEXT NOT NULL DEFAULT '',
                language TEXT NOT NULL DEFAULT 'en',
                icon_url TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                enabled INTEGER NOT NULL DEFAULT 1,
                source_id INTEGER NOT NULL DEFAULT 0,
                installed_at TEXT NOT NULL,
                has_main_page INTEGER NOT NULL DEFAULT 1,
                supports_search INTEGER NOT NULL DEFAULT 1,
                is_resolver_only INTEGER NOT NULL DEFAULT 0,
                supported_types_json TEXT NOT NULL DEFAULT '[]',
                main_pages_json TEXT NOT NULL DEFAULT '[]'
            );
            CREATE TABLE IF NOT EXISTS download_queue (
                id TEXT PRIMARY KEY,
                media_type TEXT NOT NULL,
                pkg_name TEXT NOT NULL DEFAULT '',
                source_id TEXT NOT NULL DEFAULT '',
                source_name TEXT NOT NULL DEFAULT '',
                work_title TEXT NOT NULL DEFAULT '',
                item_name TEXT NOT NULL DEFAULT '',
                item_url TEXT NOT NULL DEFAULT '',
                direct_url TEXT NOT NULL DEFAULT '',
                headers_json TEXT NOT NULL DEFAULT '{}',
                subtitle_urls_json TEXT NOT NULL DEFAULT '[]',
                preferred_quality TEXT NOT NULL DEFAULT '',
                save_as_cbz INTEGER,
                status TEXT NOT NULL DEFAULT 'queued',
                progress_pct REAL,
                bytes_done INTEGER NOT NULL DEFAULT 0,
                total_bytes INTEGER,
                units_done INTEGER NOT NULL DEFAULT 0,
                total_units INTEGER,
                saved_path TEXT,
                error TEXT,
                updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS app_settings (
                key TEXT PRIMARY KEY,
                value_json TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS tracker_accounts (
                service_id TEXT PRIMARY KEY,
                service_name TEXT NOT NULL,
                username TEXT NOT NULL DEFAULT '',
                connected INTEGER NOT NULL DEFAULT 0,
                updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS work_trackers (
                id TEXT PRIMARY KEY,
                work_key TEXT NOT NULL,
                service_id TEXT NOT NULL,
                remote_title TEXT NOT NULL,
                remote_id TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL DEFAULT 'reading',
                progress INTEGER NOT NULL DEFAULT 0,
                total_units INTEGER NOT NULL DEFAULT 0,
                score REAL NOT NULL DEFAULT 0,
                started_at TEXT NOT NULL DEFAULT '',
                finished_at TEXT NOT NULL DEFAULT '',
                updated_at TEXT NOT NULL,
                UNIQUE(work_key, service_id)
            );
            CREATE INDEX IF NOT EXISTS idx_library_type_updated ON library_items(content_type, updated_at DESC);
            CREATE INDEX IF NOT EXISTS idx_library_type_cat_title ON library_items(content_type, category, title);
            CREATE INDEX IF NOT EXISTS idx_library_type_url ON library_items(content_type, url);
            CREATE INDEX IF NOT EXISTS idx_library_type_lower_title ON library_items(content_type, lower(title));
            CREATE INDEX IF NOT EXISTS idx_history_type_lower_title ON reading_history(content_type, lower(manga_title));
            CREATE INDEX IF NOT EXISTS idx_work_trackers_work ON work_trackers(work_key);
            CREATE TABLE IF NOT EXISTS telegram_cloud_items (
                id TEXT PRIMARY KEY,
                media_type TEXT NOT NULL,
                work_title TEXT NOT NULL,
                item_name TEXT NOT NULL,
                variant TEXT NOT NULL DEFAULT 'ORIGINAL',
                file_name TEXT NOT NULL,
                file_ext TEXT NOT NULL DEFAULT '',
                size_bytes INTEGER NOT NULL DEFAULT 0,
                sha256 TEXT NOT NULL DEFAULT '',
                chat_id INTEGER NOT NULL DEFAULT 0,
                topic_id INTEGER NOT NULL DEFAULT 0,
                message_id INTEGER NOT NULL DEFAULT 0,
                file_id INTEGER NOT NULL DEFAULT 0,
                remote_file_id TEXT NOT NULL DEFAULT '',
                created_at TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_tg_cloud_items_media ON telegram_cloud_items(media_type, lower(work_title));
            CREATE TABLE IF NOT EXISTS telegram_cloud_queue (
                id TEXT PRIMARY KEY,
                direction TEXT NOT NULL,
                media_type TEXT NOT NULL,
                work_title TEXT NOT NULL,
                item_name TEXT NOT NULL,
                variant TEXT NOT NULL DEFAULT 'ORIGINAL',
                local_path TEXT NOT NULL DEFAULT '',
                chat_id INTEGER NOT NULL DEFAULT 0,
                topic_id INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'QUEUED',
                progress_bytes INTEGER NOT NULL DEFAULT 0,
                total_bytes INTEGER NOT NULL DEFAULT 0,
                sha256 TEXT NOT NULL DEFAULT '',
                retry_count INTEGER NOT NULL DEFAULT 0,
                error_msg TEXT NOT NULL DEFAULT '',
                updated_at TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_tg_cloud_queue_status ON telegram_cloud_queue(status, updated_at DESC);
            CREATE TABLE IF NOT EXISTS library_updates (
                id TEXT PRIMARY KEY,
                content_type TEXT NOT NULL,
                source_id INTEGER NOT NULL,
                source_name TEXT NOT NULL DEFAULT '',
                work_url TEXT NOT NULL,
                work_title TEXT NOT NULL,
                chapter_url TEXT NOT NULL,
                chapter_name TEXT NOT NULL,
                cover_url TEXT,
                fetched_at TEXT NOT NULL,
                is_read INTEGER NOT NULL DEFAULT 0,
                is_bookmarked INTEGER NOT NULL DEFAULT 0
            );
            CREATE INDEX IF NOT EXISTS idx_library_updates_fetched ON library_updates(fetched_at DESC);
            CREATE INDEX IF NOT EXISTS idx_library_updates_media_source ON library_updates(content_type, source_id, fetched_at DESC);
            CREATE TABLE IF NOT EXISTS library_known_chapters (
                stable_id TEXT NOT NULL,
                chapter_url TEXT NOT NULL,
                first_seen_at TEXT NOT NULL,
                PRIMARY KEY (stable_id, chapter_url)
            );
            CREATE INDEX IF NOT EXISTS idx_library_known_chapters_stable ON library_known_chapters(stable_id);",
        )
        .map_err(|e| format!("Erro criando schema SQLite: {e}"))?;
        // Gate legacy ALTER TABLE / full-table UPDATE migrations behind PRAGMA user_version.
        let user_version: i64 = conn
            .query_row("PRAGMA user_version", [], |r| r.get(0))
            .unwrap_or(0);
        if user_version < DB_SCHEMA_VERSION {
            let _ = conn.execute("ALTER TABLE installed_external_plugins ADD COLUMN has_main_page INTEGER NOT NULL DEFAULT 1", []);
            let _ = conn.execute("ALTER TABLE installed_external_plugins ADD COLUMN supports_search INTEGER NOT NULL DEFAULT 1", []);
            let _ = conn.execute("ALTER TABLE installed_external_plugins ADD COLUMN is_resolver_only INTEGER NOT NULL DEFAULT 0", []);
            let _ = conn.execute("ALTER TABLE installed_external_plugins ADD COLUMN supported_types_json TEXT NOT NULL DEFAULT '[]'", []);
            let _ = conn.execute("ALTER TABLE installed_external_plugins ADD COLUMN main_pages_json TEXT NOT NULL DEFAULT '[]'", []);
            let _ = conn.execute("ALTER TABLE library_items ADD COLUMN original_cover_url TEXT", []);
            let _ = conn.execute("ALTER TABLE library_items ADD COLUMN has_custom_cover INTEGER NOT NULL DEFAULT 0", []);
            let _ = conn.execute("ALTER TABLE extension_repos ADD COLUMN media_type TEXT NOT NULL DEFAULT 'manga'", []);
            let _ = conn.execute("ALTER TABLE extension_repos ADD COLUMN extension_count INTEGER NOT NULL DEFAULT 0", []);
            let _ = conn.execute("ALTER TABLE installed_extensions ADD COLUMN icon_url TEXT NOT NULL DEFAULT ''", []);
            let _ = conn.execute("ALTER TABLE installed_extensions ADD COLUMN icon_path TEXT NOT NULL DEFAULT ''", []);
            let _ = conn.execute("ALTER TABLE installed_extensions ADD COLUMN media_type TEXT NOT NULL DEFAULT 'manga'", []);
            let _ = conn.execute("ALTER TABLE installed_extensions ADD COLUMN is_nsfw INTEGER NOT NULL DEFAULT 0", []);
            let _ = conn.execute("ALTER TABLE installed_extensions ADD COLUMN bridge_sha256 TEXT NOT NULL DEFAULT ''", []);
            let _ = conn.execute("ALTER TABLE installed_extensions ADD COLUMN converter_version INTEGER NOT NULL DEFAULT 0", []);
            let _ = conn.execute("ALTER TABLE reading_history ADD COLUMN position_sec REAL NOT NULL DEFAULT 0", []);
            let _ = conn.execute("ALTER TABLE reading_history ADD COLUMN duration_sec REAL NOT NULL DEFAULT 0", []);
            let _ = conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_ext_media_pkg ON installed_extensions(media_type, pkg_name)",
                [],
            );
            // Reclassify legacy installed extensions safely by pkg_name / repo_url / ext_class
            let _ = conn.execute(
                "UPDATE installed_extensions SET media_type = 'anime'
                 WHERE media_type != 'anime' AND (
                     lower(pkg_name) LIKE '%animeextension%' OR
                     lower(repo_url) LIKE '%anime-extensoes%' OR
                     lower(ext_class) LIKE '%animeextension%'
                 )",
                [],
            );
            let _ = conn.execute(
                "UPDATE installed_extensions SET media_type = 'novel'
                 WHERE media_type != 'novel' AND (
                     lower(repo_url) LIKE '%novel-extensoes%' OR
                     lower(repo_url) LIKE '%novel-fonte-extensoes%' OR
                     lower(repo_url) LIKE '%lnreader%' OR
                     lower(ext_class) = 'novel-js'
                 )",
                [],
            );
            let _ = conn.execute(
                "UPDATE extension_repos SET media_type = 'anime' WHERE lower(url) LIKE '%anime-extensoes%'",
                [],
            );
            let _ = conn.execute(
                "UPDATE extension_repos SET media_type = 'novel' WHERE lower(url) LIKE '%novel-extensoes%' OR lower(url) LIKE '%novel-fonte-extensoes%' OR lower(url) LIKE '%lnreader%'",
                [],
            );
            let _ = conn.execute(
                "UPDATE repo_catalog_cache SET media_type = 'anime' WHERE lower(repo_url) LIKE '%anime-extensoes%'",
                [],
            );
            let _ = conn.execute(
                "UPDATE repo_catalog_cache SET media_type = 'novel' WHERE lower(repo_url) LIKE '%novel-extensoes%' OR lower(repo_url) LIKE '%novel-fonte-extensoes%' OR lower(repo_url) LIKE '%lnreader%'",
                [],
            );
            // R10-01: Reconcile legacy repo-installed Light Novel extensions whose repo_url pointed
            // at the individual .js bundle and whose signature_sha256 was empty.
            let _ = conn.execute(
                "UPDATE installed_extensions SET signature_sha256 = 'NOVEL_REPO'
                 WHERE media_type = 'novel' AND install_origin = 'repo' AND is_debuggable = 0 AND signature_sha256 = ''",
                [],
            );
            let novel_repo_url: Option<String> = conn
                .query_row(
                    "SELECT url FROM extension_repos WHERE media_type = 'novel' ORDER BY added_at ASC LIMIT 1",
                    [],
                    |r| r.get(0),
                )
                .ok();
            if let Some(ref nr_url) = novel_repo_url {
                let _ = conn.execute(
                    "UPDATE installed_extensions SET repo_url = ?1
                     WHERE media_type = 'novel' AND install_origin = 'repo' AND is_debuggable = 0 AND lower(repo_url) LIKE '%.js'",
                    params![nr_url],
                );
            }
            // V02 / R14-P2: Repair historical Telegram Cloud Streaming entries misclassified as MANGA
            // when explicit Streaming markers are present (never touches genuine Manga or Anime records).
            let _ = conn.execute(
                "UPDATE telegram_cloud_items SET media_type = 'STREAMING'
                 WHERE upper(media_type) = 'MANGA' AND (
                     lower(id) LIKE '%-streaming-%' OR
                     lower(id) LIKE 'tgjob-streaming-%' OR
                     lower(file_name) LIKE '%(streaming)%' OR
                     lower(work_title) LIKE '%(streaming)%'
                 )",
                [],
            );
            let _ = conn.execute(
                "UPDATE telegram_cloud_queue SET media_type = 'STREAMING'
                 WHERE upper(media_type) = 'MANGA' AND (
                     lower(id) LIKE '%-streaming-%' OR
                     lower(id) LIKE 'tgjob-streaming-%' OR
                     lower(work_title) LIKE '%(streaming)%'
                 )",
                [],
            );
            let _ = conn.execute_batch(&format!("PRAGMA user_version = {DB_SCHEMA_VERSION};"));
        }
        // Always ensure Adendo 11 columns exist even on DBs already at DB_SCHEMA_VERSION (runs once on open, not per upsert).
        let _ = conn.execute("ALTER TABLE installed_extensions ADD COLUMN signature_sha256 TEXT NOT NULL DEFAULT ''", []);
        let _ = conn.execute("ALTER TABLE installed_extensions ADD COLUMN is_debuggable INTEGER NOT NULL DEFAULT 0", []);
        let _ = conn.execute("ALTER TABLE installed_extensions ADD COLUMN install_origin TEXT NOT NULL DEFAULT 'repo'", []);
        // R22: idempotent migration for repo enable/disable toggle without bumping DB_SCHEMA_VERSION
        let _ = conn.execute(
            "ALTER TABLE extension_repos ADD COLUMN enabled INTEGER NOT NULL DEFAULT 1",
            [],
        );
        // R23.1/R24 (D-18): ensure cover-protection columns exist even on DBs already stamped at DB_SCHEMA_VERSION
        let _ = conn.execute("ALTER TABLE library_items ADD COLUMN original_cover_url TEXT", []);
        let _ = conn.execute(
            "ALTER TABLE library_items ADD COLUMN has_custom_cover INTEGER NOT NULL DEFAULT 0",
            [],
        );
        let db = Self {
            conn: std::sync::Arc::new(Mutex::new(conn)),
        };
        let _ = db.migrate_external_source_ids_sha256_to_md5();
        let _ = db.migrate_legacy_novel_source_ids();
        Ok(db)
    }

    pub fn upsert_repo(
        &self,
        url: &str,
        name: &str,
        format: &str,
        signing_key: &str,
    ) -> Result<(), String> {
        self.upsert_repo_full(url, name, format, signing_key, "manga", 0)
    }

    pub fn upsert_repo_full(
        &self,
        url: &str,
        name: &str,
        format: &str,
        signing_key: &str,
        media_type: &str,
        extension_count: usize,
    ) -> Result<(), String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO extension_repos (url, name, format, signing_key, media_type, extension_count, added_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(url) DO UPDATE SET name=?2, format=?3, signing_key=?4, media_type=?5, extension_count=?6, added_at=?7",
            params![url, name, format, signing_key, media_type, extension_count as i64, now],
        )
        .map_err(|e| format!("Erro salvando repositório: {e}"))?;
        Ok(())
    }

    pub fn list_repos(&self, media_type: Option<&str>) -> Result<Vec<ExtensionRepoMeta>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mapper = |r: &rusqlite::Row<'_>| {
            Ok(ExtensionRepoMeta {
                url: r.get(0)?,
                name: r.get(1)?,
                format: r.get(2)?,
                signing_key: r.get(3)?,
                media_type: r.get(4)?,
                extension_count: r.get(5)?,
                added_at: r.get(6)?,
                enabled: r.get::<_, i64>(7).unwrap_or(1) != 0,
            })
        };
        let mut out = Vec::new();
        if let Some(mt) = media_type {
            let mut stmt = conn
                .prepare("SELECT url, name, format, signing_key, media_type, extension_count, added_at, COALESCE(enabled, 1) FROM extension_repos WHERE media_type=?1 ORDER BY name ASC")
                .map_err(|e| e.to_string())?;
            let rows = stmt.query_map(params![mt], mapper).map_err(|e| e.to_string())?;
            for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        } else {
            let mut stmt = conn
                .prepare("SELECT url, name, format, signing_key, media_type, extension_count, added_at, COALESCE(enabled, 1) FROM extension_repos ORDER BY name ASC")
                .map_err(|e| e.to_string())?;
            let rows = stmt.query_map([], mapper).map_err(|e| e.to_string())?;
            for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        }
        Ok(out)
    }

    pub fn toggle_repo(&self, url: &str, enabled: bool) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "UPDATE extension_repos SET enabled=?1 WHERE url=?2",
            params![if enabled { 1i64 } else { 0i64 }, url],
        )
        .map_err(|e| format!("Erro atualizando status do repositório: {e}"))?;
        Ok(())
    }

    pub fn update_repo_meta(
        &self,
        old_url: &str,
        new_url: &str,
        new_name: &str,
        media_type: &str,
    ) -> Result<(), String> {
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        if old_url != new_url {
            let exists: i64 = tx
                .query_row(
                    "SELECT COUNT(*) FROM extension_repos WHERE url=?1",
                    params![new_url],
                    |r| r.get(0),
                )
                .unwrap_or(0);
            if exists > 0 {
                return Err("Já existe um repositório cadastrado com esta URL.".to_string());
            }
            tx.execute(
                "UPDATE extension_repos SET url=?1, name=?2, media_type=?3 WHERE url=?4",
                params![new_url, new_name, media_type, old_url],
            )
            .map_err(|e| e.to_string())?;
            tx.execute(
                "UPDATE repo_catalog_cache SET repo_url=?1, media_type=?2 WHERE repo_url=?3",
                params![new_url, media_type, old_url],
            )
            .map_err(|e| e.to_string())?;
        } else {
            tx.execute(
                "UPDATE extension_repos SET name=?1, media_type=?2 WHERE url=?3",
                params![new_name, media_type, old_url],
            )
            .map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn remove_repo(&self, url: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("DELETE FROM extension_repos WHERE url=?1", params![url]).map_err(|e| e.to_string())?;
        conn.execute("DELETE FROM repo_catalog_cache WHERE repo_url=?1", params![url]).map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn save_repo_catalog_cache(&self, repo_url: &str, media_type: &str, catalog_json: &str) -> Result<(), String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO repo_catalog_cache (repo_url, media_type, catalog_json, updated_at)
             VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(repo_url) DO UPDATE SET media_type=?2, catalog_json=?3, updated_at=?4",
            params![repo_url, media_type, catalog_json, now],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn load_repo_catalog_caches(&self, media_type: Option<&str>) -> Result<Vec<String>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut out = Vec::new();
        if let Some(mt) = media_type {
            let mut stmt = conn
                .prepare("SELECT c.catalog_json FROM repo_catalog_cache c LEFT JOIN extension_repos r ON r.url = c.repo_url WHERE c.media_type=?1 AND COALESCE(r.enabled, 1) != 0 ORDER BY c.updated_at DESC")
                .map_err(|e| e.to_string())?;
            let rows = stmt.query_map(params![mt], |r| r.get::<_, String>(0)).map_err(|e| e.to_string())?;
            for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        } else {
            let mut stmt = conn
                .prepare("SELECT c.catalog_json FROM repo_catalog_cache c LEFT JOIN extension_repos r ON r.url = c.repo_url WHERE COALESCE(r.enabled, 1) != 0 ORDER BY c.updated_at DESC")
                .map_err(|e| e.to_string())?;
            let rows = stmt.query_map([], |r| r.get::<_, String>(0)).map_err(|e| e.to_string())?;
            for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        }
        Ok(out)
    }

    pub fn record_history(&self, item: &HistoryEntryDto) -> Result<(), String> {
        let title = item.manga_title.trim();
        let manga_url = item.manga_url.trim();
        let chapter_url = item.chapter_url.trim();
        if title.is_empty() || manga_url.is_empty() || chapter_url.is_empty() {
            return Err("Histórico rejeitado: título, URL da obra ou URL do capítulo vazio.".into());
        }
        let canonical_type = infer_extension_media_type(&item.source_pkg, "", "", &item.content_type);
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;

        // Preserve any existing valid cover if incoming cover is empty/null
        let incoming_cover = item.cover_url.as_deref().map(str::trim).filter(|s| !s.is_empty());
        let resolved_cover: Option<String> = match incoming_cover {
            Some(c) => Some(c.to_string()),
            None => conn
                .query_row(
                    "SELECT cover_url FROM reading_history
                     WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3 AND cover_url IS NOT NULL AND cover_url != ''
                     LIMIT 1",
                    params![canonical_type, item.source_pkg, manga_url],
                    |r| r.get::<_, String>(0),
                )
                .ok(),
        };

        // 1. Update per-chapter progress (preserves every chapter/episode read state)
        let completed = if item.duration_sec > 30.0 && item.position_sec / item.duration_sec >= 0.85 { 1i64 } else { 0i64 };
        conn.execute(
            "INSERT INTO chapter_progress (
                content_type, source_pkg, manga_url, chapter_url, chapter_name,
                page_index, position_sec, duration_sec, completed, read_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
            ON CONFLICT(content_type, source_pkg, manga_url, chapter_url) DO UPDATE SET
                chapter_name=excluded.chapter_name,
                page_index=excluded.page_index,
                position_sec=excluded.position_sec,
                duration_sec=CASE WHEN excluded.duration_sec > 0 THEN excluded.duration_sec ELSE chapter_progress.duration_sec END,
                completed=CASE WHEN excluded.completed = 1 THEN 1 ELSE chapter_progress.completed END,
                read_at=excluded.read_at",
            params![
                canonical_type, item.source_pkg, manga_url, chapter_url,
                item.chapter_name, item.page_index, item.position_sec, item.duration_sec,
                completed, now
            ],
        )
        .map_err(|e| e.to_string())?;

        // 2. Deduplicate reading_history strictly per (content_type, source_pkg, manga_url)
        conn.execute(
            "DELETE FROM reading_history WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3",
            params![canonical_type, item.source_pkg, manga_url],
        )
        .ok();
        conn.execute(
            "INSERT INTO reading_history (
                content_type, manga_title, manga_url, chapter_name, chapter_url,
                source_pkg, source_id, cover_url, page_index, position_sec, duration_sec, read_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
            params![
                canonical_type, title, manga_url, item.chapter_name,
                chapter_url, item.source_pkg, item.source_id, resolved_cover,
                item.page_index, item.position_sec, item.duration_sec, now
            ],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    fn list_history_internal(&self, content_type: Option<&str>, limit: Option<i64>) -> Result<Vec<HistoryEntryDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mapper = |r: &rusqlite::Row<'_>| {
            Ok(HistoryEntryDto {
                content_type: r.get(0)?,
                manga_title: r.get(1)?,
                manga_url: r.get(2)?,
                chapter_name: r.get(3)?,
                chapter_url: r.get(4)?,
                source_pkg: r.get(5)?,
                source_id: r.get(6)?,
                cover_url: r.get(7)?,
                page_index: r.get(8)?,
                position_sec: r.get::<_, f64>(9).unwrap_or(0.0),
                duration_sec: r.get::<_, f64>(10).unwrap_or(0.0),
                read_at: r.get(11)?,
            })
        };
        let mut out = Vec::new();
        let limit_sql = match limit {
            Some(n) => format!(" LIMIT {}", n.max(1)),
            None => String::new(),
        };
        if let Some(ct) = content_type {
            let sql = format!("SELECT content_type, manga_title, manga_url, chapter_name, chapter_url, source_pkg, source_id, cover_url, page_index, position_sec, duration_sec, read_at FROM reading_history WHERE content_type=?1 AND trim(manga_title) != '' ORDER BY read_at DESC{limit_sql}");
            let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
            let rows = stmt.query_map(params![ct], mapper).map_err(|e| e.to_string())?;
            for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        } else {
            let sql = format!("SELECT content_type, manga_title, manga_url, chapter_name, chapter_url, source_pkg, source_id, cover_url, page_index, position_sec, duration_sec, read_at FROM reading_history WHERE trim(manga_title) != '' ORDER BY read_at DESC{limit_sql}");
            let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
            let rows = stmt.query_map([], mapper).map_err(|e| e.to_string())?;
            for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        }
        Ok(out)
    }

    /// Paginated history listing for UI responsiveness (caps at 200 most recent works).
    pub fn list_history(&self, content_type: Option<&str>) -> Result<Vec<HistoryEntryDto>, String> {
        self.list_history_internal(content_type, Some(200))
    }

    /// Complete, untruncated history listing for backup export, import preview, sync, and profile stats.
    pub fn list_all_history(&self, content_type: Option<&str>) -> Result<Vec<HistoryEntryDto>, String> {
        self.list_history_internal(content_type, None)
    }

    pub fn list_history_paged(
        &self,
        content_type: Option<&str>,
        query: Option<&str>,
        limit: i64,
        offset: i64,
    ) -> Result<HistoryPageDto, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let lim = limit.clamp(1, 1000);
        let off = offset.max(0);
        let q_trim = query.unwrap_or("").trim().to_lowercase();
        let ct_trim = content_type.unwrap_or("").trim().to_lowercase();
        let mut clauses = vec!["trim(manga_title) != ''".to_string()];
        let mut binds: Vec<rusqlite::types::Value> = Vec::new();
        if !ct_trim.is_empty() && ct_trim != "all" {
            clauses.push(format!("content_type = ?{}", binds.len() + 1));
            binds.push(rusqlite::types::Value::Text(ct_trim));
        }
        if !q_trim.is_empty() {
            let p = format!("%{q_trim}%");
            clauses.push(format!("(lower(manga_title) LIKE ?{} OR lower(chapter_name) LIKE ?{})", binds.len() + 1, binds.len() + 2));
            binds.push(rusqlite::types::Value::Text(p.clone()));
            binds.push(rusqlite::types::Value::Text(p));
        }
        let where_sql = clauses.join(" AND ");
        let count_sql = format!("SELECT COUNT(*) FROM reading_history WHERE {where_sql}");
        let total: i64 = conn
            .query_row(&count_sql, rusqlite::params_from_iter(binds.iter()), |r| r.get(0))
            .unwrap_or(0);
        let mut page_binds = binds;
        page_binds.push(rusqlite::types::Value::Integer(lim));
        page_binds.push(rusqlite::types::Value::Integer(off));
        let sql = format!(
            "SELECT content_type, manga_title, manga_url, chapter_name, chapter_url,
                    source_pkg, source_id, cover_url, page_index, position_sec, duration_sec, read_at
             FROM reading_history WHERE {where_sql}
             ORDER BY read_at DESC LIMIT ?{} OFFSET ?{}",
            page_binds.len() - 1,
            page_binds.len()
        );
        let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map(rusqlite::params_from_iter(page_binds.iter()), |r| {
                Ok(HistoryEntryDto {
                    content_type: r.get(0)?,
                    manga_title: r.get(1)?,
                    manga_url: r.get(2)?,
                    chapter_name: r.get(3)?,
                    chapter_url: r.get(4)?,
                    source_pkg: r.get(5)?,
                    source_id: r.get(6)?,
                    cover_url: r.get(7)?,
                    page_index: r.get(8)?,
                    position_sec: r.get::<_, f64>(9).unwrap_or(0.0),
                    duration_sec: r.get::<_, f64>(10).unwrap_or(0.0),
                    read_at: r.get(11)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut items = Vec::new();
        for r in rows {
            items.push(r.map_err(|e| e.to_string())?);
        }
        Ok(HistoryPageDto { items, total, limit: lim, offset: off })
    }

    pub fn delete_history_item_all(&self, content_type: &str, source_pkg: &str, manga_url: &str) -> Result<usize, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let n = conn
            .execute(
                "DELETE FROM reading_history WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3",
                params![content_type, source_pkg, manga_url],
            )
            .map_err(|e| e.to_string())?;
        let _ = conn.execute(
            "UPDATE chapter_progress SET read_at='' WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3",
            params![content_type, source_pkg, manga_url],
        );
        Ok(n)
    }

    pub fn list_library_updates(
        &self,
        content_type: Option<&str>,
        source_id: Option<i64>,
        unread_only: bool,
        bookmarked_only: bool,
        limit: i64,
        offset: i64,
    ) -> Result<Vec<LibraryUpdateDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let lim = limit.clamp(1, 1000);
        let off = offset.max(0);
        let mut clauses: Vec<String> = vec!["1=1".into()];
        let mut binds: Vec<rusqlite::types::Value> = Vec::new();
        if let Some(ct) = content_type.map(|s| s.trim().to_lowercase()).filter(|s| !s.is_empty() && s != "all") {
            clauses.push(format!("content_type = ?{}", binds.len() + 1));
            binds.push(rusqlite::types::Value::Text(ct));
        }
        if let Some(sid) = source_id {
            clauses.push(format!("source_id = ?{}", binds.len() + 1));
            binds.push(rusqlite::types::Value::Integer(sid));
        }
        if unread_only {
            clauses.push("is_read = 0".into());
        }
        if bookmarked_only {
            clauses.push("is_bookmarked = 1".into());
        }
        binds.push(rusqlite::types::Value::Integer(lim));
        binds.push(rusqlite::types::Value::Integer(off));
        let sql = format!(
            "SELECT id, content_type, source_id, source_name, work_url, work_title,
                    chapter_url, chapter_name, cover_url, fetched_at, is_read, is_bookmarked
             FROM library_updates WHERE {}
             ORDER BY fetched_at DESC LIMIT ?{} OFFSET ?{}",
            clauses.join(" AND "),
            binds.len() - 1,
            binds.len()
        );
        let mut stmt = conn.prepare(&sql).map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map(rusqlite::params_from_iter(binds.iter()), |r| {
                Ok(LibraryUpdateDto {
                    id: r.get(0)?,
                    content_type: r.get(1)?,
                    source_id: r.get(2)?,
                    source_name: r.get(3)?,
                    work_url: r.get(4)?,
                    work_title: r.get(5)?,
                    chapter_url: r.get(6)?,
                    chapter_name: r.get(7)?,
                    cover_url: r.get(8)?,
                    fetched_at: r.get(9)?,
                    is_read: r.get::<_, i64>(10).unwrap_or(0) != 0,
                    is_bookmarked: r.get::<_, i64>(11).unwrap_or(0) != 0,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    pub fn upsert_library_updates(&self, items: &[LibraryUpdateDto]) -> Result<usize, String> {
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let mut count = 0usize;
        for it in items {
            let ct = if it.content_type.trim().is_empty() { "manga".into() } else { it.content_type.trim().to_lowercase() };
            let id = if it.id.trim().is_empty() {
                format!("{ct}:{}:{}", it.source_id, it.chapter_url.trim())
            } else {
                it.id.trim().to_string()
            };
            tx.execute(
                "INSERT INTO library_updates (
                    id, content_type, source_id, source_name, work_url, work_title,
                    chapter_url, chapter_name, cover_url, fetched_at, is_read, is_bookmarked
                ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)
                ON CONFLICT(id) DO UPDATE SET
                    source_name = excluded.source_name,
                    work_title = excluded.work_title,
                    chapter_name = excluded.chapter_name,
                    cover_url = COALESCE(NULLIF(excluded.cover_url, ''), library_updates.cover_url)",
                params![
                    id,
                    ct,
                    it.source_id,
                    it.source_name,
                    it.work_url,
                    it.work_title,
                    it.chapter_url,
                    it.chapter_name,
                    it.cover_url,
                    it.fetched_at,
                    if it.is_read { 1i64 } else { 0i64 },
                    if it.is_bookmarked { 1i64 } else { 0i64 },
                ],
            )
            .map_err(|e| e.to_string())?;
            count += 1;
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(count)
    }

    pub fn sync_library_work_chapters(
        &self,
        stable_id: &str,
        content_type: &str,
        source_id: i64,
        source_name: &str,
        work_url: &str,
        work_title: &str,
        cover_url: Option<&str>,
        chapters: &[LibraryChapterRef],
        seed_only: bool,
    ) -> Result<SyncLibraryChaptersResult, String> {
        // Deduplicate strictly by non-empty URL while preserving order.
        // Do NOT deduplicate by chapter name — distinct URLs with the same title are valid.
        let mut seen_urls = std::collections::HashSet::<String>::new();
        let mut dedup = Vec::<(String, String)>::new();
        for ch in chapters {
            let url = ch.url.trim();
            if url.is_empty() {
                continue;
            }
            if seen_urls.insert(url.to_string()) {
                dedup.push((url.to_string(), ch.name.trim().to_string()));
            }
        }

        let ct = if content_type.trim().is_empty() {
            "manga".to_string()
        } else {
            content_type.trim().to_ascii_lowercase()
        };
        let now = chrono::Utc::now().to_rfc3339();
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.transaction().map_err(|e| e.to_string())?;

        let mut known = std::collections::HashSet::<String>::new();
        {
            let mut stmt = tx
                .prepare("SELECT chapter_url FROM library_known_chapters WHERE stable_id = ?1")
                .map_err(|e| e.to_string())?;
            let rows = stmt
                .query_map(params![stable_id], |r| r.get::<_, String>(0))
                .map_err(|e| e.to_string())?;
            for r in rows {
                known.insert(r.map_err(|e| e.to_string())?);
            }
        }

        if seed_only || known.is_empty() {
            for (url, _) in &dedup {
                tx.execute(
                    "INSERT OR IGNORE INTO library_known_chapters (stable_id, chapter_url, first_seen_at) VALUES (?1, ?2, ?3)",
                    params![stable_id, url, now],
                )
                .map_err(|e| e.to_string())?;
            }
            if !dedup.is_empty() {
                tx.execute(
                    "UPDATE library_items SET chapters_total = ?1 WHERE stable_id = ?2",
                    params![dedup.len() as i64, stable_id],
                )
                .map_err(|e| e.to_string())?;
            }
            tx.commit().map_err(|e| e.to_string())?;
            return Ok(SyncLibraryChaptersResult {
                new_count: 0,
                total_chapters: dedup.len(),
                inserted_updates: 0,
            });
        }

        let mut completed = std::collections::HashSet::<String>::new();
        {
            let mut stmt = tx
                .prepare(
                    "SELECT chapter_url FROM chapter_progress WHERE content_type = ?1 AND manga_url = ?2 AND completed = 1",
                )
                .map_err(|e| e.to_string())?;
            let rows = stmt
                .query_map(params![ct, work_url], |r| r.get::<_, String>(0))
                .map_err(|e| e.to_string())?;
            for r in rows {
                completed.insert(r.map_err(|e| e.to_string())?);
            }
        }

        let mut new_count = 0usize;
        let mut inserted_updates = 0usize;
        for (url, name) in &dedup {
            if known.contains(url) {
                continue;
            }
            let added = tx
                .execute(
                    "INSERT OR IGNORE INTO library_known_chapters (stable_id, chapter_url, first_seen_at) VALUES (?1, ?2, ?3)",
                    params![stable_id, url, now],
                )
                .map_err(|e| e.to_string())?;
            if added == 0 {
                continue;
            }
            new_count += 1;
            let id = format!("{ct}:{source_id}:{url}");
            let is_read = if completed.contains(url) { 1i64 } else { 0i64 };
            let up = tx
                .execute(
                    "INSERT INTO library_updates (
                        id, content_type, source_id, source_name, work_url, work_title,
                        chapter_url, chapter_name, cover_url, fetched_at, is_read, is_bookmarked
                    ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, 0)
                    ON CONFLICT(id) DO UPDATE SET
                        source_name = excluded.source_name,
                        work_title = excluded.work_title,
                        chapter_name = excluded.chapter_name,
                        cover_url = COALESCE(NULLIF(excluded.cover_url, ''), library_updates.cover_url)",
                    params![
                        id,
                        ct,
                        source_id,
                        source_name,
                        work_url,
                        work_title,
                        url,
                        name,
                        cover_url,
                        now,
                        is_read,
                    ],
                )
                .map_err(|e| e.to_string())?;
            inserted_updates += up;
        }
        if !dedup.is_empty() {
            tx.execute(
                "UPDATE library_items SET chapters_total = ?1 WHERE stable_id = ?2",
                params![dedup.len() as i64, stable_id],
            )
            .map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(SyncLibraryChaptersResult {
            new_count,
            total_chapters: dedup.len(),
            inserted_updates,
        })
    }

    pub fn set_updates_read(&self, ids: &[String], read: bool) -> Result<usize, String> {
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let flag = if read { 1i64 } else { 0i64 };
        let mut updated = 0usize;
        for id in ids {
            updated += tx
                .execute("UPDATE library_updates SET is_read = ?1 WHERE id = ?2", params![flag, id])
                .map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(updated)
    }

    pub fn set_updates_bookmarked(&self, ids: &[String], bookmarked: bool) -> Result<usize, String> {
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let flag = if bookmarked { 1i64 } else { 0i64 };
        let mut updated = 0usize;
        for id in ids {
            updated += tx
                .execute("UPDATE library_updates SET is_bookmarked = ?1 WHERE id = ?2", params![flag, id])
                .map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(updated)
    }

    pub fn clear_library_updates(&self) -> Result<usize, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("DELETE FROM library_updates", []).map_err(|e| e.to_string())
    }

    pub fn rename_library_category(&self, old_name: &str, new_name: &str) -> Result<usize, String> {
        let old_t = old_name.trim();
        let new_t = new_name.trim();
        if old_t.is_empty() || new_t.is_empty() {
            return Err("Category name cannot be empty.".into());
        }
        let low_old = old_t.to_lowercase();
        let low_new = new_t.to_lowercase();
        if low_old == "default" || low_old == "padrão" || low_old == "padrao" {
            return Err("Default category cannot be renamed.".into());
        }
        if low_new == "default" || low_new == "padrão" || low_new == "padrao" {
            return Err("Reserved category name.".into());
        }
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let updated = tx
            .execute(
                "UPDATE library_items SET category = ?1 WHERE lower(trim(category)) = lower(trim(?2))",
                params![new_t, old_t],
            )
            .map_err(|e| e.to_string())?;
        if let Ok(raw) = tx.query_row(
            "SELECT value_json FROM app_settings WHERE key = 'library.categories'",
            [],
            |r| r.get::<_, String>(0),
        ) {
            if let Ok(mut list) = serde_json::from_str::<Vec<String>>(&raw) {
                for c in &mut list {
                    if c.trim().eq_ignore_ascii_case(old_t) {
                        *c = new_t.to_string();
                    }
                }
                let mut seen = HashSet::new();
                list.retain(|c| seen.insert(c.trim().to_lowercase()));
                if let Ok(json) = serde_json::to_string(&list) {
                    let _ = tx.execute(
                        "INSERT OR REPLACE INTO app_settings(key, value_json) VALUES ('library.categories', ?1)",
                        params![json],
                    );
                }
            }
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(updated)
    }

    pub fn delete_library_category(&self, name: &str) -> Result<usize, String> {
        let target = name.trim();
        let low = target.to_lowercase();
        if target.is_empty() || low == "default" || low == "padrão" || low == "padrao" {
            return Err("Default category cannot be deleted.".into());
        }
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let reassigned = tx
            .execute(
                "UPDATE library_items SET category = 'Default' WHERE lower(trim(category)) = lower(trim(?1))",
                params![target],
            )
            .map_err(|e| e.to_string())?;
        if let Ok(raw) = tx.query_row(
            "SELECT value_json FROM app_settings WHERE key = 'library.categories'",
            [],
            |r| r.get::<_, String>(0),
        ) {
            if let Ok(mut list) = serde_json::from_str::<Vec<String>>(&raw) {
                list.retain(|c| !c.trim().eq_ignore_ascii_case(target));
                if !list.iter().any(|c| c.trim().eq_ignore_ascii_case("default")) {
                    list.insert(0, "Default".into());
                }
                if let Ok(json) = serde_json::to_string(&list) {
                    let _ = tx.execute(
                        "INSERT OR REPLACE INTO app_settings(key, value_json) VALUES ('library.categories', ?1)",
                        params![json],
                    );
                }
            }
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(reassigned)
    }

    pub fn delete_history_item(&self, content_type: &str, source_pkg: &str, manga_url: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        // Android historyView.sq semantics: reset latest chapter's read_at and fall back to next most recent chapter/episode.
        let prev_meta: Option<(String, String, String, Option<String>)> = conn
            .query_row(
                "SELECT chapter_url, manga_title, source_id, cover_url FROM reading_history
                 WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3 ORDER BY read_at DESC LIMIT 1",
                params![content_type, source_pkg, manga_url],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .ok();
        conn.execute(
            "DELETE FROM reading_history WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3",
            params![content_type, source_pkg, manga_url],
        )
        .map_err(|e| e.to_string())?;
        if let Some((latest_ch_url, manga_title, source_id, cover_url)) = prev_meta {
            let _ = conn.execute(
                "UPDATE chapter_progress SET read_at='' WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3 AND chapter_url=?4",
                params![content_type, source_pkg, manga_url, latest_ch_url],
            );
            let fallback: Option<(String, String, i64, f64, f64, String)> = conn
                .query_row(
                    "SELECT chapter_url, chapter_name, page_index, position_sec, duration_sec, read_at
                     FROM chapter_progress
                     WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3 AND read_at != ''
                     ORDER BY read_at DESC LIMIT 1",
                    params![content_type, source_pkg, manga_url],
                    |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?, r.get(5)?)),
                )
                .ok();
            if let Some((ch_url, ch_name, page_idx, pos_sec, dur_sec, read_at)) = fallback {
                conn.execute(
                    "INSERT INTO reading_history (
                        content_type, manga_title, manga_url, chapter_name, chapter_url,
                        source_pkg, source_id, cover_url, page_index, position_sec, duration_sec, read_at
                    ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
                    params![
                        content_type, manga_title, manga_url, ch_name, ch_url,
                        source_pkg, source_id, cover_url, page_idx, pos_sec, dur_sec, read_at
                    ],
                )
                .map_err(|e| e.to_string())?;
            }
        }
        Ok(())
    }

    /// Attempts to recover a missing cover URL from library_items or metadata_cache.
    pub fn lookup_cover_for_work(&self, content_type: &str, manga_url: &str, manga_title: &str) -> Option<String> {
        let conn = self.conn.lock().ok()?;
        let from_lib: Option<String> = conn
            .query_row(
                "SELECT cover_url FROM library_items
                 WHERE content_type=?1 AND (url=?2 OR lower(title)=lower(?3))
                   AND cover_url IS NOT NULL AND trim(cover_url) != ''
                 LIMIT 1",
                params![content_type, manga_url, manga_title],
                |r| r.get(0),
            )
            .ok();
        if from_lib.is_some() {
            return from_lib;
        }
        let from_hist: Option<String> = conn
            .query_row(
                "SELECT cover_url FROM reading_history
                 WHERE content_type=?1 AND lower(manga_title)=lower(?2)
                   AND cover_url IS NOT NULL AND trim(cover_url) != ''
                 LIMIT 1",
                params![content_type, manga_title],
                |r| r.get(0),
            )
            .ok();
        from_hist
    }

    /// Batch-resolves missing covers for multiple `(content_type, url, title)` tuples
    /// using at most two table scans instead of N+1 per-item queries.
    pub fn lookup_covers_for_items(&self, keys: &[(&str, &str, &str)]) -> HashMap<(String, String, String), String> {
        let mut resolved = HashMap::new();
        if keys.is_empty() {
            return resolved;
        }
        let Ok(conn) = self.conn.lock() else {
            return resolved;
        };
        let mut lib_by_url: HashMap<(String, String), String> = HashMap::new();
        let mut lib_by_title: HashMap<(String, String), String> = HashMap::new();
        if let Ok(mut stmt) = conn.prepare(
            "SELECT content_type, url, lower(title), cover_url FROM library_items
             WHERE cover_url IS NOT NULL AND trim(cover_url) != ''",
        ) {
            if let Ok(rows) = stmt.query_map([], |r| {
                Ok((
                    r.get::<_, String>(0)?,
                    r.get::<_, String>(1)?,
                    r.get::<_, String>(2)?,
                    r.get::<_, String>(3)?,
                ))
            }) {
                for r in rows.flatten() {
                    lib_by_url.entry((r.0.clone(), r.1)).or_insert_with(|| r.3.clone());
                    lib_by_title.entry((r.0, r.2)).or_insert(r.3);
                }
            }
        }
        let unresolved: Vec<(&str, &str, &str)> = if lib_by_url.is_empty() && lib_by_title.is_empty() {
            keys.to_vec()
        } else {
            let mut missing = Vec::new();
            for &(ct, url, title) in keys {
                if let Some(c) = lib_by_url
                    .get(&(ct.to_string(), url.to_string()))
                    .or_else(|| lib_by_title.get(&(ct.to_string(), title.to_lowercase())))
                {
                    resolved.insert((ct.to_string(), url.to_string(), title.to_string()), c.clone());
                } else {
                    missing.push((ct, url, title));
                }
            }
            missing
        };
        if !unresolved.is_empty() {
            let mut hist_by_title: HashMap<(String, String), String> = HashMap::new();
            if let Ok(mut stmt) = conn.prepare(
                "SELECT content_type, lower(manga_title), cover_url FROM reading_history
                 WHERE cover_url IS NOT NULL AND trim(cover_url) != ''",
            ) {
                if let Ok(rows) = stmt.query_map([], |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, String>(1)?,
                        r.get::<_, String>(2)?,
                    ))
                }) {
                    for r in rows.flatten() {
                        hist_by_title.entry((r.0, r.1)).or_insert(r.2);
                    }
                }
            }
            if hist_by_title.is_empty() {
                return resolved;
            }
            for (ct, url, title) in unresolved {
                if let Some(c) = hist_by_title.get(&(ct.to_string(), title.to_lowercase())) {
                    resolved.insert((ct.to_string(), url.to_string(), title.to_string()), c.clone());
                }
            }
        }
        resolved
    }

    /// Runs a conditional one-time VACUUM when freelist ratio >= 20% and free disk space >= 3x DB size.
    pub fn maybe_vacuum_if_needed(&self, db_path: &Path) -> Result<serde_json::Value, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let _ = conn.execute_batch("PRAGMA wal_checkpoint(TRUNCATE);");
        let before_bytes = std::fs::metadata(db_path).map(|m| m.len()).unwrap_or(0);
        let page_count: i64 = conn.query_row("PRAGMA page_count", [], |r| r.get(0)).unwrap_or(0);
        let freelist: i64 = conn.query_row("PRAGMA freelist_count", [], |r| r.get(0)).unwrap_or(0);
        let ratio = if page_count > 0 { (freelist as f64) / (page_count as f64) } else { 0.0 };
        if before_bytes == 0 || ratio < 0.20 {
            return Ok(serde_json::json!({ "vacuumed": false, "reason": "freelist_below_20pct", "beforeBytes": before_bytes, "freelistRatio": ratio }));
        }
        #[cfg(unix)]
        let free_bytes = {
            use std::ffi::CString;
            let dir = db_path.parent().unwrap_or_else(|| Path::new("."));
            if let Ok(c) = CString::new(dir.to_string_lossy().as_bytes()) {
                unsafe {
                    let mut vfs: libc::statvfs = std::mem::zeroed();
                    if libc::statvfs(c.as_ptr(), &mut vfs) == 0 {
                        (vfs.f_bavail as u64).saturating_mul(vfs.f_frsize as u64)
                    } else {
                        0
                    }
                }
            } else {
                0
            }
        };
        #[cfg(not(unix))]
        let free_bytes: u64 = 0;
        if free_bytes < before_bytes.saturating_mul(3) {
            return Ok(serde_json::json!({ "vacuumed": false, "reason": "insufficient_disk_3x", "beforeBytes": before_bytes, "freeBytes": free_bytes, "freelistRatio": ratio }));
        }
        conn.execute_batch("VACUUM; PRAGMA wal_checkpoint(TRUNCATE);").map_err(|e| format!("VACUUM falhou: {e}"))?;
        let after_bytes = std::fs::metadata(db_path).map(|m| m.len()).unwrap_or(before_bytes);
        Ok(serde_json::json!({ "vacuumed": true, "beforeBytes": before_bytes, "afterBytes": after_bytes, "freelistRatio": ratio }))
    }

    pub fn clear_history(&self, content_type: Option<&str>) -> Result<usize, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let n = match content_type {
            Some(ct) => conn.execute("DELETE FROM reading_history WHERE content_type=?1", params![ct]),
            None => conn.execute("DELETE FROM reading_history", []),
        }
        .map_err(|e| e.to_string())?;
        Ok(n)
    }

    pub fn get_chapter_progress(&self, content_type: &str, source_pkg: &str, manga_url: &str, chapter_url: &str) -> Result<Option<ChapterProgressDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        match conn.query_row(
            "SELECT content_type, source_pkg, manga_url, chapter_url, chapter_name, page_index, position_sec, duration_sec, completed, read_at
             FROM chapter_progress WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3 AND chapter_url=?4",
            params![content_type, source_pkg, manga_url, chapter_url],
            |r| Ok(ChapterProgressDto {
                content_type: r.get(0)?,
                source_pkg: r.get(1)?,
                manga_url: r.get(2)?,
                chapter_url: r.get(3)?,
                chapter_name: r.get(4)?,
                page_index: r.get(5)?,
                position_sec: r.get(6)?,
                duration_sec: r.get(7)?,
                completed: r.get::<_, i64>(8)? != 0,
                read_at: r.get(9)?,
            }),
        ) {
            Ok(v) => Ok(Some(v)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e.to_string()),
        }
    }

    pub fn upsert_chapter_progress(&self, p: &ChapterProgressDto) -> Result<(), String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO chapter_progress (
                content_type, source_pkg, manga_url, chapter_url, chapter_name,
                page_index, position_sec, duration_sec, completed, read_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
            ON CONFLICT(content_type, source_pkg, manga_url, chapter_url) DO UPDATE SET
                chapter_name=excluded.chapter_name,
                page_index=excluded.page_index,
                position_sec=excluded.position_sec,
                duration_sec=CASE WHEN excluded.duration_sec > 0 THEN excluded.duration_sec ELSE chapter_progress.duration_sec END,
                completed=CASE WHEN excluded.completed = 1 THEN 1 ELSE chapter_progress.completed END,
                read_at=excluded.read_at",
            params![
                p.content_type, p.source_pkg, p.manga_url, p.chapter_url, p.chapter_name,
                p.page_index, p.position_sec, p.duration_sec, if p.completed { 1i64 } else { 0i64 }, now
            ],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    /// Explicit read/unread mutation from WorkDetail: allows persisting completed=0.
    pub fn set_chapter_progress_explicit(&self, p: &ChapterProgressDto) -> Result<(), String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO chapter_progress (
                content_type, source_pkg, manga_url, chapter_url, chapter_name,
                page_index, position_sec, duration_sec, completed, read_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
            ON CONFLICT(content_type, source_pkg, manga_url, chapter_url) DO UPDATE SET
                chapter_name=CASE WHEN excluded.chapter_name != '' THEN excluded.chapter_name ELSE chapter_progress.chapter_name END,
                page_index=CASE WHEN excluded.completed = 0 THEN 0 ELSE MAX(chapter_progress.page_index, excluded.page_index) END,
                position_sec=CASE WHEN excluded.completed = 0 THEN 0 ELSE MAX(chapter_progress.position_sec, excluded.position_sec) END,
                duration_sec=CASE WHEN excluded.duration_sec > 0 THEN excluded.duration_sec ELSE chapter_progress.duration_sec END,
                completed=excluded.completed,
                read_at=excluded.read_at",
            params![
                p.content_type, p.source_pkg, p.manga_url, p.chapter_url, p.chapter_name,
                if p.completed { p.page_index } else { 0 },
                if p.completed { p.position_sec } else { 0.0 },
                p.duration_sec,
                if p.completed { 1i64 } else { 0i64 },
                now
            ],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn batch_set_chapters_read(&self, items: &[ChapterProgressDto]) -> Result<usize, String> {
        if items.is_empty() {
            return Ok(0);
        }
        let now = chrono::Utc::now().to_rfc3339();
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        let mut updated = 0usize;
        let mut touched_works: std::collections::HashSet<(String, String)> = std::collections::HashSet::new();
        for p in items {
            if p.manga_url.trim().is_empty() || p.chapter_url.trim().is_empty() {
                continue;
            }
            let src_pkg = if p.source_pkg.trim().is_empty() { "local" } else { p.source_pkg.trim() };
            tx.execute(
                "INSERT INTO chapter_progress (
                    content_type, source_pkg, manga_url, chapter_url, chapter_name,
                    page_index, position_sec, duration_sec, completed, read_at
                ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
                ON CONFLICT(content_type, source_pkg, manga_url, chapter_url) DO UPDATE SET
                    chapter_name=CASE WHEN excluded.chapter_name != '' THEN excluded.chapter_name ELSE chapter_progress.chapter_name END,
                    page_index=CASE WHEN excluded.completed = 0 THEN 0 ELSE chapter_progress.page_index END,
                    position_sec=CASE WHEN excluded.completed = 0 THEN 0 ELSE chapter_progress.position_sec END,
                    duration_sec=CASE WHEN excluded.duration_sec > 0 THEN excluded.duration_sec ELSE chapter_progress.duration_sec END,
                    completed=excluded.completed,
                    read_at=excluded.read_at",
                params![
                    p.content_type,
                    src_pkg,
                    p.manga_url,
                    p.chapter_url,
                    p.chapter_name,
                    if p.completed { p.page_index } else { 0 },
                    if p.completed { p.position_sec } else { 0.0 },
                    p.duration_sec,
                    if p.completed { 1i64 } else { 0i64 },
                    now,
                ],
            )
            .map_err(|e| e.to_string())?;
            updated += 1;
            touched_works.insert((p.content_type.clone(), p.manga_url.clone()));
        }
        for (ct, m_url) in &touched_works {
            let completed_count: i64 = tx
                .query_row(
                    "SELECT COUNT(DISTINCT chapter_url) FROM chapter_progress
                     WHERE content_type = ?1 AND manga_url = ?2 AND completed = 1",
                    params![ct, m_url],
                    |r| r.get(0),
                )
                .map_err(|e| e.to_string())?;
            tx.execute(
                "UPDATE library_items SET chapters_read = ?1 WHERE content_type = ?2 AND url = ?3",
                params![completed_count, ct, m_url],
            )
            .map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(updated)
    }

    pub fn list_chapter_progress_for_work(&self, content_type: &str, source_pkg: &str, manga_url: &str) -> Result<Vec<ChapterProgressDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn
            .prepare(
                "SELECT content_type, source_pkg, manga_url, chapter_url, chapter_name, page_index, position_sec, duration_sec, completed, read_at
                 FROM chapter_progress WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3 ORDER BY read_at DESC",
            )
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map(params![content_type, source_pkg, manga_url], |r| {
                Ok(ChapterProgressDto {
                    content_type: r.get(0)?,
                    source_pkg: r.get(1)?,
                    manga_url: r.get(2)?,
                    chapter_url: r.get(3)?,
                    chapter_name: r.get(4)?,
                    page_index: r.get(5)?,
                    position_sec: r.get(6)?,
                    duration_sec: r.get(7)?,
                    completed: r.get::<_, i64>(8)? != 0,
                    read_at: r.get(9)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        Ok(out)
    }

    pub fn recompute_library_chapters_read(
        &self,
        content_type: &str,
        manga_url: &str,
        allow_decrease: bool,
    ) -> Result<usize, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let completed_count: i64 = conn
            .query_row(
                "SELECT COUNT(DISTINCT chapter_url) FROM chapter_progress
                 WHERE content_type = ?1 AND manga_url = ?2 AND completed = 1",
                params![content_type, manga_url],
                |r| r.get(0),
            )
            .map_err(|e| e.to_string())?;
        let sql = if allow_decrease {
            "UPDATE library_items SET chapters_read = ?1 WHERE content_type = ?2 AND url = ?3"
        } else {
            "UPDATE library_items SET chapters_read = MAX(chapters_read, ?1) WHERE content_type = ?2 AND url = ?3"
        };
        let changed = conn
            .execute(sql, params![completed_count, content_type, manga_url])
            .map_err(|e| e.to_string())?;
        Ok(changed)
    }

    /// Safe, one-time WAL-backed repair of legacy history & Base64 covers:
    /// 1. Saves `<db_path>.pre_history_repair.bak` via SQLite backup API.
    /// 2. Reclassifies media type (`animeextension` / `"episódio"` -> `anime`).
    /// 3. Recovers missing titles/URLs/covers from sibling rows or `library_items`.
    /// 4. Offloads multi-MB `data:image/...;base64,...` covers into `cache/covers/` -> `noxcover://<sha256>`.
    /// 5. Copies valid per-chapter progress into `chapter_progress`.
    /// 6. Deletes empty-title / empty-URL 0-progress ghost rows.
    /// 7. Deduplicates `reading_history` to 1 latest entry per `(content_type, source_pkg, manga_url)`.
    pub fn repair_legacy_history_once(&self, db_path: &Path, cache: &crate::cache::GlobalCacheManager) -> Result<serde_json::Value, String> {
        let already = self.get_setting("migration.history_repair_v1")?;
        if already.as_deref() == Some("true") || already.as_deref() == Some("\"true\"") {
            return Ok(serde_json::json!({ "skipped": true }));
        }

        // Create WAL-consistent backup copy before any mutation
        let backup_path = db_path.with_file_name(format!(
            "{}.pre_history_repair.bak",
            db_path.file_name().and_then(|n| n.to_str()).unwrap_or("nox_desktop.db")
        ));
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        if db_path.is_file() && !backup_path.is_file() {
            let mut dst = Connection::open(&backup_path).map_err(|e| format!("Backup open: {e}"))?;
            let bk = rusqlite::backup::Backup::new(&conn, &mut dst).map_err(|e| format!("Backup init: {e}"))?;
            bk.run_to_completion(100, std::time::Duration::from_millis(5), None)
                .map_err(|e| format!("Backup run: {e}"))?;
        }

        // Snapshot all existing history rows
        let mut raw_rows: Vec<(i64, String, String, String, String, String, String, String, String, i64, f64, f64, String)> = Vec::new();
        {
            let mut stmt = conn
                .prepare("SELECT id, content_type, manga_title, manga_url, chapter_name, chapter_url, source_pkg, source_id, COALESCE(cover_url,''), page_index, COALESCE(position_sec,0), COALESCE(duration_sec,0), read_at FROM reading_history ORDER BY read_at DESC, id DESC")
                .map_err(|e| e.to_string())?;
            let rows = stmt
                .query_map([], |r| {
                    Ok((
                        r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?, r.get(5)?,
                        r.get(6)?, r.get(7)?, r.get(8)?, r.get(9)?, r.get(10)?, r.get(11)?, r.get(12)?,
                    ))
                })
                .map_err(|e| e.to_string())?;
            for r in rows { raw_rows.push(r.map_err(|e| e.to_string())?); }
        }

        // Offload Base64 covers in library_items too
        let mut lib_covers: HashMap<(String, String), String> = HashMap::new();
        let mut lib_updates: Vec<(String, String)> = Vec::new();
        let mut offloaded_covers = 0usize;
        {
            let mut stmt = conn
                .prepare("SELECT stable_id, source_id, url, COALESCE(cover_url,'') FROM library_items")
                .map_err(|e| e.to_string())?;
            let rows = stmt
                .query_map([], |r| {
                    Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?.to_string(), r.get::<_, String>(2)?, r.get::<_, String>(3)?))
                })
                .map_err(|e| e.to_string())?;
            for r in rows.flatten() {
                let (sid_pk, src_id, url, cov) = r;
                if cov.starts_with("data:") {
                    if let Some(new_ref) = cache.offload_data_uri_cover(&cov) {
                        offloaded_covers += 1;
                        lib_updates.push((sid_pk, new_ref.clone()));
                        lib_covers.insert((src_id, url), new_ref);
                        continue;
                    }
                }
                if !cov.is_empty() {
                    lib_covers.insert((src_id, url), cov);
                }
            }
        }
        for (pk, new_cov) in lib_updates {
            let _ = conn.execute("UPDATE library_items SET cover_url=?2 WHERE stable_id=?1", params![pk, new_cov]);
        }

        // Build lookup maps from valid sibling history rows
        let mut sib_by_ch: HashMap<(String, String), (String, String, String, String)> = HashMap::new();
        let mut cover_by_work: HashMap<(String, String), String> = HashMap::new();
        for (_, ct, title, murl, _chname, churl, pkg, src_id, cov, _, _, _, _) in &mut raw_rows {
            if cov.starts_with("data:") {
                if let Some(new_ref) = cache.offload_data_uri_cover(cov) {
                    *cov = new_ref;
                    offloaded_covers += 1;
                }
            }
            if !title.trim().is_empty() && !murl.trim().is_empty() {
                if !cov.is_empty() {
                    cover_by_work.entry((pkg.clone(), murl.clone())).or_insert_with(|| cov.clone());
                }
                if !churl.trim().is_empty() {
                    sib_by_ch
                        .entry((pkg.clone(), churl.clone()))
                        .or_insert_with(|| (title.clone(), murl.clone(), src_id.clone(), cov.clone()));
                }
            }
            // Reclassify media type cleanly
            let inferred = infer_extension_media_type(pkg, "", "", ct);
            if inferred != *ct {
                *ct = inferred;
            }
            if *ct == "manga" && _chname.to_lowercase().contains("episódio") && pkg.to_lowercase().contains("anime") {
                *ct = "anime".to_string();
            }
        }

        let mut ghosts_removed = 0usize;
        let mut deduped_removed = 0usize;
        let mut repaired_rows = 0usize;
        let mut seen_works: std::collections::HashSet<(String, String, String)> = std::collections::HashSet::new();
        let mut keep_rows = Vec::new();

        for (_, ct, mut title, mut murl, chname, churl, pkg, mut src_id, mut cov, page_idx, pos_sec, dur_sec, read_at) in raw_rows {
            if title.trim().is_empty() || murl.trim().is_empty() {
                if let Some((st, sm, ss, sc)) = sib_by_ch.get(&(pkg.clone(), churl.clone())) {
                    if title.trim().is_empty() { title = st.clone(); }
                    if murl.trim().is_empty() { murl = sm.clone(); }
                    if src_id.trim().is_empty() { src_id = ss.clone(); }
                    if cov.trim().is_empty() { cov = sc.clone(); }
                    repaired_rows += 1;
                }
            }
            if cov.trim().is_empty() {
                if let Some(c) = cover_by_work.get(&(pkg.clone(), murl.clone())) {
                    cov = c.clone();
                    repaired_rows += 1;
                } else if let Some(c) = lib_covers.get(&(src_id.clone(), murl.clone())) {
                    cov = c.clone();
                    repaired_rows += 1;
                }
            }
            // Drop unrecoverable ghost rows (empty title or empty manga_url with zero progress)
            if (title.trim().is_empty() || murl.trim().is_empty()) && page_idx == 0 && pos_sec <= 0.0 {
                ghosts_removed += 1;
                continue;
            }
            if title.trim().is_empty() || murl.trim().is_empty() {
                ghosts_removed += 1;
                continue;
            }

            // Preserve per-chapter progress in chapter_progress table
            if !churl.trim().is_empty() {
                let _ = conn.execute(
                    "INSERT INTO chapter_progress (
                        content_type, source_pkg, manga_url, chapter_url, chapter_name,
                        page_index, position_sec, duration_sec, completed, read_at
                    ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, 0, ?9)
                    ON CONFLICT(content_type, source_pkg, manga_url, chapter_url) DO NOTHING",
                    params![ct, pkg, murl, churl, chname, page_idx, pos_sec, dur_sec, read_at],
                );
            }

            // Keep only latest reading_history entry per (content_type, source_pkg, manga_url)
            let wk = (ct.clone(), pkg.clone(), murl.clone());
            if seen_works.insert(wk) {
                keep_rows.push((ct, title, murl, chname, churl, pkg, src_id, cov, page_idx, pos_sec, dur_sec, read_at));
            } else {
                deduped_removed += 1;
            }
        }

        let tx = conn.transaction().map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM reading_history", []).map_err(|e| e.to_string())?;
        for (ct, title, murl, chname, churl, pkg, src_id, cov, page_idx, pos_sec, dur_sec, read_at) in &keep_rows {
            let cov_opt = if cov.trim().is_empty() { None } else { Some(cov.as_str()) };
            tx.execute(
                "INSERT INTO reading_history (
                    content_type, manga_title, manga_url, chapter_name, chapter_url,
                    source_pkg, source_id, cover_url, page_index, position_sec, duration_sec, read_at
                ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)",
                params![ct, title, murl, chname, churl, pkg, src_id, cov_opt, page_idx, pos_sec, dur_sec, read_at],
            )
            .map_err(|e| e.to_string())?;
        }
        tx.execute(
            "INSERT INTO app_settings (key, value_json) VALUES ('migration.history_repair_v1', 'true')
             ON CONFLICT(key) DO UPDATE SET value_json='true'",
            [],
        )
        .map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())?;

        Ok(serde_json::json!({
            "skipped": false,
            "keptRows": keep_rows.len(),
            "ghostsRemoved": ghosts_removed,
            "dedupedRemoved": deduped_removed,
            "repairedRows": repaired_rows,
            "offloadedCovers": offloaded_covers,
            "backupPath": backup_path.to_string_lossy(),
        }))
    }

    pub fn get_metadata_cache(&self, cache_key: &str) -> Result<Option<(String, i64, i64)>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        match conn.query_row(
            "SELECT payload_json, fetched_at_ms, ttl_sec FROM metadata_cache WHERE cache_key=?1",
            params![cache_key],
            |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)),
        ) {
            Ok(v) => Ok(Some(v)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e.to_string()),
        }
    }

    pub fn set_metadata_cache(&self, cache_key: &str, kind: &str, payload_json: &str, ttl_sec: i64) -> Result<(), String> {
        let now_ms = chrono::Utc::now().timestamp_millis();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO metadata_cache (cache_key, kind, payload_json, fetched_at_ms, ttl_sec)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(cache_key) DO UPDATE SET kind=?2, payload_json=?3, fetched_at_ms=?4, ttl_sec=?5",
            params![cache_key, kind, payload_json, now_ms, ttl_sec],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn clear_metadata_cache(&self) -> Result<usize, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("DELETE FROM metadata_cache", []).map_err(|e| e.to_string())
    }

    pub fn count_metadata_cache(&self) -> u64 {
        let Ok(conn) = self.conn.lock() else { return 0 };
        conn.query_row("SELECT COUNT(*) FROM metadata_cache", [], |r| r.get::<_, i64>(0))
            .unwrap_or(0) as u64
    }

    pub fn remove_library_item(&self, stable_id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("DELETE FROM library_items WHERE stable_id=?1", params![stable_id])
            .map_err(|e| e.to_string())?;
        conn.execute("DELETE FROM library_known_chapters WHERE stable_id=?1", params![stable_id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn upsert_extension(&self, ext: &InstalledExtension) -> Result<(), String> {
        let sources_json =
            serde_json::to_string(&ext.sources).map_err(|e| format!("JSON error: {e}"))?;
        let media = infer_extension_media_type(&ext.pkg_name, &ext.repo_url, &ext.ext_class, &ext.media_type);
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO installed_extensions (
                pkg_name, name, version_name, version_code, apk_sha256,
                trust_origin, jar_path, ext_class, repo_url, sources_json, installed_at,
                icon_url, icon_path, media_type, is_nsfw, bridge_sha256, converter_version,
                signature_sha256, is_debuggable, install_origin
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17, ?18, ?19, ?20)
            ON CONFLICT(pkg_name) DO UPDATE SET
                name=?2, version_name=?3, version_code=?4, apk_sha256=?5,
                trust_origin=?6, jar_path=?7, ext_class=?8, repo_url=?9,
                sources_json=?10, installed_at=?11, icon_url=?12, icon_path=?13,
                media_type=?14, is_nsfw=?15, bridge_sha256=?16, converter_version=?17,
                signature_sha256=?18, is_debuggable=?19, install_origin=?20",
            params![
                ext.pkg_name,
                ext.name,
                ext.version_name,
                ext.version_code,
                ext.apk_sha256,
                ext.trust_origin,
                ext.jar_path,
                ext.ext_class,
                ext.repo_url,
                sources_json,
                ext.installed_at,
                ext.icon_url,
                ext.icon_path,
                media,
                if ext.is_nsfw { 1i64 } else { 0i64 },
                ext.bridge_sha256,
                ext.converter_version,
                ext.signature_sha256,
                if ext.is_debuggable { 1i64 } else { 0i64 },
                if ext.install_origin.is_empty() { "repo" } else { ext.install_origin.as_str() }
            ],
        )
        .map_err(|e| format!("Erro salvando extensão: {e}"))?;
        Ok(())
    }

    pub fn list_extensions(&self) -> Result<Vec<InstalledExtension>, String> {
        self.list_extensions_by_media(None)
    }

    pub fn list_extensions_by_media(&self, media_type: Option<&str>) -> Result<Vec<InstalledExtension>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mapper = |row: &rusqlite::Row<'_>| {
            let sj: String = row.get(9)?;
            let sources: Vec<RepoSource> = serde_json::from_str(&sj).unwrap_or_default();
            let pkg_name: String = row.get(0)?;
            let repo_url: String = row.get(8)?;
            let ext_class: String = row.get(7)?;
            let raw_media: String = row.get(13).unwrap_or_else(|_| "manga".into());
            Ok(InstalledExtension {
                media_type: infer_extension_media_type(&pkg_name, &repo_url, &ext_class, &raw_media),
                pkg_name,
                name: row.get(1)?,
                version_name: row.get(2)?,
                version_code: row.get(3)?,
                apk_sha256: row.get(4)?,
                trust_origin: row.get(5)?,
                jar_path: row.get(6)?,
                ext_class,
                repo_url,
                sources,
                installed_at: row.get(10)?,
                icon_url: row.get(11).unwrap_or_default(),
                icon_path: row.get(12).unwrap_or_default(),
                is_nsfw: row.get::<_, i64>(14).unwrap_or(0) != 0,
                bridge_sha256: row.get(15).unwrap_or_default(),
                converter_version: row.get(16).unwrap_or(0),
                signature_sha256: row.get(17).unwrap_or_default(),
                is_debuggable: row.get::<_, i64>(18).unwrap_or(0) != 0,
                install_origin: row.get::<_, String>(19).unwrap_or_else(|_| "repo".into()),
            })
        };
        let mut out = Vec::new();
        if let Some(mt) = media_type {
            let mut stmt = conn
                .prepare(
                    "SELECT pkg_name, name, version_name, version_code, apk_sha256,
                            trust_origin, jar_path, ext_class, repo_url, sources_json, installed_at,
                            icon_url, icon_path, media_type, is_nsfw, bridge_sha256, converter_version,
                            signature_sha256, is_debuggable, install_origin
                     FROM installed_extensions WHERE media_type = ?1 ORDER BY name ASC",
                )
                .map_err(|e| format!("Erro preparando query: {e}"))?;
            let rows = stmt.query_map(params![mt], mapper).map_err(|e| format!("Erro listando extensões: {e}"))?;
            for r in rows { out.push(r.map_err(|e| format!("Erro lendo linha: {e}"))?); }
        } else {
            let mut stmt = conn
                .prepare(
                    "SELECT pkg_name, name, version_name, version_code, apk_sha256,
                            trust_origin, jar_path, ext_class, repo_url, sources_json, installed_at,
                            icon_url, icon_path, media_type, is_nsfw, bridge_sha256, converter_version,
                            signature_sha256, is_debuggable, install_origin
                     FROM installed_extensions ORDER BY name ASC",
                )
                .map_err(|e| format!("Erro preparando query: {e}"))?;
            let rows = stmt.query_map([], mapper).map_err(|e| format!("Erro listando extensões: {e}"))?;
            for r in rows { out.push(r.map_err(|e| format!("Erro lendo linha: {e}"))?); }
        }
        Ok(out)
    }

    pub fn get_extension(&self, pkg_name: &str) -> Result<InstalledExtension, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.query_row(
            "SELECT pkg_name, name, version_name, version_code, apk_sha256,
                    trust_origin, jar_path, ext_class, repo_url, sources_json, installed_at,
                    icon_url, icon_path, media_type, is_nsfw, bridge_sha256, converter_version,
                    signature_sha256, is_debuggable, install_origin
             FROM installed_extensions WHERE pkg_name = ?1 LIMIT 1",
            params![pkg_name],
            |row| {
                let sj: String = row.get(9)?;
                let sources: Vec<RepoSource> = serde_json::from_str(&sj).unwrap_or_default();
                let pkg_name: String = row.get(0)?;
                let repo_url: String = row.get(8)?;
                let ext_class: String = row.get(7)?;
                let raw_media: String = row.get(13).unwrap_or_else(|_| "manga".into());
                Ok(InstalledExtension {
                    media_type: infer_extension_media_type(&pkg_name, &repo_url, &ext_class, &raw_media),
                    pkg_name,
                    name: row.get(1)?,
                    version_name: row.get(2)?,
                    version_code: row.get(3)?,
                    apk_sha256: row.get(4)?,
                    trust_origin: row.get(5)?,
                    jar_path: row.get(6)?,
                    ext_class,
                    repo_url,
                    sources,
                    installed_at: row.get(10)?,
                    icon_url: row.get(11).unwrap_or_default(),
                    icon_path: row.get(12).unwrap_or_default(),
                    is_nsfw: row.get::<_, i64>(14).unwrap_or(0) != 0,
                    bridge_sha256: row.get(15).unwrap_or_default(),
                    converter_version: row.get(16).unwrap_or(0),
                    signature_sha256: row.get(17).unwrap_or_default(),
                    is_debuggable: row.get::<_, i64>(18).unwrap_or(0) != 0,
                    install_origin: row.get::<_, String>(19).unwrap_or_else(|_| "repo".into()),
                })
            },
        )
        .map_err(|_| format!("Extensão não instalada: {pkg_name}"))
    }

    pub fn remove_extension(&self, pkg_name: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "DELETE FROM installed_extensions WHERE pkg_name = ?1",
            params![pkg_name],
        )
        .map_err(|e| format!("Erro removendo extensão: {e}"))?;
        Ok(())
    }

    #[cfg(test)]
    pub(crate) fn bulk_insert_test_library(&self, prefix: &str, count: i64) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.unchecked_transaction().map_err(|e| e.to_string())?;
        for i in 0..count {
            tx.execute(
                "INSERT OR REPLACE INTO library_items (stable_id, content_type, source_id, url, title, category, favorite, chapters_read, chapters_total, updated_at) VALUES (?1, 'manga', 1, ?2, 'W', 'Default', 1, 0, 10, '2026-01-01T00:00:00Z')",
                params![format!("{prefix}_{i}"), format!("/{prefix}/{i}")],
            ).map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())
    }

    pub fn upsert_library_item(
        &self,
        item: &LibraryItemDto,
    ) -> Result<(), String> {
        let updated_at = if !item.updated_at.trim().is_empty()
            && chrono::DateTime::parse_from_rfc3339(item.updated_at.trim()).is_ok()
        {
            item.updated_at.trim().to_string()
        } else {
            chrono::Utc::now().to_rfc3339()
        };
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO library_items (
                stable_id, content_type, source_id, url, title, author, cover_url, original_cover_url,
                category, favorite, chapters_read, chapters_total, updated_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
            ON CONFLICT(stable_id) DO UPDATE SET
                title=?5, author=?6,
                cover_url=CASE WHEN library_items.has_custom_cover = 1 THEN library_items.cover_url ELSE ?7 END,
                original_cover_url=CASE WHEN library_items.has_custom_cover = 1 THEN library_items.original_cover_url ELSE COALESCE(NULLIF(?8, ''), library_items.original_cover_url) END,
                category=?9, favorite=?10, chapters_read=?11, chapters_total=?12, updated_at=?13",
            params![
                item.stable_id,
                item.content_type,
                item.source_id,
                item.url,
                item.title,
                item.author,
                item.cover_url,
                item.original_cover_url,
                item.category,
                item.favorite as i64,
                item.chapters_read,
                item.chapters_total,
                updated_at
            ],
        )
        .map_err(|e| format!("Erro salvando obra na biblioteca: {e}"))?;
        Ok(())
    }

    pub fn edit_library_item_metadata(
        &self,
        stable_id: &str,
        title: &str,
        author: Option<&str>,
        category: Option<&str>,
    ) -> Result<LibraryItemDto, String> {
        let clean_title = title.trim();
        if clean_title.is_empty() {
            return Err("O título não pode ficar vazio.".into());
        }
        let clean_author = author.map(str::trim).filter(|s| !s.is_empty()).map(str::to_string);
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let current: LibraryItemDto = conn
            .query_row(
                "SELECT stable_id, content_type, source_id, url, title, author, cover_url, category, favorite, chapters_read, chapters_total, updated_at, original_cover_url FROM library_items WHERE stable_id=?1",
                params![stable_id],
                |r| {
                    Ok(LibraryItemDto {
                        stable_id: r.get(0)?,
                        content_type: r.get(1)?,
                        source_id: r.get(2)?,
                        url: r.get(3)?,
                        title: r.get(4)?,
                        author: r.get(5)?,
                        cover_url: r.get(6)?,
                        original_cover_url: r.get(12)?,
                        category: r.get(7)?,
                        favorite: r.get::<_, i64>(8)? != 0,
                        chapters_read: r.get(9)?,
                        chapters_total: r.get(10)?,
                        updated_at: r.get(11)?,
                    })
                },
            )
            .map_err(|_| "Obra não encontrada na biblioteca.".to_string())?;
        let next_category = category
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .unwrap_or(current.category.as_str())
            .to_string();
        conn.execute(
            "UPDATE library_items SET title=?1, author=?2, category=?3, updated_at=?4 WHERE stable_id=?5",
            params![clean_title, clean_author, next_category, now, stable_id],
        )
        .map_err(|e| format!("Erro atualizando metadados da obra: {e}"))?;
        Ok(LibraryItemDto {
            title: clean_title.to_string(),
            author: clean_author,
            category: next_category,
            updated_at: now,
            ..current
        })
    }

    pub fn update_library_item_cover(
        &self,
        stable_id: &str,
        new_cover_url: &str,
    ) -> Result<LibraryItemDto, String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let current: LibraryItemDto = conn
            .query_row(
                "SELECT stable_id, content_type, source_id, url, title, author, cover_url, category, favorite, chapters_read, chapters_total, updated_at, original_cover_url FROM library_items WHERE stable_id=?1",
                params![stable_id],
                |r| {
                    Ok(LibraryItemDto {
                        stable_id: r.get(0)?,
                        content_type: r.get(1)?,
                        source_id: r.get(2)?,
                        url: r.get(3)?,
                        title: r.get(4)?,
                        author: r.get(5)?,
                        cover_url: r.get(6)?,
                        original_cover_url: r.get(12)?,
                        category: r.get(7)?,
                        favorite: r.get::<_, i64>(8)? != 0,
                        chapters_read: r.get(9)?,
                        chapters_total: r.get(10)?,
                        updated_at: r.get(11)?,
                    })
                },
            )
            .map_err(|_| "Obra não encontrada na biblioteca.".to_string())?;
        let preserved_original = current
            .original_cover_url
            .clone()
            .filter(|s| !s.trim().is_empty())
            .or_else(|| current.cover_url.clone().filter(|s| !s.trim().is_empty()));
        conn.execute(
            "UPDATE library_items SET cover_url=?1, original_cover_url=COALESCE(NULLIF(original_cover_url, ''), ?2), has_custom_cover=1, updated_at=?3 WHERE stable_id=?4",
            params![new_cover_url, preserved_original, now, stable_id],
        )
        .map_err(|e| format!("Erro atualizando capa da obra: {e}"))?;
        Ok(LibraryItemDto {
            cover_url: Some(new_cover_url.to_string()),
            original_cover_url: preserved_original,
            updated_at: now,
            ..current
        })
    }

    pub fn reset_library_item_cover(&self, stable_id: &str) -> Result<LibraryItemDto, String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let current: LibraryItemDto = conn
            .query_row(
                "SELECT stable_id, content_type, source_id, url, title, author, cover_url, category, favorite, chapters_read, chapters_total, updated_at, original_cover_url FROM library_items WHERE stable_id=?1",
                params![stable_id],
                |r| {
                    Ok(LibraryItemDto {
                        stable_id: r.get(0)?,
                        content_type: r.get(1)?,
                        source_id: r.get(2)?,
                        url: r.get(3)?,
                        title: r.get(4)?,
                        author: r.get(5)?,
                        cover_url: r.get(6)?,
                        original_cover_url: r.get(12)?,
                        category: r.get(7)?,
                        favorite: r.get::<_, i64>(8)? != 0,
                        chapters_read: r.get(9)?,
                        chapters_total: r.get(10)?,
                        updated_at: r.get(11)?,
                    })
                },
            )
            .map_err(|_| "Obra não encontrada na biblioteca.".to_string())?;
        let restored = current
            .original_cover_url
            .clone()
            .filter(|s| !s.trim().is_empty())
            .ok_or_else(|| "Esta obra não possui capa original salva para restaurar.".to_string())?;
        conn.execute(
            "UPDATE library_items SET cover_url=?1, has_custom_cover=0, updated_at=?2 WHERE stable_id=?3",
            params![restored, now, stable_id],
        )
        .map_err(|e| format!("Erro restaurando capa original: {e}"))?;
        Ok(LibraryItemDto {
            cover_url: Some(restored),
            updated_at: now,
            ..current
        })
    }

    /// Upgrades a library item's source cover ONLY when it exists and does NOT have a user custom cover.
    pub fn upgrade_library_item_source_cover(
        &self,
        stable_id: &str,
        new_cover_url: &str,
        new_original_url: Option<&str>,
    ) -> Result<Option<LibraryItemDto>, String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let row_res = conn.query_row(
            "SELECT stable_id, content_type, source_id, url, title, author, cover_url, category, favorite, chapters_read, chapters_total, updated_at, original_cover_url, COALESCE(has_custom_cover, 0) FROM library_items WHERE stable_id=?1",
            params![stable_id],
            |r| {
                Ok((
                    LibraryItemDto {
                        stable_id: r.get(0)?,
                        content_type: r.get(1)?,
                        source_id: r.get(2)?,
                        url: r.get(3)?,
                        title: r.get(4)?,
                        author: r.get(5)?,
                        cover_url: r.get(6)?,
                        original_cover_url: r.get(12)?,
                        category: r.get(7)?,
                        favorite: r.get::<_, i64>(8)? != 0,
                        chapters_read: r.get(9)?,
                        chapters_total: r.get(10)?,
                        updated_at: r.get(11)?,
                    },
                    r.get::<_, i64>(13)? != 0,
                ))
            },
        );
        let (current, has_custom) = match row_res {
            Ok(v) => v,
            Err(_) => return Ok(None),
        };
        if has_custom {
            return Ok(None);
        }
        let next_orig = new_original_url
            .map(str::trim)
            .filter(|s| s.starts_with("http://") || s.starts_with("https://"))
            .map(str::to_string)
            .or_else(|| current.original_cover_url.clone());
        conn.execute(
            "UPDATE library_items SET cover_url=?1, original_cover_url=?2, updated_at=?3 WHERE stable_id=?4 AND COALESCE(has_custom_cover, 0) = 0",
            params![new_cover_url, next_orig, now, stable_id],
        )
        .map_err(|e| format!("Erro atualizando capa de maior resolução: {e}"))?;
        Ok(Some(LibraryItemDto {
            cover_url: Some(new_cover_url.to_string()),
            original_cover_url: next_orig,
            updated_at: now,
            ..current
        }))
    }

    pub fn list_custom_cover_ids(&self) -> Result<std::collections::HashSet<String>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn
            .prepare("SELECT stable_id FROM library_items WHERE COALESCE(has_custom_cover, 0) = 1")
            .map_err(|e| e.to_string())?;
        let rows = stmt.query_map([], |r| r.get::<_, String>(0)).map_err(|e| e.to_string())?;
        let mut out = std::collections::HashSet::new();
        for r in rows {
            out.insert(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    pub fn is_custom_cover(&self, stable_id: &str) -> bool {
        self.conn
            .lock()
            .ok()
            .and_then(|conn| {
                conn.query_row(
                    "SELECT COALESCE(has_custom_cover, 0) FROM library_items WHERE stable_id=?1",
                    params![stable_id],
                    |r| r.get::<_, i64>(0),
                )
                .ok()
            })
            .map(|v| v != 0)
            .unwrap_or(false)
    }

    pub fn list_library_items(&self, content_type: Option<&str>) -> Result<Vec<LibraryItemDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let (sql, filter) = match content_type {
            Some(ct) => (
                "SELECT stable_id, content_type, source_id, url, title, author, cover_url, category, favorite, chapters_read, chapters_total, updated_at, original_cover_url FROM library_items WHERE content_type=?1 ORDER BY title ASC",
                Some(ct.to_string()),
            ),
            None => (
                "SELECT stable_id, content_type, source_id, url, title, author, cover_url, category, favorite, chapters_read, chapters_total, updated_at, original_cover_url FROM library_items ORDER BY title ASC",
                None,
            ),
        };
        let mut stmt = conn.prepare(sql).map_err(|e| e.to_string())?;
        let mapper = |r: &rusqlite::Row<'_>| {
            Ok(LibraryItemDto {
                stable_id: r.get(0)?,
                content_type: r.get(1)?,
                source_id: r.get(2)?,
                url: r.get(3)?,
                title: r.get(4)?,
                author: r.get(5)?,
                cover_url: r.get(6)?,
                original_cover_url: r.get(12)?,
                category: r.get(7)?,
                favorite: r.get::<_, i64>(8)? != 0,
                chapters_read: r.get(9)?,
                chapters_total: r.get(10)?,
                updated_at: r.get(11)?,
            })
        };
        let mut out = Vec::new();
        if let Some(ct) = filter {
            let rows = stmt.query_map(params![ct], mapper).map_err(|e| e.to_string())?;
            for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        } else {
            let rows = stmt.query_map([], mapper).map_err(|e| e.to_string())?;
            for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        }
        Ok(out)
    }

    pub fn find_library_duplicates(&self, content_type: Option<&str>) -> Result<Vec<DuplicateGroupDto>, String> {
        let items = self.list_library_items(content_type)?;
        let mut groups: std::collections::BTreeMap<(String, String), Vec<LibraryItemDto>> = std::collections::BTreeMap::new();
        for it in items {
            let norm: String = it
                .title
                .to_lowercase()
                .chars()
                .map(|c| if c.is_alphanumeric() || c.is_whitespace() { c } else { ' ' })
                .collect::<String>()
                .split_whitespace()
                .collect::<Vec<_>>()
                .join(" ");
            if norm.is_empty() {
                continue;
            }
            groups.entry((it.content_type.clone(), norm)).or_default().push(it);
        }
        Ok(groups
            .into_iter()
            .filter(|(_, list)| list.len() > 1)
            .map(|((ct, norm), list)| DuplicateGroupDto {
                content_type: ct,
                normalized_title: norm,
                items: list,
            })
            .collect())
    }

    pub fn migrate_library_work(
        &self,
        old_stable_id: &str,
        old_source_pkg: &str,
        old_url: &str,
        new_item: &LibraryItemDto,
        new_source_pkg: &str,
        migrate_progress: bool,
        migrate_history: bool,
        migrate_category: bool,
        migrate_trackers: bool,
        keep_old_copy: bool,
    ) -> Result<serde_json::Value, String> {
        let now = chrono::Utc::now().to_rfc3339();
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.transaction().map_err(|e| format!("Erro iniciando transação de migração: {e}"))?;

        let old_row: Option<(String, i64, i64, i64)> = tx
            .query_row(
                "SELECT category, favorite, chapters_read, chapters_total FROM library_items WHERE stable_id=?1",
                params![old_stable_id],
                |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?)),
            )
            .ok();
        let (old_cat, old_fav, old_read, old_total) = old_row
            .unwrap_or_else(|| ("Default".into(), 1, new_item.chapters_read, new_item.chapters_total));
        let final_cat = if migrate_category { old_cat } else { new_item.category.clone() };
        let final_read = if migrate_progress { old_read.max(new_item.chapters_read) } else { new_item.chapters_read };
        let final_total = new_item.chapters_total.max(if migrate_progress { old_total } else { 0 });

        tx.execute(
            "INSERT INTO library_items (
                stable_id, content_type, source_id, url, title, author, cover_url,
                category, favorite, chapters_read, chapters_total, updated_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)
            ON CONFLICT(stable_id) DO UPDATE SET
                title=?5, author=?6, cover_url=?7, category=?8, favorite=?9,
                chapters_read=?10, chapters_total=?11, updated_at=?12",
            params![
                new_item.stable_id,
                new_item.content_type,
                new_item.source_id,
                new_item.url,
                new_item.title,
                new_item.author,
                new_item.cover_url,
                final_cat,
                old_fav,
                final_read,
                final_total,
                now,
            ],
        )
        .map_err(|e| format!("Erro gravando obra migrada: {e}"))?;

        let mut progress_migrated = 0usize;
        if migrate_progress {
            progress_migrated = tx
                .execute(
                    "INSERT OR REPLACE INTO chapter_progress (
                        content_type, source_pkg, manga_url, chapter_url, chapter_name,
                        page_index, position_sec, duration_sec, completed, read_at
                    )
                    SELECT content_type, ?4, ?5, chapter_url, chapter_name,
                           page_index, position_sec, duration_sec, completed, read_at
                    FROM chapter_progress
                    WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3",
                    params![new_item.content_type, old_source_pkg, old_url, new_source_pkg, new_item.url],
                )
                .map_err(|e| format!("Erro migrando progresso: {e}"))?;
            if !keep_old_copy && (old_source_pkg != new_source_pkg || old_url != new_item.url) {
                let _ = tx.execute(
                    "DELETE FROM chapter_progress WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3",
                    params![new_item.content_type, old_source_pkg, old_url],
                );
            }
        }

        let mut history_migrated = 0usize;
        if migrate_history {
            history_migrated = tx
                .execute(
                    "UPDATE reading_history
                     SET source_pkg=?4, source_id=?5, manga_url=?6, manga_title=?7, cover_url=COALESCE(?8, cover_url)
                     WHERE content_type=?1 AND source_pkg=?2 AND manga_url=?3",
                    params![
                        new_item.content_type,
                        old_source_pkg,
                        old_url,
                        new_source_pkg,
                        new_item.source_id.to_string(),
                        new_item.url,
                        new_item.title,
                        new_item.cover_url,
                    ],
                )
                .map_err(|e| format!("Erro migrando histórico: {e}"))?;
        }

        let mut trackers_migrated = 0usize;
        if migrate_trackers && old_stable_id != new_item.stable_id {
            trackers_migrated = tx
                .execute(
                    "UPDATE OR IGNORE work_trackers SET work_key=?2, updated_at=?3 WHERE work_key=?1",
                    params![old_stable_id, new_item.stable_id, now],
                )
                .map_err(|e| format!("Erro migrando trackers: {e}"))?;
        }

        if !keep_old_copy && old_stable_id != new_item.stable_id {
            tx.execute("DELETE FROM library_items WHERE stable_id=?1", params![old_stable_id])
                .map_err(|e| format!("Erro removendo obra original: {e}"))?;
        }

        tx.commit().map_err(|e| format!("Erro confirmando migração: {e}"))?;
        Ok(serde_json::json!({
            "ok": true,
            "newStableId": new_item.stable_id,
            "keptOldCopy": keep_old_copy,
            "progressMigrated": progress_migrated,
            "historyMigrated": history_migrated,
            "trackersMigrated": trackers_migrated,
            "categoryPreserved": final_cat,
        }))
    }

    pub fn upsert_external_repo(&self, repo: &ExternalRepoDto) -> Result<(), String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO external_repos (id, name, format, url, enabled, item_count, added_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(id) DO UPDATE SET name=?2, format=?3, url=?4, enabled=?5, item_count=?6",
            params![repo.id, repo.name, repo.format, repo.url, repo.enabled as i64, repo.item_count, now],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_external_repos(&self) -> Result<Vec<ExternalRepoDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn
            .prepare("SELECT id, name, format, url, enabled, item_count, added_at FROM external_repos ORDER BY name ASC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(ExternalRepoDto {
                    id: r.get(0)?,
                    name: r.get(1)?,
                    format: r.get(2)?,
                    url: r.get(3)?,
                    enabled: r.get::<_, i64>(4)? != 0,
                    item_count: r.get(5)?,
                    added_at: r.get(6)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        Ok(out)
    }

    pub fn toggle_external_repo(&self, id: &str, enabled: bool) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("UPDATE external_repos SET enabled=?2 WHERE id=?1", params![id, enabled as i64])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn remove_external_repo(&self, id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("DELETE FROM external_repo_catalog_cache WHERE repo_id=?1", params![id])
            .map_err(|e| e.to_string())?;
        conn.execute("DELETE FROM external_repos WHERE id=?1", params![id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    /// Atomic, idempotent PC-R26-02 migration converting legacy SHA-256 external source IDs
    /// (and SHA-256-derived `nuvio:`/`cloudstream:` repo/plugin IDs) to MD5 IDs matching Android
    /// `ExternalSourceId.compute`. Ambiguous conflicts are skipped without clobbering any row.
    pub fn migrate_external_source_ids_sha256_to_md5(&self) -> Result<ExternalSourceMigrationReport, String> {
        let mut report = ExternalSourceMigrationReport::default();
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn
            .transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)
            .map_err(|e| format!("Erro iniciando transação de migração PC-R26-02: {e}"))?;

        let already: Option<String> = tx
            .query_row(
                "SELECT value_json FROM app_settings WHERE key='migration.r26_1_ext_source_id_md5_v1'",
                [],
                |r| r.get(0),
            )
            .ok();
        if matches!(already.as_deref(), Some("true") | Some("\"true\"")) {
            report.skipped = true;
            return Ok(report);
        }

        use nox_core_external::{
            compute_external_source_id, compute_legacy_sha256_external_source_id, ExternalRepoFormat,
        };
        use std::collections::{BTreeMap, HashMap, HashSet};

        // Load existing repos
        let repos: Vec<(String, String, String)> = {
            let mut stmt = tx
                .prepare("SELECT id, format, url FROM external_repos")
                .map_err(|e| e.to_string())?;
            let iter = stmt
                .query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?)))
                .map_err(|e| e.to_string())?;
            iter.filter_map(|x| x.ok()).collect()
        };
        let repo_urls: HashMap<String, String> = repos.iter().map(|(id, _, u)| (id.clone(), u.clone())).collect();
        let existing_repo_ids: HashSet<String> = repos.iter().map(|(id, _, _)| id.clone()).collect();

        // Candidate repo_id remaps (nuvio:<sha256> -> nuvio:<md5>, cloudstream:<sha256> -> cloudstream:<md5>)
        let mut repo_id_map: BTreeMap<String, String> = BTreeMap::new();
        let mut source_id_map: BTreeMap<i64, i64> = BTreeMap::new();

        for (rid, fmt, url) in &repos {
            let fl = fmt.trim().to_ascii_lowercase();
            if fl == "stremio" {
                if let Some(raw_id) = rid.strip_prefix("stremio:") {
                    let old_sid = compute_legacy_sha256_external_source_id(ExternalRepoFormat::Stremio, raw_id);
                    let new_sid = compute_external_source_id(ExternalRepoFormat::Stremio, raw_id);
                    if old_sid != new_sid {
                        source_id_map.insert(old_sid, new_sid);
                    }
                }
            } else if fl == "nuvio js" || fl == "nuvio_js" {
                let old_h = compute_legacy_sha256_external_source_id(ExternalRepoFormat::NuvioJs, url);
                let new_h = compute_external_source_id(ExternalRepoFormat::NuvioJs, url);
                if rid == &format!("nuvio:{old_h}") && old_h != new_h {
                    let new_rid = format!("nuvio:{new_h}");
                    if existing_repo_ids.contains(&new_rid) {
                        report.conflicts.push(format!("external_repos:{rid}->{new_rid}"));
                    } else {
                        repo_id_map.insert(rid.clone(), new_rid);
                    }
                }
            } else if fl == "cloudstream" {
                let old_h = compute_legacy_sha256_external_source_id(ExternalRepoFormat::Cloudstream, url);
                let new_h = compute_external_source_id(ExternalRepoFormat::Cloudstream, url);
                if rid == &format!("cloudstream:{old_h}") && old_h != new_h {
                    let new_rid = format!("cloudstream:{new_h}");
                    if existing_repo_ids.contains(&new_rid) {
                        report.conflicts.push(format!("external_repos:{rid}->{new_rid}"));
                    } else {
                        repo_id_map.insert(rid.clone(), new_rid);
                    }
                }
            }
        }

        // Gather existing plugin/cache rows to build source_id_map and conflict-checked id remaps
        let installed_rows: Vec<(String, String, String, String, i64)> = {
            let mut stmt = tx
                .prepare("SELECT id, repo_id, format, internal_name, source_id FROM installed_external_plugins")
                .map_err(|e| e.to_string())?;
            let iter = stmt
                .query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)))
                .map_err(|e| e.to_string())?;
            iter.filter_map(|x| x.ok()).collect()
        };
        let cache_rows: Vec<(String, String, String, String, i64)> = {
            let mut stmt = tx
                .prepare("SELECT id, repo_id, format, internal_name, source_id FROM external_repo_catalog_cache")
                .map_err(|e| e.to_string())?;
            let iter = stmt
                .query_map([], |r| Ok((r.get(0)?, r.get(1)?, r.get(2)?, r.get(3)?, r.get(4)?)))
                .map_err(|e| e.to_string())?;
            iter.filter_map(|x| x.ok()).collect()
        };
        let existing_inst_ids: HashSet<String> = installed_rows.iter().map(|r| r.0.clone()).collect();
        let existing_cache_ids: HashSet<String> = cache_rows.iter().map(|r| r.0.clone()).collect();
        let existing_inst_sids: HashSet<i64> = installed_rows.iter().map(|r| r.4).collect();
        let existing_cache_sids: HashSet<i64> = cache_rows.iter().map(|r| r.4).collect();
        let existing_lib_sids: HashSet<i64> = {
            let mut stmt = tx
                .prepare("SELECT DISTINCT source_id FROM library_items WHERE source_id < 0")
                .map_err(|e| e.to_string())?;
            let collected = stmt
                .query_map([], |r| r.get::<_, i64>(0))
                .map_err(|e| e.to_string())?
                .filter_map(|x| x.ok())
                .collect();
            collected
        };

        let mut blocked_source_ids: HashSet<i64> = HashSet::new();
        for (_, rid, fmt, internal_name, current_sid) in installed_rows.iter().chain(cache_rows.iter()) {
            let Some(repo_url) = repo_urls.get(rid) else { continue };
            let ext_fmt = match fmt.trim().to_ascii_lowercase().as_str() {
                "cloudstream" => ExternalRepoFormat::Cloudstream,
                "nuvio js" | "nuvio_js" => ExternalRepoFormat::NuvioJs,
                "stremio" => ExternalRepoFormat::Stremio,
                _ => continue,
            };
            let key = if ext_fmt == ExternalRepoFormat::Stremio {
                internal_name.to_string()
            } else {
                format!("{}:{}", repo_url.to_lowercase(), internal_name)
            };
            let old_sid = compute_legacy_sha256_external_source_id(ext_fmt, &key);
            let new_sid = compute_external_source_id(ext_fmt, &key);
            if *current_sid == old_sid && old_sid != new_sid {
                // Conflict check: if another row already owns new_sid without being the same entity, skip.
                if existing_inst_sids.contains(&new_sid)
                    || existing_cache_sids.contains(&new_sid)
                    || existing_lib_sids.contains(&new_sid)
                {
                    let same_already = installed_rows.iter().any(|r| r.4 == new_sid && r.3 == *internal_name)
                        || cache_rows.iter().any(|r| r.4 == new_sid && r.3 == *internal_name);
                    if !same_already {
                        blocked_source_ids.insert(old_sid);
                        report.conflicts.push(format!("source_id:{old_sid}->{new_sid}"));
                        continue;
                    }
                    // Duplicate already migrated target row exists: block clobbering.
                    blocked_source_ids.insert(old_sid);
                    report.conflicts.push(format!("source_id_dup:{old_sid}->{new_sid}"));
                    continue;
                }
                source_id_map.insert(old_sid, new_sid);
            }
        }
        // Check Stremio conflicts against library_items / plugins / cache
        let stremio_olds: Vec<(i64, i64)> = source_id_map.iter().map(|(&o, &n)| (o, n)).collect();
        for (old_sid, new_sid) in stremio_olds {
            if blocked_source_ids.contains(&old_sid) {
                source_id_map.remove(&old_sid);
                continue;
            }
            if existing_lib_sids.contains(&new_sid) {
                source_id_map.remove(&old_sid);
                report.conflicts.push(format!("library_items_conflict:{old_sid}->{new_sid}"));
            }
        }

        // Remap external_repos, installed_external_plugins, external_repo_catalog_cache repo_id + plugin id
        let mut plugin_id_map: BTreeMap<String, String> = BTreeMap::new();
        for (old_rid, new_rid) in &repo_id_map {
            tx.execute(
                "UPDATE external_repos SET id = ?2 WHERE id = ?1",
                params![old_rid, new_rid],
            )
            .map_err(|e| e.to_string())?;
            report.repos_updated += 1;
        }
        for (pid, rid, _, _, _) in &installed_rows {
            if let Some(new_rid) = repo_id_map.get(rid) {
                let new_pid = pid.replace(&format!(":{rid}:"), &format!(":{new_rid}:"));
                if new_pid != *pid && !existing_inst_ids.contains(&new_pid) {
                    tx.execute(
                        "UPDATE installed_external_plugins SET id = ?2, repo_id = ?3 WHERE id = ?1",
                        params![pid, new_pid, new_rid],
                    )
                    .map_err(|e| e.to_string())?;
                    plugin_id_map.insert(pid.clone(), new_pid);
                } else {
                    tx.execute(
                        "UPDATE installed_external_plugins SET repo_id = ?2 WHERE id = ?1",
                        params![pid, new_rid],
                    )
                    .map_err(|e| e.to_string())?;
                }
            }
        }
        for (cid, rid, _, _, _) in &cache_rows {
            if let Some(new_rid) = repo_id_map.get(rid) {
                let new_cid = cid.replace(&format!(":{rid}:"), &format!(":{new_rid}:"));
                if new_cid != *cid && !existing_cache_ids.contains(&new_cid) {
                    tx.execute(
                        "UPDATE external_repo_catalog_cache SET id = ?2, repo_id = ?3 WHERE id = ?1",
                        params![cid, new_cid, new_rid],
                    )
                    .map_err(|e| e.to_string())?;
                    plugin_id_map.entry(cid.clone()).or_insert(new_cid);
                } else {
                    tx.execute(
                        "UPDATE external_repo_catalog_cache SET repo_id = ?2 WHERE id = ?1",
                        params![cid, new_rid],
                    )
                    .map_err(|e| e.to_string())?;
                }
            }
        }

        // Remap numeric source_id across all tables
        for (&old_sid, &new_sid) in &source_id_map {
            let old_s = old_sid.to_string();
            let new_s = new_sid.to_string();
            report.plugins_updated += tx
                .execute(
                    "UPDATE installed_external_plugins SET source_id = ?2 WHERE source_id = ?1",
                    params![old_sid, new_sid],
                )
                .map_err(|e| e.to_string())?;
            report.cache_updated += tx
                .execute(
                    "UPDATE external_repo_catalog_cache SET source_id = ?2 WHERE source_id = ?1",
                    params![old_sid, new_sid],
                )
                .map_err(|e| e.to_string())?;
            report.library_updated += tx
                .execute(
                    "UPDATE library_items SET source_id = ?2 WHERE source_id = ?1",
                    params![old_sid, new_sid],
                )
                .map_err(|e| e.to_string())?;
            report.history_updated += tx
                .execute(
                    "UPDATE reading_history SET source_id = ?2 WHERE source_id = ?1",
                    params![old_s, new_s],
                )
                .map_err(|e| e.to_string())?;
            report.updates_updated += tx
                .execute(
                    "UPDATE library_updates SET source_id = ?2 WHERE source_id = ?1",
                    params![old_sid, new_sid],
                )
                .map_err(|e| e.to_string())?;
            report.downloads_updated += tx
                .execute(
                    "UPDATE download_queue SET source_id = ?2 WHERE source_id = ?1",
                    params![old_s, new_s],
                )
                .map_err(|e| e.to_string())?;
        }

        // Remap JSON settings (`src.pinned.*`, `src.filter.hidden.*`, `browse.lastUsedSource.*`, `feed.savedSearches`)
        if !source_id_map.is_empty() || !plugin_id_map.is_empty() {
            let sid_str_map: HashMap<String, String> = source_id_map
                .iter()
                .map(|(o, n)| (o.to_string(), n.to_string()))
                .collect();
            let remap_str = |s: &str| -> Option<String> {
                sid_str_map.get(s).or_else(|| plugin_id_map.get(s)).cloned()
            };
            let setting_rows: Vec<(String, String)> = {
                let mut stmt = tx
                    .prepare(
                        "SELECT key, value_json FROM app_settings
                         WHERE key LIKE 'src.pinned.%'
                            OR key LIKE 'src.filter.hidden.%'
                            OR key LIKE 'browse.lastUsedSource.%'
                            OR key = 'browse.pinnedSources'
                            OR key = 'browse.disabledSources'
                            OR key = 'feed.savedSearches'",
                    )
                    .map_err(|e| e.to_string())?;
                let collected = stmt
                    .query_map([], |r| Ok((r.get(0)?, r.get(1)?)))
                    .map_err(|e| e.to_string())?
                    .filter_map(|x| x.ok())
                    .collect();
                collected
            };
            for (k, raw_v) in setting_rows {
                let Ok(mut val) = serde_json::from_str::<serde_json::Value>(&raw_v) else {
                    continue;
                };
                let mut changed = false;
                if let Some(arr) = val.as_array_mut() {
                    if k == "feed.savedSearches" {
                        for entry in arr.iter_mut() {
                            if let Some(obj) = entry.as_object_mut() {
                                if let Some(sv) = obj.get("sourceId").and_then(|x| x.as_str()).map(str::to_string) {
                                    if let Some(nv) = remap_str(&sv) {
                                        obj.insert("sourceId".to_string(), serde_json::Value::String(nv));
                                        changed = true;
                                    }
                                }
                            }
                        }
                    } else {
                        for item in arr.iter_mut() {
                            if let Some(s) = item.as_str().map(str::to_string) {
                                if let Some(ns) = remap_str(&s) {
                                    *item = serde_json::Value::String(ns);
                                    changed = true;
                                }
                            }
                        }
                    }
                } else if let Some(s) = val.as_str() {
                    if let Some(ns) = remap_str(s) {
                        val = serde_json::Value::String(ns);
                        changed = true;
                    }
                } else if let Some(obj) = val.as_object_mut() {
                    for v in obj.values_mut() {
                        if let Some(arr) = v.as_array_mut() {
                            for item in arr.iter_mut() {
                                if let Some(s) = item.as_str().map(str::to_string) {
                                    if let Some(ns) = remap_str(&s) {
                                        *item = serde_json::Value::String(ns);
                                        changed = true;
                                    }
                                }
                            }
                        }
                    }
                }
                if changed {
                    let next_json = serde_json::to_string(&val).map_err(|e| e.to_string())?;
                    tx.execute(
                        "UPDATE app_settings SET value_json = ?2 WHERE key = ?1",
                        params![k, next_json],
                    )
                    .map_err(|e| e.to_string())?;
                    report.settings_updated += 1;
                }
            }
        }

        // Persist lossless alias map (protected by `migration.` prefix) and completion marker
        if !source_id_map.is_empty() || !plugin_id_map.is_empty() || !repo_id_map.is_empty() {
            let alias_obj = serde_json::json!({
                "sourceIds": source_id_map.iter().map(|(o, n)| (o.to_string(), n.to_string())).collect::<BTreeMap<_, _>>(),
                "repoIds": repo_id_map,
                "pluginIds": plugin_id_map,
                "conflicts": report.conflicts,
            });
            let alias_json = serde_json::to_string(&alias_obj).map_err(|e| e.to_string())?;
            tx.execute(
                "INSERT INTO app_settings (key, value_json) VALUES ('migration.r26_1_ext_source_id_alias_map', ?1)
                 ON CONFLICT(key) DO UPDATE SET value_json = excluded.value_json",
                params![alias_json],
            )
            .map_err(|e| e.to_string())?;
        }
        tx.execute(
            "INSERT INTO app_settings (key, value_json) VALUES ('migration.r26_1_ext_source_id_md5_v1', 'true')
             ON CONFLICT(key) DO UPDATE SET value_json = 'true'",
            [],
        )
        .map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())?;
        Ok(report)
    }

    /// Idempotently converts legacy `"novel:<slug>"` source IDs stored in
    /// `installed_extensions.sources_json` into numeric MD5 IDs matching Android
    /// `NovelSourceWrapper.generateId` (preferring cached raw-language IDs from `repo_catalog_cache`).
    pub fn migrate_legacy_novel_source_ids(&self) -> Result<usize, String> {
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn
            .transaction_with_behavior(rusqlite::TransactionBehavior::Immediate)
            .map_err(|e| format!("Erro iniciando transação de migração novel source_id: {e}"))?;

        let mut pkg_to_id: std::collections::HashMap<String, String> = std::collections::HashMap::new();
        let mut slug_to_id: std::collections::HashMap<String, String> = std::collections::HashMap::new();
        {
            let mut cstmt = tx
                .prepare("SELECT catalog_json FROM repo_catalog_cache WHERE media_type = 'novel' ORDER BY updated_at DESC")
                .map_err(|e| e.to_string())?;
            let caches: Vec<String> = cstmt
                .query_map([], |r| r.get(0))
                .map_err(|e| e.to_string())?
                .filter_map(|x| x.ok())
                .collect();
            for cat_json in caches {
                let Ok(cat_val) = serde_json::from_str::<serde_json::Value>(&cat_json) else {
                    continue;
                };
                let Some(exts) = cat_val.get("extensions").and_then(|v| v.as_array()) else {
                    continue;
                };
                for ext in exts {
                    let pkg = ext.get("pkgName").and_then(|v| v.as_str()).unwrap_or("").trim();
                    let Some(srcs) = ext.get("sources").and_then(|v| v.as_array()) else {
                        continue;
                    };
                    let Some(sid) = srcs
                        .first()
                        .and_then(|s| s.get("id"))
                        .and_then(|v| v.as_str())
                        .map(str::trim)
                        .filter(|s| !s.is_empty() && s.chars().all(|c| c.is_ascii_digit()))
                    else {
                        continue;
                    };
                    if !pkg.is_empty() {
                        pkg_to_id.entry(pkg.to_string()).or_insert_with(|| sid.to_string());
                        if let Some(slug) = pkg.strip_prefix("novel.") {
                            slug_to_id.entry(slug.to_string()).or_insert_with(|| sid.to_string());
                        }
                    }
                }
            }
        }

        let rows: Vec<(String, String)> = {
            let mut stmt = tx
                .prepare("SELECT pkg_name, sources_json FROM installed_extensions WHERE media_type = 'novel' AND sources_json LIKE '%novel:%'")
                .map_err(|e| e.to_string())?;
            let iter = stmt
                .query_map([], |r| Ok((r.get(0)?, r.get(1)?)))
                .map_err(|e| e.to_string())?;
            iter.filter_map(|x| x.ok()).collect()
        };
        let mut updated = 0usize;
        let mut lib_remaps: Vec<(i64, i64)> = Vec::new();
        for (pkg, json_str) in rows {
            let Ok(mut sources) = serde_json::from_str::<Vec<RepoSource>>(&json_str) else {
                continue;
            };
            let mut changed = false;
            for src in &mut sources {
                if let Some(slug) = src.id.strip_prefix("novel:") {
                    if !slug.is_empty() {
                        let resolved = pkg_to_id
                            .get(&pkg)
                            .or_else(|| slug_to_id.get(slug))
                            .cloned()
                            .unwrap_or_else(|| crate::repo::compute_novel_source_id(slug, &src.lang).to_string());
                        if let Ok(canon_num) = resolved.parse::<i64>() {
                            let empty_hash = crate::repo::compute_novel_source_id(slug, "");
                            let canon_lang_hash = crate::repo::compute_novel_source_id(slug, &src.lang);
                            if empty_hash != canon_num {
                                lib_remaps.push((empty_hash, canon_num));
                            }
                            if canon_lang_hash != canon_num {
                                lib_remaps.push((canon_lang_hash, canon_num));
                            }
                        }
                        src.id = resolved;
                        changed = true;
                    }
                }
            }
            if changed {
                if let Ok(new_json) = serde_json::to_string(&sources) {
                    tx.execute(
                        "UPDATE installed_extensions SET sources_json = ?1 WHERE pkg_name = ?2",
                        params![new_json, pkg],
                    )
                    .map_err(|e| e.to_string())?;
                    updated += 1;
                }
            }
        }
        for (old_id, new_id) in lib_remaps {
            tx.execute(
                "UPDATE library_items SET source_id = ?2 WHERE content_type = 'novel' AND source_id = ?1",
                params![old_id, new_id],
            )
            .map_err(|e| e.to_string())?;
        }
        tx.commit().map_err(|e| e.to_string())?;
        Ok(updated)
    }

    pub fn replace_external_repo_cache(
        &self,
        repo_id: &str,
        items: &[ExternalRepoPluginDto],
    ) -> Result<(), String> {
        let now = chrono::Utc::now().to_rfc3339();
        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let tx = conn.transaction().map_err(|e| e.to_string())?;
        tx.execute("DELETE FROM external_repo_catalog_cache WHERE repo_id=?1", params![repo_id])
            .map_err(|e| e.to_string())?;
        for it in items {
            let tv_json = serde_json::to_string(&it.tv_types).unwrap_or_else(|_| "[]".into());
            let au_json = serde_json::to_string(&it.authors).unwrap_or_else(|_| "[]".into());
            tx.execute(
                "INSERT OR REPLACE INTO external_repo_catalog_cache (id, repo_id, format, internal_name, name, version, url, icon_url, description, language, tv_types_json, authors_json, file_hash, file_size, status, is_nsfw, source_id, updated_at)
                 VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18)",
                params![
                    it.id, repo_id, it.format, it.internal_name, it.name, it.version, it.url,
                    it.icon_url, it.description, it.language, tv_json, au_json, it.file_hash,
                    it.file_size as i64, it.status, it.is_nsfw as i64, it.source_id, now
                ],
            )
            .map_err(|e| e.to_string())?;
        }
        tx.execute(
            "UPDATE external_repos SET item_count=?2 WHERE id=?1",
            params![repo_id, items.len() as i64],
        )
        .map_err(|e| e.to_string())?;
        tx.commit().map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_external_repo_cache(&self, repo_id: Option<&str>) -> Result<Vec<ExternalRepoPluginDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut out = Vec::new();
        let sql = if repo_id.is_some() {
            "SELECT c.id, c.repo_id, c.format, c.internal_name, c.name, c.version, c.url, c.icon_url, c.description, c.language, c.tv_types_json, c.authors_json, c.file_hash, c.file_size, c.status, c.is_nsfw, c.source_id
             FROM external_repo_catalog_cache c WHERE c.repo_id=?1 ORDER BY c.name ASC"
        } else {
            "SELECT c.id, c.repo_id, c.format, c.internal_name, c.name, c.version, c.url, c.icon_url, c.description, c.language, c.tv_types_json, c.authors_json, c.file_hash, c.file_size, c.status, c.is_nsfw, c.source_id
             FROM external_repo_catalog_cache c
             LEFT JOIN external_repos r ON r.id = c.repo_id
             WHERE COALESCE(r.enabled, 1) != 0
             ORDER BY c.name ASC"
        };
        let mut stmt = conn.prepare(sql).map_err(|e| e.to_string())?;
        let map_row = |r: &rusqlite::Row<'_>| -> rusqlite::Result<ExternalRepoPluginDto> {
            let tv_s: String = r.get(10)?;
            let au_s: String = r.get(11)?;
            let sid: i64 = r.get(16)?;
            Ok(ExternalRepoPluginDto {
                id: r.get(0)?,
                repo_id: r.get(1)?,
                format: r.get(2)?,
                internal_name: r.get(3)?,
                name: r.get(4)?,
                version: r.get(5)?,
                url: r.get(6)?,
                icon_url: r.get(7)?,
                description: r.get(8)?,
                language: r.get(9)?,
                tv_types: serde_json::from_str(&tv_s).unwrap_or_default(),
                authors: serde_json::from_str(&au_s).unwrap_or_default(),
                file_hash: r.get(12)?,
                file_size: r.get::<_, i64>(13)?.max(0) as u64,
                status: r.get(14)?,
                is_nsfw: r.get::<_, i64>(15)? != 0,
                source_id: sid,
                source_id_str: sid.to_string(),
            })
        };
        let rows = if let Some(rid) = repo_id {
            stmt.query_map(params![rid], map_row).map_err(|e| e.to_string())?
        } else {
            stmt.query_map([], map_row).map_err(|e| e.to_string())?
        };
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    pub fn upsert_installed_external_plugin(&self, p: &InstalledExternalPluginDto) -> Result<(), String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let prov_json = serde_json::to_string(&p.provider_names).unwrap_or_else(|_| "[]".into());
        let types_json = serde_json::to_string(&p.supported_types).unwrap_or_else(|_| "[]".into());
        let pages_json = serde_json::to_string(&p.main_pages).unwrap_or_else(|_| "[]".into());
        conn.execute(
            "INSERT INTO installed_external_plugins (id, repo_id, format, internal_name, name, version, source_url, local_path, plugin_class, provider_names_json, sha256, language, icon_url, description, enabled, source_id, installed_at, has_main_page, supports_search, is_resolver_only, supported_types_json, main_pages_json)
             VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22)
             ON CONFLICT(id) DO UPDATE SET repo_id=?2, format=?3, internal_name=?4, name=?5, version=?6, source_url=?7, local_path=?8, plugin_class=?9, provider_names_json=?10, sha256=?11, language=?12, icon_url=?13, description=?14, enabled=?15, source_id=?16, has_main_page=?18, supports_search=?19, is_resolver_only=?20, supported_types_json=?21, main_pages_json=?22",
            params![
                p.id, p.repo_id, p.format, p.internal_name, p.name, p.version, p.source_url,
                p.local_path, p.plugin_class, prov_json, p.sha256, p.language, p.icon_url,
                p.description, p.enabled as i64, p.source_id, now,
                p.has_main_page as i64, p.supports_search as i64, p.is_resolver_only as i64,
                types_json, pages_json
            ],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_installed_external_plugins(&self) -> Result<Vec<InstalledExternalPluginDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn
            .prepare("SELECT id, repo_id, format, internal_name, name, version, source_url, local_path, plugin_class, provider_names_json, sha256, language, icon_url, description, enabled, source_id, installed_at, has_main_page, supports_search, is_resolver_only, supported_types_json, main_pages_json FROM installed_external_plugins ORDER BY name ASC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                let prov_s: String = r.get(9)?;
                let types_s: String = r.get(20).unwrap_or_else(|_| "[]".into());
                let pages_s: String = r.get(21).unwrap_or_else(|_| "[]".into());
                let sid: i64 = r.get(15)?;
                Ok(InstalledExternalPluginDto {
                    id: r.get(0)?,
                    repo_id: r.get(1)?,
                    format: r.get(2)?,
                    internal_name: r.get(3)?,
                    name: r.get(4)?,
                    version: r.get(5)?,
                    source_url: r.get(6)?,
                    local_path: r.get(7)?,
                    plugin_class: r.get(8)?,
                    provider_names: serde_json::from_str(&prov_s).unwrap_or_default(),
                    sha256: r.get(10)?,
                    language: r.get(11)?,
                    icon_url: r.get(12)?,
                    description: r.get(13)?,
                    enabled: r.get::<_, i64>(14)? != 0,
                    source_id: sid,
                    source_id_str: sid.to_string(),
                    installed_at: r.get(16)?,
                    has_main_page: r.get::<_, i64>(17).unwrap_or(1) != 0,
                    supports_search: r.get::<_, i64>(18).unwrap_or(1) != 0,
                    is_resolver_only: r.get::<_, i64>(19).unwrap_or(0) != 0,
                    supported_types: serde_json::from_str(&types_s).unwrap_or_default(),
                    main_pages: serde_json::from_str(&pages_s).unwrap_or_default(),
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows {
            out.push(r.map_err(|e| e.to_string())?);
        }
        Ok(out)
    }

    pub fn toggle_installed_external_plugin(&self, id: &str, enabled: bool) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "UPDATE installed_external_plugins SET enabled=?2 WHERE id=?1",
            params![id, enabled as i64],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn remove_installed_external_plugin(&self, id: &str) -> Result<Option<String>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let local_path: Option<String> = conn
            .query_row(
                "SELECT local_path FROM installed_external_plugins WHERE id=?1",
                params![id],
                |r| r.get(0),
            )
            .ok();
        conn.execute("DELETE FROM installed_external_plugins WHERE id=?1", params![id])
            .map_err(|e| e.to_string())?;
        Ok(local_path)
    }

    pub fn upsert_download_task(&self, r: &DownloadQueueRowDto) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO download_queue (id, media_type, pkg_name, source_id, source_name, work_title, item_name, item_url, direct_url, headers_json, subtitle_urls_json, preferred_quality, save_as_cbz, status, progress_pct, bytes_done, total_bytes, units_done, total_units, saved_path, error, updated_at)
             VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16,?17,?18,?19,?20,?21,?22)
             ON CONFLICT(id) DO UPDATE SET status=?14, progress_pct=?15, bytes_done=?16, total_bytes=?17, units_done=?18, total_units=?19, saved_path=?20, error=?21, updated_at=?22",
            params![
                r.id, r.media_type, r.pkg_name, r.source_id, r.source_name, r.work_title,
                r.item_name, r.item_url, r.direct_url, r.headers_json, r.subtitle_urls_json,
                r.preferred_quality, r.save_as_cbz.map(|b| b as i64), r.status,
                r.progress_pct.map(|v| v as f64), r.bytes_done as i64,
                r.total_bytes.map(|v| v as i64), r.units_done as i64,
                r.total_units.map(|v| v as i64), r.saved_path, r.error, r.updated_at
            ],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_download_tasks(&self) -> Result<Vec<DownloadQueueRowDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn
            .prepare("SELECT id, media_type, pkg_name, source_id, source_name, work_title, item_name, item_url, direct_url, headers_json, subtitle_urls_json, preferred_quality, save_as_cbz, status, progress_pct, bytes_done, total_bytes, units_done, total_units, saved_path, error, updated_at FROM download_queue ORDER BY updated_at DESC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(DownloadQueueRowDto {
                    id: r.get(0)?,
                    media_type: r.get(1)?,
                    pkg_name: r.get(2)?,
                    source_id: r.get(3)?,
                    source_name: r.get(4)?,
                    work_title: r.get(5)?,
                    item_name: r.get(6)?,
                    item_url: r.get(7)?,
                    direct_url: r.get(8)?,
                    headers_json: r.get(9)?,
                    subtitle_urls_json: r.get(10)?,
                    preferred_quality: r.get(11)?,
                    save_as_cbz: r.get::<_, Option<i64>>(12)?.map(|v| v != 0),
                    status: r.get(13)?,
                    progress_pct: r.get::<_, Option<f64>>(14)?.map(|v| v as f32),
                    bytes_done: r.get::<_, i64>(15)?.max(0) as u64,
                    total_bytes: r.get::<_, Option<i64>>(16)?.map(|v| v.max(0) as u64),
                    units_done: r.get::<_, i64>(17)?.max(0) as usize,
                    total_units: r.get::<_, Option<i64>>(18)?.map(|v| v.max(0) as usize),
                    saved_path: r.get(19)?,
                    error: r.get(20)?,
                    updated_at: r.get(21)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        Ok(out)
    }

    pub fn delete_download_task(&self, id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("DELETE FROM download_queue WHERE id=?1", params![id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn clear_finished_download_tasks(&self) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("DELETE FROM download_queue WHERE status IN ('done','canceled')", [])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn set_setting(&self, key: &str, value_json: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO app_settings (key, value_json) VALUES (?1, ?2)
             ON CONFLICT(key) DO UPDATE SET value_json=?2",
            params![key, value_json],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn delete_setting(&self, key: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("DELETE FROM app_settings WHERE key=?1", params![key])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn get_setting(&self, key: &str) -> Result<Option<String>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        match conn.query_row("SELECT value_json FROM app_settings WHERE key=?1", params![key], |r| r.get(0)) {
            Ok(v) => Ok(Some(v)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e.to_string()),
        }
    }

    pub fn get_all_settings(&self) -> Result<HashMap<String, String>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn.prepare("SELECT key, value_json FROM app_settings").map_err(|e| e.to_string())?;
        let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?))).map_err(|e| e.to_string())?;
        let mut out = HashMap::new();
        for r in rows {
            let (k, v) = r.map_err(|e| e.to_string())?;
            out.insert(k, v);
        }
        Ok(out)
    }

    /// Resets user UI/app preferences to defaults while preserving onboarding state,
    /// installation identity, library, history, downloads, accounts, and secret vault.
    pub fn reset_app_settings_to_defaults(&self) -> Result<usize, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let deleted = conn
            .execute(
                "DELETE FROM app_settings
                 WHERE key NOT IN (
                   'storage.onboardingDone',
                   'app.installationId',
                   'app.donationCampaignShown',
                   'ui.categoryCustomizationPopupShown',
                   'extensions.reinstall_queue',
                   'extensions.reinstall_external_queue'
                 )
                 AND key NOT LIKE 'migration.%'",
                [],
            )
            .map_err(|e| e.to_string())?;
        Ok(deleted)
    }

    pub fn list_tracker_accounts(&self) -> Result<Vec<TrackerAccountDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn
            .prepare("SELECT service_id, service_name, username, connected, updated_at FROM tracker_accounts ORDER BY service_name ASC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(TrackerAccountDto {
                    service_id: r.get(0)?,
                    service_name: r.get(1)?,
                    username: r.get(2)?,
                    connected: r.get::<_, i64>(3)? != 0,
                    updated_at: r.get(4)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        Ok(out)
    }

    pub fn upsert_tracker_account(&self, service_id: &str, service_name: &str, username: &str, connected: bool) -> Result<(), String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO tracker_accounts (service_id, service_name, username, connected, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5)
             ON CONFLICT(service_id) DO UPDATE SET service_name=?2, username=?3, connected=?4, updated_at=?5",
            params![service_id, service_name, username, connected as i64, now],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn delete_tracker_account(&self, service_id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("DELETE FROM tracker_accounts WHERE service_id=?1", params![service_id])
            .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_work_trackers(&self, work_key: &str) -> Result<Vec<WorkTrackerDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn
            .prepare("SELECT id, work_key, service_id, remote_title, remote_id, status, progress, total_units, score, started_at, finished_at, updated_at FROM work_trackers WHERE work_key=?1 ORDER BY service_id ASC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map(params![work_key], |r| {
                Ok(WorkTrackerDto {
                    id: r.get(0)?,
                    work_key: r.get(1)?,
                    service_id: r.get(2)?,
                    remote_title: r.get(3)?,
                    remote_id: r.get(4)?,
                    status: r.get(5)?,
                    progress: r.get(6)?,
                    total_units: r.get(7)?,
                    score: r.get(8)?,
                    started_at: r.get(9)?,
                    finished_at: r.get(10)?,
                    updated_at: r.get(11)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        Ok(out)
    }

    pub fn upsert_work_tracker(&self, item: &WorkTrackerDto) -> Result<(), String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO work_trackers (id, work_key, service_id, remote_title, remote_id, status, progress, total_units, score, started_at, finished_at, updated_at)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)
             ON CONFLICT(work_key, service_id) DO UPDATE SET
               remote_title=?4, remote_id=?5, status=?6, progress=?7, total_units=?8, score=?9, started_at=?10, finished_at=?11, updated_at=?12",
            params![
                item.id, item.work_key, item.service_id, item.remote_title, item.remote_id,
                item.status, item.progress, item.total_units, item.score,
                item.started_at, item.finished_at, now
            ],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn delete_work_tracker(&self, work_key: &str, service_id: &str) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "DELETE FROM work_trackers WHERE work_key=?1 AND service_id=?2",
            params![work_key, service_id],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_all_work_trackers(&self) -> Result<Vec<WorkTrackerDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn
            .prepare("SELECT id, work_key, service_id, remote_title, remote_id, status, progress, total_units, score, started_at, finished_at, updated_at FROM work_trackers ORDER BY work_key ASC, service_id ASC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(WorkTrackerDto {
                    id: r.get(0)?,
                    work_key: r.get(1)?,
                    service_id: r.get(2)?,
                    remote_title: r.get(3)?,
                    remote_id: r.get(4)?,
                    status: r.get(5)?,
                    progress: r.get(6)?,
                    total_units: r.get(7)?,
                    score: r.get(8)?,
                    started_at: r.get(9)?,
                    finished_at: r.get(10)?,
                    updated_at: r.get(11)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        Ok(out)
    }

    pub fn list_all_chapter_progress(&self) -> Result<Vec<ChapterProgressDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn
            .prepare("SELECT content_type, source_pkg, manga_url, chapter_url, chapter_name, page_index, position_sec, duration_sec, completed, read_at FROM chapter_progress ORDER BY read_at DESC")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(ChapterProgressDto {
                    content_type: r.get(0)?,
                    source_pkg: r.get(1)?,
                    manga_url: r.get(2)?,
                    chapter_url: r.get(3)?,
                    chapter_name: r.get(4)?,
                    page_index: r.get(5)?,
                    position_sec: r.get(6)?,
                    duration_sec: r.get(7)?,
                    completed: r.get::<_, i64>(8)? != 0,
                    read_at: r.get(9)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for r in rows { out.push(r.map_err(|e| e.to_string())?); }
        Ok(out)
    }

    pub fn is_secret_setting_key(key: &str) -> bool {
        nox_core_domain::is_forbidden_secret_key(key)
    }

    /// Creates a consistent WAL-safe backup copy of `db_path` at `dst` using checkpoint + temp file + sync_all + atomic rename.
    pub fn create_wal_safe_backup(&self, db_path: &Path, dst: &Path) -> Result<u64, String> {
        if !db_path.is_file() {
            return Err(format!("Banco de dados não encontrado: {}", db_path.display()));
        }
        if let Some(parent) = dst.parent() {
            if !parent.as_os_str().is_empty() {
                std::fs::create_dir_all(parent)
                    .map_err(|e| format!("Falha criando pasta de backup: {e}"))?;
            }
        }
        let tmp_path = dst.with_extension("bak.tmp");
        let _conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        _conn
            .execute_batch("PRAGMA wal_checkpoint(TRUNCATE);")
            .map_err(|e| format!("Falha no checkpoint WAL antes do backup: {e}"))?;
        let copy_res = (|| -> Result<u64, String> {
            let mut src_f = std::fs::File::open(db_path)
                .map_err(|e| format!("Falha abrindo banco para backup: {e}"))?;
            let mut tmp_f = std::fs::File::create(&tmp_path)
                .map_err(|e| format!("Falha criando arquivo temporário de backup: {e}"))?;
            std::io::copy(&mut src_f, &mut tmp_f)
                .map_err(|e| format!("Falha copiando banco para backup: {e}"))?;
            tmp_f
                .sync_all()
                .map_err(|e| format!("Falha sincronizando backup em disco: {e}"))?;
            drop(tmp_f);
            std::fs::rename(&tmp_path, dst)
                .map_err(|e| format!("Falha finalizando backup atômico: {e}"))?;
            std::fs::metadata(dst)
                .map(|m| m.len())
                .map_err(|e| format!("Falha lendo tamanho do backup: {e}"))
        })();
        if copy_res.is_err() {
            let _ = std::fs::remove_file(&tmp_path);
        }
        copy_res
    }

    /// Validates `src` with SQLite `PRAGMA quick_check;` and restores it into the live DB atomically via SQLite online backup API.
    pub fn restore_from_backup_file(&self, src: &Path, db_path: &Path) -> Result<(), String> {
        if !src.is_file() {
            return Err(format!("Arquivo de backup não encontrado: {}", src.display()));
        }
        let src_conn = Connection::open_with_flags(src, OpenFlags::SQLITE_OPEN_READ_ONLY)
            .map_err(|e| format!("Arquivo de backup SQLite inválido ou ilegível: {e}"))?;
        let check: String = src_conn
            .query_row("PRAGMA quick_check;", [], |r| r.get(0))
            .map_err(|e| format!("Falha verificando integridade do backup: {e}"))?;
        if !check.eq_ignore_ascii_case("ok") {
            return Err(format!("Backup falhou na verificação de integridade: {check}"));
        }

        let safety_bak = db_path.with_extension("db.pre_restore.bak");
        let same_file = matches!(
            (std::fs::canonicalize(src), std::fs::canonicalize(&safety_bak)),
            (Ok(a), Ok(b)) if a == b
        );
        if db_path.is_file() && !same_file {
            let _ = self.create_wal_safe_backup(db_path, &safety_bak)?;
        }

        let mut conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        {
            let backup = rusqlite::backup::Backup::new(&src_conn, &mut conn)
                .map_err(|e| format!("Falha iniciando restauração SQLite: {e}"))?;
            backup
                .run_to_completion(128, std::time::Duration::from_millis(5), None)
                .map_err(|e| format!("Falha restaurando banco SQLite: {e}"))?;
        }
        let _ = conn.execute_batch("PRAGMA wal_checkpoint(TRUNCATE);");
        Ok(())
    }

    /// Looks up `(content_type, source_id)` for a work URL (or `stable_id`) in `library_items`,
    /// falling back to `reading_history`.
    pub fn lookup_library_meta_for_url(&self, url: &str) -> Option<(String, i64)> {
        let trimmed = url.trim();
        if trimmed.is_empty() {
            return None;
        }
        let norm = nox_core_domain::normalize_relative_or_abs_url(trimmed);
        let conn = self.conn.lock().ok()?;
        let direct: Option<(String, i64)> = conn
            .query_row(
                "SELECT content_type, source_id FROM library_items
                 WHERE url=?1 OR stable_id=?1 OR rtrim(url, '/')=rtrim(?1, '/') OR url=?2
                 LIMIT 1",
                params![trimmed, norm],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .ok();
        if direct.is_some() {
            return direct;
        }
        let from_hist: Option<(String, String)> = conn
            .query_row(
                "SELECT content_type, source_id FROM reading_history
                 WHERE manga_url=?1 OR rtrim(manga_url, '/')=rtrim(?1, '/') OR manga_url=?2
                 ORDER BY read_at DESC LIMIT 1",
                params![trimmed, norm],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .ok();
        from_hist.map(|(ct, sid)| (ct, sid.parse::<i64>().unwrap_or(0)))
    }

    /// Looks up the work title for a `(content_type, url)` pair from `library_items` or `reading_history`.
    pub fn lookup_library_title_for_url(&self, content_type: &str, url: &str) -> Option<String> {
        let trimmed = url.trim();
        if trimmed.is_empty() {
            return None;
        }
        let norm = nox_core_domain::normalize_relative_or_abs_url(trimmed);
        let conn = self.conn.lock().ok()?;
        let from_lib: Option<String> = conn
            .query_row(
                "SELECT title FROM library_items
                 WHERE content_type=?1 AND (url=?2 OR rtrim(url, '/')=rtrim(?2, '/') OR url=?3)
                   AND trim(title) != ''
                 LIMIT 1",
                params![content_type, trimmed, norm],
                |r| r.get(0),
            )
            .ok();
        if from_lib.is_some() {
            return from_lib;
        }
        conn.query_row(
            "SELECT manga_title FROM reading_history
             WHERE content_type=?1 AND (manga_url=?2 OR rtrim(manga_url, '/')=rtrim(?2, '/') OR manga_url=?3)
               AND trim(manga_title) != ''
             ORDER BY read_at DESC LIMIT 1",
            params![content_type, trimmed, norm],
            |r| r.get(0),
        )
        .ok()
    }

    /// Reuses an existing `source_pkg` for `(content_type, manga_url, chapter_url)` so synced
    /// history does not create a duplicate `chapter_progress` row under `"sync"`.
    pub fn lookup_history_source_pkg(&self, content_type: &str, manga_url: &str, chapter_url: &str) -> Option<String> {
        let conn = self.conn.lock().ok()?;
        let from_prog: Option<String> = conn
            .query_row(
                "SELECT source_pkg FROM chapter_progress
                 WHERE content_type=?1 AND manga_url=?2 AND chapter_url=?3 AND trim(source_pkg) != ''
                 LIMIT 1",
                params![content_type, manga_url, chapter_url],
                |r| r.get(0),
            )
            .ok();
        if from_prog.is_some() {
            return from_prog;
        }
        conn.query_row(
            "SELECT source_pkg FROM reading_history
             WHERE content_type=?1 AND manga_url=?2 AND trim(source_pkg) != ''
             ORDER BY read_at DESC LIMIT 1",
            params![content_type, manga_url],
            |r| r.get(0),
        )
        .ok()
    }

    /// Explicitly resets `completed = 0` for a chapter progress entry (used for `ExplicitMarkUnreadReset`).
    pub fn reset_chapter_progress_completed(&self, p: &ChapterProgressDto) -> Result<(), String> {
        let now = chrono::Utc::now().to_rfc3339();
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO chapter_progress (
                content_type, source_pkg, manga_url, chapter_url, chapter_name,
                page_index, position_sec, duration_sec, completed, read_at
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, 0, ?9)
            ON CONFLICT(content_type, source_pkg, manga_url, chapter_url) DO UPDATE SET
                chapter_name=excluded.chapter_name,
                page_index=excluded.page_index,
                position_sec=excluded.position_sec,
                duration_sec=CASE WHEN excluded.duration_sec > 0 THEN excluded.duration_sec ELSE chapter_progress.duration_sec END,
                completed=0,
                read_at=excluded.read_at",
            params![
                p.content_type, p.source_pkg, p.manga_url, p.chapter_url, p.chapter_name,
                p.page_index, p.position_sec, p.duration_sec, now
            ],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn stats_summary(&self) -> Result<serde_json::Value, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let count_where = |sql: &str| -> i64 {
            conn.query_row(sql, [], |r| r.get::<_, i64>(0)).unwrap_or(0)
        };
        let lib_manga = count_where("SELECT COUNT(*) FROM library_items WHERE content_type='manga'");
        let lib_anime = count_where("SELECT COUNT(*) FROM library_items WHERE content_type='anime'");
        let lib_novel = count_where("SELECT COUNT(*) FROM library_items WHERE content_type='novel'");
        let lib_streaming = count_where("SELECT COUNT(*) FROM library_items WHERE content_type='streaming'");
        let hist_manga = count_where("SELECT COUNT(*) FROM reading_history WHERE content_type='manga'");
        let hist_anime = count_where("SELECT COUNT(*) FROM reading_history WHERE content_type='anime'");
        let hist_novel = count_where("SELECT COUNT(*) FROM reading_history WHERE content_type='novel'");
        let hist_streaming = count_where("SELECT COUNT(*) FROM reading_history WHERE content_type='streaming'");
        let ext_manga = count_where("SELECT COUNT(*) FROM installed_extensions WHERE media_type='manga'");
        let ext_anime = count_where("SELECT COUNT(*) FROM installed_extensions WHERE media_type='anime'");
        let ext_novel = count_where("SELECT COUNT(*) FROM installed_extensions WHERE media_type='novel'");
        let ext_streaming = count_where("SELECT COUNT(*) FROM installed_extensions WHERE media_type='streaming'");
        let ch_total = count_where("SELECT COUNT(*) FROM chapter_progress");
        let ch_completed = count_where("SELECT COUNT(*) FROM chapter_progress WHERE completed=1");
        let watch_sec: f64 = conn
            .query_row("SELECT COALESCE(SUM(position_sec), 0.0) FROM chapter_progress WHERE content_type IN ('anime', 'streaming')", [], |r| r.get(0))
            .unwrap_or(0.0);
        let tracked_works = count_where("SELECT COUNT(DISTINCT work_key) FROM work_trackers");
        let repos_count = count_where("SELECT COUNT(*) FROM extension_repos");
        let db_pages = count_where("PRAGMA page_count");
        let db_freelist = count_where("PRAGMA freelist_count");
        Ok(serde_json::json!({
            "library": { "manga": lib_manga, "anime": lib_anime, "novel": lib_novel, "streaming": lib_streaming, "total": lib_manga + lib_anime + lib_novel + lib_streaming },
            "history": { "manga": hist_manga, "anime": hist_anime, "novel": hist_novel, "streaming": hist_streaming, "total": hist_manga + hist_anime + hist_novel + hist_streaming },
            "extensions": { "manga": ext_manga, "anime": ext_anime, "novel": ext_novel, "streaming": ext_streaming, "total": ext_manga + ext_anime + ext_novel + ext_streaming },
            "chaptersProgressTotal": ch_total,
            "chaptersCompleted": ch_completed,
            "animeWatchSeconds": watch_sec.round() as i64,
            "trackedWorks": tracked_works,
            "reposCount": repos_count,
            "dbPageCount": db_pages,
            "dbFreelistCount": db_freelist,
        }))
    }

    pub fn export_backup_payload(&self) -> Result<serde_json::Value, String> {
        self.export_backup_payload_internal(None)
    }

    pub fn export_backup_payload_with_roots(&self, data_root: &Path) -> Result<serde_json::Value, String> {
        self.export_backup_payload_internal(Some(data_root))
    }

    fn export_backup_payload_internal(&self, data_root: Option<&Path>) -> Result<serde_json::Value, String> {
        let library = self.list_library_items(None)?;
        let history = self.list_all_history(None)?;
        let progress = self.list_all_chapter_progress()?;
        let trackers = self.list_all_work_trackers()?;
        let repos: Vec<ExtensionRepoMeta> = self
            .list_repos(None)?
            .into_iter()
            .filter_map(|mut r| {
                r.url = nox_core_domain::sanitize_repo_url(&r.url)?;
                Some(r)
            })
            .collect();
        let external_repos: Vec<ExternalRepoDto> = self
            .list_external_repos()?
            .into_iter()
            .filter_map(|mut r| {
                r.url = nox_core_domain::sanitize_repo_url(&r.url)?;
                Some(r)
            })
            .collect();
        let installed_extensions: Vec<serde_json::Value> = self
            .list_extensions()?
            .iter()
            .map(sanitize_ext_for_backup)
            .collect();
        let installed_external_plugins: Vec<serde_json::Value> = self
            .list_installed_external_plugins()?
            .into_iter()
            .map(|p| {
                serde_json::json!({
                    "id": p.id,
                    "repoId": p.repo_id,
                    "format": p.format,
                    "internalName": p.internal_name,
                    "name": p.name,
                    "version": p.version,
                    "sourceUrl": nox_core_domain::sanitize_repo_url(&p.source_url).unwrap_or_default(),
                    "pluginClass": p.plugin_class,
                    "providerNames": p.provider_names,
                    "language": p.language,
                    "iconUrl": p.icon_url,
                    "description": p.description,
                    "enabled": p.enabled,
                    "sourceId": p.source_id,
                    "sourceIdStr": p.source_id.to_string(),
                })
            })
            .collect();
        let tracker_accounts = self.list_tracker_accounts()?;
        let roots = data_root.map(LocalPathTokenRoots::from_data_root);
        let mut settings = self.get_all_settings()?;
        settings.retain(|k, _| {
            !Self::is_secret_setting_key(k)
                && !k.starts_with("sync.last_outbound_")
                && !k.starts_with("migration.r26_1_ext_source_id_")
                && !k.starts_with("schicksal.")
        });
        if let Some(ref r) = roots {
            for (k, v) in settings.iter_mut() {
                *v = r.normalize_value(k, v);
            }
        }
        Ok(serde_json::json!({
            "format": "project-nox-desktop-backup",
            "schemaVersion": 2,
            "exportedAtUtc": chrono::Utc::now().to_rfc3339(),
            "library": library,
            "history": history,
            "chapterProgress": progress,
            "workTrackers": trackers,
            "repos": repos,
            "externalRepos": external_repos,
            "installedExtensions": installed_extensions,
            "installedExternalPlugins": installed_external_plugins,
            "trackerAccounts": tracker_accounts,
            "settings": settings,
        }))
    }

    /// Dry-run preview of a backup import without modifying the database.
    pub fn preview_backup_import(&self, payload: &serde_json::Value) -> Result<serde_json::Value, String> {
        self.preview_backup_import_internal(payload, None)
    }

    pub fn preview_backup_import_with_roots(
        &self,
        payload: &serde_json::Value,
        data_root: &Path,
    ) -> Result<serde_json::Value, String> {
        self.preview_backup_import_internal(payload, Some(data_root))
    }

    fn preview_backup_import_internal(
        &self,
        payload: &serde_json::Value,
        data_root: Option<&Path>,
    ) -> Result<serde_json::Value, String> {
        let fmt = payload.get("format").and_then(|v| v.as_str()).unwrap_or("");
        if fmt != "project-nox-desktop-backup" {
            return Err("Formato de backup inválido (esperado 'project-nox-desktop-backup').".into());
        }

        let existing_lib: HashMap<String, LibraryItemDto> = self
            .list_library_items(None)?
            .into_iter()
            .map(|i| (i.stable_id.clone(), i))
            .collect();
        let (mut lib_new, mut lib_upd, mut lib_same) = (0usize, 0usize, 0usize);
        if let Some(arr) = payload.get("library").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(item) = serde_json::from_value::<LibraryItemDto>(v.clone()) {
                    match existing_lib.get(&item.stable_id) {
                        None => lib_new += 1,
                        Some(cur)
                            if cur.title == item.title
                                && cur.author == item.author
                                && cur.cover_url == item.cover_url
                                && cur.category == item.category
                                && cur.favorite == item.favorite
                                && cur.chapters_read == item.chapters_read
                                && cur.chapters_total == item.chapters_total =>
                        {
                            lib_same += 1;
                        }
                        Some(_) => lib_upd += 1,
                    }
                }
            }
        }

        let existing_hist: HashMap<(String, String, String), HistoryEntryDto> = self
            .list_all_history(None)?
            .into_iter()
            .map(|h| ((h.content_type.clone(), h.source_pkg.clone(), h.manga_url.clone()), h))
            .collect();
        let (mut hist_new, mut hist_upd, mut hist_same) = (0usize, 0usize, 0usize);
        if let Some(arr) = payload.get("history").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(h) = serde_json::from_value::<HistoryEntryDto>(v.clone()) {
                    let key = (
                        infer_extension_media_type(&h.source_pkg, "", "", &h.content_type),
                        h.source_pkg.clone(),
                        h.manga_url.clone(),
                    );
                    match existing_hist.get(&key) {
                        None => hist_new += 1,
                        Some(cur)
                            if cur.chapter_url == h.chapter_url
                                && cur.page_index == h.page_index
                                && (cur.position_sec - h.position_sec).abs() < 0.01 =>
                        {
                            hist_same += 1;
                        }
                        Some(_) => hist_upd += 1,
                    }
                }
            }
        }

        let existing_prog: HashMap<(String, String, String, String), ChapterProgressDto> = self
            .list_all_chapter_progress()?
            .into_iter()
            .map(|p| {
                (
                    (
                        p.content_type.clone(),
                        p.source_pkg.clone(),
                        p.manga_url.clone(),
                        p.chapter_url.clone(),
                    ),
                    p,
                )
            })
            .collect();
        let (mut prog_new, mut prog_upd, mut prog_same) = (0usize, 0usize, 0usize);
        if let Some(arr) = payload.get("chapterProgress").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(p) = serde_json::from_value::<ChapterProgressDto>(v.clone()) {
                    let key = (
                        p.content_type.clone(),
                        p.source_pkg.clone(),
                        p.manga_url.clone(),
                        p.chapter_url.clone(),
                    );
                    match existing_prog.get(&key) {
                        None => prog_new += 1,
                        Some(cur)
                            if cur.page_index == p.page_index
                                && (cur.position_sec - p.position_sec).abs() < 0.01
                                && (cur.completed || !p.completed) =>
                        {
                            prog_same += 1;
                        }
                        Some(_) => prog_upd += 1,
                    }
                }
            }
        }

        let existing_trackers: HashMap<(String, String), WorkTrackerDto> = self
            .list_all_work_trackers()?
            .into_iter()
            .map(|t| ((t.work_key.clone(), t.service_id.clone()), t))
            .collect();
        let (mut trk_new, mut trk_upd, mut trk_same) = (0usize, 0usize, 0usize);
        if let Some(arr) = payload.get("workTrackers").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(t) = serde_json::from_value::<WorkTrackerDto>(v.clone()) {
                    match existing_trackers.get(&(t.work_key.clone(), t.service_id.clone())) {
                        None => trk_new += 1,
                        Some(cur)
                            if cur.remote_id == t.remote_id
                                && cur.remote_title == t.remote_title
                                && cur.status == t.status
                                && cur.progress == t.progress
                                && (cur.score - t.score).abs() < 0.001 =>
                        {
                            trk_same += 1;
                        }
                        Some(_) => trk_upd += 1,
                    }
                }
            }
        }

        let existing_repos: HashMap<String, ExtensionRepoMeta> = self
            .list_repos(None)?
            .into_iter()
            .map(|r| (r.url.clone(), r))
            .collect();
        let (mut repo_new, mut repo_upd, mut repo_same, mut skipped_invalid_urls) =
            (0usize, 0usize, 0usize, 0usize);
        if let Some(arr) = payload.get("repos").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(r) = serde_json::from_value::<ExtensionRepoMeta>(v.clone()) {
                    let Some(clean_url) = nox_core_domain::sanitize_repo_url(&r.url) else {
                        skipped_invalid_urls += 1;
                        continue;
                    };
                    match existing_repos.get(&clean_url) {
                        None => repo_new += 1,
                        Some(cur)
                            if cur.name == r.name
                                && cur.format == r.format
                                && cur.media_type == r.media_type =>
                        {
                            repo_same += 1;
                        }
                        Some(_) => repo_upd += 1,
                    }
                }
            }
        }

        let existing_ext_repos: HashMap<String, ExternalRepoDto> = self
            .list_external_repos()?
            .into_iter()
            .map(|r| (r.id.clone(), r))
            .collect();
        let (mut erepo_new, mut erepo_upd, mut erepo_same) = (0usize, 0usize, 0usize);
        if let Some(arr) = payload.get("externalRepos").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(r) = serde_json::from_value::<ExternalRepoDto>(v.clone()) {
                    let Some(clean_url) = nox_core_domain::sanitize_repo_url(&r.url) else {
                        skipped_invalid_urls += 1;
                        continue;
                    };
                    match existing_ext_repos.get(&r.id) {
                        None => erepo_new += 1,
                        Some(cur)
                            if cur.name == r.name
                                && cur.format == r.format
                                && cur.url == clean_url
                                && cur.enabled == r.enabled =>
                        {
                            erepo_same += 1;
                        }
                        Some(_) => erepo_upd += 1,
                    }
                }
            }
        }

        let existing_exts: HashSet<String> = self
            .list_extensions()?
            .into_iter()
            .filter(|e| !e.jar_path.trim().is_empty() && Path::new(&e.jar_path).is_file())
            .map(|e| e.pkg_name)
            .collect();
        let (mut ext_queue_new, mut ext_already_installed) = (0usize, 0usize);
        if let Some(arr) = payload.get("installedExtensions").and_then(|v| v.as_array()) {
            for v in arr {
                let pkg = v
                    .get("pkgName")
                    .or_else(|| v.get("pkg_name"))
                    .and_then(|x| x.as_str())
                    .unwrap_or("");
                if pkg.is_empty() {
                    continue;
                }
                if existing_exts.contains(pkg) {
                    ext_already_installed += 1;
                } else {
                    ext_queue_new += 1;
                }
            }
        }

        let existing_taccts: HashMap<String, TrackerAccountDto> = self
            .list_tracker_accounts()?
            .into_iter()
            .map(|a| (a.service_id.clone(), a))
            .collect();
        let (mut tacct_new, mut tacct_upd, mut tacct_same) = (0usize, 0usize, 0usize);
        if let Some(arr) = payload.get("trackerAccounts").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(a) = serde_json::from_value::<TrackerAccountDto>(v.clone()) {
                    match existing_taccts.get(&a.service_id) {
                        None => tacct_new += 1,
                        Some(cur)
                            if cur.service_name == a.service_name && cur.username == a.username =>
                        {
                            tacct_same += 1;
                        }
                        Some(_) => tacct_upd += 1,
                    }
                }
            }
        }

        let existing_settings = self.get_all_settings()?;
        let roots = data_root.map(LocalPathTokenRoots::from_data_root);
        let (mut set_new, mut set_upd, mut set_same, mut skipped_secrets, mut skipped_foreign_paths) =
            (0usize, 0usize, 0usize, 0usize, 0usize);
        if let Some(obj) = payload.get("settings").and_then(|v| v.as_object()) {
            for (k, v) in obj {
                if Self::is_secret_setting_key(k) || k.starts_with("schicksal.") {
                    skipped_secrets += 1;
                    continue;
                }
                let Some(raw) = v.as_str() else { continue };
                let resolved = if let Some(ref r) = roots {
                    match r.resolve_value(k, raw) {
                        Some(s) => s,
                        None => {
                            skipped_foreign_paths += 1;
                            continue;
                        }
                    }
                } else {
                    if LocalPathTokenRoots::is_path_setting_key(k)
                        && LocalPathTokenRoots::is_foreign_absolute_path(raw.trim_matches('"'))
                    {
                        skipped_foreign_paths += 1;
                        continue;
                    }
                    raw.to_string()
                };
                match existing_settings.get(k) {
                    None => set_new += 1,
                    Some(cur) if cur == &resolved => set_same += 1,
                    Some(_) => set_upd += 1,
                }
            }
        }

        Ok(serde_json::json!({
            "dryRun": true,
            "schemaVersion": payload.get("schemaVersion").and_then(|v| v.as_u64()).unwrap_or(1),
            "library": { "new": lib_new, "updated": lib_upd, "unchanged": lib_same },
            "history": { "new": hist_new, "updated": hist_upd, "unchanged": hist_same },
            "chapterProgress": { "new": prog_new, "updated": prog_upd, "unchanged": prog_same },
            "workTrackers": { "new": trk_new, "updated": trk_upd, "unchanged": trk_same },
            "repos": { "new": repo_new, "updated": repo_upd, "unchanged": repo_same },
            "externalRepos": { "new": erepo_new, "updated": erepo_upd, "unchanged": erepo_same },
            "installedExtensions": { "queuedForReinstall": ext_queue_new, "alreadyInstalled": ext_already_installed },
            "trackerAccounts": { "new": tacct_new, "updated": tacct_upd, "unchanged": tacct_same },
            "settings": { "new": set_new, "updated": set_upd, "unchanged": set_same },
            "skippedSecrets": skipped_secrets,
            "skippedForeignPaths": skipped_foreign_paths,
            "skippedInvalidUrls": skipped_invalid_urls,
        }))
    }

    pub fn import_backup_payload(&self, payload: &serde_json::Value, db_path: &Path) -> Result<serde_json::Value, String> {
        let fmt = payload.get("format").and_then(|v| v.as_str()).unwrap_or("");
        if fmt != "project-nox-desktop-backup" {
            return Err("Formato de backup inválido (esperado 'project-nox-desktop-backup').".into());
        }
        let bak_path = db_path.with_extension("db.pre_restore.bak");
        if db_path.is_file() {
            let _ = self.create_wal_safe_backup(db_path, &bak_path)?;
        }
        let data_root = db_path.parent().unwrap_or_else(|| Path::new("."));
        let roots = LocalPathTokenRoots::from_data_root(data_root);

        let mut restored_lib = 0usize;
        if let Some(arr) = payload.get("library").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(item) = serde_json::from_value::<LibraryItemDto>(v.clone()) {
                    let _ = self.upsert_library_item(&item);
                    restored_lib += 1;
                }
            }
        }
        let mut restored_hist = 0usize;
        if let Some(arr) = payload.get("history").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(h) = serde_json::from_value::<HistoryEntryDto>(v.clone()) {
                    let _ = self.record_history(&h);
                    restored_hist += 1;
                }
            }
        }
        let mut restored_prog = 0usize;
        if let Some(arr) = payload.get("chapterProgress").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(p) = serde_json::from_value::<ChapterProgressDto>(v.clone()) {
                    let _ = self.upsert_chapter_progress(&p);
                    restored_prog += 1;
                }
            }
        }
        let mut restored_trackers = 0usize;
        if let Some(arr) = payload.get("workTrackers").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(t) = serde_json::from_value::<WorkTrackerDto>(v.clone()) {
                    let _ = self.upsert_work_tracker(&t);
                    restored_trackers += 1;
                }
            }
        }
        let mut restored_repos = 0usize;
        if let Some(arr) = payload.get("repos").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(r) = serde_json::from_value::<ExtensionRepoMeta>(v.clone()) {
                    if let Some(clean_url) = nox_core_domain::sanitize_repo_url(&r.url) {
                        if self
                            .upsert_repo_full(
                                &clean_url,
                                &r.name,
                                &r.format,
                                &r.signing_key,
                                &r.media_type,
                                r.extension_count.max(0) as usize,
                            )
                            .is_ok()
                        {
                            restored_repos += 1;
                        }
                    }
                }
            }
        }
        let mut restored_ext_repos = 0usize;
        if let Some(arr) = payload.get("externalRepos").and_then(|v| v.as_array()) {
            for v in arr {
                if let Ok(mut r) = serde_json::from_value::<ExternalRepoDto>(v.clone()) {
                    if let Some(clean_url) = nox_core_domain::sanitize_repo_url(&r.url) {
                        r.url = clean_url;
                        if self.upsert_external_repo(&r).is_ok() {
                            restored_ext_repos += 1;
                        }
                    }
                }
            }
        }
        let mut restored_extensions_queued = 0usize;
        if let Some(arr) = payload.get("installedExtensions").and_then(|v| v.as_array()) {
            let local_real_jars: HashSet<String> = self
                .list_extensions()?
                .into_iter()
                .filter(|e| !e.jar_path.trim().is_empty() && Path::new(&e.jar_path).is_file())
                .map(|e| e.pkg_name)
                .collect();
            let mut queue: Vec<serde_json::Value> = self
                .get_setting("extensions.reinstall_queue")?
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or_default();
            let mut seen_pkgs: HashSet<String> = queue
                .iter()
                .filter_map(|e| {
                    e.get("pkgName")
                        .or_else(|| e.get("pkg_name"))
                        .and_then(|x| x.as_str())
                        .map(|s| s.to_string())
                })
                .collect();
            let mut queue_changed = false;
            for v in arr {
                let Some(pkg) = v
                    .get("pkgName")
                    .or_else(|| v.get("pkg_name"))
                    .and_then(|x| x.as_str())
                    .filter(|s| !s.trim().is_empty())
                else {
                    continue;
                };
                // Never clobber real locally-installed extension JARs.
                if local_real_jars.contains(pkg) {
                    continue;
                }
                let mut entry = v.clone();
                if let Some(obj) = entry.as_object_mut() {
                    obj.insert("jarPath".into(), serde_json::json!(""));
                    obj.insert("iconPath".into(), serde_json::json!(""));
                    obj.insert("status".into(), serde_json::json!("synced_pending"));
                    if let Some(ru) = obj.get("repoUrl").and_then(|x| x.as_str()).map(|s| s.to_string()) {
                        obj.insert(
                            "repoUrl".into(),
                            serde_json::json!(nox_core_domain::sanitize_repo_url(&ru).unwrap_or_default()),
                        );
                    }
                }
                if seen_pkgs.insert(pkg.to_string()) {
                    queue.push(entry);
                    restored_extensions_queued += 1;
                    queue_changed = true;
                } else if let Some(slot) = queue.iter_mut().find(|e| {
                    e.get("pkgName")
                        .or_else(|| e.get("pkg_name"))
                        .and_then(|x| x.as_str())
                        == Some(pkg)
                }) {
                    if *slot != entry {
                        *slot = entry;
                        restored_extensions_queued += 1;
                        queue_changed = true;
                    }
                }
            }
            if queue_changed {
                if let Ok(js) = serde_json::to_string(&queue) {
                    let _ = self.set_setting("extensions.reinstall_queue", &js);
                }
            }
        }
        let mut restored_external_plugins_queued = 0usize;
        if let Some(arr) = payload.get("installedExternalPlugins").and_then(|v| v.as_array()) {
            let local_real_ext: HashSet<String> = self
                .list_installed_external_plugins()?
                .into_iter()
                .filter(|p| {
                    p.format.eq_ignore_ascii_case("stremio")
                        || (!p.local_path.trim().is_empty() && Path::new(&p.local_path).is_file())
                })
                .map(|p| p.id)
                .collect();
            let mut ext_queue: Vec<serde_json::Value> = self
                .get_setting("extensions.reinstall_external_queue")?
                .and_then(|s| serde_json::from_str(&s).ok())
                .unwrap_or_default();
            let mut seen_ids: HashSet<String> = ext_queue
                .iter()
                .filter_map(|e| e.get("id").and_then(|x| x.as_str()).map(|s| s.to_string()))
                .collect();
            let mut ext_queue_changed = false;
            for v in arr {
                let Some(id) = v.get("id").and_then(|x| x.as_str()).filter(|s| !s.trim().is_empty()) else {
                    continue;
                };
                if local_real_ext.contains(id) {
                    continue;
                }
                let mut entry = v.clone();
                if let Some(obj) = entry.as_object_mut() {
                    obj.insert("localPath".into(), serde_json::json!(""));
                    obj.insert("status".into(), serde_json::json!("synced_pending"));
                    if let Some(su) = obj.get("sourceUrl").and_then(|x| x.as_str()).map(|s| s.to_string()) {
                        obj.insert(
                            "sourceUrl".into(),
                            serde_json::json!(nox_core_domain::sanitize_repo_url(&su).unwrap_or_default()),
                        );
                    }
                    if !obj.contains_key("sourceIdStr") {
                        if let Some(sid) = obj.get("sourceId").and_then(|x| x.as_i64()) {
                            obj.insert("sourceIdStr".into(), serde_json::json!(sid.to_string()));
                        }
                    }
                }
                if seen_ids.insert(id.to_string()) {
                    ext_queue.push(entry);
                    restored_external_plugins_queued += 1;
                    ext_queue_changed = true;
                } else if let Some(slot) = ext_queue.iter_mut().find(|e| e.get("id").and_then(|x| x.as_str()) == Some(id)) {
                    if *slot != entry {
                        *slot = entry;
                        restored_external_plugins_queued += 1;
                        ext_queue_changed = true;
                    }
                }
            }
            if ext_queue_changed {
                if let Ok(js) = serde_json::to_string(&ext_queue) {
                    let _ = self.set_setting("extensions.reinstall_external_queue", &js);
                }
            }
        }
        let mut restored_tracker_accounts = 0usize;
        if let Some(arr) = payload.get("trackerAccounts").and_then(|v| v.as_array()) {
            let existing_conn: HashMap<String, bool> = self
                .list_tracker_accounts()?
                .into_iter()
                .map(|a| (a.service_id, a.connected))
                .collect();
            for v in arr {
                if let Ok(a) = serde_json::from_value::<TrackerAccountDto>(v.clone()) {
                    // Credentials/OAuth tokens are never stored in backups; keep local connection state only.
                    let connected = existing_conn.get(&a.service_id).copied().unwrap_or(false);
                    if self
                        .upsert_tracker_account(&a.service_id, &a.service_name, &a.username, connected)
                        .is_ok()
                    {
                        restored_tracker_accounts += 1;
                    }
                }
            }
        }
        let mut restored_settings = 0usize;
        let mut skipped_foreign_paths = 0usize;
        if let Some(obj) = payload.get("settings").and_then(|v| v.as_object()) {
            for (k, v) in obj {
                if Self::is_secret_setting_key(k)
                    || k.starts_with("sync.last_outbound_")
                    || k.starts_with("schicksal.")
                {
                    continue;
                }
                if let Some(s) = v.as_str() {
                    let Some(resolved) = roots.resolve_value(k, s) else {
                        skipped_foreign_paths += 1;
                        continue;
                    };
                    let _ = self.set_setting(k, &resolved);
                    restored_settings += 1;
                }
            }
        }
        Ok(serde_json::json!({
            "restoredLibrary": restored_lib,
            "restoredHistory": restored_hist,
            "restoredProgress": restored_prog,
            "restoredTrackers": restored_trackers,
            "restoredRepos": restored_repos,
            "restoredExternalRepos": restored_ext_repos,
            "restoredExtensionsQueued": restored_extensions_queued,
            "restoredExternalPluginsQueued": restored_external_plugins_queued,
            "restoredTrackerAccounts": restored_tracker_accounts,
            "restoredSettings": restored_settings,
            "skippedForeignPaths": skipped_foreign_paths,
            "backupCopy": bak_path.to_string_lossy(),
        }))
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrackerAccountDto {
    pub service_id: String,
    pub service_name: String,
    pub username: String,
    pub connected: bool,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WorkTrackerDto {
    pub id: String,
    pub work_key: String,
    pub service_id: String,
    pub remote_title: String,
    pub remote_id: String,
    pub status: String,
    pub progress: i64,
    pub total_units: i64,
    pub score: f64,
    pub started_at: String,
    pub finished_at: String,
    pub updated_at: String,
}

#[derive(Debug, Clone)]
pub struct LibraryItemDto {
    pub stable_id: String,
    pub content_type: String,
    pub source_id: i64,
    pub url: String,
    pub title: String,
    pub author: Option<String>,
    pub cover_url: Option<String>,
    pub original_cover_url: Option<String>,
    pub category: String,
    pub favorite: bool,
    pub chapters_read: i64,
    pub chapters_total: i64,
    pub updated_at: String,
}

fn default_library_category() -> String {
    "Default".to_string()
}

fn default_library_favorite() -> bool {
    true
}

#[derive(Deserialize)]
#[serde(untagged)]
enum I64OrString {
    Int(i64),
    Uint(u64),
    Str(String),
}

fn parse_source_id_str(raw: &str) -> Result<i64, String> {
    let trimmed = raw.trim();
    if trimmed.eq_ignore_ascii_case("local") || trimmed.eq_ignore_ascii_case("offline") || trimmed.is_empty() {
        Ok(0)
    } else if let Some(slug) = trimmed.strip_prefix("novel:") {
        if slug.trim().is_empty() {
            Ok(0)
        } else {
            Ok(crate::repo::compute_novel_source_id(slug.trim(), ""))
        }
    } else if let Some(rest) = trimmed.strip_prefix("stremio:") {
        Ok(nox_core_external::compute_external_source_id(
            nox_core_external::ExternalRepoFormat::Stremio,
            rest,
        ))
    } else if let Some(rest) = trimmed
        .strip_prefix("cs3:")
        .or_else(|| trimmed.strip_prefix("cloudstream:"))
    {
        Ok(nox_core_external::compute_external_source_id(
            nox_core_external::ExternalRepoFormat::Cloudstream,
            rest,
        ))
    } else if let Some(rest) = trimmed.strip_prefix("nuvio:") {
        Ok(nox_core_external::compute_external_source_id(
            nox_core_external::ExternalRepoFormat::NuvioJs,
            rest,
        ))
    } else {
        trimmed.parse::<i64>().map_err(|_| format!("sourceId inválido: '{raw}'"))
    }
}

impl I64OrString {
    fn into_i64(self) -> Result<i64, String> {
        match self {
            I64OrString::Int(v) => Ok(v),
            I64OrString::Uint(v) => i64::try_from(v).map_err(|_| format!("sourceId fora do intervalo i64: {v}")),
            I64OrString::Str(s) => parse_source_id_str(&s),
        }
    }
}

impl Serialize for LibraryItemDto {
    fn serialize<S>(&self, serializer: S) -> Result<S::Ok, S::Error>
    where
        S: serde::Serializer,
    {
        use serde::ser::SerializeStruct;
        let mut st = serializer.serialize_struct("LibraryItemDto", 14)?;
        st.serialize_field("stableId", &self.stable_id)?;
        st.serialize_field("contentType", &self.content_type)?;
        st.serialize_field("sourceId", &self.source_id)?;
        st.serialize_field("sourceIdStr", &self.source_id.to_string())?;
        st.serialize_field("url", &self.url)?;
        st.serialize_field("title", &self.title)?;
        st.serialize_field("author", &self.author)?;
        st.serialize_field("coverUrl", &self.cover_url)?;
        st.serialize_field("originalCoverUrl", &self.original_cover_url)?;
        st.serialize_field("category", &self.category)?;
        st.serialize_field("favorite", &self.favorite)?;
        st.serialize_field("chaptersRead", &self.chapters_read)?;
        st.serialize_field("chaptersTotal", &self.chapters_total)?;
        st.serialize_field("updatedAt", &self.updated_at)?;
        st.end()
    }
}

impl<'de> Deserialize<'de> for LibraryItemDto {
    fn deserialize<D>(deserializer: D) -> Result<Self, D::Error>
    where
        D: serde::Deserializer<'de>,
    {
        #[derive(Deserialize)]
        #[serde(rename_all = "camelCase")]
        struct LibraryItemDtoWire {
            stable_id: String,
            content_type: String,
            #[serde(default)]
            source_id: Option<I64OrString>,
            #[serde(default)]
            source_id_str: Option<String>,
            url: String,
            title: String,
            #[serde(default)]
            author: Option<String>,
            #[serde(default)]
            cover_url: Option<String>,
            #[serde(default)]
            original_cover_url: Option<String>,
            #[serde(default = "default_library_category")]
            category: String,
            #[serde(default = "default_library_favorite")]
            favorite: bool,
            #[serde(default)]
            chapters_read: i64,
            #[serde(default)]
            chapters_total: i64,
            #[serde(default)]
            updated_at: String,
        }
        let wire = LibraryItemDtoWire::deserialize(deserializer)?;
        let source_id = if let Some(s) = wire.source_id_str.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            parse_source_id_str(s).map_err(serde::de::Error::custom)?
        } else if let Some(raw) = wire.source_id {
            raw.into_i64().map_err(serde::de::Error::custom)?
        } else {
            return Err(serde::de::Error::missing_field("sourceId"));
        };
        Ok(LibraryItemDto {
            stable_id: wire.stable_id,
            content_type: wire.content_type,
            source_id,
            url: wire.url,
            title: wire.title,
            author: wire.author,
            cover_url: wire.cover_url,
            original_cover_url: wire.original_cover_url,
            category: wire.category,
            favorite: wire.favorite,
            chapters_read: wire.chapters_read,
            chapters_total: wire.chapters_total,
            updated_at: wire.updated_at,
        })
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DuplicateGroupDto {
    pub content_type: String,
    pub normalized_title: String,
    pub items: Vec<LibraryItemDto>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExternalRepoDto {
    pub id: String,
    pub name: String,
    pub format: String,
    pub url: String,
    pub enabled: bool,
    pub item_count: i64,
    pub added_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExternalRepoPluginDto {
    pub id: String,
    pub repo_id: String,
    pub format: String,
    pub internal_name: String,
    pub name: String,
    pub version: String,
    pub url: String,
    pub icon_url: String,
    pub description: String,
    pub language: String,
    pub tv_types: Vec<String>,
    pub authors: Vec<String>,
    pub file_hash: String,
    pub file_size: u64,
    pub status: i64,
    pub is_nsfw: bool,
    pub source_id: i64,
    #[serde(default)]
    pub source_id_str: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadQueueRowDto {
    pub id: String,
    pub media_type: String,
    pub pkg_name: String,
    pub source_id: String,
    pub source_name: String,
    pub work_title: String,
    pub item_name: String,
    pub item_url: String,
    pub direct_url: String,
    pub headers_json: String,
    pub subtitle_urls_json: String,
    pub preferred_quality: String,
    pub save_as_cbz: Option<bool>,
    pub status: String,
    pub progress_pct: Option<f32>,
    pub bytes_done: u64,
    pub total_bytes: Option<u64>,
    pub units_done: usize,
    pub total_units: Option<usize>,
    pub saved_path: Option<String>,
    pub error: Option<String>,
    pub updated_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct InstalledExternalPluginDto {
    pub id: String,
    pub repo_id: String,
    pub format: String,
    pub internal_name: String,
    pub name: String,
    pub version: String,
    pub source_url: String,
    pub local_path: String,
    pub plugin_class: String,
    pub provider_names: Vec<String>,
    pub sha256: String,
    pub language: String,
    pub icon_url: String,
    pub description: String,
    pub enabled: bool,
    pub source_id: i64,
    #[serde(default)]
    pub source_id_str: String,
    pub installed_at: String,
    #[serde(default = "default_true_bool")]
    pub has_main_page: bool,
    #[serde(default = "default_true_bool")]
    pub supports_search: bool,
    #[serde(default)]
    pub is_resolver_only: bool,
    #[serde(default)]
    pub supported_types: Vec<String>,
    #[serde(default)]
    pub main_pages: Vec<serde_json::Value>,
}

fn default_true_bool() -> bool {
    true
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExtensionRepoMeta {
    pub url: String,
    pub name: String,
    pub format: String,
    pub signing_key: String,
    pub media_type: String,
    pub extension_count: i64,
    pub added_at: String,
    #[serde(default = "default_true_bool")]
    pub enabled: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryEntryDto {
    pub content_type: String,
    pub manga_title: String,
    pub manga_url: String,
    pub chapter_name: String,
    pub chapter_url: String,
    pub source_pkg: String,
    pub source_id: String,
    pub cover_url: Option<String>,
    pub page_index: i64,
    #[serde(default)]
    pub position_sec: f64,
    #[serde(default)]
    pub duration_sec: f64,
    pub read_at: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChapterProgressDto {
    pub content_type: String,
    pub source_pkg: String,
    pub manga_url: String,
    pub chapter_url: String,
    pub chapter_name: String,
    pub page_index: i64,
    pub position_sec: f64,
    pub duration_sec: f64,
    pub completed: bool,
    pub read_at: String,
}

impl AppDb {
    pub fn upsert_tg_cloud_item(&self, item: &CloudItemDto) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO telegram_cloud_items
             (id, media_type, work_title, item_name, variant, file_name, file_ext, size_bytes, sha256, chat_id, topic_id, message_id, file_id, remote_file_id, created_at)
             VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15)
             ON CONFLICT(id) DO UPDATE SET
               file_name=excluded.file_name, file_ext=excluded.file_ext, size_bytes=excluded.size_bytes,
               sha256=excluded.sha256, chat_id=excluded.chat_id, topic_id=excluded.topic_id,
               message_id=excluded.message_id, file_id=excluded.file_id, remote_file_id=excluded.remote_file_id,
               created_at=excluded.created_at",
            params![
                item.id, item.media_type, item.work_title, item.item_name, item.variant,
                item.file_name, item.file_ext, item.size_bytes as i64, item.sha256,
                item.chat_id, item.topic_id, item.message_id, item.file_id,
                item.remote_file_id, item.created_at
            ],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_tg_cloud_items(&self, media_type: Option<&str>) -> Result<Vec<CloudItemDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut out = Vec::new();
        let row_map = |r: &rusqlite::Row<'_>| -> rusqlite::Result<CloudItemDto> {
            Ok(CloudItemDto {
                id: r.get(0)?,
                media_type: r.get(1)?,
                work_title: r.get(2)?,
                item_name: r.get(3)?,
                variant: r.get(4)?,
                file_name: r.get(5)?,
                file_ext: r.get(6)?,
                size_bytes: r.get::<_, i64>(7)?.max(0) as u64,
                sha256: r.get(8)?,
                chat_id: r.get(9)?,
                topic_id: r.get(10)?,
                message_id: r.get(11)?,
                file_id: r.get(12)?,
                remote_file_id: r.get(13)?,
                created_at: r.get(14)?,
            })
        };
        if let Some(mt) = media_type.filter(|s| !s.trim().is_empty() && !s.eq_ignore_ascii_case("ALL")) {
            let mut stmt = conn
                .prepare("SELECT id,media_type,work_title,item_name,variant,file_name,file_ext,size_bytes,sha256,chat_id,topic_id,message_id,file_id,remote_file_id,created_at FROM telegram_cloud_items WHERE upper(media_type)=upper(?1) ORDER BY created_at DESC")
                .map_err(|e| e.to_string())?;
            let rows = stmt.query_map(params![mt], row_map).map_err(|e| e.to_string())?;
            for row in rows { out.push(row.map_err(|e| e.to_string())?); }
        } else {
            let mut stmt = conn
                .prepare("SELECT id,media_type,work_title,item_name,variant,file_name,file_ext,size_bytes,sha256,chat_id,topic_id,message_id,file_id,remote_file_id,created_at FROM telegram_cloud_items ORDER BY created_at DESC")
                .map_err(|e| e.to_string())?;
            let rows = stmt.query_map([], row_map).map_err(|e| e.to_string())?;
            for row in rows { out.push(row.map_err(|e| e.to_string())?); }
        }
        Ok(out)
    }

    pub fn has_tg_cloud_duplicate(&self, media_type: &str, work_title: &str, item_name: &str, variant: &str, sha256: &str) -> bool {
        let Ok(conn) = self.conn.lock() else { return false; };
        let count: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM telegram_cloud_items WHERE upper(media_type)=upper(?1) AND lower(work_title)=lower(?2) AND lower(item_name)=lower(?3) AND upper(variant)=upper(?4) AND (?5='' OR lower(sha256)=lower(?5))",
                params![media_type, work_title, item_name, variant, sha256],
                |r| r.get(0),
            )
            .unwrap_or(0);
        count > 0
    }

    pub fn delete_tg_cloud_item(&self, id: &str) -> Result<Option<CloudItemDto>, String> {
        let items = self.list_tg_cloud_items(None)?;
        let found = items.into_iter().find(|i| i.id == id);
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute("DELETE FROM telegram_cloud_items WHERE id=?1", params![id])
            .map_err(|e| e.to_string())?;
        Ok(found)
    }

    pub fn upsert_tg_cloud_job(&self, job: &CloudQueueJobDto) -> Result<(), String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        conn.execute(
            "INSERT INTO telegram_cloud_queue
             (id, direction, media_type, work_title, item_name, variant, local_path, chat_id, topic_id, status, progress_bytes, total_bytes, sha256, retry_count, error_msg, updated_at)
             VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16)
             ON CONFLICT(id) DO UPDATE SET
               status=excluded.status, progress_bytes=excluded.progress_bytes, total_bytes=excluded.total_bytes,
               chat_id=excluded.chat_id, topic_id=excluded.topic_id, sha256=excluded.sha256,
               retry_count=excluded.retry_count, error_msg=excluded.error_msg, updated_at=excluded.updated_at",
            params![
                job.id, job.direction, job.media_type, job.work_title, job.item_name, job.variant,
                job.local_path, job.chat_id, job.topic_id, job.status, job.progress_bytes as i64,
                job.total_bytes as i64, job.sha256, job.retry_count, job.error_msg, job.updated_at
            ],
        )
        .map_err(|e| e.to_string())?;
        Ok(())
    }

    pub fn list_tg_cloud_queue(&self) -> Result<Vec<CloudQueueJobDto>, String> {
        let conn = self.conn.lock().map_err(|_| "DB lock poisoned")?;
        let mut stmt = conn
            .prepare("SELECT id,direction,media_type,work_title,item_name,variant,local_path,chat_id,topic_id,status,progress_bytes,total_bytes,sha256,retry_count,error_msg,updated_at FROM telegram_cloud_queue ORDER BY updated_at DESC LIMIT 200")
            .map_err(|e| e.to_string())?;
        let rows = stmt
            .query_map([], |r| {
                Ok(CloudQueueJobDto {
                    id: r.get(0)?,
                    direction: r.get(1)?,
                    media_type: r.get(2)?,
                    work_title: r.get(3)?,
                    item_name: r.get(4)?,
                    variant: r.get(5)?,
                    local_path: r.get(6)?,
                    chat_id: r.get(7)?,
                    topic_id: r.get(8)?,
                    status: r.get(9)?,
                    progress_bytes: r.get::<_, i64>(10)?.max(0) as u64,
                    total_bytes: r.get::<_, i64>(11)?.max(0) as u64,
                    sha256: r.get(12)?,
                    retry_count: r.get(13)?,
                    error_msg: r.get(14)?,
                    updated_at: r.get(15)?,
                })
            })
            .map_err(|e| e.to_string())?;
        let mut out = Vec::new();
        for row in rows { out.push(row.map_err(|e| e.to_string())?); }
        Ok(out)
    }

    pub fn mark_interrupted_tg_jobs_queued(&self) -> usize {
        let Ok(conn) = self.conn.lock() else { return 0; };
        conn.execute(
            "UPDATE telegram_cloud_queue SET status='QUEUED', error_msg='Interrompido ao reiniciar; pronto para retomar.' WHERE status IN ('UPLOADING','RESTORING')",
            [],
        )
        .unwrap_or(0)
    }

    pub fn export_android_cloud_index_json(&self) -> Result<String, String> {
        let items = self.list_tg_cloud_items(None)?;
        let mut grouped: std::collections::BTreeMap<(String, String), crate::telegram_cloud::AndroidCloudManga> = std::collections::BTreeMap::new();
        for it in items {
            let key = (it.media_type.clone(), it.work_title.to_lowercase());
            let entry = grouped.entry(key).or_insert_with(|| crate::telegram_cloud::AndroidCloudManga {
                title: it.work_title.clone(),
                description: String::new(),
                cover_url: String::new(),
                chapters: Vec::new(),
                is_novel: it.media_type.eq_ignore_ascii_case("NOVEL"),
                media_type: it.media_type.clone(),
            });
            entry.chapters.push(crate::telegram_cloud::AndroidCloudChapter {
                name: it.item_name,
                message_id: it.message_id,
                file_id: it.file_id,
                remote_file_id: it.remote_file_id,
                date: chrono::DateTime::parse_from_rfc3339(&it.created_at)
                    .map(|d| d.timestamp_millis())
                    .unwrap_or(0),
                chat_id: it.chat_id,
                file_name: it.file_name,
                file_ext: it.file_ext,
                file_size_bytes: it.size_bytes,
                sha256: it.sha256,
                is_translated: it.variant.eq_ignore_ascii_case("TRANSLATED"),
                topic_id: it.topic_id,
            });
        }
        let vec: Vec<_> = grouped.into_values().collect();
        serde_json::to_string_pretty(&vec).map_err(|e| e.to_string())
    }

    pub fn verify_tg_cloud_local_file_hash(&self, path: &Path) -> Result<(String, u64), String> {
        compute_file_sha256_streaming(path)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use tempfile::TempDir;

    #[test]
    fn prevents_infinite_update_on_aniyomi_encoded_version_code() {
        // AnimesFHD v16.7: anime.pb has 1600007, manifest has 7
        assert!(!is_extension_update_available(7, "16.7", 1600007, "16.7"));
        assert!(!is_extension_update_available(7, "", 1600007, "16.7"));
        assert!(!is_extension_update_available(1600007, "16.7", 1600007, "16.7"));
        // RedeToons v16.8: anime.pb has 1600008, manifest has 8
        assert!(!is_extension_update_available(8, "16.8", 1600008, "16.8"));
        // Same lib major bump MUST trigger update
        assert!(is_extension_update_available(1600007, "16.7", 1600008, "16.8"));
        assert!(is_extension_update_available(7, "16.7", 1600008, "16.8"));
        assert!(is_extension_update_available(10, "1.6.1", 11, "1.6.2"));
        assert!(is_extension_update_available(1500010, "15.10", 1600001, "16.1"));
        // Downgrade never triggers update
        assert!(!is_extension_update_available(1600008, "16.8", 1600007, "16.7"));
    }

    #[test]
    fn migrate_library_work_preserves_progress_history_categories_and_trackers() {
        let tmp = TempDir::new().unwrap();
        let db = AppDb::open(&tmp.path().join("nox_mig.db")).unwrap();
        let old_item = LibraryItemDto {
            stable_id: "manga:100:/solo".into(),
            content_type: "manga".into(),
            source_id: 100,
            url: "/solo".into(),
            title: "Solo Leveling!".into(),
            author: Some("Chugong".into()),
            cover_url: Some("https://old/cover.jpg".into()),
            original_cover_url: Some("https://old/cover.jpg".into()),
            category: "Lendo".into(),
            favorite: true,
            chapters_read: 42,
            chapters_total: 100,
            updated_at: "2026-12-25T00:00:00Z".into(),
        };
        db.upsert_library_item(&old_item).unwrap();
        db.upsert_library_item(&LibraryItemDto {
            stable_id: "manga:200:/solo-dup".into(),
            content_type: "manga".into(),
            source_id: 200,
            url: "/solo-dup".into(),
            title: "solo leveling".into(),
            author: None,
            cover_url: None,
            original_cover_url: None,
            category: "Default".into(),
            favorite: true,
            chapters_read: 0,
            chapters_total: 50,
            updated_at: "2026-12-25T00:00:00Z".into(),
        }).unwrap();
        let dups = db.find_library_duplicates(Some("manga")).unwrap();
        assert_eq!(dups.len(), 1);
        assert_eq!(dups[0].normalized_title, "solo leveling");
        assert_eq!(dups[0].items.len(), 2);

        db.upsert_chapter_progress(&ChapterProgressDto {
            content_type: "manga".into(),
            source_pkg: "pkg.old".into(),
            manga_url: "/solo".into(),
            chapter_url: "/c42".into(),
            chapter_name: "Cap 42".into(),
            page_index: 9,
            position_sec: 0.0,
            duration_sec: 0.0,
            completed: true,
            read_at: "2026-12-25T01:00:00Z".into(),
        }).unwrap();
        db.record_history(&HistoryEntryDto {
            content_type: "manga".into(),
            manga_title: "Solo Leveling!".into(),
            manga_url: "/solo".into(),
            chapter_name: "Cap 42".into(),
            chapter_url: "/c42".into(),
            source_pkg: "pkg.old".into(),
            source_id: "100".into(),
            cover_url: Some("https://old/cover.jpg".into()),
            page_index: 9,
            position_sec: 0.0,
            duration_sec: 0.0,
            read_at: "2026-12-25T01:00:00Z".into(),
        }).unwrap();
        {
            let conn = db.conn.lock().unwrap();
            conn.execute(
                "INSERT INTO work_trackers (id, work_key, service_id, remote_title, remote_id, status, progress, total_units, score, started_at, finished_at, updated_at)
                 VALUES ('t1', 'manga:100:/solo', 'anilist', 'Solo Leveling', '105398', 'reading', 42, 200, 9.0, '', '', '2026-12-25T00:00:00Z')",
                [],
            ).unwrap();
        }
        let target = LibraryItemDto {
            stable_id: "manga:300:/new-solo".into(),
            content_type: "manga".into(),
            source_id: 300,
            url: "/new-solo".into(),
            title: "Solo Leveling".into(),
            author: Some("Chugong".into()),
            cover_url: Some("https://new/cover.jpg".into()),
            original_cover_url: Some("https://new/cover.jpg".into()),
            category: "Default".into(),
            favorite: true,
            chapters_read: 0,
            chapters_total: 200,
            updated_at: "2026-12-25T02:00:00Z".into(),
        };
        let res = db.migrate_library_work(
            "manga:100:/solo", "pkg.old", "/solo", &target, "pkg.new",
            true, true, true, true, false,
        ).unwrap();
        assert_eq!(res["ok"], true);
        assert_eq!(res["progressMigrated"], 1);
        assert_eq!(res["historyMigrated"], 1);
        assert_eq!(res["trackersMigrated"], 1);
        assert_eq!(res["categoryPreserved"], "Lendo");

        let lib = db.list_library_items(Some("manga")).unwrap();
        assert!(!lib.iter().any(|x| x.stable_id == "manga:100:/solo"));
        let mig = lib.iter().find(|x| x.stable_id == "manga:300:/new-solo").unwrap();
        assert_eq!(mig.category, "Lendo");
        assert_eq!(mig.chapters_read, 42);
        let prog = db.get_chapter_progress("manga", "pkg.new", "/new-solo", "/c42").unwrap().unwrap();
        assert_eq!(prog.page_index, 9);
        let hist = db.list_history(Some("manga")).unwrap();
        assert_eq!(hist[0].source_pkg, "pkg.new");
        assert_eq!(hist[0].manga_url, "/new-solo");
    }

    #[test]
    fn history_migration_isolates_dedups_and_offloads_base64_covers() {
        let tmp = TempDir::new().unwrap();
        let db_path = tmp.path().join("nox_desktop.db");
        let db = AppDb::open(&db_path).unwrap();
        let cache = crate::cache::GlobalCacheManager::new(tmp.path());

        let fake_png_uri = "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=";
        {
            let conn = db.conn.lock().unwrap();
            // Row 12: Bleach Ep 366 (valid, misclassified as manga + inline base64 cover)
            conn.execute(
                "INSERT INTO reading_history (content_type, manga_title, manga_url, chapter_name, chapter_url, source_pkg, source_id, cover_url, page_index, read_at)
                 VALUES ('manga','Bleach','3628911','Episódio 366','463','eu.kanade.tachiyomi.animeextension.pt.animesfhd','6048',?1,0,'2026-12-24T01:00:00Z')",
                params![fake_png_uri],
            ).unwrap();
            // Row 13: Ghost duplicate of Bleach Ep 366
            conn.execute(
                "INSERT INTO reading_history (content_type, manga_title, manga_url, chapter_name, chapter_url, source_pkg, source_id, cover_url, page_index, read_at)
                 VALUES ('anime','','','Episódio 366','463','eu.kanade.tachiyomi.animeextension.pt.animesfhd','6048','',0,'2026-12-24T01:01:00Z')",
                [],
            ).unwrap();
            // Row 14: Bleach Ep 1 (valid newer episode -> should win dedup in reading_history, Ep 366 stays in chapter_progress!)
            conn.execute(
                "INSERT INTO reading_history (content_type, manga_title, manga_url, chapter_name, chapter_url, source_pkg, source_id, cover_url, page_index, read_at)
                 VALUES ('anime','Bleach','3628911','Episódio 1','98','eu.kanade.tachiyomi.animeextension.pt.animesfhd','6048','',0,'2026-12-24T02:00:00Z')",
                [],
            ).unwrap();
            // Manga row
            conn.execute(
                "INSERT INTO reading_history (content_type, manga_title, manga_url, chapter_name, chapter_url, source_pkg, source_id, cover_url, page_index, read_at)
                 VALUES ('manga','One Piece','/one-piece','Cap 1202','/ch-1202','eu.kanade.tachiyomi.extension.pt.animy','4704',?1,5,'2026-12-24T03:00:00Z')",
                params![fake_png_uri],
            ).unwrap();
        }

        let summary = db.repair_legacy_history_once(&db_path, &cache).unwrap();
        assert_eq!(summary["keptRows"], 2);
        // Row 13 was recovered from sibling Row 12 (Bleach Ep 366) then BOTH deduped behind newer Row 14 (Bleach Ep 1)!
        assert_eq!(summary["dedupedRemoved"], 2);
        assert_eq!(summary["repairedRows"], 2);
        assert_eq!(summary["offloadedCovers"], 2);
        assert!(db_path.with_file_name("nox_desktop.db.pre_history_repair.bak").is_file());

        let manga = db.list_history(Some("manga")).unwrap();
        let anime = db.list_history(Some("anime")).unwrap();
        assert_eq!(manga.len(), 1);
        assert_eq!(manga[0].manga_title, "One Piece");
        assert!(manga[0].cover_url.as_deref().unwrap_or("").starts_with("noxcover://"));
        assert_eq!(anime.len(), 1);
        assert_eq!(anime[0].manga_title, "Bleach");
        assert_eq!(anime[0].chapter_name, "Episódio 1");
        assert!(anime[0].cover_url.as_deref().unwrap_or("").starts_with("noxcover://"));

        // Both episodes retained in chapter_progress!
        let eps = db.list_chapter_progress_for_work("anime", "eu.kanade.tachiyomi.animeextension.pt.animesfhd", "3628911").unwrap();
        assert_eq!(eps.len(), 2);

        // Empty-title / empty-URL rejected on new writes
        assert!(db.record_history(&HistoryEntryDto {
            content_type: "anime".into(),
            manga_title: "  ".into(),
            manga_url: "x".into(),
            chapter_name: "Ep".into(),
            chapter_url: "1".into(),
            source_pkg: "eu.kanade.tachiyomi.animeextension.pt.animesfhd".into(),
            source_id: "1".into(),
            cover_url: None,
            page_index: 0,
            position_sec: 0.0,
            duration_sec: 0.0,
            read_at: String::new(),
        }).is_err());
    }

    #[test]
    fn adendo11_debug_and_mismatched_signature_keep_official_repo_separate() {
        let official_sig = "aaaa1111bbbb2222";
        let debug_sig = "9999888877776666";
        let repo_url = "https://raw.githubusercontent.com/ProjectNox-org/manga-extensoes/repo/index.pb";

        let base = InstalledExtension {
            pkg_name: "eu.kanade.tachiyomi.extension.pt.portalyaoi".into(),
            name: "Portal Yaoi".into(),
            version_name: "1.6.71".into(),
            version_code: 71,
            apk_sha256: "deadbeef".into(),
            trust_origin: "local:eu.kanade.tachiyomi.extension.pt.portalyaoi".into(),
            jar_path: "/tmp/p.jar".into(),
            ext_class: "Generated".into(),
            repo_url: "local://manual".into(),
            icon_url: String::new(),
            icon_path: String::new(),
            media_type: "manga".into(),
            is_nsfw: true,
            bridge_sha256: String::new(),
            converter_version: 2,
            signature_sha256: debug_sig.into(),
            is_debuggable: true,
            install_origin: "manual_local".into(),
            sources: vec![],
            installed_at: "2026-12-26T00:00:00Z".into(),
        };
        assert!(!is_installed_compatible_with_repo(&base, repo_url, official_sig));

        let release_wrong_sig = InstalledExtension {
            is_debuggable: false,
            ..base.clone()
        };
        assert!(!is_installed_compatible_with_repo(&release_wrong_sig, repo_url, official_sig));

        let release_official_local = InstalledExtension {
            is_debuggable: false,
            signature_sha256: official_sig.into(),
            ..base
        };
        assert!(is_installed_compatible_with_repo(&release_official_local, repo_url, official_sig));
    }

    #[test]
    fn issue94_tomato_manga_and_anime_coexist_independently() {
        let tmp = tempfile::tempdir().unwrap();
        let db = AppDb::open(&tmp.path().join("nox_issue94.db")).unwrap();
        let shared_sid = "3298973071492789784";

        let tomato_manga = InstalledExtension {
            pkg_name: "eu.kanade.tachiyomi.extension.pt.tomato".into(),
            name: "Tomato".into(),
            version_name: "1.6.2".into(),
            version_code: 106002,
            apk_sha256: "deadbeef".into(),
            trust_origin: "raw.githubusercontent.com:eu.kanade.tachiyomi.extension.pt.tomato".into(),
            jar_path: "/tmp/tomato_manga.jar".into(),
            ext_class: "keiyoushi.source.Generated".into(),
            repo_url: "https://raw.githubusercontent.com/ProjectNox-org/manga-extensoes/repo/index.min.json".into(),
            sources: vec![RepoSource {
                id: shared_sid.into(),
                name: "Tomato".into(),
                lang: "pt-BR".into(),
                base_url: "https://prod-api.tomatoanimes.com".into(),
                supports_latest: None,
            }],
            installed_at: "2026-12-25T00:00:00Z".into(),
            icon_url: String::new(),
            icon_path: String::new(),
            media_type: "manga".into(),
            is_nsfw: true,
            bridge_sha256: "test".into(),
            converter_version: 2,
            signature_sha256: String::new(),
            is_debuggable: false,
            install_origin: "repo".into(),
        };
        let tomato_anime = InstalledExtension {
            pkg_name: "eu.kanade.tachiyomi.animeextension.pt.tomato".into(),
            name: "Tomato".into(),
            version_name: "16.19".into(),
            version_code: 19,
            apk_sha256: "cafebabe".into(),
            trust_origin: "raw.githubusercontent.com:eu.kanade.tachiyomi.animeextension.pt.tomato".into(),
            jar_path: "/tmp/tomato_anime.jar".into(),
            ext_class: ".ExtensionGenerated".into(),
            repo_url: "https://raw.githubusercontent.com/ProjectNox-org/anime-extensoes/repo/index.min.json".into(),
            sources: vec![RepoSource {
                id: shared_sid.into(),
                name: "Tomato".into(),
                lang: "pt-BR".into(),
                base_url: "https://prod-api.tomatoanimes.com".into(),
                supports_latest: None,
            }],
            installed_at: "2026-12-25T00:00:01Z".into(),
            icon_url: String::new(),
            icon_path: String::new(),
            media_type: "anime".into(),
            is_nsfw: false,
            bridge_sha256: "test".into(),
            converter_version: 2,
            signature_sha256: String::new(),
            is_debuggable: false,
            install_origin: "repo".into(),
        };

        // Scenario 1 (Manga -> Anime) & Scenario 2 (Anime -> Manga)
        db.upsert_extension(&tomato_manga).unwrap();
        db.upsert_extension(&tomato_anime).unwrap();
        assert_eq!(db.list_extensions_by_media(Some("manga")).unwrap().len(), 1);
        assert_eq!(db.list_extensions_by_media(Some("anime")).unwrap().len(), 1);
        assert_eq!(db.list_extensions().unwrap().len(), 2);

        // Scenario 6: Separate reading_history despite identical source_id
        db.record_history(&HistoryEntryDto {
            content_type: "manga".into(),
            manga_title: "Tomato Manga Work".into(),
            manga_url: "/m/1".into(),
            chapter_name: "Cap 1".into(),
            chapter_url: "/m/1/c1".into(),
            source_pkg: tomato_manga.pkg_name.clone(),
            source_id: shared_sid.into(),
            cover_url: None,
            page_index: 3,
            position_sec: 0.0,
            duration_sec: 0.0,
            read_at: "2026-12-25T01:00:00Z".into(),
        }).unwrap();
        db.record_history(&HistoryEntryDto {
            content_type: "anime".into(),
            manga_title: "Tomato Anime Work".into(),
            manga_url: "/a/1".into(),
            chapter_name: "Ep 1".into(),
            chapter_url: "/a/1/e1".into(),
            source_pkg: tomato_anime.pkg_name.clone(),
            source_id: shared_sid.into(),
            cover_url: None,
            page_index: 0,
            position_sec: 42.5,
            duration_sec: 1400.0,
            read_at: "2026-12-25T01:05:00Z".into(),
        }).unwrap();
        assert_eq!(db.list_history(Some("manga")).unwrap().len(), 1);
        assert_eq!(db.list_history(Some("anime")).unwrap().len(), 1);
        assert_eq!(db.list_history(Some("manga")).unwrap()[0].manga_title, "Tomato Manga Work");
        assert_eq!(db.list_history(Some("anime")).unwrap()[0].manga_title, "Tomato Anime Work");

        // Scenario 4: Independent update of Manga does not affect Anime
        let mut manga_v2 = tomato_manga.clone();
        manga_v2.version_name = "1.6.3".into();
        manga_v2.version_code = 106003;
        db.upsert_extension(&manga_v2).unwrap();
        assert_eq!(db.get_extension(&tomato_manga.pkg_name).unwrap().version_name, "1.6.3");
        assert_eq!(db.get_extension(&tomato_anime.pkg_name).unwrap().version_name, "16.19");

        // Scenario 5: Independent uninstall of Anime leaves Manga intact
        db.remove_extension(&tomato_anime.pkg_name).unwrap();
        assert!(db.get_extension(&tomato_anime.pkg_name).is_err());
        assert_eq!(db.get_extension(&tomato_manga.pkg_name).unwrap().media_type, "manga");
        assert_eq!(db.list_history(Some("manga")).unwrap().len(), 1);
    }

    #[test]
    fn adendo02_batch_uninstall_preserves_user_data_and_repos() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db = AppDb::open(&tmp.path().join("adendo02.db")).unwrap();

        // Seed repo, external CS3 repo, library item, history, settings
        db.upsert_repo_full(
            "https://example.invalid/repo/index.min.json",
            "Repo QA",
            "keiyoushi",
            "",
            "anime",
            2,
        )
        .unwrap();
        db.upsert_external_repo(&ExternalRepoDto {
            id: "cs3:repo1".into(),
            name: "CS3 Repo".into(),
            format: "CloudStream".into(),
            url: "https://example.invalid/cs3.json".into(),
            enabled: true,
            item_count: 5,
            added_at: "2026-12-29T00:00:00Z".into(),
        })
        .unwrap();
        db.upsert_library_item(&LibraryItemDto {
            stable_id: "anime:1:/bleach".into(),
            content_type: "anime".into(),
            source_id: 1,
            url: "/bleach".into(),
            title: "Bleach".into(),
            author: Some("Tite Kubo".into()),
            cover_url: None,
            original_cover_url: None,
            category: "Default".into(),
            favorite: true,
            chapters_read: 5,
            chapters_total: 366,
            updated_at: "2026-12-29T00:00:00Z".into(),
        })
        .unwrap();
        db.record_history(&HistoryEntryDto {
            content_type: "anime".into(),
            manga_title: "Bleach".into(),
            manga_url: "/bleach".into(),
            chapter_name: "Episódio 05".into(),
            chapter_url: "/bleach/ep-5".into(),
            source_pkg: "eu.kanade.tachiyomi.animeextension.pt.a1".into(),
            source_id: "1".into(),
            cover_url: None,
            page_index: 0,
            position_sec: 300.0,
            duration_sec: 1440.0,
            read_at: "2026-12-29T00:00:00Z".into(),
        })
        .unwrap();
        db.set_setting("ui.theme", "\"cosmic\"").unwrap();

        // Install 2 anime + 1 manga extensions
        for (pkg, media, sid) in [
            ("eu.kanade.tachiyomi.animeextension.pt.a1", "anime", "101"),
            ("eu.kanade.tachiyomi.animeextension.pt.a2", "anime", "102"),
            ("eu.kanade.tachiyomi.extension.pt.m1", "manga", "201"),
        ] {
            db.upsert_extension(&InstalledExtension {
                pkg_name: pkg.into(),
                name: pkg.into(),
                version_name: "1.0.0".into(),
                version_code: 1,
                apk_sha256: "deadbeef".into(),
                trust_origin: format!("example.invalid:{pkg}"),
                jar_path: "".into(),
                ext_class: "keiyoushi.source.Generated".into(),
                repo_url: "https://example.invalid/repo/index.min.json".into(),
                sources: vec![RepoSource {
                    id: sid.into(),
                    name: pkg.into(),
                    lang: "pt-BR".into(),
                    base_url: "https://example.invalid".into(),
                    supports_latest: None,
                }],
                installed_at: "2026-12-29T00:00:00Z".into(),
                icon_url: String::new(),
                icon_path: String::new(),
                media_type: media.into(),
                is_nsfw: false,
                bridge_sha256: "test".into(),
                converter_version: 2,
                signature_sha256: String::new(),
                is_debuggable: false,
                install_origin: "repo".into(),
            })
            .unwrap();
        }

        // Batch uninstall ONLY anime extensions
        db.remove_extension("eu.kanade.tachiyomi.animeextension.pt.a1").unwrap();
        db.remove_extension("eu.kanade.tachiyomi.animeextension.pt.a2").unwrap();

        // Verify manga extension, repos, library, history, and settings are all intact
        assert_eq!(db.list_extensions().unwrap().len(), 1);
        assert_eq!(db.list_extensions().unwrap()[0].pkg_name, "eu.kanade.tachiyomi.extension.pt.m1");
        assert_eq!(db.list_repos(None).unwrap().len(), 1);
        assert_eq!(db.list_external_repos().unwrap().len(), 1);
        assert_eq!(db.list_library_items(Some("anime")).unwrap().len(), 1);
        assert_eq!(db.list_history(Some("anime")).unwrap().len(), 1);
        assert_eq!(db.get_setting("ui.theme").unwrap().as_deref(), Some("\"cosmic\""));
    }

    #[test]
    fn bleach_ep1_ep366_history_fallback_matches_android() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db = AppDb::open(&tmp.path().join("hist_fb.db")).unwrap();
        // Record Bleach Ep 1 then Ep 366
        db.record_history(&HistoryEntryDto {
            content_type: "anime".into(),
            manga_title: "Bleach".into(),
            manga_url: "/anime/bleach".into(),
            chapter_name: "Episódio 1".into(),
            chapter_url: "/anime/bleach/ep-1".into(),
            source_pkg: "pkg.animes".into(),
            source_id: "1".into(),
            cover_url: Some("noxcover://deadbeef".into()),
            page_index: 0,
            position_sec: 120.0,
            duration_sec: 1440.0,
            read_at: "".into(),
        }).unwrap();
        std::thread::sleep(std::time::Duration::from_millis(15));
        db.record_history(&HistoryEntryDto {
            content_type: "anime".into(),
            manga_title: "Bleach".into(),
            manga_url: "/anime/bleach".into(),
            chapter_name: "Episódio 366".into(),
            chapter_url: "/anime/bleach/ep-366".into(),
            source_pkg: "pkg.animes".into(),
            source_id: "1".into(),
            cover_url: None,
            page_index: 0,
            position_sec: 420.0,
            duration_sec: 1440.0,
            read_at: "".into(),
        }).unwrap();

        let h1 = db.list_history(Some("anime")).unwrap();
        assert_eq!(h1.len(), 1, "UI shows strictly 1 latest row per work");
        assert_eq!(h1[0].chapter_name, "Episódio 366");
        assert_eq!(h1[0].cover_url.as_deref(), Some("noxcover://deadbeef"));

        // Delete latest (Ep 366) -> MUST fall back to Ep 1!
        db.delete_history_item("anime", "pkg.animes", "/anime/bleach").unwrap();
        let h2 = db.list_history(Some("anime")).unwrap();
        assert_eq!(h2.len(), 1);
        assert_eq!(h2[0].chapter_name, "Episódio 1");
        assert_eq!(h2[0].cover_url.as_deref(), Some("noxcover://deadbeef"));

        // Delete Ep 1 -> now empty
        db.delete_history_item("anime", "pkg.animes", "/anime/bleach").unwrap();
        assert!(db.list_history(Some("anime")).unwrap().is_empty());
    }

    #[test]
    fn conditional_vacuum_reclaims_freelist_space() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db_path = tmp.path().join("vac.db");
        let db = AppDb::open(&db_path).unwrap();
        let big = "x".repeat(4000);
        for i in 0..80 {
            db.set_metadata_cache(&format!("k-{i}"), "test", &big, 60).unwrap();
        }
        {
            let conn = db.conn.lock().unwrap();
            let _ = conn.execute_batch("PRAGMA wal_checkpoint(TRUNCATE);");
        }
        let before = std::fs::metadata(&db_path).unwrap().len();
        db.clear_metadata_cache().unwrap();
        let res = db.maybe_vacuum_if_needed(&db_path).unwrap();
        assert_eq!(res.get("vacuumed").and_then(|v| v.as_bool()), Some(true), "got {res}");
        let after = std::fs::metadata(&db_path).unwrap().len();
        assert!(after < before, "expected VACUUM to shrink {before} -> {after}");
    }

    #[test]
    fn backup_export_import_strips_secrets_and_restores_data() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db_path = tmp.path().join("bak.db");
        let db = AppDb::open(&db_path).unwrap();
        db.upsert_library_item(&LibraryItemDto {
            stable_id: "sid1".into(),
            content_type: "manga".into(),
            source_id: 123,
            url: "/m/1".into(),
            title: "One Piece".into(),
            author: Some("Oda".into()),
            cover_url: Some("noxcover://abc".into()),
            original_cover_url: None,
            category: "Lendo".into(),
            favorite: true,
            chapters_read: 5,
            chapters_total: 1100,
            updated_at: String::new(),
        }).unwrap();
        db.set_setting("ui.theme", "\"amoled\"").unwrap();
        db.set_setting("tg.botToken", "\"SHOULD_NOT_EXPORT\"").unwrap();
        let exp = db.export_backup_payload().unwrap();
        let settings = exp.get("settings").and_then(|v| v.as_object()).unwrap();
        assert!(settings.contains_key("ui.theme"));
        assert!(!settings.contains_key("tg.botToken"));
        let stats = db.stats_summary().unwrap();
        assert_eq!(stats["library"]["manga"].as_i64(), Some(1));

        let tmp2 = tempfile::TempDir::new().unwrap();
        let db2_path = tmp2.path().join("restore.db");
        let db2 = AppDb::open(&db2_path).unwrap();
        let res = db2.import_backup_payload(&exp, &db2_path).unwrap();
        assert_eq!(res["restoredLibrary"].as_u64(), Some(1));
        assert_eq!(res["restoredSettings"].as_u64(), Some(1));
        assert!(db2_path.with_extension("db.pre_restore.bak").is_file());
        assert_eq!(db2.list_library_items(Some("manga")).unwrap()[0].title, "One Piece");
        assert!(db2.get_setting("tg.botToken").unwrap().is_none());
    }

    #[test]
    fn wal_safe_backup_and_restore_roundtrip() {
        let tmp = TempDir::new().unwrap();
        let db_path = tmp.path().join("nox_desktop.db");
        let bak_path = tmp.path().join("nox_desktop.db.pre_sync.bak");
        let db = AppDb::open(&db_path).unwrap();
        db.set_setting("ui.theme", "\"obsidian\"").unwrap();
        let size = db.create_wal_safe_backup(&db_path, &bak_path).unwrap();
        assert!(size > 0);
        assert!(bak_path.is_file());

        // Mutate live DB and restore from WAL-safe backup
        db.set_setting("ui.theme", "\"changed\"").unwrap();
        db.restore_from_backup_file(&bak_path, &db_path).unwrap();
        assert_eq!(db.get_setting("ui.theme").unwrap().as_deref(), Some("\"obsidian\""));

        // Corrupt file must fail integrity check without overwriting live DB
        let corrupt = tmp.path().join("corrupt.db");
        std::fs::write(&corrupt, b"not a sqlite file").unwrap();
        assert!(db.restore_from_backup_file(&corrupt, &db_path).is_err());
        assert_eq!(db.get_setting("ui.theme").unwrap().as_deref(), Some("\"obsidian\""));
    }

    #[test]
    fn backup_parity_repos_extensions_preview_secrets_and_path_tokens() {
        let tmp_src = TempDir::new().unwrap();
        let base_src = tmp_src.path().join("ProjectNoxSrc");
        let dl_src = base_src.join("downloads");
        std::fs::create_dir_all(&dl_src).unwrap();
        crate::storage::save_config(
            tmp_src.path(),
            &crate::storage::StorageConfig {
                onboarding_done: true,
                base_dir: base_src.to_string_lossy().into_owned(),
                downloads_override_dir: None,
                save_as_cbz: false,
            },
        )
        .unwrap();

        let src_db_path = tmp_src.path().join("nox_desktop.db");
        let src_db = AppDb::open(&src_db_path).unwrap();
        src_db
            .upsert_repo_full(
                "https://example.org/index.min.json?lang=pt&token=DROPME",
                "Repo Test",
                "keiyoushi",
                "deadbeef",
                "manga",
                42,
            )
            .unwrap();
        src_db
            .upsert_external_repo(&ExternalRepoDto {
                id: "ext_1".into(),
                name: "Ext Repo".into(),
                format: "lnreader".into(),
                url: "https://example.org/novels.json?sig=DROPME".into(),
                enabled: true,
                item_count: 10,
                added_at: String::new(),
            })
            .unwrap();
        src_db
            .upsert_extension(&InstalledExtension {
                pkg_name: "eu.kanade.tachiyomi.extension.pt.demo".into(),
                name: "Demo PT".into(),
                version_name: "1.4.2".into(),
                version_code: 42,
                apk_sha256: "abc".into(),
                trust_origin: "official".into(),
                jar_path: "/home/secret-user/local/demo.jar".into(),
                ext_class: "Demo".into(),
                repo_url: "https://example.org/index.min.json".into(),
                icon_url: "https://example.org/icon.png".into(),
                icon_path: "/home/secret-user/local/icon.png".into(),
                media_type: "manga".into(),
                is_nsfw: false,
                bridge_sha256: String::new(),
                converter_version: 0,
                signature_sha256: String::new(),
                is_debuggable: false,
                install_origin: "repo".into(),
                sources: vec![],
                installed_at: "2026-01-01T00:00:00Z".into(),
            })
            .unwrap();
        src_db
            .upsert_tracker_account("anilist", "AniList", "noxuser", true)
            .unwrap();
        src_db
            .set_setting(
                "storage.downloadsDir",
                &serde_json::to_string(&dl_src.to_string_lossy()).unwrap(),
            )
            .unwrap();
        src_db
            .set_setting("ai.openai_model", "\"gpt-4o-mini\"")
            .unwrap();
        src_db
            .set_setting("openai_api_key", "\"sk-NEVER\"")
            .unwrap();
        src_db
            .set_setting("tr_deepl_key", "\"NEVER\"")
            .unwrap();

        let exp = src_db.export_backup_payload_with_roots(tmp_src.path()).unwrap();
        let exts = exp["installedExtensions"].as_array().unwrap();
        assert_eq!(exts.len(), 1);
        assert_eq!(exts[0]["jarPath"], "");
        assert_eq!(exts[0]["iconPath"], "");
        assert_eq!(exp["repos"].as_array().unwrap().len(), 1);
        assert!(!exp["repos"][0]["url"].as_str().unwrap().contains("DROPME"));
        assert_eq!(exp["externalRepos"].as_array().unwrap().len(), 1);
        assert!(!exp["externalRepos"][0]["url"].as_str().unwrap().contains("DROPME"));
        assert_eq!(exp["trackerAccounts"].as_array().unwrap().len(), 1);
        assert_eq!(exp["settings"]["storage.downloadsDir"], "\"{nox_downloads}\"");
        assert!(!exp["settings"].as_object().unwrap().contains_key("openai_api_key"));

        // Non-secret AI model preference check (delegates directly to nox_core_domain::is_forbidden_secret_key)
        if !nox_core_domain::is_forbidden_secret_key("ai.openai_model") {
            assert_eq!(exp["settings"]["ai.openai_model"], "\"gpt-4o-mini\"");
        }

        // Import into a different root (simulating cross-platform restore)
        let tmp_dst = TempDir::new().unwrap();
        let base_dst = tmp_dst.path().join("ProjectNoxDst");
        let dl_dst = base_dst.join("custom_dl");
        std::fs::create_dir_all(&dl_dst).unwrap();
        crate::storage::save_config(
            tmp_dst.path(),
            &crate::storage::StorageConfig {
                onboarding_done: true,
                base_dir: base_dst.to_string_lossy().into_owned(),
                downloads_override_dir: Some(dl_dst.to_string_lossy().into_owned()),
                save_as_cbz: false,
            },
        )
        .unwrap();
        let dst_db_path = tmp_dst.path().join("nox_desktop.db");
        let dst_db = AppDb::open(&dst_db_path).unwrap();

        // Add a foreign absolute path setting to ensure preview & import skip it cleanly
        let mut exp_with_foreign = exp.clone();
        exp_with_foreign["settings"]["appearance.customBackground"] =
            serde_json::json!("\"/storage/emulated/0/Pictures/bg.png\"");

        // Dry-run preview must not write anything
        let preview = dst_db
            .preview_backup_import_with_roots(&exp_with_foreign, tmp_dst.path())
            .unwrap();
        assert_eq!(preview["dryRun"], true);
        assert_eq!(preview["repos"]["new"], 1);
        assert_eq!(preview["externalRepos"]["new"], 1);
        assert_eq!(preview["installedExtensions"]["queuedForReinstall"], 1);
        assert_eq!(preview["trackerAccounts"]["new"], 1);
        assert_eq!(preview["skippedForeignPaths"], 1);
        assert!(dst_db.list_repos(None).unwrap().is_empty());

        // Real import preserves existing local JARs and resolves `{nox_downloads}` to `dl_dst`
        let local_jar = tmp_dst.path().join("real.jar");
        std::fs::write(&local_jar, b"jar").unwrap();
        let mut existing_ext = InstalledExtension {
            pkg_name: "eu.kanade.tachiyomi.extension.pt.demo".into(),
            name: "Demo Local".into(),
            version_name: "1.5.0".into(),
            version_code: 50,
            apk_sha256: "xyz".into(),
            trust_origin: "official".into(),
            jar_path: local_jar.to_string_lossy().into_owned(),
            ext_class: "Demo".into(),
            repo_url: "https://example.org/index.min.json".into(),
            icon_url: String::new(),
            icon_path: String::new(),
            media_type: "manga".into(),
            is_nsfw: false,
            bridge_sha256: String::new(),
            converter_version: 0,
            signature_sha256: String::new(),
            is_debuggable: false,
            install_origin: "repo".into(),
            sources: vec![],
            installed_at: "2026-01-02T00:00:00Z".into(),
        };
        dst_db.upsert_extension(&existing_ext).unwrap();
        let res = dst_db.import_backup_payload(&exp_with_foreign, &dst_db_path).unwrap();
        assert_eq!(res["restoredRepos"], 1);
        assert_eq!(res["restoredExternalRepos"], 1);
        assert_eq!(res["restoredExtensionsQueued"], 0);
        assert_eq!(res["restoredTrackerAccounts"], 1);
        assert_eq!(res["skippedForeignPaths"], 1);
        assert_eq!(
            dst_db.get_extension("eu.kanade.tachiyomi.extension.pt.demo").unwrap().jar_path,
            local_jar.to_string_lossy()
        );
        let expected_dl = serde_json::to_string(&dl_dst.to_string_lossy()).unwrap();
        assert_eq!(
            dst_db.get_setting("storage.downloadsDir").unwrap().as_deref(),
            Some(expected_dl.as_str())
        );
        assert!(dst_db.get_setting("appearance.customBackground").unwrap().is_none());

        // When extension is NOT locally installed, it goes into extensions.reinstall_queue
        existing_ext.pkg_name = "other.pkg".into();
        let mut exp2 = exp.clone();
        exp2["installedExtensions"][0]["pkgName"] = serde_json::json!("eu.kanade.tachiyomi.extension.pt.missing");
        let res2 = dst_db.import_backup_payload(&exp2, &dst_db_path).unwrap();
        assert_eq!(res2["restoredExtensionsQueued"], 1);
        let q = dst_db.get_setting("extensions.reinstall_queue").unwrap().unwrap();
        assert!(q.contains("eu.kanade.tachiyomi.extension.pt.missing"));
        assert!(q.contains("synced_pending"));
        // Tracker account imported without faking connected=true
        let acct = dst_db.list_tracker_accounts().unwrap();
        assert_eq!(acct[0].username, "noxuser");
        assert!(!acct[0].connected);
    }

    #[test]
    fn lookup_library_meta_returns_real_content_type_and_source_id() {
        let tmp = TempDir::new().unwrap();
        let db = AppDb::open(&tmp.path().join("meta.db")).unwrap();
        db.upsert_library_item(&LibraryItemDto {
            stable_id: "anime_1".into(),
            content_type: "anime".into(),
            source_id: 987654,
            url: "/anime/frieren/".into(),
            title: "Frieren Anime".into(),
            author: None,
            cover_url: None,
            original_cover_url: None,
            category: "Assistindo".into(),
            favorite: true,
            chapters_read: 4,
            chapters_total: 28,
            updated_at: String::new(),
        })
        .unwrap();
        assert_eq!(
            db.lookup_library_meta_for_url("/anime/frieren"),
            Some(("anime".to_string(), 987654))
        );
        assert_eq!(
            db.lookup_library_title_for_url("anime", "/anime/frieren"),
            Some("Frieren Anime".to_string())
        );
        assert_eq!(db.lookup_library_meta_for_url("/does/not/exist"), None);
    }

    #[test]
    fn open_migrates_legacy_db_missing_media_type_column() {
        let tmp = TempDir::new().unwrap();
        let db_path = tmp.path().join("legacy.db");
        {
            let conn = Connection::open(&db_path).unwrap();
            conn.execute_batch(
                "CREATE TABLE extension_repos (
                    url TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    format TEXT NOT NULL,
                    signing_key TEXT NOT NULL,
                    added_at TEXT NOT NULL
                );
                CREATE TABLE installed_extensions (
                    pkg_name TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    version_name TEXT NOT NULL,
                    version_code INTEGER NOT NULL,
                    apk_sha256 TEXT NOT NULL,
                    trust_origin TEXT NOT NULL,
                    jar_path TEXT NOT NULL,
                    ext_class TEXT NOT NULL,
                    repo_url TEXT NOT NULL,
                    sources_json TEXT NOT NULL,
                    installed_at TEXT NOT NULL
                );
                INSERT INTO installed_extensions VALUES (
                    'eu.kanade.tachiyomi.animeextension.pt.demo', 'Demo Anime', '1.0', 1, 'sha', 'official',
                    '/tmp/demo.jar', 'Demo', 'https://example.org/anime-extensoes/index.min.json', '[]', '2026-01-01T00:00:00Z'
                );
                CREATE TABLE reading_history (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    content_type TEXT NOT NULL,
                    manga_title TEXT NOT NULL,
                    manga_url TEXT NOT NULL,
                    chapter_name TEXT NOT NULL,
                    chapter_url TEXT NOT NULL,
                    source_pkg TEXT NOT NULL,
                    source_id TEXT NOT NULL,
                    cover_url TEXT,
                    page_index INTEGER NOT NULL DEFAULT 0,
                    read_at TEXT NOT NULL
                );",
            )
            .unwrap();
        }
        let db = AppDb::open(&db_path).unwrap();
        let ext = db.get_extension("eu.kanade.tachiyomi.animeextension.pt.demo").unwrap();
        assert_eq!(ext.media_type, "anime");
        let uv: i64 = db
            .conn
            .lock()
            .unwrap()
            .query_row("PRAGMA user_version", [], |r| r.get(0))
            .unwrap();
        assert_eq!(uv, DB_SCHEMA_VERSION);
    }

    #[test]
    fn library_item_dto_preserves_64bit_source_id_and_batch_cover_lookup() {
        let big_id: i64 = 72_057_594_037_927_937; // > 2^53 - 1
        let json_str_id = serde_json::json!({
            "stableId": "m1",
            "contentType": "manga",
            "sourceId": big_id.to_string(),
            "url": "/m/1",
            "title": "Big Source"
        });
        let parsed: LibraryItemDto = serde_json::from_value(json_str_id).unwrap();
        assert_eq!(parsed.source_id, big_id);
        assert_eq!(parsed.updated_at, "");
        assert!(parsed.favorite);
        let ser = serde_json::to_value(&parsed).unwrap();
        assert_eq!(ser["sourceId"], serde_json::json!(big_id));
        assert_eq!(ser["sourceIdStr"], serde_json::json!(big_id.to_string()));

        // Exact sourceIdStr overrides rounded numeric sourceId from JS
        let rounded_js = serde_json::json!({
            "stableId": "m2",
            "contentType": "manga",
            "sourceId": 72_057_594_037_927_936_i64,
            "sourceIdStr": big_id.to_string(),
            "url": "/m/2",
            "title": "Exact Override"
        });
        let parsed2: LibraryItemDto = serde_json::from_value(rounded_js).unwrap();
        assert_eq!(parsed2.source_id, big_id);

        // Batch cover lookup resolves from library_items and falls back to reading_history
        let tmp = TempDir::new().unwrap();
        let db = AppDb::open(&tmp.path().join("covers.db")).unwrap();
        db.upsert_library_item(&LibraryItemDto {
            stable_id: "c1".into(),
            content_type: "manga".into(),
            source_id: 1,
            url: "/a".into(),
            title: "Alpha".into(),
            author: None,
            cover_url: Some("noxcover://aaa".into()),
            original_cover_url: None,
            category: "Default".into(),
            favorite: true,
            chapters_read: 0,
            chapters_total: 0,
            updated_at: String::new(),
        })
        .unwrap();
        db.record_history(&HistoryEntryDto {
            content_type: "manga".into(),
            manga_title: "Beta".into(),
            manga_url: "/b".into(),
            chapter_name: "Ch 1".into(),
            chapter_url: "/b/1".into(),
            source_pkg: "pkg".into(),
            source_id: "1".into(),
            cover_url: Some("noxcover://bbb".into()),
            page_index: 0,
            position_sec: 0.0,
            duration_sec: 0.0,
            read_at: "2026-12-25T00:00:00Z".into(),
        })
        .unwrap();
        let keys = vec![
            ("manga", "/a", "Alpha"),
            ("manga", "/other", "beta"),
            ("manga", "/missing", "Nope"),
        ];
        let map = db.lookup_covers_for_items(&keys);
        assert_eq!(
            map.get(&("manga".into(), "/a".into(), "Alpha".into())).map(String::as_str),
            Some("noxcover://aaa")
        );
        assert_eq!(
            map.get(&("manga".into(), "/other".into(), "beta".into())).map(String::as_str),
            Some("noxcover://bbb")
        );
        assert!(!map.contains_key(&("manga".into(), "/missing".into(), "Nope".into())));

        // Verify new indexes exist
        let idx_count: i64 = db
            .conn
            .lock()
            .unwrap()
            .query_row(
                "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND name IN ('idx_library_type_url','idx_library_type_lower_title','idx_history_type_lower_title')",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(idx_count, 3);
    }

    #[test]
    fn open_migrates_legacy_external_plugins_and_roundtrips_capabilities() {
        let tmp = TempDir::new().unwrap();
        let db_path = tmp.path().join("legacy_ext.db");
        {
            let conn = Connection::open(&db_path).unwrap();
            conn.execute_batch(
                "CREATE TABLE installed_external_plugins (
                    id TEXT PRIMARY KEY,
                    repo_id TEXT NOT NULL DEFAULT '',
                    format TEXT NOT NULL,
                    internal_name TEXT NOT NULL,
                    name TEXT NOT NULL,
                    version TEXT NOT NULL,
                    source_url TEXT NOT NULL,
                    local_path TEXT NOT NULL DEFAULT '',
                    plugin_class TEXT NOT NULL DEFAULT '',
                    provider_names_json TEXT NOT NULL DEFAULT '[]',
                    sha256 TEXT NOT NULL DEFAULT '',
                    language TEXT NOT NULL DEFAULT 'en',
                    icon_url TEXT NOT NULL DEFAULT '',
                    description TEXT NOT NULL DEFAULT '',
                    enabled INTEGER NOT NULL DEFAULT 1,
                    source_id INTEGER NOT NULL DEFAULT 0,
                    installed_at TEXT NOT NULL
                );
                INSERT INTO installed_external_plugins VALUES (
                    'cs3:legacy', 'repo1', 'CloudStream', 'LegacyPlug', 'Legacy Plug', '1.0',
                    'https://example.org/legacy.cs3', '/tmp/legacy.jar', 'com.example.Legacy',
                    '[\"Legacy Plug\"]', 'abc', 'pt-BR', '', 'desc', 1, 42, '2026-01-01T00:00:00Z'
                );
                PRAGMA user_version = 3;",
            )
            .unwrap();
        }
        let db = AppDb::open(&db_path).unwrap();
        let list = db.list_installed_external_plugins().unwrap();
        assert_eq!(list.len(), 1);
        assert!(list[0].has_main_page);
        assert!(list[0].supports_search);
        assert!(!list[0].is_resolver_only);
        assert!(list[0].supported_types.is_empty());
        assert!(list[0].main_pages.is_empty());

        let updated = InstalledExternalPluginDto {
            id: "cs3:demo".into(),
            repo_id: "repo1".into(),
            format: "CloudStream".into(),
            internal_name: "Demo".into(),
            name: "Demo".into(),
            version: "2.0".into(),
            source_url: "https://example.org/demo.cs3".into(),
            local_path: "/tmp/demo.jar".into(),
            plugin_class: "com.example.Demo".into(),
            provider_names: vec!["Demo".into()],
            sha256: "deadbeef".into(),
            language: "pt-BR".into(),
            icon_url: String::new(),
            description: "demo".into(),
            enabled: true,
            source_id: 99,
            source_id_str: "99".into(),
            installed_at: "2026-12-28T00:00:00Z".into(),
            has_main_page: false,
            supports_search: true,
            is_resolver_only: true,
            supported_types: vec!["Anime".into(), "Live".into()],
            main_pages: vec![serde_json::json!({"name": "Home", "data": "https://example.org"})],
        };
        db.upsert_installed_external_plugin(&updated).unwrap();
        let list2 = db.list_installed_external_plugins().unwrap();
        let found = list2.iter().find(|p| p.id == "cs3:demo").unwrap();
        assert!(!found.has_main_page);
        assert!(found.supports_search);
        assert!(found.is_resolver_only);
        assert_eq!(found.supported_types, vec!["Anime", "Live"]);
        assert_eq!(found.main_pages.len(), 1);
    }

    #[test]
    fn novel_repo_compatibility_migration_and_semver_edge_cases() {
        assert!(is_extension_update_available(100, "1.2", 101, "1.2.1"));
        assert!(is_extension_update_available(100, "1.0.9", 101, "1.0.10"));
        assert!(!is_extension_update_available(100, "1.2", 120, "1.2.0"));
        assert!(is_extension_update_available(100, "v1.0.0", 200, "v1.1.0-beta1"));
        assert!(!is_extension_update_available(200, "2.0.0", 100, "1.9.9"));

        let tmp = TempDir::new().unwrap();
        let db_path = tmp.path().join("legacy_novel.db");
        {
            let conn = Connection::open(&db_path).unwrap();
            conn.execute_batch(
                "CREATE TABLE extension_repos (
                    url TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    format TEXT NOT NULL,
                    signing_key TEXT NOT NULL,
                    media_type TEXT NOT NULL DEFAULT 'manga',
                    extension_count INTEGER NOT NULL DEFAULT 0,
                    added_at TEXT NOT NULL
                );
                INSERT INTO extension_repos VALUES (
                    'https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/main/plugins.min.json',
                    'Project Nox Novel', 'plugins.min.json', 'NOVEL_REPO', 'novel', 393, '2026-01-01T00:00:00Z'
                );
                CREATE TABLE installed_extensions (
                    pkg_name TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    version_name TEXT NOT NULL,
                    version_code INTEGER NOT NULL,
                    apk_sha256 TEXT NOT NULL,
                    trust_origin TEXT NOT NULL,
                    jar_path TEXT NOT NULL,
                    ext_class TEXT NOT NULL,
                    repo_url TEXT NOT NULL,
                    icon_url TEXT NOT NULL DEFAULT '',
                    icon_path TEXT NOT NULL DEFAULT '',
                    media_type TEXT NOT NULL DEFAULT 'novel',
                    is_nsfw INTEGER NOT NULL DEFAULT 0,
                    bridge_sha256 TEXT NOT NULL DEFAULT '',
                    converter_version INTEGER NOT NULL DEFAULT 2,
                    signature_sha256 TEXT NOT NULL DEFAULT '',
                    is_debuggable INTEGER NOT NULL DEFAULT 0,
                    install_origin TEXT NOT NULL DEFAULT 'repo',
                    sources_json TEXT NOT NULL DEFAULT '[]',
                    installed_at TEXT NOT NULL
                );
                INSERT INTO installed_extensions VALUES (
                    'novel.centralnovel', 'Central Novel', '1.0.2', 10002, 'sha', 'repo',
                    '/tmp/centralnovel.js', 'novel-js',
                    'https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/main/plugins/centralnovel.js',
                    '', '', 'novel', 0, '', 2, '', 0, 'repo', '[]', '2026-01-01T00:00:00Z'
                );
                PRAGMA user_version = 4;",
            )
            .unwrap();
        }
        let db = AppDb::open(&db_path).unwrap();
        let ext = db.get_extension("novel.centralnovel").unwrap();
        assert_eq!(ext.signature_sha256, "NOVEL_REPO");
        assert_eq!(
            ext.repo_url,
            "https://raw.githubusercontent.com/ProjectNox-org/novel-extensoes/main/plugins.min.json"
        );
        assert!(is_installed_compatible_with_repo(&ext, &ext.repo_url, "NOVEL_REPO"));
    }

    #[test]
    fn homonymous_muitohentai_manga_and_anime_coexist_across_reopen() {
        let dir = std::env::temp_dir().join(format!("nox_ad3_coexist_{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let db_path = dir.join("nox.db");
        let shared_id = "1062606379654091909";
        {
            let db = AppDb::open(&db_path).unwrap();
            let manga = InstalledExtension {
                pkg_name: "eu.kanade.tachiyomi.extension.pt.muitohentai".into(),
                name: "Muito Hentai".into(),
                version_name: "1.6.2".into(),
                version_code: 2,
                apk_sha256: "sha-m".into(),
                trust_origin: "repo-manga".into(),
                jar_path: "/tmp/mh_m.jar".into(),
                ext_class: "keiyoushi.source.Generated".into(),
                repo_url: "https://example.invalid/manga/index.min.json".into(),
                icon_url: String::new(),
                icon_path: String::new(),
                media_type: "manga".into(),
                is_nsfw: true,
                bridge_sha256: "bridge".into(),
                converter_version: 2,
                signature_sha256: "sig".into(),
                is_debuggable: false,
                install_origin: "repo".into(),
                sources: vec![RepoSource {
                    id: shared_id.into(),
                    name: "Muito Hentai".into(),
                    lang: "pt-BR".into(),
                    base_url: "https://www.muitohentai.com".into(),
                    supports_latest: None,
                }],
                installed_at: "2026-12-28T00:00:00Z".into(),
            };
            let anime = InstalledExtension {
                pkg_name: "eu.kanade.tachiyomi.animeextension.pt.muitohentai".into(),
                name: "Muito Hentai".into(),
                version_name: "16.8".into(),
                version_code: 8,
                apk_sha256: "sha-a".into(),
                trust_origin: "repo-anime".into(),
                jar_path: "/tmp/mh_a.jar".into(),
                ext_class: ".ExtensionGenerated".into(),
                repo_url: "https://raw.githubusercontent.com/ProjectNox-org/anime-extensoes/repo/index.min.json".into(),
                icon_url: String::new(),
                icon_path: String::new(),
                media_type: "anime".into(),
                is_nsfw: true,
                bridge_sha256: "bridge".into(),
                converter_version: 2,
                signature_sha256: "sig".into(),
                is_debuggable: false,
                install_origin: "repo".into(),
                sources: vec![RepoSource {
                    id: shared_id.into(),
                    name: "Muito Hentai".into(),
                    lang: "pt-BR".into(),
                    base_url: "https://www.muitohentai.com".into(),
                    supports_latest: None,
                }],
                installed_at: "2026-12-28T00:00:00Z".into(),
            };
            db.upsert_extension(&manga).unwrap();
            db.upsert_extension(&anime).unwrap();
        }
        let reopened = AppDb::open(&db_path).unwrap();
        let all = reopened.list_extensions().unwrap();
        let mangas = reopened.list_extensions_by_media(Some("manga")).unwrap();
        let animes = reopened.list_extensions_by_media(Some("anime")).unwrap();
        assert_eq!(all.len(), 2);
        assert_eq!(mangas.len(), 1);
        assert_eq!(animes.len(), 1);
        assert_eq!(mangas[0].sources[0].id, shared_id);
        assert_eq!(animes[0].sources[0].id, shared_id);
        assert!(animes[0].is_nsfw);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn r16_backup_history_untruncated_all_thresholds_and_roundtrip() {
        let dir = std::env::temp_dir().join(format!("nox_r16_hist_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let cts = ["manga", "anime", "novel", "streaming"];
        for count in [0usize, 1, 199, 200, 201, 500, 1000, 2100] {
            let db_a_path = dir.join(format!("a_{count}.db"));
            let db_b_path = dir.join(format!("b_{count}.db"));
            let db_a = AppDb::open(&db_a_path).unwrap();
            for i in 0..count {
                let ct = cts[i % cts.len()];
                let m_url = format!("/work/{i}");
                let ch_url = format!("/work/{i}/ch/1");
                let h = HistoryEntryDto {
                    content_type: ct.into(),
                    manga_title: format!("Obra Real {i}"),
                    manga_url: m_url.clone(),
                    chapter_name: format!("Cap {i}"),
                    chapter_url: ch_url.clone(),
                    source_pkg: format!("pkg.{ct}.test"),
                    source_id: format!("{}", 1000 + (i % 17)),
                    cover_url: Some(format!("https://example.invalid/c/{i}.jpg")),
                    page_index: (i % 15) as i64,
                    position_sec: if ct == "anime" || ct == "streaming" { 42.5 } else { 0.0 },
                    duration_sec: if ct == "anime" || ct == "streaming" { 1200.0 } else { 0.0 },
                    read_at: format!("2026-12-30T{:02}:{:02}:00Z", (i / 60) % 24, i % 60),
                };
                db_a.record_history(&h).unwrap();
                // Insert a duplicate event + second chapter for first few works to verify dedup vs truncation
                if i < 3 {
                    let mut h2 = h.clone();
                    h2.chapter_name = format!("Cap {i}b");
                    h2.chapter_url = format!("/work/{i}/ch/2");
                    h2.page_index = 7;
                    db_a.record_history(&h2).unwrap();
                }
            }
            // UI pagination stays capped at 200 for performance
            assert_eq!(db_a.list_history(None).unwrap().len(), count.min(200));
            // Complete history retains every distinct work with zero silent truncation
            let all_a = db_a.list_all_history(None).unwrap();
            assert_eq!(all_a.len(), count);
            let prog_a = db_a.list_all_chapter_progress().unwrap();
            let expected_extra_ch = count.min(3);
            assert_eq!(prog_a.len(), count + expected_extra_ch);

            // Export full backup payload
            let payload = db_a.export_backup_payload().unwrap();
            let exp_hist = payload["history"].as_array().unwrap();
            assert_eq!(exp_hist.len(), count, "export truncated history at count={count}");

            // Preview against identical DB must report 0 new and `count` unchanged (never truncated!)
            let preview_same = db_a.preview_backup_import(&payload).unwrap();
            assert_eq!(preview_same["history"]["new"].as_u64().unwrap(), 0);
            assert_eq!(
                preview_same["history"]["unchanged"].as_u64().unwrap()
                    + preview_same["history"]["updated"].as_u64().unwrap(),
                count as u64,
                "preview missed works above LIMIT 200 at count={count}"
            );

            // Restore into clean DB B and compare against pre-export DB A!
            let db_b = AppDb::open(&db_b_path).unwrap();
            let preview_clean = db_b.preview_backup_import(&payload).unwrap();
            assert_eq!(preview_clean["history"]["new"].as_u64().unwrap(), count as u64);
            let res = db_b.import_backup_payload(&payload, &db_b_path).unwrap();
            assert_eq!(res["restoredHistory"].as_u64().unwrap(), count as u64);
            assert_eq!(db_b.list_all_history(None).unwrap().len(), all_a.len());
            assert_eq!(db_b.list_all_chapter_progress().unwrap().len(), prog_a.len());
            for (idx, ct) in cts.iter().enumerate() {
                let expected = if count > idx { (count - 1 - idx) / cts.len() + 1 } else { 0 };
                assert_eq!(
                    db_a.list_all_history(Some(ct)).unwrap().len(),
                    expected,
                    "export DB history content_type={ct} mismatch at count={count}"
                );
                assert_eq!(
                    db_b.list_all_history(Some(ct)).unwrap().len(),
                    expected,
                    "restored DB history content_type={ct} mismatch at count={count}"
                );
            }
        }
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn r205_reset_app_settings_preserves_user_data_and_identity() {
        let dir = std::env::temp_dir().join(format!("nox_r205_reset_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let db_path = dir.join("nox.db");
        let db = AppDb::open(&db_path).unwrap();
        // Seed protected identity/onboarding/migration settings + user UI settings
        db.set_setting("storage.onboardingDone", "true").unwrap();
        db.set_setting("app.installationId", "install-r205-fixed").unwrap();
        db.set_setting("app.donationCampaignShown", "true").unwrap();
        db.set_setting("ui.categoryCustomizationPopupShown", "true").unwrap();
        db.set_setting("migration.history_repair_v1", "true").unwrap();
        db.set_setting("ui.hideNovels", "true").unwrap();
        db.set_setting("ui.moveHistoryToMore", "true").unwrap();
        db.set_setting("ui.theme", "nord").unwrap();
        db.set_setting("ui.locale", "ja").unwrap();
        db.set_setting("ui.ambientEffect", "5").unwrap();
        // Seed library, history, category, tracker account
        db.record_history(&HistoryEntryDto {
            content_type: "novel".into(),
            manga_title: "Preserved Novel".into(),
            manga_url: "/novel/keep".into(),
            chapter_name: "Vol 1".into(),
            chapter_url: "/novel/keep/1".into(),
            source_pkg: "pkg.novel.test".into(),
            source_id: "99".into(),
            cover_url: None,
            page_index: 3,
            position_sec: 0.0,
            duration_sec: 0.0,
            read_at: "2027-01-01T00:00:00Z".into(),
        }).unwrap();
        db.upsert_tracker_account("anilist", "AniList", "nox_lab", true).unwrap();
        let removed = db.reset_app_settings_to_defaults().unwrap();
        assert_eq!(removed, 5);
        // Reload and verify UI prefs cleared while identity, migrations & user data remain intact
        let reopened = AppDb::open(&db_path).unwrap();
        let settings = reopened.get_all_settings().unwrap();
        assert_eq!(settings.get("storage.onboardingDone").map(String::as_str), Some("true"));
        assert_eq!(settings.get("app.installationId").map(String::as_str), Some("install-r205-fixed"));
        assert_eq!(settings.get("app.donationCampaignShown").map(String::as_str), Some("true"));
        assert_eq!(settings.get("ui.categoryCustomizationPopupShown").map(String::as_str), Some("true"));
        assert_eq!(settings.get("migration.history_repair_v1").map(String::as_str), Some("true"));
        assert!(!settings.contains_key("ui.hideNovels"));
        assert!(!settings.contains_key("ui.moveHistoryToMore"));
        assert!(!settings.contains_key("ui.theme"));
        assert!(!settings.contains_key("ui.locale"));
        assert!(!settings.contains_key("ui.ambientEffect"));
        assert_eq!(reopened.list_all_history(None).unwrap().len(), 1);
        assert_eq!(reopened.list_tracker_accounts().unwrap().len(), 1);
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn r206_streaming_persistence_record_repair_reset_backup_roundtrip() {
        let dir = tempfile::TempDir::new().unwrap();
        let db_path = dir.path().join("nox_r206.db");
        let cache = crate::cache::GlobalCacheManager::new(&dir.path().join("cache"));
        let db = AppDb::open(&db_path).unwrap();

        let works = [
            ("streaming:lab:s1", "lab.stream", "101", "/s1", "/s1/ep/1", "Lab Series Delta"),
            ("streaming:custom:s2", "custom.addon", "102", "/s2", "/s2/ep/1", "Custom Addon Show"),
        ];
        for (sid, pkg, src_id, url, ch_url, title) in works {
            db.upsert_library_item(&LibraryItemDto {
                stable_id: sid.into(),
                content_type: "streaming".into(),
                source_id: src_id.parse().unwrap(),
                url: url.into(),
                title: title.into(),
                author: Some("Studio".into()),
                cover_url: Some("https://example.invalid/cover.jpg".into()),
                original_cover_url: None,
                category: "Default".into(),
                favorite: true,
                chapters_read: 0,
                chapters_total: 10,
                updated_at: "2027-01-01T00:00:00Z".into(),
            })
            .unwrap();
            db.record_history(&HistoryEntryDto {
                content_type: "streaming".into(),
                manga_title: title.into(),
                manga_url: url.into(),
                chapter_name: "Ep 1".into(),
                chapter_url: ch_url.into(),
                source_pkg: pkg.into(),
                source_id: src_id.into(),
                cover_url: Some("https://example.invalid/cover.jpg".into()),
                page_index: 0,
                position_sec: 120.5,
                duration_sec: 1800.0,
                read_at: "2027-01-01T00:05:00Z".into(),
            })
            .unwrap();
            db.upsert_chapter_progress(&ChapterProgressDto {
                content_type: "streaming".into(),
                source_pkg: pkg.into(),
                manga_url: url.into(),
                chapter_url: ch_url.into(),
                chapter_name: "Ep 1".into(),
                page_index: 0,
                position_sec: 120.5,
                duration_sec: 1800.0,
                completed: false,
                read_at: "2027-01-01T00:05:00Z".into(),
            })
            .unwrap();
        }

        // Before repair: check record_history preserved 'streaming'
        let hist_after_record = db.list_all_history(None).unwrap();
        eprintln!(
            "REPRO_RECORD_HISTORY: {:?}",
            hist_after_record.iter().map(|h| (&h.source_pkg, &h.content_type)).collect::<Vec<_>>()
        );
        // Also seed a direct 'streaming' row to observe repair_legacy_history_once independently
        {
            let conn = db.conn.lock().unwrap();
            conn.execute(
                "INSERT INTO reading_history (content_type, manga_title, manga_url, chapter_name, chapter_url, source_pkg, source_id, cover_url, page_index, position_sec, duration_sec, read_at)
                 VALUES ('streaming', 'Direct Streaming Row', '/s3', 'Ep 1', '/s3/ep/1', 'lab.stream', '103', '', 0, 50.0, 1000.0, '2027-01-01T00:06:00Z')",
                [],
            )
            .unwrap();
        }
        // Run one-time legacy history repair
        db.repair_legacy_history_once(&db_path, &cache).unwrap();
        let hist_after_repair = db.list_all_history(None).unwrap();
        eprintln!(
            "REPRO_REPAIR_HISTORY: {:?}",
            hist_after_repair.iter().map(|h| (&h.source_pkg, &h.manga_url, &h.content_type)).collect::<Vec<_>>()
        );
        {
            let conn = db.conn.lock().unwrap();
            conn.execute("DELETE FROM reading_history WHERE manga_url = '/s3'", []).unwrap();
            conn.execute("DELETE FROM chapter_progress WHERE manga_url = '/s3'", []).unwrap();
        }
        let hist_after_record_ok = hist_after_record.len() == 2
            && hist_after_record.iter().all(|h| h.content_type == "streaming");
        let hist_after_repair_ok = hist_after_repair.len() == 3
            && hist_after_repair.iter().all(|h| h.content_type == "streaming");
        assert!(
            hist_after_record_ok,
            "record_history corrupted streaming: {:?}",
            hist_after_record.iter().map(|h| (&h.source_pkg, &h.content_type)).collect::<Vec<_>>()
        );
        assert!(
            hist_after_repair_ok,
            "repair_legacy_history_once corrupted streaming: {:?}",
            hist_after_repair.iter().map(|h| (&h.source_pkg, &h.manga_url, &h.content_type)).collect::<Vec<_>>()
        );

        // Reset app settings and verify migration.history_repair_v1 survives
        db.set_setting("ui.theme", "nord").unwrap();
        db.reset_app_settings_to_defaults().unwrap();
        assert_eq!(
            db.get_setting("migration.history_repair_v1").unwrap().as_deref(),
            Some("true"),
            "reset_app_settings_to_defaults must preserve migration.history_repair_v1"
        );
        assert!(db.get_setting("ui.theme").unwrap().is_none());

        // Reopen DB and verify all 3 tables still have 'streaming'
        drop(db);
        let reopened = AppDb::open(&db_path).unwrap();
        assert_eq!(reopened.list_library_items(Some("streaming")).unwrap().len(), 2);
        assert_eq!(reopened.list_all_history(Some("streaming")).unwrap().len(), 2);
        assert_eq!(reopened.list_all_history(Some("manga")).unwrap().len(), 0);
        let prog = reopened.list_all_chapter_progress().unwrap();
        assert!(
            prog.iter().all(|p| p.content_type == "streaming"),
            "chapter_progress corrupted streaming: {:?}",
            prog.iter().map(|p| (&p.source_pkg, &p.content_type)).collect::<Vec<_>>()
        );
        let stats = reopened.stats_summary().unwrap();
        assert_eq!(stats["library"]["streaming"].as_i64(), Some(2));
        assert_eq!(stats["library"]["total"].as_i64(), Some(2));
        assert_eq!(stats["history"]["streaming"].as_i64(), Some(2));
        assert_eq!(stats["history"]["total"].as_i64(), Some(2));
        assert_eq!(stats["animeWatchSeconds"].as_i64(), Some(241));

        // Backup export -> preview -> import roundtrip into fresh DB
        let payload = reopened.export_backup_payload().unwrap();
        let fresh_path = dir.path().join("fresh.db");
        let fresh = AppDb::open(&fresh_path).unwrap();
        let preview = fresh.preview_backup_import(&payload).unwrap();
        assert_eq!(preview["history"]["new"].as_u64(), Some(2));
        fresh.import_backup_payload(&payload, &fresh_path).unwrap();
        assert_eq!(fresh.list_library_items(Some("streaming")).unwrap().len(), 2);
        assert_eq!(fresh.list_all_history(Some("streaming")).unwrap().len(), 2);
        assert_eq!(fresh.list_all_history(Some("manga")).unwrap().len(), 0);
        assert!(fresh.list_all_chapter_progress().unwrap().iter().all(|p| p.content_type == "streaming"));
        assert_eq!(fresh.list_all_chapter_progress().unwrap().len(), 2);
        let preview_same = fresh.preview_backup_import(&payload).unwrap();
        assert_eq!(preview_same["history"]["new"].as_u64(), Some(0));
        assert_eq!(preview_same["history"]["unchanged"].as_u64(), Some(2));
    }

    #[test]
    fn r26_extension_update_semver_prerelease_hotfix_and_aniyomi() {
        assert!(is_extension_update_available(10, "1.4.2-beta", 10, "1.4.2"));
        assert!(!is_extension_update_available(10, "1.4.2", 10, "1.4.2-beta"));
        assert!(is_extension_update_available(10, "1.4.2-alpha", 10, "1.4.2-beta"));
        assert!(is_extension_update_available(10, "1.4.2", 11, "1.4.2"));
        assert!(!is_extension_update_available(10, "1.4.2", 10, "1.4.2"));
        // Aniyomi offset pair (100_000 + inst_vc) must NOT trigger spurious update for identical version_name.
        assert!(!is_extension_update_available(123, "1.4.2", 100_123, "1.4.2"));
    }

    #[test]
    fn r26_get_extension_indexed_and_v6_schema_missing_adendo11_cols() {
        let tmp = TempDir::new().unwrap();
        let db_path = tmp.path().join("r26_v6_legacy.db");
        {
            let conn = Connection::open(&db_path).unwrap();
            conn.execute_batch(&format!(
                "CREATE TABLE installed_extensions (
                    pkg_name TEXT PRIMARY KEY,
                    name TEXT NOT NULL,
                    version_name TEXT NOT NULL,
                    version_code INTEGER NOT NULL,
                    apk_sha256 TEXT NOT NULL,
                    trust_origin TEXT NOT NULL,
                    jar_path TEXT NOT NULL,
                    ext_class TEXT NOT NULL,
                    repo_url TEXT NOT NULL,
                    sources_json TEXT NOT NULL,
                    installed_at TEXT NOT NULL,
                    icon_url TEXT NOT NULL DEFAULT '',
                    icon_path TEXT NOT NULL DEFAULT '',
                    media_type TEXT NOT NULL DEFAULT 'manga',
                    is_nsfw INTEGER NOT NULL DEFAULT 0,
                    bridge_sha256 TEXT NOT NULL DEFAULT '',
                    converter_version INTEGER NOT NULL DEFAULT 0
                );
                PRAGMA user_version = {DB_SCHEMA_VERSION};"
            ))
            .unwrap();
        }
        let db = AppDb::open(&db_path).unwrap();
        let ext = InstalledExtension {
            pkg_name: "eu.kanade.tachiyomi.extension.ptbr.r26lab".into(),
            name: "R26 Lab".into(),
            version_name: "1.4.0".into(),
            version_code: 4,
            apk_sha256: "abc".into(),
            trust_origin: "https://example.invalid/repo".into(),
            jar_path: "/tmp/r26.jar".into(),
            ext_class: "eu.kanade.R26Lab".into(),
            repo_url: "https://example.invalid/index.min.json".into(),
            icon_url: String::new(),
            icon_path: String::new(),
            media_type: "manga".into(),
            is_nsfw: false,
            bridge_sha256: "b1".into(),
            converter_version: 2,
            signature_sha256: "SIG123".into(),
            is_debuggable: false,
            install_origin: "repo".into(),
            sources: vec![RepoSource {
                id: "9007199254740993".into(),
                name: "R26 Src".into(),
                lang: "pt-BR".into(),
                base_url: "https://src.example.invalid".into(),
                supports_latest: None,
            }],
            installed_at: "2027-01-01T00:00:00Z".into(),
        };
        db.upsert_extension(&ext).unwrap();
        let got = db.get_extension(&ext.pkg_name).unwrap();
        assert_eq!(got.signature_sha256, "SIG123");
        assert_eq!(got.install_origin, "repo");
        assert_eq!(got.sources[0].id, "9007199254740993");
        assert!(db.get_extension("does.not.exist").is_err());
    }

    #[test]
    fn r26_external_source_id_str_backup_restore_and_reset_preservation() {
        let tmp = TempDir::new().unwrap();
        let src_db = AppDb::open(&tmp.path().join("src.db")).unwrap();
        let big_pos: i64 = 9_007_199_254_740_993;
        let big_neg: i64 = i64::MIN + 1_234_567;
        src_db
            .upsert_external_repo(&ExternalRepoDto {
                id: "repo-r26".into(),
                name: "R26 Ext Repo".into(),
                format: "cloudstream".into(),
                url: "https://example.invalid/repo%20pt-BR/plugins.json".into(),
                enabled: true,
                item_count: 1,
                added_at: "2027-01-01T00:00:00Z".into(),
            })
            .unwrap();
        src_db
            .replace_external_repo_cache(
                "repo-r26",
                &[ExternalRepoPluginDto {
                    id: "p-big".into(),
                    repo_id: "repo-r26".into(),
                    format: "cloudstream".into(),
                    internal_name: "BigId".into(),
                    name: "Big ID Plugin".into(),
                    version: "1".into(),
                    url: "https://example.invalid/p.cs3".into(),
                    icon_url: String::new(),
                    description: String::new(),
                    language: "pt-BR".into(),
                    tv_types: vec!["Anime".into()],
                    authors: vec![],
                    file_hash: String::new(),
                    file_size: 1,
                    status: 1,
                    is_nsfw: false,
                    source_id: big_pos,
                    source_id_str: String::new(),
                }],
            )
            .unwrap();
        let cached = src_db.list_external_repo_cache(None).unwrap();
        assert_eq!(cached.len(), 1);
        assert_eq!(cached[0].source_id, big_pos);
        assert_eq!(cached[0].source_id_str, big_pos.to_string());

        // Installed external plugin with negative 64-bit source_id > JS safe integer range
        let fake_plugin_file = tmp.path().join("kept.cs3");
        std::fs::write(&fake_plugin_file, b"cs3").unwrap();
        src_db
            .upsert_installed_external_plugin(&InstalledExternalPluginDto {
                id: "ext-neg".into(),
                repo_id: "repo-r26".into(),
                format: "cloudstream".into(),
                internal_name: "Neg".into(),
                name: "Neg Plugin".into(),
                version: "2".into(),
                source_url: "https://example.invalid/neg%20one.cs3".into(),
                local_path: fake_plugin_file.to_string_lossy().into(),
                plugin_class: "com.r26.Neg".into(),
                provider_names: vec!["Neg".into()],
                sha256: "abc".into(),
                language: "pt-BR".into(),
                icon_url: String::new(),
                description: String::new(),
                enabled: true,
                source_id: big_neg,
                source_id_str: String::new(),
                installed_at: "2027-01-01T00:00:00Z".into(),
                has_main_page: true,
                supports_search: true,
                is_resolver_only: false,
                supported_types: vec![],
                main_pages: vec![],
            })
            .unwrap();
        let list = src_db.list_installed_external_plugins().unwrap();
        assert_eq!(list[0].source_id_str, big_neg.to_string());

        // Export -> import into fresh DB queues external plugin without fabricating localPath
        let payload = src_db.export_backup_payload().unwrap();
        assert_eq!(payload["installedExternalPlugins"][0]["sourceIdStr"].as_str(), Some(big_neg.to_string().as_str()));

        let dst_path = tmp.path().join("dst.db");
        let dst_db = AppDb::open(&dst_path).unwrap();
        let res = dst_db.import_backup_payload(&payload, &dst_path).unwrap();
        assert_eq!(res["restoredExternalPluginsQueued"].as_u64(), Some(1));
        assert!(dst_db.list_installed_external_plugins().unwrap().is_empty());

        dst_db.set_setting("extensions.reinstall_queue", r#"[{"pkgName":"a.b"}]"#).unwrap();
        dst_db.set_setting("ui.theme", "amoled").unwrap();
        dst_db.reset_app_settings_to_defaults().unwrap();
        assert!(dst_db.get_setting("ui.theme").unwrap().is_none());
        assert!(dst_db.get_setting("extensions.reinstall_queue").unwrap().is_some());
        assert!(dst_db.get_setting("extensions.reinstall_external_queue").unwrap().is_some());
    }

    #[test]
    fn r23_chapter_read_unread_batch_and_local_source_id_persist() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("r23_test.db");
        let db = AppDb::open(&db_path).unwrap();

        // Local sourceId string "local" must deserialize cleanly as 0.
        let local_item: LibraryItemDto = serde_json::from_str(
            r#"{"stableId":"novel:local:/book.epub","contentType":"novel","sourceId":"local","url":"/book.epub","title":"Book","category":"Default","favorite":true,"chaptersRead":0,"chaptersTotal":3,"updatedAt":"2026-12-01T00:00:00Z"}"#
        ).unwrap();
        assert_eq!(local_item.source_id, 0);
        db.upsert_library_item(&local_item).unwrap();

        let mk = |ch_url: &str, ch_name: &str, completed: bool| ChapterProgressDto {
            content_type: "novel".into(),
            source_pkg: "local".into(),
            manga_url: "/book.epub".into(),
            chapter_url: ch_url.into(),
            chapter_name: ch_name.into(),
            page_index: if completed { 5 } else { 0 },
            position_sec: 0.0,
            duration_sec: 0.0,
            completed,
            read_at: "2026-12-01T00:00:00Z".into(),
        };

        // Mark 2 chapters read via batch transaction -> library chapters_read == 2
        let count = db.batch_set_chapters_read(&[
            mk("/book.epub#ch=0", "Cap 1", true),
            mk("/book.epub#ch=1", "Cap 2", true),
        ]).unwrap();
        assert_eq!(count, 2);
        assert_eq!(db.list_library_items(Some("novel")).unwrap()[0].chapters_read, 2);

        // Automatic reader sync (upsert_chapter_progress) must NOT clear completed=1
        db.upsert_chapter_progress(&mk("/book.epub#ch=0", "Cap 1", false)).unwrap();
        assert!(db.get_chapter_progress("novel", "local", "/book.epub", "/book.epub#ch=0").unwrap().unwrap().completed);

        // Explicit mark unread (set_chapter_progress_explicit) MUST persist completed=0 and lower chapters_read
        db.set_chapter_progress_explicit(&mk("/book.epub#ch=0", "Cap 1", false)).unwrap();
        db.recompute_library_chapters_read("novel", "/book.epub", true).unwrap();
        drop(db);

        let reopened = AppDb::open(&db_path).unwrap();
        assert!(!reopened.get_chapter_progress("novel", "local", "/book.epub", "/book.epub#ch=0").unwrap().unwrap().completed);
        assert!(reopened.get_chapter_progress("novel", "local", "/book.epub", "/book.epub#ch=1").unwrap().unwrap().completed);
        assert_eq!(reopened.list_library_items(Some("novel")).unwrap()[0].chapters_read, 1);
    }

    #[test]
    fn r25_history_paging_updates_and_atomic_categories_preserve_streaming_and_covers() {
        let dir = tempfile::tempdir().unwrap();
        let db = AppDb::open(&dir.path().join("r25.db")).unwrap();

        // Seed streaming item with original_cover_url and custom category
        db.set_setting("library.categories", r#"["Default","Watchlist"]"#).unwrap();
        let item = LibraryItemDto {
            stable_id: "streaming:7:/s/arcane".into(),
            content_type: "streaming".into(),
            source_id: 7,
            url: "/s/arcane".into(),
            title: "Arcane".into(),
            author: Some("Fortiche".into()),
            cover_url: Some("https://cdn.example/custom.jpg".into()),
            original_cover_url: Some("https://cdn.example/orig.jpg".into()),
            category: "Watchlist".into(),
            favorite: true,
            chapters_read: 3,
            chapters_total: 9,
            updated_at: "2026-12-30T10:00:00Z".into(),
        };
        db.upsert_library_item(&item).unwrap();

        // Atomic rename & delete category preserve original_cover_url & streaming content_type
        assert_eq!(db.rename_library_category("Watchlist", "Maratona").unwrap(), 1);
        let after_rename = db.list_library_items(Some("streaming")).unwrap();
        assert_eq!(after_rename[0].category, "Maratona");
        assert_eq!(after_rename[0].original_cover_url.as_deref(), Some("https://cdn.example/orig.jpg"));
        assert_eq!(db.delete_library_category("Maratona").unwrap(), 1);
        let after_del = db.list_library_items(Some("streaming")).unwrap();
        assert_eq!(after_del[0].category, "Default");
        assert_eq!(after_del[0].original_cover_url.as_deref(), Some("https://cdn.example/orig.jpg"));

        // Library updates CRUD
        let upd = LibraryUpdateDto {
            id: "streaming:7:/s/arcane/e4".into(),
            content_type: "streaming".into(),
            source_id: 7,
            source_name: "LabStream".into(),
            work_url: "/s/arcane".into(),
            work_title: "Arcane".into(),
            chapter_url: "/s/arcane/e4".into(),
            chapter_name: "Ep 4".into(),
            cover_url: Some("https://cdn.example/orig.jpg".into()),
            fetched_at: "2026-12-31T12:00:00Z".into(),
            is_read: false,
            is_bookmarked: false,
        };
        assert_eq!(db.upsert_library_updates(&[upd.clone()]).unwrap(), 1);
        assert_eq!(db.set_updates_read(&[upd.id.clone()], true).unwrap(), 1);
        assert_eq!(db.set_updates_bookmarked(&[upd.id.clone()], true).unwrap(), 1);
        let listed = db.list_library_updates(Some("streaming"), Some(7), false, true, 50, 0).unwrap();
        assert_eq!(listed.len(), 1);
        assert!(listed[0].is_read && listed[0].is_bookmarked);
        assert_eq!(db.clear_library_updates().unwrap(), 1);

        // History pagination on 250 synthetic rows
        {
            let conn = db.conn.lock().unwrap();
            for i in 0..250 {
                conn.execute(
                    "INSERT INTO reading_history(content_type,manga_title,manga_url,chapter_name,chapter_url,source_pkg,source_id,cover_url,page_index,position_sec,duration_sec,read_at)
                     VALUES ('manga', ?1, ?2, 'Ch 1', ?3, 'pkg.m', '1', '', 1, 0, 0, ?4)",
                    params![format!("Work {i}"), format!("/w/{i}"), format!("/w/{i}/1"), format!("2026-12-01T00:{:02}:00Z", i % 60)],
                ).unwrap();
            }
        }
        let p1 = db.list_history_paged(Some("manga"), None, 50, 0).unwrap();
        assert_eq!(p1.total, 250);
        assert_eq!(p1.items.len(), 50);
        let p_search = db.list_history_paged(Some("manga"), Some("Work 24"), 50, 0).unwrap();
        assert!(p_search.total >= 11);
        let removed = db.delete_history_item_all("manga", "pkg.m", "/w/0").unwrap();
        assert_eq!(removed, 1);
    }

    #[test]
    fn r24_streaming_string_source_ids_deserialize_to_deterministic_md5_i64() {
        let s1: LibraryItemDto = serde_json::from_str(
            r#"{"stableId":"streaming:stremio:lab.nox.full:stremio://lab.nox.full/series/lab_series_01","contentType":"streaming","sourceId":"stremio:lab.nox.full","sourceIdStr":"stremio:lab.nox.full","url":"stremio://lab.nox.full/series/lab_series_01","title":"Serie Lab"}"#,
        )
        .unwrap();
        let s2: LibraryItemDto = serde_json::from_str(
            r#"{"stableId":"streaming:cs3:netcinez:cs3://netcinez/series/abc","contentType":"streaming","sourceId":"cs3:netcinez","url":"cs3://netcinez/series/abc","title":"Serie CS3"}"#,
        )
        .unwrap();
        let s3: LibraryItemDto = serde_json::from_str(
            r#"{"stableId":"streaming:nuvio:videasy:nuvio://videasy/movie/123","contentType":"streaming","sourceId":"nuvio:videasy","url":"nuvio://videasy/movie/123","title":"Filme Nuvio"}"#,
        )
        .unwrap();
        assert_eq!(
            s1.source_id,
            nox_core_external::compute_external_source_id(
                nox_core_external::ExternalRepoFormat::Stremio,
                "lab.nox.full",
            )
        );
        assert_eq!(
            s2.source_id,
            nox_core_external::compute_external_source_id(
                nox_core_external::ExternalRepoFormat::Cloudstream,
                "netcinez",
            )
        );
        assert_eq!(
            s3.source_id,
            nox_core_external::compute_external_source_id(
                nox_core_external::ExternalRepoFormat::NuvioJs,
                "videasy",
            )
        );
        assert!(serde_json::from_str::<LibraryItemDto>(
            r#"{"stableId":"x","contentType":"manga","sourceId":"not_a_number","url":"u","title":"t"}"#,
        )
        .is_err());
    }

    #[test]
    fn r26_1_pc_r26_02_external_source_id_md5_migration_is_atomic_conflict_safe_and_idempotent() {
        use nox_core_external::{
            compute_external_source_id, compute_legacy_sha256_external_source_id, ExternalRepoFormat,
        };
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("mig.db");

        // 1. Fresh DB sets marker immediately and skips on re-run
        {
            let fresh = AppDb::open(&dir.path().join("fresh.db")).unwrap();
            assert_eq!(fresh.get_setting("migration.r26_1_ext_source_id_md5_v1").unwrap().as_deref(), Some("true"));
            let rep = fresh.migrate_external_source_ids_sha256_to_md5().unwrap();
            assert!(rep.skipped);
        }

        // 2. Legacy SHA-256 DB across Stremio + CloudStream + Nuvio + Manga/Anime/Novel tables
        let st_key = "com.linvo.cinemeta";
        let st_old = compute_legacy_sha256_external_source_id(ExternalRepoFormat::Stremio, st_key);
        let st_new = compute_external_source_id(ExternalRepoFormat::Stremio, st_key);

        let cs_url = "https://example.invalid/cs3.json";
        let cs_repo_old = format!("cloudstream:{}", compute_legacy_sha256_external_source_id(ExternalRepoFormat::Cloudstream, cs_url));
        let cs_repo_new = format!("cloudstream:{}", compute_external_source_id(ExternalRepoFormat::Cloudstream, cs_url));
        let cs_old = compute_legacy_sha256_external_source_id(ExternalRepoFormat::Cloudstream, &format!("{}:MyCs3", cs_url));
        let cs_new = compute_external_source_id(ExternalRepoFormat::Cloudstream, &format!("{}:MyCs3", cs_url));
        let cs_pid_old = format!("cs3:{cs_repo_old}:mycs3");
        let cs_pid_new = format!("cs3:{cs_repo_new}:mycs3");

        let nv_url = "https://example.invalid/nuvio.json";
        let nv_repo_old = format!("nuvio:{}", compute_legacy_sha256_external_source_id(ExternalRepoFormat::NuvioJs, nv_url));
        let nv_old = compute_legacy_sha256_external_source_id(ExternalRepoFormat::NuvioJs, &format!("{}:MyProvider", nv_url));
        let nv_new = compute_external_source_id(ExternalRepoFormat::NuvioJs, &format!("{}:MyProvider", nv_url));

        let db = AppDb::open(&db_path).unwrap();
        {
            let conn = db.conn.lock().unwrap();
            conn.execute("DELETE FROM app_settings WHERE key='migration.r26_1_ext_source_id_md5_v1'", []).unwrap();
            conn.execute(
                "INSERT INTO external_repos (id, name, format, url, enabled, item_count, added_at) VALUES (?1, 'Cinemeta', 'Stremio', 'https://example.invalid/manifest.json', 1, 1, '2027-01-01')",
                params![format!("stremio:{st_key}")],
            ).unwrap();
            conn.execute(
                "INSERT INTO external_repos (id, name, format, url, enabled, item_count, added_at) VALUES (?1, 'CS Repo', 'CloudStream', ?2, 1, 1, '2027-01-01')",
                params![cs_repo_old, cs_url],
            ).unwrap();
            conn.execute(
                "INSERT INTO external_repos (id, name, format, url, enabled, item_count, added_at) VALUES (?1, 'NV Repo', 'Nuvio JS', ?2, 1, 1, '2027-01-01')",
                params![nv_repo_old, nv_url],
            ).unwrap();
            conn.execute(
                "INSERT INTO installed_external_plugins (id, repo_id, format, internal_name, name, version, source_url, source_id, installed_at) VALUES (?1, ?2, 'CloudStream', 'MyCs3', 'MyCs3', '1', 'https://example.invalid/a.cs3', ?3, '2027-01-01')",
                params![cs_pid_old, cs_repo_old, cs_old],
            ).unwrap();
            // Seed a conflicting row occupying nv_new in library_items to confirm conflict guard never clobbers!
            conn.execute(
                "INSERT INTO installed_external_plugins (id, repo_id, format, internal_name, name, version, source_url, source_id, installed_at) VALUES ('nv:conflict', ?1, 'Nuvio JS', 'MyProvider', 'MyProvider', '1', 'https://example.invalid/p.js', ?2, '2027-01-01')",
                params![nv_repo_old, nv_old],
            ).unwrap();
            conn.execute(
                "INSERT INTO library_items (stable_id, content_type, source_id, url, title, category, favorite, chapters_read, chapters_total, updated_at) VALUES ('lib-conflict', 'streaming', ?1, 'https://example.invalid/conflict', 'Conflict', 'Default', 1, 0, 1, '2027-01-01')",
                params![nv_new],
            ).unwrap();
            conn.execute(
                "INSERT INTO external_repo_catalog_cache (id, repo_id, format, internal_name, name, version, url, source_id, updated_at) VALUES (?1, ?2, 'CloudStream', 'MyCs3', 'MyCs3', '1', 'https://example.invalid/a.cs3', ?3, '2027-01-01')",
                params![cs_pid_old, cs_repo_old, cs_old],
            ).unwrap();
            conn.execute(
                "INSERT INTO library_items (stable_id, content_type, source_id, url, title, category, favorite, chapters_read, chapters_total, updated_at) VALUES ('lib-st', 'streaming', ?1, 'stremio://tt123', 'Movie', 'Default', 1, 0, 1, '2027-01-01')",
                params![st_old],
            ).unwrap();
            conn.execute(
                "INSERT INTO library_items (stable_id, content_type, source_id, url, title, category, favorite, chapters_read, chapters_total, updated_at) VALUES ('lib-manga', 'manga', 42, '/m/1', 'Manga', 'Default', 1, 2, 10, '2027-01-01')",
                [],
            ).unwrap();
            conn.execute(
                "INSERT INTO reading_history (content_type, manga_title, manga_url, chapter_name, chapter_url, source_pkg, source_id, read_at) VALUES ('streaming', 'Movie', 'stremio://tt123', 'Play', 'stremio://tt123/p', 'stremio', ?1, '2027-01-01')",
                params![st_old.to_string()],
            ).unwrap();
            conn.execute(
                "INSERT INTO library_updates (id, content_type, source_id, work_url, work_title, chapter_url, chapter_name, fetched_at) VALUES ('u1', 'streaming', ?1, 'w', 'W', 'c', 'Ep 1', '2027-01-01')",
                params![cs_old],
            ).unwrap();
            conn.execute(
                "INSERT INTO download_queue (id, media_type, source_id, updated_at) VALUES ('d1', 'streaming', ?1, '2027-01-01')",
                params![cs_old.to_string()],
            ).unwrap();
            conn.execute(
                "INSERT INTO app_settings (key, value_json) VALUES ('src.pinned.streaming', ?1)",
                params![serde_json::to_string(&vec![cs_pid_old.clone(), st_old.to_string()]).unwrap()],
            ).unwrap();
            conn.execute(
                "INSERT INTO app_settings (key, value_json) VALUES ('feed.savedSearches', ?1)",
                params![serde_json::json!([{"id":"s1","mediaType":"streaming","sourceId": cs_old.to_string()}]).to_string()],
            ).unwrap();
        }

        // Run migration
        let r1 = db.migrate_external_source_ids_sha256_to_md5().unwrap();
        assert!(!r1.skipped);
        assert!(r1.repos_updated >= 1);
        assert!(r1.plugins_updated >= 1);
        assert!(r1.library_updated >= 1);
        assert!(r1.history_updated >= 1);
        assert!(r1.updates_updated >= 1);
        assert!(r1.downloads_updated >= 1);
        assert!(r1.settings_updated >= 2);
        assert!(r1.conflicts.iter().any(|c| c.contains(&nv_new.to_string())), "expected conflict detection on nv_new: {:?}", r1.conflicts);

        // Verify exact migrated values & untouched Manga + conflicting row
        {
            let conn = db.conn.lock().unwrap();
            let lib_st: i64 = conn.query_row("SELECT source_id FROM library_items WHERE stable_id='lib-st'", [], |r| r.get(0)).unwrap();
            assert_eq!(lib_st, st_new);
            let lib_manga: i64 = conn.query_row("SELECT source_id FROM library_items WHERE stable_id='lib-manga'", [], |r| r.get(0)).unwrap();
            assert_eq!(lib_manga, 42);
            let hist_st: String = conn.query_row("SELECT source_id FROM reading_history LIMIT 1", [], |r| r.get(0)).unwrap();
            assert_eq!(hist_st, st_new.to_string());
            let upd_cs: i64 = conn.query_row("SELECT source_id FROM library_updates WHERE id='u1'", [], |r| r.get(0)).unwrap();
            assert_eq!(upd_cs, cs_new);
            let dl_cs: String = conn.query_row("SELECT source_id FROM download_queue WHERE id='d1'", [], |r| r.get(0)).unwrap();
            assert_eq!(dl_cs, cs_new.to_string());
            let inst_cs: (String, i64) = conn.query_row("SELECT id, source_id FROM installed_external_plugins WHERE internal_name='MyCs3'", [], |r| Ok((r.get(0)?, r.get(1)?))).unwrap();
            assert_eq!(inst_cs, (cs_pid_new.clone(), cs_new));
            let conflict_nv: i64 = conn.query_row("SELECT source_id FROM installed_external_plugins WHERE id='nv:conflict'", [], |r| r.get(0)).unwrap();
            assert_eq!(conflict_nv, nv_old, "conflicting legacy row must NOT be clobbered");
        }

        // Settings remapped & alias map preserved across reset
        let pinned = db.get_setting("src.pinned.streaming").unwrap().unwrap();
        assert!(pinned.contains(&cs_pid_new) && pinned.contains(&st_new.to_string()));
        let saved = db.get_setting("feed.savedSearches").unwrap().unwrap();
        assert!(saved.contains(&cs_new.to_string()));
        let _ = db.reset_app_settings_to_defaults().unwrap();
        assert_eq!(db.get_setting("migration.r26_1_ext_source_id_md5_v1").unwrap().as_deref(), Some("true"));
        assert!(db.get_setting("migration.r26_1_ext_source_id_alias_map").unwrap().is_some());

        // Re-running and reopening is strictly idempotent
        let r2 = db.migrate_external_source_ids_sha256_to_md5().unwrap();
        assert!(r2.skipped);
        drop(db);
        let reopened = AppDb::open(&db_path).unwrap();
        assert_eq!(reopened.get_setting("migration.r26_1_ext_source_id_md5_v1").unwrap().as_deref(), Some("true"));
    }

    #[test]
    fn r23_1_has_custom_cover_protects_custom_and_clears_on_reset() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("r23_1_cover.db");
        let db = AppDb::open(&db_path).unwrap();
        let base = LibraryItemDto {
            stable_id: "manga:1:/m/solo".into(),
            content_type: "manga".into(),
            source_id: 1,
            url: "/m/solo".into(),
            title: "Solo".into(),
            author: None,
            cover_url: Some("https://cdn.example/cat_small.jpg".into()),
            original_cover_url: Some("https://cdn.example/cat_small.jpg".into()),
            category: "Default".into(),
            favorite: true,
            chapters_read: 0,
            chapters_total: 10,
            updated_at: "2027-01-01T00:00:00Z".into(),
        };
        db.upsert_library_item(&base).unwrap();
        assert!(!db.is_custom_cover(&base.stable_id));

        // Source upgrade works when has_custom_cover == 0
        let up = db
            .upgrade_library_item_source_cover(&base.stable_id, "noxcover://abcd", Some("https://cdn.example/det_hd.jpg"))
            .unwrap()
            .unwrap();
        assert_eq!(up.cover_url.as_deref(), Some("noxcover://abcd"));
        assert_eq!(up.original_cover_url.as_deref(), Some("https://cdn.example/det_hd.jpg"));

        // Setting custom cover marks has_custom_cover = 1
        db.update_library_item_cover(&base.stable_id, "noxcover://deadbeef").unwrap();
        assert!(db.is_custom_cover(&base.stable_id));
        assert!(db.list_custom_cover_ids().unwrap().contains(&base.stable_id));

        // upsert_library_item & upgrade_library_item_source_cover must NOT overwrite custom cover
        let mut stale = base.clone();
        stale.cover_url = Some("https://cdn.example/other.jpg".into());
        db.upsert_library_item(&stale).unwrap();
        assert!(db
            .upgrade_library_item_source_cover(&base.stable_id, "noxcover://9999", Some("https://cdn.example/new.jpg"))
            .unwrap()
            .is_none());
        drop(db);

        // Reopen preserves has_custom_cover & custom cover_url
        let reopened = AppDb::open(&db_path).unwrap();
        assert!(reopened.is_custom_cover(&base.stable_id));
        let item = reopened.list_library_items(Some("manga")).unwrap().remove(0);
        assert_eq!(item.cover_url.as_deref(), Some("noxcover://deadbeef"));
        assert_eq!(item.original_cover_url.as_deref(), Some("https://cdn.example/det_hd.jpg"));

        // Reset restores original_cover_url and clears has_custom_cover
        let reset = reopened.reset_library_item_cover(&base.stable_id).unwrap();
        assert_eq!(reset.cover_url.as_deref(), Some("https://cdn.example/det_hd.jpg"));
        assert!(!reopened.is_custom_cover(&base.stable_id));
    }

    #[test]
    fn r28_21_migrate_legacy_novel_source_ids_prefers_repo_catalog_cache_and_remaps_library() {
        let dir = tempfile::tempdir().unwrap();
        let db = AppDb::open(&dir.path().join("r28_21.db")).unwrap();
        let raw_pt_id = crate::repo::compute_novel_source_id("novelmania", "Português");
        let wrong_canon_id = crate::repo::compute_novel_source_id("novelmania", "pt-BR");
        assert_ne!(raw_pt_id, wrong_canon_id);

        let cat_json = serde_json::json!({
            "extensions": [{
                "pkgName": "novel.novelmania",
                "sources": [{ "id": raw_pt_id.to_string(), "lang": "pt-BR" }]
            }]
        })
        .to_string();
        db.save_repo_catalog_cache("https://example.org/index.pb", "novel", &cat_json)
            .unwrap();

        let legacy_sources = serde_json::json!([{
            "id": "novel:novelmania",
            "name": "Novel Mania",
            "lang": "pt-BR",
            "baseUrl": "https://novelmania.com.br"
        }])
        .to_string();
        {
            let conn = db.conn.lock().unwrap();
            conn.execute(
                "INSERT INTO installed_extensions (pkg_name, name, version_name, version_code, apk_sha256, trust_origin, jar_path, ext_class, repo_url, sources_json, installed_at, media_type)
                 VALUES ('novel.novelmania', 'Novel Mania', '1.0.0', 1, 'deadbeef', 'official', '', 'novel-js', 'https://example.org/index.pb', ?1, '2027-01-01T00:00:00Z', 'novel')",
                params![legacy_sources],
            )
            .unwrap();
            conn.execute(
                "INSERT INTO library_items (stable_id, content_type, source_id, url, title, category, favorite, chapters_read, chapters_total, updated_at)
                 VALUES ('novel:legacy:1', 'novel', ?1, '/novels/1', 'Obra Teste', 'Default', 1, 0, 5, '2027-01-01T00:00:00Z')",
                params![wrong_canon_id],
            )
            .unwrap();
        }

        let updated = db.migrate_legacy_novel_source_ids().unwrap();
        assert_eq!(updated, 1);

        let conn = db.conn.lock().unwrap();
        let new_json: String = conn
            .query_row(
                "SELECT sources_json FROM installed_extensions WHERE pkg_name = 'novel.novelmania'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        let parsed: Vec<RepoSource> = serde_json::from_str(&new_json).unwrap();
        assert_eq!(parsed[0].id, raw_pt_id.to_string());
        let lib_sid: i64 = conn
            .query_row(
                "SELECT source_id FROM library_items WHERE stable_id = 'novel:legacy:1'",
                [],
                |r| r.get(0),
            )
            .unwrap();
        assert_eq!(lib_sid, raw_pt_id);
    }

    #[test]
    fn r24_migrates_missing_has_custom_cover_on_v6_db_before_upsert() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("legacy_v6_no_cover_cols.db");
        {
            let conn = Connection::open(&db_path).unwrap();
            conn.execute_batch(
                "CREATE TABLE library_items (
                    stable_id TEXT PRIMARY KEY,
                    content_type TEXT NOT NULL,
                    source_id INTEGER NOT NULL,
                    url TEXT NOT NULL,
                    title TEXT NOT NULL,
                    author TEXT,
                    cover_url TEXT,
                    category TEXT NOT NULL DEFAULT 'Default',
                    favorite INTEGER NOT NULL DEFAULT 1,
                    chapters_read INTEGER NOT NULL DEFAULT 0,
                    chapters_total INTEGER NOT NULL DEFAULT 0,
                    updated_at TEXT NOT NULL
                );
                PRAGMA user_version = 6;",
            )
            .unwrap();
        }
        let db = AppDb::open(&db_path).unwrap();
        let item = LibraryItemDto {
            stable_id: "streaming:stremio:com.nox.lab.full:lab_series_01".to_string(),
            content_type: "streaming".to_string(),
            source_id: nox_core_external::compute_external_source_id(
                nox_core_external::ExternalRepoFormat::Stremio,
                "stremio:com.nox.lab.full",
            ),
            url: "stremio://com.nox.lab.full/series/lab_series_01".to_string(),
            title: "Série Controle Temporada Zero".to_string(),
            author: Some("Lab Full".to_string()),
            cover_url: Some("https://example.invalid/poster.png".to_string()),
            original_cover_url: Some("https://example.invalid/poster.png".to_string()),
            category: "Default".to_string(),
            favorite: true,
            chapters_read: 0,
            chapters_total: 102,
            updated_at: "2027-01-02T09:55:00Z".to_string(),
        };
        db.upsert_library_item(&item).expect("upsert must succeed after idempotent v6 migration");
        let items = db.list_library_items(Some("streaming")).unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].content_type, "streaming");
    }

    #[test]
    fn r28_23_migrates_missing_has_custom_cover_on_v6_db_novel_md5() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("legacy_v6_novel.db");
        {
            let conn = Connection::open(&db_path).unwrap();
            conn.execute_batch(
                "CREATE TABLE library_items (
                    stable_id TEXT PRIMARY KEY,
                    content_type TEXT NOT NULL,
                    source_id INTEGER NOT NULL,
                    url TEXT NOT NULL,
                    title TEXT NOT NULL,
                    author TEXT,
                    cover_url TEXT,
                    category TEXT NOT NULL DEFAULT 'Default',
                    favorite INTEGER NOT NULL DEFAULT 1,
                    chapters_read INTEGER NOT NULL DEFAULT 0,
                    chapters_total INTEGER NOT NULL DEFAULT 0,
                    updated_at TEXT NOT NULL
                );
                INSERT INTO library_items (stable_id, content_type, source_id, url, title, category, favorite, chapters_read, chapters_total, updated_at)
                VALUES ('novel:3:/n1', 'novel', 3, '/n1', 'Legada', 'Default', 1, 0, 1, '2026-01-01T00:00:00Z');
                PRAGMA user_version = 6;",
            )
            .unwrap();
        }
        let db = AppDb::open(&db_path).unwrap();
        let md5_sid: i64 = 5418490971450929680;
        let item = LibraryItemDto {
            stable_id: format!("novel:{md5_sid}:/novels/r28-windows-md5"),
            content_type: "novel".to_string(),
            source_id: md5_sid,
            url: "/novels/r28-windows-md5".to_string(),
            title: "Novel Mania R28".to_string(),
            author: Some("QA R28".to_string()),
            cover_url: Some("https://novelmania.com.br/cover.jpg".to_string()),
            original_cover_url: Some("https://novelmania.com.br/cover.jpg".to_string()),
            category: "Default".to_string(),
            favorite: true,
            chapters_read: 0,
            chapters_total: 6,
            updated_at: "2027-01-02T13:20:00Z".to_string(),
        };
        db.upsert_library_item(&item).expect("novel upsert must succeed on migrated v6 db");
        let items = db.list_library_items(Some("novel")).unwrap();
        assert!(items.iter().any(|i| i.stable_id == item.stable_id && i.source_id == md5_sid));
    }

    #[test]
    fn r281_sync_library_work_chapters_seed_diff_and_idempotency() {
        let dir = tempfile::tempdir().unwrap();
        let db_path = dir.path().join("r281_chapters.db");
        let stable_id = "novel:42:/novels/r281";
        let work_url = "/novels/r281";

        let ch = |u: &str, n: &str| LibraryChapterRef {
            url: u.to_string(),
            name: n.to_string(),
        };

        {
            let db = AppDb::open(&db_path).unwrap();
            let item = LibraryItemDto {
                stable_id: stable_id.to_string(),
                content_type: "novel".to_string(),
                source_id: 42,
                url: work_url.to_string(),
                title: "R28.1 Novel".to_string(),
                author: Some("Autor".to_string()),
                cover_url: Some("https://example.com/c.jpg".to_string()),
                original_cover_url: Some("https://example.com/c.jpg".to_string()),
                category: "Favoritas".to_string(),
                favorite: true,
                chapters_read: 1,
                chapters_total: 0,
                updated_at: "2027-01-01T00:00:00Z".to_string(),
            };
            db.upsert_library_item(&item).unwrap();

            // (a) Initial seed must NOT generate updates, must preserve chapters_read/category,
            // and must preserve distinct URLs even when chapter titles repeat.
            let seed_res = db
                .sync_library_work_chapters(
                    stable_id,
                    "novel",
                    42,
                    "Fonte R28",
                    work_url,
                    "R28.1 Novel",
                    Some("https://example.com/c.jpg"),
                    &[
                        ch("/ch/1", "Capítulo Extra"),
                        ch("/ch/2", "Capítulo Extra"),
                        ch("/ch/1", "Capítulo Extra"), // duplicate URL ignored
                    ],
                    true,
                )
                .unwrap();
            assert_eq!(seed_res.new_count, 0);
            assert_eq!(seed_res.inserted_updates, 0);
            assert_eq!(seed_res.total_chapters, 2);
            assert_eq!(db.list_library_updates(None, None, false, false, 50, 0).unwrap().len(), 0);

            // (b) +2 new chapters generate exactly 2 updates and preserve chapters_read/category
            let diff_res = db
                .sync_library_work_chapters(
                    stable_id,
                    "novel",
                    42,
                    "Fonte R28",
                    work_url,
                    "R28.1 Novel",
                    Some("https://example.com/c.jpg"),
                    &[
                        ch("/ch/1", "Capítulo Extra"),
                        ch("/ch/2", "Capítulo Extra"),
                        ch("/ch/3", "Capítulo 3"),
                        ch("/ch/4", "Capítulo 4"),
                    ],
                    false,
                )
                .unwrap();
            assert_eq!(diff_res.new_count, 2);
            assert_eq!(diff_res.inserted_updates, 2);
            assert_eq!(diff_res.total_chapters, 4);

            let items = db.list_library_items(Some("novel")).unwrap();
            let saved = items.iter().find(|i| i.stable_id == stable_id).unwrap();
            assert_eq!(saved.chapters_total, 4);
            assert_eq!(saved.chapters_read, 1);
            assert_eq!(saved.category, "Favoritas");

            let updates = db.list_library_updates(None, None, false, false, 50, 0).unwrap();
            assert_eq!(updates.len(), 2);
            let id_ch3 = "novel:42:/ch/3".to_string();
            db.set_updates_read(&[id_ch3.clone()], true).unwrap();
            db.set_updates_bookmarked(&[id_ch3.clone()], true).unwrap();
            let before_ch3 = updates.iter().find(|u| u.id == id_ch3).unwrap().clone();

            // upsert_library_updates must NOT overwrite fetched_at on conflict
            let mut reheated = before_ch3.clone();
            reheated.fetched_at = "2099-01-01T00:00:00Z".to_string();
            reheated.chapter_name = "Capítulo 3 Revisado".to_string();
            db.upsert_library_updates(&[reheated]).unwrap();
            let after_upsert = db.list_library_updates(None, None, false, false, 50, 0).unwrap();
            let after_ch3 = after_upsert.iter().find(|u| u.id == id_ch3).unwrap();
            assert_eq!(after_ch3.fetched_at, before_ch3.fetched_at, "fetched_at must not be overwritten");
            assert_eq!(after_ch3.chapter_name, "Capítulo 3 Revisado");
            assert!(after_ch3.is_read);
            assert!(after_ch3.is_bookmarked);
        }

        // (e) Persistence after reopening SQLite file + (c) repeated refresh yields 0 new / 0 duplicates
        {
            let db = AppDb::open(&db_path).unwrap();
            let repeat = db
                .sync_library_work_chapters(
                    stable_id,
                    "novel",
                    42,
                    "Fonte R28",
                    work_url,
                    "R28.1 Novel",
                    Some("https://example.com/c.jpg"),
                    &[
                        ch("/ch/1", "Capítulo Extra"),
                        ch("/ch/2", "Capítulo Extra"),
                        ch("/ch/3", "Capítulo 3"),
                        ch("/ch/4", "Capítulo 4"),
                    ],
                    false,
                )
                .unwrap();
            assert_eq!(repeat.new_count, 0);
            assert_eq!(repeat.inserted_updates, 0);
            assert_eq!(repeat.total_chapters, 4);

            let updates = db.list_library_updates(None, None, false, false, 50, 0).unwrap();
            assert_eq!(updates.len(), 2);
            let ch3 = updates.iter().find(|u| u.id == "novel:42:/ch/3").unwrap();
            assert!(ch3.is_read);
            assert!(ch3.is_bookmarked);

            db.remove_library_item(stable_id).unwrap();
            let conn = db.conn.lock().unwrap();
            let left: i64 = conn
                .query_row(
                    "SELECT COUNT(*) FROM library_known_chapters WHERE stable_id = ?1",
                    params![stable_id],
                    |r| r.get(0),
                )
                .unwrap();
            assert_eq!(left, 0);
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HistoryPageDto {
    pub items: Vec<HistoryEntryDto>,
    pub total: i64,
    pub limit: i64,
    pub offset: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LibraryUpdateDto {
    pub id: String,
    pub content_type: String,
    pub source_id: i64,
    #[serde(default)]
    pub source_name: String,
    pub work_url: String,
    pub work_title: String,
    pub chapter_url: String,
    pub chapter_name: String,
    #[serde(default)]
    pub cover_url: Option<String>,
    pub fetched_at: String,
    #[serde(default)]
    pub is_read: bool,
    #[serde(default)]
    pub is_bookmarked: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LibraryChapterRef {
    pub url: String,
    pub name: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncLibraryChaptersResult {
    pub new_count: usize,
    pub total_chapters: usize,
    pub inserted_updates: usize,
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExternalSourceMigrationReport {
    pub skipped: bool,
    pub repos_updated: usize,
    pub plugins_updated: usize,
    pub cache_updated: usize,
    pub library_updated: usize,
    pub history_updated: usize,
    pub updates_updated: usize,
    pub downloads_updated: usize,
    pub settings_updated: usize,
    pub conflicts: Vec<String>,
}
