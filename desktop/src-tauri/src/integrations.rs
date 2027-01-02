//! Desktop integrations:
//! - Discord Rich Presence via native local Unix IPC socket with strict NSFW shield.
//! - Universal `.tachibk` backup inspection/export with ZIP Slip protection.
//! - Encrypted local credential vault (Windows Credential Manager via `keyring` when on Windows,
//!   AES-256-GCM authenticated encryption with mode-`0600` master key on Linux — ZERO plaintext on disk!).

use aes_gcm::{
    aead::{Aead, KeyInit},
    Aes256Gcm, Nonce,
};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::io::Write;
use std::path::Path;

fn default_true() -> bool {
    true
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct DiscordActivityButton {
    pub label: String,
    pub url: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscordPresencePayload {
    pub state: String,
    pub details: String,
    pub is_nsfw: bool,
    pub shield_nsfw: bool,
    pub media_verb: String, // "Lendo" | "Assistindo" | "Navegando"
    #[serde(default = "default_true")]
    pub show_progress: bool,
    #[serde(default = "default_true")]
    pub show_cover: bool,
    #[serde(default = "default_true")]
    pub show_timestamp: bool,
    #[serde(default = "default_true")]
    pub show_buttons: bool,
    #[serde(default)]
    pub show_source: bool,
    #[serde(default)]
    pub source_name: Option<String>,
    #[serde(default)]
    pub activity_type: Option<u8>, // 0=Playing, 3=Watching
    #[serde(default)]
    pub buttons: Option<Vec<DiscordActivityButton>>,
    #[serde(default)]
    pub nsfw_protection_mode: Option<String>, // "HIDE_COMPLETELY" | "MASK_TITLE" | "SHOW_SAFE_LABEL"
    #[serde(default)]
    pub custom_message: Option<String>,
    #[serde(default = "default_true")]
    pub freeze_timer_on_pause: bool,
    #[serde(default)]
    pub is_paused: bool,
    #[serde(default)]
    pub start_timestamp: Option<i64>,
    #[serde(default)]
    pub end_timestamp: Option<i64>,
    #[serde(default)]
    pub cover_url: Option<String>,
    #[serde(default)]
    pub presence_style: Option<String>, // "NOX_SIGNATURE" | "MINIMAL" | "DETAILED"
    #[serde(default)]
    pub cover_backdrop_style: Option<String>, // "AMBIENT_BLUR" | "DARK_SOLID" | "PURPLE_GLOW"
    #[serde(default)]
    pub discord_username: Option<String>,
    #[serde(default)]
    pub discord_status: Option<i32>, // -1=DND, 0=Idle, 1=Online
    #[serde(default)]
    pub use_chapter_titles: bool,
    #[serde(default = "default_true")]
    pub show_title: bool,
    #[serde(default)]
    pub chapter_title: Option<String>,
    #[serde(default)]
    pub incognito_hidden: bool,
}

impl Default for DiscordPresencePayload {
    fn default() -> Self {
        Self {
            state: String::new(),
            details: String::new(),
            is_nsfw: false,
            shield_nsfw: true,
            media_verb: "Navegando".to_string(),
            show_progress: true,
            show_cover: true,
            show_timestamp: true,
            show_buttons: true,
            show_source: false,
            source_name: None,
            activity_type: None,
            buttons: None,
            nsfw_protection_mode: None,
            custom_message: None,
            freeze_timer_on_pause: true,
            is_paused: false,
            start_timestamp: None,
            end_timestamp: None,
            cover_url: None,
            presence_style: None,
            cover_backdrop_style: None,
            discord_username: None,
            discord_status: Some(1),
            use_chapter_titles: false,
            show_title: true,
            chapter_title: None,
            incognito_hidden: false,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SanitizedDiscordActivity {
    pub details: String,
    pub state: String,
    pub redacted: bool,
    #[serde(default)]
    pub hidden: bool,
    #[serde(default)]
    pub nsfw_mode_applied: String,
    #[serde(default)]
    pub large_image: Option<String>,
    #[serde(default)]
    pub small_image: Option<String>,
    #[serde(default)]
    pub small_text: Option<String>,
    #[serde(default)]
    pub activity_type: u8,
    #[serde(default)]
    pub buttons: Vec<DiscordActivityButton>,
    #[serde(default)]
    pub start_timestamp: Option<i64>,
    #[serde(default)]
    pub end_timestamp: Option<i64>,
    #[serde(default)]
    pub presence_style: String,
    #[serde(default)]
    pub cover_backdrop_style: String,
    #[serde(default)]
    pub discord_username: Option<String>,
    #[serde(default)]
    pub discord_status: i32,
    #[serde(default)]
    pub use_chapter_titles: bool,
    #[serde(default = "default_true")]
    pub show_title: bool,
    #[serde(default)]
    pub ipc_available: bool,
    #[serde(default)]
    pub ipc_connected: bool,
    #[serde(default)]
    pub ipc_ack: bool,
    #[serde(default)]
    pub ipc_user: Option<String>,
    #[serde(default)]
    pub ipc_error: Option<String>,
    #[serde(default)]
    pub ipc_status: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscordIpcStatusSnapshot {
    pub ipc_available: bool,
    pub ipc_connected: bool,
    pub ipc_user: Option<String>,
    pub ipc_error: Option<String>,
    pub ipc_status: String,
    pub app_id: String,
}

fn normalize_discord_status(raw: Option<i32>) -> i32 {
    match raw {
        Some(-1) => -1, // DND
        Some(0) => 0,   // Idle
        _ => 1,         // Online (default)
    }
}

fn normalize_presence_style(raw: Option<&str>) -> &'static str {
    match raw.unwrap_or("").trim().to_ascii_uppercase().as_str() {
        "MINIMAL" => "MINIMAL",
        "DETAILED" => "DETAILED",
        _ => "NOX_SIGNATURE",
    }
}

fn normalize_cover_backdrop_style(raw: Option<&str>) -> &'static str {
    match raw.unwrap_or("").trim().to_ascii_uppercase().as_str() {
        "DARK_SOLID" => "DARK_SOLID",
        "PURPLE_GLOW" => "PURPLE_GLOW",
        _ => "AMBIENT_BLUR",
    }
}

fn normalize_nsfw_mode(raw: Option<&str>) -> &'static str {
    match raw.unwrap_or("HIDE_COMPLETELY").trim().to_ascii_uppercase().as_str() {
        "MASK_TITLE" | "BLUR_COVER" => "MASK_TITLE",
        "SHOW_SAFE_LABEL" | "GENERIC_STATUS" | "GENERIC_SAFE" => "SHOW_SAFE_LABEL",
        _ => "HIDE_COMPLETELY",
    }
}

#[cfg(any(unix, windows))]
fn backdrop_label(style: &str) -> &'static str {
    match style {
        "DARK_SOLID" => "Project Nox • Preto sólido",
        "PURPLE_GLOW" => "Project Nox • Obsidian Purple",
        _ => "Project Nox • Desfoque ambiente",
    }
}

fn sanitize_text_field(raw: &str, max_chars: usize) -> String {
    let mut out = String::with_capacity(raw.len().min(max_chars * 4));
    let mut last_space = true;
    let mut count = 0usize;
    for ch in raw.chars() {
        if ch.is_control() || ch.is_whitespace() {
            if !last_space && count < max_chars {
                out.push(' ');
                count += 1;
                last_space = true;
            }
            continue;
        }
        if count >= max_chars {
            break;
        }
        out.push(ch);
        count += 1;
        last_space = false;
    }
    out.trim_end().to_string()
}

fn sanitize_custom_message(raw: Option<&str>) -> String {
    let Some(s) = raw else {
        return String::new();
    };
    let collapsed = sanitize_text_field(s, 256);
    if collapsed.is_empty() {
        return String::new();
    }
    let mut kept = Vec::new();
    for token in collapsed.split(' ') {
        let probe = token.trim_start_matches(|c: char| matches!(c, '(' | '[' | '{' | '<' | '"' | '\''));
        let lower = probe.to_ascii_lowercase();
        if lower.starts_with("http://")
            || lower.starts_with("https://")
            || lower.starts_with("discord://")
            || lower.starts_with("javascript:")
            || lower.starts_with("data:")
            || lower.starts_with("file://")
        {
            continue;
        }
        if let Some(after_at) = token.strip_prefix('@') {
            let word: String = after_at
                .chars()
                .take_while(|c| c.is_ascii_alphanumeric() || *c == '_')
                .collect();
            let wlow = word.to_ascii_lowercase();
            if wlow == "everyone" || wlow == "here" {
                kept.push(after_at.to_string());
                continue;
            }
        }
        kept.push(token.to_string());
    }
    sanitize_text_field(&kept.join(" "), 128)
}

fn is_private_or_local_cover_url(lower: &str) -> bool {
    if lower.starts_with("tg://")
        || lower.starts_with("telegram://")
        || lower.contains("tg_cloud")
        || lower.contains("telegram_cache")
        || lower.contains("api.telegram.org/file/bot")
        || lower.starts_with("nox-cover:")
        || lower.starts_with("asset:")
        || lower.starts_with("file:")
        || lower.starts_with("data:")
        || lower.starts_with("javascript:")
        || lower.starts_with("blob:")
    {
        return true;
    }
    if let Ok(parsed) = url::Url::parse(lower) {
        if let Some(host) = parsed.host_str() {
            let h = host.trim_start_matches('[').trim_end_matches(']');
            if h == "localhost"
                || h.ends_with(".localhost")
                || h == "127.0.0.1"
                || h == "::1"
                || h == "0.0.0.0"
                || h.starts_with("127.")
            {
                return true;
            }
        }
    }
    false
}

fn sanitize_cover_url(raw: Option<&str>) -> Option<String> {
    let s = raw?.trim();
    if s.is_empty() || s.chars().count() > 512 || s.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return None;
    }
    let lower = s.to_ascii_lowercase();
    if is_private_or_local_cover_url(&lower) {
        return None;
    }
    if lower.starts_with("https://") {
        return Some(s.to_string());
    }
    if lower.contains("://") || s.contains("..") {
        return None;
    }
    if s.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '.')) {
        Some(s.to_string())
    } else {
        None
    }
}

pub const NOX_OFFICIAL_LOGO_URL: &str =
    "https://raw.githubusercontent.com/ProjectNox-org/project-nox-app/main/app/src/main/res/drawable-nodpi/ic_nox_large.png";
pub const NOX_DOWNLOAD_URL: &str = "https://github.com/ProjectNox-org/project-nox-app";

fn normalize_unix_seconds(ts: i64) -> i64 {
    if ts > 10_000_000_000 {
        ts / 1000
    } else {
        ts
    }
}

fn sanitize_timestamps(p: &DiscordPresencePayload) -> (Option<i64>, Option<i64>) {
    if !p.show_timestamp || (p.freeze_timer_on_pause && p.is_paused) {
        return (None, None);
    }
    (
        p.start_timestamp.filter(|&t| t > 0).map(normalize_unix_seconds),
        p.end_timestamp.filter(|&t| t > 0).map(normalize_unix_seconds),
    )
}

fn sanitize_buttons(p: &DiscordPresencePayload) -> Vec<DiscordActivityButton> {
    if !p.show_buttons {
        return Vec::new();
    }
    let raw = match p.buttons.as_ref() {
        Some(list) if !list.is_empty() => list.clone(),
        _ => {
            return vec![DiscordActivityButton {
                label: "Baixar Project Nox".to_string(),
                url: NOX_DOWNLOAD_URL.to_string(),
            }];
        }
    };
    raw.into_iter()
        .filter_map(|b| {
            let label = sanitize_text_field(&b.label, 32);
            let url = b.url.trim();
            if label.is_empty()
                || url.len() > 512
                || !url.to_ascii_lowercase().starts_with("https://")
                || url.chars().any(|c| c.is_control() || c.is_whitespace())
            {
                return None;
            }
            Some(DiscordActivityButton {
                label,
                url: url.to_string(),
            })
        })
        .take(2)
        .collect()
}

fn resolve_activity_type(p: &DiscordPresencePayload, verb: &str) -> u8 {
    match p.activity_type {
        Some(t) if t == 0 || t == 2 || t == 3 || t == 5 => t,
        _ if verb.eq_ignore_ascii_case("Assistindo") => 3,
        _ => 0,
    }
}

