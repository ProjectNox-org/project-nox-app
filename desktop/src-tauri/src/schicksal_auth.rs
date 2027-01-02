use crate::db::AppDb;
use crate::integrations::{delete_local_secret, load_local_secret, save_local_secret};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::path::Path;
use std::sync::OnceLock;

pub const OFFICIAL_SCHICKSAL_SITE_URL: &str = "https://projectschicksal.org";
pub const OFFICIAL_SCHICKSAL_SOURCE_ID: &str = "4679942111973328872";
pub const OFFICIAL_SCHICKSAL_PKG: &str = "eu.kanade.tachiyomi.extension.pt.projectnox";

// Vault keys (Windows Credential Manager via `keyring` on Windows; AES-256-GCM mode-0600 on Linux).
const VAULT_KEY_SESSION_SECRET: &str = "schicksal_session_secret";
const VAULT_KEY_DEVICE_PENDING: &str = "schicksal_device_pending";

// Legacy plaintext SQLite keys (auto-migrated to encrypted vault and deleted on read/clear).
const LEGACY_SETTING_SESSION_SECRET: &str = "schicksal.session_secret_json";
const LEGACY_SETTING_DEVICE_PENDING: &str = "schicksal.device_auth_pending_secret_json";

// Non-secret profile metadata cached locally (excluded from backups & Nox Sync via `schicksal.` prefix).
const SETTING_PROFILE_META: &str = "schicksal.profile_meta_json";

static REFRESH_MUTEX: OnceLock<tokio::sync::Mutex<()>> = OnceLock::new();
static AUTH_GENERATION: OnceLock<std::sync::atomic::AtomicU64> = OnceLock::new();

fn refresh_mutex() -> &'static tokio::sync::Mutex<()> {
    REFRESH_MUTEX.get_or_init(|| tokio::sync::Mutex::new(()))
}

pub fn auth_generation() -> &'static std::sync::atomic::AtomicU64 {
    AUTH_GENERATION.get_or_init(|| std::sync::atomic::AtomicU64::new(1))
}

fn bump_auth_generation() {
    auth_generation().fetch_add(1, std::sync::atomic::Ordering::SeqCst);
}

pub fn validate_verification_url(raw: &str, base_url: &str) -> String {
    let fallback = format!("{}/device", base_url.trim_end_matches('/'));
    let Ok(candidate) = url::Url::parse(raw.trim()) else {
        return fallback;
    };
    let Ok(base) = url::Url::parse(base_url.trim()) else {
        return fallback;
    };
    let base_host = base.host_str().unwrap_or("").to_ascii_lowercase();
    let cand_host = candidate.host_str().unwrap_or("").to_ascii_lowercase();
    let is_loopback_base = base.scheme() == "http"
        && matches!(base_host.as_str(), "127.0.0.1" | "localhost");
    let scheme_ok = candidate.scheme() == "https"
        || (is_loopback_base && candidate.scheme() == "http" && cand_host == base_host);
    let host_ok = !cand_host.is_empty()
        && (cand_host == base_host || cand_host == "projectschicksal.org");
    if scheme_ok && host_ok {
        candidate.to_string()
    } else {
        fallback
    }
}

pub fn is_schicksal_source(pkg_name: &str, url: &str) -> bool {
    let p = pkg_name.trim().to_ascii_lowercase();
    if p == OFFICIAL_SCHICKSAL_PKG {
        return true;
    }
    let u = url.trim().to_ascii_lowercase();
    u.contains("projectschicksal.org")
}

pub fn is_schicksal_source_id(source_id: &str) -> bool {
    source_id.trim() == OFFICIAL_SCHICKSAL_SOURCE_ID
}

pub fn schicksal_base_url() -> String {
    if let Ok(over) = std::env::var("NOX_SCHICKSAL_TEST_BASE_URL") {
        let trimmed = over.trim().trim_end_matches('/');
        if !trimmed.is_empty()
            && (trimmed.starts_with("http://127.0.0.1:")
                || trimmed.starts_with("http://localhost:")
                || trimmed.starts_with("https://"))
        {
            return trimmed.to_string();
        }
    }
    OFFICIAL_SCHICKSAL_SITE_URL.to_string()
}

pub fn clean_totp_code(raw: &str) -> String {
    raw.chars()
        .filter(|c| c.is_ascii_alphanumeric())
        .collect::<String>()
        .to_ascii_uppercase()
}

pub fn redact_sensitive_error(msg: &str, secrets: &[&str]) -> String {
    let mut out = msg.to_string();
    for s in secrets {
        let t = s.trim();
        if t.len() >= 6 {
            out = out.replace(t, "[redacted]");
        }
    }
    out
}

pub fn classify_reqwest_error(err: &reqwest::Error) -> (&'static str, String) {
    let raw = err.to_string().to_lowercase();
    if err.is_timeout() || raw.contains("timed out") {
        return (
            "timeout",
            "Tempo esgotado ao conectar ao Project Schicksal. Verifique sua conexão e tente novamente.".into(),
        );
    }
    if raw.contains("dns error")
        || raw.contains("failed to lookup address")
        || raw.contains("name or service not known")
        || raw.contains("no such host")
    {
        return (
            "dns",
            "Não foi possível localizar o servidor Project Schicksal (falha de DNS).".into(),
        );
    }
    if raw.contains("tls")
        || raw.contains("ssl")
        || raw.contains("certificate")
        || raw.contains("handshake")
        || raw.contains("webpki")
    {
        return (
            "tls",
            "Falha ao validar o certificado de segurança (TLS) do Project Schicksal.".into(),
        );
    }
    if err.is_connect() || raw.contains("connection refused") || raw.contains("network is unreachable") {
        return (
            "connection",
            "Sem conexão com o servidor Project Schicksal. Verifique sua internet.".into(),
        );
    }
    (
        "connection",
        "Falha de comunicação com o Project Schicksal. Tente novamente em instantes.".into(),
    )
}

