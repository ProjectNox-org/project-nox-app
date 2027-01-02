use flate2::read::GzDecoder;
use prost::Message;
use serde::{Deserialize, Serialize};
use std::io::Read;
use std::path::Path;
use std::sync::OnceLock;
use std::time::Duration;
use tokio::sync::Semaphore;
use url::Url;

pub const MAX_CATALOG_BYTES: usize = 25 * 1024 * 1024;
const MAX_APK_BYTES: u64 = 100 * 1024 * 1024;
const APK_RETRY_BACKOFFS: [Duration; 2] = [Duration::from_millis(500), Duration::from_millis(1500)];
const SNIPPET_MAX_CHARS: usize = 120;
const GIT_LFS_POINTER_PREFIX: &[u8] = b"version https://git-lfs.github.com/spec/v1";
static SHARED_HTTP: OnceLock<reqwest::Client> = OnceLock::new();
static ICON_SEM: OnceLock<Semaphore> = OnceLock::new();

fn icon_semaphore() -> &'static Semaphore {
    ICON_SEM.get_or_init(|| Semaphore::new(8))
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RepoSource {
    pub id: String,
    pub name: String,
    pub lang: String,
    pub base_url: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub supports_latest: Option<bool>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RepoExtension {
    pub name: String,
    pub pkg_name: String,
    pub apk_url: String,
    #[serde(default)]
    pub icon_url: String,
    pub version_name: String,
    pub version_code: i64,
    pub lang: String,
    pub is_nsfw: bool,
    #[serde(default)]
    pub is_private: bool,
    #[serde(default)]
    pub repo_url: String,
    #[serde(default)]
    pub repo_name: String,
    #[serde(default = "default_media_type")]
    pub media_type: String,
    pub sources: Vec<RepoSource>,
}

fn default_media_type() -> String {
    "manga".to_string()
}

pub fn canonicalize_lang(raw: &str) -> String {
    let stripped: String = raw
        .chars()
        .filter(|&c| c != '\u{200e}' && c != '\u{200f}')
        .collect();
    let clean = stripped.trim().replace('_', "-");
    if clean.is_empty() {
        return "all".to_string();
    }
    match clean.to_lowercase().as_str() {
        "português" | "portugues" | "portuguese" | "pt-br" | "pt-brasil" | "ptbr" => "pt-BR".to_string(),
        "pt-pt" => "pt-PT".to_string(),
        "pt" => "pt".to_string(),
        "english" | "en-us" | "en-gb" | "en" => "en".to_string(),
        "español" | "espanol" | "spanish" | "es-es" => "es".to_string(),
        "es-419" | "es-la" => "es-419".to_string(),
        "français" | "francais" | "french" | "fr" => "fr".to_string(),
        "русский" | "russian" => "ru".to_string(),
        "bahasa indonesia" | "indonesian" | "in" => "id".to_string(),
        "日本語" | "japanese" => "ja".to_string(),
        "조선말, 한국어" | "한국어" | "korean" => "ko".to_string(),
        "中文, 汉语, 漢語" | "中文" | "chinese" => "zh".to_string(),
        "zh-cn" | "zh-hans" | "zh-sg" => "zh-CN".to_string(),
        "zh-tw" | "zh-hant" | "zh-hk" => "zh-TW".to_string(),
        "tiếng việt" | "vietnamese" => "vi".to_string(),
        "türkçe" | "turkish" => "tr".to_string(),
        "polski" | "polish" => "pl".to_string(),
        "українська" | "ukrainian" => "uk".to_string(),
        "ไทย" | "thai" => "th".to_string(),
        "বাংলা" | "bengali" => "bn".to_string(),
        "العربية" | "arabic" => "ar".to_string(),
        "multi" | "all" | "other" => "all".to_string(),
        other => other.to_string(),
    }
}

/// Pure-Rust RFC 1321 MD5 digest for deterministic non-cryptographic novel source ID parity
/// with Android `NovelSourceWrapper.generateId`. Never used for security or signing.
fn md5_digest(input: &[u8]) -> [u8; 16] {
    const S: [u32; 64] = [
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    ];
    const K: [u32; 64] = [
        0xd76aa478, 0xe8c7b756, 0x242070db, 0xc1bdceee, 0xf57c0faf, 0x4787c62a, 0xa8304613, 0xfd469501,
        0x698098d8, 0x8b44f7af, 0xffff5bb1, 0x895cd7be, 0x6b901122, 0xfd987193, 0xa679438e, 0x49b40821,
        0xf61e2562, 0xc040b340, 0x265e5a51, 0xe9b6c7aa, 0xd62f105d, 0x02441453, 0xd8a1e681, 0xe7d3fbc8,
        0x21e1cde6, 0xc33707d6, 0xf4d50d87, 0x455a14ed, 0xa9e3e905, 0xfcefa3f8, 0x676f02d9, 0x8d2a4c8a,
        0xfffa3942, 0x8771f681, 0x6d9d6122, 0xfde5380c, 0xa4beea44, 0x4bdecfa9, 0xf6bb4b60, 0xbebfbc70,
        0x289b7ec6, 0xeaa127fa, 0xd4ef3085, 0x04881d05, 0xd9d4d039, 0xe6db99e5, 0x1fa27cf8, 0xc4ac5665,
        0xf4292244, 0x432aff97, 0xab9423a7, 0xfc93a039, 0x655b59c3, 0x8f0ccc92, 0xffeff47d, 0x85845dd1,
        0x6fa87e4f, 0xfe2ce6e0, 0xa3014314, 0x4e0811a1, 0xf7537e82, 0xbd3af235, 0x2ad7d2bb, 0xeb86d391,
    ];

    let mut msg = input.to_vec();
    let bit_len = (input.len() as u64).wrapping_mul(8);
    msg.push(0x80);
    while (msg.len() % 64) != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bit_len.to_le_bytes());

    let mut a0: u32 = 0x67452301;
    let mut b0: u32 = 0xefcdab89;
    let mut c0: u32 = 0x98badcfe;
    let mut d0: u32 = 0x10325476;

    for chunk in msg.chunks_exact(64) {
        let mut m = [0u32; 16];
        for i in 0..16 {
            m[i] = u32::from_le_bytes([
                chunk[i * 4],
                chunk[i * 4 + 1],
                chunk[i * 4 + 2],
                chunk[i * 4 + 3],
            ]);
        }
        let (mut a, mut b, mut c, mut d) = (a0, b0, c0, d0);
        for i in 0..64 {
            let (f, g) = match i {
                0..=15 => ((b & c) | ((!b) & d), i),
                16..=31 => ((d & b) | ((!d) & c), (5 * i + 1) % 16),
                32..=47 => (b ^ c ^ d, (3 * i + 5) % 16),
                _ => (c ^ (b | (!d)), (7 * i) % 16),
            };
            let f = f.wrapping_add(a).wrapping_add(K[i]).wrapping_add(m[g]);
            a = d;
            d = c;
            c = b;
            b = b.wrapping_add(f.rotate_left(S[i]));
        }
        a0 = a0.wrapping_add(a);
        b0 = b0.wrapping_add(b);
        c0 = c0.wrapping_add(c);
        d0 = d0.wrapping_add(d);
    }

    let mut out = [0u8; 16];
    out[0..4].copy_from_slice(&a0.to_le_bytes());
    out[4..8].copy_from_slice(&b0.to_le_bytes());
    out[8..12].copy_from_slice(&c0.to_le_bytes());
    out[12..16].copy_from_slice(&d0.to_le_bytes());
    out
}

/// Deterministic 64-bit positive source ID matching Android `NovelSourceWrapper.generateId`:
/// MD5 of verbatim `"novel:{plugin_id}:{raw_lang}"` (first 8 bytes big-endian & `i64::MAX`).
pub fn compute_novel_source_id(plugin_id: &str, raw_lang: &str) -> i64 {
    let key = format!("novel:{plugin_id}:{raw_lang}");
    let digest = md5_digest(key.as_bytes());
    let mut acc: u64 = 0;
    for b in &digest[..8] {
        acc = (acc << 8) | (*b as u64);
    }
    (acc & 0x7fff_ffff_ffff_ffff) as i64
}

fn is_safe_http_url(url: &str) -> bool {
    let u = url.trim();
    let lower = u.to_ascii_lowercase();
    lower.starts_with("https://") || lower.starts_with("http://")
}

fn is_novel_semver(version: &str) -> bool {
    let v = version.trim();
    if v.is_empty() {
        return false;
    }
    let body = v.strip_prefix('v').unwrap_or(v);
    let core = body
        .split_once(['+', '-'])
        .map(|(c, rest)| {
            if rest.is_empty()
                || !rest
                    .chars()
                    .all(|ch| ch.is_ascii_alphanumeric() || ch == '.' || ch == '-')
            {
                return None;
            }
            Some(c)
        })
        .unwrap_or(Some(body));
    let Some(core) = core else { return false };
    let parts: Vec<&str> = core.split('.').collect();
    if parts.len() != 2 && parts.len() != 3 {
        return false;
    }
    parts
        .iter()
        .all(|p| !p.is_empty() && p.chars().all(|ch| ch.is_ascii_digit()))
}