/// Sanitizes a Discord Rich Presence payload according to privacy, NSFW shielding,
/// timestamp freeze, cover visibility, custom message, buttons, and style settings.
pub fn sanitize_discord_activity(p: &DiscordPresencePayload) -> SanitizedDiscordActivity {
    let presence_style = normalize_presence_style(p.presence_style.as_deref()).to_string();
    let cover_backdrop_style =
        normalize_cover_backdrop_style(p.cover_backdrop_style.as_deref()).to_string();
    let discord_status = normalize_discord_status(p.discord_status);
    let discord_username = p
        .discord_username
        .as_deref()
        .map(|u| sanitize_text_field(u, 64))
        .filter(|u| !u.is_empty());
    let verb_clean = sanitize_text_field(&p.media_verb, 32);
    let verb = if verb_clean.is_empty() {
        "Navegando".to_string()
    } else {
        verb_clean
    };
    let activity_type = resolve_activity_type(p, &verb);

    if p.incognito_hidden {
        return SanitizedDiscordActivity {
            details: String::new(),
            state: String::new(),
            redacted: true,
            hidden: true,
            nsfw_mode_applied: "INCOGNITO_HIDDEN".to_string(),
            large_image: None,
            small_image: None,
            small_text: None,
            activity_type,
            buttons: Vec::new(),
            start_timestamp: None,
            end_timestamp: None,
            presence_style,
            cover_backdrop_style,
            discord_username: None,
            discord_status,
            use_chapter_titles: false,
            show_title: false,
            ipc_available: false,
            ipc_connected: false,
            ipc_ack: false,
            ipc_user: None,
            ipc_error: None,
            ipc_status: String::new(),
        };
    }

    if p.shield_nsfw && p.is_nsfw {
        let mode = normalize_nsfw_mode(p.nsfw_protection_mode.as_deref());
        return match mode {
            "MASK_TITLE" => {
                let raw_details = sanitize_text_field(&p.details, 128);
                let safe_state = if p.show_progress {
                    let st = sanitize_text_field(&p.state, 128);
                    if st.is_empty() {
                        String::new()
                    } else if raw_details.chars().count() >= 3
                        && st.to_lowercase().contains(&raw_details.to_lowercase())
                    {
                        verb
                    } else {
                        st
                    }
                } else {
                    String::new()
                };
                let (start_timestamp, end_timestamp) = sanitize_timestamps(p);
                SanitizedDiscordActivity {
                    details: "Project Nox".to_string(),
                    state: safe_state,
                    redacted: true,
                    hidden: false,
                    nsfw_mode_applied: "MASK_TITLE".to_string(),
                    large_image: None,
                    small_image: None,
                    small_text: None,
                    activity_type,
                    buttons: Vec::new(),
                    start_timestamp,
                    end_timestamp,
                    presence_style,
                    cover_backdrop_style,
                    discord_username,
                    discord_status,
                    use_chapter_titles: false,
                    show_title: false,
                    ipc_available: false,
                    ipc_connected: false,
                    ipc_ack: false,
                    ipc_user: None,
                    ipc_error: None,
                    ipc_status: String::new(),
                }
            }
            "SHOW_SAFE_LABEL" => SanitizedDiscordActivity {
                details: "Project Nox".to_string(),
                state: format!("{verb} conteúdo privado"),
                redacted: true,
                hidden: false,
                nsfw_mode_applied: "SHOW_SAFE_LABEL".to_string(),
                large_image: None,
                small_image: None,
                small_text: None,
                activity_type,
                buttons: Vec::new(),
                start_timestamp: None,
                end_timestamp: None,
                presence_style,
                cover_backdrop_style,
                discord_username,
                discord_status,
                use_chapter_titles: false,
                show_title: false,
                ipc_available: false,
                ipc_connected: false,
                ipc_ack: false,
                ipc_user: None,
                ipc_error: None,
                ipc_status: String::new(),
            },
            _ => SanitizedDiscordActivity {
                details: String::new(),
                state: String::new(),
                redacted: true,
                hidden: true,
                nsfw_mode_applied: "HIDE_COMPLETELY".to_string(),
                large_image: None,
                small_image: None,
                small_text: None,
                activity_type,
                buttons: Vec::new(),
                start_timestamp: None,
                end_timestamp: None,
                presence_style,
                cover_backdrop_style,
                discord_username: None,
                discord_status,
                use_chapter_titles: false,
                show_title: false,
                ipc_available: false,
                ipc_connected: false,
                ipc_ack: false,
                ipc_user: None,
                ipc_error: None,
                ipc_status: String::new(),
            },
        };
    }

    let raw_details = sanitize_text_field(&p.details, 128);
    let base_details = if !p.show_title || raw_details.is_empty() {
        "Project Nox".to_string()
    } else {
        raw_details
    };
    let progress = if p.show_progress {
        if p.use_chapter_titles {
            let ch_title = p
                .chapter_title
                .as_deref()
                .map(|c| sanitize_text_field(c, 128))
                .filter(|c| !c.is_empty());
            ch_title.unwrap_or_else(|| sanitize_text_field(&p.state, 128))
        } else {
            sanitize_text_field(&p.state, 128)
        }
    } else {
        String::new()
    };
    let custom_msg = sanitize_custom_message(p.custom_message.as_deref());
    let source_label = if p.show_source {
        p.source_name
            .as_deref()
            .map(|s| sanitize_text_field(s, 48))
            .filter(|s| !s.is_empty())
    } else {
        None
    };

    let (details, state) = match presence_style.as_str() {
        "MINIMAL" => {
            let st = if !custom_msg.is_empty() {
                custom_msg
            } else {
                verb
            };
            (base_details, st)
        }
        "DETAILED" => {
            let det = sanitize_text_field(&format!("{verb} • {base_details}"), 128);
            let mut parts = Vec::new();
            if !progress.is_empty() {
                parts.push(progress);
            }
            if let Some(src) = source_label {
                parts.push(src);
            }
            if !custom_msg.is_empty() {
                parts.push(custom_msg);
            }
            (det, sanitize_text_field(&parts.join(" • "), 128))
        }
        _ => {
            let mut parts = Vec::new();
            if !progress.is_empty() {
                parts.push(progress);
            }
            if let Some(src) = source_label {
                parts.push(src);
            }
            if !custom_msg.is_empty() {
                parts.push(custom_msg);
            }
            (base_details, sanitize_text_field(&parts.join(" • "), 128))
        }
    };

    let large_image = if p.show_cover {
        sanitize_cover_url(p.cover_url.as_deref())
    } else {
        None
    };
    let (small_image, small_text) = if large_image.is_some() {
        (
            Some(NOX_OFFICIAL_LOGO_URL.to_string()),
            Some("Project Nox".to_string()),
        )
    } else {
        (None, None)
    };
    let (start_timestamp, end_timestamp) = sanitize_timestamps(p);
    let buttons = sanitize_buttons(p);

    SanitizedDiscordActivity {
        details,
        state,
        redacted: false,
        hidden: false,
        nsfw_mode_applied: "NONE".to_string(),
        large_image,
        small_image,
        small_text,
        activity_type,
        buttons,
        start_timestamp,
        end_timestamp,
        presence_style,
        cover_backdrop_style,
        discord_username,
        discord_status,
        use_chapter_titles: p.use_chapter_titles,
        show_title: p.show_title,
        ipc_available: false,
        ipc_connected: false,
        ipc_ack: false,
        ipc_user: None,
        ipc_error: None,
        ipc_status: String::new(),
    }
}

/// Backward-compatible alias that applies the full Discord privacy and NSFW shield sanitizer.
pub fn apply_discord_nsfw_shield(p: &DiscordPresencePayload) -> SanitizedDiscordActivity {
    sanitize_discord_activity(p)
}

#[cfg(any(unix, windows))]
fn build_discord_activity_value(safe: &SanitizedDiscordActivity) -> serde_json::Value {
    if safe.hidden {
        serde_json::Value::Null
    } else {
        let mut obj = serde_json::Map::new();
        obj.insert("name".into(), serde_json::Value::String("Project Nox".to_string()));
        obj.insert("type".into(), serde_json::Value::from(safe.activity_type));
        obj.insert("details".into(), serde_json::Value::String(safe.details.clone()));
        if !safe.state.is_empty() {
            obj.insert("state".into(), serde_json::Value::String(safe.state.clone()));
        }
        if let Some(ref img) = safe.large_image {
            let mut assets = serde_json::Map::new();
            assets.insert("large_image".into(), serde_json::Value::String(img.clone()));
            assets.insert(
                "large_text".into(),
                serde_json::Value::String(if safe.details.is_empty() {
                    backdrop_label(&safe.cover_backdrop_style).to_string()
                } else {
                    safe.details.clone()
                }),
            );
            if let Some(ref small) = safe.small_image {
                assets.insert("small_image".into(), serde_json::Value::String(small.clone()));
                assets.insert(
                    "small_text".into(),
                    serde_json::Value::String(
                        safe.small_text.clone().unwrap_or_else(|| "Project Nox".to_string()),
                    ),
                );
            }
            obj.insert("assets".into(), serde_json::Value::Object(assets));
        } else if !safe.redacted {
            obj.insert(
                "assets".into(),
                serde_json::json!({
                    "large_image": NOX_OFFICIAL_LOGO_URL,
                    "large_text": "Project Nox",
                }),
            );
        }
        let mut ts = serde_json::Map::new();
        if let Some(start) = safe.start_timestamp {
            ts.insert("start".into(), serde_json::Value::from(normalize_unix_seconds(start)));
        }
        if let Some(end) = safe.end_timestamp {
            ts.insert("end".into(), serde_json::Value::from(normalize_unix_seconds(end)));
        }
        if !ts.is_empty() {
            obj.insert("timestamps".into(), serde_json::Value::Object(ts));
        }
        if !safe.buttons.is_empty() && !safe.redacted {
            let btns: Vec<serde_json::Value> = safe
                .buttons
                .iter()
                .map(|b| serde_json::json!({ "label": b.label, "url": b.url }))
                .collect();
            obj.insert("buttons".into(), serde_json::Value::Array(btns));
        }
        serde_json::Value::Object(obj)
    }
}

/// Public fallback RPC Application ID (matches Android DiscordOAuthClient fallback) so Discord
/// Rich Presence works out-of-the-box without requiring users to register a developer app.
pub const DEFAULT_DISCORD_APP_ID: &str = "962990036020756480";

pub fn resolve_discord_app_id(raw: &str) -> &str {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        DEFAULT_DISCORD_APP_ID
    } else {
        trimmed
    }
}

#[cfg(unix)]
fn discord_ipc_search_dirs() -> Vec<std::path::PathBuf> {
    let mut dirs = Vec::new();
    for env_key in ["XDG_RUNTIME_DIR", "TMPDIR", "TEMP", "TMP"] {
        if let Ok(val) = std::env::var(env_key) {
            let p = Path::new(&val);
            if !p.as_os_str().is_empty() {
                dirs.push(p.to_path_buf());
                if env_key == "XDG_RUNTIME_DIR" {
                    dirs.push(p.join("app/com.discordapp.Discord"));
                    dirs.push(p.join("app/com.discordapp.DiscordPTB"));
                    dirs.push(p.join("app/com.discordapp.DiscordCanary"));
                    dirs.push(p.join("app/dev.vencord.Vesktop"));
                    dirs.push(p.join("app/io.github.equicord.equibop"));
                    dirs.push(p.join("app/xyz.armcord.ArmCord"));
                    dirs.push(p.join("snap.discord"));
                    dirs.push(p.join("snap.discord-ptb"));
                    dirs.push(p.join("snap.discord-canary"));
                }
            }
        }
    }
    dirs.push(Path::new("/tmp").to_path_buf());
    let mut dedup = Vec::new();
    for d in dirs {
        if d.is_dir() && !dedup.contains(&d) {
            dedup.push(d);
        }
    }
    dedup
}

#[cfg(any(unix, windows))]
struct ActiveDiscordIpcConn {
    #[cfg(unix)]
    stream: std::os::unix::net::UnixStream,
    #[cfg(windows)]
    stream: std::fs::File,
    app_id: String,
    target: String,
    user: Option<String>,
}

