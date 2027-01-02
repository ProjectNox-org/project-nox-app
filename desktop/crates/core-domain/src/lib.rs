pub mod natural_sort;
pub mod paths;
pub use natural_sort::natural_cmp;

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use url::Url;

/// Strict top-level media separation. Manga, Anime, and Light Novel of the same
/// franchise never merge into the same work identity or category bucket.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ContentType {
    Manga,
    Anime,
    Novel,
    Streaming,
}

impl ContentType {
    pub fn as_str(&self) -> &'static str {
        match self {
            ContentType::Manga => "manga",
            ContentType::Anime => "anime",
            ContentType::Novel => "novel",
            ContentType::Streaming => "streaming",
        }
    }
}

/// Deterministic work key shared identically between Android, Linux, Windows, and future Web.
#[derive(Debug, Clone, PartialEq, Eq, Hash, PartialOrd, Ord, Serialize, Deserialize)]
pub struct WorkKey {
    pub content_type: ContentType,
    pub source_id: i64,
    pub normalized_url: String,
}

impl WorkKey {
    pub fn new(content_type: ContentType, source_id: i64, raw_url: &str) -> Self {
        Self {
            content_type,
            source_id,
            normalized_url: normalize_relative_or_abs_url(raw_url),
        }
    }

    pub fn stable_id(&self) -> String {
        let mut hasher = Sha256::new();
        hasher.update(self.content_type.as_str().as_bytes());
        hasher.update(b":");
        hasher.update(self.source_id.to_be_bytes());
        hasher.update(b":");
        hasher.update(self.normalized_url.as_bytes());
        hex::encode(&hasher.finalize()[..16])
    }
}

/// Normalizes a work/chapter URL consistently without stripping meaningful path/query identity.
pub fn normalize_relative_or_abs_url(raw: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return String::new();
    }
    if let Ok(mut parsed) = Url::parse(trimmed) {
        parsed.set_fragment(None);
        let host = parsed.host_str().unwrap_or("").to_lowercase();
        let path = parsed.path().trim_end_matches('/');
        let path = if path.is_empty() { "/" } else { path };
        let mut out = format!("{}://{}{}", parsed.scheme().to_lowercase(), host, path);
        if let Some(port) = parsed.port() {
            out.push_str(&format!(":{port}"));
        }
        if let Some(q) = parsed.query() {
            out.push('?');
            out.push_str(q);
        }
        return out;
    }
    let no_frag = trimmed.split('#').next().unwrap_or(trimmed);
    let normalized = no_frag.trim_end_matches('/');
    if normalized.is_empty() {
        "/".to_string()
    } else {
        normalized.to_string()
    }
}

/// Canonical duplicate-detection key scoped by ContentType (never merges across types).
pub fn normalize_title_for_dedup(title: &str) -> String {
    title
        .to_lowercase()
        .chars()
        .filter(|c| c.is_alphanumeric() || c.is_whitespace())
        .collect::<String>()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
}

/// Logical version vector metadata for conflict-free incremental sync.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RevisionMeta {
    pub lamport: u64,
    pub updated_at_ms: i64,
    pub updated_by_device: String,
    pub deleted: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct WorkRecord {
    pub key: WorkKey,
    pub title: String,
    pub author: Option<String>,
    pub artist: Option<String>,
    pub description: Option<String>,
    pub cover_url: Option<String>,
    pub custom_cover_ref: Option<String>,
    pub status: i32,
    pub favorite: bool,
    pub category_ids: Vec<String>,
    pub genres: Vec<String>,
    pub source_name: String,
    pub source_lang: String,
    pub revision: RevisionMeta,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CategoryRecord {
    pub id: String,
    pub content_type: ContentType,
    pub name: String,
    pub sort_order: i32,
    pub flags: i64,
    pub revision: RevisionMeta,
}

/// Semantic reading position for Light Novels so reflow across phone/desktop window widths
/// preserves the exact paragraph and character anchor instead of a fragile page index.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct NovelSemanticPosition {
    pub chapter_anchor: String,
    pub paragraph_index: u32,
    pub char_offset: u32,
}