fn is_novel_repo_url(url: &str) -> bool {
    let u = url.to_ascii_lowercase();
    u.contains("novel-extensoes")
        || u.contains("novel-fonte-extensoes")
        || u.contains("lnreader")
        || u.contains("plugins.min.json")
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RepoCatalog {
    pub repo_url: String,
    pub name: String,
    pub format: String,
    pub signing_key: String,
    #[serde(default = "default_media_type")]
    pub media_type: String,
    pub extension_count: usize,
    pub extensions: Vec<RepoExtension>,
}

// Protobuf definitions matching data/src/main/java/mihon/data/extension/model/NetworkExtensionStore.kt (v0.4.0)
#[derive(Clone, PartialEq, Message)]
struct PbStore {
    #[prost(string, tag = "1")]
    name: String,
    #[prost(string, tag = "2")]
    badge_label: String,
    #[prost(string, tag = "3")]
    signing_key: String,
    #[prost(message, optional, tag = "4")]
    contact: Option<PbContact>,
    #[prost(message, optional, tag = "101")]
    extension_list: Option<PbExtensionList>,
    #[prost(string, optional, tag = "102")]
    extension_list_url: Option<String>,
}

#[derive(Clone, PartialEq, Message)]
struct PbContact {
    #[prost(string, tag = "1")]
    website: String,
    #[prost(string, optional, tag = "2")]
    discord: Option<String>,
}

#[derive(Clone, PartialEq, Message)]
struct PbExtensionList {
    #[prost(message, repeated, tag = "1")]
    extensions: Vec<PbExtension>,
}

#[derive(Clone, PartialEq, Message)]
struct PbExtension {
    #[prost(string, tag = "1")]
    name: String,
    #[prost(string, tag = "2")]
    package_name: String,
    #[prost(message, optional, tag = "3")]
    resources: Option<PbResources>,
    #[prost(string, tag = "4")]
    extension_lib: String,
    #[prost(int64, tag = "5")]
    version_code: i64,
    #[prost(string, tag = "6")]
    version_name: String,
    #[prost(int32, tag = "7")]
    content_warning: i32,
    #[prost(message, repeated, tag = "8")]
    sources: Vec<PbSource>,
    #[prost(message, repeated, tag = "9")]
    anime_sources: Vec<PbSource>,
    #[prost(bool, tag = "99")]
    is_torrent: bool,
}

#[derive(Clone, PartialEq, Message)]
struct PbResources {
    #[prost(string, tag = "1")]
    apk_url: String,
    #[prost(string, tag = "2")]
    icon_url: String,
}

#[derive(Clone, PartialEq, Message)]
struct PbSource {
    #[prost(int64, tag = "1")]
    id: i64,
    #[prost(string, tag = "2")]
    name: String,
    #[prost(string, tag = "3")]
    language: String,
    #[prost(string, tag = "4")]
    home_url: String,
    #[prost(string, repeated, tag = "5")]
    mirror_urls: Vec<String>,
    #[prost(string, optional, tag = "7")]
    message: Option<String>,
}

// Protobuf definitions matching Aniyomi index.pb (data/src/main/java/mihon/data/extension/model/NetworkAniyomiExtensionStore.kt)
// NOTE: Field 8 is `bool is_torrent` (Varint!) and field 9 is `repeated sources` (LengthDelimited)!
#[derive(Clone, PartialEq, Message)]
struct AniyomiPbStore {
    #[prost(string, tag = "1")]
    name: String,
    #[prost(string, tag = "2")]
    badge_label: String,
    #[prost(string, tag = "3")]
    signing_key: String,
    #[prost(message, optional, tag = "4")]
    contact: Option<PbContact>,
    #[prost(message, optional, tag = "101")]
    extension_list: Option<AniyomiPbExtensionList>,
    #[prost(string, optional, tag = "102")]
    extension_list_url: Option<String>,
}

#[derive(Clone, PartialEq, Message)]
struct AniyomiPbExtensionList {
    #[prost(message, repeated, tag = "1")]
    extensions: Vec<AniyomiPbExtension>,
}

#[derive(Clone, PartialEq, Message)]
struct AniyomiPbExtension {
    #[prost(string, tag = "1")]
    name: String,
    #[prost(string, tag = "2")]
    package_name: String,
    #[prost(message, optional, tag = "3")]
    resources: Option<PbResources>,
    #[prost(string, tag = "4")]
    extension_lib: String,
    #[prost(int64, tag = "5")]
    version_code: i64,
    #[prost(string, tag = "6")]
    version_name: String,
    #[prost(int32, tag = "7")]
    content_warning: i32,
    #[prost(bool, tag = "8")]
    is_torrent: bool,
    #[prost(message, repeated, tag = "9")]
    sources: Vec<AniyomiPbSource>,
}

#[derive(Clone, PartialEq, Message)]
struct AniyomiPbSource {
    #[prost(int64, tag = "1")]
    id: i64,
    #[prost(string, tag = "2")]
    name: String,
    #[prost(string, tag = "3")]
    language: String,
    #[prost(string, tag = "4")]
    home_url: String,
    #[prost(string, repeated, tag = "5")]
    mirror_urls: Vec<String>,
    #[prost(string, optional, tag = "6")]
    message: Option<String>,
}

// Protobuf definitions matching projectnox.novels.catalog.v1 (NetworkNovelCatalog.kt)
#[derive(Clone, PartialEq, Message)]
struct NovelPbIndex {
    #[prost(string, tag = "1")]
    name: String,
    #[prost(string, tag = "2")]
    short_name: String,
    #[prost(string, tag = "3")]
    website: String,
    #[prost(string, tag = "4")]
    schema_version: String,
    #[prost(string, tag = "5")]
    source_commit: String,
    #[prost(int32, tag = "6")]
    plugin_count: i32,
    #[prost(message, repeated, tag = "10")]
    plugins: Vec<NovelPbPlugin>,
}

#[derive(Clone, PartialEq, Message)]
struct NovelPbPlugin {
    #[prost(string, tag = "1")]
    id: String,
    #[prost(string, tag = "2")]
    name: String,
    #[prost(string, tag = "3")]
    version: String,
    #[prost(string, tag = "4")]
    lang: String,
    #[prost(string, tag = "5")]
    site: String,
    #[prost(string, tag = "6")]
    script_url: String,
    #[prost(string, tag = "7")]
    icon_url: String,
    #[prost(string, optional, tag = "8")]
    custom_js_url: Option<String>,
    #[prost(string, optional, tag = "9")]
    custom_css_url: Option<String>,
}

#[derive(Debug, Deserialize)]
struct NovelPluginJson {
    #[serde(default)]
    id: String,
    #[serde(default)]
    name: String,
    #[serde(default)]
    site: String,
    #[serde(default)]
    lang: String,
    #[serde(default)]
    version: String,
    #[serde(default)]
    url: String,
    #[serde(rename = "iconUrl", default)]
    icon_url: String,
    #[serde(rename = "customJS", default)]
    #[allow(dead_code)]
    custom_js: Option<String>,
    #[serde(rename = "customCSS", default)]
    #[allow(dead_code)]
    custom_css: Option<String>,
    #[serde(default)]
    nsfw: i32,
}

#[derive(Debug, Deserialize)]
struct LegacyRepoJson {
    index_v2: Option<String>,
    meta: LegacyRepoMeta,
}

#[derive(Debug, Deserialize)]
struct LegacyRepoMeta {
    name: String,
    #[serde(default)]
    signing_key_fingerprint: String,
    #[serde(rename = "signingKeyFingerprint", default)]
    signing_key_fingerprint_camel: String,
}

#[derive(Debug, Deserialize)]
struct LegacyExtension {
    name: String,
    pkg: String,
    apk: String,
    lang: String,
    code: i64,
    version: String,
    #[serde(default)]
    nsfw: i32,
    #[serde(default)]
    sources: Vec<LegacySource>,
}

#[derive(Debug, Deserialize)]
struct LegacySource {
    name: String,
    lang: String,
    id: serde_json::Value,
    #[serde(rename = "baseUrl", default)]
    base_url: String,
}

pub fn validate_repo_url(raw: &str) -> Result<Url, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("URL inválida: campo vazio.".to_string());
    }
    if trimmed.chars().any(|c| c.is_control() || c.is_whitespace()) {
        return Err("URL inválida: contém caracteres de controle ou espaços não codificados (use %20).".to_string());
    }
    let parsed = Url::parse(trimmed).map_err(|e| format!("URL inválida: {e}"))?;
    match parsed.scheme() {
        "https" => {
            if parsed.host_str().is_none_or(|h| h.trim().is_empty()) {
                return Err("URL inválida: host ausente.".to_string());
            }
            if !parsed.username().is_empty() || parsed.password().is_some() {
                return Err("URL inválida: credenciais embutidas (user:pass@) não são permitidas.".to_string());
            }
            Ok(parsed)
        }
        other => Err(format!(
            "Esquema de URL não suportado ({other}): somente URLs HTTPS são permitidas."
        )),
    }
}

fn sanitize_url_for_error(url: &Url) -> String {
    let scheme = url.scheme();
    let host = url.host_str().unwrap_or("<sem-host>");
    let path = url.path();
    if let Some(port) = url.port() {
        format!("{scheme}://{host}:{port}{path}")
    } else {
        format!("{scheme}://{host}{path}")
    }
}

fn declared_content_length(headers: &reqwest::header::HeaderMap) -> Option<u64> {
    let encoding = headers
        .get(reqwest::header::CONTENT_ENCODING)
        .and_then(|v| v.to_str().ok())
        .map(|s| s.trim().to_ascii_lowercase());
    if matches!(encoding.as_deref(), Some(enc) if !enc.is_empty() && enc != "identity") {
        return None;
    }
    headers
        .get(reqwest::header::CONTENT_LENGTH)
        .and_then(|v| v.to_str().ok())
        .and_then(|s| s.trim().parse::<u64>().ok())
}

fn dedup_extensions(exts: Vec<RepoExtension>) -> Vec<RepoExtension> {
    let mut index_by_pkg: std::collections::HashMap<String, usize> =
        std::collections::HashMap::with_capacity(exts.len());
    let mut out: Vec<RepoExtension> = Vec::with_capacity(exts.len());
    for mut ext in exts {
        let trimmed_pkg = ext.pkg_name.trim().to_string();
        if trimmed_pkg.is_empty() {
            continue;
        }
        ext.pkg_name = trimmed_pkg;
        if let Some(&idx) = index_by_pkg.get(&ext.pkg_name) {
            let existing = &out[idx];
            let replace = ext.version_code > existing.version_code
                || (ext.version_code == existing.version_code
                    && ((existing.apk_url.trim().is_empty() && !ext.apk_url.trim().is_empty())
                        || (existing.apk_url.trim().is_empty() == ext.apk_url.trim().is_empty()
                            && ext.sources.len() > existing.sources.len())));
            if replace {
                out[idx] = ext;
            }
        } else {
            index_by_pkg.insert(ext.pkg_name.clone(), out.len());
            out.push(ext);
        }
    }
    out
}

fn validate_redirect_target(url: &Url) -> Result<(), String> {
    if url.as_str().chars().any(|c| c.is_control()) {
        return Err("Redirecionamento bloqueado: caracteres de controle não são permitidos.".to_string());
    }
    if !url.username().is_empty() || url.password().is_some() {
        return Err("Redirecionamento bloqueado: credenciais embutidas não são permitidas.".to_string());
    }
    let host = url.host_str().unwrap_or("").to_ascii_lowercase();
    let is_loopback = matches!(host.as_str(), "127.0.0.1" | "localhost" | "::1" | "[::1]");
    match url.scheme() {
        "https" if !host.is_empty() => Ok(()),
        "http" if is_loopback => Ok(()),
        other => Err(format!(
            "Redirecionamento bloqueado ({other}): somente HTTPS (ou loopback de teste) é permitido."
        )),
    }
}

fn repo_redirect_policy() -> reqwest::redirect::Policy {
    reqwest::redirect::Policy::custom(|attempt| {
        if attempt.previous().len() >= 10 {
            return attempt.error("Muitos redirecionamentos (máximo 10).");
        }
        match validate_redirect_target(attempt.url()) {
            Ok(()) => attempt.follow(),
            Err(msg) => attempt.error(msg),
        }
    })
}

pub fn shared_http_client() -> Result<reqwest::Client, String> {
    if let Some(c) = SHARED_HTTP.get() {
        return Ok(c.clone());
    }
    let client = reqwest::Client::builder()
        .dns_resolver(std::sync::Arc::new(crate::dns_resolver::NoxDnsResolver))
        .redirect(repo_redirect_policy())
        .timeout(Duration::from_secs(25))
        .connect_timeout(Duration::from_secs(12))
        .pool_max_idle_per_host(12)
        .user_agent("ProjectNoxDesktop/0.4.1")
        .build()
        .map_err(|e| format!("Falha ao criar cliente HTTP: {e}"))?;
    let _ = SHARED_HTTP.set(client.clone());
    Ok(client)
}

pub fn build_http_client(timeout_sec: u64) -> Result<reqwest::Client, String> {
    if timeout_sec == 25 || timeout_sec == 20 || timeout_sec == 12 || timeout_sec == 15 {
        return shared_http_client();
    }
    reqwest::Client::builder()
        .dns_resolver(std::sync::Arc::new(crate::dns_resolver::NoxDnsResolver))
        .redirect(repo_redirect_policy())
        .timeout(Duration::from_secs(timeout_sec))
        .connect_timeout(Duration::from_secs(timeout_sec.min(15)))
        .user_agent("ProjectNoxDesktop/0.4.1")
        .build()
        .map_err(|e| format!("Falha ao criar cliente HTTP: {e}"))
}

async fn get_with_retry(client: &reqwest::Client, url: &Url) -> Result<reqwest::Response, String> {
    let mut last_err = String::new();
    for attempt in 0..3 {
        match client.get(url.clone()).send().await {
            Ok(resp) => return Ok(resp),
            Err(e) => {
                last_err = crate::dns_resolver::format_reqwest_error(&e);
                if attempt < 2 {
                    let delay = if attempt == 0 { 250 } else { 700 };
                    tokio::time::sleep(Duration::from_millis(delay)).await;
                }
            }
        }
    }
    Err(format!("Falha ao acessar repositório: {last_err}"))
}

async fn read_bounded(mut resp: reqwest::Response, max_bytes: usize) -> Result<Vec<u8>, String> {
    if let Some(len) = declared_content_length(resp.headers()) {
        if len > max_bytes as u64 {
            return Err(format!("Resposta excede limite de {} MiB.", max_bytes / (1024 * 1024)));
        }
    }
    let mut out = Vec::new();
    while let Some(chunk) = resp
        .chunk()
        .await
        .map_err(|e| format!("Erro de leitura HTTP: {e}"))?
    {
        if out.len() + chunk.len() > max_bytes {
            return Err(format!("Resposta excede limite de {} MiB.", max_bytes / (1024 * 1024)));
        }
        out.extend_from_slice(&chunk);
    }
    Ok(out)
}