/// Persistent Discord IPC session manager: keeps the Unix domain socket (Linux) or Named Pipe
/// (Windows) open across `SET_ACTIVITY` updates so Discord Desktop never immediately clears the
/// Rich Presence card. Performs strict `READY` handshake verification, `SET_ACTIVITY` ACK reading,
/// PING/PONG handling, and automatic reconnect on broken pipe or Discord restart.
pub struct DiscordIpcManager {
    #[cfg(any(unix, windows))]
    inner: std::sync::Mutex<Option<ActiveDiscordIpcConn>>,
}

impl Default for DiscordIpcManager {
    fn default() -> Self {
        Self::new()
    }
}

impl DiscordIpcManager {
    pub fn new() -> Self {
        Self {
            #[cfg(any(unix, windows))]
            inner: std::sync::Mutex::new(None),
        }
    }

    pub fn probe_status(&self, app_id: &str) -> DiscordIpcStatusSnapshot {
        let eff_app_id = resolve_discord_app_id(app_id).to_string();
        #[cfg(any(unix, windows))]
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(conn) = guard.as_mut() {
                if conn.app_id == eff_app_id && is_ipc_conn_alive(conn) {
                    return DiscordIpcStatusSnapshot {
                        ipc_available: true,
                        ipc_connected: true,
                        ipc_user: conn.user.clone(),
                        ipc_error: None,
                        ipc_status: "CONNECTED".to_string(),
                        app_id: eff_app_id,
                    };
                }
                *guard = None;
            }
            let (conn_opt, any_exists, last_err) = connect_default_ipc(&eff_app_id);
            if let Some(conn) = conn_opt {
                let snap = DiscordIpcStatusSnapshot {
                    ipc_available: true,
                    ipc_connected: true,
                    ipc_user: conn.user.clone(),
                    ipc_error: None,
                    ipc_status: "CONNECTED".to_string(),
                    app_id: eff_app_id,
                };
                *guard = Some(conn);
                return snap;
            }
            return DiscordIpcStatusSnapshot {
                ipc_available: any_exists,
                ipc_connected: false,
                ipc_user: None,
                ipc_error: last_err,
                ipc_status: if any_exists {
                    "CONNECT_FAILED"
                } else {
                    "IPC_UNAVAILABLE"
                }
                .to_string(),
                app_id: eff_app_id,
            };
        }
        #[cfg(not(any(unix, windows)))]
        {
            DiscordIpcStatusSnapshot {
                ipc_available: false,
                ipc_connected: false,
                ipc_user: None,
                ipc_error: None,
                ipc_status: "IPC_UNAVAILABLE".to_string(),
                app_id: eff_app_id,
            }
        }
    }

    pub fn update_presence(
        &self,
        app_id: &str,
        payload: &DiscordPresencePayload,
    ) -> Result<SanitizedDiscordActivity, String> {
        let eff_app_id = resolve_discord_app_id(app_id);
        let mut safe = sanitize_discord_activity(payload);
        #[cfg(any(unix, windows))]
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(conn) = guard.as_mut() {
                if conn.app_id == eff_app_id {
                    match send_activity_on_conn(conn, &safe) {
                        Ok(outcome) => {
                            apply_ipc_outcome(&mut safe, conn.user.clone(), outcome);
                            return Ok(safe);
                        }
                        Err(_) => {
                            // Broken pipe / Discord restarted: drop and reconnect once below.
                            *guard = None;
                        }
                    }
                } else {
                    *guard = None;
                }
            }
            if safe.hidden {
                safe.ipc_connected = false;
                safe.ipc_ack = true;
                safe.ipc_status = "HIDDEN".to_string();
                return Ok(safe);
            }
            let (conn_opt, any_exists, last_err) = connect_default_ipc(eff_app_id);
            if let Some(mut conn) = conn_opt {
                match send_activity_on_conn(&mut conn, &safe) {
                    Ok(outcome) => {
                        let user = conn.user.clone();
                        apply_ipc_outcome(&mut safe, user, outcome);
                        *guard = Some(conn);
                        return Ok(safe);
                    }
                    Err(err) => {
                        safe.ipc_available = true;
                        safe.ipc_connected = false;
                        safe.ipc_ack = false;
                        safe.ipc_error = Some(err);
                        safe.ipc_status = "CONNECT_FAILED".to_string();
                        return Ok(safe);
                    }
                }
            }
            safe.ipc_available = any_exists;
            safe.ipc_connected = false;
            safe.ipc_ack = false;
            safe.ipc_error = last_err;
            safe.ipc_status = if any_exists {
                "CONNECT_FAILED"
            } else {
                "IPC_UNAVAILABLE"
            }
            .to_string();
            return Ok(safe);
        }
        #[cfg(not(any(unix, windows)))]
        {
            safe.ipc_status = "IPC_UNAVAILABLE".to_string();
            Ok(safe)
        }
    }

    #[cfg(unix)]
    pub fn update_presence_in_dir(
        &self,
        runtime_dir: &Path,
        app_id: &str,
        payload: &DiscordPresencePayload,
    ) -> Result<SanitizedDiscordActivity, String> {
        let eff_app_id = resolve_discord_app_id(app_id);
        let mut safe = sanitize_discord_activity(payload);
        let target_prefix = runtime_dir.to_string_lossy().to_string();
        let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
        if let Some(conn) = guard.as_mut() {
            if conn.app_id == eff_app_id && conn.target.starts_with(&target_prefix) {
                match send_activity_on_conn(conn, &safe) {
                    Ok(outcome) => {
                        apply_ipc_outcome(&mut safe, conn.user.clone(), outcome);
                        return Ok(safe);
                    }
                    Err(_) => {
                        *guard = None;
                    }
                }
            } else {
                *guard = None;
            }
        }
        if safe.hidden {
            safe.ipc_connected = false;
            safe.ipc_ack = true;
            safe.ipc_status = "HIDDEN".to_string();
            return Ok(safe);
        }
        let (conn_opt, any_exists, last_err) = connect_ipc_in_dir(runtime_dir, eff_app_id);
        if let Some(mut conn) = conn_opt {
            match send_activity_on_conn(&mut conn, &safe) {
                Ok(outcome) => {
                    let user = conn.user.clone();
                    apply_ipc_outcome(&mut safe, user, outcome);
                    *guard = Some(conn);
                    return Ok(safe);
                }
                Err(err) => {
                    safe.ipc_available = true;
                    safe.ipc_connected = false;
                    safe.ipc_ack = false;
                    safe.ipc_error = Some(err);
                    safe.ipc_status = "CONNECT_FAILED".to_string();
                    return Ok(safe);
                }
            }
        }
        safe.ipc_available = any_exists;
        safe.ipc_connected = false;
        safe.ipc_ack = false;
        safe.ipc_error = last_err;
        safe.ipc_status = if any_exists {
            "CONNECT_FAILED"
        } else {
            "IPC_UNAVAILABLE"
        }
        .to_string();
        Ok(safe)
    }

    pub fn clear_and_disconnect(&self) {
        #[cfg(any(unix, windows))]
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(mut conn) = guard.take() {
                let clear_payload = DiscordPresencePayload {
                    incognito_hidden: true,
                    ..Default::default()
                };
                let hidden = sanitize_discord_activity(&clear_payload);
                let _ = send_activity_on_conn(&mut conn, &hidden);
            }
        }
    }

    pub fn clear_activity(&self) {
        #[cfg(any(unix, windows))]
        {
            let mut guard = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(conn) = guard.as_mut() {
                let clear_payload = DiscordPresencePayload {
                    incognito_hidden: true,
                    ..Default::default()
                };
                let hidden = sanitize_discord_activity(&clear_payload);
                if send_activity_on_conn(conn, &hidden).is_err() {
                    *guard = None;
                }
            }
        }
    }
}

#[cfg(any(unix, windows))]
enum DiscordIpcSendOutcome {
    AckOk,
    Error(String),
}

#[cfg(any(unix, windows))]
fn apply_ipc_outcome(
    safe: &mut SanitizedDiscordActivity,
    user: Option<String>,
    outcome: DiscordIpcSendOutcome,
) {
    safe.ipc_available = true;
    safe.ipc_connected = true;
    safe.ipc_user = user;
    match outcome {
        DiscordIpcSendOutcome::AckOk => {
            safe.ipc_ack = true;
            safe.ipc_error = None;
            safe.ipc_status = if safe.hidden { "HIDDEN" } else { "SENT" }.to_string();
        }
        DiscordIpcSendOutcome::Error(msg) => {
            safe.ipc_ack = false;
            safe.ipc_error = Some(msg);
            safe.ipc_status = "IPC_ERROR".to_string();
        }
    }
}

#[cfg(unix)]
fn is_ipc_conn_alive(conn: &mut ActiveDiscordIpcConn) -> bool {
    conn.stream.peer_addr().is_ok()
}

#[cfg(windows)]
fn is_ipc_conn_alive(conn: &mut ActiveDiscordIpcConn) -> bool {
    use std::os::windows::io::AsRawHandle;
    let handle = conn.stream.as_raw_handle() as windows_sys::Win32::Foundation::HANDLE;
    let mut avail: u32 = 0;
    let ok = unsafe {
        windows_sys::Win32::System::Pipes::PeekNamedPipe(
            handle,
            std::ptr::null_mut(),
            0,
            std::ptr::null_mut(),
            &mut avail,
            std::ptr::null_mut(),
        )
    };
    ok != 0
}

#[cfg(any(unix, windows))]
fn perform_ipc_handshake<S: std::io::Read + std::io::Write>(
    stream: &mut S,
    app_id: &str,
) -> Result<Option<String>, String> {
    let hs = serde_json::json!({ "v": 1, "client_id": app_id.trim() }).to_string();
    write_discord_frame(stream, 0, hs.as_bytes()).map_err(|e| format!("Handshake write failed: {e}"))?;
    for _ in 0..8 {
        let (op, body) = read_discord_frame(stream).map_err(|e| format!("Handshake read failed: {e}"))?;
        match op {
            3 => {
                // PING -> PONG
                let _ = write_discord_frame(stream, 4, &body);
            }
            2 => {
                let text = String::from_utf8_lossy(&body);
                return Err(format!("Discord closed IPC during handshake: {text}"));
            }
            1 => {
                let parsed: serde_json::Value = serde_json::from_slice(&body)
                    .map_err(|e| format!("Invalid handshake JSON: {e}"))?;
                if parsed.get("evt").and_then(|v| v.as_str()) == Some("READY") {
                    let username = parsed
                        .pointer("/data/user/username")
                        .and_then(|v| v.as_str())
                        .map(|s| s.to_string())
                        .filter(|s| !s.is_empty());
                    return Ok(username);
                }
                if parsed.get("evt").and_then(|v| v.as_str()) == Some("ERROR") {
                    let msg = parsed
                        .pointer("/data/message")
                        .and_then(|v| v.as_str())
                        .unwrap_or("Handshake rejected")
                        .to_string();
                    return Err(msg);
                }
            }
            _ => {}
        }
    }
    Err("Did not receive Discord IPC READY frame".to_string())
}

#[cfg(any(unix, windows))]
fn send_activity_on_conn(
    conn: &mut ActiveDiscordIpcConn,
    safe: &SanitizedDiscordActivity,
) -> Result<DiscordIpcSendOutcome, String> {
    let nonce = format!(
        "nox_{}_{}",
        std::process::id(),
        chrono::Utc::now().timestamp_nanos_opt().unwrap_or_else(|| chrono::Utc::now().timestamp_millis())
    );
    let act = serde_json::json!({
        "cmd": "SET_ACTIVITY",
        "args": {
            "pid": std::process::id(),
            "activity": build_discord_activity_value(safe),
        },
        "nonce": nonce,
    })
    .to_string();
    write_discord_frame(&mut conn.stream, 1, act.as_bytes())
        .map_err(|e| format!("SET_ACTIVITY write failed: {e}"))?;

    for _ in 0..16 {
        let (op, body) = read_discord_frame(&mut conn.stream)
            .map_err(|e| format!("SET_ACTIVITY read failed: {e}"))?;
        match op {
            3 => {
                let _ = write_discord_frame(&mut conn.stream, 4, &body);
            }
            2 => {
                let text = String::from_utf8_lossy(&body);
                return Err(format!("Discord closed IPC: {text}"));
            }
            1 => {
                let Ok(parsed) = serde_json::from_slice::<serde_json::Value>(&body) else {
                    continue;
                };
                let resp_nonce = parsed.get("nonce").and_then(|v| v.as_str());
                let is_matching = resp_nonce == Some(nonce.as_str()) || resp_nonce.is_none();
                if !is_matching {
                    continue;
                }
                if parsed.get("evt").and_then(|v| v.as_str()) == Some("ERROR") {
                    let msg = parsed
                        .pointer("/data/message")
                        .and_then(|v| v.as_str())
                        .unwrap_or("Discord rejected SET_ACTIVITY")
                        .to_string();
                    return Ok(DiscordIpcSendOutcome::Error(msg));
                }
                if parsed.get("cmd").and_then(|v| v.as_str()) == Some("SET_ACTIVITY") {
                    return Ok(DiscordIpcSendOutcome::AckOk);
                }
            }
            _ => {}
        }
    }
    Err("Timed out waiting for SET_ACTIVITY ACK".to_string())
}

