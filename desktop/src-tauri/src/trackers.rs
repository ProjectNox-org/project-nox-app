//! Official Android Tracker Catalog (15 trackers from `TrackerManager.kt`) +
//! OAuth2 browser/WebView flows (AniList implicit, MAL plain PKCE, ComicK & MangaBaka
//! PKCE S256, Bangumi, Shikimori, Hikka), Kitsu/MangaUpdates credential login,
//! RanobeDB/NovelList/NovelUpdates session auth, self-hosted Enhanced trackers
//! (Komga, Kavita, Suwayomi), encrypted local vault storage, normalized search
//! results, and live progress sync.

use crate::integrations::{delete_local_secret, load_local_secret, save_local_secret};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD, Engine as _};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::path::Path;
use std::sync::{Mutex, OnceLock};
use std::time::Duration;
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::TcpListener;
use url::form_urlencoded;

// Public OAuth client identifiers matching Android TrackerManager (NO client secrets embedded).
const ANILIST_CLIENT_ID: &str = "16329";
const MAL_CLIENT_ID: &str = "c46c9e24640a64dad5be5ca7a1a53a0f";
const BANGUMI_CLIENT_ID: &str = "bgm291665acbd06a4c28";
const SHIKIMORI_CLIENT_ID: &str = "PB9dq8DzI405s7wdtwTdirYqHiyVMh--djnP7lBUqSA";
const COMICK_CLIENT_ID: &str = "SGrUojDvbgqfhSCQbwfCjUPIccYMJdBH";
const MANGABAKA_CLIENT_ID: &str = "zEZYMHXLWsLsafgbvJHXqzGvqQNOdkpo";
const HIKKA_CLIENT_REFERENCE: &str = "598ef1f5-b9d2-4e66-8b65-06949d5e14fc";
const KITSU_CLIENT_ID: &str = "dd031b32d2f56c990b1425efe6c42ad847e7fe3ab46bf1299f05ecd856bdb7dd";

const ANILIST_GRAPHQL_URL: &str = "https://graphql.anilist.co/";
const KITSU_BASE_URL: &str = "https://kitsu.app/api/edge";
const KITSU_OAUTH_URL: &str = "https://kitsu.app/api/oauth/token";
const KITSU_ALGOLIA_APP_ID: &str = "AWQO5J657S";
const KITSU_ALGOLIA_URL: &str = "https://AWQO5J657S-dsn.algolia.net/1/indexes/production_media/query/";
const KITSU_ALGOLIA_MANGA_FILTER: &str = "&facetFilters=%5B%22kind%3Amanga%22%5D&attributesToRetrieve=%5B%22synopsis%22%2C%22averageRating%22%2C%22canonicalTitle%22%2C%22chapterCount%22%2C%22posterImage%22%2C%22startDate%22%2C%22subtype%22%2C%22endDate%22%2C%22id%22%5D";
const KITSU_ALGOLIA_ANIME_FILTER: &str = "&facetFilters=%5B%22kind%3Aanime%22%5D&attributesToRetrieve=%5B%22synopsis%22%2C%22averageRating%22%2C%22canonicalTitle%22%2C%22episodeCount%22%2C%22chapterCount%22%2C%22posterImage%22%2C%22startDate%22%2C%22subtype%22%2C%22endDate%22%2C%22id%22%5D";

const SHIKIMORI_BASE_URL: &str = "https://shikimori.io";
const SHIKIMORI_GRAPHQL_URL: &str = "https://shikimori.io/api/graphql";
const COMICK_OAUTH_URL: &str = "https://comick.dev/api/auth/oauth2";
const COMICK_API_URL: &str = "https://api.comick.dev/integrations/v1";
const COMICK_REDIRECT_URI: &str = "app.mihon://comick-auth";
const COMICK_SCOPES: &str = "library:read library:write offline_access";
const MANGABAKA_BASE_URL: &str = "https://mangabaka.org";
const MANGABAKA_API_URL: &str = "https://api.mangabaka.org";
const MANGABAKA_REDIRECT_URI: &str = "mihon://mangabaka-auth";
const MANGABAKA_SCOPES: &str = "library.read library.write offline_access openid";
const BANGUMI_REDIRECT_URI: &str = "mihon://bangumi-auth";
const SHIKIMORI_REDIRECT_URI: &str = "mihon://shikimori-auth";
const HIKKA_BASE_URL: &str = "https://hikka.io";
const HIKKA_API_URL: &str = "https://api.hikka.io";
const HIKKA_SCOPES: &str = "readlist,read:user-details";
const RANOBEDB_BASE_URL: &str = "https://ranobedb.org";
const RANOBEDB_IMAGES_HOST: &str = "https://images.ranobedb.org";
const NOVELLIST_BE_URL: &str = "https://novellist-be-960019704910.asia-east1.run.app";
const NOVELLIST_SITE_URL: &str = "https://www.novellist.co";
const NOVELUPDATES_BASE_URL: &str = "https://www.novelupdates.com";

static HTTP_CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
static PKCE_PENDING: OnceLock<Mutex<HashMap<String, (String, String)>>> = OnceLock::new();

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrackerCatalogItem {
    pub id: String,
    pub name: String,
    pub desc: String,
    pub media_types: Vec<String>,
    pub auth_kind: String, // "oauth_implicit" | "oauth_pkce" | "credentials" | "webview" | "enhanced"
    pub oauth_hint: String,
}

pub fn tracker_catalog() -> Vec<TrackerCatalogItem> {
    vec![
        TrackerCatalogItem { id: "mal".into(), name: "MyAnimeList".into(), desc: "Mangá, Anime e Light Novel".into(), media_types: vec!["manga".into(), "anime".into(), "novel".into()], auth_kind: "oauth_pkce".into(), oauth_hint: "Login pelo navegador (OAuth2 PKCE)".into() },
        TrackerCatalogItem { id: "anilist".into(), name: "AniList".into(), desc: "Mangá, Anime e Light Novel".into(), media_types: vec!["manga".into(), "anime".into(), "novel".into()], auth_kind: "oauth_implicit".into(), oauth_hint: "Login oficial pelo navegador (OAuth2)".into() },
        TrackerCatalogItem { id: "kitsu".into(), name: "Kitsu".into(), desc: "Mangá, Anime e Light Novel".into(), media_types: vec!["manga".into(), "anime".into(), "novel".into()], auth_kind: "credentials".into(), oauth_hint: "E-mail e senha (OAuth2)".into() },
        TrackerCatalogItem { id: "mangaupdates".into(), name: "MangaUpdates".into(), desc: "Mangá".into(), media_types: vec!["manga".into()], auth_kind: "credentials".into(), oauth_hint: "Usuário e senha".into() },
        TrackerCatalogItem { id: "shikimori".into(), name: "Shikimori".into(), desc: "Mangá, Anime e Light Novel".into(), media_types: vec!["manga".into(), "anime".into(), "novel".into()], auth_kind: "oauth_pkce".into(), oauth_hint: "Navegador ou token OAuth2".into() },
        TrackerCatalogItem { id: "bangumi".into(), name: "Bangumi".into(), desc: "Mangá, Anime e Light Novel".into(), media_types: vec!["manga".into(), "anime".into(), "novel".into()], auth_kind: "oauth_pkce".into(), oauth_hint: "Navegador ou token de acesso".into() },
        TrackerCatalogItem { id: "comick".into(), name: "ComicK".into(), desc: "Mangá".into(), media_types: vec!["manga".into()], auth_kind: "oauth_pkce".into(), oauth_hint: "Login pelo navegador (PKCE S256)".into() },
        TrackerCatalogItem { id: "mangabaka".into(), name: "MangaBaka".into(), desc: "Mangá".into(), media_types: vec!["manga".into()], auth_kind: "oauth_pkce".into(), oauth_hint: "Login pelo navegador (PKCE S256)".into() },
        TrackerCatalogItem { id: "hikka".into(), name: "Hikka".into(), desc: "Mangá e Anime".into(), media_types: vec!["manga".into(), "anime".into()], auth_kind: "oauth_pkce".into(), oauth_hint: "Navegador ou token de acesso".into() },
        TrackerCatalogItem { id: "ranobedb".into(), name: "RanobeDB".into(), desc: "Light Novels".into(), media_types: vec!["novel".into()], auth_kind: "webview".into(), oauth_hint: "Login integrado (WebView / cookie auth_session)".into() },
        TrackerCatalogItem { id: "novellist".into(), name: "NovelList".into(), desc: "Light Novels".into(), media_types: vec!["novel".into()], auth_kind: "webview".into(), oauth_hint: "Login integrado (WebView / sessão Bearer)".into() },
        TrackerCatalogItem { id: "novelupdates".into(), name: "NovelUpdates".into(), desc: "Light Novels".into(), media_types: vec!["novel".into()], auth_kind: "webview".into(), oauth_hint: "Login integrado (WebView / cookie de sessão)".into() },
        TrackerCatalogItem { id: "komga".into(), name: "Komga".into(), desc: "Servidor próprio (Enhanced)".into(), media_types: vec!["manga".into()], auth_kind: "enhanced".into(), oauth_hint: "URL e credenciais / API key".into() },
        TrackerCatalogItem { id: "kavita".into(), name: "Kavita".into(), desc: "Servidor próprio (Enhanced)".into(), media_types: vec!["manga".into(), "novel".into()], auth_kind: "enhanced".into(), oauth_hint: "URL e API key".into() },
        TrackerCatalogItem { id: "suwayomi".into(), name: "Suwayomi".into(), desc: "Servidor próprio (Enhanced)".into(), media_types: vec!["manga".into()], auth_kind: "enhanced".into(), oauth_hint: "URL local GraphQL".into() },
        TrackerCatalogItem { id: "trakt".into(), name: "Trakt".into(), desc: "Filmes, Séries e Desenhos".into(), media_types: vec!["anime".into(), "streaming".into()], auth_kind: "oauth_device".into(), oauth_hint: "Código de dispositivo (sem secret)".into() },
        TrackerCatalogItem { id: "simkl".into(), name: "Simkl".into(), desc: "Filmes, Séries, Desenhos e Animes".into(), media_types: vec!["anime".into(), "streaming".into()], auth_kind: "oauth_device".into(), oauth_hint: "PIN de dispositivo (sem secret)".into() },
    ]
}

fn secret_key(service_id: &str) -> String {
    format!("tracker_{}_token", service_id.trim().to_ascii_lowercase())
}

fn refresh_secret_key(service_id: &str) -> String {
    format!("tracker_{}_refresh", service_id.trim().to_ascii_lowercase())
}

fn client_id_secret_key(service_id: &str) -> String {
    format!("tracker_{}_client_id", service_id.trim().to_ascii_lowercase())
}

/// Removes access token and refresh token for `service_id` from the OS/encrypted vault.
pub fn clear_tracker_secrets(vault_dir: &Path, service_id: &str) {
    let sid = service_id.trim().to_ascii_lowercase();
    let _ = delete_local_secret(vault_dir, &secret_key(&sid));
    let _ = delete_local_secret(vault_dir, &refresh_secret_key(&sid));
}

pub fn save_tracker_client_id(vault_dir: &Path, service_id: &str, client_id: &str) -> Result<(), String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let trimmed = client_id.trim();
    if trimmed.is_empty() {
        return delete_local_secret(vault_dir, &client_id_secret_key(&sid));
    }
    save_local_secret(vault_dir, &client_id_secret_key(&sid), trimmed)
}

pub fn resolve_public_client_id(vault_dir: &Path, service_id: &str) -> Option<String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let env_key = match sid.as_str() {
        "trakt" => "PROJECT_NOX_TRAKT_CLIENT_ID",
        "simkl" => "PROJECT_NOX_SIMKL_CLIENT_ID",
        _ => "",
    };
    if !env_key.is_empty() {
        if let Ok(v) = std::env::var(env_key) {
            let t = v.trim().to_string();
            if !t.is_empty() {
                return Some(t);
            }
        }
    }
    if let Ok(Some(v)) = load_local_secret(vault_dir, &client_id_secret_key(&sid)) {
        let t = v.trim().to_string();
        if !t.is_empty() {
            return Some(t);
        }
    }
    // Fall back to client_id extracted from a previously saved `client_id:access_token` pair.
    if let Ok(Some(raw)) = load_local_secret(vault_dir, &secret_key(&sid)) {
        if let Ok((cid, _)) = parse_client_token_pair(&raw) {
            if !cid.trim().is_empty() {
                return Some(cid);
            }
        }
    }
    None
}

/// Normalizes a RanobeDB `auth_session` cookie (accepts bare value or full Cookie header).
pub fn normalize_ranobedb_cookie(input: &str) -> Option<String> {
    let raw = input.trim();
    if raw.is_empty() || raw.chars().any(|c| c == '\r' || c == '\n' || c.is_control()) {
        return None;
    }
    for part in raw.split(';') {
        let p = part.trim();
        if let Some(val) = p.strip_prefix("auth_session=") {
            let v = val.trim();
            if !v.is_empty() && !v.contains(';') && !v.contains(' ') {
                return Some(format!("auth_session={v}"));
            }
        }
    }
    let bare = raw.strip_prefix("auth_session=").unwrap_or(raw).trim();
    if bare.is_empty() || bare.contains(';') || bare.contains(' ') {
        return None;
    }
    // Reject `key=val` pairs pretending to be a bare cookie value (allow trailing base64 `=`).
    let stripped_pad = bare.trim_end_matches('=');
    if stripped_pad.contains('=') {
        return None;
    }
    Some(format!("auth_session={bare}"))
}

fn is_safe_token(tok: &str) -> bool {
    !tok.is_empty()
        && !tok
            .chars()
            .any(|c| c.is_control() || c.is_whitespace() || matches!(c, ';' | '"' | '\''))
}

/// Normalizes a NovelList Bearer JWT (raw JWT, JSON with `access_token`, or Supabase `base64-...` cookie).
pub fn normalize_novellist_token(input: &str) -> Option<String> {
    let raw = input.trim();
    if raw.is_empty() || raw.chars().any(|c| c == '\r' || c == '\n') {
        return None;
    }
    if let Some(idx) = raw.find("base64-") {
        let rest = &raw[idx + "base64-".len()..];
        let b64: String = rest
            .chars()
            .take_while(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '/' | '=' | '_' | '-'))
            .collect();
        let cleaned = b64.replace('-', "+").replace('_', "/").replace('=', "");
        let pad_len = (4 - (cleaned.len() % 4)) % 4;
        let padded = format!("{cleaned}{}", "=".repeat(pad_len));
        if let Ok(bytes) = base64::engine::general_purpose::STANDARD.decode(&padded) {
            if let Ok(decoded) = String::from_utf8(bytes) {
                if let Ok(v) = serde_json::from_str::<Value>(&decoded) {
                    if let Some(tok) = v.get("access_token").and_then(|x| x.as_str()) {
                        let t = tok.trim();
                        if is_safe_token(t) {
                            return Some(t.to_string());
                        }
                    }
                }
            }
        }
    }
    if raw.starts_with('{') {
        if let Ok(v) = serde_json::from_str::<Value>(raw) {
            if let Some(tok) = v.get("access_token").and_then(|x| x.as_str()) {
                let t = tok.trim();
                if is_safe_token(t) {
                    return Some(t.to_string());
                }
            }
        }
    }
    // Extract raw JWT (`eyJ... . ... . ...`)
    for token in raw.split(|c: char| c.is_whitespace() || c == '"' || c == '\'' || c == ';') {
        let t = token.strip_prefix("Bearer ").unwrap_or(token).trim();
        let parts: Vec<&str> = t.split('.').collect();
        if t.starts_with("eyJ")
            && parts.len() == 3
            && parts.iter().all(|p| !p.is_empty())
            && is_safe_token(t)
        {
            return Some(t.to_string());
        }
    }
    None
}

/// Parses optional external streaming ID prefix (`imdb:tt1234567`, `tmdb:12345`, `tvdb:67890`).
pub fn parse_external_media_id(query: &str) -> Option<(&'static str, String)> {
    let trimmed = query.trim();
    let lower = trimmed.to_ascii_lowercase();
    if let Some(rest) = lower.strip_prefix("imdb:") {
        let id = rest.trim();
        if id.starts_with("tt") && id.len() >= 7 && id[2..].chars().all(|c| c.is_ascii_digit()) {
            return Some(("imdb", id.to_string()));
        }
        return None;
    }
    for (prefix, kind) in [("tmdb:", "tmdb"), ("tvdb:", "tvdb")] {
        if let Some(rest) = lower.strip_prefix(prefix) {
            let id = rest.trim();
            if !id.is_empty() && id.chars().all(|c| c.is_ascii_digit()) {
                return Some((kind, id.to_string()));
            }
            return None;
        }
    }
    if lower.starts_with("tt") && lower.len() >= 7 && lower[2..].chars().all(|c| c.is_ascii_digit()) {
        return Some(("imdb", lower));
    }
    None
}

/// Validates that an external verification URL returned by Trakt/Simkl is HTTPS on an official domain.
pub fn validate_official_verification_url(service_id: &str, raw_url: &str, fallback: &str) -> String {
    let allowed_domains: &[&str] = match service_id.trim().to_ascii_lowercase().as_str() {
        "trakt" => &["trakt.tv"],
        "simkl" => &["simkl.com", "simkl.org"],
        _ => return fallback.to_string(),
    };
    if let Ok(parsed) = url::Url::parse(raw_url.trim()) {
        if parsed.scheme() == "https" {
            if let Some(host) = parsed.host_str().map(|h| h.to_ascii_lowercase()) {
                if allowed_domains.iter().any(|d| host == *d || host.ends_with(&format!(".{d}"))) {
                    return parsed.to_string();
                }
            }
        }
    }
    fallback.to_string()
}

/// Builds a Trakt `/sync/history` or `/sync/watchlist` payload without ever marking an entire show watched for a single episode.
pub fn build_trakt_sync_payload(
    kind: &str,
    id_num: i64,
    status: &str,
    progress: i64,
    season: Option<i64>,
    episode: Option<i64>,
    now_iso: &str,
) -> (&'static str, Value) {
    let st = status.to_ascii_lowercase();
    if matches!(st.as_str(), "plan_to_read" | "planning" | "plantowatch") {
        let body = if kind == "movie" {
            json!({ "movies": [{ "ids": { "trakt": id_num } }] })
        } else {
            json!({ "shows": [{ "ids": { "trakt": id_num } }] })
        };
        return ("/sync/watchlist", body);
    }
    if kind == "movie" {
        return (
            "/sync/history",
            json!({ "movies": [{ "watched_at": now_iso, "ids": { "trakt": id_num } }] }),
        );
    }
    // For shows: if progress <= 0 and not completed, add to watchlist instead of falsely marking Ep. 1 watched.
    if st == "completed" {
        return (
            "/sync/history",
            json!({ "shows": [{ "ids": { "trakt": id_num }, "watched_at": now_iso }] }),
        );
    }
    let ep_opt = episode.filter(|&e| e > 0).or_else(|| if progress > 0 { Some(progress) } else { None });
    let Some(ep_num) = ep_opt else {
        return ("/sync/watchlist", json!({ "shows": [{ "ids": { "trakt": id_num } }] }));
    };
    let s_num = season.filter(|&s| s >= 0).unwrap_or(1);
    (
        "/sync/history",
        json!({
            "shows": [{
                "ids": { "trakt": id_num },
                "seasons": [{
                    "number": s_num,
                    "episodes": [{ "number": ep_num, "watched_at": now_iso }]
                }]
            }]
        }),
    )
}

/// Builds a Simkl sync endpoint and payload respecting movie/show/anime, status, and specific episode progress.
pub fn build_simkl_sync_payload(
    kind: &str,
    id_num: i64,
    status: &str,
    progress: i64,
    season: Option<i64>,
    episode: Option<i64>,
) -> (&'static str, Value) {
    let key = match kind {
        "movie" => "movies",
        "anime" => "anime",
        _ => "shows",
    };
    let st = status.to_ascii_lowercase();
    if matches!(st.as_str(), "plan_to_read" | "planning" | "plantowatch") {
        return ("/sync/add-to-list", json!({ key: [{ "to": "plantowatch", "ids": { "simkl": id_num } }] }));
    }
    if matches!(st.as_str(), "on_hold" | "paused" | "hold") {
        return ("/sync/add-to-list", json!({ key: [{ "to": "hold", "ids": { "simkl": id_num } }] }));
    }
    if st == "dropped" {
        return ("/sync/add-to-list", json!({ key: [{ "to": "dropped", "ids": { "simkl": id_num } }] }));
    }
    if kind == "movie" || st == "completed" {
        return ("/sync/history", json!({ key: [{ "ids": { "simkl": id_num } }] }));
    }
    let ep_opt = episode.filter(|&e| e > 0).or_else(|| if progress > 0 { Some(progress) } else { None });
    let Some(ep_num) = ep_opt else {
        return ("/sync/add-to-list", json!({ key: [{ "to": "watching", "ids": { "simkl": id_num } }] }));
    };
    if kind == "anime" {
        return (
            "/sync/history",
            json!({ "anime": [{ "ids": { "simkl": id_num }, "episodes": [{ "number": ep_num }] }] }),
        );
    }
    let s_num = season.filter(|&s| s >= 0).unwrap_or(1);
    (
        "/sync/history",
        json!({
            "shows": [{
                "ids": { "simkl": id_num },
                "seasons": [{ "number": s_num, "episodes": [{ "number": ep_num }] }]
            }]
        }),
    )
}

fn http_client() -> Result<&'static reqwest::Client, String> {
    if let Some(c) = HTTP_CLIENT.get() {
        return Ok(c);
    }
    let built = reqwest::Client::builder()
        .dns_resolver(std::sync::Arc::new(crate::dns_resolver::NoxDnsResolver))
        .timeout(Duration::from_secs(15))
        .user_agent("ProjectNox-Desktop/0.4.1 (https://github.com/ProjectNox-org/project-nox-app)")
        .build()
        .map_err(|e| e.to_string())?;
    Ok(HTTP_CLIENT.get_or_init(|| built))
}

fn encode_q(s: &str) -> String {
    form_urlencoded::byte_serialize(s.as_bytes()).collect()
}

fn generate_pkce_verifier() -> String {
    let mut bytes = [0u8; 48];
    rand::rngs::OsRng.fill_bytes(&mut bytes);
    hex::encode(bytes)
}

/// Generates an RFC 7636 conformant PKCE S256 pair `(code_verifier, code_challenge)`.
pub fn generate_pkce_s256() -> (String, String) {
    let mut bytes = [0u8; 48];
    rand::rngs::OsRng.fill_bytes(&mut bytes);
    let verifier = URL_SAFE_NO_PAD.encode(bytes);
    let digest = Sha256::digest(verifier.as_bytes());
    let challenge = URL_SAFE_NO_PAD.encode(digest);
    (verifier, challenge)
}

fn generate_oauth_state() -> String {
    let mut bytes = [0u8; 16];
    rand::rngs::OsRng.fill_bytes(&mut bytes);
    URL_SAFE_NO_PAD.encode(bytes)
}