/// Explicit progress update distinguishing an intentional "mark as unread" reset
/// from a normal forward/backward reading progress update.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ReadStateChange {
    ProgressUpdate,
    ExplicitMarkRead,
    ExplicitMarkUnreadReset,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ChapterOrEpisodeProgress {
    pub work_key: WorkKey,
    pub item_url: String,
    pub name: String,
    pub number: f32,
    pub scanlator: Option<String>,
    pub read_or_watched: bool,
    pub bookmark: bool,
    pub last_page_or_ms: i64,
    pub total_pages_or_ms: i64,
    pub novel_pos: Option<NovelSemanticPosition>,
    pub change_kind: ReadStateChange,
    pub last_read_at_ms: i64,
    pub revision: RevisionMeta,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct HistoryRecord {
    pub work_key: WorkKey,
    pub item_url: String,
    pub seen_at_ms: i64,
    pub duration_ms: i64,
    pub revision: RevisionMeta,
}

/// Idempotent gamification XP event. Reading offline and re-syncing never duplicates XP.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct XpEvent {
    pub event_id: String,
    pub kind: String,
    pub delta_xp: i32,
    pub occurred_at_ms: i64,
    pub device_id: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct RepoRef {
    pub id: String,
    pub name: String,
    pub format: String,
    pub url: String,
    pub enabled: bool,
    pub revision: RevisionMeta,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ExtensionRef {
    pub pkg_name: String,
    pub content_type: ContentType,
    pub source_ids: Vec<i64>,
    pub repo_url: String,
    pub version_name: String,
    pub enabled: bool,
    pub revision: RevisionMeta,
}

/// Allowed cross-device non-secret preferences. Platform-specific paths, hardware toggles,
/// and ALL credentials/tokens are strictly excluded.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize, Default)]
pub struct SharedPreferencesPatch {
    pub entries: BTreeMap<String, serde_json::Value>,
    pub revision: Option<RevisionMeta>,
}

const FORBIDDEN_SECRET_KEYS: &[&str] = &[
    "token",
    "secret",
    "password",
    "passwd",
    "apikey",
    "api_key",
    "api_hash",
    "apihash",
    "oauth",
    "credential",
    "cookie",
    "authorization",
    "private_key",
    "keystore",
    "telegram_session",
    "tdlib_session",
    "tdlib_key",
    "tdlib_hash",
    "tdlib_phone",
    "sync_identity_key",
    "sig=",
    "x-amz-signature",
    "access_key",
    "server_key",
    "discord_accounts",
    "nox_discord_accounts",
    "telegram_chat_id",
    "chat_id",
    "bot_token",
    "session_key",
];

pub fn is_forbidden_secret_key(key: &str) -> bool {
    let lower = key.trim().to_lowercase();
    if FORBIDDEN_SECRET_KEYS.iter().any(|pat| lower.contains(pat)) {
        return true;
    }
    if lower.starts_with("tr_") && lower.ends_with("_key") {
        return true;
    }
    if lower.ends_with("_hash")
        && (lower.starts_with("tdlib")
            || lower.starts_with("api")
            || lower.starts_with("telegram")
            || lower.contains("_api_hash")
            || lower.contains(".api_hash")
            || lower.contains("_tdlib_hash")
            || lower.contains(".tdlib_hash")
            || lower.contains("_telegram_hash")
            || lower.contains(".telegram_hash"))
    {
        return true;
    }
    false
}

/// Sanitizes a repository URL before persisting or syncing across devices.
/// Strips query parameters containing signed tokens/secrets and rejects embedded userinfo.
pub fn sanitize_repo_url(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    let mut parsed = Url::parse(trimmed).ok()?;
    if !parsed.username().is_empty() || parsed.password().is_some() {
        return None;
    }
    if parsed.scheme() != "https" && parsed.scheme() != "http" {
        return None;
    }
    if let Some(q) = parsed.query() {
        let kept: Vec<String> = q
            .split('&')
            .filter(|kv| {
                let k = kv.split('=').next().unwrap_or("").to_lowercase();
                !is_forbidden_secret_key(&k) && k != "expires" && k != "signature" && k != "sig"
            })
            .map(|s| s.to_string())
            .collect();
        if kept.is_empty() {
            parsed.set_query(None);
        } else {
            parsed.set_query(Some(&kept.join("&")));
        }
    }
    parsed.set_fragment(None);
    Some(parsed.to_string())
}

/// Filters a preference map so secrets can never cross Nox Sync boundaries.
pub fn sanitize_shared_prefs(input: &BTreeMap<String, serde_json::Value>) -> BTreeMap<String, serde_json::Value> {
    input
        .iter()
        .filter(|(k, _)| !is_forbidden_secret_key(k))
        .map(|(k, v)| (k.clone(), v.clone()))
        .collect()
}

/// Library-level summary sent before ANY destructive write during First Sync bilateral modal.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LibrarySummary {
    pub device_id: String,
    pub display_name: String,
    pub revision_digest: String,
    pub manga_count: u64,
    pub anime_count: u64,
    pub novel_count: u64,
    #[serde(default)]
    pub streaming_count: u64,
    pub category_count: u64,
    pub progress_count: u64,
    pub history_count: u64,
    pub xp_event_count: u64,
    pub repo_count: u64,
}

fn default_true() -> bool {
    true
}

/// Granular per-category sync selection shared across Android, Linux, and Windows.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SyncCategorySelection {
    #[serde(default = "default_true")]
    pub library: bool,
    #[serde(default = "default_true")]
    pub categories: bool,
    #[serde(default = "default_true")]
    pub progress: bool,
    #[serde(default = "default_true")]
    pub history: bool,
    #[serde(default = "default_true")]
    pub profile_xp: bool,
    #[serde(default = "default_true")]
    pub repos_extensions: bool,
    #[serde(default = "default_true")]
    pub preferences: bool,
    #[serde(default = "default_true")]
    pub source_prefs: bool,
    #[serde(default = "default_true")]
    pub trackers: bool,
    #[serde(default = "default_true")]
    pub media_assets: bool,
    #[serde(default = "default_true")]
    pub progress_manga: bool,
    #[serde(default = "default_true")]
    pub progress_anime: bool,
    #[serde(default = "default_true")]
    pub progress_novel: bool,
    #[serde(default = "default_true")]
    pub achievements_xp: bool,
    #[serde(default = "default_true")]
    pub appearance_theme: bool,
    #[serde(default = "default_true")]
    pub accent_colors: bool,
    #[serde(default = "default_true")]
    pub reader_prefs: bool,
    #[serde(default = "default_true")]
    pub player_prefs: bool,
    #[serde(default = "default_true")]
    pub feed_saved_searches: bool,
    #[serde(default)]
    pub downloads: bool,
}