#[cfg(unix)]
fn connect_ipc_in_dir(
    runtime_dir: &Path,
    app_id: &str,
) -> (Option<ActiveDiscordIpcConn>, bool, Option<String>) {
    use std::os::unix::net::UnixStream;
    let mut any_exists = false;
    let mut last_err: Option<String> = None;
    for idx in 0..10 {
        let candidate = runtime_dir.join(format!("discord-ipc-{idx}"));
        if !candidate.exists() {
            continue;
        }
        any_exists = true;
        match UnixStream::connect(&candidate) {
            Ok(mut stream) => {
                let _ = stream.set_read_timeout(Some(std::time::Duration::from_secs(3)));
                let _ = stream.set_write_timeout(Some(std::time::Duration::from_secs(3)));
                match perform_ipc_handshake(&mut stream, app_id) {
                    Ok(user) => {
                        return (
                            Some(ActiveDiscordIpcConn {
                                stream,
                                app_id: app_id.trim().to_string(),
                                target: candidate.to_string_lossy().to_string(),
                                user,
                            }),
                            true,
                            None,
                        );
                    }
                    Err(e) => {
                        last_err = Some(e);
                    }
                }
            }
            Err(e) => {
                last_err = Some(e.to_string());
            }
        }
    }
    (None, any_exists, last_err)
}

#[cfg(unix)]
fn connect_default_ipc(app_id: &str) -> (Option<ActiveDiscordIpcConn>, bool, Option<String>) {
    let mut any_exists = false;
    let mut last_err: Option<String> = None;
    for dir in discord_ipc_search_dirs() {
        let (conn, exists, err) = connect_ipc_in_dir(&dir, app_id);
        if exists {
            any_exists = true;
        }
        if conn.is_some() {
            return (conn, true, None);
        }
        if err.is_some() {
            last_err = err;
        }
    }
    (None, any_exists, last_err)
}

#[cfg(windows)]
fn connect_default_ipc(app_id: &str) -> (Option<ActiveDiscordIpcConn>, bool, Option<String>) {
    use std::fs::OpenOptions;
    let mut any_exists = false;
    let mut last_err: Option<String> = None;
    for idx in 0..10 {
        let pipe_path = format!(r"\\.\pipe\discord-ipc-{idx}");
        let mut opened = None;
        for attempt in 0..3 {
            match OpenOptions::new().read(true).write(true).open(&pipe_path) {
                Ok(f) => {
                    opened = Some(f);
                    break;
                }
                Err(e) if e.raw_os_error() == Some(231) && attempt < 2 => {
                    // ERROR_PIPE_BUSY: wait briefly and retry
                    last_err = Some(e.to_string());
                    std::thread::sleep(std::time::Duration::from_millis(50));
                }
                Err(e) => {
                    last_err = Some(e.to_string());
                    break;
                }
            }
        }
        let Some(mut pipe) = opened else {
            continue;
        };
        any_exists = true;
        match perform_ipc_handshake(&mut pipe, app_id) {
            Ok(user) => {
                return (
                    Some(ActiveDiscordIpcConn {
                        stream: pipe,
                        app_id: app_id.trim().to_string(),
                        target: pipe_path,
                        user,
                    }),
                    true,
                    None,
                );
            }
            Err(e) => {
                last_err = Some(e);
            }
        }
    }
    (None, any_exists, last_err)
}

#[cfg(unix)]
pub fn send_discord_ipc_in_dir(
    runtime_dir: &Path,
    app_id: &str,
    payload: &DiscordPresencePayload,
) -> Result<SanitizedDiscordActivity, String> {
    let eff_app_id = resolve_discord_app_id(app_id);
    let mgr = DiscordIpcManager::new();
    mgr.update_presence_in_dir(runtime_dir, eff_app_id, payload)
}

/// Writes a framed Discord IPC activity message (`op=1`) using handshake+ACK verification.
pub fn send_discord_ipc_if_available(
    app_id: &str,
    payload: &DiscordPresencePayload,
) -> Result<SanitizedDiscordActivity, String> {
    let eff_app_id = resolve_discord_app_id(app_id);
    let mgr = DiscordIpcManager::new();
    mgr.update_presence(eff_app_id, payload)
}

#[cfg(unix)]
pub fn send_discord_ipc_to_path(
    sock_path: &Path,
    app_id: &str,
    payload: &DiscordPresencePayload,
) -> Result<SanitizedDiscordActivity, String> {
    let mut safe = sanitize_discord_activity(payload);
    let exists = sock_path.exists();
    safe.ipc_available = exists;
    if app_id.trim().is_empty() {
        safe.ipc_status = if exists {
            "IPC_AVAILABLE"
        } else {
            "IPC_UNAVAILABLE"
        }
        .to_string();
        return Ok(safe);
    }
    if !exists {
        safe.ipc_status = "IPC_UNAVAILABLE".to_string();
        return Ok(safe);
    }
    use std::os::unix::net::UnixStream;
    match UnixStream::connect(sock_path) {
        Ok(mut stream) => {
            let _ = stream.set_read_timeout(Some(std::time::Duration::from_secs(3)));
            let _ = stream.set_write_timeout(Some(std::time::Duration::from_secs(3)));
            match perform_ipc_handshake(&mut stream, app_id) {
                Ok(user) => {
                    let mut conn = ActiveDiscordIpcConn {
                        stream,
                        app_id: app_id.trim().to_string(),
                        target: sock_path.to_string_lossy().to_string(),
                        user,
                    };
                    match send_activity_on_conn(&mut conn, &safe) {
                        Ok(outcome) => apply_ipc_outcome(&mut safe, conn.user, outcome),
                        Err(e) => {
                            safe.ipc_error = Some(e);
                            safe.ipc_status = "CONNECT_FAILED".to_string();
                        }
                    }
                }
                Err(e) => {
                    safe.ipc_error = Some(e);
                    safe.ipc_status = "CONNECT_FAILED".to_string();
                }
            }
        }
        Err(e) => {
            safe.ipc_error = Some(e.to_string());
            safe.ipc_status = "CONNECT_FAILED".to_string();
        }
    }
    Ok(safe)
}

fn read_discord_frame<R: std::io::Read>(r: &mut R) -> std::io::Result<(u32, Vec<u8>)> {
    let mut hdr = [0u8; 8];
    r.read_exact(&mut hdr)?;
    let op = u32::from_le_bytes([hdr[0], hdr[1], hdr[2], hdr[3]]);
    let len = u32::from_le_bytes([hdr[4], hdr[5], hdr[6], hdr[7]]) as usize;
    if len > 1_048_576 {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidData,
            "Discord IPC frame exceeds 1 MiB limit",
        ));
    }
    let mut body = vec![0u8; len];
    r.read_exact(&mut body)?;
    Ok((op, body))
}

fn write_discord_frame<W: Write>(w: &mut W, opcode: u32, payload: &[u8]) -> std::io::Result<()> {
    w.write_all(&opcode.to_le_bytes())?;
    w.write_all(&(payload.len() as u32).to_le_bytes())?;
    w.write_all(payload)?;
    w.flush()
}

fn validate_secret_key(key: &str) -> Result<(), String> {
    if key.contains('/') || key.contains('\\') || key.contains("..") || key.trim().is_empty() {
        return Err("Chave de segredo inválida".into());
    }
    Ok(())
}

fn load_or_create_master_key(vault_dir: &Path) -> Result<[u8; 32], String> {
    std::fs::create_dir_all(vault_dir).map_err(|e| e.to_string())?;
    let key_path = vault_dir.join(".vault.key");
    if key_path.is_file() {
        let bytes = std::fs::read(&key_path).map_err(|e| e.to_string())?;
        if bytes.len() == 32 {
            let mut arr = [0u8; 32];
            arr.copy_from_slice(&bytes);
            return Ok(arr);
        }
    }
    let mut master = [0u8; 32];
    rand::rngs::OsRng.fill_bytes(&mut master);
    let tmp = vault_dir.join(".vault.key.tmp");
    std::fs::write(&tmp, &master).map_err(|e| e.to_string())?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&tmp, std::fs::Permissions::from_mode(0o600))
            .map_err(|e| e.to_string())?;
    }
    std::fs::rename(&tmp, &key_path).map_err(|e| e.to_string())?;
    Ok(master)
}

fn derive_entry_key(master: &[u8; 32], key_name: &str) -> [u8; 32] {
    let mut h = Sha256::new();
    h.update(b"nox-vault-v1:");
    h.update(master);
    h.update(b":");
    h.update(key_name.as_bytes());
    h.finalize().into()
}

fn save_encrypted_file_secret(vault_dir: &Path, key: &str, value: &str) -> Result<(), String> {
    let master = load_or_create_master_key(vault_dir)?;
    let entry_key = derive_entry_key(&master, key);
    let cipher = Aes256Gcm::new_from_slice(&entry_key).map_err(|e| e.to_string())?;
    let mut nonce_bytes = [0u8; 12];
    rand::rngs::OsRng.fill_bytes(&mut nonce_bytes);
    let nonce = Nonce::from_slice(&nonce_bytes);
    let ct = cipher
        .encrypt(nonce, value.as_bytes())
        .map_err(|e| format!("Erro cifrando segredo: {e}"))?;

    let mut blob = Vec::with_capacity(4 + 12 + ct.len());
    blob.extend_from_slice(b"NXV1");
    blob.extend_from_slice(&nonce_bytes);
    blob.extend_from_slice(&ct);

    let target = vault_dir.join(format!("{key}.secret.enc"));
    let tmp = vault_dir.join(format!("{key}.secret.enc.tmp"));
    std::fs::write(&tmp, &blob).map_err(|e| e.to_string())?;
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        std::fs::set_permissions(&tmp, std::fs::Permissions::from_mode(0o600))
            .map_err(|e| e.to_string())?;
    }
    std::fs::rename(&tmp, &target).map_err(|e| e.to_string())?;
    // Remove legacy plaintext file if one existed from an older preview
    let legacy = vault_dir.join(format!("{key}.secret"));
    if legacy.is_file() {
        let _ = std::fs::remove_file(legacy);
    }
    Ok(())
}

fn load_encrypted_file_secret(vault_dir: &Path, key: &str) -> Result<Option<String>, String> {
    let target = vault_dir.join(format!("{key}.secret.enc"));
    if !target.is_file() {
        return Ok(None);
    }
    let blob = std::fs::read(&target).map_err(|e| e.to_string())?;
    if blob.len() < 16 || &blob[..4] != b"NXV1" {
        return Err("Formato inválido no cofre de segredos".into());
    }
    let master = load_or_create_master_key(vault_dir)?;
    let entry_key = derive_entry_key(&master, key);
    let cipher = Aes256Gcm::new_from_slice(&entry_key).map_err(|e| e.to_string())?;
    let nonce = Nonce::from_slice(&blob[4..16]);
    let pt = cipher
        .decrypt(nonce, &blob[16..])
        .map_err(|_| "Falha autenticando segredo cifrado (AEAD)".to_string())?;
    String::from_utf8(pt)
        .map(Some)
        .map_err(|e| format!("Segredo UTF-8 inválido: {e}"))
}

/// Saves local-only API credentials securely (Windows Credential Manager on Windows;
/// AES-256-GCM authenticated encryption with mode-`0600` master key on Linux).
/// Never logged, never synced by Nox Sync, never embedded in backups, ZERO plaintext on disk.
pub fn save_local_secret(vault_dir: &Path, key: &str, value: &str) -> Result<(), String> {
    validate_secret_key(key)?;
    #[cfg(target_os = "windows")]
    {
        if let Ok(entry) = keyring::Entry::new("org.projectnox.desktop", key) {
            if entry.set_password(value).is_ok() {
                return Ok(());
            }
        }
    }
    save_encrypted_file_secret(vault_dir, key, value)
}