fn store_pkce_pending(service_id: &str, verifier: &str, redirect_uri: &str) {
    let map = PKCE_PENDING.get_or_init(|| Mutex::new(HashMap::new()));
    if let Ok(mut guard) = map.lock() {
        guard.insert(
            service_id.trim().to_ascii_lowercase(),
            (verifier.to_string(), redirect_uri.to_string()),
        );
    }
}

fn take_pkce_pending(service_id: &str) -> Option<(String, String)> {
    let map = PKCE_PENDING.get()?;
    map.lock().ok()?.remove(&service_id.trim().to_ascii_lowercase())
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct OAuthStartResult {
    pub service_id: String,
    pub authorize_url: String,
    pub callback_url: String,
    pub browser_opened: bool,
    pub instructions: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TrackerAuthResult {
    pub service_id: String,
    pub service_name: String,
    pub username: String,
    pub user_id: String,
    pub verified: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TrackerAccountStatus {
    pub service_id: String,
    pub service_name: String,
    pub connected: bool,
    pub valid: bool,
    pub expired: bool,
    pub username: String,
    pub user_id: String,
    pub avatar_url: String,
    pub error: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct DeviceFlowStartResult {
    pub service_id: String,
    pub user_code: String,
    pub device_code: String,
    pub verification_url: String,
    pub expires_in: u64,
    pub interval_sec: u64,
    pub browser_opened: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct RemoteTrackEntry {
    pub service_id: String,
    pub remote_id: String,
    pub status: String,
    pub progress: i64,
    pub score: f64,
    pub total_units: i64,
}

#[derive(Debug, Clone, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
struct SelfHostedConfig {
    server_url: String,
    #[serde(default)]
    username: String,
    #[serde(default)]
    secret: String,
}

fn parse_self_hosted_config(raw: &str) -> Result<SelfHostedConfig, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("Configuração do servidor ausente.".into());
    }
    if trimmed.starts_with('{') {
        let cfg: SelfHostedConfig = serde_json::from_str(trimmed)
            .map_err(|_| "Configuração JSON inválida para servidor próprio.".to_string())?;
        let url = cfg.server_url.trim().trim_end_matches('/').to_string();
        if !(url.starts_with("http://") || url.starts_with("https://")) {
            return Err("A URL do servidor deve começar com http:// ou https://.".into());
        }
        return Ok(SelfHostedConfig {
            server_url: url,
            username: cfg.username.trim().to_string(),
            secret: cfg.secret.trim().to_string(),
        });
    }
    if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        return Ok(SelfHostedConfig {
            server_url: trimmed.trim_end_matches('/').to_string(),
            username: String::new(),
            secret: String::new(),
        });
    }
    Err("Informe a URL do servidor (http:// ou https://) em Configurações > Rastreamento.".into())
}

fn open_system_browser(url: &str) -> bool {
    #[cfg(target_os = "linux")]
    {
        return std::process::Command::new("xdg-open").arg(url).spawn().is_ok();
    }
    #[cfg(target_os = "windows")]
    {
        return std::process::Command::new("rundll32")
            .args(["url.dll,FileProtocolHandler", url])
            .spawn()
            .is_ok();
    }
    #[cfg(target_os = "macos")]
    {
        return std::process::Command::new("open").arg(url).spawn().is_ok();
    }
    #[allow(unreachable_code)]
    false
}

/// Verifies an AniList OAuth2 Bearer token via real GraphQL `Viewer { id name }` query.
pub async fn verify_anilist_token(token: &str) -> Result<(String, String), String> {
    let client = http_client()?;
    let resp = client
        .post(ANILIST_GRAPHQL_URL)
        .bearer_auth(token.trim())
        .json(&json!({ "query": "query { Viewer { id name } }" }))
        .send()
        .await
        .map_err(|e| format!("Falha conectando ao AniList: {e}"))?;
    let status = resp.status();
    let body: Value = resp.json().await.map_err(|e| format!("Resposta inválida do AniList: {e}"))?;
    if !status.is_success() || body.get("errors").is_some() {
        return Err(format!("AniList recusou o token (HTTP {status})."));
    }
    let viewer = body
        .pointer("/data/Viewer")
        .ok_or_else(|| "AniList não retornou dados do perfil Viewer.".to_string())?;
    let id = viewer.get("id").map(|v| v.to_string()).unwrap_or_default();
    let name = viewer
        .get("name")
        .and_then(|v| v.as_str())
        .unwrap_or("AniList User")
        .to_string();
    Ok((id, name))
}

/// Extracts `access_token` from either a raw token string or a full redirect URL (`#access_token=...`).
pub fn extract_token_from_input(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    if let Some(pos) = trimmed.find("access_token=") {
        let rest = &trimmed[pos + "access_token=".len()..];
        let tok = rest.split('&').next().unwrap_or(rest).trim();
        if !tok.is_empty() {
            return Some(tok.to_string());
        }
    }
    if !trimmed.contains(' ') && trimmed.len() >= 16 {
        return Some(trimmed.to_string());
    }
    None
}

/// Extracts an OAuth2 authorization `code` parameter from a redirect URL or query string.
pub fn extract_code_from_input(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return None;
    }
    let query_part = trimmed
        .split_once('?')
        .map(|(_, q)| q)
        .unwrap_or(trimmed)
        .split('#')
        .next()
        .unwrap_or("");
    for (k, v) in form_urlencoded::parse(query_part.as_bytes()) {
        if k == "code" && !v.trim().is_empty() {
            return Some(v.trim().to_string());
        }
    }
    None
}

fn oauth_service_name(sid: &str) -> &'static str {
    match sid {
        "anilist" => "AniList",
        "mal" => "MyAnimeList",
        "bangumi" => "Bangumi",
        "shikimori" => "Shikimori",
        "comick" => "ComicK",
        "mangabaka" => "MangaBaka",
        "hikka" => "Hikka",
        "kitsu" => "Kitsu",
        "mangaupdates" => "MangaUpdates",
        "ranobedb" => "RanobeDB",
        "novellist" => "NovelList",
        "novelupdates" => "NovelUpdates",
        "komga" => "Komga",
        "kavita" => "Kavita",
        "suwayomi" => "Suwayomi",
        "trakt" => "Trakt",
        "simkl" => "Simkl",
        _ => "Tracker",
    }
}

/// Starts browser OAuth for all 7 OAuth services.
/// AniList & MAL use a local loopback listener when possible; ComicK & MangaBaka use
/// PKCE S256 with automatic code exchange upon paste in `complete_token_login`;
/// Bangumi, Shikimori, and Hikka open their official authorize pages without embedding
/// any client secret, accepting a personal access token verified live.
pub async fn start_browser_oauth(
    service_id: &str,
    vault_dir: std::path::PathBuf,
    on_verified: impl FnOnce(TrackerAuthResult) + Send + 'static,
) -> Result<OAuthStartResult, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    match sid.as_str() {
        "anilist" | "mal" => {
            let listener = match TcpListener::bind("127.0.0.1:43821").await {
                Ok(l) => l,
                Err(_) => TcpListener::bind("127.0.0.1:0")
                    .await
                    .map_err(|e| format!("Não foi possível abrir porta loopback local: {e}"))?,
            };
            let port = listener.local_addr().map_err(|e| e.to_string())?.port();
            let callback_url = format!("http://127.0.0.1:{port}/callback");
            let (auth_url, verifier, instructions) = if sid == "anilist" {
                (
                    format!(
                        "https://anilist.co/api/v2/oauth/authorize?client_id={ANILIST_CLIENT_ID}&response_type=token&redirect_uri={}",
                        encode_q(&callback_url)
                    ),
                    String::new(),
                    "Autorize no navegador. O AniList retornará automaticamente para o Project Nox ao confirmar (se o cliente exigir redirecionamento manual, cole a URL ou token abaixo).".to_string(),
                )
            } else {
                let v = generate_pkce_verifier();
                store_pkce_pending("mal", &v, &callback_url);
                let u = format!(
                    "https://myanimelist.net/v1/oauth2/authorize?response_type=code&client_id={MAL_CLIENT_ID}&code_challenge={v}&code_challenge_method=plain&redirect_uri={}",
                    encode_q(&callback_url)
                );
                (
                    u,
                    v,
                    "Autorize no navegador. O MyAnimeList enviará o código automaticamente para o Project Nox (ou cole a URL de retorno abaixo).".to_string(),
                )
            };

            let browser_opened = open_system_browser(&auth_url);
            let sid_bg = sid.clone();
            let cb_bg = callback_url.clone();
            let vault_bg = vault_dir;

            tokio::spawn(async move {
                let mut on_verified = Some(on_verified);
                let deadline = tokio::time::Instant::now() + Duration::from_secs(180);
                loop {
                    let accept_res = tokio::time::timeout_at(deadline, listener.accept()).await;
                    let Ok(Ok((mut sock, _))) = accept_res else { break };
                    let mut buf = vec![0u8; 8192];
                    let n = match sock.read(&mut buf).await {
                        Ok(n) if n > 0 => n,
                        _ => continue,
                    };
                    let req = String::from_utf8_lossy(&buf[..n]).into_owned();
                    let first_line = req.lines().next().unwrap_or("");
                    let mut parts = first_line.split_whitespace();
                    let method = parts.next().unwrap_or("GET");
                    let path = parts.next().unwrap_or("/");

                    if method == "GET" && path.starts_with("/callback") {
                        if let Some(code) = extract_code_from_input(path) {
                            if sid_bg == "mal" {
                                if let Ok(auth) = exchange_mal_code(&code, &verifier, &cb_bg, &vault_bg).await {
                                    if let Some(cb) = on_verified.take() {
                                        cb(auth);
                                    }
                                    let html = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n<html><body style='background:#090610;color:#fff;font-family:sans-serif;text-align:center;padding:48px'><h2>MyAnimeList conectado ao Project Nox!</h2><p>Você já pode fechar esta aba.</p></body></html>";
                                    let _ = sock.write_all(html.as_bytes()).await;
                                    break;
                                }
                            }
                        }
                        let html = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nConnection: close\r\n\r\n<html><body style='background:#090610;color:#fff;font-family:sans-serif;text-align:center;padding:48px'><h2 id='st'>Finalizando conexão com o Project Nox...</h2><script>const h=new URLSearchParams(location.hash.slice(1));const tok=h.get('access_token');if(tok){fetch('/callback-token',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({token:tok})}).then(r=>{document.getElementById('st').textContent=r.ok?'Conectado ao Project Nox! Você pode fechar esta aba.':'Falha verificando token.';});}else{document.getElementById('st').textContent='Token não encontrado na URL.';}</script></body></html>";
                        let _ = sock.write_all(html.as_bytes()).await;
                    } else if method == "POST" && path == "/callback-token" {
                        let body_str = req.split("\r\n\r\n").nth(1).unwrap_or("");
                        let parsed: Value = serde_json::from_str(body_str).unwrap_or(Value::Null);
                        let tok = parsed.get("token").and_then(|v| v.as_str()).unwrap_or("");
                        if !tok.is_empty() && sid_bg == "anilist" {
                            match verify_anilist_token(tok).await {
                                Ok((uid, uname)) => {
                                    let _ = save_local_secret(&vault_bg, &secret_key("anilist"), tok);
                                    if let Some(cb) = on_verified.take() {
                                        cb(TrackerAuthResult {
                                            service_id: "anilist".into(),
                                            service_name: "AniList".into(),
                                            username: uname,
                                            user_id: uid,
                                            verified: true,
                                        });
                                    }
                                    let _ = sock.write_all(b"HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok").await;
                                    break;
                                }
                                Err(_) => {
                                    let _ = sock.write_all(b"HTTP/1.1 401 Unauthorized\r\nContent-Length: 3\r\nConnection: close\r\n\r\nerr").await;
                                }
                            }
                        } else {
                            let _ = sock.write_all(b"HTTP/1.1 400 Bad Request\r\nContent-Length: 3\r\nConnection: close\r\n\r\nbad").await;
                        }
                    } else {
                        let _ = sock.write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").await;
                    }
                }
            });

            Ok(OAuthStartResult {
                service_id: sid,
                authorize_url: auth_url,
                callback_url,
                browser_opened,
                instructions,
            })
        }
        "comick" | "mangabaka" => {
            let (auth_url, verifier) = oauth_authorize_url_for(&sid)?;
            let redirect_uri = if sid == "comick" { COMICK_REDIRECT_URI } else { MANGABAKA_REDIRECT_URI };
            store_pkce_pending(&sid, &verifier, redirect_uri);
            let browser_opened = open_system_browser(&auth_url);
            let name = oauth_service_name(&sid);
            Ok(OAuthStartResult {
                service_id: sid,
                authorize_url: auth_url,
                callback_url: redirect_uri.into(),
                browser_opened,
                instructions: format!(
                    "Autorize no navegador. Ao redirecionar para `{redirect_uri}?code=...`, copie a URL completa (ou um access token) e cole abaixo para concluir via PKCE S256 no {name}."
                ),
            })
        }
        "bangumi" | "shikimori" | "hikka" => {
            let (auth_url, _) = oauth_authorize_url_for(&sid)?;
            let browser_opened = open_system_browser(&auth_url);
            let (cb_hint, instructions) = match sid.as_str() {
                "bangumi" => (
                    BANGUMI_REDIRECT_URI,
                    "A troca automática do código Bangumi exige client_secret de servidor (não embutido neste desktop). Gere um Personal Access Token em https://next.bgm.tv/demo/access-token (ou autorize no navegador) e cole o token abaixo para validar em /v0/me.",
                ),
                "shikimori" => (
                    SHIKIMORI_REDIRECT_URI,
                    "A troca automática do código Shikimori exige client_secret de servidor (não embutido neste desktop). Autorize ou gere um token Bearer OAuth2 e cole abaixo para validar em /api/graphql.",
                ),
                _ => (
                    "https://hikka.io/oauth",
                    "A troca automática do reference Hikka exige client_secret de servidor (não embutido neste desktop). Autorize no navegador e cole seu token de acesso abaixo para validar em /user/me.",
                ),
            };
            Ok(OAuthStartResult {
                service_id: sid,
                authorize_url: auth_url,
                callback_url: cb_hint.into(),
                browser_opened,
                instructions: instructions.into(),
            })
        }
        _ => Err(format!("OAuth pelo navegador não configurado para '{sid}'. Use login/token.")),
    }
}

pub async fn exchange_mal_code(
    code: &str,
    verifier: &str,
    redirect_uri: &str,
    vault_dir: &Path,
) -> Result<TrackerAuthResult, String> {
    let client = http_client()?;
    let resp = client
        .post("https://myanimelist.net/v1/oauth2/token")
        .form(&[
            ("client_id", MAL_CLIENT_ID),
            ("grant_type", "authorization_code"),
            ("code", code),
            ("code_verifier", verifier),
            ("redirect_uri", redirect_uri),
        ])
        .send()
        .await
        .map_err(|e| format!("Falha trocando código MAL: {e}"))?;
    let status = resp.status();
    let val: Value = resp.json().await.map_err(|e| format!("Resposta inválida do MAL: {e}"))?;
    if !status.is_success() {
        return Err(format!("MyAnimeList recusou troca OAuth (HTTP {status})."));
    }
    let access_token = val
        .get("access_token")
        .and_then(|v| v.as_str())
        .ok_or_else(|| "MyAnimeList não retornou access_token.".to_string())?;
    save_local_secret(vault_dir, &secret_key("mal"), access_token)?;
    if let Some(rt) = val.get("refresh_token").and_then(|v| v.as_str()) {
        let _ = save_local_secret(vault_dir, "tracker_mal_refresh", rt);
    }
    let me_resp = client
        .get("https://api.myanimelist.net/v2/users/@me")
        .bearer_auth(access_token)
        .send()
        .await
        .map_err(|e| e.to_string())?;
    let me: Value = me_resp.json().await.map_err(|e| e.to_string())?;
    let uname = me.get("name").and_then(|v| v.as_str()).unwrap_or("MAL User").to_string();
    let uid = me.get("id").map(|v| v.to_string()).unwrap_or_default();
    Ok(TrackerAuthResult {
        service_id: "mal".into(),
        service_name: "MyAnimeList".into(),
        username: uname,
        user_id: uid,
        verified: true,
    })
}

pub async fn exchange_comick_code(
    code: &str,
    verifier: &str,
    redirect_uri: &str,
    vault_dir: &Path,
) -> Result<TrackerAuthResult, String> {
    let client = http_client()?;
    let resp = client
        .post(format!("{COMICK_OAUTH_URL}/token"))
        .header("Accept", "application/json")
        .form(&[
            ("grant_type", "authorization_code"),
            ("client_id", COMICK_CLIENT_ID),
            ("code", code),
            ("redirect_uri", redirect_uri),
            ("code_verifier", verifier),
            ("resource", COMICK_API_URL),
        ])
        .send()
        .await
        .map_err(|e| format!("Falha trocando código ComicK: {e}"))?;
    let status = resp.status();
    let val: Value = resp.json().await.map_err(|e| format!("Resposta inválida do ComicK: {e}"))?;
    if !status.is_success() {
        return Err(format!("ComicK recusou troca OAuth (HTTP {status})."));
    }
    let access_token = val
        .get("access_token")
        .and_then(|v| v.as_str())
        .ok_or_else(|| "ComicK não retornou access_token.".to_string())?;
    save_local_secret(vault_dir, &secret_key("comick"), access_token)?;
    if let Some(rt) = val.get("refresh_token").and_then(|v| v.as_str()) {
        let _ = save_local_secret(vault_dir, "tracker_comick_refresh", rt);
    }
    let (uid, uname) = verify_comick_token(access_token).await.unwrap_or_default();
    Ok(TrackerAuthResult {
        service_id: "comick".into(),
        service_name: "ComicK".into(),
        username: if uname.is_empty() { "ComicK User".into() } else { uname },
        user_id: uid,
        verified: true,
    })
}

pub async fn exchange_mangabaka_code(
    code: &str,
    verifier: &str,
    redirect_uri: &str,
    vault_dir: &Path,
) -> Result<TrackerAuthResult, String> {
    let client = http_client()?;
    let resp = client
        .post(format!("{MANGABAKA_BASE_URL}/auth/oauth2/token"))
        .form(&[
            ("client_id", MANGABAKA_CLIENT_ID),
            ("code", code),
            ("code_verifier", verifier),
            ("code_challenge_method", "S256"),
            ("grant_type", "authorization_code"),
            ("redirect_uri", redirect_uri),
            ("scope", MANGABAKA_SCOPES),
        ])
        .send()
        .await
        .map_err(|e| format!("Falha trocando código MangaBaka: {e}"))?;
    let status = resp.status();
    let val: Value = resp.json().await.map_err(|e| format!("Resposta inválida do MangaBaka: {e}"))?;
    if !status.is_success() {
        return Err(format!("MangaBaka recusou troca OAuth (HTTP {status})."));
    }
    let access_token = val
        .get("access_token")
        .and_then(|v| v.as_str())
        .ok_or_else(|| "MangaBaka não retornou access_token.".to_string())?;
    save_local_secret(vault_dir, &secret_key("mangabaka"), access_token)?;
    if let Some(rt) = val.get("refresh_token").and_then(|v| v.as_str()) {
        let _ = save_local_secret(vault_dir, "tracker_mangabaka_refresh", rt);
    }
    let (uid, uname) = verify_mangabaka_token(access_token).await.unwrap_or_default();
    Ok(TrackerAuthResult {
        service_id: "mangabaka".into(),
        service_name: "MangaBaka".into(),
        username: if uname.is_empty() { "MangaBaka User".into() } else { uname },
        user_id: uid,
        verified: true,
    })
}

async fn verify_bangumi_token(token: &str) -> Result<(String, String), String> {
    let client = http_client()?;
    let resp = client
        .get("https://api.bgm.tv/v0/me")
        .bearer_auth(token.trim())
        .send()
        .await
        .map_err(|e| format!("Falha conectando ao Bangumi: {e}"))?;
    let status = resp.status();
    if !status.is_success() {
        return Err(format!("Bangumi recusou o token (HTTP {status})."));
    }
    let val: Value = resp.json().await.map_err(|e| e.to_string())?;
    let uid = val.get("id").map(json_id_str).unwrap_or_default();
    let uname = val
        .get("nickname")
        .or_else(|| val.get("username"))
        .and_then(|v| v.as_str())
        .unwrap_or("Bangumi User")
        .to_string();
    Ok((uid, uname))
}

async fn verify_shikimori_token(token: &str) -> Result<(String, String), String> {
    let client = http_client()?;
    let resp = client
        .post(SHIKIMORI_GRAPHQL_URL)
        .bearer_auth(token.trim())
        .json(&json!({ "query": "{ currentUser { id nickname } }" }))
        .send()
        .await
        .map_err(|e| format!("Falha conectando ao Shikimori: {e}"))?;
    let status = resp.status();
    if !status.is_success() {
        return Err(format!("Shikimori recusou o token (HTTP {status})."));
    }
    let val: Value = resp.json().await.map_err(|e| e.to_string())?;
    if val.get("errors").is_some() {
        return Err("Shikimori recusou o token na consulta currentUser.".into());
    }
    let cu = val.pointer("/data/currentUser")
        .ok_or_else(|| "Shikimori não retornou currentUser.".to_string())?;
    let uid = cu.get("id").map(json_id_str).unwrap_or_default();
    let uname = cu.get("nickname").and_then(|v| v.as_str()).unwrap_or("Shikimori User").to_string();
    Ok((uid, uname))
}

async fn verify_comick_token(token: &str) -> Result<(String, String), String> {
    let client = http_client()?;
    let resp = client
        .get(format!("{COMICK_API_URL}/me"))
        .bearer_auth(token.trim())
        .header("Accept", "application/json")
        .send()
        .await
        .map_err(|e| format!("Falha conectando ao ComicK: {e}"))?;
    let status = resp.status();
    if !status.is_success() {
        return Err(format!("ComicK recusou o token (HTTP {status})."));
    }
    let val: Value = resp.json().await.map_err(|e| e.to_string())?;
    let uid = val.get("id").or_else(|| val.pointer("/data/id")).map(json_id_str).unwrap_or_default();
    let uname = val
        .get("username")
        .or_else(|| val.pointer("/data/username"))
        .and_then(|v| v.as_str())
        .unwrap_or("ComicK User")
        .to_string();
    Ok((uid, uname))
}

async fn verify_mangabaka_token(token: &str) -> Result<(String, String), String> {
    let client = http_client()?;
    let resp = client
        .get(format!("{MANGABAKA_API_URL}/v1/my/profile"))
        .bearer_auth(token.trim())
        .send()
        .await
        .map_err(|e| format!("Falha conectando ao MangaBaka: {e}"))?;
    let status = resp.status();
    if !status.is_success() {
        return Err(format!("MangaBaka recusou o token (HTTP {status})."));
    }
    let val: Value = resp.json().await.map_err(|e| e.to_string())?;
    let data = val.get("data").unwrap_or(&val);
    let uid = data.get("id").map(json_id_str).unwrap_or_default();
    let uname = data
        .get("username")
        .or_else(|| data.get("name"))
        .and_then(|v| v.as_str())
        .unwrap_or("MangaBaka User")
        .to_string();
    Ok((uid, uname))
}