impl Default for SyncCategorySelection {
    fn default() -> Self {
        Self {
            library: true,
            categories: true,
            progress: true,
            history: true,
            profile_xp: true,
            repos_extensions: true,
            preferences: true,
            source_prefs: true,
            trackers: true,
            media_assets: true,
            progress_manga: true,
            progress_anime: true,
            progress_novel: true,
            achievements_xp: true,
            appearance_theme: true,
            accent_colors: true,
            reader_prefs: true,
            player_prefs: true,
            feed_saved_searches: true,
            downloads: false,
        }
    }
}

/// Syncable non-secret user profile showcase metadata + relative asset refs.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize, Default)]
pub struct ProfileSyncPayload {
    pub nickname: String,
    #[serde(default)]
    pub bio: String,
    #[serde(default)]
    pub avatar_rel_path: Option<String>,
    #[serde(default)]
    pub banner_rel_path: Option<String>,
    #[serde(default)]
    pub wallpaper_rel_path: Option<String>,
    #[serde(default)]
    pub privacy_hide_nsfw: bool,
    #[serde(default)]
    pub updated_at_ms: i64,
    #[serde(default)]
    pub featured_achievements: Vec<String>,
    #[serde(default = "default_true")]
    pub show_name: bool,
    #[serde(default = "default_true")]
    pub show_bio: bool,
    #[serde(default = "default_true")]
    pub show_avatar: bool,
    #[serde(default = "default_true")]
    pub show_stats: bool,
    #[serde(default = "default_true")]
    pub show_level_xp: bool,
    #[serde(default = "default_true")]
    pub show_achievements: bool,
    #[serde(default = "default_true")]
    pub gamification_enabled: bool,
    #[serde(default)]
    pub longest_streak: i64,
    #[serde(default)]
    pub unlocked_at: BTreeMap<String, i64>,
    /// Names only (e.g. ["anilist", "mal"]) so peers can offer 1-click official reconnect. NEVER secrets!
    #[serde(default)]
    pub connected_services_hint: Vec<String>,
}

/// Syncable non-secret per-source preference (strictly excluding cookies/tokens).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SourcePrefRecord {
    pub source_pkg: String,
    pub content_type: ContentType,
    pub key: String,
    pub value_json: String,
    pub revision: RevisionMeta,
}