pub fn load_local_secret(vault_dir: &Path, key: &str) -> Result<Option<String>, String> {
    validate_secret_key(key)?;
    #[cfg(target_os = "windows")]
    {
        if let Ok(entry) = keyring::Entry::new("org.projectnox.desktop", key) {
            if let Ok(pw) = entry.get_password() {
                return Ok(Some(pw));
            }
        }
    }
    load_encrypted_file_secret(vault_dir, key)
}

/// Securely removes a local-only secret from OS credential storage and disk vault.
pub fn delete_local_secret(vault_dir: &Path, key: &str) -> Result<(), String> {
    validate_secret_key(key)?;
    #[cfg(target_os = "windows")]
    {
        if let Ok(entry) = keyring::Entry::new("org.projectnox.desktop", key) {
            let _ = entry.delete_credential();
        }
    }
    let target = vault_dir.join(format!("{key}.secret.enc"));
    if target.is_file() {
        let _ = std::fs::remove_file(&target);
    }
    let legacy = vault_dir.join(format!("{key}.secret"));
    if legacy.is_file() {
        let _ = std::fs::remove_file(&legacy);
    }
    Ok(())
}

pub const DISCORD_OAUTH_REDIRECT_PORT: u16 = 49219;
pub const DISCORD_OAUTH_REDIRECT_URI: &str = "http://127.0.0.1:49219/discord/callback";
pub const DISCORD_OAUTH_TOKEN_SETTING: &str = "discord.oauthToken";
pub const DISCORD_CONNECTED_ACCOUNT_SETTING: &str = "discord.connectedAccountJson";

fn discord_oauth_authorize_url() -> String {
    if let Ok(over) = std::env::var("NOX_DISCORD_OAUTH_TEST_BASE_URL") {
        let t = over.trim().trim_end_matches('/');
        if t.starts_with("http://127.0.0.1:") || t.starts_with("http://localhost:") {
            return format!("{t}/oauth2/authorize");
        }
    }
    "https://discord.com/oauth2/authorize".to_string()
}

fn discord_oauth_token_url() -> String {
    if let Ok(over) = std::env::var("NOX_DISCORD_OAUTH_TEST_BASE_URL") {
        let t = over.trim().trim_end_matches('/');
        if t.starts_with("http://127.0.0.1:") || t.starts_with("http://localhost:") {
            return format!("{t}/api/oauth2/token");
        }
    }
    "https://discord.com/api/oauth2/token".to_string()
}

fn discord_oauth_me_url() -> String {
    if let Ok(over) = std::env::var("NOX_DISCORD_OAUTH_TEST_BASE_URL") {
        let t = over.trim().trim_end_matches('/');
        if t.starts_with("http://127.0.0.1:") || t.starts_with("http://localhost:") {
            return format!("{t}/api/v10/users/@me");
        }
    }
    "https://discord.com/api/v10/users/@me".to_string()
}

fn b64url_no_pad(bytes: &[u8]) -> String {
    use base64::engine::general_purpose::URL_SAFE_NO_PAD;
    use base64::Engine as _;
    URL_SAFE_NO_PAD.encode(bytes)
}

pub fn generate_discord_pkce_and_state() -> (String, String, String) {
    let mut verifier_raw = [0u8; 32];
    let mut state_raw = [0u8; 24];
    rand::rngs::OsRng.fill_bytes(&mut verifier_raw);
    rand::rngs::OsRng.fill_bytes(&mut state_raw);
    let verifier = b64url_no_pad(&verifier_raw);
    let challenge = b64url_no_pad(&Sha256::digest(verifier.as_bytes()));
    let state = b64url_no_pad(&state_raw);
    (verifier, challenge, state)
}

pub fn build_discord_authorize_url(
    client_id: &str,
    redirect_uri: &str,
    state: &str,
    code_challenge: &str,
) -> String {
    let mut url = url::Url::parse(&discord_oauth_authorize_url())
        .unwrap_or_else(|_| url::Url::parse("https://discord.com/oauth2/authorize").unwrap());
    url.query_pairs_mut()
        .append_pair("client_id", resolve_discord_app_id(client_id))
        .append_pair("response_type", "code")
        .append_pair("redirect_uri", redirect_uri)
        .append_pair("scope", "identify")
        .append_pair("state", state)
        .append_pair("code_challenge", code_challenge)
        .append_pair("code_challenge_method", "S256")
        .append_pair("prompt", "consent");
    url.to_string()
}