async fn verify_hikka_token(token: &str) -> Result<(String, String), String> {
    let client = http_client()?;
    let resp = client
        .get(format!("{HIKKA_API_URL}/user/me"))
        .header("auth", token.trim())
        .header("Accept", "application/json")
        .send()
        .await
        .map_err(|e| format!("Falha conectando ao Hikka: {e}"))?;
    let status = resp.status();
    if !status.is_success() {
        return Err(format!("Hikka recusou o token (HTTP {status})."));
    }
    let val: Value = resp.json().await.map_err(|e| e.to_string())?;
    let uid = val.get("id").or_else(|| val.get("username")).map(json_id_str).unwrap_or_default();
    let uname = val
        .get("username")
        .or_else(|| val.get("nickname"))
        .and_then(|v| v.as_str())
        .unwrap_or("Hikka User")
        .to_string();
    Ok((uid, uname))
}

/// Official OAuth2 authorize URL with explicit PKCE verifier, CSRF state, and redirect URI. Never embeds client secrets.
pub fn oauth_authorize_url_with_state(service_id: &str) -> Result<(String, String, String, String), String> {
    match service_id.trim().to_ascii_lowercase().as_str() {
        "anilist" => Ok((
            format!("https://anilist.co/api/v2/oauth/authorize?client_id={ANILIST_CLIENT_ID}&response_type=token"),
            String::new(),
            String::new(),
            String::new(),
        )),
        "mal" => {
            let v = generate_pkce_verifier();
            let state = generate_oauth_state();
            let redirect_uri = "nox://mal-auth";
            Ok((
                format!(
                    "https://myanimelist.net/v1/oauth2/authorize?response_type=code&client_id={MAL_CLIENT_ID}&code_challenge={v}&code_challenge_method=plain&redirect_uri={}&state={}",
                    encode_q(redirect_uri),
                    encode_q(&state),
                ),
                v,
                state,
                redirect_uri.to_string(),
            ))
        }
        "bangumi" => Ok((
            format!(
                "https://bgm.tv/oauth/authorize?client_id={BANGUMI_CLIENT_ID}&response_type=code&redirect_uri={}",
                encode_q(BANGUMI_REDIRECT_URI)
            ),
            String::new(),
            String::new(),
            BANGUMI_REDIRECT_URI.to_string(),
        )),
        "shikimori" => Ok((
            format!(
                "{SHIKIMORI_BASE_URL}/oauth/authorize?client_id={SHIKIMORI_CLIENT_ID}&redirect_uri={}&response_type=code",
                encode_q(SHIKIMORI_REDIRECT_URI)
            ),
            String::new(),
            String::new(),
            SHIKIMORI_REDIRECT_URI.to_string(),
        )),
        "comick" => {
            let (verifier, challenge) = generate_pkce_s256();
            let state = generate_oauth_state();
            Ok((
                format!(
                    "{COMICK_OAUTH_URL}/authorize?response_type=code&client_id={COMICK_CLIENT_ID}&redirect_uri={}&scope={}&resource={}&state={}&code_challenge={challenge}&code_challenge_method=S256",
                    encode_q(COMICK_REDIRECT_URI),
                    encode_q(COMICK_SCOPES),
                    encode_q(COMICK_API_URL),
                    encode_q(&state),
                ),
                verifier,
                state,
                COMICK_REDIRECT_URI.to_string(),
            ))
        }
        "mangabaka" => {
            let (verifier, challenge) = generate_pkce_s256();
            let state = generate_oauth_state();
            Ok((
                format!(
                    "{MANGABAKA_BASE_URL}/auth/oauth2/authorize?client_id={MANGABAKA_CLIENT_ID}&code_challenge={challenge}&code_challenge_method=S256&response_type=code&scope={}&redirect_uri={}&state={}",
                    encode_q(MANGABAKA_SCOPES),
                    encode_q(MANGABAKA_REDIRECT_URI),
                    encode_q(&state),
                ),
                verifier,
                state,
                MANGABAKA_REDIRECT_URI.to_string(),
            ))
        }
        "hikka" => Ok((
            format!(
                "{HIKKA_BASE_URL}/oauth?reference={HIKKA_CLIENT_REFERENCE}&scope={}",
                encode_q(HIKKA_SCOPES)
            ),
            String::new(),
            String::new(),
            String::new(),
        )),
        other => Err(format!("OAuth automático via navegador não configurado para '{other}'.")),
    }
}

/// Official OAuth2 authorize URL for all 7 OAuth services. Never embeds client secrets.
pub fn oauth_authorize_url_for(service_id: &str) -> Result<(String, String), String> {
    let (url, verifier, _, _) = oauth_authorize_url_with_state(service_id)?;
    Ok((url, verifier))
}

fn json_id_str(v: &Value) -> String {
    v.as_str()
        .map(str::to_string)
        .unwrap_or_else(|| if v.is_null() { String::new() } else { v.to_string() })
}