fn maybe_decompress_gzip(raw: &[u8]) -> Result<Vec<u8>, String> {
    if raw.len() >= 2 && raw[0] == 0x1f && raw[1] == 0x8b {
        let decoder = GzDecoder::new(raw);
        let mut limited = decoder.take((MAX_CATALOG_BYTES + 1) as u64);
        let mut out = Vec::new();
        limited
            .read_to_end(&mut out)
            .map_err(|e| format!("Falha ao descomprimir GZIP: {e}"))?;
        if out.len() > MAX_CATALOG_BYTES {
            return Err("Payload descomprimido excede limite de segurança (25 MiB).".into());
        }
        Ok(out)
    } else {
        Ok(raw.to_vec())
    }
}

fn strip_utf8_bom(bytes: &[u8]) -> &[u8] {
    bytes.strip_prefix(&[0xEF, 0xBB, 0xBF]).unwrap_or(bytes)
}

fn first_non_ws(bytes: &[u8]) -> Option<u8> {
    strip_utf8_bom(bytes)
        .iter()
        .copied()
        .find(|b| !b.is_ascii_whitespace())
}

fn parse_novel_version_code(ver: &str) -> i64 {
    let clean = ver.trim().trim_start_matches(['v', 'V']);
    let core = clean.split(['-', '+']).next().unwrap_or(clean);
    let mut parts = core.split('.');
    let major = parts.next().and_then(|s| s.parse::<i64>().ok()).unwrap_or(0).clamp(0, 999);
    let minor = parts.next().and_then(|s| s.parse::<i64>().ok()).unwrap_or(0).clamp(0, 999);
    let patch = parts.next().and_then(|s| s.parse::<i64>().ok()).unwrap_or(0).clamp(0, 999);
    major
        .saturating_mul(1_000_000)
        .saturating_add(minor.saturating_mul(1_000))
        .saturating_add(patch)
        .max(1)
}

fn pb_store_to_extensions(
    pb: PbStore,
    repo_url: &str,
    media_type: &str,
) -> (String, String, Vec<RepoExtension>, Option<String>) {
    let repo_name = if pb.name.trim().is_empty() {
        "Nox Repo v2".to_string()
    } else {
        pb.name.clone()
    };
    let exts = pb
        .extension_list
        .map(|l| {
            l.extensions
                .into_iter()
                .map(|e| {
                    let clean_name = e
                        .name
                        .split("Tachiyomi: ")
                        .last()
                        .unwrap_or(&e.name)
                        .split("Aniyomi: ")
                        .last()
                        .unwrap_or(&e.name)
                        .to_string();
                    let all_sources: Vec<PbSource> = if !e.sources.is_empty() {
                        e.sources
                    } else {
                        e.anime_sources
                    };
                    let langs: std::collections::HashSet<String> = all_sources
                        .iter()
                        .map(|s| canonicalize_lang(&s.language))
                        .collect();
                    let lang = if langs.len() == 1 {
                        langs.into_iter().next().unwrap()
                    } else {
                        "all".to_string()
                    };
                    let (apk_url, icon_url) = match e.resources {
                        Some(r) => (r.apk_url, r.icon_url),
                        None => (String::new(), String::new()),
                    };
                    let sources = all_sources
                        .into_iter()
                        .map(|s| RepoSource {
                            id: s.id.to_string(),
                            name: s.name,
                            lang: canonicalize_lang(&s.language),
                            base_url: s.home_url,
                            supports_latest: None,
                        })
                        .collect();
                    RepoExtension {
                        name: clean_name,
                        pkg_name: e.package_name,
                        apk_url,
                        icon_url,
                        version_name: e.version_name,
                        version_code: e.version_code,
                        lang,
                        is_nsfw: e.content_warning >= 2,
                        // content_warning == 3 is NSFW (ContentWarning.NSFW), NOT private!
                        is_private: repo_name.to_lowercase().contains("schicksal") || repo_name.to_lowercase().contains("privad"),
                        repo_url: repo_url.to_string(),
                        repo_name: repo_name.clone(),
                        media_type: media_type.to_string(),
                        sources,
                    }
                })
                .collect()
        })
        .unwrap_or_default();
    (pb.name, pb.signing_key, exts, pb.extension_list_url)
}

fn infer_repo_media(
    url: &str,
    name: &str,
    badge_label: &str,
    signing_key: &str,
    exts: &[RepoExtension],
    fallback: &str,
) -> String {
    let u = url.to_ascii_lowercase();
    let n = name.to_ascii_lowercase();
    let b = badge_label.to_ascii_lowercase();
    if u.contains("anime-extensoes")
        || u.contains("aniyomi")
        || signing_key.eq_ignore_ascii_case("ANIME_REPO")
        || b.contains("anime")
        || n.contains("anime")
        || (!exts.is_empty() && exts.iter().all(|e| e.pkg_name.to_ascii_lowercase().contains("animeextension")))
    {
        return "anime".into();
    }
    if u.contains("novel-extensoes")
        || u.contains("novel-fonte-extensoes")
        || u.contains("lnreader")
        || u.contains("plugins.min.json")
        || b.contains("novel")
        || n.contains("novel")
    {
        return "novel".into();
    }
    if fallback == "anime" || fallback == "novel" || fallback == "manga" {
        fallback.into()
    } else {
        "manga".into()
    }
}

fn aniyomi_pb_to_extensions(
    pb: AniyomiPbStore,
    repo_url: &str,
) -> (String, String, String, Vec<RepoExtension>, Option<String>) {
    let repo_name = if pb.name.trim().is_empty() {
        "Aniyomi Repo v2".to_string()
    } else {
        pb.name.clone()
    };
    let exts = pb
        .extension_list
        .map(|l| {
            l.extensions
                .into_iter()
                .map(|e| {
                    let clean_name = e
                        .name
                        .split("Aniyomi: ")
                        .last()
                        .unwrap_or(&e.name)
                        .split("Tachiyomi: ")
                        .last()
                        .unwrap_or(&e.name)
                        .to_string();
                    let langs: std::collections::HashSet<String> = e
                        .sources
                        .iter()
                        .map(|s| canonicalize_lang(&s.language))
                        .collect();
                    let lang = if langs.len() == 1 {
                        langs.into_iter().next().unwrap()
                    } else {
                        "all".to_string()
                    };
                    let (apk_url, icon_url) = match e.resources {
                        Some(r) => (r.apk_url, r.icon_url),
                        None => (String::new(), String::new()),
                    };
                    let sources = e
                        .sources
                        .into_iter()
                        .map(|s| RepoSource {
                            id: s.id.to_string(),
                            name: s.name,
                            lang: canonicalize_lang(&s.language),
                            base_url: s.home_url,
                            supports_latest: None,
                        })
                        .collect();
                    RepoExtension {
                        name: clean_name,
                        pkg_name: e.package_name,
                        apk_url,
                        icon_url,
                        version_name: e.version_name,
                        version_code: e.version_code,
                        lang,
                        is_nsfw: e.content_warning >= 2,
                        is_private: repo_name.to_lowercase().contains("schicksal")
                            || repo_name.to_lowercase().contains("privad"),
                        repo_url: repo_url.to_string(),
                        repo_name: repo_name.clone(),
                        media_type: "anime".to_string(),
                        sources,
                    }
                })
                .collect()
        })
        .unwrap_or_default();
    (pb.name, pb.badge_label, pb.signing_key, exts, pb.extension_list_url)
}

fn try_decode_novel_pb(
    payload: &[u8],
    repo_url: &str,
    is_gz: bool,
) -> Option<Result<RepoCatalog, String>> {
    let decoded = NovelPbIndex::decode(payload).ok()?;
    let version = decoded.schema_version.trim();
    let has_semver = is_novel_semver(version);
    // Distinguish NovelPbIndex (field 4 = semver string, field 10 = repeated plugins)
    // from Mihon/Aniyomi PbStore (field 4 = Contact message).
    let looks_like_novel = has_semver
        || (!decoded.plugins.is_empty()
            && decoded
                .plugins
                .iter()
                .all(|p| !p.id.trim().is_empty() && !p.script_url.trim().is_empty()));
    if !looks_like_novel {
        return None;
    }

    let res = (|| -> Result<RepoCatalog, String> {
        if version.is_empty() {
            return Err("Missing schema_version in novel Protobuf catalog".into());
        }
        if !has_semver {
            return Err(format!(
                "Invalid schema_version '{version}' in novel Protobuf catalog"
            ));
        }
        let major = version
            .strip_prefix('v')
            .unwrap_or(version)
            .split('.')
            .next()
            .and_then(|s| s.parse::<u32>().ok());
        if major != Some(1) {
            return Err(format!(
                "Unsupported novel catalog schema version: {version} (expected v1.x)"
            ));
        }
        if decoded.name.trim().is_empty() && decoded.short_name.trim().is_empty() {
            return Err("Novel catalog missing catalog name".into());
        }
        if decoded.plugin_count < 0 {
            return Err(format!(
                "Invalid negative plugin_count: {}",
                decoded.plugin_count
            ));
        }
        if decoded.plugin_count > 0 && decoded.plugins.is_empty() {
            return Err(format!(
                "Novel catalog truncated: expected {} plugins but found 0",
                decoded.plugin_count
            ));
        }
        if decoded.plugin_count > 0 && decoded.plugins.len() != decoded.plugin_count as usize {
            return Err(format!(
                "Novel catalog plugin_count mismatch: header={}, decoded={}",
                decoded.plugin_count,
                decoded.plugins.len()
            ));
        }

        let repo_name = if !decoded.name.trim().is_empty() {
            decoded.name.trim().to_string()
        } else {
            decoded.short_name.trim().to_string()
        };

        let mut extensions = Vec::with_capacity(decoded.plugins.len());
        for p in decoded.plugins {
            let id = p.id.trim();
            let name = p.name.trim();
            let script_url = p.script_url.trim();
            if id.is_empty() || name.is_empty() || script_url.is_empty() {
                continue;
            }
            if !is_safe_http_url(script_url) {
                continue;
            }
            let icon_url = {
                let raw_icon = p.icon_url.trim();
                if raw_icon.is_empty() || is_safe_http_url(raw_icon) {
                    raw_icon.to_string()
                } else {
                    String::new()
                }
            };
            // Preserve raw `p.lang` (Kotlin String.trim semantics: strip ASCII <= ' ', keep BiDi marks)
            let raw_lang = p.lang.trim_matches(|c: char| c <= ' ');
            let source_id = compute_novel_source_id(id, raw_lang).to_string();
            let canon_lang = canonicalize_lang(&p.lang);
            let pkg = format!("novel.{}", id.replace('/', "."));
            let ver = if p.version.trim().is_empty() {
                "1.0.0".to_string()
            } else {
                p.version.trim().to_string()
            };
            let vc = parse_novel_version_code(&ver);
            extensions.push(RepoExtension {
                name: name.to_string(),
                pkg_name: pkg,
                apk_url: script_url.to_string(),
                icon_url,
                version_name: ver,
                version_code: vc.max(1),
                lang: canon_lang.clone(),
                is_nsfw: false,
                is_private: false,
                repo_url: repo_url.to_string(),
                repo_name: repo_name.clone(),
                media_type: "novel".to_string(),
                sources: vec![RepoSource {
                    id: source_id,
                    name: name.to_string(),
                    lang: canon_lang,
                    base_url: p.site.trim().to_string(),
                    supports_latest: Some(true),
                }],
            });
        }
        let extensions = dedup_extensions(extensions);
        if extensions.is_empty() {
            return Err("Novel Protobuf catalog contains no valid plugins".into());
        }
        let count = extensions.len();
        Ok(RepoCatalog {
            repo_url: repo_url.to_string(),
            name: repo_name,
            format: if is_gz {
                "index.pb (Light Novel Protobuf GZIP v1)".into()
            } else {
                "index.pb (Light Novel Protobuf v1)".into()
            },
            signing_key: "NOVEL_REPO".into(),
            media_type: "novel".into(),
            extension_count: count,
            extensions,
        })
    })();
    Some(res)
}

pub async fn fetch_catalog(raw_url: &str, timeout_sec: u64) -> Result<RepoCatalog, String> {
    fetch_catalog_for_media(raw_url, "manga", timeout_sec).await
}