pub fn classify_auth_http_error(status: u16, server_msg: Option<&str>) -> (&'static str, String) {
    let clean_msg = server_msg
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .map(str::to_string);
    match status {
        401 => (
            "invalid_credentials",
            clean_msg.unwrap_or_else(|| "E-mail/usuário, senha ou código 2FA incorretos.".into()),
        ),
        403 => (
            "forbidden",
            clean_msg.unwrap_or_else(|| "Sua conta está temporariamente impedida de entrar.".into()),
        ),
        429 => (
            "rate_limited",
            clean_msg.unwrap_or_else(|| "Muitas tentativas seguidas. Aguarde alguns instantes e tente novamente.".into()),
        ),
        500..=599 => (
            "server_unavailable",
            clean_msg.unwrap_or_else(|| format!("Servidor Project Schicksal temporariamente indisponível (HTTP {status}).")),
        ),
        _ => (
            "auth_error",
            clean_msg.unwrap_or_else(|| format!("Não foi possível entrar na sua conta (HTTP {status}).")),
        ),
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SchicksalSessionSecret {
    pub access_token: String,
    pub refresh_token: String,
    pub expires_at_epoch_ms: i64,
    pub scopes: Vec<String>,
}

impl SchicksalSessionSecret {
    pub fn fingerprint(&self) -> String {
        let mut h = Sha256::new();
        h.update(self.access_token.as_bytes());
        h.update(b":");
        h.update(self.refresh_token.as_bytes());
        hex::encode(h.finalize())
    }
}

#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SchicksalProfileMeta {
    pub user_id: String,
    pub username: String,
    pub display_name: String,
    pub avatar_url: String,
    pub banner_url: String,
    pub age_status: String,
    pub xp_eligible: bool,
    pub xp_reason: String,
    pub frame_name: String,
    pub frame_color: String,
    pub equipped_title: String,
    pub level: i32,
    pub season_xp: i64,
    pub progress_percent: i32,
    pub unlocked_ach: i32,
    pub total_ach: i32,
    pub rank_position: i32,
    pub last_verified_epoch_ms: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SchicksalDevicePending {
    pub device_code: String,
    pub user_code: String,
    pub code_verifier: String,
    pub verification_url: String,
    pub interval_sec: u64,
    pub expires_at_epoch_ms: i64,
}

#[derive(Debug, Clone)]
pub struct AuthCheckError {
    pub kind: &'static str,
    pub message: String,
}

fn now_epoch_ms() -> i64 {
    chrono::Utc::now().timestamp_millis()
}

fn base64url_no_pad(bytes: &[u8]) -> String {
    use base64::engine::general_purpose::URL_SAFE_NO_PAD;
    use base64::Engine as _;
    URL_SAFE_NO_PAD.encode(bytes)
}

pub fn generate_pkce_pair() -> (String, String) {
    use rand::RngCore;
    let mut raw = [0u8; 32];
    rand::rngs::OsRng.fill_bytes(&mut raw);
    let verifier = base64url_no_pad(&raw);
    let challenge = base64url_no_pad(&Sha256::digest(verifier.as_bytes()));
    (verifier, challenge)
}

fn parse_expires_ms(expires_at: Option<&str>, expires_in: Option<i64>) -> i64 {
    if let Some(s) = expires_at.filter(|x| !x.trim().is_empty()) {
        if let Ok(dt) = chrono::DateTime::parse_from_rfc3339(s.trim()) {
            return dt.timestamp_millis();
        }
    }
    now_epoch_ms() + expires_in.unwrap_or(3600).max(60) * 1000
}

fn migrate_legacy_sqlite_secret(vault_dir: &Path, db: &AppDb, legacy_key: &str, vault_key: &str) -> Option<String> {
    let raw = db.get_setting(legacy_key).ok().flatten()?;
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        let _ = db.delete_setting(legacy_key);
        return None;
    }
    if save_local_secret(vault_dir, vault_key, trimmed).is_ok() {
        let _ = db.delete_setting(legacy_key);
    }
    Some(trimmed.to_string())
}

pub fn load_session_secret(vault_dir: &Path, db: &AppDb) -> Option<SchicksalSessionSecret> {
    let raw = match load_local_secret(vault_dir, VAULT_KEY_SESSION_SECRET) {
        Ok(Some(v)) if !v.trim().is_empty() => v,
        _ => migrate_legacy_sqlite_secret(vault_dir, db, LEGACY_SETTING_SESSION_SECRET, VAULT_KEY_SESSION_SECRET)?,
    };
    let sec: SchicksalSessionSecret = serde_json::from_str(&raw).ok()?;
    if sec.access_token.trim().is_empty() {
        return None;
    }
    Some(sec)
}

pub fn save_session_secret(vault_dir: &Path, db: &AppDb, sec: &SchicksalSessionSecret) -> Result<(), String> {
    let raw = serde_json::to_string(sec).map_err(|e| e.to_string())?;
    save_local_secret(vault_dir, VAULT_KEY_SESSION_SECRET, &raw)?;
    let _ = db.delete_setting(LEGACY_SETTING_SESSION_SECRET);
    bump_auth_generation();
    Ok(())
}

/// Persists a token pair rotated inside the JVM bridge back into the encrypted vault using
/// compare-and-swap under `refresh_mutex()` so a stale bridge token never overwrites a
/// logout, account switch, or newer Rust refresh.
pub async fn persist_rotated_from_bridge(
    vault_dir: &Path,
    db: &AppDb,
    expected_access_token: &str,
    access_token: &str,
    refresh_token: &str,
    expires_at_epoch_ms: i64,
) -> Result<bool, String> {
    let expected = expected_access_token.trim();
    let access = access_token.trim();
    if expected.is_empty() || access.is_empty() || access == expected {
        return Ok(false);
    }
    let _guard = refresh_mutex().lock().await;
    let Some(mut current) = load_session_secret(vault_dir, db) else {
        return Ok(false);
    };
    if current.access_token != expected {
        return Ok(false);
    }
    current.access_token = access.to_string();
    if !refresh_token.trim().is_empty() {
        current.refresh_token = refresh_token.trim().to_string();
    }
    if expires_at_epoch_ms > 0 {
        current.expires_at_epoch_ms = expires_at_epoch_ms;
    }
    save_session_secret(vault_dir, db, &current)?;
    Ok(true)
}

pub fn load_profile_meta(db: &AppDb) -> Option<SchicksalProfileMeta> {
    let raw = db.get_setting(SETTING_PROFILE_META).ok().flatten()?;
    if raw.trim().is_empty() {
        return None;
    }
    serde_json::from_str(&raw).ok()
}

pub fn save_profile_meta(db: &AppDb, meta: &SchicksalProfileMeta) -> Result<(), String> {
    let raw = serde_json::to_string(meta).map_err(|e| e.to_string())?;
    db.set_setting(SETTING_PROFILE_META, &raw)
}

pub fn clear_local_auth(vault_dir: &Path, db: &AppDb) {
    let _ = delete_local_secret(vault_dir, VAULT_KEY_SESSION_SECRET);
    let _ = delete_local_secret(vault_dir, VAULT_KEY_DEVICE_PENDING);
    let _ = db.delete_setting(LEGACY_SETTING_SESSION_SECRET);
    let _ = db.delete_setting(LEGACY_SETTING_DEVICE_PENDING);
    let _ = db.delete_setting(SETTING_PROFILE_META);
    bump_auth_generation();
}

pub fn load_device_pending(vault_dir: &Path, db: &AppDb) -> Option<SchicksalDevicePending> {
    let raw = match load_local_secret(vault_dir, VAULT_KEY_DEVICE_PENDING) {
        Ok(Some(v)) if !v.trim().is_empty() => v,
        _ => migrate_legacy_sqlite_secret(vault_dir, db, LEGACY_SETTING_DEVICE_PENDING, VAULT_KEY_DEVICE_PENDING)?,
    };
    serde_json::from_str(&raw).ok()
}

pub fn save_device_pending(
    vault_dir: &Path,
    db: &AppDb,
    pending: Option<&SchicksalDevicePending>,
) -> Result<(), String> {
    match pending {
        Some(p) => {
            let raw = serde_json::to_string(p).map_err(|e| e.to_string())?;
            save_local_secret(vault_dir, VAULT_KEY_DEVICE_PENDING, &raw)?;
            let _ = db.delete_setting(LEGACY_SETTING_DEVICE_PENDING);
            Ok(())
        }
        None => {
            let _ = delete_local_secret(vault_dir, VAULT_KEY_DEVICE_PENDING);
            let _ = db.delete_setting(LEGACY_SETTING_DEVICE_PENDING);
            Ok(())
        }
    }
}

pub fn build_bridge_auth_payload(sec: &SchicksalSessionSecret, meta: &SchicksalProfileMeta) -> Value {
    json!({
        "sourceId": OFFICIAL_SCHICKSAL_SOURCE_ID,
        "baseUrl": schicksal_base_url(),
        "accessToken": sec.access_token,
        "refreshToken": sec.refresh_token,
        "expiresAtEpochMs": sec.expires_at_epoch_ms,
        "protocolVersion": 2,
        "active": true,
        "userId": meta.user_id,
        "username": meta.username,
        "displayName": if meta.display_name.trim().is_empty() { &meta.username } else { &meta.display_name },
        "avatarUrl": meta.avatar_url,
        "bannerUrl": meta.banner_url,
        "ageStatus": meta.age_status,
        "xpEligible": meta.xp_eligible,
        "xpReason": meta.xp_reason,
        "frameName": meta.frame_name,
        "frameColor": meta.frame_color,
        "equippedTitle": meta.equipped_title,
        "level": meta.level,
        "seasonXp": meta.season_xp,
        "progressPercent": meta.progress_percent,
        "unlockedAch": meta.unlocked_ach,
        "totalAch": meta.total_ach,
        "rankPosition": meta.rank_position,
    })
}

fn parse_profile_from_me(body: &Value) -> SchicksalProfileMeta {
    let user = body.get("user").unwrap_or(&Value::Null);
    let prog = body.get("progression").unwrap_or(&Value::Null);
    let ranking = body.get("ranking").unwrap_or(&Value::Null);
    let ach = body.get("achievements").unwrap_or(&Value::Null);
    let caps = body.get("capabilities").unwrap_or(&Value::Null);
    let prefs = body.get("preferences").unwrap_or(&Value::Null);
    let frame = user.get("avatar_frame").unwrap_or(&Value::Null);
    let s = |v: &Value, k: &str| v.get(k).and_then(|x| x.as_str()).unwrap_or("").to_string();
    let i = |v: &Value, k: &str, d: i64| v.get(k).and_then(|x| x.as_i64()).unwrap_or(d);
    let b = |v: &Value, k: &str| v.get(k).and_then(|x| x.as_bool()).unwrap_or(false);
    let username = s(user, "username");
    let display_name = {
        let d = s(user, "display_name");
        if d.trim().is_empty() { username.clone() } else { d }
    };
    let xp = i(prog, "xp", 0);
    let season_xp = i(prog, "season_xp", xp).max(xp);
    let age_raw = {
        let p = s(prefs, "age_status");
        if !p.trim().is_empty() { p } else { s(caps, "age_status") }
    };
    let age_status = match age_raw.trim().to_ascii_uppercase().as_str() {
        "ADULT" => "ADULT",
        "MINOR" => "MINOR",
        _ => "UNKNOWN",
    }
    .to_string();
    SchicksalProfileMeta {
        user_id: s(user, "id"),
        username,
        display_name,
        avatar_url: s(user, "avatar_url"),
        banner_url: s(user, "banner_url"),
        age_status,
        xp_eligible: b(caps, "xp_eligible"),
        xp_reason: s(caps, "xp_reason"),
        frame_name: s(frame, "name"),
        frame_color: s(frame, "color"),
        equipped_title: {
            let t = s(user, "equipped_title");
            if t.is_empty() { s(prog, "current_title") } else { t }
        },
        level: i(prog, "level", 1) as i32,
        season_xp,
        progress_percent: i(prog, "progress_percent", 0).clamp(0, 100) as i32,
        unlocked_ach: i(ach, "unlocked_count", 0) as i32,
        total_ach: i(ach, "total_active", 0) as i32,
        rank_position: i(ranking, "position", 0) as i32,
        last_verified_epoch_ms: now_epoch_ms(),
    }
}

pub async fn refresh_access_token(
    client: &reqwest::Client,
    base_url: &str,
    refresh_token: &str,
) -> Result<Option<SchicksalSessionSecret>, AuthCheckError> {
    if refresh_token.trim().is_empty() {
        return Ok(None);
    }
    let resp = client
        .post(format!("{base_url}/api/mihon/v1/auth/refresh"))
        .header("Accept", "application/json")
        .json(&json!({ "refresh_token": refresh_token.trim() }))
        .send()
        .await
        .map_err(|e| {
            let (kind, msg) = classify_reqwest_error(&e);
            AuthCheckError {
                kind,
                message: redact_sensitive_error(&msg, &[refresh_token]),
            }
        })?;
    let status = resp.status().as_u16();
    if status == 401 || status == 403 {
        return Ok(None);
    }
    if !resp.status().is_success() {
        let (kind, msg) = classify_auth_http_error(status, None);
        return Err(AuthCheckError { kind, message: msg });
    }
    let body: Value = resp.json().await.map_err(|_| AuthCheckError {
        kind: "server_unavailable",
        message: "Resposta inválida ao renovar sessão no Project Schicksal.".into(),
    })?;
    let access = body
        .get("access_token")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    if body.get("ok").and_then(|v| v.as_bool()) != Some(true) || access.is_empty() {
        let err_code = body.get("error").and_then(|v| v.as_str()).unwrap_or("").trim();
        if matches!(
            err_code,
            "invalid_refresh" | "revoked" | "expired" | "expired_token" | "unauthorized"
        ) {
            return Ok(None);
        }
        return Err(AuthCheckError {
            kind: "server_unavailable",
            message: "Resposta inesperada ao renovar sessão no Project Schicksal.".into(),
        });
    }
    let next_refresh = body
        .get("refresh_token")
        .and_then(|v| v.as_str())
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(refresh_token)
        .to_string();
    let scopes = body
        .get("scopes")
        .and_then(|v| v.as_array())
        .map(|arr| arr.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
        .unwrap_or_default();
    Ok(Some(SchicksalSessionSecret {
        access_token: access,
        refresh_token: next_refresh,
        expires_at_epoch_ms: parse_expires_ms(
            body.get("expires_at").and_then(|v| v.as_str()),
            body.get("expires_in").and_then(|v| v.as_i64()),
        ),
        scopes,
    }))
}

async fn fetch_me_with_token(
    client: &reqwest::Client,
    base_url: &str,
    access_token: &str,
    extra_redact: &[&str],
) -> Result<SchicksalProfileMeta, AuthCheckError> {
    let me_url = format!("{base_url}/api/mihon/v1/me");
    let resp = client
        .get(&me_url)
        .header("Accept", "application/json")
        .bearer_auth(access_token)
        .send()
        .await
        .map_err(|e| {
            let (kind, msg) = classify_reqwest_error(&e);
            AuthCheckError {
                kind,
                message: redact_sensitive_error(&msg, extra_redact),
            }
        })?;
    let status = resp.status().as_u16();
    if status == 401 {
        return Err(AuthCheckError {
            kind: "expired",
            message: "Sessão expirada ou revogada. Faça login novamente.".into(),
        });
    }
    if !resp.status().is_success() {
        let (kind, msg) = classify_auth_http_error(status, None);
        return Err(AuthCheckError { kind, message: msg });
    }
    let body: Value = resp.json().await.map_err(|_| AuthCheckError {
        kind: "server_unavailable",
        message: "Resposta inválida do servidor ao consultar o perfil.".into(),
    })?;
    if body.get("ok").and_then(|v| v.as_bool()) == Some(false) {
        return Err(AuthCheckError {
            kind: "expired",
            message: body
                .get("message")
                .or_else(|| body.get("error"))
                .and_then(|v| v.as_str())
                .unwrap_or("Sessão inválida.")
                .to_string(),
        });
    }
    Ok(parse_profile_from_me(&body))
}

/// Strictly verifies the saved Bearer token against `GET /api/mihon/v1/me` (single-flight refresh on 401).
/// Never reports connected unless the live API confirms the session.
pub async fn verify_session_live(
    client: &reqwest::Client,
    vault_dir: &Path,
    db: &AppDb,
) -> Result<(SchicksalSessionSecret, SchicksalProfileMeta), AuthCheckError> {
    let base_url = schicksal_base_url();
    let mut sec = load_session_secret(vault_dir, db).ok_or_else(|| AuthCheckError {
        kind: "disconnected",
        message: "Conta não conectada.".into(),
    })?;

    let meta = match fetch_me_with_token(
        client,
        &base_url,
        &sec.access_token,
        &[&sec.access_token, &sec.refresh_token],
    )
    .await
    {
        Ok(m) => m,
        Err(err) if err.kind == "expired" => {
            let failed_access = sec.access_token.clone();
            let refreshed_opt = {
                let _guard = refresh_mutex().lock().await;
                let latest = load_session_secret(vault_dir, db);
                if let Some(cur) = latest {
                    if cur.access_token != failed_access && !cur.access_token.trim().is_empty() {
                        Some(cur)
                    } else {
                        match refresh_access_token(client, &base_url, &cur.refresh_token).await? {
                            Some(next) => {
                                save_session_secret(vault_dir, db, &next).map_err(|e| AuthCheckError {
                                    kind: "vault_error",
                                    message: e,
                                })?;
                                Some(next)
                            }
                            None => {
                                clear_local_auth(vault_dir, db);
                                None
                            }
                        }
                    }
                } else {
                    None
                }
            };
            let Some(refreshed) = refreshed_opt else {
                return Err(err);
            };
            sec = refreshed;
            match fetch_me_with_token(
                client,
                &base_url,
                &sec.access_token,
                &[&sec.access_token, &sec.refresh_token],
            )
            .await
            {
                Ok(m) => m,
                Err(e2) if e2.kind == "expired" => {
                    clear_local_auth(vault_dir, db);
                    return Err(e2);
                }
                Err(e2) => return Err(e2),
            }
        }
        Err(err) => return Err(err),
    };

    save_profile_meta(db, &meta).map_err(|e| AuthCheckError {
        kind: "vault_error",
        message: e,
    })?;
    Ok((sec, meta))
}

pub async fn login_with_credentials(
    client: &reqwest::Client,
    vault_dir: &Path,
    db: &AppDb,
    identifier: &str,
    password: &str,
    totp_code: Option<&str>,
) -> Result<Value, String> {
    let clean_id = identifier.trim();
    if clean_id.is_empty() {
        return Err("Informe seu e-mail ou @usuário.".into());
    }
    if password.is_empty() {
        return Err("Informe sua senha.".into());
    }
    let base_url = schicksal_base_url();
    let device_name = format!("Project Nox Desktop ({})", std::env::consts::OS);
    let mut payload = json!({
        "identifier": clean_id,
        "password": password,
        "device_name": device_name,
        "client_kind": "nox_app",
    });
    let cleaned_totp = totp_code.map(clean_totp_code).filter(|s| !s.is_empty());
    if let Some(ref code) = cleaned_totp {
        payload["totp_code"] = json!(code);
    }
    let resp = client
        .post(format!("{base_url}/api/mihon/v1/auth/login"))
        .header("Accept", "application/json")
        .json(&payload)
        .send()
        .await
        .map_err(|e| {
            let (_k, msg) = classify_reqwest_error(&e);
            redact_sensitive_error(&msg, &[password, cleaned_totp.as_deref().unwrap_or("")])
        })?;
    let status = resp.status().as_u16();
    let body: Value = resp.json().await.unwrap_or_else(|_| json!({}));
    if body.get("requires_2fa").and_then(|v| v.as_bool()) == Some(true) {
        return Ok(json!({
            "ok": false,
            "state": "awaiting_2fa",
            "requires2fa": true,
            "message": body.get("message").and_then(|v| v.as_str()).unwrap_or("Conta com 2FA ativo. Informe o código de verificação."),
        }));
    }
    let access = body
        .get("access_token")
        .and_then(|v| v.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    if body.get("ok").and_then(|v| v.as_bool()) == Some(true) && !access.is_empty() {
        let sec = SchicksalSessionSecret {
            access_token: access,
            refresh_token: body.get("refresh_token").and_then(|v| v.as_str()).unwrap_or("").to_string(),
            expires_at_epoch_ms: parse_expires_ms(
                body.get("expires_at").and_then(|v| v.as_str()),
                body.get("expires_in").and_then(|v| v.as_i64()),
            ),
            scopes: body
                .get("scopes")
                .and_then(|v| v.as_array())
                .map(|arr| arr.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
                .unwrap_or_default(),
        };
        // Verify /api/mihon/v1/me in memory BEFORE writing the new secret or touching previous metadata.
        let meta = fetch_me_with_token(
            client,
            &base_url,
            &sec.access_token,
            &[&sec.access_token, &sec.refresh_token, password, cleaned_totp.as_deref().unwrap_or("")],
        )
        .await
        .map_err(|e| e.message)?;
        save_session_secret(vault_dir, db, &sec)?;
        save_profile_meta(db, &meta)?;
        return Ok(json!({
            "ok": true,
            "state": "connected",
            "connected": true,
            "profile": meta,
        }));
    }
    let (_kind, msg) = classify_auth_http_error(
        status,
        body.get("message").and_then(|v| v.as_str()),
    );
    Err(redact_sensitive_error(&msg, &[password, cleaned_totp.as_deref().unwrap_or("")]))
}

pub async fn request_password_recovery(
    client: &reqwest::Client,
    identifier: &str,
) -> Result<Value, String> {
    let clean = identifier.trim();
    if clean.is_empty() {
        return Err("Informe seu e-mail ou @usuário.".into());
    }
    let base_url = schicksal_base_url();
    let resp = client
        .post(format!("{base_url}/api/mihon/v1/auth/recover"))
        .header("Accept", "application/json")
        .json(&json!({ "identifier": clean }))
        .send()
        .await
        .map_err(|e| classify_reqwest_error(&e).1)?;
    let status = resp.status().as_u16();
    let ok_http = resp.status().is_success();
    let body: Value = resp.json().await.unwrap_or_else(|_| json!({}));
    if !ok_http || body.get("ok").and_then(|v| v.as_bool()) != Some(true) {
        let (_k, msg) = classify_auth_http_error(status, body.get("message").and_then(|v| v.as_str()));
        return Err(msg);
    }
    Ok(json!({
        "ok": true,
        "message": body
            .get("message")
            .and_then(|v| v.as_str())
            .filter(|s| !s.trim().is_empty())
            .unwrap_or("Se a conta existir e estiver ativa, enviamos as instruções para seu e-mail."),
    }))
}

pub async fn start_device_auth(
    client: &reqwest::Client,
    vault_dir: &Path,
    db: &AppDb,
) -> Result<Value, String> {
    let base_url = schicksal_base_url();
    let (verifier, challenge) = generate_pkce_pair();
    let device_name = format!("Project Nox Desktop ({})", std::env::consts::OS);
    let payload = json!({
        "code_challenge": challenge,
        "code_challenge_method": "S256",
        "device_name": device_name,
        "client_kind": "nox_app",
        "scopes": ["catalog:read", "profile:read", "progress:sync", "library:sync", "adult:check", "xp:claim"],
    });
    let resp = client
        .post(format!("{base_url}/api/mihon/v1/auth/device"))
        .header("Accept", "application/json")
        .json(&payload)
        .send()
        .await
        .map_err(|e| classify_reqwest_error(&e).1)?;
    let status = resp.status().as_u16();
    let is_ok = resp.status().is_success();
    let body: Value = resp.json().await.unwrap_or_else(|_| json!({}));
    if !is_ok {
        return Err(classify_auth_http_error(status, body.get("error").and_then(|v| v.as_str())).1);
    }
    let device_code = body.get("device_code").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
    let user_code = body.get("user_code").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
    if device_code.is_empty() || user_code.is_empty() {
        return Err(
            body.get("error")
                .and_then(|v| v.as_str())
                .unwrap_or("Resposta inválida do servidor.")
                .to_string(),
        );
    }
    let raw_verification_url = body
        .get("verification_uri_complete")
        .and_then(|v| v.as_str())
        .filter(|s| !s.trim().is_empty())
        .or_else(|| body.get("verification_uri").and_then(|v| v.as_str()))
        .unwrap_or(OFFICIAL_SCHICKSAL_SITE_URL);
    let verification_url = validate_verification_url(raw_verification_url, &base_url);
    let interval_sec = body.get("interval").and_then(|v| v.as_u64()).unwrap_or(3).clamp(2, 10);
    let expires_in = body.get("expires_in").and_then(|v| v.as_i64()).unwrap_or(600).clamp(60, 900);
    let pending = SchicksalDevicePending {
        device_code,
        user_code: user_code.clone(),
        code_verifier: verifier,
        verification_url: verification_url.clone(),
        interval_sec,
        expires_at_epoch_ms: now_epoch_ms() + expires_in * 1000,
    };
    save_device_pending(vault_dir, db, Some(&pending))?;
    Ok(json!({
        "ok": true,
        "state": "awaiting_auth",
        "userCode": user_code,
        "verificationUrl": verification_url,
        "intervalSec": interval_sec,
        "expiresAtEpochMs": pending.expires_at_epoch_ms,
    }))
}

pub fn cancel_device_auth(vault_dir: &Path, db: &AppDb) {
    let _ = save_device_pending(vault_dir, db, None);
}

pub async fn poll_device_auth(
    client: &reqwest::Client,
    vault_dir: &Path,
    db: &AppDb,
) -> Result<Value, String> {
    let Some(mut pending) = load_device_pending(vault_dir, db) else {
        return Ok(json!({ "status": "idle" }));
    };
    if now_epoch_ms() >= pending.expires_at_epoch_ms {
        let _ = save_device_pending(vault_dir, db, None);
        return Ok(json!({ "status": "expired", "message": "Código expirado. Gere um novo." }));
    }
    let base_url = schicksal_base_url();
    let payload = json!({
        "grant_type": "urn:ietf:params:oauth:grant-type:device_code",
        "device_code": pending.device_code,
        "code_verifier": pending.code_verifier,
    });
    let resp = client
        .post(format!("{base_url}/api/mihon/v1/auth/token"))
        .header("Accept", "application/json")
        .json(&payload)
        .send()
        .await
        .map_err(|e| classify_reqwest_error(&e).1)?;
    let body: Value = resp.json().await.unwrap_or_else(|_| json!({}));
    let access = body.get("access_token").and_then(|v| v.as_str()).unwrap_or("").trim().to_string();
    if body.get("ok").and_then(|v| v.as_bool()) == Some(true) && !access.is_empty() {
        let sec = SchicksalSessionSecret {
            access_token: access,
            refresh_token: body.get("refresh_token").and_then(|v| v.as_str()).unwrap_or("").to_string(),
            expires_at_epoch_ms: parse_expires_ms(
                body.get("expires_at").and_then(|v| v.as_str()),
                body.get("expires_in").and_then(|v| v.as_i64()),
            ),
            scopes: body
                .get("scopes")
                .and_then(|v| v.as_array())
                .map(|arr| arr.iter().filter_map(|x| x.as_str().map(str::to_string)).collect())
                .unwrap_or_default(),
        };
        // Verify /api/mihon/v1/me in memory BEFORE persisting token or replacing profile metadata.
        let meta = match fetch_me_with_token(
            client,
            &base_url,
            &sec.access_token,
            &[&sec.access_token, &sec.refresh_token],
        )
        .await
        {
            Ok(m) => m,
            Err(e) => {
                if e.kind == "expired" {
                    let _ = save_device_pending(vault_dir, db, None);
                }
                return Err(e.message);
            }
        };
        save_session_secret(vault_dir, db, &sec)?;
        save_profile_meta(db, &meta)?;
        let _ = save_device_pending(vault_dir, db, None);
        return Ok(json!({ "status": "authorized", "state": "connected", "connected": true, "profile": meta }));
    }
    match body.get("error").and_then(|v| v.as_str()).unwrap_or("") {
        "authorization_pending" => Ok(json!({
            "status": "pending",
            "userCode": pending.user_code,
            "intervalSec": pending.interval_sec,
        })),
        "slow_down" => {
            pending.interval_sec = (pending.interval_sec + 5).min(30);
            let _ = save_device_pending(vault_dir, db, Some(&pending));
            Ok(json!({
                "status": "pending",
                "userCode": pending.user_code,
                "intervalSec": pending.interval_sec,
            }))
        }
        "access_denied" => {
            let _ = save_device_pending(vault_dir, db, None);
            Ok(json!({ "status": "denied", "message": "Autorização recusada no site." }))
        }
        "expired_token" => {
            let _ = save_device_pending(vault_dir, db, None);
            Ok(json!({ "status": "expired", "message": "Código expirado. Gere um novo." }))
        }
        other => {
            let _ = save_device_pending(vault_dir, db, None);
            let msg = body.get("message").and_then(|v| v.as_str()).unwrap_or(other);
            Ok(json!({
                "status": "error",
                "message": if msg.is_empty() { "Falha ao concluir autorização." } else { msg }
            }))
        }
    }
}

pub async fn revoke_and_logout(client: &reqwest::Client, vault_dir: &Path, db: &AppDb) {
    if let Some(sec) = load_session_secret(vault_dir, db) {
        let base_url = schicksal_base_url();
        let _ = client
            .post(format!("{base_url}/api/mihon/v1/auth/revoke"))
            .header("Accept", "application/json")
            .bearer_auth(&sec.access_token)
            .json(&json!({ "refresh_token": sec.refresh_token }))
            .send()
            .await;
    }
    clear_local_auth(vault_dir, db);
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::Arc;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;

    async fn spawn_mock_schicksal() -> (String, Arc<AtomicUsize>, Arc<AtomicUsize>, tokio::task::JoinHandle<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let base = format!("http://127.0.0.1:{}", addr.port());
        let refresh_calls = Arc::new(AtomicUsize::new(0));
        let revoke_had_refresh = Arc::new(AtomicUsize::new(0));
        let rc = refresh_calls.clone();
        let rv = revoke_had_refresh.clone();
        let handle = tokio::spawn(async move {
            let mut poll_count = 0usize;
            let mut token_version = 1usize;
            loop {
                let Ok((mut sock, _)) = listener.accept().await else { break };
                let mut buf = vec![0u8; 8192];
                let Ok(n) = sock.read(&mut buf).await else { continue };
                if n == 0 {
                    continue;
                }
                let req = String::from_utf8_lossy(&buf[..n]).to_string();
                let first_line = req.lines().next().unwrap_or("");
                let (status, body) = if first_line.starts_with("POST /api/mihon/v1/auth/login") {
                    if req.contains("\"totp_code\":\"123456\"") || !req.contains("twofa@example.com") {
                        (200, json!({ "ok": true, "access_token": "tok_login_secret_v1", "refresh_token": "ref_secret_v1", "expires_in": 3600 }).to_string())
                    } else if req.contains("\"totp_code\"") {
                        (401, json!({ "ok": false, "message": "Código 2FA inválido." }).to_string())
                    } else {
                        (200, json!({ "ok": false, "requires_2fa": true, "message": "2FA required" }).to_string())
                    }
                } else if first_line.starts_with("POST /api/mihon/v1/auth/recover") {
                    (200, json!({ "ok": true, "message": "Instruções enviadas." }).to_string())
                } else if first_line.starts_with("POST /api/mihon/v1/auth/device") {
                    (200, json!({ "device_code": "dc_secret_123", "user_code": "NOX-777", "verification_uri_complete": "https://projectschicksal.org/device?code=NOX-777", "interval": 2, "expires_in": 300 }).to_string())
                } else if first_line.starts_with("POST /api/mihon/v1/auth/token") {
                    poll_count += 1;
                    match poll_count {
                        1 => (400, json!({ "ok": false, "error": "authorization_pending" }).to_string()),
                        2 => (400, json!({ "ok": false, "error": "slow_down" }).to_string()),
                        _ => (200, json!({ "ok": true, "access_token": "tok_dev_v1", "refresh_token": "ref_dev_v1", "expires_in": 3600 }).to_string()),
                    }
                } else if first_line.starts_with("POST /api/mihon/v1/auth/refresh") {
                    rc.fetch_add(1, Ordering::SeqCst);
                    tokio::time::sleep(std::time::Duration::from_millis(60)).await;
                    if req.contains("ref_expired") {
                        (401, json!({ "ok": false, "error": "invalid_refresh" }).to_string())
                    } else if req.contains("ref_glitch_200") {
                        (200, "<html>captive portal</html>".to_string())
                    } else if req.contains("ref_malformed_200") {
                        (200, json!({ "ok": false, "error": "temporary_backend_issue" }).to_string())
                    } else {
                        token_version += 1;
                        (200, json!({ "ok": true, "access_token": format!("tok_v{token_version}"), "refresh_token": format!("ref_v{token_version}"), "expires_in": 3600 }).to_string())
                    }
                } else if first_line.starts_with("GET /api/mihon/v1/me") {
                    if req.contains("Bearer tok_stale") || req.contains("Bearer tok_revoked") || req.contains("Bearer tok_me_fail") {
                        (401, json!({ "ok": false, "error": "unauthorized" }).to_string())
                    } else if req.contains("Bearer tok_me_500") {
                        (503, json!({ "ok": false, "error": "unavailable" }).to_string())
                    } else if req.contains("Bearer ") {
                        (200, json!({
                            "ok": true,
                            "user": { "id": "u-42", "username": "nox_tester", "display_name": "Nox Tester", "avatar_url": "https://projectschicksal.org/a.png" },
                            "progression": { "level": 7, "xp": 900, "season_xp": 900, "progress_percent": 65, "current_title": "Leitor" },
                            "ranking": { "position": 12 },
                            "achievements": { "unlocked_count": 10, "total_active": 50 },
                            "preferences": { "age_status": "ADULT" },
                            "capabilities": { "age_status": "ADULT", "xp_eligible": true, "xp_reason": "" }
                        }).to_string())
                    } else {
                        (401, json!({ "ok": false, "error": "missing_bearer" }).to_string())
                    }
                } else if first_line.starts_with("POST /api/mihon/v1/auth/revoke") {
                    if req.contains("refresh_token") {
                        rv.fetch_add(1, Ordering::SeqCst);
                    }
                    (200, json!({ "ok": true }).to_string())
                } else {
                    (404, "{}".to_string())
                };
                let resp = format!(
                    "HTTP/1.1 {status} OK\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                    body.len()
                );
                let _ = sock.write_all(resp.as_bytes()).await;
            }
        });
        (base, refresh_calls, revoke_had_refresh, handle)
    }

    #[tokio::test]
    async fn schicksal_auth_vault_migration_2fa_singleflight_device_and_backup() {
        let (base, refresh_calls, revoke_had_refresh, _srv) = spawn_mock_schicksal().await;
        std::env::set_var("NOX_SCHICKSAL_TEST_BASE_URL", &base);
        let dir = std::env::temp_dir().join(format!("nox_r30_schicksal_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let vault_dir = dir.join("vault");
        std::fs::create_dir_all(&vault_dir).unwrap();
        let db = AppDb::open(&dir.join("test.db")).unwrap();
        let client = reqwest::Client::new();

        assert!(is_schicksal_source_id(OFFICIAL_SCHICKSAL_SOURCE_ID));
        assert!(AppDb::is_secret_setting_key(LEGACY_SETTING_SESSION_SECRET));
        assert!(AppDb::is_secret_setting_key(LEGACY_SETTING_DEVICE_PENDING));
        assert_eq!(clean_totp_code("123 456"), "123456");
        assert_eq!(clean_totp_code("123-456"), "123456");

        // Unauthenticated fails honestly with disconnected kind
        let err0 = verify_session_live(&client, &vault_dir, &db).await.unwrap_err();
        assert_eq!(err0.kind, "disconnected");

        // Legacy plaintext SQLite migration moves secret to encrypted vault and deletes SQLite row
        let legacy_raw = json!({
            "accessToken": "tok_legacy_mig_001",
            "refreshToken": "ref_legacy_mig_001",
            "expiresAtEpochMs": 0,
            "scopes": ["xp:claim"]
        })
        .to_string();
        db.set_setting(LEGACY_SETTING_SESSION_SECRET, &legacy_raw).unwrap();
        let loaded = load_session_secret(&vault_dir, &db).unwrap();
        assert_eq!(loaded.access_token, "tok_legacy_mig_001");
        assert!(db.get_setting(LEGACY_SETTING_SESSION_SECRET).unwrap().is_none());

        // 2FA challenge -> invalid code -> sanitized valid code succeeds
        let r2 = login_with_credentials(&client, &vault_dir, &db, "twofa@example.com", "pw", None).await.unwrap();
        assert_eq!(r2["requires2fa"], true);
        assert!(login_with_credentials(&client, &vault_dir, &db, "twofa@example.com", "pw", Some("000000")).await.is_err());
        let ok = login_with_credentials(&client, &vault_dir, &db, "twofa@example.com", "pw", Some("123 456")).await.unwrap();
        assert_eq!(ok["connected"], true);
        assert_eq!(ok["profile"]["username"], "nox_tester");

        // Confirm zero plaintext token in SQLite app_settings
        let all_settings = db.get_all_settings().unwrap();
        for (_k, v) in &all_settings {
            assert!(!v.contains("tok_login_secret_v1"));
            assert!(!v.contains("ref_secret_v1"));
        }

        // Password recovery endpoint works
        let rec = request_password_recovery(&client, "twofa@example.com").await.unwrap();
        assert_eq!(rec["ok"], true);

        // Concurrent single-flight refresh fires /auth/refresh EXACTLY once
        save_session_secret(
            &vault_dir,
            &db,
            &SchicksalSessionSecret {
                access_token: "tok_stale".into(),
                refresh_token: "ref_valid".into(),
                expires_at_epoch_ms: 0,
                scopes: vec![],
            },
        )
        .unwrap();
        let c1 = client.clone();
        let c2 = client.clone();
        let v1 = vault_dir.clone();
        let v2 = vault_dir.clone();
        let db1 = AppDb::open(&dir.join("test.db")).unwrap();
        let db2 = AppDb::open(&dir.join("test.db")).unwrap();
        let (res1, res2) = tokio::join!(
            verify_session_live(&c1, &v1, &db1),
            verify_session_live(&c2, &v2, &db2),
        );
        assert!(res1.is_ok());
        assert!(res2.is_ok());
        assert_eq!(refresh_calls.load(Ordering::SeqCst), 1);

        // Bridge token rotation syncs back ONLY when CAS matches expected_access_token
        let cur_tok = load_session_secret(&vault_dir, &db).unwrap().access_token;
        let stale_rejected = persist_rotated_from_bridge(&vault_dir, &db, "tok_old_stale", "tok_evil_overwrite", "ref_evil", 999999999).await.unwrap();
        assert!(!stale_rejected);
        assert_eq!(load_session_secret(&vault_dir, &db).unwrap().access_token, cur_tok);
        let rotated = persist_rotated_from_bridge(&vault_dir, &db, &cur_tok, "tok_bridge_rot", "ref_bridge_rot", 999999999).await.unwrap();
        assert!(rotated);
        assert_eq!(load_session_secret(&vault_dir, &db).unwrap().access_token, "tok_bridge_rot");

        // validate_verification_url rejects phishing/foreign origins and falls back safely
        assert_eq!(
            validate_verification_url("https://evil.example/phish", "https://projectschicksal.org"),
            "https://projectschicksal.org/device"
        );
        assert_eq!(
            validate_verification_url("http://projectschicksal.org/device?code=ABC", "https://projectschicksal.org"),
            "https://projectschicksal.org/device"
        );
        assert_eq!(
            validate_verification_url("https://projectschicksal.org/device?code=ABC", "https://projectschicksal.org"),
            "https://projectschicksal.org/device?code=ABC"
        );

        // Malformed HTTP 200 on refresh preserves vault instead of clearing local auth
        save_session_secret(
            &vault_dir,
            &db,
            &SchicksalSessionSecret {
                access_token: "tok_stale".into(),
                refresh_token: "ref_malformed_200".into(),
                expires_at_epoch_ms: 0,
                scopes: vec![],
            },
        )
        .unwrap();
        let glitch_err = verify_session_live(&client, &vault_dir, &db).await.unwrap_err();
        assert_eq!(glitch_err.kind, "server_unavailable");
        assert!(load_session_secret(&vault_dir, &db).is_some());

        // Revoked refresh token clears vault + profile_meta & returns expired
        save_session_secret(
            &vault_dir,
            &db,
            &SchicksalSessionSecret {
                access_token: "tok_revoked".into(),
                refresh_token: "ref_expired".into(),
                expires_at_epoch_ms: 0,
                scopes: vec![],
            },
        )
        .unwrap();
        let exp_err = verify_session_live(&client, &vault_dir, &db).await.unwrap_err();
        assert_eq!(exp_err.kind, "expired");
        assert!(load_session_secret(&vault_dir, &db).is_none());
        assert!(load_profile_meta(&db).is_none());

        // /me validation failure during login must NOT persist secret in vault
        assert!(fetch_me_with_token(&client, &base, "tok_me_500", &[]).await.is_err());
        assert!(load_session_secret(&vault_dir, &db).is_none());

        // Device Auth PKCE S256 flow: pending -> slow_down (+5s backoff) -> authorized
        let d0 = start_device_auth(&client, &vault_dir, &db).await.unwrap();
        assert_eq!(d0["userCode"], "NOX-777");
        let base_iv = d0["intervalSec"].as_u64().unwrap();
        let p1 = poll_device_auth(&client, &vault_dir, &db).await.unwrap();
        assert_eq!(p1["status"], "pending");
        let p_slow = poll_device_auth(&client, &vault_dir, &db).await.unwrap();
        assert_eq!(p_slow["status"], "pending");
        assert_eq!(p_slow["intervalSec"].as_u64().unwrap(), base_iv + 5);
        let p2 = poll_device_auth(&client, &vault_dir, &db).await.unwrap();
        assert_eq!(p2["status"], "authorized");
        assert_eq!(p2["profile"]["userId"], "u-42");

        // Cancel clears pending device code cleanly
        let _ = start_device_auth(&client, &vault_dir, &db).await.unwrap();
        assert!(load_device_pending(&vault_dir, &db).is_some());
        cancel_device_auth(&vault_dir, &db);
        assert!(load_device_pending(&vault_dir, &db).is_none());

        // Backup payload MUST exclude Schicksal tokens AND profile metadata!
        let bak = db.export_backup_payload().unwrap();
        let settings_obj = bak["settings"].as_object().unwrap();
        assert!(!settings_obj.contains_key(LEGACY_SETTING_SESSION_SECRET));
        assert!(!settings_obj.contains_key(LEGACY_SETTING_DEVICE_PENDING));
        assert!(!settings_obj.contains_key(SETTING_PROFILE_META));

        // Logout sends refresh_token and clears local auth
        revoke_and_logout(&client, &vault_dir, &db).await;
        assert_eq!(revoke_had_refresh.load(Ordering::SeqCst), 1);
        assert!(load_session_secret(&vault_dir, &db).is_none());
        let _ = std::fs::remove_dir_all(&dir);
    }
}