/// Syncable external tracker linkage (AniList, MAL, Kitsu, etc. — zero auth tokens).
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct WorkTrackerRecord {
    pub work_key: WorkKey,
    pub service_id: String,
    pub remote_id: String,
    pub remote_title: String,
    pub status: String,
    pub progress: i64,
    pub total_units: i64,
    pub score: f64,
    #[serde(default)]
    pub started_at: String,
    #[serde(default)]
    pub finished_at: String,
    pub revision: RevisionMeta,
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn homonymous_works_never_collide_across_content_types() {
        let m = WorkKey::new(ContentType::Manga, 12345, "https://example.org/work/1/");
        let a = WorkKey::new(ContentType::Anime, 12345, "https://example.org/work/1");
        let n = WorkKey::new(ContentType::Novel, 12345, "https://example.org/work/1#top");
        let s = WorkKey::new(ContentType::Streaming, 12345, "https://example.org/work/1");
        assert_ne!(m.stable_id(), a.stable_id());
        assert_ne!(a.stable_id(), n.stable_id());
        assert_ne!(m.stable_id(), n.stable_id());
        assert_ne!(s.stable_id(), m.stable_id());
        assert_ne!(s.stable_id(), a.stable_id());
        assert_ne!(s.stable_id(), n.stable_id());
        assert_eq!(m.normalized_url, a.normalized_url);
        assert_eq!(a.normalized_url, n.normalized_url);
        assert_eq!(s.normalized_url, m.normalized_url);
        assert_eq!(serde_json::to_string(&ContentType::Streaming).unwrap(), "\"streaming\"");
        assert_eq!(serde_json::from_str::<ContentType>("\"streaming\"").unwrap(), ContentType::Streaming);
        let legacy_summary: LibrarySummary = serde_json::from_str(
            r#"{"device_id":"d","display_name":"n","revision_digest":"r","manga_count":1,"anime_count":2,"novel_count":3,"category_count":4,"progress_count":5,"history_count":6,"xp_event_count":7,"repo_count":8}"#,
        )
        .unwrap();
        assert_eq!(legacy_summary.streaming_count, 0);
    }

    #[test]
    fn repo_url_and_prefs_strip_all_secrets() {
        assert_eq!(sanitize_repo_url("https://user:pass@example.org/index.min.json"), None);
        let cleaned = sanitize_repo_url("https://example.org/repo.json?lang=pt&token=secret123&sig=abc").unwrap();
        assert!(!cleaned.contains("secret123"));
        assert!(!cleaned.contains("sig="));
        assert!(cleaned.contains("lang=pt"));

        let mut prefs = BTreeMap::new();
        prefs.insert("theme".to_string(), serde_json::json!("obsidian_purple"));
        prefs.insert("openrouter_api_key".to_string(), serde_json::json!("sk-or-xxx"));
        prefs.insert("telegram_session".to_string(), serde_json::json!("secret"));
        prefs.insert("sync_identity_key".to_string(), serde_json::json!("hex"));
        let safe = sanitize_shared_prefs(&prefs);
        assert_eq!(safe.len(), 1);
        assert_eq!(safe.get("theme"), Some(&serde_json::json!("obsidian_purple")));
    }

    #[test]
    fn dedup_title_normalizes_consistently() {
        assert_eq!(
            normalize_title_for_dedup("  One-Piece:  Volume 1! "),
            "onepiece volume 1"
        );
    }

    #[test]
    fn secret_key_filter_blocks_secrets_and_preserves_model_prefs() {
        let blocked = [
            "openrouter_api_key",
            "tr_openai_key",
            "tr_gemini_key",
            "tr_anthropic_key",
            "telegram_session",
            "tdlib_api_hash",
            "tdlib_hash",
            "tdlib_session",
            "tdlib_key",
            "tdlib_phone",
            "telegram_hash",
            "ocr_pc_server_password",
            "sync_identity_key",
            "my_token",
            "service_passwd",
            "apiHash",
            "custom_secret",
            "oauth_state",
            // PR #108 parity keys
            "translation_grok_api_key",
            "ocr_space_api_key",
            "ocr_gemini_api_key",
            "ocr_google_vision_api_key",
            "ocr_azure_vision_api_key",
            "ocr_custom_api_key",
            "ocr_pc_server_key",
            "azure_translator_api_key",
            "deepseek_api_key",
            "libretranslate_api_key",
            "custom_openai_api_key",
            "pref_sync_webdav_password",
            "pref_sync_syncyomi_token",
            "pref_sync_s3_access_key",
            "pref_sync_s3_secret_key",
            "nox_discord_oauth_token",
            "nox_discord_accounts_v1",
            "discord_accounts",
            "pref_telegram_chat_id",
        ];
        for key in blocked {
            assert!(
                is_forbidden_secret_key(key),
                "expected secret key `{key}` to be blocked"
            );
        }

        let allowed = [
            "tr.openai_model",
            "tr.gemini_model",
            "tr.openRouterVisionModel",
            "tr.customOpenAiModel",
            "tr.openai_base_url",
            "tr.translationEngineModel",
            "tr.anthropic_model",
            "tr.grok_model",
            "tr.xai_model",
            "theme",
            "cover_hash",
            "image_hash",
        ];
        for key in allowed {
            assert!(
                !is_forbidden_secret_key(key),
                "expected non-secret pref `{key}` to be preserved"
            );
        }
    }
}
