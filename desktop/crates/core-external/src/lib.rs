//! Clean-room external audiovisual ecosystem adapters for Project Nox Desktop (Ponto 7):
//! - Stremio Addon Protocol HTTP client (shared with Nuvio HTTP add-ons)
//! - Nuvio JS plugin repository parser & static safety validator (zero Node.js required)
//! - CloudStream `.cs3` repository parser & ZIP Slip/native-lib validator (zero GPL-3.0 code)

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::io::Read;
use std::path::Path;
use thiserror::Error;
use url::Url;

pub mod debrid;

pub const MAX_MANIFEST_BYTES: usize = 10 * 1024 * 1024;
pub const MAX_PLUGIN_BYTES: u64 = 32 * 1024 * 1024;
pub const ANIME_NAMESPACE_BIT: u64 = 1u64 << 63;

#[derive(Debug, Error)]
pub enum ExternalError {
    #[error("Invalid URL: {0}")]
    InvalidUrl(String),
    #[error("HTTP error: {0}")]
    Http(#[from] reqwest::Error),
    #[error("JSON error: {0}")]
    Json(#[from] serde_json::Error),
    #[error("IO error: {0}")]
    Io(#[from] std::io::Error),
    #[error("ZIP error: {0}")]
    Zip(#[from] zip::result::ZipError),
    #[error("Security policy violation: {0}")]
    Policy(String),
    #[error("Format detection failed")]
    UnknownFormat,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ExternalRepoFormat {
    Aniyomi,
    Stremio,
    NuvioJs,
    Cloudstream,
}

impl ExternalRepoFormat {
    pub fn id(&self) -> &'static str {
        match self {
            ExternalRepoFormat::Aniyomi => "aniyomi",
            ExternalRepoFormat::Stremio => "stremio",
            ExternalRepoFormat::NuvioJs => "nuvio_js",
            ExternalRepoFormat::Cloudstream => "cloudstream",
        }
    }

    pub fn badge_label(&self) -> &'static str {
        match self {
            ExternalRepoFormat::Aniyomi => "Aniyomi",
            ExternalRepoFormat::Stremio => "Stremio",
            ExternalRepoFormat::NuvioJs => "Nuvio JS",
            ExternalRepoFormat::Cloudstream => "CloudStream",
        }
    }
}

/// Pure-Rust RFC 1321 MD5 digest used exclusively for deterministic non-cryptographic source ID
/// parity with Android `ExternalSourceId.compute` (`PC-R26-02`). Never used for security or signing.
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
            m[i] = u32::from_le_bytes([chunk[i * 4], chunk[i * 4 + 1], chunk[i * 4 + 2], chunk[i * 4 + 3]]);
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

/// Deterministic 64-bit anime-namespaced source ID matching Android `ExternalSourceId.compute` (MD5).
pub fn compute_external_source_id(format: ExternalRepoFormat, raw_key: &str) -> i64 {
    let namespaced = format!("{}:{}", format.id(), raw_key.trim().to_lowercase());
    let digest = md5_digest(namespaced.as_bytes());
    let mut acc: u64 = 0;
    for b in &digest[..8] {
        acc = (acc << 8) | (*b as u64);
    }
    (acc | ANIME_NAMESPACE_BIT) as i64
}

/// Legacy pre-R26.1 SHA-256 source ID retained solely for lossless migration and alias lookup.
pub fn compute_legacy_sha256_external_source_id(format: ExternalRepoFormat, raw_key: &str) -> i64 {
    let namespaced = format!("{}:{}", format.id(), raw_key.trim().to_lowercase());
    let digest = Sha256::digest(namespaced.as_bytes());
    let mut acc: u64 = 0;
    for b in &digest[..8] {
        acc = (acc << 8) | (*b as u64);
    }
    (acc | ANIME_NAMESPACE_BIT) as i64
}

pub fn validate_external_url(raw: &str) -> Result<String, ExternalError> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err(ExternalError::InvalidUrl("Empty URL".into()));
    }
    let normalized = if trimmed.to_ascii_lowercase().starts_with("stremio://") {
        format!("https://{}", &trimmed["stremio://".len()..])
    } else {
        trimmed.to_string()
    };
    let parsed = Url::parse(&normalized).map_err(|e| ExternalError::InvalidUrl(e.to_string()))?;
    let host = parsed.host_str().unwrap_or("").to_lowercase();
    if host.is_empty() {
        return Err(ExternalError::InvalidUrl("Missing host".into()));
    }
    let is_loopback = host == "127.0.0.1" || host == "localhost" || host == "::1" || host == "[::1]";
    let scheme = parsed.scheme().to_lowercase();
    if scheme != "https" && !(scheme == "http" && is_loopback) {
        return Err(ExternalError::Policy(
            "Only HTTPS URLs permitted (HTTP allowed only for loopback tests)".into(),
        ));
    }
    Ok(normalized)
}

pub fn is_html_or_xml(bytes: &[u8]) -> bool {
    bytes
        .iter()
        .copied()
        .find(|b| !b.is_ascii_whitespace())
        .map(|b| b == b'<')
        .unwrap_or(false)
}

pub fn detect_repo_format(url: &str, body: &str) -> Result<Option<ExternalRepoFormat>, ExternalError> {
    let trimmed = body.trim_start();
    if trimmed.starts_with('<') {
        return Err(ExternalError::Policy(
            "Received HTML/XML instead of a valid JSON manifest".into(),
        ));
    }
    let lu = url.to_lowercase();
    let lb = trimmed.to_lowercase();
    if trimmed.starts_with('{') && lb.contains("\"pluginlists\"") {
        return Ok(Some(ExternalRepoFormat::Cloudstream));
    }
    if trimmed.starts_with('[') && lb.contains(".cs3") && lb.contains("\"internalname\"") {
        return Ok(Some(ExternalRepoFormat::Cloudstream));
    }
    // Check Nuvio JS before Stremio because real Nuvio JS repos also end in `/manifest.json`.
    let has_stremio_resources = lb.contains("\"resources\"");
    let has_nuvio_container =
        lb.contains("\"providers\"") || lb.contains("\"scrapers\"") || lb.contains("\"plugins\"");
    let has_nuvio_script_hint =
        lb.contains(".js") || lb.contains("\"scripturl\"") || lb.contains("\"filename\"");
    if trimmed.starts_with('{')
        && has_nuvio_container
        && (has_nuvio_script_hint || lb.contains("\"scrapers\""))
        && !has_stremio_resources
    {
        return Ok(Some(ExternalRepoFormat::NuvioJs));
    }
    if trimmed.starts_with('{')
        && has_stremio_resources
        && lb.contains("\"types\"")
        && lb.contains("\"id\"")
        && !lb.contains("\"scrapers\"")
        && (lu.ends_with("/manifest.json") || lb.contains("\"catalogs\"") || lb.contains("\"idprefixes\""))
    {
        return Ok(Some(ExternalRepoFormat::Stremio));
    }
    if lu.ends_with("index.min.json") || lu.ends_with("index.pb") {
        return Ok(Some(ExternalRepoFormat::Aniyomi));
    }
    Ok(None)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StremioCatalog {
    pub r#type: String,
    pub id: String,
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub supports_search: bool,
    #[serde(default)]
    pub extra_required: Vec<String>,
    #[serde(default)]
    pub extra_supported: Vec<String>,
    #[serde(default)]
    pub genres: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StremioResourceSpec {
    pub name: String,
    #[serde(default)]
    pub types: Vec<String>,
    #[serde(default)]
    pub id_prefixes: Vec<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StremioSubtitle {
    pub id: String,
    pub url: String,
    pub lang: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StremioManifestSummary {
    pub id: String,
    pub version: String,
    pub name: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub types: Vec<String>,
    #[serde(default)]
    pub id_prefixes: Vec<String>,
    #[serde(default)]
    pub resources: Vec<StremioResourceSpec>,
    #[serde(default)]
    pub catalogs: Vec<StremioCatalog>,
    pub manifest_url: String,
    pub source_id: i64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StremioStream {
    #[serde(default)]
    pub name: String,
    pub title: String,
    #[serde(default)]
    pub description: String,
    pub url: String,
    pub headers: HashMap<String, String>,
    #[serde(default)]
    pub info_hash: Option<String>,
    #[serde(default)]
    pub file_idx: Option<u32>,
    #[serde(default)]
    pub filename: Option<String>,
    #[serde(default)]
    pub video_size: Option<u64>,
    #[serde(default)]
    pub binge_group: Option<String>,
    #[serde(default)]
    pub yt_id: Option<String>,
    #[serde(default)]
    pub external_url: Option<String>,
    #[serde(default)]
    pub subtitles: Vec<StremioSubtitle>,
    pub is_torrent_info_hash: bool,
    pub unsupported_reason: Option<String>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ExternalRepoPluginEntry {
    pub id: String,
    pub repo_id: String,
    pub format: String,
    pub internal_name: String,
    pub name: String,
    pub version: String,
    pub url: String,
    #[serde(default)]
    pub icon_url: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub language: String,
    #[serde(default)]
    pub tv_types: Vec<String>,
    #[serde(default)]
    pub authors: Vec<String>,
    #[serde(default)]
    pub file_hash: String,
    #[serde(default)]
    pub file_size: u64,
    #[serde(default)]
    pub status: i64,
    #[serde(default)]
    pub is_nsfw: bool,
    pub source_id: i64,
}

/// Normalizes plugin `fileHash` values (such as `lietrepo`'s `"sha256-<64-hex>"`) to bare lowercase hex.
pub fn normalize_sha256_hex(raw: &str) -> String {
    let trimmed = raw.trim().to_ascii_lowercase();
    trimmed
        .strip_prefix("sha256-")
        .or_else(|| trimmed.strip_prefix("sha256:"))
        .unwrap_or(&trimmed)
        .trim()
        .to_string()
}

pub fn encode_path_segment(raw: &str) -> String {
    let mut out = String::with_capacity(raw.len());
    for b in raw.bytes() {
        let safe = b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~' | b':');
        if safe {
            out.push(b as char);
        } else {
            out.push('%');
            const HEX: &[u8; 16] = b"0123456789ABCDEF";
            out.push(HEX[(b >> 4) as usize] as char);
            out.push(HEX[(b & 0x0f) as usize] as char);
        }
    }
    out
}

fn base64_encode_bytes(data: &[u8]) -> String {
    const TABLE: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut out = String::with_capacity((data.len() + 2) / 3 * 4);
    let mut i = 0;
    while i < data.len() {
        let b0 = data[i] as u32;
        let b1 = if i + 1 < data.len() { data[i + 1] as u32 } else { 0 };
        let b2 = if i + 2 < data.len() { data[i + 2] as u32 } else { 0 };
        let n = (b0 << 16) | (b1 << 8) | b2;
        out.push(TABLE[((n >> 18) & 0x3f) as usize] as char);
        out.push(TABLE[((n >> 12) & 0x3f) as usize] as char);
        out.push(if i + 1 < data.len() { TABLE[((n >> 6) & 0x3f) as usize] as char } else { '=' });
        out.push(if i + 2 < data.len() { TABLE[(n & 0x3f) as usize] as char } else { '=' });
        i += 3;
    }
    out
}

/// Checks whether a Stremio addon manifest advertises support for `(resource, content_type, id)`.
pub fn is_resource_supported(
    manifest: &StremioManifestSummary,
    resource: &str,
    content_type: &str,
    id: Option<&str>,
) -> bool {
    let spec = manifest.resources.iter().find(|r| r.name.eq_ignore_ascii_case(resource));
    let Some(r) = spec else {
        return false;
    };
    let types = if r.types.is_empty() { &manifest.types } else { &r.types };
    if !types.is_empty() && !types.iter().any(|t| t.eq_ignore_ascii_case(content_type)) {
        return false;
    }
    if let Some(item_id) = id.filter(|s| !s.is_empty()) {
        let prefixes = if r.id_prefixes.is_empty() { &manifest.id_prefixes } else { &r.id_prefixes };
        if !prefixes.is_empty() && !prefixes.iter().any(|p| item_id.starts_with(p)) {
            return false;
        }
    }
    true
}

/// Canonicalize Stremio addon manifest URL for deduplication (lowercase scheme/host,
/// `stremio://` -> `https://`, preserve `/:config?/` segments, ensure `/manifest.json`).
pub fn canonicalize_stremio_url(raw: &str) -> Result<String, ExternalError> {
    let valid = validate_external_url(raw)?;
    let mut parsed = Url::parse(&valid).map_err(|e| ExternalError::InvalidUrl(e.to_string()))?;
    let trimmed_path = parsed.path().trim_end_matches('/').to_string();
    let final_path = if trimmed_path.to_ascii_lowercase().ends_with("/manifest.json") {
        trimmed_path
    } else {
        format!("{trimmed_path}/manifest.json")
    };
    parsed.set_path(&final_path);
    Ok(parsed.to_string())
}

pub fn parse_stremio_manifest(manifest_url: &str, body: &str) -> Result<StremioManifestSummary, ExternalError> {
    let v: serde_json::Value = serde_json::from_str(body)?;
    let id = v.get("id").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
    let name = v.get("name").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
    let version = v.get("version").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
    if id.is_empty() || name.is_empty() || version.is_empty() {
        return Err(ExternalError::Policy("Stremio manifest missing id/name/version".into()));
    }
    let types: Vec<String> = v
        .get("types")
        .and_then(|x| x.as_array())
        .map(|a| a.iter().filter_map(|i| i.as_str().map(str::to_string)).collect())
        .unwrap_or_default();
    let id_prefixes: Vec<String> = v
        .get("idPrefixes")
        .and_then(|x| x.as_array())
        .map(|a| a.iter().filter_map(|i| i.as_str().map(str::to_string)).collect())
        .unwrap_or_default();
    let resources: Vec<StremioResourceSpec> = v
        .get("resources")
        .and_then(|x| x.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|el| {
                    if let Some(s) = el.as_str() {
                        Some(StremioResourceSpec {
                            name: s.to_string(),
                            types: types.clone(),
                            id_prefixes: id_prefixes.clone(),
                        })
                    } else if let Some(obj) = el.as_object() {
                        let rname = obj.get("name")?.as_str()?.to_string();
                        let rtypes = obj
                            .get("types")
                            .and_then(|x| x.as_array())
                            .map(|arr| arr.iter().filter_map(|i| i.as_str().map(str::to_string)).collect::<Vec<_>>())
                            .filter(|vv| !vv.is_empty())
                            .unwrap_or_else(|| types.clone());
                        let rpref = obj
                            .get("idPrefixes")
                            .and_then(|x| x.as_array())
                            .map(|arr| arr.iter().filter_map(|i| i.as_str().map(str::to_string)).collect::<Vec<_>>())
                            .filter(|vv| !vv.is_empty())
                            .unwrap_or_else(|| id_prefixes.clone());
                        Some(StremioResourceSpec { name: rname, types: rtypes, id_prefixes: rpref })
                    } else {
                        None
                    }
                })
                .collect()
        })
        .unwrap_or_default();
    let catalogs = v
        .get("catalogs")
        .and_then(|x| x.as_array())
        .map(|a| {
            a.iter()
                .filter_map(|c| {
                    let extras = c.get("extra").and_then(|x| x.as_array());
                    let mut extra_required = Vec::new();
                    let mut extra_supported = Vec::new();
                    let mut genres = Vec::new();
                    let mut supports_search = false;
                    if let Some(earr) = extras {
                        for e in earr {
                            if let Some(en) = e.get("name").and_then(|x| x.as_str()) {
                                extra_supported.push(en.to_string());
                                if en.eq_ignore_ascii_case("search") {
                                    supports_search = true;
                                }
                                if e.get("isRequired").and_then(|x| x.as_bool()) == Some(true) {
                                    extra_required.push(en.to_string());
                                }
                                if en.eq_ignore_ascii_case("genre") {
                                    if let Some(opts) = e.get("options").and_then(|x| x.as_array()) {
                                        for opt in opts {
                                            if let Some(os) = opt.as_str().map(str::trim).filter(|s| !s.is_empty()) {
                                                if !genres.iter().any(|g| g == os) {
                                                    genres.push(os.to_string());
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if let Some(gs) = c.get("genres").and_then(|x| x.as_array()) {
                        for g in gs {
                            if let Some(gs_str) = g.as_str().map(str::trim).filter(|s| !s.is_empty()) {
                                if !genres.iter().any(|x| x == gs_str) {
                                    genres.push(gs_str.to_string());
                                }
                            }
                        }
                    }
                    if let Some(es) = c.get("extraSupported").and_then(|x| x.as_array()) {
                        for e in es {
                            if let Some(en) = e.as_str() {
                                if !extra_supported.iter().any(|x| x == en) {
                                    extra_supported.push(en.to_string());
                                }
                                if en.eq_ignore_ascii_case("search") {
                                    supports_search = true;
                                }
                            }
                        }
                    }
                    if let Some(er) = c.get("extraRequired").and_then(|x| x.as_array()) {
                        for e in er {
                            if let Some(en) = e.as_str() {
                                if !extra_required.iter().any(|x| x == en) {
                                    extra_required.push(en.to_string());
                                }
                            }
                        }
                    }
                    Some(StremioCatalog {
                        r#type: c.get("type")?.as_str()?.to_string(),
                        id: c.get("id")?.as_str()?.to_string(),
                        name: c.get("name").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                        supports_search,
                        extra_required,
                        extra_supported,
                        genres,
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    Ok(StremioManifestSummary {
        source_id: compute_external_source_id(ExternalRepoFormat::Stremio, &id),
        id,
        version,
        name,
        description: v.get("description").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        types,
        id_prefixes,
        resources,
        catalogs,
        manifest_url: manifest_url.to_string(),
    })
}

/// Static safety gate for Nuvio JS plugins blocking Node.js host/filesystem escape modules.
pub fn validate_nuvio_js_source(source: &str) -> Result<(), ExternalError> {
    if source.len() > 4 * 1024 * 1024 {
        return Err(ExternalError::Policy("JS plugin exceeds 4 MiB limit".into()));
    }
    let lower = source.to_lowercase();
    for forbidden in [
        "require('fs')",
        "require(\"fs\")",
        "require('node:fs')",
        "require(\"node:fs\")",
        "child_process",
        "require('net')",
        "require(\"net\")",
        "require('dgram')",
        "require(\"dgram\")",
        "require('os')",
        "require(\"os\")",
        "require('process')",
        "require(\"process\")",
    ] {
        if lower.contains(forbidden) {
            return Err(ExternalError::Policy(format!(
                "Forbidden host module reference blocked: {forbidden}"
            )));
        }
    }
    Ok(())
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct ValidatedCs3 {
    pub plugin_class_name: String,
    pub version: i64,
    pub has_dex: bool,
    pub has_native_libs: bool,
    pub sha256: String,
}

/// Validates a CloudStream `.cs3` archive against ZIP Slip, entry bombs, missing dex/manifest,
/// and flags native `.so` libraries so the sandbox can block them.
pub fn validate_cs3_archive(path: &Path) -> Result<ValidatedCs3, ExternalError> {
    let bytes = std::fs::read(path)?;
    if bytes.is_empty() || (bytes.len() as u64) > MAX_PLUGIN_BYTES {
        return Err(ExternalError::Policy("CS3 archive size out of bounds".into()));
    }
    let sha256 = hex::encode(Sha256::digest(&bytes));
    let cursor = std::io::Cursor::new(bytes);
    let mut zip = zip::ZipArchive::new(cursor)?;
    if zip.len() > 2000 {
        return Err(ExternalError::Policy("CS3 archive exceeds max entry count".into()));
    }
    let mut has_dex = false;
    let mut has_native_libs = false;
    let mut manifest_text: Option<String> = None;

    for i in 0..zip.len() {
        let mut entry = zip.by_index(i)?;
        let name = entry.name().to_string();
        if name.starts_with('/') || name.contains("..") || name.contains('\\') {
            return Err(ExternalError::Policy(format!("ZIP Slip blocked: {name}")));
        }
        if entry.is_dir() {
            continue;
        }
        let lower = name.to_lowercase();
        if lower == "classes.dex" || (lower.starts_with("classes") && lower.ends_with(".dex")) {
            has_dex = true;
        } else if lower.starts_with("lib/") && lower.ends_with(".so") {
            has_native_libs = true;
        } else if lower == "manifest.json" {
            let mut buf = Vec::new();
            entry.by_ref().take(2 * 1024 * 1024).read_to_end(&mut buf)?;
            manifest_text = Some(String::from_utf8_lossy(&buf).to_string());
        }
    }
    if !has_dex {
        return Err(ExternalError::Policy("CS3 archive missing classes.dex".into()));
    }
    let mtext = manifest_text.ok_or_else(|| ExternalError::Policy("CS3 archive missing manifest.json".into()))?;
    let mv: serde_json::Value = serde_json::from_str(&mtext)?;
    let plugin_class_name = mv
        .get("pluginClassName")
        .and_then(|x| x.as_str())
        .unwrap_or("")
        .trim()
        .to_string();
    if plugin_class_name.is_empty() {
        return Err(ExternalError::Policy("CS3 manifest.json missing pluginClassName".into()));
    }
    let version = mv.get("version").and_then(|x| x.as_i64()).unwrap_or(1);
    Ok(ValidatedCs3 {
        plugin_class_name,
        version,
        has_dex,
        has_native_libs,
        sha256,
    })
}

#[derive(Debug, Default, Clone)]
pub struct Ipv4FirstDnsResolver;

impl reqwest::dns::Resolve for Ipv4FirstDnsResolver {
    fn resolve(&self, name: reqwest::dns::Name) -> reqwest::dns::Resolving {
        let host = name.as_str().to_string();
        Box::pin(async move {
            let iter = tokio::net::lookup_host((host.as_str(), 443))
                .await
                .map_err(|e| -> Box<dyn std::error::Error + Send + Sync> { Box::new(e) })?;
            let mut addrs: Vec<std::net::SocketAddr> = iter.collect();
            addrs.sort_by_key(|a| if a.is_ipv4() { 0 } else { 1 });
            addrs.dedup();
            let it: reqwest::dns::Addrs = Box::new(addrs.into_iter());
            Ok(it)
        })
    }
}

/// Strict-TLS client combining WebPKI + OS native roots and IPv4-first DNS (fixes fresh Win10 VMs
/// on QEMU SLIRP without weakening TLS verification).
pub fn external_http_client(timeout_sec: u64) -> Result<reqwest::Client, ExternalError> {
    Ok(reqwest::Client::builder()
        .dns_resolver(std::sync::Arc::new(Ipv4FirstDnsResolver))
        .timeout(std::time::Duration::from_secs(timeout_sec))
        .connect_timeout(std::time::Duration::from_secs(timeout_sec.min(12)))
        .user_agent("ProjectNox-Desktop/0.4.1")
        .build()?)
}

fn format_ext_reqwest_error(err: &reqwest::Error) -> String {
    let mut parts = vec![err.to_string()];
    let mut src: Option<&(dyn std::error::Error + 'static)> = std::error::Error::source(err);
    while let Some(s) = src {
        let txt = s.to_string();
        if !txt.is_empty() && !parts.iter().any(|p| p == &txt) {
            parts.push(txt);
        }
        src = s.source();
    }
    parts.join(" | causa: ")
}

async fn get_bytes_with_retry(client: &reqwest::Client, url: &str) -> Result<Vec<u8>, ExternalError> {
    let mut last_err = String::new();
    for attempt in 0..3 {
        match client.get(url).send().await {
            Ok(resp) => match resp.error_for_status() {
                Ok(ok_resp) => match ok_resp.bytes().await {
                    Ok(b) => return Ok(b.to_vec()),
                    Err(e) => last_err = format_ext_reqwest_error(&e),
                },
                Err(e) => return Err(ExternalError::Policy(format_ext_reqwest_error(&e))),
            },
            Err(e) => last_err = format_ext_reqwest_error(&e),
        }
        if attempt < 2 {
            tokio::time::sleep(std::time::Duration::from_millis(if attempt == 0 { 250 } else { 700 })).await;
        }
    }
    Err(ExternalError::Policy(format!("HTTP error ({url}): {last_err}")))
}

pub async fn fetch_and_detect_repo(raw_url: &str) -> Result<(String, ExternalRepoFormat, String), ExternalError> {
    let safe = validate_external_url(raw_url)?;
    let client = external_http_client(15)?;
    let bytes = get_bytes_with_retry(&client, &safe).await?;
    if bytes.len() > MAX_MANIFEST_BYTES {
        return Err(ExternalError::Policy("Manifest exceeds 10 MiB limit".into()));
    }
    if is_html_or_xml(&bytes) {
        return Err(ExternalError::Policy("Received HTML/XML instead of JSON".into()));
    }
    let body = String::from_utf8_lossy(&bytes).to_string();
    let fmt = detect_repo_format(&safe, &body)?.ok_or(ExternalError::UnknownFormat)?;
    Ok((safe, fmt, body))
}

fn parse_cloudstream_plugins_json(
    repo_id: &str,
    repo_url: &str,
    body: &str,
) -> Result<Vec<ExternalRepoPluginEntry>, ExternalError> {
    let v: serde_json::Value = serde_json::from_str(body)?;
    let Some(arr) = v.as_array() else {
        return Ok(Vec::new());
    };
    let mut out = Vec::new();
    for el in arr {
        let Some(obj) = el.as_object() else { continue };
        let internal_name = obj.get("internalName").and_then(|x| x.as_str()).unwrap_or("").trim();
        let raw_url = obj.get("url").and_then(|x| x.as_str()).unwrap_or("").trim();
        if internal_name.is_empty() || raw_url.is_empty() {
            continue;
        }
        let Ok(safe_url) = validate_external_url(raw_url) else { continue };
        let name = obj.get("name").and_then(|x| x.as_str()).unwrap_or(internal_name).trim().to_string();
        let version = obj.get("version").map(|x| {
            x.as_i64().map(|n| n.to_string()).or_else(|| x.as_str().map(str::to_string)).unwrap_or_else(|| "1".into())
        }).unwrap_or_else(|| "1".into());
        let icon_url = obj.get("iconUrl").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        let description = obj.get("description").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
        let language = obj.get("language").and_then(|x| x.as_str()).unwrap_or("en").trim().to_string();
        let tv_types: Vec<String> = obj.get("tvTypes")
            .and_then(|x| x.as_array())
            .map(|a| a.iter().filter_map(|i| i.as_str().map(str::to_string)).collect())
            .unwrap_or_default();
        let authors: Vec<String> = obj.get("authors")
            .and_then(|x| x.as_array())
            .map(|a| a.iter().filter_map(|i| i.as_str().map(str::to_string)).collect())
            .unwrap_or_default();
        let file_hash = obj.get("fileHash").and_then(|x| x.as_str()).map(normalize_sha256_hex).unwrap_or_default();
        let file_size = obj.get("fileSize").and_then(|x| x.as_u64()).unwrap_or(0);
        let status = obj.get("status").and_then(|x| x.as_i64()).unwrap_or(1);
        let is_nsfw = tv_types.iter().any(|t| t.eq_ignore_ascii_case("nsfw"));
        let source_id = compute_external_source_id(
            ExternalRepoFormat::Cloudstream,
            &format!("{}:{}", repo_url.to_lowercase(), internal_name),
        );
        out.push(ExternalRepoPluginEntry {
            id: format!("cs3:{repo_id}:{}", internal_name.to_lowercase()),
            repo_id: repo_id.to_string(),
            format: "CloudStream".into(),
            internal_name: internal_name.to_string(),
            name,
            version,
            url: safe_url,
            icon_url,
            description,
            language,
            tv_types,
            authors,
            file_hash,
            file_size,
            status,
            is_nsfw,
            source_id,
        });
    }
    Ok(out)
}

/// Fetches a CloudStream `repo.json` (following `pluginLists[]`) OR a direct `plugins.json` array.
pub async fn fetch_cloudstream_repo_plugins(
    repo_id: &str,
    repo_url: &str,
    prefetched_body: Option<&str>,
) -> Result<(String, Vec<ExternalRepoPluginEntry>), ExternalError> {
    let safe_url = validate_external_url(repo_url)?;
    let client = external_http_client(20)?;
    let body = match prefetched_body {
        Some(b) => b.to_string(),
        None => {
            let bytes = get_bytes_with_retry(&client, &safe_url).await?;
            if bytes.len() > MAX_MANIFEST_BYTES {
                return Err(ExternalError::Policy("CloudStream repo exceeds 10 MiB limit".into()));
            }
            if is_html_or_xml(&bytes) {
                return Err(ExternalError::Policy("Received HTML/XML instead of CloudStream JSON".into()));
            }
            String::from_utf8_lossy(&bytes).to_string()
        }
    };
    let trimmed = body.trim_start();
    if trimmed.starts_with('[') {
        let plugins = parse_cloudstream_plugins_json(repo_id, &safe_url, trimmed)?;
        return Ok(("CloudStream Plugins".into(), plugins));
    }
    let obj: serde_json::Value = serde_json::from_str(trimmed)?;
    let repo_name = obj.get("name").and_then(|x| x.as_str()).unwrap_or("CloudStream Repo").trim().to_string();
    let lists: Vec<String> = obj.get("pluginLists")
        .and_then(|x| x.as_array())
        .map(|a| a.iter().filter_map(|i| i.as_str().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string)).collect())
        .unwrap_or_default();
    let mut plugins = Vec::new();
    let mut seen_ids = std::collections::HashSet::new();
    for list_url in lists.into_iter().take(20) {
        let Ok(safe_list) = validate_external_url(&list_url) else { continue };
        let Ok(bytes) = get_bytes_with_retry(&client, &safe_list).await else { continue };
        if bytes.len() > MAX_MANIFEST_BYTES || is_html_or_xml(&bytes) { continue; }
        let list_body = String::from_utf8_lossy(&bytes);
        if let Ok(entries) = parse_cloudstream_plugins_json(repo_id, &safe_url, &list_body) {
            for e in entries {
                if seen_ids.insert(e.id.clone()) {
                    plugins.push(e);
                }
            }
        }
    }
    Ok((repo_name, plugins))
}

fn resolve_repo_relative_url(repo_url: &str, raw_script: &str) -> Result<String, ExternalError> {
    let trimmed = raw_script.trim();
    if trimmed.starts_with("https://") || trimmed.starts_with("http://") {
        return validate_external_url(trimmed);
    }
    let base = repo_url.rsplit_once('/').map(|(b, _)| b).unwrap_or(repo_url);
    validate_external_url(&format!("{base}/{}", trimmed.trim_start_matches('/')))
}

fn resolve_nuvio_language(obj: &serde_json::Map<String, serde_json::Value>) -> String {
    for key in ["contentLanguage", "language", "lang", "languages"] {
        if let Some(val) = obj.get(key) {
            if let Some(s) = val.as_str().map(str::trim).filter(|s| !s.is_empty()) {
                return s.to_string();
            }
            if let Some(arr) = val.as_array() {
                let langs: Vec<String> = arr
                    .iter()
                    .filter_map(|x| x.as_str().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string))
                    .collect();
                if !langs.is_empty() {
                    if let Some(ptbr) = langs.iter().find(|l| {
                        let lo = l.to_ascii_lowercase().replace('_', "-");
                        lo == "pt-br" || lo == "br"
                    }) {
                        return ptbr.clone();
                    }
                    if let Some(pt) = langs.iter().find(|l| {
                        let lo = l.to_ascii_lowercase().replace('_', "-");
                        lo == "pt" || lo.starts_with("pt-")
                    }) {
                        return pt.clone();
                    }
                    if langs.len() == 1 {
                        return langs[0].clone();
                    }
                    return "all".to_string();
                }
            }
        }
    }
    "en".to_string()
}

pub fn parse_nuvio_repo_plugins_json(
    repo_id: &str,
    repo_url: &str,
    body: &str,
) -> Result<(String, Vec<ExternalRepoPluginEntry>), ExternalError> {
    let v: serde_json::Value = serde_json::from_str(body)?;
    let (repo_name, arr_opt) = if let Some(obj) = v.as_object() {
        let name = obj.get("name").and_then(|x| x.as_str()).unwrap_or("Nuvio JS Repo").trim().to_string();
        let arr = obj.get("providers")
            .or_else(|| obj.get("scrapers"))
            .or_else(|| obj.get("plugins"))
            .and_then(|x| x.as_array());
        (name, arr)
    } else {
        ("Nuvio JS Repo".into(), v.as_array())
    };
    let mut plugins = Vec::new();
    if let Some(arr) = arr_opt {
        for el in arr {
            let Some(obj) = el.as_object() else { continue };
            let internal = obj.get("id")
                .or_else(|| obj.get("internalName"))
                .or_else(|| obj.get("name"))
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .trim();
            let raw_script = obj.get("scriptUrl")
                .or_else(|| obj.get("url"))
                .or_else(|| obj.get("filename"))
                .and_then(|x| x.as_str())
                .unwrap_or("")
                .trim();
            if internal.is_empty() || raw_script.is_empty() { continue; }
            let Ok(safe_script) = resolve_repo_relative_url(repo_url, raw_script) else { continue };
            let name = obj.get("name").and_then(|x| x.as_str()).unwrap_or(internal).trim().to_string();
            let version = obj.get("version").and_then(|x| x.as_str()).unwrap_or("1.0.0").trim().to_string();
            let language = resolve_nuvio_language(obj);
            let description = obj.get("description").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
            let icon_url = obj.get("logo").or_else(|| obj.get("iconUrl")).and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
            let tv_types: Vec<String> = obj.get("supportedTypes")
                .or_else(|| obj.get("types"))
                .and_then(|x| x.as_array())
                .map(|a| a.iter().filter_map(|i| i.as_str().map(str::to_string)).collect())
                .unwrap_or_default();
            let authors: Vec<String> = obj.get("author")
                .and_then(|x| x.as_str())
                .map(|s| vec![s.to_string()])
                .or_else(|| obj.get("authors").and_then(|x| x.as_array()).map(|a| a.iter().filter_map(|i| i.as_str().map(str::to_string)).collect()))
                .unwrap_or_default();
            let file_hash = obj.get("fileHash").or_else(|| obj.get("sha256")).and_then(|x| x.as_str()).map(normalize_sha256_hex).unwrap_or_default();
            let is_nsfw = obj.get("nsfw").or_else(|| obj.get("isNsfw")).and_then(|x| x.as_bool()).unwrap_or(false);
            let source_id = compute_external_source_id(
                ExternalRepoFormat::NuvioJs,
                &format!("{}:{}", repo_url.to_lowercase(), internal),
            );
            plugins.push(ExternalRepoPluginEntry {
                id: format!("nuvio:{repo_id}:{}", internal.to_lowercase()),
                repo_id: repo_id.to_string(),
                format: "Nuvio JS".into(),
                internal_name: internal.to_string(),
                name,
                version,
                url: safe_script,
                icon_url,
                description,
                language,
                tv_types,
                authors,
                file_hash,
                file_size: 0,
                status: 1,
                is_nsfw,
                source_id,
            });
        }
    }
    Ok((repo_name, plugins))
}

pub async fn fetch_nuvio_repo_plugins(
    repo_id: &str,
    repo_url: &str,
    prefetched_body: Option<&str>,
) -> Result<(String, Vec<ExternalRepoPluginEntry>), ExternalError> {
    let safe_url = validate_external_url(repo_url)?;
    let body = match prefetched_body {
        Some(b) => b.to_string(),
        None => {
            let client = external_http_client(20)?;
            let bytes = get_bytes_with_retry(&client, &safe_url).await?;
            if bytes.len() > MAX_MANIFEST_BYTES {
                return Err(ExternalError::Policy("Nuvio repo exceeds 10 MiB limit".into()));
            }
            if is_html_or_xml(&bytes) {
                return Err(ExternalError::Policy("Received HTML/XML instead of Nuvio JSON".into()));
            }
            String::from_utf8_lossy(&bytes).to_string()
        }
    };
    parse_nuvio_repo_plugins_json(repo_id, &safe_url, &body)
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StremioMetaPreview {
    pub id: String,
    pub r#type: String,
    pub name: String,
    #[serde(default)]
    pub poster: String,
    #[serde(default)]
    pub description: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StremioVideoEpisode {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub season: Option<i32>,
    #[serde(default)]
    pub episode: Option<i32>,
    #[serde(default)]
    pub overview: String,
    #[serde(default)]
    pub thumbnail: String,
    #[serde(default)]
    pub released: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct StremioMetaDetail {
    pub id: String,
    pub r#type: String,
    pub name: String,
    #[serde(default)]
    pub poster: String,
    #[serde(default)]
    pub background: String,
    #[serde(default)]
    pub logo: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub genres: Vec<String>,
    #[serde(default)]
    pub release_info: String,
    #[serde(default)]
    pub imdb_rating: String,
    #[serde(default)]
    pub runtime: String,
    #[serde(default)]
    pub cast: Vec<String>,
    #[serde(default)]
    pub director: Vec<String>,
    #[serde(default)]
    pub writer: Vec<String>,
    #[serde(default)]
    pub country: String,
    #[serde(default)]
    pub status: String,
    #[serde(default)]
    pub website: String,
    #[serde(default)]
    pub videos: Vec<StremioVideoEpisode>,
}

fn extract_legitimate_web_url(meta: &serde_json::Value) -> String {
    let is_safe_http = |raw: &str| -> Option<String> {
        let trimmed = raw.trim();
        let parsed = Url::parse(trimmed).ok()?;
        let scheme = parsed.scheme().to_ascii_lowercase();
        if (scheme == "https" || scheme == "http") && parsed.host_str().is_some() {
            Some(trimmed.to_string())
        } else {
            None
        }
    };
    for key in ["website", "homepage", "webUrl"] {
        if let Some(s) = meta.get(key).and_then(|v| v.as_str()).and_then(is_safe_http) {
            return s;
        }
    }
    if let Some(links) = meta.get("links").and_then(|v| v.as_array()) {
        for link in links {
            if let Some(url) = link.get("url").and_then(|v| v.as_str()).and_then(is_safe_http) {
                let cat = link.get("category").and_then(|v| v.as_str()).unwrap_or("");
                if !cat.eq_ignore_ascii_case("share") {
                    return url;
                }
            }
        }
    }
    String::new()
}

fn json_string_vec(meta: &serde_json::Value, key: &str) -> Vec<String> {
    meta.get(key)
        .and_then(|v| v.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|x| x.as_str().map(str::trim).filter(|s| !s.is_empty()).map(str::to_string))
                .collect()
        })
        .unwrap_or_default()
}

pub fn parse_stremio_meta_value(v: &serde_json::Value, content_type: &str, item_id: &str) -> StremioMetaDetail {
    let meta = v.get("meta").unwrap_or(v);
    let videos = meta
        .get("videos")
        .and_then(|x| x.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|ep| {
                    let id = ep.get("id")?.as_str()?.to_string();
                    let title = ep
                        .get("title")
                        .or_else(|| ep.get("name"))
                        .and_then(|x| x.as_str())
                        .unwrap_or("")
                        .to_string();
                    // Preserve Season 0 (Specials/OVAs) and null (unnumbered/extras) instead of coercing to 1.
                    let season = ep.get("season").and_then(|x| x.as_i64()).map(|n| n as i32);
                    let episode = ep
                        .get("episode")
                        .or_else(|| ep.get("number"))
                        .and_then(|x| x.as_i64())
                        .map(|n| n as i32);
                    Some(StremioVideoEpisode {
                        id,
                        title,
                        season,
                        episode,
                        overview: ep
                            .get("overview")
                            .or_else(|| ep.get("description"))
                            .and_then(|x| x.as_str())
                            .unwrap_or("")
                            .to_string(),
                        thumbnail: ep.get("thumbnail").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                        released: ep.get("released").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    let imdb_rating = match meta.get("imdbRating") {
        Some(serde_json::Value::String(s)) => s.trim().to_string(),
        Some(serde_json::Value::Number(n)) => n.to_string(),
        _ => String::new(),
    };
    StremioMetaDetail {
        id: meta.get("id").and_then(|x| x.as_str()).unwrap_or(item_id).to_string(),
        r#type: meta.get("type").and_then(|x| x.as_str()).unwrap_or(content_type).to_string(),
        name: meta.get("name").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        poster: meta.get("poster").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        background: meta.get("background").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        logo: meta.get("logo").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        description: meta.get("description").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        genres: {
            let g = json_string_vec(meta, "genres");
            if g.is_empty() { json_string_vec(meta, "genre") } else { g }
        },
        release_info: meta.get("releaseInfo").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        imdb_rating,
        runtime: meta.get("runtime").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        cast: json_string_vec(meta, "cast"),
        director: json_string_vec(meta, "director"),
        writer: json_string_vec(meta, "writer"),
        country: meta.get("country").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        status: meta.get("status").and_then(|x| x.as_str()).unwrap_or("").to_string(),
        website: extract_legitimate_web_url(meta),
        videos,
    }
}

fn manifest_base_url(manifest_url: &str) -> Result<String, ExternalError> {
    let safe = validate_external_url(manifest_url)?;
    let trimmed = safe.trim_end_matches('/');
    if let Some(base) = trimmed.strip_suffix("/manifest.json") {
        Ok(base.to_string())
    } else {
        Ok(trimmed.to_string())
    }
}

pub async fn fetch_stremio_catalog(
    manifest_url: &str,
    content_type: &str,
    catalog_id: &str,
    search_query: Option<&str>,
    skip: Option<u32>,
) -> Result<Vec<StremioMetaPreview>, ExternalError> {
    fetch_stremio_catalog_filtered(manifest_url, content_type, catalog_id, search_query, skip, None).await
}

pub async fn fetch_stremio_catalog_filtered(
    manifest_url: &str,
    content_type: &str,
    catalog_id: &str,
    search_query: Option<&str>,
    skip: Option<u32>,
    genre: Option<&str>,
) -> Result<Vec<StremioMetaPreview>, ExternalError> {
    let base = manifest_base_url(manifest_url)?;
    let mut extras = Vec::new();
    if let Some(q) = search_query.filter(|s| !s.trim().is_empty()) {
        extras.push(format!(
            "search={}",
            url::form_urlencoded::byte_serialize(q.trim().as_bytes()).collect::<String>()
        ));
    }
    if let Some(g) = genre.filter(|s| !s.trim().is_empty() && !s.trim().eq_ignore_ascii_case("all")) {
        extras.push(format!(
            "genre={}",
            url::form_urlencoded::byte_serialize(g.trim().as_bytes()).collect::<String>()
        ));
    }
    if let Some(sk) = skip.filter(|n| *n > 0) {
        extras.push(format!("skip={sk}"));
    }
    let ctype = encode_path_segment(content_type);
    let cid = encode_path_segment(catalog_id);
    let url = if extras.is_empty() {
        format!("{base}/catalog/{ctype}/{cid}.json")
    } else {
        format!("{base}/catalog/{ctype}/{cid}/{}.json", extras.join("&"))
    };
    let safe = validate_external_url(&url)?;
    let client = external_http_client(15)?;
    let bytes = get_bytes_with_retry(&client, &safe).await?;
    if bytes.len() > MAX_MANIFEST_BYTES {
        return Err(ExternalError::Policy("Catalog exceeds 10 MiB limit".into()));
    }
    let v: serde_json::Value = serde_json::from_slice(&bytes)?;
    let items = v
        .get("metas")
        .and_then(|x| x.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|m| {
                    Some(StremioMetaPreview {
                        id: m.get("id")?.as_str()?.to_string(),
                        r#type: m.get("type").and_then(|x| x.as_str()).unwrap_or(content_type).to_string(),
                        name: m.get("name")?.as_str()?.to_string(),
                        poster: m.get("poster").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                        description: m.get("description").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    Ok(items)
}

pub async fn fetch_stremio_meta(
    manifest_url: &str,
    content_type: &str,
    item_id: &str,
) -> Result<StremioMetaDetail, ExternalError> {
    let base = manifest_base_url(manifest_url)?;
    let url = format!(
        "{base}/meta/{}/{}.json",
        encode_path_segment(content_type),
        encode_path_segment(item_id)
    );
    let safe = validate_external_url(&url)?;
    let client = external_http_client(15)?;
    let raw_bytes = get_bytes_with_retry(&client, &safe).await?;
    let v: serde_json::Value = serde_json::from_slice(&raw_bytes)?;
    Ok(parse_stremio_meta_value(&v, content_type, item_id))
}

pub async fn fetch_stremio_streams(
    manifest_url: &str,
    content_type: &str,
    video_id: &str,
) -> Result<Vec<StremioStream>, ExternalError> {
    let base = manifest_base_url(manifest_url)?;
    let url = format!(
        "{base}/stream/{}/{}.json",
        encode_path_segment(content_type),
        encode_path_segment(video_id)
    );
    let safe = validate_external_url(&url)?;
    let client = external_http_client(15)?;
    let raw_bytes = get_bytes_with_retry(&client, &safe).await?;
    let v: serde_json::Value = serde_json::from_slice(&raw_bytes)?;
    let streams = v
        .get("streams")
        .and_then(|x| x.as_array())
        .map(|arr| {
            arr.iter()
                .map(|s| {
                    let info_hash = s.get("infoHash").and_then(|x| x.as_str()).unwrap_or("");
                    let raw_url = s.get("url").and_then(|x| x.as_str()).unwrap_or("").to_string();
                    let yt_id = s.get("ytId").and_then(|x| x.as_str()).filter(|x| !x.is_empty()).map(str::to_string);
                    let external_url = s.get("externalUrl").and_then(|x| x.as_str()).filter(|x| !x.is_empty()).map(str::to_string);
                    let is_torrent = !info_hash.is_empty() && raw_url.is_empty();
                    let mut headers = HashMap::new();
                    if let Some(hobj) = s
                        .pointer("/behaviorHints/proxyHeaders/request")
                        .and_then(|x| x.as_object())
                    {
                        for (k, val) in hobj {
                            if let Some(vs) = val.as_str() {
                                headers.insert(k.clone(), vs.to_string());
                            }
                        }
                    }
                    let subtitles = s.get("subtitles")
                        .and_then(|x| x.as_array())
                        .map(|sa| {
                            sa.iter().filter_map(|sub| {
                                Some(StremioSubtitle {
                                    id: sub.get("id").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                                    url: sub.get("url")?.as_str()?.to_string(),
                                    lang: sub.get("lang").and_then(|x| x.as_str()).unwrap_or("und").to_string(),
                                })
                            }).collect()
                        })
                        .unwrap_or_default();
                    let name = s.get("name").and_then(|x| x.as_str()).unwrap_or("").to_string();
                    let description = s.get("description").and_then(|x| x.as_str()).unwrap_or("").to_string();
                    let title = s.get("title")
                        .or_else(|| s.get("description"))
                        .or_else(|| s.get("name"))
                        .and_then(|x| x.as_str())
                        .unwrap_or("Stream")
                        .to_string();
                    let unsupported_reason = if is_torrent {
                        Some("Fonte P2P/infoHash requer ativação opcional de BitTorrent ou serviço Debrid configurado.".into())
                    } else if raw_url.is_empty() && yt_id.is_some() {
                        Some("Stream YouTube requer abertura externa ou extrator dedicado.".into())
                    } else if raw_url.is_empty() && external_url.is_some() {
                        Some("Stream aponta apenas para URL externa.".into())
                    } else {
                        None
                    };
                    StremioStream {
                        name,
                        title,
                        description,
                        url: raw_url,
                        headers,
                        info_hash: if info_hash.is_empty() { None } else { Some(info_hash.to_string()) },
                        file_idx: s.get("fileIdx").and_then(|x| x.as_u64()).map(|n| n as u32),
                        filename: s.pointer("/behaviorHints/filename").and_then(|x| x.as_str()).map(str::to_string),
                        video_size: s.pointer("/behaviorHints/videoSize").and_then(|x| x.as_u64()),
                        binge_group: s.pointer("/behaviorHints/bingeGroup").and_then(|x| x.as_str()).map(str::to_string),
                        yt_id,
                        external_url,
                        subtitles,
                        is_torrent_info_hash: is_torrent,
                        unsupported_reason,
                    }
                })
                .collect()
        })
        .unwrap_or_default();
    Ok(streams)
}

pub async fn fetch_stremio_subtitles(
    manifest_url: &str,
    content_type: &str,
    video_id: &str,
) -> Result<Vec<StremioSubtitle>, ExternalError> {
    let base = manifest_base_url(manifest_url)?;
    let url = format!(
        "{base}/subtitles/{}/{}.json",
        encode_path_segment(content_type),
        encode_path_segment(video_id)
    );
    let safe = validate_external_url(&url)?;
    let client = external_http_client(15)?;
    let raw_bytes = get_bytes_with_retry(&client, &safe).await?;
    let v: serde_json::Value = serde_json::from_slice(&raw_bytes)?;
    let subs = v
        .get("subtitles")
        .and_then(|x| x.as_array())
        .map(|arr| {
            arr.iter()
                .filter_map(|s| {
                    Some(StremioSubtitle {
                        id: s.get("id").and_then(|x| x.as_str()).unwrap_or("").to_string(),
                        url: s.get("url")?.as_str()?.to_string(),
                        lang: s.get("lang").and_then(|x| x.as_str()).unwrap_or("und").to_string(),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    Ok(subs)
}

/// Validates that an outbound HTTP URL does not target loopback, RFC1918, link-local,
/// unspecified, or cloud metadata addresses (SSRF protection for Nuvio JS plugins).
pub fn is_ip_ssrf_blocked(ip: std::net::IpAddr) -> bool {
    match ip {
        std::net::IpAddr::V4(v4) => {
            v4.is_loopback()
                || v4.is_private()
                || v4.is_link_local()
                || v4.is_unspecified()
                || v4.is_broadcast()
                || v4.is_multicast()
                || v4.octets()[0] == 0
                || (v4.octets()[0] == 100 && (64..=127).contains(&v4.octets()[1]))
        }
        std::net::IpAddr::V6(v6) => {
            v6.is_loopback()
                || v6.is_unspecified()
                || v6.is_multicast()
                || (v6.segments()[0] & 0xfe00) == 0xfc00
                || (v6.segments()[0] & 0xffc0) == 0xfe80
        }
    }
}

fn check_ssrf_url(raw_url: &str, allow_loopback_for_test: bool) -> Result<Url, ExternalError> {
    let parsed = Url::parse(raw_url.trim()).map_err(|e| ExternalError::InvalidUrl(e.to_string()))?;
    let scheme = parsed.scheme().to_ascii_lowercase();
    if scheme != "https" && !(scheme == "http" && allow_loopback_for_test) {
        return Err(ExternalError::Policy(
            "fetch permits HTTPS only (HTTP blocked outside loopback test)".into(),
        ));
    }
    let host = parsed
        .host_str()
        .ok_or_else(|| ExternalError::InvalidUrl("Missing host".into()))?;
    let port = parsed.port_or_known_default().unwrap_or(443);

    use std::net::ToSocketAddrs;
    let addrs = (host, port)
        .to_socket_addrs()
        .map_err(|e| ExternalError::Policy(format!("DNS resolution failed: {e}")))?;
    let mut resolved_any = false;
    for addr in addrs {
        resolved_any = true;
        if is_ip_ssrf_blocked(addr.ip()) && !(allow_loopback_for_test && addr.ip().is_loopback()) {
            return Err(ExternalError::Policy(format!(
                "SSRF guard blocked target IP {}",
                addr.ip()
            )));
        }
    }
    if !resolved_any {
        return Err(ExternalError::Policy("Host resolved to no addresses".into()));
    }
    Ok(parsed)
}

/// Full SSRF-guarded HTTP client for Nuvio JS plugins supporting GET/HEAD/POST, per-hop SSRF
/// redirect checks (max 5 hops), lowercase headers, and non-throwing 3xx/4xx/429 responses.
pub fn ssrf_guarded_fetch_full(
    raw_url: &str,
    method: &str,
    headers_json: Option<&str>,
    body: Option<&str>,
    follow_redirects: bool,
    allow_loopback_for_test: bool,
) -> Result<serde_json::Value, ExternalError> {
    let initial = check_ssrf_url(raw_url, allow_loopback_for_test)?;
    let method_upper = method.trim().to_ascii_uppercase();
    if !matches!(method_upper.as_str(), "GET" | "HEAD" | "POST") {
        return Err(ExternalError::Policy(format!(
            "HTTP method not allowed in Nuvio sandbox: {method_upper}"
        )));
    }
    let hdr_owned = headers_json.map(|s| s.to_string());
    let body_owned = body.map(|s| s.to_string());
    let res = std::thread::spawn(move || -> Result<serde_json::Value, String> {
        let client = reqwest::blocking::Client::builder()
            .dns_resolver(std::sync::Arc::new(Ipv4FirstDnsResolver))
            .connect_timeout(std::time::Duration::from_secs(5))
            .timeout(std::time::Duration::from_secs(10))
            .redirect(reqwest::redirect::Policy::none())
            .build()
            .map_err(|e| format!("HTTP client error: {}", format_ext_reqwest_error(&e)))?;
        let mut current = initial;
        let mut cur_method = method_upper;
        let mut cur_body = body_owned;
        let mut redirected = false;
        for hop in 0..=5 {
            let mut req = match cur_method.as_str() {
                "HEAD" => client.head(current.as_str()),
                "POST" => {
                    let rb = client.post(current.as_str());
                    if let Some(ref b) = cur_body {
                        rb.body(b.clone())
                    } else {
                        rb
                    }
                }
                _ => client.get(current.as_str()),
            };
            if let Some(ref hj) = hdr_owned {
                if !hj.trim().is_empty() {
                    if let Ok(map) = serde_json::from_str::<HashMap<String, String>>(hj) {
                        for (k, v) in map {
                            if !k.eq_ignore_ascii_case("host") {
                                req = req.header(k, v);
                            }
                        }
                    }
                }
            }
            let resp = req.send().map_err(|e| format!("HTTP fetch error: {e}"))?;
            let status = resp.status();
            if follow_redirects && status.is_redirection() && hop < 5 {
                if let Some(loc) = resp.headers().get(reqwest::header::LOCATION).and_then(|v| v.to_str().ok()) {
                    let next_url = current.join(loc).map_err(|e| format!("Invalid redirect URL: {e}"))?;
                    check_ssrf_url(next_url.as_str(), allow_loopback_for_test)
                        .map_err(|e| e.to_string())?;
                    current = next_url;
                    redirected = true;
                    if status.as_u16() == 303 || ((status.as_u16() == 301 || status.as_u16() == 302) && cur_method == "POST") {
                        cur_method = "GET".into();
                        cur_body = None;
                    }
                    continue;
                }
            }
            let mut resp_headers = serde_json::Map::new();
            for (k, v) in resp.headers() {
                if let Ok(vs) = v.to_str() {
                    resp_headers.insert(k.as_str().to_ascii_lowercase(), serde_json::Value::String(vs.to_string()));
                }
            }
            let mut buf = Vec::new();
            if cur_method != "HEAD" {
                resp.take(4 * 1024 * 1024)
                    .read_to_end(&mut buf)
                    .map_err(|e| format!("Read body error: {e}"))?;
            }
            let body_text = String::from_utf8_lossy(&buf).into_owned();
            let body_b64 = base64_encode_bytes(&buf);
            return Ok(serde_json::json!({
                "ok": status.is_success(),
                "status": status.as_u16(),
                "statusText": status.canonical_reason().unwrap_or(""),
                "url": current.to_string(),
                "redirected": redirected,
                "headers": resp_headers,
                "body": body_text,
                "bodyBase64": body_b64,
            }));
        }
        Err("Too many redirects (>5)".into())
    })
    .join()
    .map_err(|_| ExternalError::Policy("fetchFull worker panicked".into()))?;
    res.map_err(ExternalError::Policy)
}

pub fn ssrf_guarded_fetch_text(
    raw_url: &str,
    headers_json: Option<&str>,
    allow_loopback_for_test: bool,
) -> Result<String, ExternalError> {
    let val = ssrf_guarded_fetch_full(raw_url, "GET", headers_json, None, false, allow_loopback_for_test)?;
    let status = val.get("status").and_then(|x| x.as_u64()).unwrap_or(500);
    if !(200..300).contains(&status) {
        return Err(ExternalError::Policy(format!("HTTP {status}")));
    }
    Ok(val.get("body").and_then(|x| x.as_str()).unwrap_or("").to_string())
}

thread_local! {
    static BOA_FETCH_DEADLINE: std::cell::Cell<Option<std::time::Instant>> = const { std::cell::Cell::new(None) };
    static BOA_SLEEP_BUDGET_MS: std::cell::Cell<u64> = const { std::cell::Cell::new(6000) };
}

fn boa_sleep_ms(
    _this: &boa_engine::JsValue,
    args: &[boa_engine::JsValue],
    _ctx: &mut boa_engine::Context,
) -> boa_engine::JsResult<boa_engine::JsValue> {
    let req = args
        .first()
        .and_then(|v| v.as_number())
        .filter(|n| n.is_finite() && *n > 0.0)
        .map(|n| n.min(1500.0) as u64)
        .unwrap_or(0);
    if req > 0 {
        let sleep_for = BOA_SLEEP_BUDGET_MS.with(|c| {
            let rem = c.get();
            let take = req.min(rem);
            c.set(rem.saturating_sub(take));
            take
        });
        if sleep_for > 0 {
            std::thread::sleep(std::time::Duration::from_millis(sleep_for));
        }
    }
    Ok(boa_engine::JsValue::undefined())
}

fn check_boa_fetch_budget() -> Result<(), ExternalError> {
    let expired = BOA_FETCH_DEADLINE.with(|c| c.get().is_some_and(|dl| std::time::Instant::now() >= dl));
    if expired {
        return Err(ExternalError::Policy("Nuvio plugin exceeded 30s network budget".into()));
    }
    Ok(())
}

fn boa_fetch_text(
    _this: &boa_engine::JsValue,
    args: &[boa_engine::JsValue],
    _ctx: &mut boa_engine::Context,
) -> boa_engine::JsResult<boa_engine::JsValue> {
    if let Err(e) = check_boa_fetch_budget() {
        return Err(boa_engine::JsNativeError::error().with_message(e.to_string()).into());
    }
    let url = args
        .first()
        .and_then(|v| v.as_string())
        .map(|s| s.to_std_string_escaped())
        .unwrap_or_default();
    let hdr = args
        .get(1)
        .and_then(|v| v.as_string())
        .map(|s| s.to_std_string_escaped());
    let allow_loop = std::env::var("NOX_NUVIO_ALLOW_LOOPBACK_TEST")
        .map(|v| v == "1")
        .unwrap_or(false);
    match ssrf_guarded_fetch_text(&url, hdr.as_deref(), allow_loop) {
        Ok(body) => Ok(boa_engine::JsValue::new(boa_engine::js_string!(body))),
        Err(e) => Err(boa_engine::JsNativeError::error()
            .with_message(format!("fetchText blocked: {e}"))
            .into()),
    }
}

fn boa_fetch_full(
    _this: &boa_engine::JsValue,
    args: &[boa_engine::JsValue],
    _ctx: &mut boa_engine::Context,
) -> boa_engine::JsResult<boa_engine::JsValue> {
    if let Err(e) = check_boa_fetch_budget() {
        return Err(boa_engine::JsNativeError::error().with_message(e.to_string()).into());
    }
    let arg_str = |idx: usize| -> String {
        args.get(idx)
            .and_then(|v| v.as_string())
            .map(|s| s.to_std_string_escaped())
            .unwrap_or_default()
    };
    let url = arg_str(0);
    let method = {
        let m = arg_str(1);
        if m.is_empty() { "GET".to_string() } else { m }
    };
    let hdr = arg_str(2);
    let body = arg_str(3);
    let follow = args.get(4).map(|v| v.to_boolean()).unwrap_or(true);
    let allow_loop = std::env::var("NOX_NUVIO_ALLOW_LOOPBACK_TEST")
        .map(|v| v == "1")
        .unwrap_or(false);
    match ssrf_guarded_fetch_full(
        &url,
        &method,
        if hdr.is_empty() { None } else { Some(hdr.as_str()) },
        if body.is_empty() { None } else { Some(body.as_str()) },
        follow,
        allow_loop,
    ) {
        Ok(val) => {
            let s = val.to_string();
            Ok(boa_engine::JsValue::new(boa_engine::js_string!(s)))
        }
        Err(e) => Err(boa_engine::JsNativeError::error()
            .with_message(format!("fetchFull blocked: {e}"))
            .into()),
    }
}

fn sha256_hex_impl(input: &str, is_hex: bool) -> Result<String, ExternalError> {
    use sha2::Digest as _;
    let bytes = if is_hex {
        hex::decode(input.trim())
            .map_err(|e| ExternalError::Policy(format!("sha256 invalid hex input: {e}")))?
    } else {
        input.as_bytes().to_vec()
    };
    let digest = sha2::Sha256::digest(&bytes);
    Ok(hex::encode(digest))
}

fn aes_decrypt_hex_impl(
    ct_hex: &str,
    key_hex: &str,
    iv_hex: &str,
    mode: &str,
    padding: &str,
) -> Result<String, ExternalError> {
    use aes::cipher::{generic_array::GenericArray, BlockDecrypt as _, KeyInit as _, KeyIvInit as _, StreamCipher as _};
    let mut data = hex::decode(ct_hex.trim())
        .map_err(|e| ExternalError::Policy(format!("AES invalid ciphertext hex: {e}")))?;
    let key = hex::decode(key_hex.trim())
        .map_err(|e| ExternalError::Policy(format!("AES invalid key hex: {e}")))?;
    let iv = hex::decode(iv_hex.trim())
        .map_err(|e| ExternalError::Policy(format!("AES invalid iv hex: {e}")))?;
    if !matches!(key.len(), 16 | 24 | 32) {
        return Err(ExternalError::Policy(format!("AES invalid key length: {} bytes", key.len())));
    }
    if iv.len() != 16 {
        return Err(ExternalError::Policy(format!("AES invalid IV length: {} bytes (expected 16)", iv.len())));
    }
    let norm_mode = mode.trim().to_ascii_uppercase();
    let norm_pad = padding.trim().to_ascii_uppercase();
    match norm_mode.as_str() {
        "CTR" => {
            if data.is_empty() {
                return Ok(String::new());
            }
            match key.len() {
                16 => {
                    let mut c = ctr::Ctr128BE::<aes::Aes128>::new_from_slices(&key, &iv)
                        .map_err(|e| ExternalError::Policy(format!("AES-128-CTR init error: {e}")))?;
                    c.apply_keystream(&mut data);
                }
                24 => {
                    let mut c = ctr::Ctr128BE::<aes::Aes192>::new_from_slices(&key, &iv)
                        .map_err(|e| ExternalError::Policy(format!("AES-192-CTR init error: {e}")))?;
                    c.apply_keystream(&mut data);
                }
                32 => {
                    let mut c = ctr::Ctr128BE::<aes::Aes256>::new_from_slices(&key, &iv)
                        .map_err(|e| ExternalError::Policy(format!("AES-256-CTR init error: {e}")))?;
                    c.apply_keystream(&mut data);
                }
                _ => unreachable!(),
            }
            Ok(hex::encode(data))
        }
        "CBC" => {
            if data.is_empty() {
                return Ok(String::new());
            }
            if data.len() % 16 != 0 {
                return Err(ExternalError::Policy("AES-CBC ciphertext must be multiple of 16 bytes".into()));
            }
            let mut prev = [0u8; 16];
            prev.copy_from_slice(&iv);
            let mut out = vec![0u8; data.len()];
            macro_rules! decrypt_cbc {
                ($cipher:expr) => {
                    for (chunk, dst) in data.chunks_exact(16).zip(out.chunks_exact_mut(16)) {
                        let mut blk = GenericArray::clone_from_slice(chunk);
                        $cipher.decrypt_block(&mut blk);
                        for i in 0..16 {
                            dst[i] = blk[i] ^ prev[i];
                        }
                        prev.copy_from_slice(chunk);
                    }
                };
            }
            match key.len() {
                16 => decrypt_cbc!(aes::Aes128::new_from_slice(&key).map_err(|e| ExternalError::Policy(format!("AES-128 init: {e}")))?),
                24 => decrypt_cbc!(aes::Aes192::new_from_slice(&key).map_err(|e| ExternalError::Policy(format!("AES-192 init: {e}")))?),
                32 => decrypt_cbc!(aes::Aes256::new_from_slice(&key).map_err(|e| ExternalError::Policy(format!("AES-256 init: {e}")))?),
                _ => unreachable!(),
            }
            if norm_pad == "PKCS7" || norm_pad == "PKCS5" || norm_pad == "PKCS5PADDING" || norm_pad == "PKCS7PADDING" {
                let pad = *out.last().unwrap_or(&0) as usize;
                if pad == 0 || pad > 16 || pad > out.len() || !out[out.len() - pad..].iter().all(|&b| b as usize == pad) {
                    return Err(ExternalError::Policy("AES-CBC invalid PKCS7 padding".into()));
                }
                out.truncate(out.len() - pad);
            }
            Ok(hex::encode(out))
        }
        other => Err(ExternalError::Policy(format!("Unsupported AES mode: {other}"))),
    }
}

fn boa_sha256_hex(
    _this: &boa_engine::JsValue,
    args: &[boa_engine::JsValue],
    ctx: &mut boa_engine::Context,
) -> boa_engine::JsResult<boa_engine::JsValue> {
    let input = args
        .first()
        .map(|v| v.to_string(ctx))
        .transpose()?
        .map(|s| s.to_std_string_escaped())
        .unwrap_or_default();
    let is_hex = args.get(1).map(|v| v.to_boolean()).unwrap_or(false);
    match sha256_hex_impl(&input, is_hex) {
        Ok(h) => Ok(boa_engine::JsValue::new(boa_engine::js_string!(h))),
        Err(e) => Err(boa_engine::JsNativeError::error()
            .with_message(e.to_string())
            .into()),
    }
}

fn boa_aes_decrypt_hex(
    _this: &boa_engine::JsValue,
    args: &[boa_engine::JsValue],
    ctx: &mut boa_engine::Context,
) -> boa_engine::JsResult<boa_engine::JsValue> {
    let get_s = |idx: usize, ctx: &mut boa_engine::Context| -> boa_engine::JsResult<String> {
        Ok(args
            .get(idx)
            .map(|v| v.to_string(ctx))
            .transpose()?
            .map(|s| s.to_std_string_escaped())
            .unwrap_or_default())
    };
    let ct_hex = get_s(0, ctx)?;
    let key_hex = get_s(1, ctx)?;
    let iv_hex = get_s(2, ctx)?;
    let mode = get_s(3, ctx)?;
    let padding = get_s(4, ctx)?;
    match aes_decrypt_hex_impl(&ct_hex, &key_hex, &iv_hex, &mode, &padding) {
        Ok(h) => Ok(boa_engine::JsValue::new(boa_engine::js_string!(h))),
        Err(e) => Err(boa_engine::JsNativeError::error()
            .with_message(e.to_string())
            .into()),
    }
}

const NUVIO_POLYFILL_JS: &str = include_str!("nuvio_polyfill.js");

/// Executes a Nuvio JS plugin with standard context globals (`SCRAPER_ID`, `SCRAPER_SETTINGS`, `TMDB_API_KEY`).
pub fn execute_nuvio_plugin(
    source: &str,
    scraper_id: &str,
    tmdb_id: &str,
    media_type: &str,
    season: Option<i32>,
    episode: Option<i32>,
    settings_json: Option<&str>,
    tmdb_api_key: Option<&str>,
) -> Result<serde_json::Value, ExternalError> {
    let norm_media = match media_type.trim().to_ascii_lowercase().as_str() {
        "series" | "tv" | "anime" | "show" => "tv",
        _ => "movie",
    };
    let settings_literal = settings_json
        .filter(|s| !s.trim().is_empty())
        .and_then(|s| serde_json::from_str::<serde_json::Value>(s).ok())
        .unwrap_or_else(|| serde_json::json!({}));
    let prelude = format!(
        "globalThis.SCRAPER_ID = {};\nglobalThis.SCRAPER_SETTINGS = {};\nglobalThis.TMDB_API_KEY = {};\n",
        serde_json::to_string(scraper_id).unwrap_or_else(|_| "\"\"".into()),
        settings_literal,
        serde_json::to_string(tmdb_api_key.unwrap_or("")).unwrap_or_else(|_| "\"\"".into()),
    );
    let combined = format!("{prelude}\n{source}");
    let season_arg = season.map(|v| v.to_string()).unwrap_or_else(|| "null".into());
    let ep_arg = episode.map(|v| v.to_string()).unwrap_or_else(|| "null".into());
    let tmdb_lit = serde_json::to_string(tmdb_id).unwrap_or_else(|_| "\"\"".into());
    let call_expr = format!(
        "(function(){{ var __fn = (typeof module !== 'undefined' && module.exports && module.exports.getStreams) || (typeof exports !== 'undefined' && exports.getStreams) || globalThis.getStreams; if (typeof __fn !== 'function') return []; return __fn({tmdb_lit}, '{norm_media}', {season_arg}, {ep_arg}); }})()"
    );
    execute_nuvio_js_sandboxed(&combined, &call_expr)
}

fn build_nuvio_prelude(scraper_id: &str, settings_json: Option<&str>, tmdb_api_key: Option<&str>) -> String {
    let settings_literal = settings_json
        .filter(|s| !s.trim().is_empty())
        .and_then(|s| serde_json::from_str::<serde_json::Value>(s).ok())
        .unwrap_or_else(|| serde_json::json!({}));
    format!(
        "globalThis.SCRAPER_ID = {};\nglobalThis.SCRAPER_SETTINGS = {};\nglobalThis.TMDB_API_KEY = {};\n",
        serde_json::to_string(scraper_id).unwrap_or_else(|_| "\"\"".into()),
        settings_literal,
        serde_json::to_string(tmdb_api_key.unwrap_or("")).unwrap_or_else(|_| "\"\"".into()),
    )
}

/// Calls a Nuvio JS plugin's catalog/home entry (`getCatalog` or `getHome`) inside the Boa sandbox.
pub fn execute_nuvio_catalog(
    source: &str,
    scraper_id: &str,
    page: Option<i32>,
    settings_json: Option<&str>,
    tmdb_api_key: Option<&str>,
) -> Result<serde_json::Value, ExternalError> {
    let combined = format!("{}\n{source}", build_nuvio_prelude(scraper_id, settings_json, tmdb_api_key));
    let pg = page.unwrap_or(1).max(1);
    let call_expr = format!(
        "(function(){{ var __fn = (typeof module !== 'undefined' && module.exports && (module.exports.getCatalog || module.exports.getHome)) || (typeof exports !== 'undefined' && (exports.getCatalog || exports.getHome)) || globalThis.getCatalog || globalThis.getHome; if (typeof __fn !== 'function') return []; return __fn({pg}); }})()"
    );
    execute_nuvio_js_sandboxed(&combined, &call_expr)
}

/// Calls a Nuvio JS plugin's search entry (`search`) inside the Boa sandbox.
pub fn execute_nuvio_search(
    source: &str,
    scraper_id: &str,
    query: &str,
    page: Option<i32>,
    settings_json: Option<&str>,
    tmdb_api_key: Option<&str>,
) -> Result<serde_json::Value, ExternalError> {
    let combined = format!("{}\n{source}", build_nuvio_prelude(scraper_id, settings_json, tmdb_api_key));
    let q_lit = serde_json::to_string(query.trim()).unwrap_or_else(|_| "\"\"".into());
    let pg = page.unwrap_or(1).max(1);
    let call_expr = format!(
        "(function(){{ var __fn = (typeof module !== 'undefined' && module.exports && module.exports.search) || (typeof exports !== 'undefined' && exports.search) || globalThis.search; if (typeof __fn !== 'function') return []; return __fn({q_lit}, {pg}); }})()"
    );
    execute_nuvio_js_sandboxed(&combined, &call_expr)
}

/// Calls a Nuvio JS plugin's metadata entry (`getMeta` or `getDetails`) inside the Boa sandbox.
pub fn execute_nuvio_meta(
    source: &str,
    scraper_id: &str,
    item_id: &str,
    media_type: &str,
    settings_json: Option<&str>,
    tmdb_api_key: Option<&str>,
) -> Result<serde_json::Value, ExternalError> {
    let combined = format!("{}\n{source}", build_nuvio_prelude(scraper_id, settings_json, tmdb_api_key));
    let id_lit = serde_json::to_string(item_id).unwrap_or_else(|_| "\"\"".into());
    let mt_lit = serde_json::to_string(media_type).unwrap_or_else(|_| "\"series\"".into());
    let call_expr = format!(
        "(function(){{ var __fn = (typeof module !== 'undefined' && module.exports && (module.exports.getMeta || module.exports.getDetails)) || (typeof exports !== 'undefined' && (exports.getMeta || exports.getDetails)) || globalThis.getMeta || globalThis.getDetails; if (typeof __fn !== 'function') return null; return __fn({id_lit}, {mt_lit}); }})()"
    );
    execute_nuvio_js_sandboxed(&combined, &call_expr)
}

/// Runs a Nuvio JS plugin inside an isolated embedded pure-Rust Boa JS engine
/// (ZERO Node.js, ZERO filesystem/env/process globals, strict loop iteration cap,
/// SSRF-guarded `__noxHostFetchFull` + `__noxHostFetchText` + crypto bindings + polyfill).
pub fn execute_nuvio_js_sandboxed(source: &str, call_expr: &str) -> Result<serde_json::Value, ExternalError> {
    validate_nuvio_js_source(source)?;
    let src_owned = source.to_string();
    let call_owned = call_expr.to_string();
    let (tx, rx) = std::sync::mpsc::sync_channel(1);
    std::thread::Builder::new()
        .name("nox-boa".into())
        .stack_size(16 * 1024 * 1024)
        .spawn(move || {
            let res = execute_nuvio_js_sandboxed_inner(&src_owned, &call_owned);
            let _ = tx.send(res);
        })
        .map_err(|e| ExternalError::Policy(format!("JS worker spawn error: {e}")))?;
    match rx.recv_timeout(std::time::Duration::from_secs(25)) {
        Ok(res) => res,
        Err(std::sync::mpsc::RecvTimeoutError::Timeout) => Err(ExternalError::Policy(
            "JS execution timed out inside sandbox (25s limit)".into(),
        )),
        Err(std::sync::mpsc::RecvTimeoutError::Disconnected) => Err(ExternalError::Policy(
            "JS worker thread panicked inside sandbox".into(),
        )),
    }
}

/// Workaround for Boa 0.19.x FunctionDeclaration self-rebind bug triggered by
/// obfuscator.io string-table helpers such as:
/// `function _0x210b(){const _0x296a20=[...];_0x210b=function(){return _0x296a20;};return _0x210b();}`
/// Preserves hoisting AND single-instance array identity across calls using a per-function
/// cache property on `globalThis`, so array rotation (`push(shift())`) mutates the shared table
/// instead of returning a fresh unrotated copy on every call.
fn normalize_boa_compat_source(source: &str) -> String {
    let needle = "=function(){return ";
    if !source.contains(needle) {
        return source.to_string();
    }
    let bytes = source.as_bytes();
    let mut out = String::with_capacity(source.len() + 256);
    let mut cursor = 0usize;
    let is_ident = |b: u8| b.is_ascii_alphanumeric() || b == b'_' || b == b'$';
    while let Some(rel) = source[cursor..].find(needle) {
        let eq_pos = cursor + rel;
        let mut id_start = eq_pos;
        while id_start > cursor && is_ident(bytes[id_start - 1]) {
            id_start -= 1;
        }
        let fn_id = &source[id_start..eq_pos];
        if fn_id.is_empty() {
            out.push_str(&source[cursor..eq_pos + needle.len()]);
            cursor = eq_pos + needle.len();
            continue;
        }
        let arr_start = eq_pos + needle.len();
        let after_arr = match source[arr_start..].find(";};return ") {
            Some(r) => arr_start + r,
            None => {
                out.push_str(&source[cursor..eq_pos + needle.len()]);
                cursor = eq_pos + needle.len();
                continue;
            }
        };
        let arr_id = source[arr_start..after_arr].trim();
        let ret_call_start = after_arr + ";};return ".len();
        let expected_tail = format!("{fn_id}();");
        let arr_ok = !arr_id.is_empty() && arr_id.bytes().all(is_ident);
        if arr_ok && source[ret_call_start..].starts_with(&expected_tail) {
            let tail_end = ret_call_start + expected_tail.len();
            let cache_prop = format!("__nox_tbl_{fn_id}");
            let hdr_marker = format!("function {fn_id}(){{");
            let segment = &source[cursor..id_start];
            if let Some(hdr_rel) = segment.rfind(&hdr_marker) {
                let hdr_end = hdr_rel + hdr_marker.len();
                out.push_str(&segment[..hdr_end]);
                out.push_str(&format!(
                    "var __nox_t=globalThis.{cache_prop};if(__nox_t)return __nox_t;"
                ));
                out.push_str(&segment[hdr_end..]);
                out.push_str(&format!("globalThis.{cache_prop}={arr_id};return {arr_id};"));
            } else {
                out.push_str(&source[cursor..ret_call_start]);
                out.push_str(arr_id);
                out.push(';');
            }
            cursor = tail_end;
        } else {
            out.push_str(&source[cursor..eq_pos + needle.len()]);
            cursor = eq_pos + needle.len();
        }
    }
    out.push_str(&source[cursor..]);
    out
}

fn execute_nuvio_js_sandboxed_inner(source: &str, call_expr: &str) -> Result<serde_json::Value, ExternalError> {
    use boa_engine::{Context, NativeFunction, Source};
    BOA_FETCH_DEADLINE.with(|c| c.set(Some(std::time::Instant::now() + std::time::Duration::from_secs(30))));
    BOA_SLEEP_BUDGET_MS.with(|c| c.set(6000));
    let mut ctx = Context::default();
    ctx.runtime_limits_mut().set_loop_iteration_limit(5_000_000);
    ctx.runtime_limits_mut().set_recursion_limit(512);
    ctx.register_global_builtin_callable(
        boa_engine::js_string!("__noxHostSleepMs"),
        1,
        NativeFunction::from_fn_ptr(boa_sleep_ms),
    )
    .map_err(|e| ExternalError::Policy(format!("JS register __noxHostSleepMs error: {e}")))?;
    ctx.register_global_builtin_callable(
        boa_engine::js_string!("__noxHostFetchFull"),
        5,
        NativeFunction::from_fn_ptr(boa_fetch_full),
    )
    .map_err(|e| ExternalError::Policy(format!("JS register __noxHostFetchFull error: {e}")))?;
    ctx.register_global_builtin_callable(
        boa_engine::js_string!("__noxHostFetchText"),
        2,
        NativeFunction::from_fn_ptr(boa_fetch_text),
    )
    .map_err(|e| ExternalError::Policy(format!("JS register __noxHostFetchText error: {e}")))?;
    ctx.register_global_builtin_callable(
        boa_engine::js_string!("__noxHostSha256Hex"),
        2,
        NativeFunction::from_fn_ptr(boa_sha256_hex),
    )
    .map_err(|e| ExternalError::Policy(format!("JS register __noxHostSha256Hex error: {e}")))?;
    ctx.register_global_builtin_callable(
        boa_engine::js_string!("__noxHostAesDecryptHex"),
        5,
        NativeFunction::from_fn_ptr(boa_aes_decrypt_hex),
    )
    .map_err(|e| ExternalError::Policy(format!("JS register __noxHostAesDecryptHex error: {e}")))?;
    ctx.eval(Source::from_bytes(NUVIO_POLYFILL_JS.as_bytes()))
        .map_err(|e| ExternalError::Policy(format!("JS polyfill error: {e}")))?;
    let compat_source = normalize_boa_compat_source(source);
    ctx.eval(Source::from_bytes(compat_source.as_bytes()))
        .map_err(|e| ExternalError::Policy(format!("JS eval error: {e}")))?;
    let wrapped = format!(
        r#"(function() {{
  globalThis.__nox_done = false;
  globalThis.__nox_ok = false;
  globalThis.__nox_val = 'null';
  globalThis.__nox_err = '';
  try {{
    var __r = ({call_expr});
    if (__r && typeof __r.then === 'function') {{
      __r.then(
        function(v) {{
          globalThis.__nox_val = JSON.stringify(v === undefined ? null : v);
          globalThis.__nox_ok = true;
          globalThis.__nox_done = true;
        }},
        function(e) {{
          globalThis.__nox_err = String(e && e.stack ? e.stack : e);
          globalThis.__nox_done = true;
        }}
      );
    }} else {{
      globalThis.__nox_val = JSON.stringify(__r === undefined ? null : __r);
      globalThis.__nox_ok = true;
      globalThis.__nox_done = true;
    }}
  }} catch (e) {{
    globalThis.__nox_err = String(e && e.stack ? e.stack : e);
    globalThis.__nox_done = true;
  }}
}})()"#
    );
    ctx.eval(Source::from_bytes(wrapped.as_bytes()))
        .map_err(|e| ExternalError::Policy(format!("JS call error: {e}")))?;
    // Drive microtask / Promise queue so async Nuvio `getStreams()` calls resolve cleanly.
    let _ = ctx.run_jobs();
    let global = ctx.global_object();
    let done = global
        .get(boa_engine::js_string!("__nox_done"), &mut ctx)
        .map(|v| v.to_boolean())
        .unwrap_or(false);
    if !done {
        return Err(ExternalError::Policy("JS Promise did not settle within sandbox job queue".into()));
    }
    let ok = global
        .get(boa_engine::js_string!("__nox_ok"), &mut ctx)
        .map(|v| v.to_boolean())
        .unwrap_or(false);
    if !ok {
        let err_s = global
            .get(boa_engine::js_string!("__nox_err"), &mut ctx)
            .ok()
            .and_then(|v| v.as_string().map(|s| s.to_std_string_escaped()))
            .unwrap_or_else(|| "unknown JS rejection".into());
        return Err(ExternalError::Policy(format!("JS rejected: {err_s}")));
    }
    let res = global
        .get(boa_engine::js_string!("__nox_val"), &mut ctx)
        .map_err(|e| ExternalError::Policy(format!("JS result read error: {e}")))?;
    let json_str = res
        .as_string()
        .map(|s| s.to_std_string_escaped())
        .unwrap_or_else(|| "null".to_string());
    let val: serde_json::Value = serde_json::from_str(&json_str)?;
    Ok(val)
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use tempfile::NamedTempFile;

    #[test]
    fn source_ids_never_collide_and_set_anime_bit() {
        let s = compute_external_source_id(ExternalRepoFormat::Stremio, "same");
        let n = compute_external_source_id(ExternalRepoFormat::NuvioJs, "same");
        let c = compute_external_source_id(ExternalRepoFormat::Cloudstream, "same");
        assert!(s < 0 && n < 0 && c < 0);
        assert_ne!(s, n);
        assert_ne!(n, c);
        assert_ne!(s, c);
    }

    #[test]
    fn md5_rfc1321_and_android_parity_golden_vectors() {
        assert_eq!(hex::encode(md5_digest(b"")), "d41d8cd98f00b204e9800998ecf8427e");
        assert_eq!(hex::encode(md5_digest(b"a")), "0cc175b9c0f1b6a831c399e269772661");
        assert_eq!(hex::encode(md5_digest(b"abc")), "900150983cd24fb0d6963f7d28e17f72");
        assert_eq!(hex::encode(md5_digest(b"message digest")), "f96b697d7cb7938d525a2f31aaf161d0");
        assert_eq!(hex::encode(md5_digest(b"abcdefghijklmnopqrstuvwxyz")), "c3fcd3d76192e4007dfb496cca67e13b");

        // Exact bit-for-bit parity with Android `ExternalSourceId.compute`
        assert_eq!(compute_external_source_id(ExternalRepoFormat::Stremio, "com.linvo.cinemeta"), -8907140697994967451);
        assert_eq!(compute_external_source_id(ExternalRepoFormat::NuvioJs, "https://example.invalid/nuvio.json:MyProvider"), -1313600164203261613);
        assert_eq!(compute_external_source_id(ExternalRepoFormat::Cloudstream, "https://example.invalid/cs3.json:MyCs3"), -6566717433220500805);

        // Legacy SHA-256 preserved solely for lossless migration
        assert_eq!(compute_legacy_sha256_external_source_id(ExternalRepoFormat::Stremio, "com.linvo.cinemeta"), -8447721665481007339);
        assert_eq!(compute_legacy_sha256_external_source_id(ExternalRepoFormat::NuvioJs, "https://example.invalid/nuvio.json:MyProvider"), -7928702941769763397);
        assert_eq!(compute_legacy_sha256_external_source_id(ExternalRepoFormat::Cloudstream, "https://example.invalid/cs3.json:MyCs3"), -5390123545370860954);
    }

    #[test]
    fn detects_formats_and_blocks_unsafe_inputs() {
        assert_eq!(
            detect_repo_format(
                "https://x.test/manifest.json",
                r#"{"id":"a","name":"A","version":"1.0.0","types":["series"],"resources":["stream"],"catalogs":[]}"#
            ).unwrap(),
            Some(ExternalRepoFormat::Stremio)
        );
        assert_eq!(
            detect_repo_format(
                "http://127.0.0.1:49281/nuvio/manifest.json",
                r#"{"name":"Lab Nuvio","scrapers":[{"id":"peachify","filename":"peachify.js"}]}"#
            ).unwrap(),
            Some(ExternalRepoFormat::NuvioJs)
        );
        assert_eq!(
            detect_repo_format("https://x.test/repo.json", r#"{"name":"CS","pluginLists":["https://x/p.json"]}"#).unwrap(),
            Some(ExternalRepoFormat::Cloudstream)
        );
        assert!(detect_repo_format("https://x.test/bad", "<html>login</html>").is_err());
        assert!(validate_external_url("http://evil.example.com/repo.json").is_err());
        assert!(validate_external_url("http://127.0.0.1:8080/manifest.json").is_ok());
        assert!(validate_nuvio_js_source("const fs = require('fs');").is_err());
        assert!(validate_nuvio_js_source("function getStreams() { return []; }").is_ok());
    }

    #[test]
    fn validates_cs3_and_blocks_zip_slip() {
        let mut f = NamedTempFile::new().unwrap();
        {
            let mut z = zip::ZipWriter::new(&mut f);
            let opt = zip::write::SimpleFileOptions::default();
            z.start_file("manifest.json", opt).unwrap();
            z.write_all(br#"{"pluginClassName":"com.ex.P","version":3}"#).unwrap();
            z.start_file("classes.dex", opt).unwrap();
            z.write_all(b"dex\n035\0").unwrap();
            z.finish().unwrap();
        }
        let info = validate_cs3_archive(f.path()).unwrap();
        assert_eq!(info.plugin_class_name, "com.ex.P");
        assert!(info.has_dex && !info.has_native_libs);

        let mut bad = NamedTempFile::new().unwrap();
        {
            let mut z = zip::ZipWriter::new(&mut bad);
            let opt = zip::write::SimpleFileOptions::default();
            z.start_file("../escape.sh", opt).unwrap();
            z.write_all(b"boom").unwrap();
            z.finish().unwrap();
        }
        assert!(validate_cs3_archive(bad.path()).is_err());
    }

    #[test]
    fn executes_nuvio_js_plugin_in_sandboxed_boa_engine() {
        let plugin = r#"
            function getStreams(id) {
                return [{ title: "1080p MP4 (" + id + ")", url: "https://example.test/v.mp4" }];
            }
        "#;
        let out = execute_nuvio_js_sandboxed(plugin, r#"getStreams("ep-1")"#).unwrap();
        let arr = out.as_array().unwrap();
        assert_eq!(arr.len(), 1);
        assert_eq!(arr[0]["title"], "1080p MP4 (ep-1)");

        // Infinite loop must be killed cleanly by runtime limit
        assert!(execute_nuvio_js_sandboxed("function spin() { while(true){} }", "spin()").is_err());

        // SSRF guard must block private/loopback/metadata IPs unconditionally
        assert!(is_ip_ssrf_blocked("127.0.0.1".parse().unwrap()));
        assert!(is_ip_ssrf_blocked("169.254.169.254".parse().unwrap()));
        assert!(is_ip_ssrf_blocked("10.0.0.5".parse().unwrap()));
        assert!(is_ip_ssrf_blocked("192.168.1.1".parse().unwrap()));
        assert!(!is_ip_ssrf_blocked("1.1.1.1".parse().unwrap()));
        assert!(ssrf_guarded_fetch_text("http://169.254.169.254/latest/meta-data", None, false).is_err());
        assert!(ssrf_guarded_fetch_text("https://127.0.0.1:9999/secret", None, false).is_err());
    }

    #[test]
    fn nuvio_polyfill_supports_url_base64_cheerio_and_blocks_fs() {
        let plugin = r#"
            const cheerio = require('cheerio');
            const CryptoJS = require('crypto-js');
            function extractDemo() {
                const u = new URL('/watch?ep=3&lang=pt', 'https://demo.example/base');
                const enc = btoa('nox-test');
                const dec = atob(enc);
                const $ = cheerio.load('<div class="card"><a href="/v/1" data-q="1080p">Ep 3</a></div>');
                const first = $('.card a').first();
                return {
                    href: u.toString(),
                    ep: u.searchParams.get('ep'),
                    b64ok: dec === 'nox-test',
                    hex: CryptoJS.enc.Hex.stringify('AB'),
                    link: first.attr('href'),
                    quality: first.attr('data-q'),
                    label: first.text(),
                };
            }
            module.exports = { extractDemo };
        "#;
        let out = execute_nuvio_js_sandboxed(plugin, "module.exports.extractDemo()").unwrap();
        assert_eq!(out["href"], "https://demo.example/watch?ep=3&lang=pt");
        assert_eq!(out["ep"], "3");
        assert_eq!(out["b64ok"], true);
        assert_eq!(out["hex"], "4142");
        assert_eq!(out["link"], "/v/1");
        assert_eq!(out["quality"], "1080p");
        assert_eq!(out["label"], "Ep 3");
        assert!(execute_nuvio_js_sandboxed("function bad(){ return require('fs'); }", "bad()").is_err());

        // Async Promise resolution via run_jobs()
        let async_plugin = r#"
            async function getStreams(id) {
                const v = await Promise.resolve({ title: "Async " + id, url: "https://example.test/a.m3u8" });
                return [v];
            }
        "#;
        let aout = execute_nuvio_js_sandboxed(async_plugin, r#"getStreams("ep-7")"#).unwrap();
        assert_eq!(aout[0]["title"], "Async ep-7");
    }

    #[test]
    fn stremio_manifest_supports_full_resources_extras_and_canonical_url() {
        let c1 = canonicalize_stremio_url("stremio://Example.COM/cfg/manifest.json").unwrap();
        let c2 = canonicalize_stremio_url("https://example.com/cfg/").unwrap();
        assert_eq!(c1, "https://example.com/cfg/manifest.json");
        assert_eq!(c1, c2);
        let m = parse_stremio_manifest(
            &c1,
            r#"{"id":"org.demo","name":"Demo","version":"1.2.3","types":["movie","series"],"idPrefixes":["tt"],"resources":[{"name":"stream","types":["movie"],"idPrefixes":["tt"]},{"name":"subtitles"}],"catalogs":[{"type":"movie","id":"top","name":"Top","extra":[{"name":"search","isRequired":false},{"name":"genre","isRequired":true}]}]}"#,
        ).unwrap();
        assert_eq!(m.resources.len(), 2);
        assert_eq!(m.resources[0].types, vec!["movie"]);
        assert_eq!(m.catalogs[0].supports_search, true);
        assert_eq!(m.catalogs[0].extra_required, vec!["genre"]);
        assert!(is_resource_supported(&m, "stream", "movie", Some("tt123456")));
        assert!(!is_resource_supported(&m, "stream", "series", Some("tt123456")));
        assert!(!is_resource_supported(&m, "stream", "movie", Some("kitsu:1")));
        assert_eq!(encode_path_segment("kitsu:123/a b"), "kitsu:123%2Fa%20b");
    }

    #[test]
    fn parses_lietrepo_style_plugins_and_nuvio_cheerio_extensions() {
        let raw = r#"[
          {"internalName":"AnimeFire","name":"AnimeFire","version":2,"language":"pt-br","tvTypes":["Animes"],"authors":["lawlietbr"],"fileHash":"sha256-F3BA41BDB27387CEE96901B6063D4741F9D1ED860D840B5D2EF6ABFA2BEE0342","fileSize":41902,"status":1,"url":"https://github.com/lawlietbr/lietrepo/raw/refs/heads/main/builds/AnimeFire.cs3"}
        ]"#;
        let parsed = parse_cloudstream_plugins_json("repo1", "https://example.test/repo.json", raw).unwrap();
        assert_eq!(parsed.len(), 1);
        assert_eq!(parsed[0].file_hash, "f3ba41bdb27387cee96901b6063d4741f9d1ed860d840b5d2ef6abfa2bee0342");
        assert_eq!(parsed[0].format, "CloudStream");

        let plugin = r#"
          const cheerio = require('cheerio');
          function getStreams(id, type, s, e) {
            const $ = cheerio.load('<div class="wrap"><span class="lbl">Dub</span><a href="/x.m3u8">Play 1080p</a></div>');
            const lbl = $('.lbl');
            const nxt = lbl.next('a');
            const hasContains = $('a:contains("1080p")').length === 1;
            return [{
              title: type + ':' + id + ':' + s + ':' + e + ':' + nxt.text() + ':' + hasContains + ':' + nxt.parent().is('.wrap') + ':' + (typeof window === 'object'),
              url: 'https://cdn.example' + nxt.attr('href'),
            }];
          }
          module.exports = { getStreams };
        "#;
        let out = execute_nuvio_plugin(plugin, "test", "550", "series", Some(1), Some(2), None, None).unwrap();
        assert_eq!(out[0]["title"], "tv:550:1:2:Play 1080p:true:true:true");
        assert_eq!(out[0]["url"], "https://cdn.example/x.m3u8");
    }

    #[test]
    fn ssrf_full_returns_non_2xx_and_headers_on_loopback() {
        use std::io::Write as _;
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let addr = listener.local_addr().unwrap();
        let srv = std::thread::spawn(move || {
            if let Ok((mut sock, _)) = listener.accept() {
                let mut buf = [0u8; 1024];
                let _ = sock.read(&mut buf);
                let _ = sock.write_all(b"HTTP/1.1 429 Too Many Requests\r\nX-Test-Hdr: OkVal\r\nContent-Length: 9\r\nConnection: close\r\n\r\nrate-wait");
            }
        });
        let resp = ssrf_guarded_fetch_full(&format!("http://{addr}/test"), "POST", Some(r#"{"X-Req":"1"}"#), Some("hi=1"), false, true).unwrap();
        let _ = srv.join();
        assert_eq!(resp["ok"], false);
        assert_eq!(resp["status"], 429);
        assert_eq!(resp["headers"]["x-test-hdr"], "OkVal");
        assert_eq!(resp["body"], "rate-wait");
        assert!(resp["bodyBase64"].as_str().unwrap().len() > 4);
    }

    #[test]
    fn nuvio_set_timeout_async_recursion_avoids_stack_overflow_and_honors_clear() {
        let plugin = r#"
          function getStreams() {
            return new Promise(function (resolve) {
              var count = 0;
              var cancelledHit = false;
              var badId = setTimeout(function () { cancelledHit = true; }, 0);
              clearTimeout(badId);
              function step() {
                count++;
                if (count >= 320) {
                  resolve([{ title: 'ticks=' + count + ':cancelled=' + cancelledHit, url: 'https://cdn.example/ok.m3u8' }]);
                  return;
                }
                setTimeout(step, 0);
              }
              setTimeout(step, 0);
            });
          }
          module.exports = { getStreams };
        "#;
        let out = execute_nuvio_plugin(plugin, "timer-test", "1", "movie", None, None, None, None).unwrap();
        assert_eq!(out.as_array().unwrap().len(), 1);
        assert_eq!(out[0]["title"], "ticks=320:cancelled=false");
        assert_eq!(out[0]["url"], "https://cdn.example/ok.m3u8");
    }

    #[test]
    fn nuvio_set_timeout_bounded_sleep_respects_budget() {
        let plugin = r#"
          function getStreams() {
            return new Promise(function (resolve) {
              var start = Date.now();
              setTimeout(function () {
                resolve([{ title: 'slept=' + (Date.now() - start), url: 'https://cdn.example/ok.m3u8' }]);
              }, 15);
            });
          }
          module.exports = { getStreams };
        "#;
        let out = execute_nuvio_plugin(plugin, "sleep-test", "1", "movie", None, None, None, None).unwrap();
        assert_eq!(out.as_array().unwrap().len(), 1);
        let t = out[0]["title"].as_str().unwrap();
        assert!(t.starts_with("slept="));
    }

    #[test]
    fn nuvio_safe_recursion_and_self_redefining_fn() {
        let mut expr = String::from("1");
        for _ in 0..120 {
            expr = format!("(function(x){{return x;}})({expr})");
        }
        let plugin = format!(
            "var __init = {expr};\nfunction _0x210b(){{const _0x296a20=['a','b'];_0x210b=function(){{return _0x296a20;}};return _0x210b();}}\nfunction getStreams() {{ return [{{ title: 'depth=' + __init + ':' + _0x210b().join(',') + ':' + _0x210b().length, url: 'https://cdn.example/d.m3u8' }}]; }}\nmodule.exports = {{ getStreams }};"
        );
        let out = execute_nuvio_plugin(&plugin, "depth-test", "1", "movie", None, None, None, None).unwrap();
        assert_eq!(out[0]["title"], "depth=1:a,b:2");
        assert_eq!(out[0]["url"], "https://cdn.example/d.m3u8");
    }

    #[test]
    fn nuvio_cryptojs_sha256_and_aes256_ctr_decrypt_match_vectors() {
        use aes::cipher::{KeyIvInit as _, StreamCipher as _};
        use sha2::Digest as _;
        let key_bytes = sha2::Sha256::digest(b"nox-secret");
        let iv_bytes = hex::decode("00112233445566778899aabb00000002").unwrap();
        let plain = br#"{"links":[{"url":"https://cdn.example/stream.m3u8"}]}"#;
        let mut ct = plain.to_vec();
        let mut cipher = ctr::Ctr128BE::<aes::Aes256>::new_from_slices(&key_bytes, &iv_bytes).unwrap();
        cipher.apply_keystream(&mut ct);
        let ct_hex = hex::encode(&ct);
        let plugin = format!(
            r#"
            const CryptoJS = require('crypto-js');
            function testCrypto() {{
                const h = CryptoJS.SHA256('test').toString(CryptoJS.enc.Hex);
                const key = CryptoJS.SHA256('nox-secret');
                const iv = CryptoJS.enc.Hex.parse('00112233445566778899aabb00000002');
                const ct = CryptoJS.enc.Hex.parse('{ct_hex}');
                const params = CryptoJS.lib.CipherParams.create({{ ciphertext: ct }});
                const dec = CryptoJS.AES.decrypt(params, key, {{
                    iv: iv,
                    mode: CryptoJS.mode.CTR,
                    padding: CryptoJS.pad.NoPadding,
                }}).toString(CryptoJS.enc.Utf8);
                return {{ hash: h, dec: dec, hexAb: CryptoJS.enc.Hex.stringify('AB') }};
            }}
            module.exports = {{ testCrypto }};
            "#
        );
        let out = execute_nuvio_js_sandboxed(&plugin, "module.exports.testCrypto()").unwrap();
        assert_eq!(out["hash"], "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08");
        assert_eq!(out["dec"], std::str::from_utf8(plain).unwrap());
        assert_eq!(out["hexAb"], "4142");
    }

    #[test]
    fn nuvio_cryptojs_md5_hmac_md5_and_default_export_match_rfc_vectors() {
        let plugin = r#"
            const cjs = require('crypto-js');
            function testMd5() {
                const m = cjs.default.MD5('abc').toString(cjs.enc.Hex);
                const h = cjs.default.HmacMD5('Hi There', cjs.enc.Hex.parse('0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b')).toString(cjs.enc.Hex);
                return { md5: m, hmac: h };
            }
            module.exports = { testMd5 };
        "#;
        let out = execute_nuvio_js_sandboxed(plugin, "module.exports.testMd5()").unwrap();
        assert_eq!(out["md5"], "900150983cd24fb0d6963f7d28e17f72");
        assert_eq!(out["hmac"], "9294727a3638bb1c13f48ef8158bfc9d");
    }

    #[test]
    fn stremio_meta_preserves_season_zero_null_and_rich_fields() {
        let sample = serde_json::json!({
            "meta": {
                "id": "tt1234567",
                "type": "series",
                "name": "86",
                "poster": "https://img.example/p.jpg",
                "background": "https://img.example/b.jpg",
                "genres": ["Action", "Sci-Fi"],
                "releaseInfo": "2021-",
                "imdbRating": 8.4,
                "runtime": "24 min",
                "cast": ["Shoya Chiba"],
                "director": ["Toshimasa Ishii"],
                "status": "Completed",
                "videos": [
                    { "id": "tt:0:1", "title": "OVA Special", "season": 0, "episode": 1, "overview": "Extra story" },
                    { "id": "tt:extra", "title": "Unnumbered Extra" },
                    { "id": "tt:1:1", "title": "Undertaker", "season": 1, "episode": 1, "released": "2021-04-11T00:00:00Z" }
                ]
            }
        });
        let parsed = parse_stremio_meta_value(&sample, "series", "tt1234567");
        assert_eq!(parsed.background, "https://img.example/b.jpg");
        assert_eq!(parsed.genres, vec!["Action", "Sci-Fi"]);
        assert_eq!(parsed.imdb_rating, "8.4");
        assert_eq!(parsed.runtime, "24 min");
        assert_eq!(parsed.videos.len(), 3);
        assert_eq!(parsed.videos[0].season, Some(0));
        assert_eq!(parsed.videos[0].episode, Some(1));
        assert_eq!(parsed.videos[0].overview, "Extra story");
        assert_eq!(parsed.videos[1].season, None);
        assert_eq!(parsed.videos[1].episode, None);
        assert_eq!(parsed.videos[2].season, Some(1));
        assert_eq!(parsed.videos[2].released, "2021-04-11T00:00:00Z");

        let movie = serde_json::json!({ "meta": { "id": "tt999", "type": "movie", "name": "Film" } });
        let parsed_movie = parse_stremio_meta_value(&movie, "movie", "tt999");
        assert!(parsed_movie.videos.is_empty());
        assert_eq!(parsed_movie.website, "");

        let with_web = serde_json::json!({ "meta": { "id": "tt1", "type": "movie", "name": "Web", "website": "https://example.org/movie/1" } });
        assert_eq!(parse_stremio_meta_value(&with_web, "movie", "tt1").website, "https://example.org/movie/1");

        let unsafe_web = serde_json::json!({ "meta": { "id": "tt2", "type": "movie", "name": "Bad", "website": "javascript:alert(1)", "links": [{"category": "imdb", "url": "https://www.imdb.com/title/tt2/"}] } });
        assert_eq!(parse_stremio_meta_value(&unsafe_web, "movie", "tt2").website, "https://www.imdb.com/title/tt2/");
    }

    #[test]
    fn nuvio_catalog_search_and_meta_helpers_work_and_keep_sandbox() {
        let src = r#"
            async function getCatalog(page) { return [{ id: 'n-' + page, name: 'Demo Café', type: 'movie' }]; }
            async function search(q, page) { return [{ id: 's-1', name: q + ' #' + page, type: 'series' }]; }
            async function getMeta(id, mt) { return { id: id, type: mt, name: 'Meta ' + id, website: 'https://example.org/' + id }; }
            module.exports = { getCatalog, search, getMeta };
        "#;
        let cat = execute_nuvio_catalog(src, "demo", Some(2), None, None).unwrap();
        assert_eq!(cat[0]["id"], "n-2");
        assert_eq!(cat[0]["name"], "Demo Café");
        let sr = execute_nuvio_search(src, "demo", "AÇÃO", Some(1), None, None).unwrap();
        assert_eq!(sr[0]["name"], "AÇÃO #1");
        let meta = execute_nuvio_meta(src, "demo", "tt777", "series", None, None).unwrap();
        assert_eq!(meta["website"], "https://example.org/tt777");
        assert!(execute_nuvio_catalog("require('fs');", "bad", None, None, None).is_err());
    }

    #[test]
    fn nuvio_manifest_language_array_preserves_pt_and_text_decoder_works() {
        let raw = r#"{
          "name": "Demo Nuvio",
          "scrapers": [
            {"id":"videasy","name":"VIDEASY","contentLanguage":["en","de","pt"],"filename":"providers/videasy.js","supportedTypes":["movie","tv"]},
            {"id":"multi","name":"Multi","contentLanguage":["en","hi"],"filename":"providers/multi.js","supportedTypes":["movie"]}
          ]
        }"#;
        let (_, parsed) = parse_nuvio_repo_plugins_json("r1", "https://example.test/manifest.json", raw).unwrap();
        assert_eq!(parsed.len(), 2);
        assert_eq!(parsed[0].language, "pt");
        assert_eq!(parsed[1].language, "all");

        let src = r#"
          function testEnc() {
            const enc = new TextEncoder();
            const dec = new TextDecoder('utf-8');
            const bytes = enc.encode('Ação 🇧🇷');
            const out = dec.decode(bytes);
            const b = Buffer.from('Nox');
            return { out, ok: Buffer.isBuffer(b), b64: b.toString('base64') };
          }
          module.exports = { testEnc };
        "#;
        let out = execute_nuvio_js_sandboxed(src, "module.exports.testEnc()").unwrap();
        assert_eq!(out["out"], "Ação 🇧🇷");
        assert_eq!(out["ok"], true);
        assert_eq!(out["b64"], "Tm94");
    }

    #[test]
    fn nuvio_real_downloaded_scrapers_load_in_boa_and_pure_js_sha256_matches() {
        let sha_out = execute_nuvio_js_sandboxed(
            "module.exports = { h: () => require('crypto-js/sha256')('abc').toString() };",
            "module.exports.h()",
        ).unwrap();
        assert_eq!(sha_out, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");

        let substr_out = execute_nuvio_js_sandboxed(
            "module.exports = { s: () => 'abcdef'.substr(2, 3) + '|' + 'abcdef'.substr(-2) + '|' + 'abcdef'.substr(1, -5) };",
            "module.exports.s()",
        ).unwrap();
        assert_eq!(substr_out, "cde|ef|");

        let Ok(samples_dir) = std::env::var("NOX_NUVIO_SAMPLES_DIR") else {
            return;
        };
        let dir = std::path::Path::new(&samples_dir);
        if !dir.is_dir() {
            return;
        }
        let mut ok_count = 0usize;
        let mut failures: Vec<String> = Vec::new();
        let mut paths: Vec<_> = std::fs::read_dir(dir)
            .unwrap()
            .filter_map(|e| e.ok().map(|x| x.path()))
            .filter(|p| p.extension().and_then(|s| s.to_str()) == Some("js"))
            .collect();
        paths.sort();
        for p in paths {
            let src = std::fs::read_to_string(&p).unwrap();
            let name = p.file_name().unwrap().to_string_lossy().to_string();
            let t0 = std::time::Instant::now();
            let res = execute_nuvio_js_sandboxed(
                &src,
                "({ getStreams: typeof ((typeof module!=='undefined'&&module&&module.exports&&module.exports.getStreams)||globalThis.getStreams) })",
            );
            let ms = t0.elapsed().as_millis();
            match res {
                Ok(v) if v["getStreams"] == "function" => {
                    eprintln!("BOA_OK {name} ({ms}ms)");
                    ok_count += 1;
                }
                Ok(v) => {
                    eprintln!("BOA_BAD {name} ({ms}ms): {v}");
                    failures.push(format!("{name}: unexpected {v}"));
                }
                Err(e) => {
                    eprintln!("BOA_ERR {name} ({ms}ms): {e}");
                    // Large bundled node-forge obfuscated scripts (e.g. Peachify 720 KB) may exceed debug Boa 25s limit;
                    // record exact error instead of hanging the suite.
                    failures.push(format!("{name} ({ms}ms): {e}"));
                }
            }
        }
        eprintln!("BOA_SUMMARY ok={ok_count} failures={}", failures.len());
        assert!(ok_count >= 8, "Expected 8/8 real Nuvio scrapers loaded in Boa, got {ok_count}; failures={failures:#?}");
    }

    #[test]
    fn nuvio_repeated_ids_across_repos_have_distinct_identities_and_source_ids() {
        let manifest_a = r#"{"name":"Repo A","scrapers":[{"id":"4khdhub","name":"4KHDHub","filename":"a/4khdhub.js"},{"id":"videasy","name":"VIDEASY","filename":"a/videasy.js"},{"id":"peachify","name":"Peachify","filename":"a/peachify.js"}]}"#;
        let manifest_b = r#"{"name":"Repo B","scrapers":[{"id":"4khdhub","name":"4KHDHub","filename":"b/4khdhub.js"},{"id":"videasy","name":"VidEasy","filename":"b/videasy.js"},{"id":"peachify","name":"🍑 Peachify","filename":"b/peachify.js"}]}"#;
        let (_, pa) = parse_nuvio_repo_plugins_json("repo_a", "https://repo-a.example/manifest.json", manifest_a).unwrap();
        let (_, pb) = parse_nuvio_repo_plugins_json("repo_b", "https://repo-b.example/manifest.json", manifest_b).unwrap();
        assert_eq!(pa.len(), 3);
        assert_eq!(pb.len(), 3);
        for (a, b) in pa.iter().zip(pb.iter()) {
            assert_eq!(a.internal_name, b.internal_name);
            assert_ne!(a.id, b.id, "repo-scoped plugin id must differ for {}", a.internal_name);
            assert_ne!(a.source_id, b.source_id, "source_id must differ for {}", a.internal_name);
            assert_ne!(a.url, b.url);
        }
    }
}