fn parse_oauth_callback_query(raw_req: &str) -> Result<(String, String), String> {
    let first_line = raw_req.lines().next().unwrap_or("");
    let target = first_line.split_whitespace().nth(1).unwrap_or("");
    let full = format!("http://127.0.0.1{target}");
    let parsed = url::Url::parse(&full).map_err(|_| "Callback OAuth inválido.".to_string())?;
    let mut code = None;
    let mut state = None;
    let mut err = None;
    let mut err_desc = None;
    for (k, v) in parsed.query_pairs() {
        match k.as_ref() {
            "code" => code = Some(v.to_string()),
            "state" => state = Some(v.to_string()),
            "error" => err = Some(v.to_string()),
            "error_description" => err_desc = Some(v.to_string()),
            _ => {}
        }
    }
    if let Some(e) = err {
        let detail = err_desc.unwrap_or_default();
        return Err(if e == "access_denied" {
            "Autorização recusada no Discord.".into()
        } else if !detail.is_empty() {
            format!("Discord recusou a autorização: {detail}")
        } else {
            format!("Discord retornou erro OAuth: {e}")
        });
    }
    let code = code.filter(|s| !s.trim().is_empty()).ok_or_else(|| "Código OAuth ausente no callback.".to_string())?;
    let state = state.filter(|s| !s.trim().is_empty()).ok_or_else(|| "Estado OAuth ausente no callback.".to_string())?;
    Ok((code, state))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DiscordConnectedAccount {
    pub id: String,
    pub username: String,
    pub global_name: String,
    pub avatar_url: String,
    pub connected_at_epoch_ms: i64,
}

pub fn load_discord_connected_account(db: &crate::db::AppDb) -> Option<DiscordConnectedAccount> {
    let raw = db.get_setting(DISCORD_CONNECTED_ACCOUNT_SETTING).ok().flatten()?;
    if raw.trim().is_empty() {
        return None;
    }
    serde_json::from_str(&raw).ok()
}

pub const DISCORD_OAUTH_VAULT_KEY: &str = "discord_oauth_token_v1";

pub fn clear_discord_oauth(db: &crate::db::AppDb) {
    let _ = db.set_setting(DISCORD_OAUTH_TOKEN_SETTING, "");
    let _ = db.set_setting(DISCORD_CONNECTED_ACCOUNT_SETTING, "");
}

pub fn clear_discord_oauth_with_vault(db: &crate::db::AppDb, vault_dir: &Path) {
    clear_discord_oauth(db);
    let _ = delete_local_secret(vault_dir, DISCORD_OAUTH_VAULT_KEY);
}

pub fn has_discord_oauth_token(db: &crate::db::AppDb, vault_dir: &Path) -> bool {
    if load_local_secret(vault_dir, DISCORD_OAUTH_VAULT_KEY)
        .ok()
        .flatten()
        .is_some_and(|s| !s.trim().is_empty())
    {
        return true;
    }
    // Seamless one-time migration for any legacy plaintext token left in SQLite.
    if let Ok(Some(raw)) = db.get_setting(DISCORD_OAUTH_TOKEN_SETTING) {
        let trimmed = raw.trim();
        if !trimmed.is_empty() && trimmed != "__vault__" {
            if save_local_secret(vault_dir, DISCORD_OAUTH_VAULT_KEY, trimmed).is_ok() {
                let _ = db.set_setting(DISCORD_OAUTH_TOKEN_SETTING, "__vault__");
                return true;
            }
            return true;
        }
    }
    false
}

async fn fetch_discord_oauth_token_and_profile(
    client: &reqwest::Client,
    client_id: &str,
    redirect_uri: &str,
    code: &str,
    code_verifier: &str,
) -> Result<(DiscordConnectedAccount, String), String> {
    let eff_client_id = resolve_discord_app_id(client_id);
    // Official public PKCE token exchange — NO client secret embedded, NO token scraping.
    let token_resp = client
        .post(discord_oauth_token_url())
        .form(&[
            ("client_id", eff_client_id),
            ("grant_type", "authorization_code"),
            ("code", code),
            ("redirect_uri", redirect_uri),
            ("code_verifier", code_verifier),
        ])
        .send()
        .await
        .map_err(|e| format!("Falha ao trocar código OAuth2 no Discord: {e}"))?;
    let status = token_resp.status().as_u16();
    let token_json: serde_json::Value = token_resp
        .json()
        .await
        .unwrap_or_else(|_| serde_json::json!({}));
    let access_token = token_json
        .get("access_token")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    if status < 200 || status >= 300 || access_token.is_empty() {
        let desc = token_json
            .get("error_description")
            .or_else(|| token_json.get("error"))
            .and_then(|v| v.as_str())
            .unwrap_or("verifique se o Redirect URI http://127.0.0.1:49219/discord/callback está cadastrado no Discord Developer Portal");
        return Err(format!("Não foi possível concluir login no Discord (HTTP {status}): {desc}."));
    }

    let me_resp = client
        .get(discord_oauth_me_url())
        .bearer_auth(&access_token)
        .send()
        .await
        .map_err(|e| format!("Falha ao consultar perfil do Discord: {e}"))?;
    if !me_resp.status().is_success() {
        return Err(format!("Falha ao carregar perfil do Discord (HTTP {}).", me_resp.status().as_u16()));
    }
    let me: serde_json::Value = me_resp.json().await.map_err(|e| e.to_string())?;
    let id = me.get("id").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
    let username = me.get("username").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
    if id.is_empty() || username.is_empty() {
        return Err("Resposta de perfil Discord incompleta.".into());
    }
    let global_name = me
        .get("global_name")
        .and_then(|v| v.as_str())
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(&username)
        .to_string();
    let avatar_hash = me.get("avatar").and_then(|v| v.as_str()).unwrap_or("");
    let avatar_url = if !avatar_hash.is_empty() {
        let ext = if avatar_hash.starts_with("a_") { "gif" } else { "png" };
        format!("https://cdn.discordapp.com/avatars/{id}/{avatar_hash}.{ext}?size=128")
    } else {
        String::new()
    };

    let secret_payload = serde_json::json!({
        "accessToken": access_token,
        "refreshToken": token_json.get("refresh_token").and_then(|v| v.as_str()).unwrap_or(""),
        "expiresIn": token_json.get("expires_in").and_then(|v| v.as_i64()).unwrap_or(604800),
        "scope": token_json.get("scope").and_then(|v| v.as_str()).unwrap_or("identify"),
        "savedAtEpochMs": chrono::Utc::now().timestamp_millis(),
    });
    let account = DiscordConnectedAccount {
        id,
        username,
        global_name,
        avatar_url,
        connected_at_epoch_ms: chrono::Utc::now().timestamp_millis(),
    };
    Ok((account, secret_payload.to_string()))
}

pub async fn exchange_discord_oauth_code_and_save_vault(
    client: &reqwest::Client,
    db: &crate::db::AppDb,
    vault_dir: &Path,
    client_id: &str,
    redirect_uri: &str,
    code: &str,
    code_verifier: &str,
) -> Result<DiscordConnectedAccount, String> {
    let (account, secret_json) = fetch_discord_oauth_token_and_profile(
        client,
        client_id,
        redirect_uri,
        code,
        code_verifier,
    )
    .await?;
    // Write token EXCLUSIVELY to encrypted vault first — never hits SQLite plaintext/WAL.
    save_local_secret(vault_dir, DISCORD_OAUTH_VAULT_KEY, &secret_json)?;
    db.set_setting(DISCORD_OAUTH_TOKEN_SETTING, "__vault__")?;
    db.set_setting(
        DISCORD_CONNECTED_ACCOUNT_SETTING,
        &serde_json::to_string(&account).map_err(|e| e.to_string())?,
    )?;
    Ok(account)
}

pub async fn exchange_discord_oauth_code_and_save(
    client: &reqwest::Client,
    db: &crate::db::AppDb,
    client_id: &str,
    redirect_uri: &str,
    code: &str,
    code_verifier: &str,
) -> Result<DiscordConnectedAccount, String> {
    let (account, secret_json) = fetch_discord_oauth_token_and_profile(
        client,
        client_id,
        redirect_uri,
        code,
        code_verifier,
    )
    .await?;
    db.set_setting(DISCORD_OAUTH_TOKEN_SETTING, &secret_json)?;
    db.set_setting(
        DISCORD_CONNECTED_ACCOUNT_SETTING,
        &serde_json::to_string(&account).map_err(|e| e.to_string())?,
    )?;
    Ok(account)
}

pub async fn wait_for_discord_oauth_callback(
    listener: tokio::net::TcpListener,
    expected_state: String,
    cancel_flag: std::sync::Arc<std::sync::atomic::AtomicBool>,
    timeout_secs: u64,
) -> Result<String, String> {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    let deadline = tokio::time::Instant::now() + std::time::Duration::from_secs(timeout_secs);
    loop {
        if cancel_flag.load(std::sync::atomic::Ordering::SeqCst) {
            return Err("Conexão com o Discord cancelada.".into());
        }
        let now = tokio::time::Instant::now();
        if now >= deadline {
            return Err("Tempo limite esgotado aguardando autorização no navegador.".into());
        }
        let step = (deadline - now).min(std::time::Duration::from_millis(250));
        let Ok(accept_res) = tokio::time::timeout(step, listener.accept()).await else {
            continue;
        };
        let (mut sock, _) = accept_res.map_err(|e| format!("Falha no callback local: {e}"))?;
        let mut buf = vec![0u8; 4096];
        let n = sock.read(&mut buf).await.unwrap_or(0);
        if n == 0 {
            continue;
        }
        let req = String::from_utf8_lossy(&buf[..n]);
        let first_line = req.lines().next().unwrap_or("");
        if !first_line.contains("/discord/callback") {
            let body = "Not Found";
            let _ = sock.write_all(format!("HTTP/1.1 404 Not Found\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len()).as_bytes()).await;
            continue;
        }
        match parse_oauth_callback_query(&req) {
            Ok((code, state)) if state == expected_state => {
                let html = "<!doctype html><html><head><meta charset='utf-8'><title>Project Nox</title></head><body style='font-family:sans-serif;background:#0d0816;color:#f5f2ff;display:flex;align-items:center;justify-content:center;height:100vh;margin:0'><div><h2>Discord conectado ao Project Nox</h2><p>Você já pode fechar esta janela e voltar ao aplicativo.</p></div></body></html>";
                let _ = sock.write_all(format!("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{html}", html.len()).as_bytes()).await;
                return Ok(code);
            }
            Ok(_) => {
                let html = "<!doctype html><html><head><meta charset='utf-8'><title>Project Nox</title></head><body style='font-family:sans-serif;background:#0d0816;color:#fca5a5;display:flex;align-items:center;justify-content:center;height:100vh;margin:0'><div><h2>Falha de segurança OAuth (state inválido)</h2><p>Feche esta janela e tente conectar novamente pelo aplicativo.</p></div></body></html>";
                let _ = sock.write_all(format!("HTTP/1.1 400 Bad Request\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{html}", html.len()).as_bytes()).await;
                return Err("Estado de segurança OAuth inválido. Tente novamente.".into());
            }
            Err(msg) => {
                let html = format!("<!doctype html><html><head><meta charset='utf-8'><title>Project Nox</title></head><body style='font-family:sans-serif;background:#0d0816;color:#fca5a5;display:flex;align-items:center;justify-content:center;height:100vh;margin:0'><div><h2>Falha ao conectar Discord</h2><p>{msg}</p></div></body></html>");
                let _ = sock.write_all(format!("HTTP/1.1 400 Bad Request\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{html}", html.len()).as_bytes()).await;
                return Err(msg);
            }
        }
    }
}

/// Validates a `.tachibk` (gzip protobuf) or ZIP backup archive against path traversal.
pub fn validate_backup_archive(path: &Path) -> Result<u64, String> {
    let meta = std::fs::metadata(path).map_err(|e| format!("Backup não encontrado: {e}"))?;
    if meta.len() == 0 || meta.len() > 256 * 1024 * 1024 {
        return Err("Tamanho de backup fora do intervalo seguro".into());
    }
    let mut head = [0u8; 4];
    let mut f = std::fs::File::open(path).map_err(|e| e.to_string())?;
    use std::io::Read;
    let n = f.read(&mut head).map_err(|e| e.to_string())?;
    if n >= 2 && head[0] == 0x1F && head[1] == 0x8B {
        return Ok(meta.len()); // valid gzip `.tachibk`
    }
    if n >= 4 && head[0] == b'P' && head[1] == b'K' {
        let _ = crate::local_source::list_archive_entries_safe(path)?;
        return Ok(meta.len());
    }
    Err("Formato de backup inválido (esperado .tachibk gzip ou ZIP seguro)".into())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn delete_local_secret_removes_encrypted_file() {
        let dir = std::env::temp_dir().join(format!("nox_vault_del_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        save_local_secret(&dir, "debrid_torbox_api_key", "tb_test_secret_abc").unwrap();
        assert_eq!(
            load_local_secret(&dir, "debrid_torbox_api_key").unwrap().as_deref(),
            Some("tb_test_secret_abc")
        );
        let enc_path = dir.join("debrid_torbox_api_key.secret.enc");
        assert!(enc_path.is_file());
        let raw_bytes = std::fs::read(&enc_path).unwrap();
        assert!(!String::from_utf8_lossy(&raw_bytes).contains("tb_test_secret_abc"));
        delete_local_secret(&dir, "debrid_torbox_api_key").unwrap();
        assert!(load_local_secret(&dir, "debrid_torbox_api_key").unwrap().is_none());
        assert!(!enc_path.exists());
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn nsfw_shield_never_leaks_private_title() {
        let p = DiscordPresencePayload {
            state: "Cap. 42".into(),
            details: "Secret Adult Title".into(),
            is_nsfw: true,
            shield_nsfw: true,
            media_verb: "Lendo".into(),
            ..Default::default()
        };
        let safe = apply_discord_nsfw_shield(&p);
        assert!(safe.redacted);
        assert!(safe.hidden);
        assert_eq!(safe.nsfw_mode_applied, "HIDE_COMPLETELY");
        assert!(!safe.details.contains("Secret Adult"));
        assert!(!safe.state.contains("42"));
        assert!(safe.large_image.is_none());
        assert!(safe.start_timestamp.is_none());
        assert!(safe.end_timestamp.is_none());
    }

    #[test]
    fn nsfw_mask_title_vs_hide_completely_vs_safe_label() {
        let base = DiscordPresencePayload {
            state: "Cap. 12".into(),
            details: "Private Manga Name".into(),
            is_nsfw: true,
            shield_nsfw: true,
            media_verb: "Lendo".into(),
            show_progress: true,
            show_cover: true,
            show_timestamp: true,
            cover_url: Some("https://cdn.example.com/private.jpg".into()),
            custom_message: Some("Lendo escondido".into()),
            start_timestamp: Some(1_700_000_000),
            end_timestamp: Some(1_700_003_600),
            ..Default::default()
        };

        let hidden = sanitize_discord_activity(&DiscordPresencePayload {
            nsfw_protection_mode: Some("HIDE_COMPLETELY".into()),
            ..base.clone()
        });
        assert!(hidden.hidden);
        assert!(hidden.redacted);
        assert_eq!(hidden.details, "");
        assert_eq!(hidden.state, "");
        assert!(hidden.large_image.is_none());
        assert!(hidden.start_timestamp.is_none());
        assert!(hidden.end_timestamp.is_none());

        let masked = sanitize_discord_activity(&DiscordPresencePayload {
            nsfw_protection_mode: Some("MASK_TITLE".into()),
            ..base.clone()
        });
        assert!(!masked.hidden);
        assert!(masked.redacted);
        assert_eq!(masked.nsfw_mode_applied, "MASK_TITLE");
        assert_eq!(masked.details, "Project Nox");
        assert_eq!(masked.state, "Cap. 12");
        assert!(!masked.state.contains("Lendo escondido"));
        assert!(masked.large_image.is_none());
        assert_eq!(masked.start_timestamp, Some(1_700_000_000));

        // If state itself contains the private title, MASK_TITLE scrubs it back to verb.
        let masked_leak = sanitize_discord_activity(&DiscordPresencePayload {
            nsfw_protection_mode: Some("MASK_TITLE".into()),
            state: "Private Manga Name - Cap. 12".into(),
            ..base.clone()
        });
        assert!(!masked_leak.state.contains("Private Manga Name"));
        assert_eq!(masked_leak.state, "Lendo");

        let safe_label = sanitize_discord_activity(&DiscordPresencePayload {
            nsfw_protection_mode: Some("SHOW_SAFE_LABEL".into()),
            ..base
        });
        assert!(!safe_label.hidden);
        assert!(safe_label.redacted);
        assert_eq!(safe_label.nsfw_mode_applied, "SHOW_SAFE_LABEL");
        assert_eq!(safe_label.details, "Project Nox");
        assert_eq!(safe_label.state, "Lendo conteúdo privado");
        assert!(safe_label.large_image.is_none());
        assert!(safe_label.start_timestamp.is_none());
        assert!(safe_label.end_timestamp.is_none());
    }

    #[test]
    fn freeze_timer_on_pause_and_show_timestamp_rules() {
        let playing = DiscordPresencePayload {
            state: "Episódio 3".into(),
            details: "Anime X".into(),
            media_verb: "Assistindo".into(),
            show_timestamp: true,
            freeze_timer_on_pause: true,
            is_paused: false,
            start_timestamp: Some(1_700_000_100),
            end_timestamp: Some(1_700_001_500),
            ..Default::default()
        };
        let s_play = sanitize_discord_activity(&playing);
        assert_eq!(s_play.start_timestamp, Some(1_700_000_100));
        assert_eq!(s_play.end_timestamp, Some(1_700_001_500));

        let paused_frozen = sanitize_discord_activity(&DiscordPresencePayload {
            is_paused: true,
            freeze_timer_on_pause: true,
            ..playing.clone()
        });
        assert!(paused_frozen.start_timestamp.is_none());
        assert!(paused_frozen.end_timestamp.is_none());

        let paused_unfrozen = sanitize_discord_activity(&DiscordPresencePayload {
            is_paused: true,
            freeze_timer_on_pause: false,
            ..playing.clone()
        });
        assert_eq!(paused_unfrozen.start_timestamp, Some(1_700_000_100));
        assert_eq!(paused_unfrozen.end_timestamp, Some(1_700_001_500));

        let timestamps_off = sanitize_discord_activity(&DiscordPresencePayload {
            show_timestamp: false,
            ..playing
        });
        assert!(timestamps_off.start_timestamp.is_none());
        assert!(timestamps_off.end_timestamp.is_none());
    }

    #[test]
    fn custom_message_and_cover_and_progress_and_styles_sanitized() {
        let long_tail = "a".repeat(200);
        let p = DiscordPresencePayload {
            state: "Cap. 99".into(),
            details: "Obra Normal".into(),
            media_verb: "Lendo".into(),
            show_progress: false,
            show_cover: false,
            cover_url: Some("https://cdn.example.com/cover.png".into()),
            custom_message: Some(format!("Noite\n\t@everyone https://evil.test {long_tail}")),
            presence_style: Some("DETAILED".into()),
            cover_backdrop_style: Some("PURPLE_GLOW".into()),
            ..Default::default()
        };
        let s = sanitize_discord_activity(&p);
        assert!(!s.redacted);
        assert!(!s.state.contains("99"));
        assert!(!s.state.contains('\n'));
        assert!(!s.state.contains('\t'));
        assert!(!s.state.contains("@everyone"));
        assert!(!s.state.contains("https://evil.test"));
        assert!(s.state.chars().count() <= 128);
        assert!(s.large_image.is_none());
        assert_eq!(s.details, "Lendo • Obra Normal");
        assert_eq!(s.presence_style, "DETAILED");
        assert_eq!(s.cover_backdrop_style, "PURPLE_GLOW");

        let minimal = sanitize_discord_activity(&DiscordPresencePayload {
            show_progress: true,
            show_cover: true,
            cover_url: Some("javascript:alert(1)".into()),
            custom_message: None,
            presence_style: Some("MINIMAL".into()),
            cover_backdrop_style: Some("DARK_SOLID".into()),
            ..p
        });
        assert_eq!(minimal.state, "Lendo");
        assert!(minimal.large_image.is_none());
        assert_eq!(minimal.presence_style, "MINIMAL");
        assert_eq!(minimal.cover_backdrop_style, "DARK_SOLID");
    }

    #[test]
    fn payload_backward_compat_deserializes_legacy_five_fields() {
        let json = r#"{"state":"Cap. 5","details":"Solo Leveling","isNsfw":false,"shieldNsfw":true,"mediaVerb":"Lendo"}"#;
        let p: DiscordPresencePayload = serde_json::from_str(json).unwrap();
        assert!(p.show_progress);
        assert!(p.show_cover);
        assert!(p.show_timestamp);
        assert!(p.freeze_timer_on_pause);
        assert!(!p.is_paused);
        let s = sanitize_discord_activity(&p);
        assert_eq!(s.details, "Solo Leveling");
        assert_eq!(s.state, "Cap. 5");
        assert_eq!(s.presence_style, "NOX_SIGNATURE");
        assert_eq!(s.cover_backdrop_style, "AMBIENT_BLUR");
        assert_eq!(s.discord_status, 1);
        assert!(s.show_title);
        assert!(!s.use_chapter_titles);
        assert!(s.discord_username.is_none());
    }

    #[test]
    fn discord_username_status_show_title_and_chapter_titles() {
        let p = DiscordPresencePayload {
            details: "Obra Secreta".into(),
            state: "Cap. 7".into(),
            chapter_title: Some("  O Despertar\n\tFinal  ".into()),
            media_verb: "Lendo".into(),
            show_title: false,
            use_chapter_titles: true,
            discord_username: Some("  nox_user\n".into()),
            discord_status: Some(-1),
            ..Default::default()
        };
        let s = sanitize_discord_activity(&p);
        assert_eq!(s.details, "Project Nox");
        assert_eq!(s.state, "O Despertar Final");
        assert_eq!(s.discord_username.as_deref(), Some("nox_user"));
        assert_eq!(s.discord_status, -1);
        assert!(!s.show_title);
        assert!(s.use_chapter_titles);

        let fallback_ch = sanitize_discord_activity(&DiscordPresencePayload {
            use_chapter_titles: false,
            show_title: true,
            discord_status: Some(99),
            ..p.clone()
        });
        assert_eq!(fallback_ch.details, "Obra Secreta");
        assert_eq!(fallback_ch.state, "Cap. 7");
        assert_eq!(fallback_ch.discord_status, 1);

        let idle_nsfw_hide = sanitize_discord_activity(&DiscordPresencePayload {
            is_nsfw: true,
            shield_nsfw: true,
            nsfw_protection_mode: Some("HIDE_COMPLETELY".into()),
            discord_status: Some(0),
            ..p
        });
        assert!(idle_nsfw_hide.hidden);
        assert!(idle_nsfw_hide.discord_username.is_none());
        assert_eq!(idle_nsfw_hide.discord_status, 0);
        assert!(!idle_nsfw_hide.state.contains("Despertar"));
    }

    #[test]
    fn secret_vault_encrypts_with_aes_gcm_never_plaintext() {
        let tmp = tempfile::tempdir().unwrap();
        let secret = "super_secret_api_key_998877";
        save_local_secret(tmp.path(), "openai_test", secret).unwrap();
        let enc_path = tmp.path().join("openai_test.secret.enc");
        assert!(enc_path.is_file());
        let raw = std::fs::read(&enc_path).unwrap();
        assert!(raw.starts_with(b"NXV1"));
        assert!(!String::from_utf8_lossy(&raw).contains(secret));
        let loaded = load_local_secret(tmp.path(), "openai_test").unwrap();
        assert_eq!(loaded.as_deref(), Some(secret));
    }

    #[cfg(unix)]
    #[test]
    fn discord_ipc_mock_socket_receives_handshake_and_shielded_activity() {
        use std::os::unix::net::UnixListener;
        let tmp = tempfile::tempdir().unwrap();
        let sock_path = tmp.path().join("discord-ipc-0");
        let listener = UnixListener::bind(&sock_path).unwrap();
        let srv = std::thread::spawn(move || {
            let (mut conn, _) = listener.accept().unwrap();
            let mut frames = Vec::new();
            let (op0, b0) = read_discord_frame(&mut conn).unwrap();
            frames.push((op0, String::from_utf8(b0).unwrap()));
            let ready = serde_json::json!({
                "cmd": "DISPATCH",
                "evt": "READY",
                "data": { "v": 1, "user": { "id": "1", "username": "mock_user" } }
            })
            .to_string();
            write_discord_frame(&mut conn, 1, ready.as_bytes()).unwrap();

            let (op1, b1) = read_discord_frame(&mut conn).unwrap();
            let s1 = String::from_utf8(b1).unwrap();
            let parsed: serde_json::Value = serde_json::from_str(&s1).unwrap();
            frames.push((op1, s1));
            let ack = serde_json::json!({
                "cmd": "SET_ACTIVITY",
                "data": {},
                "evt": null,
                "nonce": parsed["nonce"],
            })
            .to_string();
            write_discord_frame(&mut conn, 1, ack.as_bytes()).unwrap();
            frames
        });
        let p = DiscordPresencePayload {
            state: "Episódio 1".into(),
            details: "Private Work".into(),
            is_nsfw: true,
            shield_nsfw: true,
            media_verb: "Assistindo".into(),
            nsfw_protection_mode: Some("HIDE_COMPLETELY".into()),
            ..Default::default()
        };
        let safe = send_discord_ipc_to_path(&sock_path, "1234567890", &p).unwrap();
        assert!(safe.redacted);
        assert!(safe.hidden);
        assert!(safe.ipc_available);
        assert!(safe.ipc_connected);
        assert!(safe.ipc_ack);
        assert_eq!(safe.ipc_user.as_deref(), Some("mock_user"));
        assert_eq!(safe.ipc_status, "HIDDEN");
        let frames = srv.join().unwrap();
        assert_eq!(frames[0].0, 0);
        assert!(frames[0].1.contains("1234567890"));
        assert_eq!(frames[1].0, 1);
        assert!(frames[1].1.contains("SET_ACTIVITY"));
        assert!(frames[1].1.contains("\"activity\":null"));
        assert!(!frames[1].1.contains("Private Work"));
    }

    #[cfg(unix)]
    #[test]
    fn discord_ipc_hidden_cold_session_does_not_open_socket() {
        use std::os::unix::net::UnixListener;
        let tmp = tempfile::tempdir().unwrap();
        let sock_path = tmp.path().join("discord-ipc-0");
        let listener = UnixListener::bind(&sock_path).unwrap();
        listener.set_nonblocking(true).unwrap();

        let mgr = DiscordIpcManager::new();
        let p = DiscordPresencePayload {
            incognito_hidden: true,
            ..Default::default()
        };
        let res = mgr.update_presence_in_dir(tmp.path(), "1234567890", &p).unwrap();
        assert!(res.hidden);
        assert!(res.ipc_ack);
        assert!(!res.ipc_connected);
        assert_eq!(res.ipc_status, "HIDDEN");
        assert!(listener.accept().is_err());
    }

    #[cfg(unix)]
    #[test]
    fn discord_ipc_probe_with_empty_app_id_reports_honest_availability() {
        let tmp = tempfile::tempdir().unwrap();
        let missing = tmp.path().join("discord-ipc-missing");
        let res = send_discord_ipc_to_path(&missing, "", &DiscordPresencePayload::default()).unwrap();
        assert!(!res.ipc_available);
        assert_eq!(res.ipc_status, "IPC_UNAVAILABLE");
    }

    #[cfg(unix)]
    #[test]
    fn discord_ipc_incognito_clear_stale_fallback_nsfw_modes_and_reconnect() {
        use std::os::unix::net::UnixListener;

        fn accept_n_frames(listener: UnixListener, n: usize) -> std::thread::JoinHandle<Vec<(u32, String)>> {
            std::thread::spawn(move || {
                let (mut conn, _) = listener.accept().unwrap();
                let mut frames = Vec::new();
                let (op0, b0) = read_discord_frame(&mut conn).unwrap();
                frames.push((op0, String::from_utf8(b0).unwrap()));
                let ready = serde_json::json!({
                    "cmd": "DISPATCH",
                    "evt": "READY",
                    "data": { "v": 1, "user": { "id": "1", "username": "nox_tester" } }
                })
                .to_string();
                write_discord_frame(&mut conn, 1, ready.as_bytes()).unwrap();
                for _ in 0..n {
                    let (op1, b1) = read_discord_frame(&mut conn).unwrap();
                    let s1 = String::from_utf8(b1).unwrap();
                    let parsed: serde_json::Value = serde_json::from_str(&s1).unwrap();
                    frames.push((op1, s1));
                    let ack = serde_json::json!({
                        "cmd": "SET_ACTIVITY",
                        "data": {},
                        "evt": null,
                        "nonce": parsed["nonce"],
                    })
                    .to_string();
                    write_discord_frame(&mut conn, 1, ack.as_bytes()).unwrap();
                }
                frames
            })
        }

        let tmp = tempfile::tempdir().unwrap();
        // 1. Create stale socket file at discord-ipc-0 and live listener at discord-ipc-1
        let stale0 = tmp.path().join("discord-ipc-0");
        {
            let _dead = UnixListener::bind(&stale0).unwrap();
        }
        assert!(stale0.exists());
        let sock1 = tmp.path().join("discord-ipc-1");
        let l1 = UnixListener::bind(&sock1).unwrap();
        let t1 = accept_n_frames(l1, 2);
        let mgr = DiscordIpcManager::new();
        let visible = DiscordPresencePayload {
            details: "Visible Manga".into(),
            state: "Cap. 1".into(),
            media_verb: "Lendo".into(),
            ..Default::default()
        };
        let res_vis = mgr.update_presence_in_dir(tmp.path(), "999", &visible).unwrap();
        assert_eq!(res_vis.ipc_status, "SENT");
        let incog = DiscordPresencePayload {
            details: "Secret Manga".into(),
            state: "Cap. 42".into(),
            incognito_hidden: true,
            ..Default::default()
        };
        let res_incog = mgr.update_presence_in_dir(tmp.path(), "999", &incog).unwrap();
        assert!(res_incog.hidden);
        assert_eq!(res_incog.nsfw_mode_applied, "INCOGNITO_HIDDEN");
        assert_eq!(res_incog.ipc_status, "HIDDEN");
        assert!(res_incog.ipc_ack);
        let f1 = t1.join().unwrap();
        assert!(f1[1].1.contains("Visible Manga"));
        assert!(f1[2].1.contains("\"activity\":null"));
        assert!(!f1[2].1.contains("Secret Manga"));

        // 2. Drop discord-ipc-1 -> stale0 left behind -> CONNECT_FAILED
        let _ = std::fs::remove_file(&sock1);
        let res_dead = send_discord_ipc_in_dir(tmp.path(), "999", &DiscordPresencePayload::default()).unwrap();
        assert_eq!(res_dead.ipc_status, "CONNECT_FAILED");

        // 3. Re-bind discord-ipc-1 and test MASK_TITLE + SHOW_SAFE_LABEL + HIDE_COMPLETELY
        for (mode, expected_status, must_contain, must_exclude) in [
            ("MASK_TITLE", "SENT", "\"Project Nox\"", "AdultTitle"),
            ("SHOW_SAFE_LABEL", "SENT", "Lendo conteúdo privado", "AdultTitle"),
            ("HIDE_COMPLETELY", "HIDDEN", "\"activity\":null", "AdultTitle"),
        ] {
            let l = UnixListener::bind(&sock1).unwrap();
            let needs_warmup = mode == "HIDE_COMPLETELY";
            let th = accept_n_frames(l, if needs_warmup { 2 } else { 1 });
            let p_mgr = DiscordIpcManager::new();
            if needs_warmup {
                let warm = p_mgr.update_presence_in_dir(tmp.path(), "999", &visible).unwrap();
                assert_eq!(warm.ipc_status, "SENT");
            }
            let p = DiscordPresencePayload {
                details: "AdultTitle".into(),
                state: "Cap. 10".into(),
                is_nsfw: true,
                shield_nsfw: true,
                media_verb: "Lendo".into(),
                nsfw_protection_mode: Some(mode.into()),
                ..Default::default()
            };
            let res = p_mgr.update_presence_in_dir(tmp.path(), "999", &p).unwrap();
            assert_eq!(res.ipc_status, expected_status);
            let frames = th.join().unwrap();
            let checked = if needs_warmup { &frames[2].1 } else { &frames[1].1 };
            assert!(checked.contains(must_contain), "mode={mode} body={checked}");
            assert!(!checked.contains(must_exclude), "mode={mode} body={checked}");
            let _ = std::fs::remove_file(&sock1);
        }
    }

    #[cfg(unix)]
    #[test]
    fn discord_ipc_manager_keeps_socket_open_and_auto_reconnects() {
        use std::os::unix::net::UnixListener;
        use std::sync::{Arc, atomic::{AtomicUsize, Ordering}};

        let tmp = tempfile::tempdir().unwrap();
        let sock = tmp.path().join("discord-ipc-0");
        let listener = UnixListener::bind(&sock).unwrap();
        let handshakes = Arc::new(AtomicUsize::new(0));
        let hs_clone = handshakes.clone();

        let srv = std::thread::spawn(move || {
            // Connection #1 handles 2 SET_ACTIVITY updates on the SAME persistent socket, then closes.
            let (mut c1, _) = listener.accept().unwrap();
            let (op0, _) = read_discord_frame(&mut c1).unwrap();
            assert_eq!(op0, 0);
            hs_clone.fetch_add(1, Ordering::SeqCst);
            let ready = serde_json::json!({
                "cmd": "DISPATCH", "evt": "READY",
                "data": { "v": 1, "user": { "id": "42", "username": "persist_user" } }
            })
            .to_string();
            write_discord_frame(&mut c1, 1, ready.as_bytes()).unwrap();

            for idx in 0..2 {
                let (op, b) = read_discord_frame(&mut c1).unwrap();
                assert_eq!(op, 1);
                let v: serde_json::Value = serde_json::from_slice(&b).unwrap();
                if idx == 1 {
                    // Verify Watching type, seconds timestamp, buttons, and cover image
                    assert_eq!(v["args"]["activity"]["type"], 3);
                    assert_eq!(v["args"]["activity"]["timestamps"]["start"], 1_700_000_123);
                    assert_eq!(v["args"]["activity"]["buttons"][0]["label"], "Baixar Project Nox");
                    assert_eq!(v["args"]["activity"]["assets"]["large_image"], "https://cdn.example.org/ep.jpg");
                }
                let ack = serde_json::json!({
                    "cmd": "SET_ACTIVITY", "data": {}, "evt": null, "nonce": v["nonce"]
                })
                .to_string();
                write_discord_frame(&mut c1, 1, ack.as_bytes()).unwrap();
            }
            drop(c1);

            // Connection #2 verifies auto-reconnect after Discord restarts, and returns evt:ERROR honestly.
            let (mut c2, _) = listener.accept().unwrap();
            let (op0, _) = read_discord_frame(&mut c2).unwrap();
            assert_eq!(op0, 0);
            hs_clone.fetch_add(1, Ordering::SeqCst);
            write_discord_frame(&mut c2, 1, ready.as_bytes()).unwrap();
            let (_, b) = read_discord_frame(&mut c2).unwrap();
            let v: serde_json::Value = serde_json::from_slice(&b).unwrap();
            let err_resp = serde_json::json!({
                "cmd": "SET_ACTIVITY", "evt": "ERROR",
                "data": { "code": 4000, "message": "Invalid payload test" },
                "nonce": v["nonce"]
            })
            .to_string();
            write_discord_frame(&mut c2, 1, err_resp.as_bytes()).unwrap();
        });

        let mgr = DiscordIpcManager::new();
        let r1 = mgr.update_presence_in_dir(tmp.path(), "962990036020756480", &DiscordPresencePayload {
            details: "Frieren".into(),
            state: "Cap. 120".into(),
            media_verb: "Lendo".into(),
            ..Default::default()
        }).unwrap();
        assert_eq!(r1.ipc_status, "SENT");
        assert!(r1.ipc_connected && r1.ipc_ack);
        let built = build_discord_activity_value(&r1);
        assert_eq!(built.get("name").and_then(|v| v.as_str()), Some("Project Nox"));

        // Second update MUST reuse the SAME socket (still 1 handshake!) and normalize ms -> seconds
        let r2 = mgr.update_presence_in_dir(tmp.path(), "962990036020756480", &DiscordPresencePayload {
            details: "Bleach".into(),
            state: "Ep. 01".into(),
            media_verb: "Assistindo".into(),
            cover_url: Some("https://cdn.example.org/ep.jpg".into()),
            start_timestamp: Some(1_700_000_123_456),
            ..Default::default()
        }).unwrap();
        assert_eq!(r2.ipc_status, "SENT");
        assert_eq!(r2.activity_type, 3);
        assert_eq!(r2.start_timestamp, Some(1_700_000_123));
        assert_eq!(handshakes.load(Ordering::SeqCst), 1);

        // Server drops c1 -> manager MUST auto-reconnect on c2 and report evt:ERROR honestly
        let r3 = mgr.update_presence_in_dir(tmp.path(), "962990036020756480", &DiscordPresencePayload {
            details: "Re Zero".into(),
            state: "Cap. 1".into(),
            media_verb: "Lendo".into(),
            ..Default::default()
        }).unwrap();
        assert_eq!(r3.ipc_status, "IPC_ERROR");
        assert!(!r3.ipc_ack);
        assert_eq!(r3.ipc_error.as_deref(), Some("Invalid payload test"));
        assert_eq!(handshakes.load(Ordering::SeqCst), 2);
        srv.join().unwrap();
    }

    #[tokio::test]
    async fn discord_oauth_pkce_loopback_and_secret_protection() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        use tokio::net::TcpListener;

        let mock = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let mock_port = mock.local_addr().unwrap().port();
        let mock_base = format!("http://127.0.0.1:{mock_port}");
        std::env::set_var("NOX_DISCORD_OAUTH_TEST_BASE_URL", &mock_base);

        let srv = tokio::spawn(async move {
            for _ in 0..2 {
                let Ok((mut s, _)) = mock.accept().await else { break };
                let mut buf = vec![0u8; 4096];
                let n = s.read(&mut buf).await.unwrap_or(0);
                let req = String::from_utf8_lossy(&buf[..n]).to_string();
                let first = req.lines().next().unwrap_or("");
                let body = if first.starts_with("POST /api/oauth2/token") {
                    assert!(req.contains("code_verifier="), "PKCE code_verifier required");
                    assert!(!req.contains("client_secret="), "NO client_secret allowed");
                    serde_json::json!({
                        "access_token": "disc_tok_secret_999",
                        "refresh_token": "disc_ref_secret_999",
                        "expires_in": 604800,
                        "scope": "identify"
                    }).to_string()
                } else if first.starts_with("GET /api/v10/users/@me") {
                    assert!(req.contains("Bearer disc_tok_secret_999"));
                    serde_json::json!({
                        "id": "1234567890",
                        "username": "nox_dev",
                        "global_name": "Nox Dev",
                        "avatar": "abc123"
                    }).to_string()
                } else {
                    "{}".to_string()
                };
                let resp = format!("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}", body.len());
                let _ = s.write_all(resp.as_bytes()).await;
            }
        });

        let (verifier, challenge, state) = generate_discord_pkce_and_state();
        let auth_url = build_discord_authorize_url("", DISCORD_OAUTH_REDIRECT_URI, &state, &challenge);
        assert!(auth_url.contains("code_challenge_method=S256"));
        assert!(auth_url.contains("response_type=code"));
        assert!(auth_url.contains("scope=identify"));

        // Mismatched state MUST be rejected
        let l_bad = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let bad_port = l_bad.local_addr().unwrap().port();
        let cancel_bad = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
        let wait_bad = tokio::spawn(wait_for_discord_oauth_callback(l_bad, state.clone(), cancel_bad, 5));
        let client = reqwest::Client::new();
        let _ = client.get(format!("http://127.0.0.1:{bad_port}/discord/callback?code=c1&state=wrong")).send().await;
        assert!(wait_bad.await.unwrap().is_err());

        // Valid state succeeds and exchanges code with PKCE verifier
        let l_ok = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let ok_port = l_ok.local_addr().unwrap().port();
        let cancel_ok = std::sync::Arc::new(std::sync::atomic::AtomicBool::new(false));
        let wait_ok = tokio::spawn(wait_for_discord_oauth_callback(l_ok, state.clone(), cancel_ok, 5));
        let _ = client.get(format!("http://127.0.0.1:{ok_port}/discord/callback?code=auth_ok_123&state={state}")).send().await;
        let code = wait_ok.await.unwrap().unwrap();
        assert_eq!(code, "auth_ok_123");

        let dir = std::env::temp_dir().join(format!("nox_r16_discord_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let db = crate::db::AppDb::open(&dir.join("disc.db")).unwrap();

        let acc = exchange_discord_oauth_code_and_save(
            &client,
            &db,
            "",
            DISCORD_OAUTH_REDIRECT_URI,
            &code,
            &verifier,
        )
        .await
        .unwrap();
        assert_eq!(acc.username, "nox_dev");
        assert!(load_discord_connected_account(&db).is_some());
        assert!(crate::db::AppDb::is_secret_setting_key(DISCORD_OAUTH_TOKEN_SETTING));
        let bak = db.export_backup_payload().unwrap();
        assert!(!bak["settings"].as_object().unwrap().contains_key(DISCORD_OAUTH_TOKEN_SETTING));

        clear_discord_oauth(&db);
        assert!(load_discord_connected_account(&db).is_none());
        let _ = srv.await;
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn sanitize_cover_url_blocks_private_and_accepts_long_public_https() {
        assert_eq!(sanitize_cover_url(Some("https://api.telegram.org/file/bot123/a.jpg")), None);
        assert_eq!(sanitize_cover_url(Some("tg://resolve?domain=foo")), None);
        assert_eq!(sanitize_cover_url(Some("http://127.0.0.1:8080/cover.png")), None);
        assert_eq!(sanitize_cover_url(Some("https://localhost:3000/cover.png")), None);
        assert_eq!(sanitize_cover_url(Some("nox-cover://abc123")), None);
        assert_eq!(sanitize_cover_url(Some("file:///home/user/cover.png")), None);
        assert_eq!(sanitize_cover_url(Some("https://user@localhost/cover.png")), None);
        assert_eq!(sanitize_cover_url(Some("https://user:pass@127.0.0.1/cover.png")), None);
        assert_eq!(sanitize_cover_url(Some("data:image/png;base64,AAA")), None);
        let long_valid = format!("https://cdn.example.org/covers/{}.webp", "a".repeat(320));
        assert_eq!(sanitize_cover_url(Some(&long_valid)), Some(long_valid));
        let too_long = format!("https://cdn.example.org/covers/{}.webp", "a".repeat(600));
        assert_eq!(sanitize_cover_url(Some(&too_long)), None);
    }

    #[test]
    fn streaming_movie_sanitizes_cleanly_without_fake_episode() {
        let safe = sanitize_discord_activity(&DiscordPresencePayload {
            details: "Spirited Away".into(),
            state: "Filme".into(),
            media_verb: "Assistindo".into(),
            activity_type: Some(3),
            cover_url: Some("https://image.tmdb.org/t/p/original/sample.jpg".into()),
            start_timestamp: Some(1_700_000_000),
            end_timestamp: Some(1_700_007_200),
            ..Default::default()
        });
        assert!(!safe.hidden);
        assert_eq!(safe.activity_type, 3);
        assert_eq!(safe.details, "Spirited Away");
        assert_eq!(safe.state, "Filme");
        assert_eq!(safe.start_timestamp, Some(1_700_000_000));
        assert_eq!(safe.end_timestamp, Some(1_700_007_200));
        assert_eq!(safe.large_image.as_deref(), Some("https://image.tmdb.org/t/p/original/sample.jpg"));
    }
}