pub async fn fetch_catalog_for_media(
    raw_url: &str,
    media_type: &str,
    timeout_sec: u64,
) -> Result<RepoCatalog, String> {
    let mut visited = std::collections::HashSet::new();
    fetch_catalog_for_media_inner(raw_url, media_type, timeout_sec, 0, &mut visited).await
}

async fn fetch_catalog_for_media_inner(
    raw_url: &str,
    media_type: &str,
    timeout_sec: u64,
    depth: usize,
    visited: &mut std::collections::HashSet<String>,
) -> Result<RepoCatalog, String> {
    if depth > 2 {
        return Err("Profundidade máxima de redirecionamento index_v2 excedida.".into());
    }
    let parsed = validate_repo_url(raw_url)?;
    if !visited.insert(parsed.as_str().to_string()) {
        return Err("Referência index_v2 circular detectada em repo.json.".into());
    }
    let client = build_http_client(timeout_sec)?;
    let resp = get_with_retry(&client, &parsed).await?;
    if !resp.status().is_success() {
        let ct = resp
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("ausente");
        return Err(format!(
            "HTTP {} (MIME: {ct}) ao buscar repositório {}.",
            resp.status().as_u16(),
            sanitize_url_for_error(resp.url())
        ));
    }
    let raw = read_bounded(resp, MAX_CATALOG_BYTES).await?;
    let is_gz = raw.len() >= 2 && raw[0] == 0x1f && raw[1] == 0x8b;
    let payload_owned = maybe_decompress_gzip(&raw)?;
    let payload = strip_utf8_bom(&payload_owned);

    // Protobuf field 1 (string name) starts with tag byte 0x0A, which equals ASCII '\n'.
    // A name length of 60 (0x3C '<'), 91 (0x5B '['), or 123 (0x7B '{') would otherwise be
    // misclassified as HTML/JSON when skipping leading whitespace.
    if payload.first() == Some(&0x0a) {
        if let Some(novel_res) = try_decode_novel_pb(payload, parsed.as_str(), is_gz) {
            return novel_res;
        }
    }

    let first = first_non_ws(payload).ok_or("Catálogo vazio.")?;

    if first == b'<' {
        return Err("Recebido HTML/XML em vez de catálogo válido (index.min.json, plugins.min.json ou index.pb).".into());
    }

    if first == b'[' {
        // Check if this is an LNReader / Project Nox Light Novel plugin index (has `site` + `url` instead of `pkg` + `apk`)
        if let Ok(novels) = serde_json::from_slice::<Vec<NovelPluginJson>>(payload) {
            if novels.is_empty() && (media_type == "novel" || is_novel_repo_url(parsed.as_str())) {
                return Err("Catálogo de Light Novels vazio (nenhum plugin listado); cache anterior preservado.".into());
            }
            let looks_novel = novels.iter().any(|n| !n.id.is_empty() && !n.url.is_empty() && !n.site.is_empty());
            if looks_novel {
                let repo_name = if parsed.as_str().contains("ProjectNox-org") {
                    "Project Nox Novel".to_string()
                } else {
                    "Repositório de Novels".to_string()
                };
                let extensions: Vec<RepoExtension> = novels
                    .into_iter()
                    .filter(|n| {
                        !n.id.trim().is_empty()
                            && !n.name.trim().is_empty()
                            && is_safe_http_url(&n.url)
                    })
                    .map(|n| {
                        let id = n.id.trim().to_string();
                        let name = n.name.trim().to_string();
                        let url = n.url.trim().to_string();
                        let icon_url = {
                            let raw_icon = n.icon_url.trim();
                            if raw_icon.is_empty() || is_safe_http_url(raw_icon) {
                                raw_icon.to_string()
                            } else {
                                String::new()
                            }
                        };
                        let raw_lang = n.lang.trim_matches(|c: char| c <= ' ');
                        let source_id = compute_novel_source_id(&id, raw_lang).to_string();
                        let lang = canonicalize_lang(&n.lang);
                        let pkg = format!("novel.{}", id.replace('/', "."));
                        let ver = if n.version.trim().is_empty() {
                            "1.0.0".into()
                        } else {
                            n.version.trim().to_string()
                        };
                        let vc = parse_novel_version_code(&ver);
                        RepoExtension {
                            name: name.clone(),
                            pkg_name: pkg,
                            apk_url: url,
                            icon_url,
                            version_name: ver,
                            version_code: vc.max(1),
                            lang: lang.clone(),
                            is_nsfw: n.nsfw != 0,
                            is_private: false,
                            repo_url: parsed.to_string(),
                            repo_name: repo_name.clone(),
                            media_type: "novel".to_string(),
                            sources: vec![RepoSource {
                                id: source_id,
                                name,
                                lang,
                                base_url: n.site.trim().to_string(),
                                supports_latest: Some(true),
                            }],
                        }
                    })
                    .collect();
                let extensions = dedup_extensions(extensions);
                if extensions.is_empty() {
                    return Err("Catálogo de Light Novels não contém plugins válidos.".into());
                }
                let count = extensions.len();
                return Ok(RepoCatalog {
                    repo_url: parsed.to_string(),
                    name: repo_name,
                    format: "plugins.min.json (Light Novel JS)".into(),
                    signing_key: "NOVEL_REPO".into(),
                    media_type: "novel".into(),
                    extension_count: count,
                    extensions,
                });
            }
        }
        let legacy: Vec<LegacyExtension> = serde_json::from_slice(payload)
            .map_err(|e| format!("JSON de catálogo inválido: {e}"))?;
        if legacy.is_empty() {
            return Err("Catálogo legado vazio (nenhuma extensão listada); cache anterior preservado.".into());
        }
        let base = parsed
            .as_str()
            .rsplit_once('/')
            .map(|(b, _)| b.to_string())
            .unwrap_or_else(|| parsed.to_string());

        let mut repo_name = "Legacy Repo".to_string();
        let mut signing_key = String::new();
        let mut pb_apk_map: std::collections::HashMap<String, String> =
            std::collections::HashMap::new();
        let mut pb_icon_map: std::collections::HashMap<String, String> =
            std::collections::HashMap::new();

        // Check sibling repo.json (matches ExtensionStoreService.kt v0.4.0)
        if let Ok(r_url) = validate_repo_url(&format!("{base}/repo.json")) {
            if let Ok(r_resp) = client.get(r_url).send().await {
                if r_resp.status().is_success() {
                    if let Ok(r_bytes) = read_bounded(r_resp, 1024 * 1024).await {
                        if let Ok(rj) = serde_json::from_slice::<LegacyRepoJson>(strip_utf8_bom(&r_bytes)) {
                            repo_name = rj.meta.name;
                            signing_key = if !rj.meta.signing_key_fingerprint_camel.is_empty() {
                                rj.meta.signing_key_fingerprint_camel
                            } else {
                                rj.meta.signing_key_fingerprint
                            };
                            // Project Nox manga-extensoes stores exact GitHub release tag APK URLs in index_v2 (index.pb)
                            if let Some(v2_url) = rj.index_v2 {
                                if let Ok(v2_parsed) = validate_repo_url(&v2_url) {
                                    if let Ok(v2_resp) = client.get(v2_parsed).send().await {
                                        if v2_resp.status().is_success() {
                                            if let Ok(v2_raw) =
                                                read_bounded(v2_resp, MAX_CATALOG_BYTES).await
                                            {
                                                if let Ok(v2_dec) = maybe_decompress_gzip(&v2_raw) {
                                                    let v2_exts = if let Ok(pb) = PbStore::decode(v2_dec.as_slice()) {
                                                        pb_store_to_extensions(pb, parsed.as_str(), media_type).2
                                                    } else if let Ok(apb) = AniyomiPbStore::decode(v2_dec.as_slice()) {
                                                        aniyomi_pb_to_extensions(apb, parsed.as_str()).3
                                                    } else {
                                                        Vec::new()
                                                    };
                                                    for ve in v2_exts {
                                                        if !ve.apk_url.is_empty() {
                                                            pb_apk_map
                                                                .insert(ve.pkg_name.clone(), ve.apk_url);
                                                        }
                                                        if !ve.icon_url.is_empty() {
                                                            pb_icon_map
                                                                .insert(ve.pkg_name, ve.icon_url);
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        let extensions: Vec<RepoExtension> = legacy
            .into_iter()
            .map(|e| {
                let clean_name = e
                    .name
                    .split("Tachiyomi: ")
                    .last()
                    .unwrap_or(&e.name)
                    .split("Aniyomi: ")
                    .last()
                    .unwrap_or(&e.name)
                    .to_string();
                let apk_url = if let Some(u) = pb_apk_map.get(&e.pkg) {
                    u.clone()
                } else if e.apk.starts_with("http://") || e.apk.starts_with("https://") {
                    e.apk.clone()
                } else {
                    format!("{base}/apk/{}", e.apk)
                };
                let icon_url = if let Some(iu) = pb_icon_map.get(&e.pkg) {
                    iu.clone()
                } else {
                    format!("{base}/icon/{}.png", e.pkg)
                };
                let sources = e
                    .sources
                    .into_iter()
                    .map(|s| {
                        let id_str = match s.id {
                            serde_json::Value::String(v) => v,
                            serde_json::Value::Number(n) => n.to_string(),
                            other => other.to_string(),
                        };
                        RepoSource {
                            id: id_str,
                            name: s.name,
                            lang: canonicalize_lang(&s.lang),
                            base_url: s.base_url,
                            supports_latest: None,
                        }
                    })
                    .collect();
                RepoExtension {
                    name: clean_name,
                    pkg_name: e.pkg,
                    apk_url,
                    icon_url,
                    version_name: e.version,
                    version_code: e.code,
                    lang: canonicalize_lang(&e.lang),
                    is_nsfw: e.nsfw != 0,
                    is_private: repo_name.to_lowercase().contains("schicksal") || repo_name.to_lowercase().contains("privad"),
                    repo_url: parsed.to_string(),
                    repo_name: repo_name.clone(),
                    media_type: media_type.to_string(),
                    sources,
                }
            })
            .collect();

        let mut extensions = dedup_extensions(extensions);
        let resolved_media = infer_repo_media(
            parsed.as_str(),
            &repo_name,
            "",
            &signing_key,
            &extensions,
            media_type,
        );
        for e in &mut extensions {
            e.media_type = resolved_media.clone();
        }
        let count = extensions.len();
        return Ok(RepoCatalog {
            repo_url: parsed.to_string(),
            name: repo_name,
            format: if pb_apk_map.is_empty() {
                "index.min.json (legado)".into()
            } else {
                "index.min.json + repo.json/index_v2".into()
            },
            signing_key,
            media_type: resolved_media,
            extension_count: count,
            extensions,
        });
    }

    if first == b'{' {
        // Check if user pasted repo.json directly
        if let Ok(rj) = serde_json::from_slice::<LegacyRepoJson>(&payload) {
            if let Some(v2) = rj.index_v2 {
                let next_url = parsed
                    .join(v2.trim())
                    .map_err(|e| format!("URL index_v2 inválida em repo.json: {e}"))?;
                if next_url.as_str() == parsed.as_str()
                    || next_url.path().to_ascii_lowercase().ends_with("/repo.json")
                {
                    return Err("Referência index_v2 circular ou inválida em repo.json.".into());
                }
                return Box::pin(fetch_catalog_for_media_inner(
                    next_url.as_str(),
                    media_type,
                    timeout_sec,
                    depth + 1,
                    visited,
                ))
                .await;
            }
        }
        return Err("Objeto JSON inesperado; informe URL de index.min.json ou index.pb.".into());
    }

    // Protobuf v2 (`index.pb`) — Dual-schema decoder matching Android ExtensionStoreService.kt!
    // Try Aniyomi schema FIRST when URL/hint suggests anime (field 8 = bool is_torrent, field 9 = sources),
    // otherwise try Mihon schema (field 8 = sources) and fall back to Aniyomi on wire-type mismatch.
    let hint_anime = media_type == "anime"
        || parsed.as_str().to_ascii_lowercase().contains("anime-extensoes")
        || parsed.as_str().to_ascii_lowercase().contains("aniyomi");

    if let Some(novel_res) = try_decode_novel_pb(payload, parsed.as_str(), is_gz) {
        return novel_res;
    }

    let try_aniyomi = |bytes: &[u8]| -> Option<(String, String, String, Vec<RepoExtension>, Option<String>)> {
        AniyomiPbStore::decode(bytes)
            .ok()
            .map(|pb| aniyomi_pb_to_extensions(pb, parsed.as_str()))
    };
    let try_mihon = |bytes: &[u8]| -> Option<(String, String, String, Vec<RepoExtension>, Option<String>)> {
        PbStore::decode(bytes).ok().map(|pb| {
            let badge = pb.badge_label.clone();
            let (n, sk, exts, lu) = pb_store_to_extensions(pb, parsed.as_str(), media_type);
            (n, badge, sk, exts, lu)
        })
    };

    let (name, badge_label, signing_key, mut extensions, ext_list_url, is_aniyomi_schema) = if hint_anime {
        if let Some((n, b, sk, exts, lu)) = try_aniyomi(payload) {
            (n, b, sk, exts, lu, true)
        } else if let Some((n, b, sk, exts, lu)) = try_mihon(payload) {
            (n, b, sk, exts, lu, false)
        } else {
            let err_a = AniyomiPbStore::decode(payload).err().map(|e| e.to_string()).unwrap_or_default();
            return Err(format!("Protobuf index.pb inválido (Aniyomi/Mihon): {err_a}"));
        }
    } else if let Some((n, b, sk, exts, lu)) = try_mihon(payload) {
        (n, b, sk, exts, lu, false)
    } else if let Some((n, b, sk, exts, lu)) = try_aniyomi(payload) {
        (n, b, sk, exts, lu, true)
    } else {
        let err_m = PbStore::decode(payload).err().map(|e| e.to_string()).unwrap_or_default();
        return Err(format!("Protobuf index.pb inválido: {err_m}"));
    };

    if extensions.is_empty() {
        if let Some(list_url) = ext_list_url {
            let lu = validate_repo_url(&list_url)?;
            let lr = get_with_retry(&client, &lu).await?;
            if lr.status().is_success() {
                let lraw = read_bounded(lr, MAX_CATALOG_BYTES).await?;
                let ldec = maybe_decompress_gzip(&lraw)?;
                if is_aniyomi_schema {
                    if let Ok(plist) = AniyomiPbExtensionList::decode(ldec.as_slice()) {
                        let dummy = AniyomiPbStore {
                            name: name.clone(),
                            badge_label: badge_label.clone(),
                            signing_key: signing_key.clone(),
                            contact: None,
                            extension_list: Some(plist),
                            extension_list_url: None,
                        };
                        extensions = aniyomi_pb_to_extensions(dummy, parsed.as_str()).3;
                    }
                } else {
                    let plist = PbExtensionList::decode(ldec.as_slice())
                        .map_err(|e| format!("Lista Protobuf inválida: {e}"))?;
                    let dummy = PbStore {
                        name: name.clone(),
                        badge_label: badge_label.clone(),
                        signing_key: signing_key.clone(),
                        contact: None,
                        extension_list: Some(plist),
                        extension_list_url: None,
                    };
                    extensions = pb_store_to_extensions(dummy, parsed.as_str(), media_type).2;
                }
            }
        }
    }
    let mut extensions = dedup_extensions(extensions);
    if extensions.is_empty() {
        return Err("Catálogo Protobuf não contém extensões válidas.".into());
    }
    let resolved_media = infer_repo_media(
        parsed.as_str(),
        &name,
        &badge_label,
        &signing_key,
        &extensions,
        if is_aniyomi_schema { "anime" } else { media_type },
    );
    for e in &mut extensions {
        e.media_type = resolved_media.clone();
    }
    let count = extensions.len();
    Ok(RepoCatalog {
        repo_url: parsed.to_string(),
        name: if name.is_empty() { "Nox Repo v2".into() } else { name },
        format: if is_gz {
            if is_aniyomi_schema {
                "index.pb (Aniyomi Protobuf GZIP v2)".into()
            } else {
                "index.pb (Protobuf GZIP v2)".into()
            }
        } else if is_aniyomi_schema {
            "index.pb (Aniyomi Protobuf v2)".into()
        } else {
            "index.pb (Protobuf v2)".into()
        },
        signing_key,
        media_type: resolved_media,
        extension_count: count,
        extensions,
    })
}

pub async fn fetch_icon_data_url_cached(
    raw_url: &str,
    cache_dir: Option<&Path>,
    timeout_sec: u64,
) -> Result<String, String> {
    let parsed = validate_repo_url(raw_url)?;
    let (cache_key, cache_base) = {
        use sha2::{Digest, Sha256};
        let h = hex::encode(Sha256::digest(parsed.as_str().as_bytes()));
        (h, cache_dir.map(|d| d.to_path_buf()))
    };
    if let Some(ref dir) = cache_base {
        for (ext, mime) in [("png", "image/png"), ("webp", "image/webp"), ("jpg", "image/jpeg")] {
            let p = dir.join(format!("{cache_key}.{ext}"));
            if p.is_file() {
                if let Ok(bytes) = std::fs::read(&p) {
                    if !bytes.is_empty() {
                        use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
                        return Ok(format!("data:{mime};base64,{}", B64.encode(&bytes)));
                    }
                }
            }
        }
    }

    let _permit = icon_semaphore()
        .acquire()
        .await
        .map_err(|_| "Semáforo de ícones indisponível".to_string())?;
    let client = build_http_client(timeout_sec)?;
    let resp = client
        .get(parsed)
        .send()
        .await
        .map_err(|e| format!("Falha ao baixar ícone: {e}"))?;
    if !resp.status().is_success() {
        return Err(format!("HTTP {}", resp.status().as_u16()));
    }
    let bytes = read_bounded(resp, 512 * 1024).await?;
    if bytes.is_empty() {
        return Err("Ícone vazio".into());
    }
    let (mime, ext) = if bytes.starts_with(b"\x89PNG") {
        ("image/png", "png")
    } else if bytes.starts_with(b"\xFF\xD8\xFF") {
        ("image/jpeg", "jpg")
    } else if bytes.starts_with(b"RIFF") && bytes.len() > 12 && &bytes[8..12] == b"WEBP" {
        ("image/webp", "webp")
    } else if bytes.starts_with(b"<svg") || bytes.starts_with(b"<?xml") {
        return Err("SVG remoto bloqueado por segurança".into());
    } else {
        ("image/png", "png")
    };
    if let Some(ref dir) = cache_base {
        let _ = std::fs::create_dir_all(dir);
        let _ = std::fs::write(dir.join(format!("{cache_key}.{ext}")), &bytes);
    }
    use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
    Ok(format!("data:{mime};base64,{}", B64.encode(&bytes)))
}

pub async fn fetch_icon_data_url(raw_url: &str, timeout_sec: u64) -> Result<String, String> {
    fetch_icon_data_url_cached(raw_url, None, timeout_sec).await
}

struct PartFileGuard {
    path: std::path::PathBuf,
    armed: bool,
}

impl PartFileGuard {
    fn new(path: std::path::PathBuf) -> Self {
        Self { path, armed: true }
    }

    fn disarm(&mut self) {
        self.armed = false;
    }
}

impl Drop for PartFileGuard {
    fn drop(&mut self) {
        if self.armed {
            let _ = std::fs::remove_file(&self.path);
        }
    }
}

fn redact_snippet_secrets(raw: &str) -> String {
    crate::dns_resolver::redact_sensitive_text(raw)
}

fn sanitize_error_snippet(head: &[u8], content_type: &str) -> Option<String> {
    if head.is_empty() {
        return None;
    }
    let ct_lower = content_type.to_ascii_lowercase();
    let looks_text_ct = ct_lower.contains("text/")
        || ct_lower.contains("json")
        || ct_lower.contains("xml")
        || ct_lower.contains("xhtml")
        || ct_lower.contains("javascript");
    let first = first_non_ws(head);
    let looks_text_magic = matches!(first, Some(b'<' | b'{' | b'['))
        || head.starts_with(GIT_LFS_POINTER_PREFIX)
        || head
            .iter()
            .take(64)
            .all(|b| b.is_ascii_graphic() || b.is_ascii_whitespace());
    if !looks_text_ct && !looks_text_magic {
        return None;
    }
    let text = String::from_utf8_lossy(head);
    let collapsed: String = text
        .chars()
        .map(|c| if c.is_control() { ' ' } else { c })
        .collect::<String>()
        .split_whitespace()
        .collect::<Vec<_>>()
        .join(" ");
    if collapsed.is_empty() {
        return None;
    }
    let redacted = redact_snippet_secrets(&collapsed);
    if redacted.chars().count() <= SNIPPET_MAX_CHARS {
        Some(redacted)
    } else {
        let mut trunc: String = redacted.chars().take(SNIPPET_MAX_CHARS.saturating_sub(3)).collect();
        trunc.push_str("...");
        Some(trunc)
    }
}

fn is_disguised_text_response(head: &[u8], content_type: &str) -> Option<&'static str> {
    if head.starts_with(GIT_LFS_POINTER_PREFIX) {
        return Some("ponteiro Git LFS recebido em vez de APK/ZIP real");
    }
    let ct_lower = content_type.to_ascii_lowercase();
    if ct_lower.contains("text/html") || ct_lower.contains("application/xhtml") {
        return Some("página HTML recebida em vez de APK/ZIP");
    }
    if ct_lower.contains("application/json") {
        return Some("resposta JSON recebida em vez de APK/ZIP");
    }
    if ct_lower.contains("text/plain") || ct_lower.contains("application/xml") || ct_lower.contains("text/xml") {
        return Some("resposta textual/XML recebida em vez de APK/ZIP");
    }
    match first_non_ws(head) {
        Some(b'<') => Some("conteúdo HTML/XML recebido em vez de APK/ZIP"),
        Some(b'{') | Some(b'[') => Some("conteúdo JSON recebido em vez de APK/ZIP"),
        _ => None,
    }
}

fn format_download_error(
    reason: &str,
    final_url: &str,
    status: u16,
    content_type: &str,
    expected_len: Option<u64>,
    received: u64,
    sha256: Option<&str>,
    head: &[u8],
) -> String {
    let magic_hex = hex::encode(&head[..head.len().min(8)]);
    let len_str = expected_len
        .map(|n| n.to_string())
        .unwrap_or_else(|| "ausente".into());
    let mut msg = format!(
        "Falha ao baixar APK ({reason}): HTTP {status}, MIME: {content_type}, bytes: {received} (Content-Length: {len_str})"
    );
    if !magic_hex.is_empty() {
        msg.push_str(&format!(", magic: {magic_hex}"));
    }
    if let Some(sha) = sha256 {
        msg.push_str(&format!(", sha256: {sha}"));
    }
    msg.push_str(&format!(", url: {final_url}"));
    if let Some(snippet) = sanitize_error_snippet(head, content_type) {
        msg.push_str(&format!(", trecho: \"{snippet}\""));
    }
    msg
}

fn validate_zip_file_sync(path: &Path, require_apk_entries: bool) -> Result<(), String> {
    use std::io::Read as _;
    let file = std::fs::File::open(path).map_err(|e| format!("erro ao abrir arquivo temporário: {e}"))?;
    let mut archive = zip::ZipArchive::new(file)
        .map_err(|e| format!("ZIP/APK corrompido ou Central Directory inválido: {e}"))?;
    let entry_count = archive.len();
    if entry_count == 0 {
        return Err("ZIP/APK vazio (sem entradas no Central Directory)".into());
    }
    let mut probe_idx: Option<usize> = None;
    let mut has_apk_marker = false;
    for i in 0..entry_count {
        let Some(name) = archive.name_for_index(i) else {
            continue;
        };
        if !name.ends_with('/') && probe_idx.is_none() {
            probe_idx = Some(i);
        }
        if name == "AndroidManifest.xml" || name == "classes.dex" {
            has_apk_marker = true;
            if !name.ends_with('/') {
                probe_idx = Some(i);
            }
            if name == "AndroidManifest.xml" {
                break;
            }
        }
    }
    if require_apk_entries && !has_apk_marker {
        return Err("ZIP válido, mas não contém AndroidManifest.xml nem classes.dex".into());
    }
    let check_idx = probe_idx.unwrap_or(0);
    let mut entry = archive
        .by_index(check_idx)
        .map_err(|e| format!("falha ao ler entrada #{check_idx} do ZIP/APK: {e}"))?;
    let entry_name = entry.name().to_string();
    if !entry.is_dir() {
        let max_read = if entry.size() <= 1024 * 1024 {
            // Read 1 byte past reported uncompressed size so `zip` hits EOF and verifies CRC32.
            entry.size().saturating_add(1)
        } else {
            64 * 1024
        };
        let mut limited = (&mut entry).take(max_read);
        let mut scratch = [0u8; 8192];
        loop {
            match limited.read(&mut scratch) {
                Ok(0) => break,
                Ok(_) => continue,
                Err(e) => return Err(format!("CRC/stream inválido na entrada '{entry_name}': {e}")),
            }
        }
    }
    Ok(())
}

#[cfg(windows)]
fn atomic_replace_file(src: &Path, dst: &Path) -> std::io::Result<()> {
    if !dst.exists() {
        return std::fs::rename(src, dst);
    }
    let backup = dst.with_extension(
        dst.extension()
            .and_then(|e| e.to_str())
            .map(|e| format!("{e}.bak_replace"))
            .unwrap_or_else(|| "bak_replace".to_string()),
    );
    let _ = std::fs::remove_file(&backup);
    std::fs::rename(dst, &backup)?;
    match std::fs::rename(src, dst) {
        Ok(()) => {
            let _ = std::fs::remove_file(&backup);
            Ok(())
        }
        Err(err) => {
            let _ = std::fs::rename(&backup, dst);
            Err(err)
        }
    }
}

#[cfg(not(windows))]
fn atomic_replace_file(src: &Path, dst: &Path) -> std::io::Result<()> {
    std::fs::rename(src, dst)
}

async fn download_apk_from_url_with_backoff(
    parsed: Url,
    dest: &Path,
    timeout_sec: u64,
    backoffs: &[Duration],
) -> Result<String, String> {
    use sha2::{Digest, Sha256};
    use tokio::io::AsyncWriteExt;

    let orig_scheme = parsed.scheme().to_string();
    let client = build_http_client(timeout_sec)?;
    let parent = dest
        .parent()
        .filter(|p| !p.as_os_str().is_empty())
        .unwrap_or_else(|| Path::new("."));
    std::fs::create_dir_all(parent).map_err(|e| format!("Erro criando diretório: {e}"))?;
    let file_name = dest
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("download.apk");
    let require_apk_entries = dest
        .extension()
        .and_then(|e| e.to_str())
        .map(|e| e.eq_ignore_ascii_case("apk"))
        .unwrap_or(false);

    let max_attempts = backoffs.len() + 1;
    let mut last_err = String::new();

    for attempt in 0..max_attempts {
        if attempt > 0 {
            tokio::time::sleep(backoffs[attempt - 1]).await;
        }
        let mut resp = match client
            .get(parsed.clone())
            .header(
                reqwest::header::ACCEPT,
                "application/vnd.android.package-archive, application/zip, application/octet-stream;q=0.9, */*;q=0.5",
            )
            .send()
            .await
        {
            Ok(r) => r,
            Err(e) => {
                last_err = format!(
                    "Falha de rede ao baixar APK (tentativa {}/{max_attempts}): {e}, url: {}",
                    attempt + 1,
                    sanitize_url_for_error(&parsed)
                );
                continue;
            }
        };

        let final_url = sanitize_url_for_error(resp.url());
        if orig_scheme == "https" && resp.url().scheme() != "https" {
            return Err(format!(
                "Redirecionamento inseguro bloqueado ({orig_scheme} -> {}) ao baixar APK: {final_url}",
                resp.url().scheme()
            ));
        }
        let status = resp.status();
        let status_code = status.as_u16();
        let content_type = resp
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "ausente".to_string());
        let expected_len = declared_content_length(resp.headers());

        if !status.is_success() {
            let mut err_head = Vec::with_capacity(512);
            while err_head.len() < 512 {
                match resp.chunk().await {
                    Ok(Some(chunk)) => {
                        let need = 512 - err_head.len();
                        err_head.extend_from_slice(&chunk[..chunk.len().min(need)]);
                    }
                    _ => break,
                }
            }
            let received = err_head.len() as u64;
            let retryable = status_code == 429 || status.is_server_error();
            let msg = format_download_error(
                &format!("status HTTP inesperado (tentativa {}/{max_attempts})", attempt + 1),
                &final_url,
                status_code,
                &content_type,
                expected_len,
                received,
                None,
                &err_head,
            );
            if retryable && attempt + 1 < max_attempts {
                last_err = msg;
                continue;
            }
            return Err(msg);
        }

        if let Some(exp) = expected_len {
            if exp > MAX_APK_BYTES {
                return Err(format_download_error(
                    "arquivo excede limite de 100 MiB",
                    &final_url,
                    status_code,
                    &content_type,
                    expected_len,
                    0,
                    None,
                    &[],
                ));
            }
        }

        let nonce = format!("{:016x}", rand::random::<u64>());
        let part_path = parent.join(format!("{file_name}.part.{nonce}"));
        let mut part_guard = PartFileGuard::new(part_path.clone());
        let mut out_file = tokio::fs::File::create(&part_path)
            .await
            .map_err(|e| format!("Erro criando arquivo temporário de APK: {e}"))?;

        let mut hasher = Sha256::new();
        let mut received: u64 = 0;
        let mut head = Vec::with_capacity(512);
        let mut stream_err: Option<String> = None;

        loop {
            match resp.chunk().await {
                Ok(Some(chunk)) => {
                    if chunk.is_empty() {
                        continue;
                    }
                    let next_total = received.saturating_add(chunk.len() as u64);
                    if next_total > MAX_APK_BYTES {
                        return Err(format_download_error(
                            "arquivo excede limite de 100 MiB",
                            &final_url,
                            status_code,
                            &content_type,
                            expected_len,
                            next_total,
                            None,
                            &head,
                        ));
                    }
                    if head.len() < 512 {
                        let need = 512 - head.len();
                        head.extend_from_slice(&chunk[..chunk.len().min(need)]);
                    }
                    hasher.update(&chunk);
                    if let Err(e) = out_file.write_all(&chunk).await {
                        return Err(format!("Erro gravando APK temporário: {e}"));
                    }
                    received = next_total;
                }
                Ok(None) => break,
                Err(e) => {
                    stream_err = Some(format!("erro/reset de leitura HTTP: {e}"));
                    break;
                }
            }
        }

        if let Some(reason) = stream_err {
            let msg = format_download_error(
                &format!("{reason} (tentativa {}/{max_attempts})", attempt + 1),
                &final_url,
                status_code,
                &content_type,
                expected_len,
                received,
                None,
                &head,
            );
            if attempt + 1 < max_attempts {
                last_err = msg;
                continue;
            }
            return Err(msg);
        }

        if received == 0 {
            let msg = format_download_error(
                &format!("resposta vazia/EOF (tentativa {}/{max_attempts})", attempt + 1),
                &final_url,
                status_code,
                &content_type,
                expected_len,
                0,
                None,
                &[],
            );
            if attempt + 1 < max_attempts {
                last_err = msg;
                continue;
            }
            return Err(msg);
        }

        if let Some(exp) = expected_len {
            if received < exp {
                let sha = hex::encode(hasher.finalize());
                let msg = format_download_error(
                    &format!("download truncado/incompleto (tentativa {}/{max_attempts})", attempt + 1),
                    &final_url,
                    status_code,
                    &content_type,
                    expected_len,
                    received,
                    Some(&sha),
                    &head,
                );
                if attempt + 1 < max_attempts {
                    last_err = msg;
                    continue;
                }
                return Err(msg);
            }
        }

        let sha = hex::encode(hasher.finalize());
        if let Some(reason) = is_disguised_text_response(&head, &content_type) {
            return Err(format_download_error(
                reason,
                &final_url,
                status_code,
                &content_type,
                expected_len,
                received,
                Some(&sha),
                &head,
            ));
        }

        if head.len() < 4 || &head[0..2] != b"PK" {
            return Err(format_download_error(
                "assinatura mágica não corresponde a APK/ZIP (esperado PK)",
                &final_url,
                status_code,
                &content_type,
                expected_len,
                received,
                Some(&sha),
                &head,
            ));
        }

        out_file
            .flush()
            .await
            .map_err(|e| format!("Erro descarregando buffer do APK temporário: {e}"))?;
        out_file
            .sync_all()
            .await
            .map_err(|e| format!("Erro sincronizando APK temporário em disco: {e}"))?;
        drop(out_file);

        let verify_path = part_path.clone();
        let zip_check = tokio::task::spawn_blocking(move || {
            validate_zip_file_sync(&verify_path, require_apk_entries)
        })
        .await
        .map_err(|e| format!("Falha na tarefa de validação ZIP: {e}"))?;

        if let Err(reason) = zip_check {
            return Err(format_download_error(
                &reason,
                &final_url,
                status_code,
                &content_type,
                expected_len,
                received,
                Some(&sha),
                &head,
            ));
        }

        atomic_replace_file(&part_path, dest)
            .map_err(|e| format!("Erro promovendo APK temporário para destino final: {e}"))?;
        part_guard.disarm();
        return Ok(sha);
    }

    Err(last_err)
}

#[cfg(test)]
pub(crate) async fn download_apk_from_url_inner(
    parsed: Url,
    dest: &Path,
    timeout_sec: u64,
) -> Result<String, String> {
    download_apk_from_url_with_backoff(
        parsed,
        dest,
        timeout_sec,
        &[Duration::from_millis(25), Duration::from_millis(50)],
    )
    .await
}

pub async fn download_apk_to_file(
    raw_url: &str,
    dest: &std::path::Path,
    timeout_sec: u64,
) -> Result<String, String> {
    let parsed = validate_repo_url(raw_url)?;
    download_apk_from_url_with_backoff(parsed, dest, timeout_sec, &APK_RETRY_BACKOFFS).await
}

#[cfg(test)]
mod tests {
    use super::*;
    use sha2::{Digest, Sha256};
    use std::io::{Cursor, Write};
    use std::sync::atomic::{AtomicUsize, Ordering};
    use std::sync::Arc;
    use tempfile::TempDir;
    use tokio::io::{AsyncReadExt, AsyncWriteExt};
    use tokio::net::TcpListener;
    use zip::write::SimpleFileOptions;

    fn build_zip(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let mut cursor = Cursor::new(Vec::new());
        {
            let mut writer = zip::ZipWriter::new(&mut cursor);
            for (name, data) in entries {
                writer
                    .start_file(*name, SimpleFileOptions::default())
                    .unwrap();
                writer.write_all(data).unwrap();
            }
            writer.finish().unwrap();
        }
        cursor.into_inner()
    }

    async fn read_http_request(stream: &mut tokio::net::TcpStream) {
        let mut buf = [0u8; 2048];
        let mut total = Vec::new();
        loop {
            match stream.read(&mut buf).await {
                Ok(0) => break,
                Ok(n) => {
                    total.extend_from_slice(&buf[..n]);
                    if total.windows(4).any(|w| w == b"\r\n\r\n") || total.len() > 8192 {
                        break;
                    }
                }
                Err(_) => break,
            }
        }
    }

    async fn spawn_server<F>(handler: F) -> (String, Arc<AtomicUsize>, tokio::task::JoinHandle<()>)
    where
        F: Fn(usize) -> (String, Vec<u8>) + Send + Sync + 'static,
    {
        let listener = TcpListener::bind("127.0.0.1:0").await.unwrap();
        let addr = listener.local_addr().unwrap();
        let hits = Arc::new(AtomicUsize::new(0));
        let hits_srv = hits.clone();
        let handler = Arc::new(handler);
        let handle = tokio::spawn(async move {
            while let Ok((mut sock, _)) = listener.accept().await {
                let idx = hits_srv.fetch_add(1, Ordering::SeqCst);
                let h = handler.clone();
                tokio::spawn(async move {
                    read_http_request(&mut sock).await;
                    let (headers, body) = h(idx);
                    let _ = sock.write_all(headers.as_bytes()).await;
                    let _ = sock.write_all(&body).await;
                    let _ = sock.flush().await;
                    let _ = sock.shutdown().await;
                });
            }
        });
        (format!("http://127.0.0.1:{}", addr.port()), hits, handle)
    }

    fn no_part_files(dir: &Path) -> bool {
        std::fs::read_dir(dir)
            .unwrap()
            .flatten()
            .all(|e| !e.file_name().to_string_lossy().contains(".part."))
    }

    #[test]
    fn validate_repo_url_rejects_http_and_allows_https() {
        assert!(validate_repo_url("https://example.com/index.pb").is_ok());
        assert!(validate_repo_url("http://example.com/index.pb").is_err());
        assert!(validate_repo_url("http://127.0.0.1:8080/ext.apk").is_err());
        assert!(validate_repo_url("http://localhost:8080/ext.apk").is_err());
        assert!(validate_repo_url("file:///etc/passwd").is_err());
    }

    #[tokio::test]
    async fn download_apk_valid_minimal_apk_zip_succeeds() {
        let apk_bytes = build_zip(&[
            ("AndroidManifest.xml", b"manifest-stub-data"),
            ("classes.dex", b"dex\n035\0stub"),
        ]);
        let expected_sha = hex::encode(Sha256::digest(&apk_bytes));
        let body = apk_bytes.clone();
        let (base, hits, srv) = spawn_server(move |_| {
            let hdr = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                body.len()
            );
            (hdr, body.clone())
        })
        .await;

        let tmp = TempDir::new().unwrap();
        let dest = tmp.path().join("sample.apk");
        let url = Url::parse(&format!("{base}/sample.apk")).unwrap();
        let got_sha = download_apk_from_url_inner(url, &dest, 10).await.unwrap();
        srv.abort();

        assert_eq!(got_sha, expected_sha);
        assert_eq!(std::fs::read(&dest).unwrap(), apk_bytes);
        assert_eq!(hits.load(Ordering::SeqCst), 1);
        assert!(no_part_files(tmp.path()));
    }

    #[tokio::test]
    async fn download_apk_rejects_http_200_html_disguised_as_apk() {
        let html = b"<html><body>Rate limited by proxy token=abc123secret</body></html>".to_vec();
        let body = html.clone();
        let (base, hits, srv) = spawn_server(move |_| {
            let hdr = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                body.len()
            );
            (hdr, body.clone())
        })
        .await;

        let tmp = TempDir::new().unwrap();
        let dest = tmp.path().join("bad.apk");
        let url = Url::parse(&format!("{base}/bad.apk?token=querysecret")).unwrap();
        let err = download_apk_from_url_inner(url, &dest, 10).await.unwrap_err();
        srv.abort();

        assert!(err.contains("200"), "err={err}");
        assert!(err.contains("text/html"), "err={err}");
        assert!(err.contains(&html.len().to_string()), "err={err}");
        assert!(!err.contains("querysecret"), "query secret leaked: {err}");
        assert!(!err.contains("abc123secret"), "snippet secret leaked: {err}");
        assert!(!dest.exists());
        assert_eq!(hits.load(Ordering::SeqCst), 1);
        assert!(no_part_files(tmp.path()));
    }

    #[tokio::test]
    async fn download_apk_rejects_git_lfs_pointer() {
        let lfs = b"version https://git-lfs.github.com/spec/v1\noid sha256:0000000000000000000000000000000000000000000000000000000000000000\nsize 123456\n".to_vec();
        let body = lfs.clone();
        let (base, _hits, srv) = spawn_server(move |_| {
            let hdr = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                body.len()
            );
            (hdr, body.clone())
        })
        .await;

        let tmp = TempDir::new().unwrap();
        let dest = tmp.path().join("lfs.apk");
        let url = Url::parse(&format!("{base}/lfs.apk")).unwrap();
        let err = download_apk_from_url_inner(url, &dest, 10).await.unwrap_err();
        srv.abort();

        assert!(err.contains("Git LFS"), "err={err}");
        assert!(!dest.exists());
        assert!(no_part_files(tmp.path()));
    }

    #[tokio::test]
    async fn download_apk_rejects_truncated_zip_and_cleans_part() {
        let apk_bytes = build_zip(&[("AndroidManifest.xml", &[0x42u8; 256])]);
        let declared = apk_bytes.len();
        let truncated = apk_bytes[..40].to_vec();
        let (base, hits, srv) = spawn_server(move |_| {
            let hdr = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Length: {declared}\r\nConnection: close\r\n\r\n"
            );
            (hdr, truncated.clone())
        })
        .await;

        let tmp = TempDir::new().unwrap();
        let dest = tmp.path().join("trunc.apk");
        let url = Url::parse(&format!("{base}/trunc.apk")).unwrap();
        let err = download_apk_from_url_inner(url, &dest, 10).await.unwrap_err();
        srv.abort();

        assert!(
            err.contains("truncado")
                || err.contains("incompleto")
                || (err.contains("bytes: 40") && err.contains("Content-Length: 152")),
            "err={err}"
        );
        assert_eq!(hits.load(Ordering::SeqCst), 3);
        assert!(!dest.exists());
        assert!(no_part_files(tmp.path()));
    }

    #[tokio::test]
    async fn download_apk_rejects_zip_without_apk_entries() {
        let zip_bytes = build_zip(&[("README.txt", b"not an apk")]);
        let body = zip_bytes.clone();
        let (base, _hits, srv) = spawn_server(move |_| {
            let hdr = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: application/zip\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                body.len()
            );
            (hdr, body.clone())
        })
        .await;

        let tmp = TempDir::new().unwrap();
        let dest = tmp.path().join("not_apk.apk");
        let url = Url::parse(&format!("{base}/not_apk.apk")).unwrap();
        let err = download_apk_from_url_inner(url, &dest, 10).await.unwrap_err();
        srv.abort();

        assert!(err.contains("AndroidManifest.xml"), "err={err}");
        assert!(!dest.exists());
        assert!(no_part_files(tmp.path()));
    }

    #[tokio::test]
    async fn download_apk_retries_502_then_200_succeeds() {
        let apk_bytes = build_zip(&[("AndroidManifest.xml", b"ok-manifest")]);
        let expected_sha = hex::encode(Sha256::digest(&apk_bytes));
        let body = apk_bytes.clone();
        let (base, hits, srv) = spawn_server(move |attempt| {
            if attempt == 0 {
                let b = b"Bad Gateway".to_vec();
                let hdr = format!(
                    "HTTP/1.1 502 Bad Gateway\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    b.len()
                );
                (hdr, b)
            } else {
                let hdr = format!(
                    "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.android.package-archive\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                    body.len()
                );
                (hdr, body.clone())
            }
        })
        .await;

        let tmp = TempDir::new().unwrap();
        let dest = tmp.path().join("retry.apk");
        let url = Url::parse(&format!("{base}/retry.apk")).unwrap();
        let got_sha = download_apk_from_url_inner(url, &dest, 10).await.unwrap();
        srv.abort();

        assert_eq!(got_sha, expected_sha);
        assert_eq!(hits.load(Ordering::SeqCst), 2);
        assert!(dest.is_file());
        assert!(no_part_files(tmp.path()));
    }

    #[tokio::test]
    async fn download_apk_404_fails_immediately_with_sanitized_url() {
        let (base, hits, srv) = spawn_server(move |_| {
            let b = b"Not Found".to_vec();
            let hdr = format!(
                "HTTP/1.1 404 Not Found\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                b.len()
            );
            (hdr, b)
        })
        .await;

        let tmp = TempDir::new().unwrap();
        let dest = tmp.path().join("missing.apk");
        let url = Url::parse(&format!("{base}/missing.apk?token=supersecret123")).unwrap();
        let err = download_apk_from_url_inner(url, &dest, 10).await.unwrap_err();
        srv.abort();

        assert_eq!(hits.load(Ordering::SeqCst), 1);
        assert!(err.contains("404"), "err={err}");
        assert!(err.contains("text/plain"), "err={err}");
        assert!(err.contains("/missing.apk"), "err={err}");
        assert!(!err.contains("supersecret123"), "query leaked: {err}");
        assert!(!dest.exists());
        assert!(no_part_files(tmp.path()));
    }

    #[test]
    fn dedup_extensions_prefers_higher_version_and_skips_empty_pkg() {
        let make = |pkg: &str, vc: i64, apk: &str| RepoExtension {
            name: pkg.into(),
            pkg_name: pkg.into(),
            apk_url: apk.into(),
            icon_url: String::new(),
            version_name: format!("1.0.{vc}"),
            version_code: vc,
            lang: "en".into(),
            is_nsfw: false,
            is_private: false,
            repo_url: "https://example.com".into(),
            repo_name: "Test".into(),
            media_type: "manga".into(),
            sources: Vec::new(),
        };
        let deduped = dedup_extensions(vec![
            make("  ", 99, "https://example.com/empty.apk"),
            make("com.a", 1, "https://example.com/a1.apk"),
            make("com.b", 2, ""),
            make("com.a", 3, "https://example.com/a3.apk"),
            make("com.b", 2, "https://example.com/b2.apk"),
        ]);
        assert_eq!(deduped.len(), 2);
        assert_eq!(deduped[0].pkg_name, "com.a");
        assert_eq!(deduped[0].version_code, 3);
        assert_eq!(deduped[1].pkg_name, "com.b");
        assert_eq!(deduped[1].apk_url, "https://example.com/b2.apk");
    }

    #[test]
    fn validate_repo_url_preserves_percent_encoding_and_rejects_invalid() {
        let encoded = "https://example.com/repo%20name/caf%C3%A9/index.min.json?v=1&lang=pt%2DBR";
        let ok = validate_repo_url(encoded).unwrap();
        assert!(ok.as_str().contains("repo%20name"), "percent-encoding must not be double-encoded or dropped: {ok}");
        assert!(ok.as_str().contains("caf%C3%A9"), "%C3%A9 must be preserved verbatim: {ok}");
        assert!(!ok.as_str().contains("%2520"), "must never double-encode %20: {ok}");
        assert!(!ok.as_str().contains("%25C3"), "must never double-encode %C3%A9: {ok}");

        let uni = "https://example.com/catálogo/extensões/index.pb?tag=日本語";
        let ok_uni = validate_repo_url(uni).unwrap();
        assert_eq!(ok_uni.scheme(), "https");

        let long_path = format!("https://example.com/{}/index.min.json", "a".repeat(512));
        assert!(validate_repo_url(&long_path).is_ok());

        assert!(validate_repo_url("").is_err());
        assert!(validate_repo_url("http://insecure.example.com/index.pb").is_err());
        assert!(validate_repo_url("https://example.com/with space/index.pb").is_err());
        assert!(validate_repo_url("https://example.com/a\tb/index.pb").is_err());
        assert!(validate_repo_url("https://example.com/a\rb/index.pb").is_err());
        assert!(validate_repo_url("https://example.com/a\nb/index.pb").is_err());
        assert!(validate_repo_url("https://example.com/a\x00b/index.pb").is_err());
        assert!(validate_repo_url("https://example.com/a\x7fb/index.pb").is_err());
        assert!(validate_repo_url("https://user:pass@example.com/index.pb").is_err());
        assert!(validate_repo_url("javascript:alert(1)").is_err());

        assert_eq!(first_non_ws(b"\xEF\xBB\xBF  [{\""), Some(b'['));
        assert_eq!(parse_novel_version_code("1.2"), 1_002_000);
        assert_eq!(parse_novel_version_code("1.2.0"), 1_002_000);
        assert_eq!(parse_novel_version_code("v1.2.3-beta"), 1_002_003);

        let with_creds = Url::parse("https://user:secretpass@example.com/repo/index.pb?token=topsecret").unwrap();
        let sanitized = sanitize_url_for_error(&with_creds);
        assert!(!sanitized.contains("secretpass"), "password leaked: {sanitized}");
        assert!(!sanitized.contains("topsecret"), "token leaked: {sanitized}");
        assert_eq!(sanitized, "https://example.com/repo/index.pb");

        let snippet = redact_snippet_secrets(
            "secret=S1 sig=S2 auth=S3 token=S4 api_key=S5 api_hash=S6 password=S7 senha=S8 cookie=S9 Authorization: Basic S10 Bearer S11",
        );
        for leaked in ["S1", "S2", "S3", "S4", "S5", "S6", "S7", "S8", "S9", "S10", "S11"] {
            assert!(!snippet.contains(leaked), "snippet leaked {leaked}: {snippet}");
        }
    }

    #[tokio::test]
    async fn repo_redirect_policy_blocks_remote_http_downgrade_and_credentials() {
        let https_ok = Url::parse("https://cdn.example.invalid/index.pb").unwrap();
        assert!(validate_redirect_target(&https_ok).is_ok());
        let loopback_ok = Url::parse("http://127.0.0.1:8080/index.pb").unwrap();
        assert!(validate_redirect_target(&loopback_ok).is_ok());
        let ipv6_loopback_ok = Url::parse("http://[::1]:8080/index.pb").unwrap();
        assert!(validate_redirect_target(&ipv6_loopback_ok).is_ok());

        let downgrade = Url::parse("http://remote.example.invalid/evil.pb").unwrap();
        assert!(validate_redirect_target(&downgrade).is_err());
        let creds = Url::parse("https://user:pass@cdn.example.invalid/index.pb").unwrap();
        assert!(validate_redirect_target(&creds).is_err());
        let file_url = Url::parse("file:///etc/passwd").unwrap();
        assert!(validate_redirect_target(&file_url).is_err());

        // End-to-end redirect test against a local loopback server redirecting to remote HTTP
        use std::io::{Read, Write};
        use std::net::TcpListener;
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind loopback");
        let port = listener.local_addr().unwrap().port();
        let handle = std::thread::spawn(move || {
            if let Ok((mut stream, _)) = listener.accept() {
                let mut buf = [0u8; 1024];
                let _ = stream.read(&mut buf);
                let _ = stream.write_all(
                    b"HTTP/1.1 302 Found\r\nLocation: http://remote.example.invalid/evil.pb\r\nContent-Length: 0\r\nConnection: close\r\n\r\n",
                );
            }
        });
        let client = reqwest::Client::builder()
            .redirect(repo_redirect_policy())
            .timeout(Duration::from_secs(5))
            .build()
            .unwrap();
        let target = Url::parse(&format!("http://127.0.0.1:{port}/repo.json")).unwrap();
        let err = client.get(target).send().await.expect_err("redirect to remote http must fail");
        let msg = format!("{err:?}");
        assert!(
            msg.contains("Redirecionamento bloqueado"),
            "expected redirect policy rejection, got: {msg}"
        );
        let _ = handle.join();
    }

    #[test]
    fn compute_novel_source_id_matches_android_md5_parity() {
        // Verify pure-Rust RFC 1321 MD5 golden vectors
        assert_eq!(hex::encode(md5_digest(b"")), "d41d8cd98f00b204e9800998ecf8427e");
        assert_eq!(hex::encode(md5_digest(b"abc")), "900150983cd24fb0d6963f7d28e17f72");

        // Exact parity with Android NovelSourceWrapper.generateId(pluginId, lang):
        // MD5("novel:{pluginId}:{lang}") first 8 bytes big-endian & Long.MAX_VALUE
        let id_pt = compute_novel_source_id("centralnovel", "Português");
        assert!(id_pt > 0);
        let digest = md5_digest("novel:centralnovel:Português".as_bytes());
        let expected = i64::from_be_bytes(digest[..8].try_into().unwrap()) & i64::MAX;
        assert_eq!(id_pt, expected);

        // Must NOT trim or strip bidi marks before hashing so Arabic matches Android verbatim
        let raw_ar = "\u{200e}العربية";
        let id_ar_raw = compute_novel_source_id("ar_site", raw_ar);
        let id_ar_clean = compute_novel_source_id("ar_site", "العربية");
        assert_ne!(id_ar_raw, id_ar_clean);
        let ar_digest = md5_digest(format!("novel:ar_site:{raw_ar}").as_bytes());
        assert_eq!(
            id_ar_raw,
            i64::from_be_bytes(ar_digest[..8].try_into().unwrap()) & i64::MAX
        );
    }

    #[test]
    fn canonicalize_lang_handles_novel_display_names_and_bidi() {
        assert_eq!(canonicalize_lang("Português"), "pt-BR");
        assert_eq!(canonicalize_lang("portugues"), "pt-BR");
        assert_eq!(canonicalize_lang("Portuguese"), "pt-BR");
        assert_eq!(canonicalize_lang("pt-brasil"), "pt-BR");
        assert_eq!(canonicalize_lang("English"), "en");
        assert_eq!(canonicalize_lang("Español"), "es");
        assert_eq!(canonicalize_lang("Français"), "fr");
        assert_eq!(canonicalize_lang("Русский"), "ru");
        assert_eq!(canonicalize_lang("Bahasa Indonesia"), "id");
        assert_eq!(canonicalize_lang("日本語"), "ja");
        assert_eq!(canonicalize_lang("조선말, 한국어"), "ko");
        assert_eq!(canonicalize_lang("한국어"), "ko");
        assert_eq!(canonicalize_lang("中文, 汉语, 漢語"), "zh");
        assert_eq!(canonicalize_lang("中文"), "zh");
        assert_eq!(canonicalize_lang("Tiếng Việt"), "vi");
        assert_eq!(canonicalize_lang("Türkçe"), "tr");
        assert_eq!(canonicalize_lang("Polski"), "pl");
        assert_eq!(canonicalize_lang("Українська"), "uk");
        assert_eq!(canonicalize_lang("ไทย"), "th");
        assert_eq!(canonicalize_lang("বাংলা"), "bn");
        assert_eq!(canonicalize_lang("\u{200e}العربية"), "ar");
        assert_eq!(canonicalize_lang("\u{200f}العربية"), "ar");
        assert_eq!(canonicalize_lang("zh-CN"), "zh-CN");
        assert_eq!(canonicalize_lang("pt-PT"), "pt-PT");
        assert_eq!(canonicalize_lang("in"), "id");
        assert_eq!(canonicalize_lang("multi"), "all");
    }

    #[test]
    fn novel_pb_index_decodes_raw_gzip_and_edge_case_name_lengths() {
        use flate2::write::GzEncoder;
        use flate2::Compression;

        let make_index = |name: String, schema: &str, count: i32| NovelPbIndex {
            name,
            short_name: "NoxNovels".into(),
            website: "https://example.com".into(),
            schema_version: schema.into(),
            source_commit: "abc123".into(),
            plugin_count: count,
            plugins: vec![
                NovelPbPlugin {
                    id: "centralnovel".into(),
                    name: "Central Novel".into(),
                    version: "1.0.9".into(),
                    lang: "Português".into(),
                    site: "https://centralnovel.com".into(),
                    script_url: "https://cdn.example.com/centralnovel-old.js".into(),
                    icon_url: "https://cdn.example.com/centralnovel.png".into(),
                    custom_js_url: Some("https://cdn.example.com/extra.js".into()),
                    custom_css_url: Some("https://cdn.example.com/extra.css".into()),
                },
                NovelPbPlugin {
                    id: "centralnovel".into(),
                    name: "Central Novel".into(),
                    version: "1.0.10".into(),
                    lang: "Português".into(),
                    site: "https://centralnovel.com".into(),
                    script_url: "https://cdn.example.com/centralnovel.js".into(),
                    icon_url: "javascript:alert(1)".into(),
                    custom_js_url: None,
                    custom_css_url: None,
                },
                NovelPbPlugin {
                    id: "ar_site".into(),
                    name: "Arabic Site".into(),
                    version: "2.0.0".into(),
                    lang: "\u{200e}العربية".into(),
                    site: "https://ar.example.com".into(),
                    script_url: "https://cdn.example.com/ar.js".into(),
                    icon_url: String::new(),
                    custom_js_url: None,
                    custom_css_url: None,
                },
            ],
        };

        // Raw decode + dedup keeping highest semver + raw_lang MD5 parity
        let raw_bytes = make_index("Nox Novels".into(), "1.0.0", 3).encode_to_vec();
        let cat = try_decode_novel_pb(&raw_bytes, "https://example.com/index.pb", false)
            .expect("must detect novel pb")
            .expect("must decode cleanly");
        assert_eq!(cat.media_type, "novel");
        assert_eq!(cat.signing_key, "NOVEL_REPO");
        assert_eq!(cat.format, "index.pb (Light Novel Protobuf v1)");
        assert_eq!(cat.extension_count, 2);
        let cn = cat.extensions.iter().find(|e| e.pkg_name == "novel.centralnovel").unwrap();
        assert_eq!(cn.version_name, "1.0.10");
        assert_eq!(cn.lang, "pt-BR");
        assert_eq!(cn.icon_url, ""); // unsafe javascript: stripped
        assert_eq!(cn.sources[0].id, compute_novel_source_id("centralnovel", "Português").to_string());
        let ar = cat.extensions.iter().find(|e| e.pkg_name == "novel.ar_site").unwrap();
        assert_eq!(ar.lang, "ar");
        assert_eq!(ar.sources[0].id, compute_novel_source_id("ar_site", "\u{200e}العربية").to_string());

        // GZIP flag reported in format
        let mut enc = GzEncoder::new(Vec::new(), Compression::default());
        enc.write_all(&raw_bytes).unwrap();
        let gz_bytes = enc.finish().unwrap();
        let dec = maybe_decompress_gzip(&gz_bytes).unwrap();
        let gz_cat = try_decode_novel_pb(&dec, "https://example.com/index.pb", true)
            .expect("must detect")
            .expect("must decode");
        assert_eq!(gz_cat.format, "index.pb (Light Novel Protobuf GZIP v1)");

        // name.len() == 60 (byte[1] = 0x3C = '<') and name.len() == 91 (byte[1] = 0x5B = '[')
        for len in [60usize, 91usize] {
            let pb = make_index("A".repeat(len), "1.0.0", 3).encode_to_vec();
            assert_eq!(pb[0], 0x0a);
            assert_eq!(pb[1], len as u8);
            assert!(try_decode_novel_pb(&pb, "https://example.com/index.pb", false)
                .expect("must detect despite leading 0x0a + '<'/'['")
                .is_ok());
        }

        // Truncated plugin_count mismatch rejected
        let bad_count = make_index("Nox".into(), "1.0.0", 10).encode_to_vec();
        let err = try_decode_novel_pb(&bad_count, "https://example.com/index.pb", false)
            .expect("must detect")
            .unwrap_err();
        assert!(err.contains("mismatch"), "unexpected error: {err}");

        // Unsupported schema version 2.0.0 rejected
        let bad_schema = make_index("Nox".into(), "2.0.0", 3).encode_to_vec();
        let err = try_decode_novel_pb(&bad_schema, "https://example.com/index.pb", false)
            .expect("must detect")
            .unwrap_err();
        assert!(err.contains("Unsupported"), "unexpected error: {err}");

        // HTML error page is NOT mistaken for NovelPbIndex
        let html = b"<!DOCTYPE html><html><body>404</body></html>";
        assert!(try_decode_novel_pb(html, "https://example.com/index.pb", false).is_none());

        // NovelPluginJson accepts optional customJS/customCSS and handles empty catalog detection
        let json = br#"[{"id":"demo","name":"Demo","site":"https://demo.example","lang":"Portugu\u00eas","version":"1.2.3","url":"https://cdn.example/demo.js","iconUrl":"","customJS":"https://cdn.example/c.js","customCSS":"https://cdn.example/c.css"}]"#;
        let parsed: Vec<NovelPluginJson> = serde_json::from_slice(json).unwrap();
        assert_eq!(parsed.len(), 1);
        assert_eq!(parsed[0].custom_js.as_deref(), Some("https://cdn.example/c.js"));
        assert_eq!(parsed[0].custom_css.as_deref(), Some("https://cdn.example/c.css"));
        assert!(is_novel_repo_url("https://raw.githubusercontent.com/ProjectNox-org/novel-fonte-extensoes/main/index.pb"));
    }
}