fn strip_html_basic(raw: &str) -> String {
    let normalized = raw
        .replace("<br/>", " ")
        .replace("<br />", " ")
        .replace("<br>", " ")
        .replace("<BR>", " ")
        .replace("</p>", " ")
        .replace("<i>", "")
        .replace("</i>", "")
        .replace("<b>", "")
        .replace("</b>", "");
    let mut out = String::with_capacity(normalized.len());
    let mut in_tag = false;
    for ch in normalized.chars() {
        match ch {
            '<' => in_tag = true,
            '>' => in_tag = false,
            _ if !in_tag => out.push(ch),
            _ => {}
        }
    }
    let decoded = out
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#039;", "'")
        .replace("&nbsp;", " ");
    decoded.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn normalize_score_10(raw: Option<f64>, out_of_100: bool) -> Value {
    let Some(mut v) = raw else { return Value::Null };
    if !v.is_finite() || v <= 0.0 {
        return Value::Null;
    }
    if out_of_100 || v > 10.0 {
        v /= 10.0;
    }
    let rounded = (v * 100.0).round() / 100.0;
    json!(rounded)
}

fn format_epoch_date(sec: Option<i64>) -> String {
    sec.filter(|&s| s > 0)
        .and_then(|s| chrono::DateTime::from_timestamp(s, 0))
        .map(|dt| dt.format("%Y-%m-%d").to_string())
        .unwrap_or_default()
}

fn humanize_status(raw: &str) -> String {
    let s = raw.trim().replace('_', " ");
    if s.is_empty() {
        return String::new();
    }
    let lower = s.to_ascii_lowercase();
    match lower.as_str() {
        "releasing" | "ongoing" | "currently airing" | "publishing" => "Ongoing".into(),
        "finished" | "completed" | "finished airing" => "Completed".into(),
        "not yet released" | "not yet aired" | "anons" | "upcoming" => "Upcoming".into(),
        "hiatus" | "paused" => "Hiatus".into(),
        "cancelled" | "canceled" | "discontinued" => "Cancelled".into(),
        _ => {
            let mut chars = lower.chars();
            match chars.next() {
                Some(first) => format!("{}{}", first.to_ascii_uppercase(), chars.as_str()),
                None => String::new(),
            }
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn normalized_item(
    id: String,
    title: String,
    cover: String,
    author: String,
    media_type: String,
    start_date: String,
    publishing_status: String,
    score: Value,
    synopsis: String,
    total_units: i64,
    tracking_url: String,
) -> Value {
    json!({
        "id": id,
        "title": title,
        "cover": cover,
        "author": author,
        "mediaType": media_type,
        "startDate": start_date,
        "publishingStatus": publishing_status,
        "score": score,
        "synopsis": strip_html_basic(&synopsis),
        "totalUnits": total_units.max(0),
        "trackingUrl": tracking_url,
    })
}

fn normalize_anilist_results(val: &Value, media_type: &str) -> Vec<Value> {
    val.pointer("/data/Page/media")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .map(|n| {
                    let id = n.get("id").map(json_id_str).unwrap_or_default();
                    let title = n
                        .pointer("/title/userPreferred")
                        .or_else(|| n.pointer("/title/romaji"))
                        .or_else(|| n.pointer("/title/english"))
                        .or_else(|| n.pointer("/title/native"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let cover = n
                        .pointer("/coverImage/large")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let author = n
                        .pointer("/staff/edges")
                        .and_then(|v| v.as_array())
                        .map(|edges| {
                            edges
                                .iter()
                                .filter(|e| {
                                    let role = e.get("role").and_then(|v| v.as_str()).unwrap_or("");
                                    role.contains("Story") || role.contains("Original") || role.contains("Author")
                                })
                                .filter_map(|e| {
                                    e.pointer("/node/name/userPreferred")
                                        .or_else(|| e.pointer("/node/name/full"))
                                        .or_else(|| e.pointer("/node/name/native"))
                                        .and_then(|v| v.as_str())
                                })
                                .take(2)
                                .collect::<Vec<_>>()
                                .join(", ")
                        })
                        .unwrap_or_default();
                    let country = n.get("countryOfOrigin").and_then(|v| v.as_str()).unwrap_or("");
                    let fmt = n.get("format").and_then(|v| v.as_str()).unwrap_or("");
                    let resolved_type = match fmt {
                        "MANGA" => match country {
                            "KR" => "Manhwa",
                            "CN" | "TW" => "Manhua",
                            _ => "Manga",
                        },
                        "NOVEL" => "Light Novel",
                        "" => if media_type.eq_ignore_ascii_case("anime") { "Anime" } else { "Manga" },
                        other => other,
                    }
                    .replace('_', " ");
                    let y = n.pointer("/startDate/year").and_then(|v| v.as_i64()).unwrap_or(0);
                    let m = n.pointer("/startDate/month").and_then(|v| v.as_i64()).unwrap_or(0);
                    let d = n.pointer("/startDate/day").and_then(|v| v.as_i64()).unwrap_or(0);
                    let start_date = match (y, m, d) {
                        (y, m, d) if y > 0 && m > 0 && d > 0 => format!("{y:04}-{m:02}-{d:02}"),
                        (y, m, _) if y > 0 && m > 0 => format!("{y:04}-{m:02}"),
                        (y, _, _) if y > 0 => format!("{y:04}"),
                        _ => String::new(),
                    };
                    let status = humanize_status(n.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                    let score = normalize_score_10(n.get("averageScore").and_then(|v| v.as_f64()), true);
                    let synopsis = n.get("description").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let total = n
                        .get("episodes")
                        .or_else(|| n.get("chapters"))
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0);
                    let path_seg = if media_type.eq_ignore_ascii_case("anime") { "anime" } else { "manga" };
                    let tracking_url = if id.is_empty() {
                        String::new()
                    } else {
                        format!("https://anilist.co/{path_seg}/{id}")
                    };
                    normalized_item(id, title, cover, author, resolved_type, start_date, status, score, synopsis, total, tracking_url)
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_mal_results(val: &Value, media_type: &str) -> Vec<Value> {
    let is_anime = media_type.eq_ignore_ascii_case("anime");
    let is_novel = media_type.eq_ignore_ascii_case("novel");
    val.get("data")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|row| {
                    let n = row.get("node")?;
                    let raw_mt = n.get("media_type").and_then(|v| v.as_str()).unwrap_or("");
                    if !is_anime && !is_novel && raw_mt.contains("novel") {
                        return None;
                    }
                    let id = n.get("id")?.to_string();
                    let title = n.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let cover = n
                        .pointer("/main_picture/large")
                        .or_else(|| n.pointer("/main_picture/medium"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let author = n
                        .get("authors")
                        .and_then(|v| v.as_array())
                        .map(|list| {
                            list.iter()
                                .filter(|a| a.get("role").and_then(|v| v.as_str()).unwrap_or("").contains("Story"))
                                .filter_map(|a| {
                                    let first = a.pointer("/node/first_name").and_then(|v| v.as_str()).unwrap_or("");
                                    let last = a.pointer("/node/last_name").and_then(|v| v.as_str()).unwrap_or("");
                                    let full = format!("{first} {last}").trim().to_string();
                                    if full.is_empty() { None } else { Some(full) }
                                })
                                .take(2)
                                .collect::<Vec<_>>()
                                .join(", ")
                        })
                        .unwrap_or_default();
                    let start_date = n.get("start_date").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let status = humanize_status(n.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                    let score = normalize_score_10(n.get("mean").and_then(|v| v.as_f64()), false);
                    let synopsis = n.get("synopsis").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let total = if is_anime {
                        n.get("num_episodes").or_else(|| n.get("num_chapters"))
                    } else {
                        n.get("num_chapters").or_else(|| n.get("num_episodes"))
                    }
                    .and_then(|v| v.as_i64())
                    .unwrap_or(0);
                    let mt_label = humanize_status(raw_mt);
                    let seg = if is_anime { "anime" } else { "manga" };
                    let tracking_url = format!("https://myanimelist.net/{seg}/{id}");
                    Some(normalized_item(id, title, cover, author, mt_label, start_date, status, score, synopsis, total, tracking_url))
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_kitsu_algolia_results(val: &Value, media_type: &str) -> Vec<Value> {
    let is_anime = media_type.eq_ignore_ascii_case("anime");
    let is_novel = media_type.eq_ignore_ascii_case("novel");
    val.get("hits")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|n| {
                    let subtype = n.get("subtype").and_then(|v| v.as_str()).unwrap_or("");
                    if !is_anime && !is_novel && subtype.eq_ignore_ascii_case("novel") {
                        return None;
                    }
                    let id = n.get("id").map(json_id_str).unwrap_or_default();
                    let title = n.get("canonicalTitle").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let cover = n
                        .pointer("/posterImage/small")
                        .or_else(|| n.pointer("/posterImage/medium"))
                        .or_else(|| n.pointer("/posterImage/original"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let start_date = format_epoch_date(n.get("startDate").and_then(|v| v.as_i64()));
                    let status = if n.get("endDate").is_some_and(|v| !v.is_null()) {
                        "Completed"
                    } else {
                        "Ongoing"
                    }
                    .to_string();
                    let score = normalize_score_10(n.get("averageRating").and_then(|v| v.as_f64()), true);
                    let synopsis = n.get("synopsis").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let total = n
                        .get("episodeCount")
                        .or_else(|| n.get("chapterCount"))
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0);
                    let seg = if is_anime { "anime" } else { "manga" };
                    let tracking_url = if id.is_empty() { String::new() } else { format!("https://kitsu.app/{seg}/{id}") };
                    Some(normalized_item(id, title, cover, String::new(), humanize_status(subtype), start_date, status, score, synopsis, total, tracking_url))
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_kitsu_edge_results(val: &Value, media_type: &str) -> Vec<Value> {
    let is_anime = media_type.eq_ignore_ascii_case("anime");
    let is_novel = media_type.eq_ignore_ascii_case("novel");
    val.get("data")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|n| {
                    let attrs = n.get("attributes")?;
                    let subtype = attrs.get("subtype").and_then(|v| v.as_str()).unwrap_or("");
                    if !is_anime && !is_novel && subtype.eq_ignore_ascii_case("novel") {
                        return None;
                    }
                    let id = n.get("id").map(json_id_str).unwrap_or_default();
                    let title = attrs.get("canonicalTitle").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let cover = attrs
                        .pointer("/posterImage/small")
                        .or_else(|| attrs.pointer("/posterImage/medium"))
                        .or_else(|| attrs.pointer("/posterImage/original"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let start_date = attrs.get("startDate").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let status = humanize_status(attrs.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                    let score_num = attrs
                        .get("averageRating")
                        .and_then(|v| v.as_f64().or_else(|| v.as_str().and_then(|s| s.parse::<f64>().ok())));
                    let score = normalize_score_10(score_num, true);
                    let synopsis = attrs.get("synopsis").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let total = attrs
                        .get("chapterCount")
                        .or_else(|| attrs.get("episodeCount"))
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0);
                    let seg = if is_anime { "anime" } else { "manga" };
                    let tracking_url = if id.is_empty() { String::new() } else { format!("https://kitsu.app/{seg}/{id}") };
                    Some(normalized_item(id, title, cover, String::new(), humanize_status(subtype), start_date, status, score, synopsis, total, tracking_url))
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_mangaupdates_results(val: &Value) -> Vec<Value> {
    val.get("results")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|r| {
                    let rec = r.get("record")?;
                    let id = rec.get("series_id")?.to_string();
                    let title = strip_html_basic(rec.get("title").and_then(|v| v.as_str()).unwrap_or(""));
                    let cover = rec
                        .pointer("/image/url/original")
                        .or_else(|| rec.pointer("/image/url/thumb"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let media_type = rec.get("type").and_then(|v| v.as_str()).unwrap_or("Manga").to_string();
                    let start_date = rec.get("year").map(json_id_str).unwrap_or_default();
                    let score = normalize_score_10(rec.get("bayesian_rating").and_then(|v| v.as_f64()), false);
                    let synopsis = rec.get("description").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let total = rec.get("latest_chapter").and_then(|v| v.as_i64()).unwrap_or(0);
                    let tracking_url = rec.get("url").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    Some(normalized_item(id, title, cover, String::new(), media_type, start_date, String::new(), score, synopsis, total, tracking_url))
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_shikimori_graphql_results(val: &Value, media_type: &str) -> Vec<Value> {
    let is_anime = media_type.eq_ignore_ascii_case("anime");
    let field = if is_anime { "animes" } else { "mangas" };
    val.pointer(&format!("/data/{field}"))
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .map(|n| {
                    let id = n.get("id").map(json_id_str).unwrap_or_default();
                    let title = n.get("name").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let cover = n
                        .pointer("/poster/mainUrl")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let author = n
                        .get("personRoles")
                        .and_then(|v| v.as_array())
                        .map(|roles| {
                            roles
                                .iter()
                                .filter(|r| {
                                    r.get("rolesEn")
                                        .and_then(|v| v.as_array())
                                        .is_some_and(|arr| arr.iter().any(|x| x.as_str().unwrap_or("").contains("Story")))
                                })
                                .filter_map(|r| r.pointer("/person/name").and_then(|v| v.as_str()))
                                .take(2)
                                .collect::<Vec<_>>()
                                .join(", ")
                        })
                        .unwrap_or_default();
                    let start_date = n.pointer("/airedOn/date").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let status = humanize_status(n.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                    let score = normalize_score_10(n.get("score").and_then(|v| v.as_f64()), false);
                    let synopsis = n.get("description").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let total = n
                        .get("episodes")
                        .or_else(|| n.get("chapters"))
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0);
                    let kind = humanize_status(n.get("kind").and_then(|v| v.as_str()).unwrap_or(""));
                    let raw_url = n.get("url").and_then(|v| v.as_str()).unwrap_or("");
                    let tracking_url = if raw_url.starts_with("http") {
                        raw_url.to_string()
                    } else if !raw_url.is_empty() {
                        format!("{SHIKIMORI_BASE_URL}{raw_url}")
                    } else {
                        String::new()
                    };
                    normalized_item(id, title, cover, author, kind, start_date, status, score, synopsis, total, tracking_url)
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_shikimori_rest_results(val: &Value, media_type: &str) -> Vec<Value> {
    let ep = if media_type.eq_ignore_ascii_case("anime") { "animes" } else { "mangas" };
    val.as_array()
        .map(|arr| {
            arr.iter()
                .map(|n| {
                    let id = n.get("id").map(json_id_str).unwrap_or_default();
                    let title = n.get("name").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let cover = n
                        .pointer("/image/preview")
                        .and_then(|v| v.as_str())
                        .map(|s| if s.starts_with("http") { s.to_string() } else { format!("{SHIKIMORI_BASE_URL}{s}") })
                        .unwrap_or_default();
                    let start_date = n.get("aired_on").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let status = humanize_status(n.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                    let score = normalize_score_10(
                        n.get("score").and_then(|v| v.as_f64().or_else(|| v.as_str().and_then(|s| s.parse::<f64>().ok()))),
                        false,
                    );
                    let total = n.get("chapters").or_else(|| n.get("episodes")).and_then(|v| v.as_i64()).unwrap_or(0);
                    let kind = humanize_status(n.get("kind").and_then(|v| v.as_str()).unwrap_or(""));
                    let tracking_url = if id.is_empty() { String::new() } else { format!("{SHIKIMORI_BASE_URL}/{ep}/{id}") };
                    normalized_item(id, title, cover, String::new(), kind, start_date, status, score, String::new(), total, tracking_url)
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_bangumi_results(val: &Value, media_type: &str) -> Vec<Value> {
    let is_anime = media_type.eq_ignore_ascii_case("anime");
    let is_novel = media_type.eq_ignore_ascii_case("novel");
    val.get("data")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|n| {
                    let platform = n.get("platform").and_then(|v| v.as_str()).unwrap_or("");
                    if !is_anime && !is_novel && !platform.is_empty() && platform != "漫画" {
                        return None;
                    }
                    let id = n.get("id").map(json_id_str).unwrap_or_default();
                    let name_cn = n.get("name_cn").and_then(|v| v.as_str()).unwrap_or("");
                    let name = n.get("name").and_then(|v| v.as_str()).unwrap_or("");
                    let title = if name_cn.trim().is_empty() { name } else { name_cn }.to_string();
                    let cover = n
                        .pointer("/images/common")
                        .or_else(|| n.pointer("/images/medium"))
                        .or_else(|| n.pointer("/images/small"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let start_date = n.get("date").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let score = normalize_score_10(n.pointer("/rating/score").and_then(|v| v.as_f64()), false);
                    let synopsis = n.get("summary").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let total = n.get("eps").or_else(|| n.get("volumes")).and_then(|v| v.as_i64()).unwrap_or(0);
                    let tracking_url = if id.is_empty() { String::new() } else { format!("https://bangumi.tv/subject/{id}") };
                    let mt = if !platform.is_empty() { platform } else if is_anime { "Anime" } else { "Manga" }.to_string();
                    Some(normalized_item(id, title, cover, String::new(), mt, start_date, String::new(), score, synopsis, total, tracking_url))
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_comick_results(val: &Value) -> Vec<Value> {
    let rows = val
        .get("data")
        .and_then(|v| v.as_array())
        .or_else(|| val.as_array());
    rows.map(|arr| {
        arr.iter()
            .map(|n| {
                let id = n.get("hid").or_else(|| n.get("id")).map(json_id_str).unwrap_or_default();
                let title = n.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let cover = n
                    .get("cover_url")
                    .and_then(|v| v.as_str())
                    .map(str::to_string)
                    .or_else(|| {
                        n.pointer("/md_covers/0/b2key")
                            .and_then(|v| v.as_str())
                            .map(|k| format!("https://meo.comick.pictures/{k}"))
                    })
                    .unwrap_or_default();
                let country = n.get("country").and_then(|v| v.as_str()).unwrap_or("");
                let media_type = match country {
                    "kr" => "Manhwa",
                    "cn" => "Manhua",
                    "fr" => "Manfra",
                    _ => "Manga",
                }
                .to_string();
                let start_date = n.get("year").map(json_id_str).unwrap_or_default();
                let status = match n.get("status").and_then(|v| v.as_i64()) {
                    Some(1) => "Ongoing",
                    Some(2) => "Completed",
                    Some(3) => "Cancelled",
                    Some(4) => "Hiatus",
                    _ => "",
                }
                .to_string();
                let score = normalize_score_10(n.get("bayesian_rating").and_then(|v| v.as_f64()), false);
                let synopsis = n.get("description").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let total = n.get("last_chapter").and_then(|v| v.as_i64()).unwrap_or(0);
                let tracking_url = n.get("url").and_then(|v| v.as_str()).unwrap_or("").to_string();
                normalized_item(id, title, cover, String::new(), media_type, start_date, status, score, synopsis, total, tracking_url)
            })
            .collect()
    })
    .unwrap_or_default()
}

fn choose_mangabaka_title(n: &Value) -> String {
    let priorities = ["en", "ja-Latn", "ja", "ko-Latn", "ko", "zh-Latn", "zh"];
    if let Some(titles) = n.get("titles").and_then(|v| v.as_array()) {
        for lang in priorities {
            let best = titles
                .iter()
                .filter(|t| t.get("language").and_then(|v| v.as_str()) == Some(lang))
                .min_by_key(|t| {
                    if t.get("is_primary").and_then(|v| v.as_bool()).unwrap_or(false) {
                        0
                    } else if t.get("traits").and_then(|v| v.as_array()).is_some_and(|a| a.iter().any(|x| x.as_str() == Some("official"))) {
                        1
                    } else {
                        2
                    }
                });
            if let Some(s) = best.and_then(|t| t.get("title").and_then(|v| v.as_str())) {
                if !s.trim().is_empty() {
                    return s.to_string();
                }
            }
        }
        if let Some(s) = titles.first().and_then(|t| t.get("title").and_then(|v| v.as_str())) {
            return s.to_string();
        }
    }
    n.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string()
}

fn normalize_mangabaka_results(val: &Value) -> Vec<Value> {
    val.get("data")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .take(15)
                .map(|n| {
                    let id = n.get("id").map(json_id_str).unwrap_or_default();
                    let title = choose_mangabaka_title(n);
                    let cover = n
                        .pointer("/cover/x250/x1")
                        .or_else(|| n.pointer("/cover/x250"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let author = n
                        .get("authors")
                        .and_then(|v| v.as_array())
                        .map(|a| a.iter().filter_map(|x| x.as_str()).take(2).collect::<Vec<_>>().join(", "))
                        .unwrap_or_default();
                    let media_type = humanize_status(n.get("type").and_then(|v| v.as_str()).unwrap_or("manga"));
                    let start_date = n
                        .pointer("/published/start_date")
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let status = humanize_status(n.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                    let score = normalize_score_10(n.get("rating").and_then(|v| v.as_f64()), false);
                    let synopsis = n.get("description").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let total = n.get("total_chapters").and_then(|v| v.as_i64()).unwrap_or(0);
                    let tracking_url = if id.is_empty() { String::new() } else { format!("{MANGABAKA_BASE_URL}/{id}") };
                    normalized_item(id, title, cover, author, media_type, start_date, status, score, synopsis, total, tracking_url)
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_hikka_results(val: &Value, media_type: &str) -> Vec<Value> {
    let ep = if media_type.eq_ignore_ascii_case("anime") { "anime" } else { "manga" };
    val.get("list")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .map(|n| {
                    let id = n.get("slug").map(json_id_str).unwrap_or_default();
                    let title = n
                        .get("title_en")
                        .or_else(|| n.get("title_ua"))
                        .or_else(|| n.get("title_original"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let cover = n.get("image").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let start_date = format_epoch_date(n.get("start_date").and_then(|v| v.as_i64()));
                    let status = humanize_status(n.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                    let score = normalize_score_10(n.get("score").and_then(|v| v.as_f64()), false);
                    let mt = humanize_status(n.get("media_type").and_then(|v| v.as_str()).unwrap_or(ep));
                    let total = n
                        .get("episodes_total")
                        .or_else(|| n.get("chapters"))
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0);
                    let tracking_url = if id.is_empty() { String::new() } else { format!("{HIKKA_BASE_URL}/{ep}/{id}") };
                    normalized_item(id, title, cover, String::new(), mt, start_date, status, score, String::new(), total, tracking_url)
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_ranobedb_results(val: &Value) -> Vec<Value> {
    val.get("books")
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|n| {
                    let id = n.get("id").map(json_id_str)?;
                    let title = n
                        .get("title")
                        .or_else(|| n.get("romaji"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    if title.is_empty() {
                        return None;
                    }
                    let cover = n
                        .pointer("/image/filename")
                        .and_then(|v| v.as_str())
                        .filter(|s| !s.trim().is_empty())
                        .map(|f| format!("{RANOBEDB_IMAGES_HOST}/{f}"))
                        .unwrap_or_default();
                    let start_date = n
                        .get("c_release_date")
                        .or_else(|| n.get("release_date"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("")
                        .to_string();
                    let synopsis = n.get("description").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let tracking_url = format!("{RANOBEDB_BASE_URL}/book/{id}");
                    Some(normalized_item(
                        id,
                        title,
                        cover,
                        String::new(),
                        "Light Novel".into(),
                        start_date,
                        String::new(),
                        Value::Null,
                        synopsis,
                        0,
                        tracking_url,
                    ))
                })
                .collect()
        })
        .unwrap_or_default()
}

fn normalize_novellist_results(val: &Value) -> Vec<Value> {
    let arr = val
        .as_array()
        .or_else(|| val.get("data").and_then(|v| v.as_array()))
        .or_else(|| val.get("novels").and_then(|v| v.as_array()));
    arr.map(|list| {
        list.iter()
            .take(15)
            .map(|n| {
                let id = n.get("id").map(json_id_str).unwrap_or_default();
                let title = n
                    .get("english_title")
                    .or_else(|| n.get("title"))
                    .or_else(|| n.get("raw_title"))
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string();
                let cover = n
                    .get("cover_image_link")
                    .or_else(|| n.get("image_url"))
                    .and_then(|v| v.as_str())
                    .unwrap_or("")
                    .to_string();
                let synopsis = n.get("description").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let status = humanize_status(n.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                let slug = n.get("slug").and_then(|v| v.as_str()).unwrap_or(&id);
                let tracking_url = if id.is_empty() {
                    String::new()
                } else {
                    format!("{NOVELLIST_SITE_URL}/novels/{slug}#{id}")
                };
                normalized_item(
                    id,
                    title,
                    cover,
                    String::new(),
                    "Light Novel".into(),
                    String::new(),
                    status,
                    Value::Null,
                    synopsis,
                    0,
                    tracking_url,
                )
            })
            .collect()
    })
    .unwrap_or_default()
}

fn extract_between<'a>(haystack: &'a str, start_pat: &str, end_pat: &str) -> Option<&'a str> {
    let start = haystack.find(start_pat)? + start_pat.len();
    let rest = &haystack[start..];
    let end = rest.find(end_pat)?;
    Some(&rest[..end])
}

fn parse_novelupdates_html(html: &str) -> Vec<Value> {
    let mut results = Vec::new();
    for chunk in html.split("search_main_box_nu").skip(1).take(15) {
        let id = extract_between(chunk, "id=\"sid", "\"")
            .or_else(|| extract_between(chunk, "id='sid", "'"))
            .unwrap_or("")
            .trim()
            .to_string();
        let title_section = chunk.find("search_title").map(|i| &chunk[i..]).unwrap_or(chunk);
        let tracking_url = extract_between(title_section, "href=\"", "\"")
            .unwrap_or("")
            .trim()
            .to_string();
        let title = title_section
            .find("<a ")
            .and_then(|i| {
                let sub = &title_section[i..];
                let gt = sub.find('>')? + 1;
                let end = sub[gt..].find("</a>")?;
                Some(strip_html_basic(&sub[gt..gt + end]))
            })
            .unwrap_or_default();
        if title.is_empty() {
            continue;
        }
        let img_section = chunk.find("search_img_nu").map(|i| &chunk[i..]).unwrap_or("");
        let raw_cover = extract_between(img_section, "src=\"", "\"").unwrap_or("").trim();
        let cover = if raw_cover.is_empty() {
            String::new()
        } else if raw_cover.starts_with("http") {
            raw_cover.to_string()
        } else {
            format!("{NOVELUPDATES_BASE_URL}{raw_cover}")
        };
        let body_section = chunk.find("search_body_nu").map(|i| &chunk[i..]).unwrap_or("");
        let synopsis = extract_between(body_section, ">", "</div>")
            .map(strip_html_basic)
            .unwrap_or_default()
            .replace("... more>>", "")
            .replace("<<less", "")
            .trim()
            .to_string();
        let genre_section = chunk.find("search_genre").map(|i| &chunk[i..]).unwrap_or("");
        let status = if genre_section.to_ascii_lowercase().contains("completed") {
            "Completed"
        } else if genre_section.to_ascii_lowercase().contains("ongoing") {
            "Ongoing"
        } else {
            ""
        }
        .to_string();
        let final_id = if !id.is_empty() { id } else { tracking_url.clone() };
        results.push(normalized_item(
            final_id,
            title,
            cover,
            String::new(),
            "Light Novel".into(),
            String::new(),
            status,
            Value::Null,
            synopsis,
            0,
            tracking_url,
        ));
    }
    results
}

fn cookie_header_value(raw: &str, cookie_name: &str) -> String {
    let trimmed = raw.trim();
    if trimmed.contains('=') {
        trimmed.to_string()
    } else {
        format!("{cookie_name}={trimmed}")
    }
}

pub async fn tracker_search_media(
    service_id: &str,
    query: &str,
    media_type: &str,
    vault_dir: &Path,
) -> Result<Value, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let q = query.trim();
    if q.is_empty() {
        return Ok(json!([]));
    }
    let mt = match media_type.to_ascii_lowercase().as_str() {
        "anime" => "anime",
        "novel" => "novel",
        "streaming" => "streaming",
        _ => "manga",
    };
    let client = http_client()?;
    let enc_q = encode_q(q);
    let tok = load_local_secret(vault_dir, &secret_key(&sid))
        .ok()
        .flatten()
        .filter(|s| !s.trim().is_empty());

    match sid.as_str() {
        "anilist" => {
            let al_mt = if mt == "streaming" { "anime" } else { mt };
            anilist_search_media(q, al_mt, vault_dir).await
        }
        "mal" => {
            let token = tok.ok_or_else(|| "REQUER_AUTENTICACAO: conecte o MyAnimeList primeiro.".to_string())?;
            let api_mt = if matches!(mt, "anime" | "streaming") { "anime" } else { "manga" };
            let fields = if api_mt == "anime" {
                "id,title,synopsis,num_episodes,mean,main_picture,status,media_type,start_date"
            } else {
                "id,title,synopsis,num_chapters,mean,main_picture,status,media_type,start_date,authors{first_name,last_name}"
            };
            let q_trimmed: String = q.chars().take(64).collect();
            let resp = client
                .get(format!(
                    "https://api.myanimelist.net/v2/{api_mt}?q={}&limit=25&nsfw=true&fields={fields}",
                    encode_q(&q_trimmed)
                ))
                .bearer_auth(token)
                .send()
                .await
                .map_err(|e| format!("Falha buscando no MAL: {e}"))?;
            if resp.status() == reqwest::StatusCode::UNAUTHORIZED {
                return Err("REQUER_AUTENTICACAO: sessão do MyAnimeList expirada. Reconecte sua conta.".into());
            }
            if !resp.status().is_success() {
                return Err(format!("MyAnimeList retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            let mut items = normalize_mal_results(&val, if api_mt == "anime" { "anime" } else { mt });
            if mt == "novel" {
                let novels_only: Vec<Value> = items
                    .iter()
                    .filter(|it| {
                        let t = it.get("mediaType").and_then(|v| v.as_str()).unwrap_or("").to_ascii_lowercase();
                        t.contains("novel")
                    })
                    .cloned()
                    .collect();
                items = novels_only;
            } else if mt == "manga" {
                items.retain(|it| {
                    let t = it.get("mediaType").and_then(|v| v.as_str()).unwrap_or("").to_ascii_lowercase();
                    !t.contains("novel")
                });
            }
            Ok(json!(items))
        }
        "kitsu" => {
            // Try official Algolia search first (matching KitsuApi.kt), fallback to JSON:API edge.
            let mut algolia_req = client
                .get(format!("{KITSU_BASE_URL}/algolia-keys/media/"))
                .header("Accept", "application/vnd.api+json");
            if let Some(ref t) = tok {
                algolia_req = algolia_req.bearer_auth(t);
            }
            if let Ok(key_resp) = algolia_req.send().await {
                if key_resp.status().is_success() {
                    if let Ok(key_json) = key_resp.json::<Value>().await {
                        if let Some(api_key) = key_json.pointer("/media/key").and_then(|v| v.as_str()) {
                            let filter = if mt == "anime" {
                                KITSU_ALGOLIA_ANIME_FILTER
                            } else {
                                KITSU_ALGOLIA_MANGA_FILTER
                            };
                            let params = format!("query={enc_q}{filter}");
                            if let Ok(alg_resp) = client
                                .post(KITSU_ALGOLIA_URL)
                                .header("X-Algolia-Application-Id", KITSU_ALGOLIA_APP_ID)
                                .header("X-Algolia-API-Key", api_key)
                                .json(&json!({ "params": params }))
                                .send()
                                .await
                            {
                                if alg_resp.status().is_success() {
                                    if let Ok(alg_val) = alg_resp.json::<Value>().await {
                                        return Ok(json!(normalize_kitsu_algolia_results(&alg_val, mt)));
                                    }
                                }
                            }
                        }
                    }
                }
            }
            let edge_mt = if mt == "anime" { "anime" } else { "manga" };
            let resp = client
                .get(format!("{KITSU_BASE_URL}/{edge_mt}?filter[text]={enc_q}&page[limit]=15"))
                .header("Accept", "application/vnd.api+json")
                .send()
                .await
                .map_err(|e| format!("Falha buscando no Kitsu: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Kitsu retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            Ok(json!(normalize_kitsu_edge_results(&val, mt)))
        }
        "mangaupdates" => {
            let resp = client
                .post("https://api.mangaupdates.com/v1/series/search")
                .json(&json!({ "search": q, "perpage": 15, "filter_types": ["drama cd", "novel"] }))
                .send()
                .await
                .map_err(|e| format!("Falha buscando no MangaUpdates: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("MangaUpdates retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            Ok(json!(normalize_mangaupdates_results(&val)))
        }
        "shikimori" => {
            let is_anime = mt == "anime";
            let root = if is_anime { "animes" } else { "mangas" };
            let count_field = if is_anime { "episodes" } else { "chapters" };
            let kind_filter = if is_anime || mt == "novel" { "" } else { ", kind:\"!light_novel,!novel\"" };
            let gql = format!(
                "query($q: String) {{ {root}(search: $q, limit: 15{kind_filter}) {{ id name {count_field} kind poster {{ mainUrl }} score url status airedOn {{ date }} description personRoles {{ person {{ name }} rolesEn }} }} }}"
            );
            let mut gql_req = client
                .post(SHIKIMORI_GRAPHQL_URL)
                .json(&json!({ "query": gql, "variables": { "q": q } }));
            if let Some(ref t) = tok {
                gql_req = gql_req.bearer_auth(t);
            }
            if let Ok(resp) = gql_req.send().await {
                if resp.status().is_success() {
                    if let Ok(val) = resp.json::<Value>().await {
                        if val.get("errors").is_none() {
                            return Ok(json!(normalize_shikimori_graphql_results(&val, mt)));
                        }
                    }
                }
            }
            let resp = client
                .get(format!("{SHIKIMORI_BASE_URL}/api/{root}?search={enc_q}&limit=15"))
                .send()
                .await
                .map_err(|e| format!("Falha buscando no Shikimori: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Shikimori retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            Ok(json!(normalize_shikimori_rest_results(&val, mt)))
        }
        "bangumi" => {
            let stype = if mt == "anime" { 2 } else { 1 };
            let resp = client
                .post("https://api.bgm.tv/v0/search/subjects?limit=15")
                .json(&json!({ "keyword": q, "sort": "match", "filter": { "type": [stype] } }))
                .send()
                .await
                .map_err(|e| format!("Falha buscando no Bangumi: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Bangumi retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            Ok(json!(normalize_bangumi_results(&val, mt)))
        }
        "ranobedb" => {
            let mut req = client
                .get(format!("{RANOBEDB_BASE_URL}/api/v0/books?q={enc_q}"))
                .header("Accept", "application/json")
                .header("Origin", RANOBEDB_BASE_URL)
                .header("Referer", format!("{RANOBEDB_BASE_URL}/"));
            if let Some(ref t) = tok {
                req = req.header("Cookie", cookie_header_value(t, "auth_session"));
            }
            let resp = req
                .send()
                .await
                .map_err(|e| format!("Falha buscando no RanobeDB: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("RanobeDB retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            Ok(json!(normalize_ranobedb_results(&val)))
        }
        "mangabaka" => {
            let mut req = client
                .get(format!("{MANGABAKA_API_URL}/v1/series/search?q={enc_q}&type_not=novel"));
            if let Some(ref t) = tok {
                req = req.bearer_auth(t);
            }
            let resp = req
                .send()
                .await
                .map_err(|e| format!("Falha buscando no MangaBaka: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("MangaBaka retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            Ok(json!(normalize_mangabaka_results(&val)))
        }
        "comick" => {
            let q_trimmed: String = q.chars().take(100).collect();
            let mut req = client
                .get(format!("{COMICK_API_URL}/titles?q={}&media_type=manga&limit=15", encode_q(&q_trimmed)))
                .header("Accept", "application/json");
            if let Some(ref t) = tok {
                req = req.bearer_auth(t);
            }
            let resp = req
                .send()
                .await
                .map_err(|e| format!("Falha buscando no ComicK: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("ComicK retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            Ok(json!(normalize_comick_results(&val)))
        }
        "hikka" => {
            let ep = if mt == "anime" { "anime" } else { "manga" };
            let mut get_req = client
                .get(format!("{HIKKA_API_URL}/{ep}?query={enc_q}&size=15"))
                .header("Accept", "application/json");
            if let Some(ref t) = tok {
                get_req = get_req.header("auth", t);
            }
            if let Ok(resp) = get_req.send().await {
                if resp.status().is_success() {
                    if let Ok(val) = resp.json::<Value>().await {
                        if val.get("list").and_then(|v| v.as_array()).is_some() {
                            return Ok(json!(normalize_hikka_results(&val, mt)));
                        }
                    }
                }
            }
            // Fallback to Android HikkaApi POST filter search.
            let mut post_req = client
                .post(format!("{HIKKA_API_URL}/{ep}?page=1&size=15"))
                .header("Accept", "application/json")
                .json(&json!({
                    "media_type": [],
                    "status": [],
                    "only_translated": false,
                    "magazines": [],
                    "genres": [],
                    "score": [0, 10],
                    "query": q,
                    "sort": ["score:desc", "scored_by:desc"]
                }));
            if let Some(ref t) = tok {
                post_req = post_req.header("auth", t);
            }
            let resp = post_req
                .send()
                .await
                .map_err(|e| format!("Falha buscando no Hikka: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Hikka retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            Ok(json!(normalize_hikka_results(&val, mt)))
        }
        "novellist" => {
            let payload = json!({
                "page": 1,
                "sort_order": "MOST_TRENDING",
                "title_search_query": q,
                "language": "UNKNOWN",
                "label_ids": [],
                "excluded_label_ids": []
            });
            for endpoint in [
                format!("{NOVELLIST_BE_URL}/api/novels/filter"),
                format!("{NOVELLIST_SITE_URL}/api/novels/filter"),
            ] {
                let mut req = client
                    .post(&endpoint)
                    .header("Accept", "application/json")
                    .header("Origin", NOVELLIST_SITE_URL)
                    .header("Referer", format!("{NOVELLIST_SITE_URL}/"))
                    .json(&payload);
                if let Some(ref t) = tok {
                    req = req.bearer_auth(t);
                }
                if let Ok(resp) = req.send().await {
                    if resp.status().is_success() {
                        if let Ok(val) = resp.json::<Value>().await {
                            return Ok(json!(normalize_novellist_results(&val)));
                        }
                    }
                }
            }
            Err("REQUER_AUTENTICACAO: NovelList não respondeu à busca (configure o token de sessão em Configurações > Rastreamento).".into())
        }
        "novelupdates" => {
            let mut req = client
                .get(format!("{NOVELUPDATES_BASE_URL}/series-finder/?sf=1&sh={enc_q}&sort=sdate&order=desc"))
                .header("Referer", format!("{NOVELUPDATES_BASE_URL}/"));
            if let Some(ref t) = tok {
                req = req.header("Cookie", t);
            }
            let resp = req
                .send()
                .await
                .map_err(|_| "REQUER_AUTENTICACAO: NovelUpdates indisponível sem sessão ativa.".to_string())?;
            if !resp.status().is_success() {
                return Err(format!(
                    "REQUER_AUTENTICACAO: NovelUpdates retornou HTTP {} (configure o cookie de sessão em Configurações > Rastreamento).",
                    resp.status()
                ));
            }
            let html = resp.text().await.unwrap_or_default();
            let items = parse_novelupdates_html(&html);
            if items.is_empty() && (html.contains("Just a moment") || html.contains("cf-browser-verification")) {
                return Err("REQUER_AUTENTICACAO: NovelUpdates solicitou verificação do navegador (configure o cookie em Configurações > Rastreamento).".into());
            }
            Ok(json!(items))
        }
        "komga" => {
            let raw = tok.ok_or_else(|| "REQUER_AUTENTICACAO: configure URL e credenciais do servidor 'komga' em Configurações > Rastreamento.".to_string())?;
            let cfg = parse_self_hosted_config(&raw)?;
            let mut req = client
                .get(format!("{}/api/v1/series?search={enc_q}&size=15", cfg.server_url))
                .header("Accept", "application/json");
            if !cfg.username.is_empty() {
                req = req.basic_auth(&cfg.username, Some(&cfg.secret));
            } else if !cfg.secret.is_empty() {
                req = req.header("X-API-Key", &cfg.secret);
            }
            let resp = req.send().await.map_err(|e| format!("Falha conectando ao Komga: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Komga retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            let items: Vec<Value> = val
                .get("content")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .map(|n| {
                            let id = n.get("id").map(json_id_str).unwrap_or_default();
                            let title = n.pointer("/metadata/title").or_else(|| n.get("name")).and_then(|v| v.as_str()).unwrap_or("").to_string();
                            let synopsis = n.pointer("/metadata/summary").and_then(|v| v.as_str()).unwrap_or("").to_string();
                            let status = humanize_status(n.pointer("/metadata/status").and_then(|v| v.as_str()).unwrap_or(""));
                            let total = n.get("booksCount").and_then(|v| v.as_i64()).unwrap_or(0);
                            let cover = if id.is_empty() { String::new() } else { format!("{}/api/v1/series/{id}/thumbnail", cfg.server_url) };
                            let url = if id.is_empty() { String::new() } else { format!("{}/series/{id}", cfg.server_url) };
                            normalized_item(id, title, cover, String::new(), "Komga".into(), String::new(), status, Value::Null, synopsis, total, url)
                        })
                        .collect()
                })
                .unwrap_or_default();
            Ok(json!(items))
        }
        "kavita" => {
            let raw = tok.ok_or_else(|| "REQUER_AUTENTICACAO: configure URL e API key do servidor 'kavita' em Configurações > Rastreamento.".to_string())?;
            let cfg = parse_self_hosted_config(&raw)?;
            let jwt = kavita_authenticate(&cfg).await?;
            let resp = client
                .get(format!("{}/api/Search/search?queryString={enc_q}", cfg.server_url))
                .bearer_auth(&jwt)
                .header("Accept", "application/json")
                .send()
                .await
                .map_err(|e| format!("Falha conectando ao Kavita: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Kavita retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            let items: Vec<Value> = val
                .get("series")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .take(15)
                        .map(|n| {
                            let id = n.get("seriesId").or_else(|| n.get("id")).map(json_id_str).unwrap_or_default();
                            let title = n.get("name").and_then(|v| v.as_str()).unwrap_or("").to_string();
                            let cover = if id.is_empty() { String::new() } else { format!("{}/api/image/series-cover?seriesId={id}", cfg.server_url) };
                            let url = if id.is_empty() { String::new() } else { format!("{}/library/{}/series/{id}", cfg.server_url, n.get("libraryId").map(json_id_str).unwrap_or_default()) };
                            normalized_item(id, title, cover, String::new(), "Kavita".into(), String::new(), String::new(), Value::Null, String::new(), 0, url)
                        })
                        .collect()
                })
                .unwrap_or_default();
            Ok(json!(items))
        }
        "suwayomi" => {
            let raw = tok.ok_or_else(|| "REQUER_AUTENTICACAO: configure URL do servidor 'suwayomi' em Configurações > Rastreamento.".to_string())?;
            let cfg = parse_self_hosted_config(&raw)?;
            let mut req = client
                .post(format!("{}/api/graphql", cfg.server_url))
                .json(&json!({
                    "query": "{ mangas { nodes { id title thumbnailUrl description status chapters { totalCount } } } }"
                }));
            if !cfg.username.is_empty() {
                req = req.basic_auth(&cfg.username, Some(&cfg.secret));
            } else if !cfg.secret.is_empty() {
                req = req.bearer_auth(&cfg.secret);
            }
            let resp = req.send().await.map_err(|e| format!("Falha conectando ao Suwayomi: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Suwayomi retornou HTTP {}.", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            let q_low = q.to_ascii_lowercase();
            let items: Vec<Value> = val
                .pointer("/data/mangas/nodes")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter(|n| n.get("title").and_then(|v| v.as_str()).unwrap_or("").to_ascii_lowercase().contains(&q_low))
                        .take(15)
                        .map(|n| {
                            let id = n.get("id").map(json_id_str).unwrap_or_default();
                            let title = n.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
                            let thumb = n.get("thumbnailUrl").and_then(|v| v.as_str()).unwrap_or("");
                            let cover = if thumb.is_empty() {
                                String::new()
                            } else if thumb.starts_with("http") {
                                thumb.to_string()
                            } else {
                                format!("{}/{}", cfg.server_url, thumb.trim_start_matches('/'))
                            };
                            let synopsis = n.get("description").and_then(|v| v.as_str()).unwrap_or("").to_string();
                            let status = humanize_status(n.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                            let total = n.pointer("/chapters/totalCount").and_then(|v| v.as_i64()).unwrap_or(0);
                            let url = if id.is_empty() { String::new() } else { format!("{}/manga/{id}", cfg.server_url) };
                            normalized_item(id, title, cover, String::new(), "Suwayomi".into(), String::new(), status, Value::Null, synopsis, total, url)
                        })
                        .collect()
                })
                .unwrap_or_default();
            Ok(json!(items))
        }
        "trakt" => {
            let (client_id, access_token) = if let Some(ref raw) = tok {
                parse_client_token_pair(raw)?
            } else if let Some(cid) = resolve_public_client_id(vault_dir, "trakt") {
                (cid, String::new())
            } else {
                return Err("REQUER_AUTENTICACAO: conecte o Trakt em Configurações > Monitoramentos (Device Flow ou Client ID público).".to_string());
            };
            let search_url = if let Some((id_type, id_val)) = parse_external_media_id(q) {
                format!("https://api.trakt.tv/search/{id_type}/{}?type=movie,show&extended=full", encode_q(&id_val))
            } else {
                format!("https://api.trakt.tv/search/movie,show?query={enc_q}&limit=15&extended=full")
            };
            let mut req = client
                .get(search_url)
                .header("trakt-api-version", "2")
                .header("trakt-api-key", &client_id)
                .header("Accept", "application/json");
            if !access_token.is_empty() {
                req = req.bearer_auth(&access_token);
            }
            let resp = req.send().await.map_err(|e| format!("Falha conectando ao Trakt: {e}"))?;
            if resp.status() == reqwest::StatusCode::UNAUTHORIZED {
                return Err("REQUER_AUTENTICACAO: sessão Trakt expirada ou inválida. Reconecte sua conta.".into());
            }
            if !resp.status().is_success() {
                return Err(format!("Trakt retornou HTTP {}.", resp.status()));
            }
            let arr: Vec<Value> = resp.json().await.map_err(|e| e.to_string())?;
            let items: Vec<Value> = arr
                .into_iter()
                .filter_map(|row| {
                    let kind = row.get("type").and_then(|v| v.as_str()).unwrap_or("show");
                    let obj = row.get(kind)?;
                    let trakt_id = obj.pointer("/ids/trakt").map(json_id_str).unwrap_or_default();
                    let slug = obj.pointer("/ids/slug").and_then(|v| v.as_str()).unwrap_or("");
                    let title = obj.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    if trakt_id.is_empty() || title.is_empty() {
                        return None;
                    }
                    let synopsis = obj.get("overview").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let status = humanize_status(obj.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                    let total = obj.get("aired_episodes").and_then(|v| v.as_i64()).unwrap_or(if kind == "movie" { 1 } else { 0 });
                    let year = obj.get("year").and_then(|v| v.as_i64()).map(|y| y.to_string()).unwrap_or_default();
                    let url = if slug.is_empty() {
                        String::new()
                    } else if kind == "movie" {
                        format!("https://trakt.tv/movies/{slug}")
                    } else {
                        format!("https://trakt.tv/shows/{slug}")
                    };
                    let id = format!("{kind}:{trakt_id}");
                    let score = obj.get("rating").cloned().unwrap_or(Value::Null);
                    Some(normalized_item(id, title, String::new(), year, "Trakt".into(), kind.to_uppercase(), status, score, synopsis, total, url))
                })
                .collect();
            Ok(json!(items))
        }
        "simkl" => {
            let (client_id, access_token) = if let Some(ref raw) = tok {
                parse_client_token_pair(raw)?
            } else if let Some(cid) = resolve_public_client_id(vault_dir, "simkl") {
                (cid, String::new())
            } else {
                return Err("REQUER_AUTENTICACAO: conecte o Simkl em Configurações > Monitoramentos (PIN Flow ou Client ID público).".to_string());
            };
            let search_url = if let Some((id_type, id_val)) = parse_external_media_id(q) {
                format!("https://api.simkl.com/search/id?{id_type}={}&client_id={}", encode_q(&id_val), encode_q(&client_id))
            } else {
                format!("https://api.simkl.com/search/movie,tv,anime?q={enc_q}&limit=15&extended=full&client_id={}", encode_q(&client_id))
            };
            let mut req = client
                .get(search_url)
                .header("Accept", "application/json");
            if !access_token.is_empty() {
                req = req.bearer_auth(&access_token);
            }
            let resp = req.send().await.map_err(|e| format!("Falha conectando ao Simkl: {e}"))?;
            if resp.status() == reqwest::StatusCode::UNAUTHORIZED {
                return Err("REQUER_AUTENTICACAO: sessão Simkl expirada ou inválida. Reconecte sua conta.".into());
            }
            if !resp.status().is_success() {
                return Err(format!("Simkl retornou HTTP {}.", resp.status()));
            }
            let arr: Vec<Value> = resp.json().await.map_err(|e| e.to_string())?;
            let items: Vec<Value> = arr
                .into_iter()
                .filter_map(|row| {
                    let simkl_id = row.pointer("/ids/simkl_id").or_else(|| row.pointer("/ids/simkl")).map(json_id_str).unwrap_or_default();
                    let title = row.get("title").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    if simkl_id.is_empty() || title.is_empty() {
                        return None;
                    }
                    let kind = row.get("type").and_then(|v| v.as_str()).unwrap_or("tv");
                    let poster = row.get("poster").and_then(|v| v.as_str()).map(|p| format!("https://wsrv.nl/?url=https://simkl.in/posters/{p}_m.jpg")).unwrap_or_default();
                    let synopsis = row.get("overview").and_then(|v| v.as_str()).unwrap_or("").to_string();
                    let status = humanize_status(row.get("status").and_then(|v| v.as_str()).unwrap_or(""));
                    let total = row.get("ep_count").and_then(|v| v.as_i64()).unwrap_or(if kind == "movie" { 1 } else { 0 });
                    let year = row.get("year").and_then(|v| v.as_i64()).map(|y| y.to_string()).unwrap_or_default();
                    let url = row.pointer("/ids/slug").and_then(|v| v.as_str()).map(|s| format!("https://simkl.com/{kind}/{simkl_id}/{s}")).unwrap_or_default();
                    let id = format!("{kind}:{simkl_id}");
                    let score = row.get("ratings").and_then(|r| r.pointer("/simkl/rating")).cloned().unwrap_or(Value::Null);
                    Some(normalized_item(id, title, poster, year, "Simkl".into(), kind.to_uppercase(), status, score, synopsis, total, url))
                })
                .collect();
            Ok(json!(items))
        }
        _ => {
            if tok.is_none() {
                return Err(format!("REQUER_AUTENTICACAO: conecte '{sid}' em Configurações > Rastreamento."));
            }
            Err(format!("SERVICO_NAO_SUPORTADO: busca ainda não implementada para '{sid}'."))
        }
    }
}

fn parse_client_token_pair(raw: &str) -> Result<(String, String), String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("REQUER_AUTENTICACAO: informe client_id:access_token.".into());
    }
    if trimmed.starts_with('{') {
        let v: Value = serde_json::from_str(trimmed)
            .map_err(|e| format!("Credencial JSON inválida: {e}"))?;
        let cid = v
            .get("clientId")
            .or_else(|| v.get("client_id"))
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        let tok = v
            .get("accessToken")
            .or_else(|| v.get("access_token"))
            .and_then(|x| x.as_str())
            .unwrap_or("")
            .trim()
            .to_string();
        if cid.is_empty() {
            return Err("REQUER_AUTENTICACAO: clientId ausente no JSON.".into());
        }
        return Ok((cid, tok));
    }
    if let Some((cid, tok)) = trimmed.split_once(':') {
        let cid = cid.trim().to_string();
        let tok = tok.trim().to_string();
        if cid.is_empty() {
            return Err("REQUER_AUTENTICACAO: client_id vazio.".into());
        }
        return Ok((cid, tok));
    }
    Ok((trimmed.to_string(), String::new()))
}

async fn kavita_authenticate(cfg: &SelfHostedConfig) -> Result<String, String> {
    if cfg.secret.is_empty() {
        return Err("REQUER_AUTENTICACAO: API key do Kavita ausente.".into());
    }
    let client = http_client()?;
    let resp = client
        .post(format!(
            "{}/api/Plugin/authenticate?apiKey={}&pluginName=ProjectNox",
            cfg.server_url,
            encode_q(&cfg.secret)
        ))
        .header("Content-Type", "application/json")
        .body("{}")
        .send()
        .await
        .map_err(|e| format!("Falha autenticando no Kavita: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("Kavita recusou a API key (HTTP {}).", resp.status()));
    }
    let val: Value = resp.json().await.map_err(|e| e.to_string())?;
    val.get("token")
        .and_then(|v| v.as_str())
        .map(str::to_string)
        .ok_or_else(|| "Kavita não retornou token JWT.".to_string())
}

fn encode_ranobedb_superform(label_id: i64, status_name: &str, score: Option<f64>) -> String {
    let score_val = match score.map(|s| s.round() as i64) {
        Some(sc) if (1..=10).contains(&sc) => json!(sc),
        _ => Value::Null,
    };
    json!([
        {
            "labels": 1,
            "selectedCustLabels": 5,
            "readingStatus": 6,
            "score": 7,
            "started": 8,
            "finished": 9,
            "notes": 10,
            "type": 11
        },
        [2],
        { "id": 3, "label": 4 },
        label_id,
        status_name,
        [],
        status_name,
        score_val,
        "",
        "",
        "",
        "add"
    ])
    .to_string()
}

pub async fn tracker_push_progress(
    service_id: &str,
    remote_id: &str,
    media_type: &str,
    status: &str,
    progress: i64,
    score: Option<f64>,
    vault_dir: &Path,
) -> Result<Value, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let rid = remote_id.trim();
    if rid.is_empty() {
        return Err("ID remoto ausente.".into());
    }
    let mt = if media_type.eq_ignore_ascii_case("anime") || media_type.eq_ignore_ascii_case("streaming") {
        "anime"
    } else {
        "manga"
    };
    let token = load_local_secret(vault_dir, &secret_key(&sid))?
        .filter(|s| !s.trim().is_empty())
        .ok_or_else(|| format!("REQUER_AUTENTICACAO: '{sid}' não conectado."))?;
    let client = http_client()?;

    match sid.as_str() {
        "anilist" => {
            let mid = rid.parse::<i64>().map_err(|_| "ID AniList inválido.")?;
            anilist_update_progress(mid, status, progress, score, vault_dir).await
        }
        "mal" => {
            let mal_status = match status.to_ascii_lowercase().as_str() {
                "completed" => "completed",
                "paused" | "on_hold" => "on_hold",
                "dropped" => "dropped",
                "plan_to_read" | "planning" => if mt == "anime" { "plan_to_watch" } else { "plan_to_read" },
                _ => if mt == "anime" { "watching" } else { "reading" },
            };
            let prog_field = if mt == "anime" { "num_watched_episodes" } else { "num_chapters_read" };
            let mut form = vec![("status", mal_status.to_string()), (prog_field, progress.to_string())];
            if status.eq_ignore_ascii_case("repeating") {
                form.push((if mt == "anime" { "is_rewatching" } else { "is_rereading" }, "true".into()));
            }
            if let Some(sc) = score.filter(|&x| x > 0.0) {
                form.push(("score", format!("{}", (sc.round() as i64).clamp(1, 10))));
            }
            let resp = client
                .put(format!("https://api.myanimelist.net/v2/{mt}/{rid}/my_list_status"))
                .bearer_auth(token)
                .form(&form)
                .send()
                .await
                .map_err(|e| format!("Falha atualizando MAL: {e}"))?;
            let sc_code = resp.status();
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            if !sc_code.is_success() {
                return Err(format!("MAL recusou atualização (HTTP {sc_code})."));
            }
            Ok(val)
        }
        "mangaupdates" => {
            let sid_num = rid.parse::<i64>().map_err(|_| "ID MangaUpdates inválido.")?;
            let list_id = match status.to_ascii_lowercase().as_str() {
                "completed" => 2,
                "paused" | "on_hold" => 4,
                "dropped" => 3,
                "plan_to_read" | "planning" => 1,
                _ => 0,
            };
            let resp = client
                .post("https://api.mangaupdates.com/v1/lists/series/update")
                .bearer_auth(&token)
                .json(&json!([{ "series": { "id": sid_num }, "list_id": list_id, "status": { "chapter": progress } }]))
                .send()
                .await
                .map_err(|e| format!("Falha atualizando MangaUpdates: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("MangaUpdates recusou atualização (HTTP {}).", resp.status()));
            }
            if let Some(sc) = score.filter(|&x| x > 0.0) {
                let _ = client
                    .put(format!("https://api.mangaupdates.com/v1/series/{sid_num}/rating"))
                    .bearer_auth(&token)
                    .json(&json!({ "rating": sc }))
                    .send()
                    .await;
            }
            Ok(json!({ "ok": true, "progress": progress }))
        }
        "kitsu" => {
            let me_resp = client
                .get(format!("{KITSU_BASE_URL}/users?filter[self]=true"))
                .header("Accept", "application/vnd.api+json")
                .bearer_auth(&token)
                .send()
                .await
                .map_err(|e| format!("Falha consultando usuário Kitsu: {e}"))?;
            if !me_resp.status().is_success() {
                return Err(format!("Kitsu recusou token (HTTP {}).", me_resp.status()));
            }
            let me_val: Value = me_resp.json().await.map_err(|e| e.to_string())?;
            let user_id = me_val
                .pointer("/data/0/id")
                .and_then(|v| v.as_str())
                .ok_or_else(|| "Usuário Kitsu não encontrado para este token.".to_string())?;
            let kitsu_status = match status.to_ascii_lowercase().as_str() {
                "completed" => "completed",
                "paused" | "on_hold" => "on_hold",
                "dropped" => "dropped",
                "plan_to_read" | "planning" => "planned",
                _ => "current",
            };
            let rel_type = if mt == "anime" { "anime" } else { "manga" };
            let find_resp = client
                .get(format!("{KITSU_BASE_URL}/library-entries?filter[userId]={user_id}&filter[{rel_type}Id]={rid}"))
                .header("Accept", "application/vnd.api+json")
                .bearer_auth(&token)
                .send()
                .await
                .map_err(|e| format!("Falha consultando entrada Kitsu: {e}"))?;
            let find_val: Value = find_resp.json().await.map_err(|e| e.to_string())?;
            let existing_id = find_val.pointer("/data/0/id").and_then(|v| v.as_str()).map(str::to_string);
            let mut attrs = json!({ "status": kitsu_status, "progress": progress });
            if let Some(sc) = score.filter(|&x| x > 0.0) {
                attrs["ratingTwenty"] = json!(((sc * 2.0).round() as i64).clamp(2, 20));
            }
            let resp = if let Some(eid) = existing_id {
                client
                    .patch(format!("{KITSU_BASE_URL}/library-entries/{eid}"))
                    .header("Content-Type", "application/vnd.api+json")
                    .header("Accept", "application/vnd.api+json")
                    .bearer_auth(&token)
                    .json(&json!({ "data": { "type": "libraryEntries", "id": eid, "attributes": attrs } }))
                    .send()
                    .await
                    .map_err(|e| format!("Falha atualizando Kitsu: {e}"))?
            } else {
                client
                    .post(format!("{KITSU_BASE_URL}/library-entries"))
                    .header("Content-Type", "application/vnd.api+json")
                    .header("Accept", "application/vnd.api+json")
                    .bearer_auth(&token)
                    .json(&json!({
                        "data": {
                            "type": "libraryEntries",
                            "attributes": attrs,
                            "relationships": {
                                "user": { "data": { "type": "users", "id": user_id } },
                                "media": { "data": { "type": rel_type, "id": rid } }
                            }
                        }
                    }))
                    .send()
                    .await
                    .map_err(|e| format!("Falha criando entrada Kitsu: {e}"))?
            };
            if !resp.status().is_success() {
                return Err(format!("Kitsu recusou atualização (HTTP {}).", resp.status()));
            }
            resp.json().await.map_err(|e| e.to_string())
        }
        "shikimori" => {
            let (uid_str, _) = verify_shikimori_token(&token).await?;
            let user_id = uid_str
                .parse::<i64>()
                .map_err(|_| "Usuário Shikimori inválido.".to_string())?;
            let target_id = rid.parse::<i64>().map_err(|_| "ID Shikimori inválido.")?;
            let sh_status = match status.to_ascii_lowercase().as_str() {
                "completed" => "completed",
                "paused" | "on_hold" => "on_hold",
                "dropped" => "dropped",
                "plan_to_read" | "planning" => "planned",
                "repeating" => "rewatching",
                _ => "watching",
            };
            let target_type = if mt == "anime" { "Anime" } else { "Manga" };
            let mut rate = json!({
                "user_id": user_id,
                "target_id": target_id,
                "target_type": target_type,
                "status": sh_status,
            });
            if mt == "anime" {
                rate["episodes"] = json!(progress);
            } else {
                rate["chapters"] = json!(progress);
            }
            if let Some(sc) = score.filter(|&x| x > 0.0) {
                rate["score"] = json!((sc.round() as i64).clamp(1, 10));
            }
            let resp = client
                .post(format!("{SHIKIMORI_BASE_URL}/api/v2/user_rates"))
                .bearer_auth(&token)
                .json(&json!({ "user_rate": rate }))
                .send()
                .await
                .map_err(|e| format!("Falha atualizando Shikimori: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Shikimori recusou atualização (HTTP {}).", resp.status()));
            }
            resp.json().await.map_err(|e| e.to_string())
        }
        "bangumi" => {
            let sid_num = rid.parse::<i64>().map_err(|_| "ID Bangumi inválido.")?;
            let col_type = match status.to_ascii_lowercase().as_str() {
                "completed" => 2,
                "paused" | "on_hold" => 4,
                "dropped" => 5,
                "plan_to_read" | "planning" => 1,
                _ => 3,
            };
            let mut payload = json!({ "type": col_type, "ep_status": progress });
            if let Some(sc) = score.filter(|&x| x > 0.0) {
                payload["rate"] = json!((sc.round() as i64).clamp(1, 10));
            }
            let patch_resp = client
                .patch(format!("https://api.bgm.tv/v0/users/-/collections/{sid_num}"))
                .bearer_auth(&token)
                .json(&payload)
                .send()
                .await
                .map_err(|e| format!("Falha atualizando Bangumi: {e}"))?;
            if patch_resp.status().is_success() {
                return Ok(json!({ "ok": true, "serviceId": "bangumi", "remoteId": rid, "progress": progress }));
            }
            if patch_resp.status() == reqwest::StatusCode::NOT_FOUND {
                let post_resp = client
                    .post(format!("https://api.bgm.tv/v0/users/-/collections/{sid_num}"))
                    .bearer_auth(&token)
                    .json(&payload)
                    .send()
                    .await
                    .map_err(|e| format!("Falha adicionando no Bangumi: {e}"))?;
                if post_resp.status().is_success() {
                    return Ok(json!({ "ok": true, "serviceId": "bangumi", "remoteId": rid, "progress": progress }));
                }
                return Err(format!("Bangumi recusou atualização (HTTP {}).", post_resp.status()));
            }
            Err(format!("Bangumi recusou atualização (HTTP {}).", patch_resp.status()))
        }
        "comick" => {
            let ck_status = match status.to_ascii_lowercase().as_str() {
                "completed" => "completed",
                "paused" | "on_hold" => "on_hold",
                "dropped" => "dropped",
                "plan_to_read" | "planning" => "plan_to_read",
                _ => "reading",
            };
            let mut payload = json!({
                "status": ck_status,
                "progress": { "number": progress.to_string() },
            });
            if let Some(sc) = score.filter(|&x| x > 0.0) {
                payload["rating"] = json!((sc.round() as i64).clamp(1, 10));
            }
            let url = format!("{COMICK_API_URL}/me/library/{rid}");
            let patch_resp = client
                .patch(&url)
                .bearer_auth(&token)
                .header("Accept", "application/json")
                .json(&payload)
                .send()
                .await
                .map_err(|e| format!("Falha atualizando ComicK: {e}"))?;
            if patch_resp.status().is_success() {
                return Ok(json!({ "ok": true, "serviceId": "comick", "remoteId": rid, "progress": progress }));
            }
            let put_resp = client
                .put(&url)
                .bearer_auth(&token)
                .header("Accept", "application/json")
                .json(&payload)
                .send()
                .await
                .map_err(|e| format!("Falha adicionando no ComicK: {e}"))?;
            if !put_resp.status().is_success() {
                return Err(format!("ComicK recusou atualização (HTTP {}).", put_resp.status()));
            }
            Ok(json!({ "ok": true, "serviceId": "comick", "remoteId": rid, "progress": progress }))
        }
        "mangabaka" => {
            let mb_state = match status.to_ascii_lowercase().as_str() {
                "completed" => "completed",
                "paused" | "on_hold" => "paused",
                "dropped" => "dropped",
                "plan_to_read" | "planning" => "plan_to_read",
                _ => "reading",
            };
            let mut payload = json!({
                "state": mb_state,
                "is_private": false,
                "progress_chapter": progress,
            });
            if let Some(sc) = score.filter(|&x| x > 0.0) {
                let scaled = if sc <= 10.0 { sc * 10.0 } else { sc };
                payload["rating"] = json!((scaled.round() as i64).clamp(0, 100));
            }
            let url = format!("{MANGABAKA_API_URL}/v1/my/library/{rid}");
            let put_resp = client
                .put(&url)
                .bearer_auth(&token)
                .json(&payload)
                .send()
                .await
                .map_err(|e| format!("Falha atualizando MangaBaka: {e}"))?;
            if put_resp.status().is_success() {
                return Ok(json!({ "ok": true, "serviceId": "mangabaka", "remoteId": rid, "progress": progress }));
            }
            if put_resp.status() == reqwest::StatusCode::NOT_FOUND {
                let post_resp = client
                    .post(&url)
                    .bearer_auth(&token)
                    .json(&payload)
                    .send()
                    .await
                    .map_err(|e| format!("Falha adicionando no MangaBaka: {e}"))?;
                if post_resp.status().is_success() {
                    return Ok(json!({ "ok": true, "serviceId": "mangabaka", "remoteId": rid, "progress": progress }));
                }
                return Err(format!("MangaBaka recusou atualização (HTTP {}).", post_resp.status()));
            }
            Err(format!("MangaBaka recusou atualização (HTTP {}).", put_resp.status()))
        }
        "hikka" => {
            let hk_status = match status.to_ascii_lowercase().as_str() {
                "completed" => "completed",
                "paused" | "on_hold" => "on_hold",
                "dropped" => "dropped",
                "plan_to_read" | "planning" => "planned",
                _ => "reading",
            };
            let payload = json!({
                "note": "",
                "chapters": progress,
                "volumes": 0,
                "rereads": 0,
                "score": score.map(|s| (s.round() as i64).clamp(0, 10)).unwrap_or(0),
                "status": hk_status,
            });
            let resp = client
                .put(format!("{HIKKA_API_URL}/read/manga/{rid}"))
                .header("auth", &token)
                .header("Accept", "application/json")
                .json(&payload)
                .send()
                .await
                .map_err(|e| format!("Falha atualizando Hikka: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Hikka recusou atualização (HTTP {}).", resp.status()));
            }
            Ok(json!({ "ok": true, "serviceId": "hikka", "remoteId": rid, "progress": progress }))
        }
        "ranobedb" => {
            let book_id = rid.parse::<i64>().map_err(|_| "ID RanobeDB inválido.")?;
            let (label_id, status_name) = match status.to_ascii_lowercase().as_str() {
                "completed" => (2, "Finished"),
                "paused" | "on_hold" => (4, "Stalled"),
                "dropped" => (5, "Dropped"),
                "plan_to_read" | "planning" => (3, "Plan to read"),
                _ => (1, "Reading"),
            };
            let sf = encode_ranobedb_superform(label_id, status_name, score);
            let resp = client
                .post(format!("{RANOBEDB_BASE_URL}/api/i/user/book/{book_id}"))
                .header("Cookie", cookie_header_value(&token, "auth_session"))
                .header("Origin", RANOBEDB_BASE_URL)
                .header("Referer", format!("{RANOBEDB_BASE_URL}/"))
                .form(&[("__superform_json", sf.as_str()), ("__superform_id", "tsundoku")])
                .send()
                .await
                .map_err(|e| format!("Falha atualizando RanobeDB: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("RanobeDB recusou atualização (HTTP {}).", resp.status()));
            }
            Ok(json!({ "ok": true, "serviceId": "ranobedb", "remoteId": rid, "progress": progress }))
        }
        "novellist" => {
            let nl_status = match status.to_ascii_lowercase().as_str() {
                "completed" => "COMPLETED",
                "dropped" => "DROPPED",
                "paused" | "on_hold" | "plan_to_read" | "planning" => "PLANNED",
                _ => "IN_PROGRESS",
            };
            let mut payload = json!({ "chapter_count": progress, "status": nl_status });
            if let Some(sc) = score.filter(|&x| x > 0.0) {
                payload["rating"] = json!((sc.round() as i64).clamp(1, 10));
            }
            let resp = client
                .put(format!("{NOVELLIST_BE_URL}/api/users/current/reading-list/{rid}"))
                .bearer_auth(&token)
                .header("Origin", NOVELLIST_SITE_URL)
                .header("Referer", format!("{NOVELLIST_SITE_URL}/"))
                .json(&payload)
                .send()
                .await
                .map_err(|e| format!("Falha atualizando NovelList: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("NovelList recusou atualização (HTTP {}).", resp.status()));
            }
            Ok(json!({ "ok": true, "serviceId": "novellist", "remoteId": rid, "progress": progress }))
        }
        "novelupdates" => {
            let _ = rid.parse::<i64>().map_err(|_| "ID numérico do NovelUpdates ausente.".to_string())?;
            let lid = match status.to_ascii_lowercase().as_str() {
                "completed" => 1,
                "plan_to_read" | "planning" => 2,
                "paused" | "on_hold" => 3,
                "dropped" => 4,
                _ => 0,
            };
            let resp = client
                .get(format!("{NOVELUPDATES_BASE_URL}/updatelist.php?sid={rid}&lid={lid}&act=move"))
                .header("Cookie", &token)
                .header("Referer", format!("{NOVELUPDATES_BASE_URL}/"))
                .send()
                .await
                .map_err(|e| format!("Falha atualizando NovelUpdates: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("NovelUpdates recusou atualização (HTTP {}).", resp.status()));
            }
            if progress > 0 {
                let progress_note = format!("total chapters read: {progress}");
                let _ = client
                    .post(format!("{NOVELUPDATES_BASE_URL}/wp-admin/admin-ajax.php"))
                    .header("Cookie", &token)
                    .header("Referer", format!("{NOVELUPDATES_BASE_URL}/"))
                    .form(&[
                        ("action", "wi_rlnotes"),
                        ("strSID", rid),
                        ("strNotes", progress_note.as_str()),
                        ("strTags", ""),
                    ])
                    .send()
                    .await;
            }
            Ok(json!({ "ok": true, "serviceId": "novelupdates", "remoteId": rid, "progress": progress }))
        }
        "komga" => {
            let cfg = parse_self_hosted_config(&token)?;
            let mut req = client
                .put(format!("{}/api/v2/series/{rid}/read-progress/tachiyomi", cfg.server_url))
                .json(&json!({ "lastBookNumberSortRead": progress as f64 }));
            if !cfg.username.is_empty() {
                req = req.basic_auth(&cfg.username, Some(&cfg.secret));
            } else if !cfg.secret.is_empty() {
                req = req.header("X-API-Key", &cfg.secret);
            }
            let resp = req.send().await.map_err(|e| format!("Falha atualizando Komga: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Komga recusou atualização (HTTP {}).", resp.status()));
            }
            Ok(json!({ "ok": true, "serviceId": "komga", "remoteId": rid, "progress": progress }))
        }
        "kavita" => {
            let cfg = parse_self_hosted_config(&token)?;
            let jwt = kavita_authenticate(&cfg).await?;
            let resp = client
                .post(format!(
                    "{}/api/Tachiyomi/mark-chapter-until-as-read?seriesId={}&chapterNumber={progress}",
                    cfg.server_url,
                    encode_q(rid)
                ))
                .bearer_auth(&jwt)
                .header("Content-Type", "application/json")
                .body("{}")
                .send()
                .await
                .map_err(|e| format!("Falha atualizando Kavita: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Kavita recusou atualização (HTTP {}).", resp.status()));
            }
            Ok(json!({ "ok": true, "serviceId": "kavita", "remoteId": rid, "progress": progress }))
        }
        "suwayomi" => {
            let cfg = parse_self_hosted_config(&token)?;
            let mid = rid.parse::<i64>().map_err(|_| "ID Suwayomi inválido.")?;
            let query = json!({
                "query": "query($m: Int!) { chapters(condition: { mangaId: $m, isRead: false }) { nodes { id chapterNumber } } }",
                "variables": { "m": mid }
            });
            let mut req = client.post(format!("{}/api/graphql", cfg.server_url)).json(&query);
            if !cfg.username.is_empty() {
                req = req.basic_auth(&cfg.username, Some(&cfg.secret));
            } else if !cfg.secret.is_empty() {
                req = req.bearer_auth(&cfg.secret);
            }
            let resp = req.send().await.map_err(|e| format!("Falha consultando Suwayomi: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Suwayomi recusou consulta (HTTP {}).", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            let ids: Vec<i64> = val
                .pointer("/data/chapters/nodes")
                .and_then(|v| v.as_array())
                .map(|arr| {
                    arr.iter()
                        .filter_map(|n| {
                            let ch_num = n.get("chapterNumber").and_then(|v| v.as_f64())?;
                            if ch_num <= progress as f64 + 0.001 {
                                n.get("id").and_then(|v| v.as_i64())
                            } else {
                                None
                            }
                        })
                        .collect()
                })
                .unwrap_or_default();
            if ids.is_empty() {
                return Ok(json!({ "ok": true, "serviceId": "suwayomi", "remoteId": rid, "updated": 0 }));
            }
            let mut mut_req = client
                .post(format!("{}/api/graphql", cfg.server_url))
                .json(&json!({
                    "query": "mutation($ids: [Int!]!) { updateChapters(input: { ids: $ids, patch: { isRead: true } }) { chapters { id } } }",
                    "variables": { "ids": ids }
                }));
            if !cfg.username.is_empty() {
                mut_req = mut_req.basic_auth(&cfg.username, Some(&cfg.secret));
            } else if !cfg.secret.is_empty() {
                mut_req = mut_req.bearer_auth(&cfg.secret);
            }
            let mut_resp = mut_req.send().await.map_err(|e| format!("Falha atualizando Suwayomi: {e}"))?;
            if !mut_resp.status().is_success() {
                return Err(format!("Suwayomi recusou atualização (HTTP {}).", mut_resp.status()));
            }
            Ok(json!({ "ok": true, "serviceId": "suwayomi", "remoteId": rid, "updated": ids.len() }))
        }
        "trakt" => {
            let (client_id, access_token) = parse_client_token_pair(&token)?;
            if access_token.is_empty() {
                return Err("REQUER_AUTENTICACAO: access_token do Trakt ausente para enviar progresso.".into());
            }
            let (kind, raw_id) = rid.split_once(':').unwrap_or(("show", rid));
            let id_num: i64 = raw_id.parse().map_err(|_| format!("ID Trakt inválido: {rid}"))?;
            let now_iso = chrono::Utc::now().to_rfc3339();
            let (endpoint, body) = build_trakt_sync_payload(kind, id_num, status, progress, None, None, &now_iso);
            let resp = client
                .post(format!("https://api.trakt.tv{endpoint}"))
                .header("trakt-api-version", "2")
                .header("trakt-api-key", &client_id)
                .bearer_auth(&access_token)
                .json(&body)
                .send()
                .await
                .map_err(|e| format!("Falha atualizando Trakt: {e}"))?;
            if resp.status() == reqwest::StatusCode::UNAUTHORIZED {
                return Err("REQUER_AUTENTICACAO: sessão do Trakt expirada. Reconecte sua conta.".into());
            }
            if !resp.status().is_success() {
                return Err(format!("Trakt recusou atualização (HTTP {}).", resp.status()));
            }
            if let Some(sc) = score.filter(|&x| x > 0.0) {
                let rating = (sc.round() as i64).clamp(1, 10);
                let rate_body = if kind == "movie" {
                    json!({ "movies": [{ "rating": rating, "ids": { "trakt": id_num } }] })
                } else {
                    json!({ "shows": [{ "rating": rating, "ids": { "trakt": id_num } }] })
                };
                let _ = client
                    .post("https://api.trakt.tv/sync/ratings")
                    .header("trakt-api-version", "2")
                    .header("trakt-api-key", &client_id)
                    .bearer_auth(&access_token)
                    .json(&rate_body)
                    .send()
                    .await;
            }
            Ok(json!({ "ok": true, "serviceId": "trakt", "remoteId": rid, "progress": progress, "endpoint": endpoint }))
        }
        "simkl" => {
            let (client_id, access_token) = parse_client_token_pair(&token)?;
            if access_token.is_empty() {
                return Err("REQUER_AUTENTICACAO: access_token do Simkl ausente para enviar progresso.".into());
            }
            let (kind, raw_id) = rid.split_once(':').unwrap_or(("tv", rid));
            let id_num: i64 = raw_id.parse().map_err(|_| format!("ID Simkl inválido: {rid}"))?;
            let (endpoint, body) = build_simkl_sync_payload(kind, id_num, status, progress, None, None);
            let resp = client
                .post(format!("https://api.simkl.com{endpoint}?client_id={}", encode_q(&client_id)))
                .bearer_auth(&access_token)
                .json(&body)
                .send()
                .await
                .map_err(|e| format!("Falha atualizando Simkl: {e}"))?;
            if resp.status() == reqwest::StatusCode::UNAUTHORIZED {
                return Err("REQUER_AUTENTICACAO: sessão do Simkl expirada. Reconecte sua conta.".into());
            }
            if !resp.status().is_success() {
                return Err(format!("Simkl recusou atualização (HTTP {}).", resp.status()));
            }
            if let Some(sc) = score.filter(|&x| x > 0.0) {
                let rating = (sc.round() as i64).clamp(1, 10);
                let key = match kind { "movie" => "movies", "anime" => "anime", _ => "shows" };
                let rate_body = json!({ key: [{ "rating": rating, "ids": { "simkl": id_num } }] });
                let _ = client
                    .post(format!("https://api.simkl.com/sync/ratings?client_id={}", encode_q(&client_id)))
                    .bearer_auth(&access_token)
                    .json(&rate_body)
                    .send()
                    .await;
            }
            Ok(json!({ "ok": true, "serviceId": "simkl", "remoteId": rid, "progress": progress, "endpoint": endpoint }))
        }
        _ => Err(format!("REQUER_AUTENTICACAO: envio automático pendente para '{sid}'.")),
    }
}

/// Real credential-based login for Kitsu (`kitsu.app` OAuth2 password grant) & MangaUpdates (PUT session).
pub async fn login_credentials(
    service_id: &str,
    username: &str,
    password: &str,
    vault_dir: &Path,
) -> Result<TrackerAuthResult, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let client = http_client()?;
    match sid.as_str() {
        "kitsu" => {
            let resp = client
                .post(KITSU_OAUTH_URL)
                .form(&[
                    ("grant_type", "password"),
                    ("client_id", KITSU_CLIENT_ID),
                    ("username", username.trim()),
                    ("password", password),
                ])
                .send()
                .await
                .map_err(|e| format!("Falha conectando ao Kitsu: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Kitsu recusou credenciais (HTTP {}).", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            let tok = val
                .get("access_token")
                .and_then(|v| v.as_str())
                .ok_or_else(|| "Kitsu não retornou access_token.".to_string())?;
            save_local_secret(vault_dir, &secret_key("kitsu"), tok)?;
            if let Some(rt) = val.get("refresh_token").and_then(|v| v.as_str()) {
                let _ = save_local_secret(vault_dir, "tracker_kitsu_refresh", rt);
            }
            Ok(TrackerAuthResult {
                service_id: "kitsu".into(),
                service_name: "Kitsu".into(),
                username: username.trim().to_string(),
                user_id: String::new(),
                verified: true,
            })
        }
        "mangaupdates" => {
            let resp = client
                .put("https://api.mangaupdates.com/v1/account/login")
                .json(&json!({ "username": username.trim(), "password": password }))
                .send()
                .await
                .map_err(|e| format!("Falha conectando ao MangaUpdates: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("MangaUpdates recusou credenciais (HTTP {}).", resp.status()));
            }
            let val: Value = resp.json().await.map_err(|e| e.to_string())?;
            let tok = val
                .pointer("/context/session_token")
                .and_then(|v| v.as_str())
                .ok_or_else(|| "MangaUpdates não retornou session_token.".to_string())?;
            save_local_secret(vault_dir, &secret_key("mangaupdates"), tok)?;
            Ok(TrackerAuthResult {
                service_id: "mangaupdates".into(),
                service_name: "MangaUpdates".into(),
                username: username.trim().to_string(),
                user_id: val.pointer("/context/uid").map(|v| v.to_string()).unwrap_or_default(),
                verified: true,
            })
        }
        _ => Err(format!("Login por usuário/senha não suportado para '{sid}'.")),
    }
}

pub async fn complete_token_login(
    service_id: &str,
    service_name: &str,
    raw_input: &str,
    username_hint: &str,
    vault_dir: &Path,
) -> Result<TrackerAuthResult, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let trimmed = raw_input.trim();

    // Self-hosted Enhanced servers (Komga, Kavita, Suwayomi) accept JSON config or bare URL.
    if matches!(sid.as_str(), "komga" | "kavita" | "suwayomi") {
        let cfg = parse_self_hosted_config(trimmed)?;
        let serialized = serde_json::to_string(&cfg).map_err(|e| e.to_string())?;
        save_local_secret(vault_dir, &secret_key(&sid), &serialized)?;
        let label = if !username_hint.trim().is_empty() {
            username_hint.trim().to_string()
        } else {
            cfg.server_url
        };
        return Ok(TrackerAuthResult {
            service_id: sid,
            service_name: service_name.to_string(),
            username: label,
            user_id: String::new(),
            verified: false,
        });
    }

    // Handle PKCE code exchange when user pastes the redirect URL containing `?code=...`.
    if let Some(code) = extract_code_from_input(trimmed) {
        if let Some((verifier, redirect_uri)) = take_pkce_pending(&sid) {
            match sid.as_str() {
                "mal" => return exchange_mal_code(&code, &verifier, &redirect_uri, vault_dir).await,
                "comick" => return exchange_comick_code(&code, &verifier, &redirect_uri, vault_dir).await,
                "mangabaka" => return exchange_mangabaka_code(&code, &verifier, &redirect_uri, vault_dir).await,
                _ => {}
            }
        }
    }

    // Session cookie trackers and client_id:token pairs may legitimately contain colons/semicolons.
    let token = if matches!(sid.as_str(), "ranobedb" | "novelupdates" | "novellist" | "trakt" | "simkl") {
        if trimmed.is_empty() {
            return Err("Cole o token ou cookie de sessão válido.".into());
        }
        match sid.as_str() {
            "ranobedb" => normalize_ranobedb_cookie(trimmed)
                .ok_or_else(|| "Cookie auth_session do RanobeDB inválido.".to_string())?,
            "novellist" => normalize_novellist_token(trimmed)
                .ok_or_else(|| "Token Bearer JWT do NovelList inválido.".to_string())?,
            _ => trimmed.to_string(),
        }
    } else {
        extract_token_from_input(trimmed)
            .ok_or_else(|| "Cole a URL completa de retorno ou o token OAuth válido.".to_string())?
    };

    match sid.as_str() {
        "anilist" => {
            let (uid, uname) = verify_anilist_token(&token).await?;
            save_local_secret(vault_dir, &secret_key("anilist"), &token)?;
            Ok(TrackerAuthResult {
                service_id: "anilist".into(),
                service_name: "AniList".into(),
                username: uname,
                user_id: uid,
                verified: true,
            })
        }
        "bangumi" => {
            let (uid, uname) = verify_bangumi_token(&token).await?;
            save_local_secret(vault_dir, &secret_key("bangumi"), &token)?;
            Ok(TrackerAuthResult {
                service_id: "bangumi".into(),
                service_name: "Bangumi".into(),
                username: uname,
                user_id: uid,
                verified: true,
            })
        }
        "shikimori" => {
            let (uid, uname) = verify_shikimori_token(&token).await?;
            save_local_secret(vault_dir, &secret_key("shikimori"), &token)?;
            Ok(TrackerAuthResult {
                service_id: "shikimori".into(),
                service_name: "Shikimori".into(),
                username: uname,
                user_id: uid,
                verified: true,
            })
        }
        "comick" => {
            let (uid, uname) = verify_comick_token(&token).await?;
            save_local_secret(vault_dir, &secret_key("comick"), &token)?;
            Ok(TrackerAuthResult {
                service_id: "comick".into(),
                service_name: "ComicK".into(),
                username: uname,
                user_id: uid,
                verified: true,
            })
        }
        "mangabaka" => {
            let (uid, uname) = verify_mangabaka_token(&token).await?;
            save_local_secret(vault_dir, &secret_key("mangabaka"), &token)?;
            Ok(TrackerAuthResult {
                service_id: "mangabaka".into(),
                service_name: "MangaBaka".into(),
                username: uname,
                user_id: uid,
                verified: true,
            })
        }
        "hikka" => {
            let (uid, uname) = verify_hikka_token(&token).await?;
            save_local_secret(vault_dir, &secret_key("hikka"), &token)?;
            Ok(TrackerAuthResult {
                service_id: "hikka".into(),
                service_name: "Hikka".into(),
                username: uname,
                user_id: uid,
                verified: true,
            })
        }
        _ => {
            save_local_secret(vault_dir, &secret_key(&sid), &token)?;
            Ok(TrackerAuthResult {
                service_id: sid,
                service_name: service_name.to_string(),
                username: username_hint.trim().to_string(),
                user_id: String::new(),
                verified: false,
            })
        }
    }
}

pub async fn anilist_search_media(query: &str, media_type: &str, vault_dir: &Path) -> Result<Value, String> {
    let type_filter = match media_type.to_ascii_lowercase().as_str() {
        "anime" => "type: ANIME",
        "novel" => "type: MANGA, format_in: [NOVEL]",
        _ => "type: MANGA, format_not_in: [NOVEL]",
    };
    let count_field = if media_type.eq_ignore_ascii_case("anime") {
        "episodes"
    } else {
        "chapters"
    };
    let gql = format!(
        "query ($q: String) {{ Page(perPage: 15) {{ media(search: $q, {type_filter}) {{ id title {{ userPreferred romaji english native }} coverImage {{ large }} format countryOfOrigin status {count_field} description(asHtml: false) startDate {{ year month day }} averageScore staff(perPage: 5) {{ edges {{ role node {{ name {{ userPreferred full native }} }} }} }} }} }} }}"
    );
    let token = load_local_secret(vault_dir, &secret_key("anilist")).ok().flatten();
    let client = http_client()?;
    let mut req = client.post(ANILIST_GRAPHQL_URL).json(&json!({
        "query": gql,
        "variables": { "q": query }
    }));
    if let Some(tok) = token.filter(|t| !t.trim().is_empty()) {
        req = req.bearer_auth(tok);
    }
    let resp = req
        .send()
        .await
        .map_err(|e| format!("Falha buscando no AniList: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("AniList retornou HTTP {}.", resp.status()));
    }
    let val: Value = resp.json().await.map_err(|e| e.to_string())?;
    Ok(json!(normalize_anilist_results(&val, media_type)))
}

pub async fn anilist_update_progress(
    media_id: i64,
    status: &str,
    progress: i64,
    score_raw: Option<f64>,
    vault_dir: &Path,
) -> Result<Value, String> {
    let token = load_local_secret(vault_dir, &secret_key("anilist"))?
        .filter(|t| !t.trim().is_empty())
        .ok_or_else(|| "REQUER_AUTENTICACAO: AniList não autenticado. Conecte sua conta pelo navegador primeiro.".to_string())?;
    let gql_status = match status.to_ascii_lowercase().as_str() {
        "completed" => "COMPLETED",
        "paused" | "on_hold" => "PAUSED",
        "dropped" => "DROPPED",
        "planning" | "plan_to_read" => "PLANNING",
        "repeating" => "REPEATING",
        _ => "CURRENT",
    };
    let client = http_client()?;
    let resp = client
        .post(ANILIST_GRAPHQL_URL)
        .bearer_auth(token)
        .json(&json!({
            "query": "mutation ($mediaId: Int!, $status: MediaListStatus, $progress: Int, $score: Float) { SaveMediaListEntry(mediaId: $mediaId, status: $status, progress: $progress, score: $score) { id status progress score } }",
            "variables": {
                "mediaId": media_id,
                "status": gql_status,
                "progress": progress,
                "score": score_raw,
            }
        }))
        .send()
        .await
        .map_err(|e| format!("Falha atualizando progresso no AniList: {e}"))?;
    let status_code = resp.status();
    let val: Value = resp.json().await.map_err(|e| e.to_string())?;
    if !status_code.is_success() || val.get("errors").is_some() {
        return Err(format!("AniList recusou atualização (HTTP {status_code})."));
    }
    Ok(val.pointer("/data/SaveMediaListEntry").cloned().unwrap_or(val))
}

/// Verifies live account validity, username, user_id, and avatar without faking connected state.
pub async fn verify_tracker_account(service_id: &str, vault_dir: &Path) -> TrackerAccountStatus {
    let sid = service_id.trim().to_ascii_lowercase();
    let sname = oauth_service_name(&sid).to_string();
    let tok = load_local_secret(vault_dir, &secret_key(&sid))
        .ok()
        .flatten()
        .filter(|s| !s.trim().is_empty());
    let Some(token) = tok else {
        return TrackerAccountStatus {
            service_id: sid,
            service_name: sname,
            connected: false,
            valid: false,
            expired: false,
            username: String::new(),
            user_id: String::new(),
            avatar_url: String::new(),
            error: "Não conectado.".into(),
        };
    };

    let Ok(client) = http_client() else {
        return TrackerAccountStatus {
            service_id: sid,
            service_name: sname,
            connected: true,
            valid: false,
            expired: false,
            username: String::new(),
            user_id: String::new(),
            avatar_url: String::new(),
            error: "Cliente HTTP indisponível.".into(),
        };
    };

    match sid.as_str() {
        "anilist" => {
            let resp = client
                .post(ANILIST_GRAPHQL_URL)
                .bearer_auth(&token)
                .json(&json!({ "query": "query { Viewer { id name avatar { medium } } }" }))
                .send()
                .await;
            match resp {
                Ok(r) => {
                    let st = r.status();
                    let body: Value = r.json().await.unwrap_or(Value::Null);
                    if st.is_success() && body.get("errors").is_none() {
                        let v = &body["data"]["Viewer"];
                        TrackerAccountStatus {
                            service_id: sid, service_name: sname, connected: true, valid: true, expired: false,
                            username: v["name"].as_str().unwrap_or("AniList").into(),
                            user_id: json_id_str(&v["id"]),
                            avatar_url: v.pointer("/avatar/medium").and_then(|x| x.as_str()).unwrap_or("").into(),
                            error: String::new(),
                        }
                    } else {
                        TrackerAccountStatus {
                            service_id: sid, service_name: sname, connected: true, valid: false,
                            expired: st == reqwest::StatusCode::UNAUTHORIZED,
                            username: String::new(), user_id: String::new(), avatar_url: String::new(),
                            error: format!("AniList recusou token (HTTP {st})."),
                        }
                    }
                }
                Err(e) => TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false, expired: false,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: format!("Offline / rede indisponível: {e}"),
                },
            }
        }
        "mal" => {
            let resp = client
                .get("https://api.myanimelist.net/v2/users/@me?fields=id,name,picture")
                .bearer_auth(&token)
                .send()
                .await;
            match resp {
                Ok(r) if r.status().is_success() => {
                    let v: Value = r.json().await.unwrap_or(Value::Null);
                    TrackerAccountStatus {
                        service_id: sid, service_name: sname, connected: true, valid: true, expired: false,
                        username: v["name"].as_str().unwrap_or("MAL").into(),
                        user_id: json_id_str(&v["id"]),
                        avatar_url: v["picture"].as_str().unwrap_or("").into(),
                        error: String::new(),
                    }
                }
                Ok(r) => TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false,
                    expired: r.status() == reqwest::StatusCode::UNAUTHORIZED,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: format!("MAL recusou token (HTTP {}).", r.status()),
                },
                Err(e) => TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false, expired: false,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: format!("Offline / rede indisponível: {e}"),
                },
            }
        }
        "kitsu" => {
            let resp = client
                .get(format!("{KITSU_BASE_URL}/users?filter[self]=true"))
                .header("Accept", "application/vnd.api+json")
                .bearer_auth(&token)
                .send()
                .await;
            match resp {
                Ok(r) if r.status().is_success() => {
                    let v: Value = r.json().await.unwrap_or(Value::Null);
                    let row = &v["data"][0];
                    TrackerAccountStatus {
                        service_id: sid, service_name: sname, connected: true, valid: true, expired: false,
                        username: row.pointer("/attributes/name").and_then(|x| x.as_str()).unwrap_or("Kitsu").into(),
                        user_id: row["id"].as_str().unwrap_or("").into(),
                        avatar_url: row.pointer("/attributes/avatar/small").and_then(|x| x.as_str()).unwrap_or("").into(),
                        error: String::new(),
                    }
                }
                Ok(r) => TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false,
                    expired: r.status() == reqwest::StatusCode::UNAUTHORIZED,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: format!("Kitsu recusou token (HTTP {}).", r.status()),
                },
                Err(e) => TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false, expired: false,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: format!("Offline / rede indisponível: {e}"),
                },
            }
        }
        "trakt" => {
            let Ok((client_id, access_token)) = parse_client_token_pair(&token) else {
                return TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false, expired: true,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: "Credencial Trakt inválida.".into(),
                };
            };
            if access_token.is_empty() {
                return TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false, expired: false,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: "Apenas Client ID configurado (sem login do usuário).".into(),
                };
            }
            let resp = client
                .get("https://api.trakt.tv/users/settings")
                .header("trakt-api-version", "2")
                .header("trakt-api-key", &client_id)
                .bearer_auth(&access_token)
                .send()
                .await;
            match resp {
                Ok(r) if r.status().is_success() => {
                    let v: Value = r.json().await.unwrap_or(Value::Null);
                    TrackerAccountStatus {
                        service_id: sid, service_name: sname, connected: true, valid: true, expired: false,
                        username: v.pointer("/user/username").and_then(|x| x.as_str()).unwrap_or("Trakt").into(),
                        user_id: v.pointer("/user/ids/slug").and_then(|x| x.as_str()).unwrap_or("").into(),
                        avatar_url: v.pointer("/user/images/avatar/full").and_then(|x| x.as_str()).unwrap_or("").into(),
                        error: String::new(),
                    }
                }
                Ok(r) => TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false,
                    expired: r.status() == reqwest::StatusCode::UNAUTHORIZED,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: format!("Trakt recusou sessão (HTTP {}).", r.status()),
                },
                Err(e) => TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false, expired: false,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: format!("Offline / rede indisponível: {e}"),
                },
            }
        }
        "simkl" => {
            let Ok((client_id, access_token)) = parse_client_token_pair(&token) else {
                return TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false, expired: true,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: "Credencial Simkl inválida.".into(),
                };
            };
            if access_token.is_empty() {
                return TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false, expired: false,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: "Apenas Client ID configurado (sem login do usuário).".into(),
                };
            }
            let resp = client
                .get(format!("https://api.simkl.com/users/settings?client_id={}", encode_q(&client_id)))
                .bearer_auth(&access_token)
                .send()
                .await;
            match resp {
                Ok(r) if r.status().is_success() => {
                    let v: Value = r.json().await.unwrap_or(Value::Null);
                    TrackerAccountStatus {
                        service_id: sid, service_name: sname, connected: true, valid: true, expired: false,
                        username: v.pointer("/user/name").and_then(|x| x.as_str()).unwrap_or("Simkl").into(),
                        user_id: v.pointer("/account/id").map(json_id_str).unwrap_or_default(),
                        avatar_url: v.pointer("/user/avatar").and_then(|x| x.as_str()).unwrap_or("").into(),
                        error: String::new(),
                    }
                }
                Ok(r) => TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false,
                    expired: r.status() == reqwest::StatusCode::UNAUTHORIZED,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: format!("Simkl recusou sessão (HTTP {}).", r.status()),
                },
                Err(e) => TrackerAccountStatus {
                    service_id: sid, service_name: sname, connected: true, valid: false, expired: false,
                    username: String::new(), user_id: String::new(), avatar_url: String::new(),
                    error: format!("Offline / rede indisponível: {e}"),
                },
            }
        }
        "bangumi" => match verify_bangumi_token(&token).await {
            Ok((uid, uname)) => TrackerAccountStatus { service_id: sid, service_name: sname, connected: true, valid: true, expired: false, username: uname, user_id: uid, avatar_url: String::new(), error: String::new() },
            Err(e) => TrackerAccountStatus { service_id: sid, service_name: sname, connected: true, valid: false, expired: e.contains("401"), username: String::new(), user_id: String::new(), avatar_url: String::new(), error: e },
        },
        "shikimori" => match verify_shikimori_token(&token).await {
            Ok((uid, uname)) => TrackerAccountStatus { service_id: sid, service_name: sname, connected: true, valid: true, expired: false, username: uname, user_id: uid, avatar_url: String::new(), error: String::new() },
            Err(e) => TrackerAccountStatus { service_id: sid, service_name: sname, connected: true, valid: false, expired: e.contains("401"), username: String::new(), user_id: String::new(), avatar_url: String::new(), error: e },
        },
        "comick" => match verify_comick_token(&token).await {
            Ok((uid, uname)) => TrackerAccountStatus { service_id: sid, service_name: sname, connected: true, valid: true, expired: false, username: uname, user_id: uid, avatar_url: String::new(), error: String::new() },
            Err(e) => TrackerAccountStatus { service_id: sid, service_name: sname, connected: true, valid: false, expired: e.contains("401"), username: String::new(), user_id: String::new(), avatar_url: String::new(), error: e },
        },
        "mangabaka" => match verify_mangabaka_token(&token).await {
            Ok((uid, uname)) => TrackerAccountStatus { service_id: sid, service_name: sname, connected: true, valid: true, expired: false, username: uname, user_id: uid, avatar_url: String::new(), error: String::new() },
            Err(e) => TrackerAccountStatus { service_id: sid, service_name: sname, connected: true, valid: false, expired: e.contains("401"), username: String::new(), user_id: String::new(), avatar_url: String::new(), error: e },
        },
        "hikka" => match verify_hikka_token(&token).await {
            Ok((uid, uname)) => TrackerAccountStatus { service_id: sid, service_name: sname, connected: true, valid: true, expired: false, username: uname, user_id: uid, avatar_url: String::new(), error: String::new() },
            Err(e) => TrackerAccountStatus { service_id: sid, service_name: sname, connected: true, valid: false, expired: e.contains("401"), username: String::new(), user_id: String::new(), avatar_url: String::new(), error: e },
        },
        _ => TrackerAccountStatus {
            service_id: sid,
            service_name: sname,
            connected: true,
            valid: false,
            expired: false,
            username: "Sessão salva (não verificável ao vivo)".into(),
            user_id: String::new(),
            avatar_url: String::new(),
            error: "Verificação remota automática não suportada por este serviço.".into(),
        },
    }
}

/// Attempts silent OAuth2 refresh for public-client PKCE/OAuth trackers using saved refresh tokens.
pub async fn refresh_tracker_token(service_id: &str, vault_dir: &Path) -> Result<String, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let rt = load_local_secret(vault_dir, &refresh_secret_key(&sid))?
        .filter(|s| !s.trim().is_empty())
        .ok_or_else(|| format!("Refresh token indisponível para '{sid}'."))?;
    let client = http_client()?;
    let resp = match sid.as_str() {
        "mal" => client
            .post("https://myanimelist.net/v1/oauth2/token")
            .form(&[("client_id", MAL_CLIENT_ID), ("grant_type", "refresh_token"), ("refresh_token", &rt)])
            .send()
            .await,
        "kitsu" => client
            .post(KITSU_OAUTH_URL)
            .form(&[("client_id", KITSU_CLIENT_ID), ("grant_type", "refresh_token"), ("refresh_token", &rt)])
            .send()
            .await,
        "comick" => client
            .post(format!("{COMICK_OAUTH_URL}/token"))
            .form(&[("client_id", COMICK_CLIENT_ID), ("grant_type", "refresh_token"), ("refresh_token", &rt)])
            .send()
            .await,
        "mangabaka" => client
            .post(format!("{MANGABAKA_BASE_URL}/auth/oauth2/token"))
            .form(&[("client_id", MANGABAKA_CLIENT_ID), ("grant_type", "refresh_token"), ("refresh_token", &rt)])
            .send()
            .await,
        _ => return Err(format!("Refresh automático não suportado para '{sid}'.")),
    }
    .map_err(|e| format!("Falha renovando sessão {sid}: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("Renovação de token {sid} recusada (HTTP {}).", resp.status()));
    }
    let val: Value = resp.json().await.map_err(|e| e.to_string())?;
    let new_tok = val
        .get("access_token")
        .and_then(|v| v.as_str())
        .ok_or_else(|| format!("{sid} não retornou novo access_token."))?;
    save_local_secret(vault_dir, &secret_key(&sid), new_tok)?;
    if let Some(new_rt) = val.get("refresh_token").and_then(|v| v.as_str()) {
        let _ = save_local_secret(vault_dir, &refresh_secret_key(&sid), new_rt);
    }
    Ok(new_tok.to_string())
}

/// Starts secret-less OAuth 2.0 Device Authorization / PIN flow for Trakt or Simkl.
/// Requires an official public `client_id` (via env `PROJECT_NOX_{TRAKT|SIMKL}_CLIENT_ID` or saved advanced config).
pub async fn device_flow_start(
    service_id: &str,
    client_id_override: Option<&str>,
    vault_dir: &Path,
) -> Result<DeviceFlowStartResult, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    if let Some(ov) = client_id_override.map(str::trim).filter(|s| !s.is_empty()) {
        save_tracker_client_id(vault_dir, &sid, ov)?;
    }
    let client_id = resolve_public_client_id(vault_dir, &sid).ok_or_else(|| {
        format!(
            "APP_NAO_REGISTRADO: nenhum Client ID público oficial do Project Nox está configurado para '{}'. Registre uma aplicação pública (sem client_secret) ou informe o Client ID em Opções avançadas.",
            oauth_service_name(&sid)
        )
    })?;
    let client = http_client()?;
    match sid.as_str() {
        "trakt" => {
            let resp = client
                .post("https://auth.trakt.tv/oauth/device/code")
                .json(&json!({ "client_id": client_id }))
                .send()
                .await
                .map_err(|e| format!("Falha iniciando Device Flow Trakt: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Trakt recusou Device Flow (HTTP {}).", resp.status()));
            }
            let v: Value = resp.json().await.map_err(|e| e.to_string())?;
            let user_code = v["user_code"].as_str().unwrap_or("").to_string();
            let device_code = v["device_code"].as_str().unwrap_or("").to_string();
            let raw_url = v["verification_url"].as_str().unwrap_or("https://trakt.tv/activate");
            let verification_url = validate_official_verification_url("trakt", raw_url, "https://trakt.tv/activate");
            if user_code.is_empty() || device_code.is_empty() {
                return Err("Trakt retornou resposta de dispositivo incompleta.".into());
            }
            let browser_opened = open_system_browser(&verification_url);
            Ok(DeviceFlowStartResult {
                service_id: "trakt".into(),
                user_code,
                device_code,
                verification_url,
                expires_in: v["expires_in"].as_u64().unwrap_or(600),
                interval_sec: v["interval"].as_u64().unwrap_or(5),
                browser_opened,
            })
        }
        "simkl" => {
            let resp = client
                .post("https://api.simkl.com/oauth2/device")
                .form(&[("client_id", client_id.as_str()), ("scope", "media:read media:write")])
                .send()
                .await
                .map_err(|e| format!("Falha iniciando Device/PIN Flow Simkl: {e}"))?;
            if !resp.status().is_success() {
                return Err(format!("Simkl recusou Device/PIN Flow (HTTP {}).", resp.status()));
            }
            let v: Value = resp.json().await.map_err(|e| e.to_string())?;
            let user_code = v["user_code"].as_str().unwrap_or("").to_string();
            let device_code = v["device_code"].as_str().unwrap_or("").to_string();
            let raw_url = v
                .get("verification_uri")
                .or_else(|| v.get("verification_url"))
                .and_then(|x| x.as_str())
                .unwrap_or("https://simkl.com/pin");
            let verification_url = validate_official_verification_url("simkl", raw_url, "https://simkl.com/pin");
            if user_code.is_empty() || device_code.is_empty() {
                return Err("Simkl retornou resposta de dispositivo incompleta.".into());
            }
            let browser_opened = open_system_browser(&verification_url);
            Ok(DeviceFlowStartResult {
                service_id: "simkl".into(),
                user_code,
                device_code,
                verification_url,
                expires_in: v["expires_in"].as_u64().unwrap_or(600),
                interval_sec: v["interval"].as_u64().unwrap_or(5),
                browser_opened,
            })
        }
        _ => Err(format!("Device Flow não suportado para '{sid}'.")),
    }
}

/// Polls Trakt or Simkl Device Authorization once. Returns JSON `{ status: "pending"|"slow_down"|"authorized"|"expired"|"error", auth?, error? }`.
pub async fn device_flow_poll(
    service_id: &str,
    device_code: &str,
    vault_dir: &Path,
) -> Result<Value, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let client_id = resolve_public_client_id(vault_dir, &sid)
        .ok_or_else(|| format!("Client ID ausente para '{sid}'."))?;
    let client = http_client()?;
    match sid.as_str() {
        "trakt" => {
            let resp = client
                .post("https://auth.trakt.tv/oauth/device/token")
                .json(&json!({ "code": device_code, "client_id": client_id }))
                .send()
                .await
                .map_err(|e| format!("Falha consultando Trakt: {e}"))?;
            let status = resp.status();
            if status == reqwest::StatusCode::BAD_REQUEST {
                let body_txt = resp.text().await.unwrap_or_default().to_ascii_lowercase();
                if body_txt.contains("invalid_client") || body_txt.contains("invalid_grant") {
                    return Ok(json!({ "status": "error", "error": "Credencial ou código Trakt inválido." }));
                }
                return Ok(json!({ "status": "pending" }));
            }
            if status == reqwest::StatusCode::TOO_MANY_REQUESTS {
                return Ok(json!({ "status": "slow_down" }));
            }
            if status == reqwest::StatusCode::GONE || status == reqwest::StatusCode::NOT_FOUND {
                return Ok(json!({ "status": "expired", "error": "Código expirado. Inicie novamente." }));
            }
            if !status.is_success() {
                return Ok(json!({ "status": "error", "error": format!("Trakt HTTP {status}") }));
            }
            let v: Value = resp.json().await.map_err(|e| e.to_string())?;
            let Some(access_token) = v["access_token"].as_str() else {
                return Ok(json!({ "status": "error", "error": "access_token ausente na resposta Trakt." }));
            };
            let pair = format!("{client_id}:{access_token}");
            save_local_secret(vault_dir, &secret_key("trakt"), &pair)?;
            if let Some(rt) = v["refresh_token"].as_str() {
                let _ = save_local_secret(vault_dir, &refresh_secret_key("trakt"), rt);
            }
            let ver = verify_tracker_account("trakt", vault_dir).await;
            let auth = TrackerAuthResult {
                service_id: "trakt".into(),
                service_name: "Trakt".into(),
                username: if ver.username.is_empty() { "Trakt User".into() } else { ver.username },
                user_id: ver.user_id,
                verified: ver.valid,
            };
            Ok(json!({ "status": "authorized", "auth": auth }))
        }
        "simkl" => {
            let resp = client
                .post("https://api.simkl.com/oauth2/token")
                .form(&[
                    ("grant_type", "urn:ietf:params:oauth:grant-type:device_code"),
                    ("client_id", client_id.as_str()),
                    ("device_code", device_code),
                ])
                .send()
                .await
                .map_err(|e| format!("Falha consultando Simkl: {e}"))?;
            let status = resp.status();
            let v: Value = resp.json().await.unwrap_or(Value::Null);
            if !status.is_success() {
                let err_code = v["error"].as_str().unwrap_or("");
                if err_code == "slow_down" {
                    return Ok(json!({ "status": "slow_down" }));
                }
                if err_code == "authorization_pending" {
                    return Ok(json!({ "status": "pending" }));
                }
                if err_code == "expired_token" {
                    return Ok(json!({ "status": "expired", "error": "PIN expirado. Inicie novamente." }));
                }
                return Ok(json!({ "status": "error", "error": format!("Simkl HTTP {status} ({err_code})") }));
            }
            let Some(access_token) = v["access_token"].as_str() else {
                return Ok(json!({ "status": "pending" }));
            };
            let pair = format!("{client_id}:{access_token}");
            save_local_secret(vault_dir, &secret_key("simkl"), &pair)?;
            if let Some(rt) = v["refresh_token"].as_str() {
                let _ = save_local_secret(vault_dir, &refresh_secret_key("simkl"), rt);
            }
            let ver = verify_tracker_account("simkl", vault_dir).await;
            let auth = TrackerAuthResult {
                service_id: "simkl".into(),
                service_name: "Simkl".into(),
                username: if ver.username.is_empty() { "Simkl User".into() } else { ver.username },
                user_id: ver.user_id,
                verified: ver.valid,
            };
            Ok(json!({ "status": "authorized", "auth": auth }))
        }
        _ => Err(format!("Device Flow não suportado para '{sid}'.")),
    }
}

/// Pulls remote entry state (external -> Project Nox) for bidirectional sync.
pub async fn tracker_pull_entry(
    service_id: &str,
    remote_id: &str,
    media_type: &str,
    vault_dir: &Path,
) -> Result<RemoteTrackEntry, String> {
    let sid = service_id.trim().to_ascii_lowercase();
    let rid = remote_id.trim();
    let token = load_local_secret(vault_dir, &secret_key(&sid))?
        .filter(|s| !s.trim().is_empty())
        .ok_or_else(|| format!("REQUER_AUTENTICACAO: '{sid}' não conectado."))?;
    let mt = media_type.to_ascii_lowercase();
    let client = http_client()?;

    match sid.as_str() {
        "anilist" => {
            let mid: i64 = rid.parse().map_err(|_| "ID AniList inválido.")?;
            let resp = client
                .post(ANILIST_GRAPHQL_URL)
                .bearer_auth(&token)
                .json(&json!({
                    "query": "query($mediaId: Int!) { Media(id: $mediaId) { episodes chapters mediaListEntry { status progress score(format: POINT_10_DECIMAL) } } }",
                    "variables": { "mediaId": mid }
                }))
                .send()
                .await
                .map_err(|e| format!("Falha consultando AniList: {e}"))?;
            if resp.status() == reqwest::StatusCode::UNAUTHORIZED {
                return Err("REQUER_AUTENTICACAO: sessão do AniList expirada.".into());
            }
            if !resp.status().is_success() {
                return Err(format!("AniList retornou HTTP {}.", resp.status()));
            }
            let v: Value = resp.json().await.map_err(|e| e.to_string())?;
            let entry = v.pointer("/data/Media/mediaListEntry").ok_or_else(|| "Obra ainda não está na sua lista do AniList.".to_string())?;
            if entry.is_null() {
                return Err("Obra ainda não está na sua lista do AniList.".into());
            }
            let status = match entry["status"].as_str().unwrap_or("CURRENT") {
                "COMPLETED" => "completed",
                "PAUSED" => "on_hold",
                "DROPPED" => "dropped",
                "PLANNING" => "plan_to_read",
                "REPEATING" => "repeating",
                _ => "reading",
            };
            let total = if matches!(mt.as_str(), "anime" | "streaming") {
                v.pointer("/data/Media/episodes").and_then(|x| x.as_i64()).unwrap_or(0)
            } else {
                v.pointer("/data/Media/chapters").and_then(|x| x.as_i64()).unwrap_or(0)
            };
            Ok(RemoteTrackEntry {
                service_id: sid,
                remote_id: rid.into(),
                status: status.into(),
                progress: entry["progress"].as_i64().unwrap_or(0),
                score: entry["score"].as_f64().unwrap_or(0.0),
                total_units: total,
            })
        }
        "mal" => {
            let api_mt = if matches!(mt.as_str(), "anime" | "streaming") { "anime" } else { "manga" };
            let resp = client
                .get(format!("https://api.myanimelist.net/v2/{api_mt}/{rid}?fields=my_list_status,num_episodes,num_chapters"))
                .bearer_auth(&token)
                .send()
                .await
                .map_err(|e| format!("Falha consultando MAL: {e}"))?;
            if resp.status() == reqwest::StatusCode::UNAUTHORIZED {
                return Err("REQUER_AUTENTICACAO: sessão do MyAnimeList expirada.".into());
            }
            if !resp.status().is_success() {
                return Err(format!("MyAnimeList retornou HTTP {}.", resp.status()));
            }
            let v: Value = resp.json().await.map_err(|e| e.to_string())?;
            let ms = v.get("my_list_status").ok_or_else(|| "Obra não encontrada na sua lista do MAL.".to_string())?;
            let status = match ms["status"].as_str().unwrap_or("reading") {
                "completed" => "completed",
                "on_hold" => "on_hold",
                "dropped" => "dropped",
                "plan_to_read" | "plan_to_watch" => "plan_to_read",
                _ => "reading",
            };
            let prog = if api_mt == "anime" {
                ms["num_episodes_watched"].as_i64().unwrap_or(0)
            } else {
                ms["num_chapters_read"].as_i64().unwrap_or(0)
            };
            let total = if api_mt == "anime" {
                v["num_episodes"].as_i64().unwrap_or(0)
            } else {
                v["num_chapters"].as_i64().unwrap_or(0)
            };
            Ok(RemoteTrackEntry {
                service_id: sid,
                remote_id: rid.into(),
                status: status.into(),
                progress: prog,
                score: ms["score"].as_f64().unwrap_or(0.0),
                total_units: total,
            })
        }
        "kitsu" => {
            let me_resp = client
                .get(format!("{KITSU_BASE_URL}/users?filter[self]=true"))
                .header("Accept", "application/vnd.api+json")
                .bearer_auth(&token)
                .send()
                .await
                .map_err(|e| format!("Falha consultando Kitsu: {e}"))?;
            if me_resp.status() == reqwest::StatusCode::UNAUTHORIZED {
                return Err("REQUER_AUTENTICACAO: sessão do Kitsu expirada.".into());
            }
            if !me_resp.status().is_success() {
                return Err(format!("Kitsu retornou HTTP {}.", me_resp.status()));
            }
            let me_v: Value = me_resp.json().await.map_err(|e| e.to_string())?;
            let uid = me_v.pointer("/data/0/id").and_then(|x| x.as_str()).ok_or_else(|| "Usuário Kitsu inválido.".to_string())?;
            let rel = if matches!(mt.as_str(), "anime" | "streaming") { "anime" } else { "manga" };
            let entry_resp = client
                .get(format!("{KITSU_BASE_URL}/library-entries?filter[userId]={uid}&filter[{rel}Id]={rid}"))
                .header("Accept", "application/vnd.api+json")
                .bearer_auth(&token)
                .send()
                .await
                .map_err(|e| format!("Falha consultando lista Kitsu: {e}"))?;
            if entry_resp.status() == reqwest::StatusCode::UNAUTHORIZED {
                return Err("REQUER_AUTENTICACAO: sessão do Kitsu expirada.".into());
            }
            if !entry_resp.status().is_success() {
                return Err(format!("Kitsu retornou HTTP {}.", entry_resp.status()));
            }
            let ev: Value = entry_resp.json().await.map_err(|e| e.to_string())?;
            let attrs = ev.pointer("/data/0/attributes").ok_or_else(|| "Obra ainda não está na sua lista do Kitsu.".to_string())?;
            let status = match attrs["status"].as_str().unwrap_or("current") {
                "completed" => "completed",
                "on_hold" => "on_hold",
                "dropped" => "dropped",
                "planned" => "plan_to_read",
                _ => "reading",
            };
            Ok(RemoteTrackEntry {
                service_id: sid,
                remote_id: rid.into(),
                status: status.into(),
                progress: attrs["progress"].as_i64().unwrap_or(0),
                score: attrs["ratingTwenty"].as_f64().map(|r| r / 2.0).unwrap_or(0.0),
                total_units: 0,
            })
        }
        _ => Err(format!("Sincronização reversa ainda não disponível para '{sid}'.")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn catalog_contains_all_15_android_trackers() {
        let cat = tracker_catalog();
        assert_eq!(cat.len(), 17);
        for id in [
            "mal", "anilist", "kitsu", "mangaupdates", "shikimori", "bangumi",
            "comick", "mangabaka", "hikka", "ranobedb", "novellist", "novelupdates",
            "komga", "kavita", "suwayomi", "trakt", "simkl",
        ] {
            assert!(cat.iter().any(|t| t.id == id), "Missing tracker {id}");
        }
        assert!(cat.iter().any(|t| t.id == "anilist" && t.auth_kind == "oauth_implicit"));
        assert!(cat.iter().any(|t| t.id == "mal" && t.auth_kind == "oauth_pkce"));
    }

    #[test]
    fn extracts_anilist_fragment_token_and_oauth_code() {
        let u = "nox://anilist-auth#access_token=eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.abc&token_type=Bearer&expires_in=31536000";
        assert_eq!(
            extract_token_from_input(u).as_deref(),
            Some("eyJhbGciOiJSUzI1NiIsInR5cCI6IkpXVCJ9.abc")
        );
        assert_eq!(extract_token_from_input("   "), None);
        assert_eq!(
            extract_code_from_input("app.mihon://comick-auth?code=abc123_xyz&state=s1").as_deref(),
            Some("abc123_xyz")
        );
        assert_eq!(extract_code_from_input("https://example.com/?state=no-code"), None);
    }

    #[test]
    fn pkce_s256_matches_rfc7636() {
        let (verifier, challenge) = generate_pkce_s256();
        assert!((43..=128).contains(&verifier.len()));
        assert_eq!(challenge.len(), 43);
        let recomputed = URL_SAFE_NO_PAD.encode(Sha256::digest(verifier.as_bytes()));
        assert_eq!(challenge, recomputed);
        assert!(!challenge.contains('='));
        assert!(!challenge.contains('+'));
        assert!(!challenge.contains('/'));
    }

    #[test]
    fn oauth_urls_cover_all_7_services_without_secrets() {
        let cases = [
            ("anilist", "anilist.co/api/v2/oauth/authorize", false),
            ("mal", "myanimelist.net/v1/oauth2/authorize", true),
            ("bangumi", "bgm.tv/oauth/authorize", false),
            ("shikimori", "shikimori.io/oauth/authorize", false),
            ("comick", "comick.dev/api/auth/oauth2/authorize", true),
            ("mangabaka", "mangabaka.org/auth/oauth2/authorize", true),
            ("hikka", "hikka.io/oauth", false),
        ];
        for (sid, expected_host, expects_verifier) in cases {
            let (url, verifier) = oauth_authorize_url_for(sid).unwrap();
            assert!(url.contains(expected_host), "Unexpected URL for {sid}: {url}");
            assert!(!url.contains("client_secret"), "Secret leaked in {sid} URL");
            if expects_verifier {
                assert!(verifier.len() >= 43, "Missing PKCE verifier for {sid}");
            }
            if matches!(sid, "comick" | "mangabaka") {
                assert!(url.contains("code_challenge_method=S256"), "Missing S256 for {sid}");
                assert!(url.contains("state="), "Missing state for {sid}");
            }
        }
        assert!(oauth_authorize_url_for("unknown_svc").is_err());
    }

    #[test]
    fn normalizes_all_search_payloads_to_unified_shape() {
        let assert_shape = |item: &Value| {
            for key in [
                "id", "title", "cover", "author", "mediaType", "startDate",
                "publishingStatus", "score", "synopsis", "totalUnits", "trackingUrl",
            ] {
                assert!(item.get(key).is_some(), "Missing key '{key}' in {item}");
            }
        };

        let al = normalize_anilist_results(&json!({
            "data": { "Page": { "media": [{
                "id": 30002,
                "title": { "userPreferred": "Berserk" },
                "coverImage": { "large": "https://img/b.jpg" },
                "format": "MANGA",
                "countryOfOrigin": "JP",
                "status": "RELEASING",
                "chapters": 380,
                "description": "<b>Dark</b> fantasy &amp; action.",
                "startDate": { "year": 1989, "month": 8, "day": 25 },
                "averageScore": 93,
                "staff": { "edges": [{ "role": "Story & Art", "node": { "name": { "userPreferred": "Kentaro Miura" } } }] }
            }] } }
        }), "manga");
        assert_eq!(al.len(), 1);
        assert_shape(&al[0]);
        assert_eq!(al[0]["author"], "Kentaro Miura");
        assert_eq!(al[0]["score"], 9.3);
        assert_eq!(al[0]["synopsis"], "Dark fantasy & action.");
        assert_eq!(al[0]["startDate"], "1989-08-25");

        let rb = normalize_ranobedb_results(&json!({
            "books": [{ "id": 42, "title": "86 Vol 1", "image": { "filename": "abc.jpg" }, "c_release_date": "2017-02-10" }]
        }));
        assert_eq!(rb.len(), 1);
        assert_shape(&rb[0]);
        assert_eq!(rb[0]["cover"], "https://images.ranobedb.org/abc.jpg");

        let mb = normalize_mangabaka_results(&json!({
            "data": [{
                "id": 99,
                "titles": [{ "language": "en", "traits": [], "title": "Test Manga", "is_primary": true }],
                "cover": { "x250": { "x1": "https://img/mb.webp" } },
                "authors": ["Author A"],
                "type": "manhwa",
                "published": { "start_date": "2020-01-01" },
                "status": "ongoing",
                "rating": 8.4,
                "description": "Hello",
                "total_chapters": 50
            }]
        }));
        assert_eq!(mb.len(), 1);
        assert_shape(&mb[0]);
        assert_eq!(mb[0]["title"], "Test Manga");
        assert_eq!(mb[0]["trackingUrl"], "https://mangabaka.org/99");

        let ck = normalize_comick_results(&json!({
            "data": [{ "hid": "abc123", "title": "Solo", "year": 2018, "status": 2, "bayesian_rating": 8.9, "cover_url": "https://img/ck.jpg", "country": "kr", "url": "https://comick.dev/comic/solo", "description": "Rise" }]
        }));
        assert_eq!(ck.len(), 1);
        assert_shape(&ck[0]);
        assert_eq!(ck[0]["mediaType"], "Manhwa");
        assert_eq!(ck[0]["publishingStatus"], "Completed");

        let nu = parse_novelupdates_html(
            r#"<div class="search_main_box_nu"><div class="search_img_nu"><img src="https://cdn/nu.jpg" /></div><div class="search_title"><span id="sid555"></span><a href="https://www.novelupdates.com/series/test/">My Novel</a></div><div class="search_genre">Ongoing Action</div><div class="search_body_nu">Great &amp; fun story ... more>></div></div>"#,
        );
        assert_eq!(nu.len(), 1);
        assert_shape(&nu[0]);
        assert_eq!(nu[0]["id"], "555");
        assert_eq!(nu[0]["title"], "My Novel");
        assert_eq!(nu[0]["publishingStatus"], "Ongoing");
    }

    #[tokio::test]
    async fn push_progress_never_fakes_success_without_auth() {
        let tmp = tempfile::TempDir::new().unwrap();
        for sid in [
            "anilist", "mal", "kitsu", "mangaupdates", "shikimori", "bangumi",
            "comick", "mangabaka", "hikka", "ranobedb", "novellist", "novelupdates",
            "komga", "kavita", "suwayomi", "trakt", "simkl",
        ] {
            let err = tracker_push_progress(sid, "123", "manga", "reading", 5, None, tmp.path())
                .await
                .unwrap_err();
            assert!(
                err.contains("REQUER_AUTENTICACAO"),
                "Expected AUTH error for {sid}, got: {err}"
            );
        }
    }

    #[test]
    fn parse_client_token_pair_supports_colon_json_and_cid_only() {
        assert_eq!(parse_client_token_pair("cid123:tok456").unwrap(), ("cid123".into(), "tok456".into()));
        assert_eq!(parse_client_token_pair("cidOnly").unwrap(), ("cidOnly".into(), "".into()));
        assert_eq!(
            parse_client_token_pair(r#"{"clientId":"c1","accessToken":"t2"}"#).unwrap(),
            ("c1".into(), "t2".into())
        );
        assert!(parse_client_token_pair("").is_err());
    }

    #[tokio::test]
    async fn self_hosted_trackers_require_credentials_instead_of_empty_ok() {
        let tmp = tempfile::TempDir::new().unwrap();
        for sid in ["komga", "kavita", "suwayomi"] {
            let err = tracker_search_media(sid, "solo", "manga", tmp.path())
                .await
                .unwrap_err();
            assert!(
                err.contains("REQUER_AUTENTICACAO"),
                "Expected honest AUTH error for {sid}, got: {err}"
            );
        }
    }

    #[test]
    fn normalizes_ranobedb_cookie_and_novellist_jwt() {
        assert_eq!(
            normalize_ranobedb_cookie("foo=bar; auth_session=xyz123; Path=/").as_deref(),
            Some("auth_session=xyz123")
        );
        assert_eq!(
            normalize_ranobedb_cookie("xyz123").as_deref(),
            Some("auth_session=xyz123")
        );
        assert_eq!(normalize_ranobedb_cookie("other=value"), None);

        let fake_jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjMifQ.c2ln";
        assert_eq!(
            normalize_novellist_token(fake_jwt).as_deref(),
            Some(fake_jwt)
        );
        let json_blob = format!(r#"{{"access_token":"{fake_jwt}"}}"#);
        let b64 = URL_SAFE_NO_PAD.encode(json_blob.as_bytes());
        assert_eq!(
            normalize_novellist_token(&format!("base64-{b64}")).as_deref(),
            Some(fake_jwt)
        );
        assert_eq!(normalize_novellist_token("not-a-jwt"), None);
    }

    #[test]
    fn parses_external_streaming_ids() {
        assert_eq!(parse_external_media_id("imdb:tt0903747"), Some(("imdb", "tt0903747".into())));
        assert_eq!(parse_external_media_id("tt0903747"), Some(("imdb", "tt0903747".into())));
        assert_eq!(parse_external_media_id("tmdb:1396"), Some(("tmdb", "1396".into())));
        assert_eq!(parse_external_media_id("tvdb:81189"), Some(("tvdb", "81189".into())));
        assert_eq!(parse_external_media_id("tmdb:abc/def"), None);
        assert_eq!(parse_external_media_id("imdb:xyz"), None);
        assert_eq!(parse_external_media_id("Breaking Bad"), None);
        assert_eq!(normalize_ranobedb_cookie("a=b="), None);
        assert_eq!(normalize_ranobedb_cookie("bad\r\nInjected: 1"), None);
        assert_eq!(
            validate_official_verification_url("trakt", "https://evil.example/activate", "https://trakt.tv/activate"),
            "https://trakt.tv/activate"
        );
        assert_eq!(
            validate_official_verification_url("trakt", "https://trakt.tv/activate", "https://trakt.tv/activate"),
            "https://trakt.tv/activate"
        );
        assert_eq!(
            validate_official_verification_url("simkl", "http://simkl.com/pin", "https://simkl.com/pin"),
            "https://simkl.com/pin"
        );
        let (_, ver_c, st_c, redir_c) = oauth_authorize_url_with_state("comick").unwrap();
        assert!(ver_c.len() >= 43 && !st_c.is_empty() && redir_c == COMICK_REDIRECT_URI);
        let (_, ver_m, st_m, redir_m) = oauth_authorize_url_with_state("mangabaka").unwrap();
        assert!(ver_m.len() >= 43 && !st_m.is_empty() && redir_m == MANGABAKA_REDIRECT_URI);
        let (_, ver_mal, st_mal, redir_mal) = oauth_authorize_url_with_state("mal").unwrap();
        assert!(ver_mal.len() >= 43 && !st_mal.is_empty() && redir_mal == "nox://mal-auth");
    }

    #[test]
    fn trakt_and_simkl_sync_never_mark_whole_show_on_single_episode() {
        let (ep_t0, _) = build_trakt_sync_payload("show", 42, "reading", 0, None, None, "2027-01-02T00:00:00Z");
        assert_eq!(ep_t0, "/sync/watchlist", "progress=0 must NOT mark Ep. 1 watched on Trakt");
        let (ep_s0, body_s0) = build_simkl_sync_payload("tv", 77, "watching", 0, None, None);
        assert_eq!(ep_s0, "/sync/add-to-list", "progress=0 must NOT mark Ep. 1 watched on Simkl");
        assert_eq!(body_s0.pointer("/shows/0/to").and_then(|v| v.as_str()), Some("watching"));
        let (ep_t, body_t) = build_trakt_sync_payload("show", 42, "reading", 3, Some(1), Some(3), "2027-01-02T00:00:00Z");
        assert_eq!(ep_t, "/sync/history");
        assert!(body_t.pointer("/shows/0/seasons/0/episodes/0/number").and_then(|v| v.as_i64()) == Some(3));
        assert!(body_t.pointer("/shows/0/watched_at").is_none(), "Must not mark entire show watched for Ep. 3");

        let (ep_tw, body_tw) = build_trakt_sync_payload("movie", 99, "plan_to_read", 0, None, None, "2027-01-02T00:00:00Z");
        assert_eq!(ep_tw, "/sync/watchlist");
        assert_eq!(body_tw.pointer("/movies/0/ids/trakt").and_then(|v| v.as_i64()), Some(99));

        let (ep_s, body_s) = build_simkl_sync_payload("tv", 77, "watching", 5, Some(2), Some(5));
        assert_eq!(ep_s, "/sync/history");
        assert_eq!(body_s.pointer("/shows/0/seasons/0/number").and_then(|v| v.as_i64()), Some(2));
        assert_eq!(body_s.pointer("/shows/0/seasons/0/episodes/0/number").and_then(|v| v.as_i64()), Some(5));

        let (ep_sa, body_sa) = build_simkl_sync_payload("anime", 88, "watching", 12, None, Some(12));
        assert_eq!(ep_sa, "/sync/history");
        assert_eq!(body_sa.pointer("/anime/0/episodes/0/number").and_then(|v| v.as_i64()), Some(12));

        let (ep_sp, body_sp) = build_simkl_sync_payload("movie", 55, "planning", 0, None, None);
        assert_eq!(ep_sp, "/sync/add-to-list");
        assert_eq!(body_sp.pointer("/movies/0/to").and_then(|v| v.as_str()), Some("plantowatch"));
    }

    #[tokio::test]
    async fn device_flow_and_verify_fail_honestly_without_config() {
        let tmp = tempfile::TempDir::new().unwrap();
        let err = device_flow_start("trakt", None, tmp.path()).await.unwrap_err();
        assert!(err.contains("APP_NAO_REGISTRADO") || err.contains("Client ID"));
        let st = verify_tracker_account("anilist", tmp.path()).await;
        assert!(!st.connected && !st.valid);
        let _ = save_local_secret(tmp.path(), &secret_key("mal"), "tok_a");
        let _ = save_local_secret(tmp.path(), &refresh_secret_key("mal"), "ref_a");
        clear_tracker_secrets(tmp.path(), "mal");
        assert!(load_local_secret(tmp.path(), &secret_key("mal")).unwrap().is_none());
        assert!(load_local_secret(tmp.path(), &refresh_secret_key("mal")).unwrap().is_none());
    }
}
