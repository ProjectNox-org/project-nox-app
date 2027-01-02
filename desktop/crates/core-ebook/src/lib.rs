//! Clean multiplatform ebook engine powered by vendored libmobi v0.12 (LGPL-3.0, NO DRM bypass).
//! Supports `.mobi` (Mobipocket), `.azw` (Amazon Kindle), `.azw3` (KF8), plus unified reading of
//! `.epub`, `.html`, `.htm`, and `.txt`.
//!
//! Security & performance guarantees:
//! - Compiled WITHOUT `encryption.c` / `USE_ENCRYPTION` (zero DRM removal/decryption).
//! - Encrypted/DRM files return `EbookError::DrmProtected` with a clear Portuguese message.
//! - Original files are NEVER modified; converted EPUB + extracted images/cover live in cache.
//! - Progressive loading (`inspect_ebook` -> `load_ebook_chapter`) keeps memory bounded on huge books.
//! - Strict HTML sanitization strips `<script>`, `<iframe>`, `<object>`, `<embed>`, `on*=`, and `javascript:`.

use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::io::{Read, Write};
use std::os::raw::{c_char, c_int, c_uchar, c_void};
use std::path::{Path, PathBuf};
use thiserror::Error;
use zip::write::SimpleFileOptions;
use zip::{ZipArchive, ZipWriter};

const MAX_INPUT_BYTES: u64 = 200 * 1024 * 1024;
const MAX_RESOURCE_BYTES: usize = 32 * 1024 * 1024;
const MAX_TOTAL_BYTES: usize = 150 * 1024 * 1024;
const MAX_CHAPTERS: usize = 2000;
const MAX_SEARCH_HITS: usize = 100;

#[derive(Debug, Error)]
pub enum EbookError {
    #[error("Este arquivo está protegido por DRM e não pode ser aberto. O Project Nox não remove nem contorna proteções DRM.")]
    DrmProtected(String),
    #[error("Arquivo de livro inválido ou corrompido: {0}")]
    Corrupted(String),
    #[error("Arquivo excede o limite de segurança: {0}")]
    TooLarge(String),
    #[error("Formato não suportado: {0}")]
    Unsupported(String),
    #[error("Erro de E/S: {0}")]
    Io(String),
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum EbookFormat {
    Epub,
    Mobi,
    Azw,
    Azw3,
    Html,
    Txt,
}

impl EbookFormat {
    pub fn as_str(&self) -> &'static str {
        match self {
            EbookFormat::Epub => "epub",
            EbookFormat::Mobi => "mobi",
            EbookFormat::Azw => "azw",
            EbookFormat::Azw3 => "azw3",
            EbookFormat::Html => "html",
            EbookFormat::Txt => "txt",
        }
    }

    pub fn is_mobi_family(&self) -> bool {
        matches!(self, EbookFormat::Mobi | EbookFormat::Azw | EbookFormat::Azw3)
    }

    pub fn from_extension(ext: &str) -> Option<Self> {
        match ext.trim().trim_start_matches('.').to_ascii_lowercase().as_str() {
            "epub" => Some(EbookFormat::Epub),
            "mobi" | "prc" => Some(EbookFormat::Mobi),
            "azw" => Some(EbookFormat::Azw),
            "azw3" => Some(EbookFormat::Azw3),
            "html" | "htm" => Some(EbookFormat::Html),
            "txt" => Some(EbookFormat::Txt),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EbookTocItem {
    pub title: String,
    pub chapter_index: usize,
    pub level: u32,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EbookMetadata {
    pub title: String,
    pub author: String,
    pub description: String,
    pub language: String,
    pub publisher: String,
    pub subject: String,
    pub format: String,
    pub is_kf8: bool,
    pub cover_path: Option<String>,
    pub cover_mime: Option<String>,
    pub chapter_count: usize,
    pub original_path: String,
    pub cached_epub_path: Option<String>,
    pub toc: Vec<EbookTocItem>,
    pub cache_hit: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EbookChapter {
    pub index: usize,
    pub title: String,
    pub html: String,
    pub text: String,
    pub image_paths: Vec<String>,
    pub chapter_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EbookSearchHit {
    pub chapter_index: usize,
    pub chapter_title: String,
    pub snippet: String,
    pub match_count: usize,
}

// --- Minimal safe FFI bindings to vendored libmobi v0.12 ---
const MOBI_SUCCESS: c_int = 0;
const MOBI_FILE_ENCRYPTED: c_int = 5;
const MOBI_NOTSET: u32 = u32::MAX;
const EXTH_COVEROFFSET: c_int = 201;

const T_HTML: c_int = 1;
const T_CSS: c_int = 2;
const T_SVG: c_int = 3;
const T_JPG: c_int = 6;
const T_GIF: c_int = 7;
const T_PNG: c_int = 8;
const T_BMP: c_int = 9;

#[repr(C)]
struct MobiPdbRecord {
    offset: u32,
    size: usize,
    attributes: u8,
    uid: u32,
    data: *mut c_uchar,
    next: *mut MobiPdbRecord,
}

#[repr(C)]
struct MobiExthHeader {
    tag: u32,
    size: u32,
    data: *mut c_void,
    next: *mut MobiExthHeader,
}

#[repr(C)]
struct MobiIndexTag {
    tagid: usize,
    tagvalues_count: usize,
    tagvalues: *mut u32,
}

#[repr(C)]
struct MobiIndexEntry {
    label: *mut c_char,
    tags_count: usize,
    tags: *mut MobiIndexTag,
}

#[repr(C)]
struct MobiIndx {
    _type: usize,
    entries_count: usize,
    encoding: c_int,
    total_entries_count: usize,
    ordt_offset: usize,
    ligt_offset: usize,
    ligt_entries_count: usize,
    cncx_records_count: usize,
    cncx_record: *mut MobiPdbRecord,
    entries: *mut MobiIndexEntry,
    orth_index_name: *mut c_char,
}

#[repr(C)]
struct MobiPart {
    uid: usize,
    filetype: c_int,
    size: usize,
    data: *mut c_uchar,
    next: *mut MobiPart,
}

#[repr(C)]
struct MobiRawml {
    version: usize,
    fdst: *mut c_void,
    skel: *mut MobiIndx,
    frag: *mut MobiIndx,
    guide: *mut MobiIndx,
    ncx: *mut MobiIndx,
    orth: *mut MobiIndx,
    infl: *mut MobiIndx,
    flow: *mut MobiPart,
    markup: *mut MobiPart,
    resources: *mut MobiPart,
}

#[repr(C)]
struct MobiHeader {
    mobi_magic: [c_char; 5],
    header_length: *mut u32,
    mobi_type: *mut u32,
    text_encoding: *mut c_int,
    uid: *mut u32,
    version: *mut u32,
    orth_index: *mut u32,
    infl_index: *mut u32,
    names_index: *mut u32,
    keys_index: *mut u32,
    extra0_index: *mut u32,
    extra1_index: *mut u32,
    extra2_index: *mut u32,
    extra3_index: *mut u32,
    extra4_index: *mut u32,
    extra5_index: *mut u32,
    non_text_index: *mut u32,
    full_name_offset: *mut u32,
    full_name_length: *mut u32,
    locale: *mut u32,
    dict_input_lang: *mut u32,
    dict_output_lang: *mut u32,
    min_version: *mut u32,
    image_index: *mut u32,
}

#[repr(C)]
struct MobiData {
    use_kf8: bool,
    kf8_boundary_offset: u32,
    drm_key: *mut c_uchar,
    ph: *mut c_void,
    rh: *mut c_void,
    mh: *mut MobiHeader,
    eh: *mut MobiExthHeader,
    rec: *mut MobiPdbRecord,
    next: *mut MobiData,
    internals: *mut c_void,
}

extern "C" {
    fn mobi_init() -> *mut MobiData;
    fn mobi_free(m: *mut MobiData);
    fn mobi_load_file(m: *mut MobiData, file: *mut c_void) -> c_int;
    #[cfg(not(windows))]
    fn mobi_load_filename(m: *mut MobiData, path: *const c_char) -> c_int;
    #[cfg(windows)]
    fn _wfopen(filename: *const u16, mode: *const u16) -> *mut c_void;
    #[cfg(windows)]
    fn fclose(stream: *mut c_void) -> c_int;
    fn mobi_is_encrypted(m: *const MobiData) -> bool;
    fn mobi_init_rawml(m: *const MobiData) -> *mut MobiRawml;
    fn mobi_free_rawml(rawml: *mut MobiRawml);
    fn mobi_parse_rawml(rawml: *mut MobiRawml, m: *const MobiData) -> c_int;
    fn mobi_is_rawml_kf8(rawml: *const MobiRawml) -> bool;
    fn mobi_get_exthrecord_by_tag(m: *const MobiData, tag: c_int) -> *mut MobiExthHeader;
    fn mobi_decode_exthvalue(data: *const c_uchar, size: usize) -> u32;
    fn mobi_get_record_by_seqnumber(m: *const MobiData, uid: usize) -> *mut MobiPdbRecord;
    fn mobi_meta_get_title(m: *const MobiData) -> *mut c_char;
    fn mobi_meta_get_author(m: *const MobiData) -> *mut c_char;
    fn mobi_meta_get_description(m: *const MobiData) -> *mut c_char;
    fn mobi_meta_get_language(m: *const MobiData) -> *mut c_char;
    fn mobi_meta_get_publisher(m: *const MobiData) -> *mut c_char;
    fn mobi_meta_get_subject(m: *const MobiData) -> *mut c_char;
    fn mobi_get_cncx_string_flat(cncx_record: *const MobiPdbRecord, offset: u32, length: usize) -> *mut c_char;
    fn free(ptr: *mut c_void);
}

struct MobiGuard(*mut MobiData);
impl Drop for MobiGuard {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe { mobi_free(self.0) };
        }
    }
}

struct RawmlGuard(*mut MobiRawml);
impl Drop for RawmlGuard {
    fn drop(&mut self) {
        if !self.0.is_null() {
            unsafe { mobi_free_rawml(self.0) };
        }
    }
}

unsafe fn take_c_str(ptr: *mut c_char) -> String {
    if ptr.is_null() {
        return String::new();
    }
    let s = CStr::from_ptr(ptr).to_string_lossy().trim().to_string();
    free(ptr as *mut c_void);
    s
}

/// Detects format via magic bytes first (PalmDB `BOOKMOBI`/`TEXtREAd`, ZIP `PK..`), then extension.
pub fn detect_ebook_format(path: &Path) -> Option<EbookFormat> {
    let ext = path.extension().and_then(|s| s.to_str()).unwrap_or("").to_ascii_lowercase();
    let mut hdr = [0u8; 72];
    let n = std::fs::File::open(path)
        .ok()
        .and_then(|mut f| f.read(&mut hdr).ok())
        .unwrap_or(0);
    if n >= 68 {
        let ident = &hdr[60..68];
        if ident == b"BOOKMOBI" || ident == b"TEXtREAd" {
            return match ext.as_str() {
                "azw" => Some(EbookFormat::Azw),
                "azw3" => Some(EbookFormat::Azw3),
                _ => Some(EbookFormat::Mobi),
            };
        }
    }
    if n >= 4 && hdr[..4] == [0x50, 0x4B, 0x03, 0x04] && ext == "epub" {
        return Some(EbookFormat::Epub);
    }
    EbookFormat::from_extension(&ext)
}

fn cache_key_for(path: &Path) -> Result<String, EbookError> {
    let canon = std::fs::canonicalize(path).unwrap_or_else(|_| path.to_path_buf());
    let meta = std::fs::metadata(path).map_err(|e| EbookError::Io(e.to_string()))?;
    let mtime = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let mut hasher = Sha256::new();
    hasher.update(canon.to_string_lossy().as_bytes());
    hasher.update(format!("|{}|{}|v2", meta.len(), mtime).as_bytes());
    Ok(hex::encode(hasher.finalize())[..24].to_string())
}

fn xml_escape(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

fn decode_html_entities(s: &str) -> String {
    let mut out = s
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'");
    // Numeric decimal/hex entities
    let mut result = String::with_capacity(out.len());
    let bytes = out.as_bytes();
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'&' && i + 3 < bytes.len() && bytes[i + 1] == b'#' {
            if let Some(semi_rel) = out[i..].find(';') {
                if semi_rel <= 12 {
                    let body = &out[i + 2..i + semi_rel];
                    let cp = if let Some(hex_s) = body.strip_prefix('x').or_else(|| body.strip_prefix('X')) {
                        u32::from_str_radix(hex_s, 16).ok()
                    } else {
                        body.parse::<u32>().ok()
                    };
                    if let Some(ch) = cp.and_then(char::from_u32) {
                        result.push(ch);
                        i += semi_rel + 1;
                        continue;
                    }
                }
            }
        }
        let ch = out[i..].chars().next().unwrap();
        result.push(ch);
        i += ch.len_utf8();
    }
    out = result;
    out
}

/// Strictly strips `<script>`, `<iframe>`, `<object>`, `<embed>`, `<style>`, event handlers (`on*=`),
/// and unsafe URI schemes (`javascript:`, `vbscript:`, `data:text/html`).
pub fn sanitize_book_html(raw: &str) -> String {
    let mut out = raw.to_string();
    for tag in ["script", "iframe", "object", "embed", "style"] {
        loop {
            let lower = out.to_ascii_lowercase();
            let open = format!("<{tag}");
            let close = format!("</{tag}>");
            let Some(start) = lower.find(&open) else { break };
            let next_byte = lower.as_bytes().get(start + open.len()).copied();
            if let Some(nb) = next_byte {
                if nb.is_ascii_alphanumeric() {
                    // Not exact tag match (e.g. <styles>)
                    break;
                }
            }
            if let Some(end_rel) = lower[start..].find(&close) {
                out.replace_range(start..start + end_rel + close.len(), "");
            } else if let Some(gt) = lower[start..].find('>') {
                out.replace_range(start..start + gt + 1, "");
            } else {
                out.truncate(start);
                break;
            }
        }
    }
    // Strip inline on*= event attributes safely
    let bytes = out.as_bytes();
    let mut cleaned = String::with_capacity(out.len());
    let mut i = 0usize;
    let mut in_tag = false;
    while i < bytes.len() {
        let ch = out[i..].chars().next().unwrap();
        let len = ch.len_utf8();
        if ch == '<' {
            in_tag = true;
            cleaned.push(ch);
            i += len;
            continue;
        }
        if ch == '>' {
            in_tag = false;
            cleaned.push(ch);
            i += len;
            continue;
        }
        if in_tag && ch.is_ascii_whitespace() {
            let mut j = i;
            while j < bytes.len() && bytes[j].is_ascii_whitespace() {
                j += 1;
            }
            if j + 3 <= bytes.len()
                && bytes[j].eq_ignore_ascii_case(&b'o')
                && bytes[j + 1].eq_ignore_ascii_case(&b'n')
                && bytes[j + 2].is_ascii_alphabetic()
            {
                let mut k = j + 2;
                while k < bytes.len() && (bytes[k].is_ascii_alphanumeric() || bytes[k] == b'_' || bytes[k] == b'-') {
                    k += 1;
                }
                let mut m = k;
                while m < bytes.len() && bytes[m].is_ascii_whitespace() {
                    m += 1;
                }
                if m < bytes.len() && bytes[m] == b'=' {
                    m += 1;
                    while m < bytes.len() && bytes[m].is_ascii_whitespace() {
                        m += 1;
                    }
                    if m < bytes.len() && (bytes[m] == b'"' || bytes[m] == b'\'') {
                        let q = bytes[m];
                        m += 1;
                        while m < bytes.len() && bytes[m] != q {
                            m += 1;
                        }
                        if m < bytes.len() {
                            m += 1;
                        }
                    } else {
                        while m < bytes.len() && !bytes[m].is_ascii_whitespace() && bytes[m] != b'>' {
                            m += 1;
                        }
                    }
                    i = m;
                    continue;
                }
            }
        }
        cleaned.push(ch);
        i += len;
    }
    let mut final_out = cleaned;
    for scheme in ["javascript:", "vbscript:", "data:text/html"] {
        loop {
            let lower = final_out.to_ascii_lowercase();
            let Some(pos) = lower.find(scheme) else { break };
            final_out.replace_range(pos..pos + scheme.len(), "");
        }
    }
    final_out
}

pub fn html_to_readable_text(raw_html: &str, image_dir: Option<&Path>) -> (String, Vec<String>) {
    let mut clean = sanitize_book_html(raw_html);
    for tag in ["head", "title"] {
        loop {
            let low = clean.to_ascii_lowercase();
            let open = format!("<{tag}");
            let close = format!("</{tag}>");
            let Some(start) = low.find(&open) else { break };
            if let Some(nb) = low.as_bytes().get(start + open.len()).copied() {
                if nb.is_ascii_alphanumeric() {
                    break;
                }
            }
            if let Some(end_rel) = low[start..].find(&close) {
                clean.replace_range(start..start + end_rel + close.len(), "");
            } else if let Some(gt) = low[start..].find('>') {
                clean.replace_range(start..start + gt + 1, "");
            } else {
                clean.truncate(start);
                break;
            }
        }
    }
    let mut images = Vec::new();
    let mut with_tokens = String::with_capacity(clean.len());
    let lower_clean = clean.to_ascii_lowercase();
    let mut cursor = 0usize;
    while cursor < clean.len() {
        if let Some(rel) = lower_clean[cursor..].find("<img") {
            let abs = cursor + rel;
            with_tokens.push_str(&clean[cursor..abs]);
            if let Some(end_rel) = clean[abs..].find('>') {
                let tag = &clean[abs..=abs + end_rel];
                if let Some(src) = extract_attr(tag, "src") {
                    let resolved = if src.starts_with("http://") || src.starts_with("https://") || src.starts_with("file://") {
                        Some(src)
                    } else if let Some(idir) = image_dir {
                        let fname = src.rsplit('/').next().unwrap_or(&src);
                        let p = idir.join(fname);
                        if p.is_file() {
                            let ps = p.to_string_lossy().to_string();
                            images.push(ps.clone());
                            Some(format!("file://{}", ps.replace('\\', "/")))
                        } else {
                            None
                        }
                    } else {
                        None
                    };
                    if let Some(u) = resolved {
                        with_tokens.push_str(&format!("\n\n[[IMG:{u}]]\n\n"));
                    }
                }
                cursor = abs + end_rel + 1;
                continue;
            }
        }
        with_tokens.push_str(&clean[cursor..]);
        break;
    }

    // Preserve block breaks while keeping inline formatting cleanly stripped to readable text.
    let mut spaced = with_tokens;
    for marker in [
        "</p>", "</P>", "</div>", "</DIV>", "</h1>", "</H1>", "</h2>", "</H2>",
        "</h3>", "</H3>", "</h4>", "</H4>", "</h5>", "</H5>", "</h6>", "</H6>",
        "</li>", "</LI>", "</blockquote>", "</BLOCKQUOTE>", "<br>", "<br/>", "<br />",
        "<BR>", "<BR/>", "<hr>", "<hr/>", "<hr />", "</tr>", "</TR>",
    ] {
        spaced = spaced.replace(marker, "\n\n");
    }
    // Strip remaining tags
    let mut out = String::with_capacity(spaced.len());
    let mut in_tag = false;
    for ch in spaced.chars() {
        match ch {
            '<' => in_tag = true,
            '>' => in_tag = false,
            _ if !in_tag => out.push(ch),
            _ => {}
        }
    }
    let decoded = decode_html_entities(&out);
    let mut paras = Vec::new();
    for block in decoded.split("\n\n") {
        let norm = block.split_whitespace().collect::<Vec<_>>().join(" ");
        if !norm.is_empty() {
            paras.push(norm);
        }
    }
    (paras.join("\n\n"), images)
}

fn extract_attr(tag: &str, attr_name: &str) -> Option<String> {
    let lower = tag.to_ascii_lowercase();
    let needle = format!("{attr_name}=");
    let mut from = 0usize;
    while let Some(rel) = lower[from..].find(&needle) {
        let pos = from + rel;
        let ok_prev = pos == 0 || tag.as_bytes()[pos - 1].is_ascii_whitespace();
        if ok_prev {
            let rest = tag[pos + needle.len()..].trim_start();
            let val = if let Some(s) = rest.strip_prefix('"') {
                s.split_once('"').map(|(v, _)| v)
            } else if let Some(s) = rest.strip_prefix('\'') {
                s.split_once('\'').map(|(v, _)| v)
            } else {
                rest.split(|c: char| c.is_ascii_whitespace() || c == '>').next()
            };
            return val.map(|v| decode_html_entities(v).trim().to_string());
        }
        from = pos + needle.len();
    }
    None
}

fn first_heading_title(html: &str) -> Option<String> {
    let lower = html.to_ascii_lowercase();
    for tag in ["h1", "h2", "h3", "title"] {
        let open = format!("<{tag}");
        let close = format!("</{tag}>");
        if let Some(s) = lower.find(&open) {
            if let Some(gt) = lower[s..].find('>') {
                let start = s + gt + 1;
                if let Some(end_rel) = lower[start..].find(&close) {
                    let (txt, _) = html_to_readable_text(&html[start..start + end_rel], None);
                    let clean = txt.split_whitespace().collect::<Vec<_>>().join(" ");
                    if !clean.is_empty() && clean.len() <= 140 {
                        return Some(clean);
                    }
                }
            }
        }
    }
    None
}

fn filetype_ext(ft: c_int) -> Option<(&'static str, &'static str)> {
    match ft {
        T_JPG => Some(("jpg", "image/jpeg")),
        T_GIF => Some(("gif", "image/gif")),
        T_PNG => Some(("png", "image/png")),
        T_BMP => Some(("bmp", "image/bmp")),
        T_SVG => Some(("svg", "image/svg+xml")),
        T_CSS => Some(("css", "text/css")),
        _ => None,
    }
}

fn sniff_image_ext(bytes: &[u8]) -> (&'static str, &'static str) {
    if bytes.len() >= 8 && &bytes[..4] == b"\x89PNG" {
        ("png", "image/png")
    } else if bytes.len() >= 3 && &bytes[..3] == b"GIF" {
        ("gif", "image/gif")
    } else if bytes.len() >= 2 && &bytes[..2] == b"BM" {
        ("bmp", "image/bmp")
    } else {
        ("jpg", "image/jpeg")
    }
}

fn rewrite_recindex_images(html: &str, res_by_index: &HashMap<usize, String>) -> String {
    if res_by_index.is_empty() || !html.to_ascii_lowercase().contains("recindex") {
        return html.to_string();
    }
    let mut out = String::with_capacity(html.len() + 64);
    let lower = html.to_ascii_lowercase();
    let mut pos = 0usize;
    while pos < html.len() {
        if let Some(rel) = lower[pos..].find("<img") {
            let abs = pos + rel;
            out.push_str(&html[pos..abs]);
            if let Some(end_rel) = html[abs..].find('>') {
                let tag = &html[abs..=abs + end_rel];
                if let Some(ridx_str) = extract_attr(tag, "recindex") {
                    if let Ok(ridx) = ridx_str.trim().parse::<usize>() {
                        let mapped = res_by_index.get(&ridx)
                            .or_else(|| ridx.checked_sub(1).and_then(|k| res_by_index.get(&k)));
                        if let Some(fname) = mapped {
                            out.push_str(&format!("<img src=\"images/{fname}\" alt=\"Imagem\" />"));
                            pos = abs + end_rel + 1;
                            continue;
                        }
                    }
                }
                out.push_str(tag);
                pos = abs + end_rel + 1;
                continue;
            }
        }
        out.push_str(&html[pos..]);
        break;
    }
    out
}

fn rewrite_kf8_resources(html: &str, res_by_uid: &HashMap<usize, String>) -> String {
    let mut out = html.to_string();
    for (uid, fname) in res_by_uid {
        let p4 = format!("resource{uid:04}");
        let p5 = format!("resource{uid:05}");
        let ext = fname.rsplit('.').next().unwrap_or("jpg");
        for pat in [format!("{p4}.{ext}"), format!("{p5}.{ext}"), format!("../Images/{p4}.{ext}"), format!("images/{p4}.{ext}")] {
            if out.contains(&pat) {
                out = out.replace(&pat, &format!("images/{fname}"));
            }
        }
    }
    out
}

fn split_mobi_html_chapters(html: &str, ncx_labels: &[(String, u32, u32)]) -> Vec<(String, String)> {
    // 1. Split on explicit <mbp:pagebreak> or Kindle pagebreak markers
    let mut parts: Vec<String> = Vec::new();
    let mut current = String::new();
    let lower = html.to_ascii_lowercase();
    let mut i = 0usize;
    let pb_markers = ["<mbp:pagebreak", "<hr class=\"mbp_pagebreak\"", "<hr class='mbp_pagebreak'"];
    while i < html.len() {
        let mut next_pb: Option<(usize, usize)> = None;
        for m in &pb_markers {
            if let Some(rel) = lower[i..].find(m) {
                let abs = i + rel;
                if let Some(gt) = html[abs..].find('>') {
                    let end = abs + gt + 1;
                    if next_pb.map(|(p, _)| abs < p).unwrap_or(true) {
                        next_pb = Some((abs, end));
                    }
                }
            }
        }
        if let Some((start, end)) = next_pb {
            current.push_str(&html[i..start]);
            let trimmed = current.trim().to_string();
            if !trimmed.is_empty() {
                parts.push(trimmed);
            }
            current.clear();
            i = end;
        } else {
            current.push_str(&html[i..]);
            break;
        }
    }
    if !current.trim().is_empty() {
        parts.push(current.trim().to_string());
    }

    // 2. Filter trivial empty fragments (< 20 visible chars and no image)
    let mut chapters: Vec<(String, String)> = Vec::new();
    for (idx, part) in parts.into_iter().enumerate() {
        let (txt, imgs) = html_to_readable_text(&part, None);
        if txt.len() < 20 && imgs.is_empty() {
            continue;
        }
        let title = ncx_labels
            .get(chapters.len())
            .map(|(l, _, _)| l.clone())
            .filter(|l| !l.trim().is_empty())
            .or_else(|| first_heading_title(&part))
            .unwrap_or_else(|| format!("Capítulo {}", idx + 1));
        chapters.push((title, part));
        if chapters.len() >= MAX_CHAPTERS {
            break;
        }
    }

    if chapters.is_empty() && !html.trim().is_empty() {
        let title = first_heading_title(html).unwrap_or_else(|| "Capítulo 1".to_string());
        chapters.push((title, html.to_string()));
    }
    chapters
}

fn build_cached_epub(
    epub_path: &Path,
    title: &str,
    author: &str,
    description: &str,
    language: &str,
    publisher: &str,
    cover_file: Option<&(String, String, Vec<u8>)>,
    images: &[(String, String, Vec<u8>)],
    chapters: &[(String, String)],
    toc: &[EbookTocItem],
) -> Result<(), EbookError> {
    let f = std::fs::File::create(epub_path).map_err(|e| EbookError::Io(e.to_string()))?;
    let mut zip = ZipWriter::new(f);
    let stored = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
    let deflated = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated);

    zip.start_file("mimetype", stored).map_err(|e| EbookError::Io(e.to_string()))?;
    zip.write_all(b"application/epub+zip").map_err(|e| EbookError::Io(e.to_string()))?;

    zip.start_file("META-INF/container.xml", deflated).map_err(|e| EbookError::Io(e.to_string()))?;
    zip.write_all(br#"<?xml version="1.0" encoding="UTF-8"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
  <rootfiles>
    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
  </rootfiles>
</container>"#).map_err(|e| EbookError::Io(e.to_string()))?;

    let mut manifest = String::new();
    let mut spine = String::new();
    manifest.push_str("<item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>\n");
    if let Some((cname, cmime, cbytes)) = cover_file {
        manifest.push_str(&format!("<item id=\"cover-image\" href=\"images/{cname}\" media-type=\"{cmime}\" properties=\"cover-image\"/>\n"));
        zip.start_file(format!("OEBPS/images/{cname}"), stored).map_err(|e| EbookError::Io(e.to_string()))?;
        zip.write_all(cbytes).map_err(|e| EbookError::Io(e.to_string()))?;
    }
    for (idx, (fname, mime, bytes)) in images.iter().enumerate() {
        manifest.push_str(&format!("<item id=\"img{idx}\" href=\"images/{fname}\" media-type=\"{mime}\"/>\n"));
        zip.start_file(format!("OEBPS/images/{fname}"), stored).map_err(|e| EbookError::Io(e.to_string()))?;
        zip.write_all(bytes).map_err(|e| EbookError::Io(e.to_string()))?;
    }
    for (idx, (ch_title, ch_html)) in chapters.iter().enumerate() {
        let fname = format!("ch_{idx:04}.xhtml");
        manifest.push_str(&format!("<item id=\"ch{idx}\" href=\"{fname}\" media-type=\"application/xhtml+xml\"/>\n"));
        spine.push_str(&format!("<itemref idref=\"ch{idx}\"/>\n"));
        let xhtml = format!(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!DOCTYPE html>\n<html xmlns=\"http://www.w3.org/1999/xhtml\" xml:lang=\"{lang}\"><head><meta charset=\"utf-8\"/><title>{t}</title></head><body>{body}</body></html>",
            lang = xml_escape(if language.is_empty() { "pt-BR" } else { language }),
            t = xml_escape(ch_title),
            body = ch_html
        );
        zip.start_file(format!("OEBPS/{fname}"), deflated).map_err(|e| EbookError::Io(e.to_string()))?;
        zip.write_all(xhtml.as_bytes()).map_err(|e| EbookError::Io(e.to_string()))?;
    }

    let opf = format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"2.0\" unique-identifier=\"bookid\">\n<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:opf=\"http://www.idpf.org/2007/opf\">\n<dc:identifier id=\"bookid\">nox-mobi</dc:identifier>\n<dc:title>{title}</dc:title>\n<dc:creator>{author}</dc:creator>\n<dc:description>{desc}</dc:description>\n<dc:language>{lang}</dc:language>\n<dc:publisher>{pub}</dc:publisher>\n<meta name=\"cover\" content=\"cover-image\"/>\n</metadata>\n<manifest>\n{manifest}</manifest>\n<spine toc=\"ncx\">\n{spine}</spine>\n</package>",
        title = xml_escape(title),
        author = xml_escape(author),
        desc = xml_escape(description),
        lang = xml_escape(if language.is_empty() { "pt-BR" } else { language }),
        pub = xml_escape(publisher),
    );
    zip.start_file("OEBPS/content.opf", deflated).map_err(|e| EbookError::Io(e.to_string()))?;
    zip.write_all(opf.as_bytes()).map_err(|e| EbookError::Io(e.to_string()))?;

    let mut navpoints = String::new();
    for (i, item) in toc.iter().enumerate() {
        let ch_file = format!("ch_{:04}.xhtml", item.chapter_index.min(chapters.len().saturating_sub(1)));
        navpoints.push_str(&format!(
            "<navPoint id=\"np{}\" playOrder=\"{}\"><navLabel><text>{}</text></navLabel><content src=\"{}\"/></navPoint>\n",
            i + 1,
            i + 1,
            xml_escape(&item.title),
            ch_file
        ));
    }
    let ncx = format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\">\n<head><meta name=\"dtb:uid\" content=\"nox-mobi\"/></head>\n<docTitle><text>{}</text></docTitle>\n<navMap>\n{navpoints}</navMap>\n</ncx>",
        xml_escape(title)
    );
    zip.start_file("OEBPS/toc.ncx", deflated).map_err(|e| EbookError::Io(e.to_string()))?;
    zip.write_all(ncx.as_bytes()).map_err(|e| EbookError::Io(e.to_string()))?;
    zip.finish().map_err(|e| EbookError::Io(e.to_string()))?;
    Ok(())
}

fn ensure_mobi_cached(path: &Path, fmt: EbookFormat, cache_root: &Path) -> Result<(EbookMetadata, PathBuf), EbookError> {
    let fmeta = std::fs::metadata(path).map_err(|e| EbookError::Io(e.to_string()))?;
    if fmeta.len() == 0 {
        return Err(EbookError::Corrupted("Arquivo vazio.".into()));
    }
    if fmeta.len() > MAX_INPUT_BYTES {
        return Err(EbookError::TooLarge("Limite máximo de 200 MiB excedido.".into()));
    }
    let key = cache_key_for(path)?;
    // Avoid double `ebook_cache/ebook_cache` when callers already pass `<data_root>/ebook_cache`.
    let entry_dir = if cache_root.file_name().and_then(|s| s.to_str()) == Some("ebook_cache") {
        cache_root.join(&key)
    } else {
        cache_root.join("ebook_cache").join(&key)
    };
    let meta_json_path = entry_dir.join("meta.json");
    let epub_cache_path = entry_dir.join("book.epub");
    if meta_json_path.is_file() && epub_cache_path.is_file() {
        if let Ok(raw) = std::fs::read_to_string(&meta_json_path) {
            if let Ok(mut meta) = serde_json::from_str::<EbookMetadata>(&raw) {
                meta.cache_hit = true;
                meta.original_path = path.to_string_lossy().to_string();
                return Ok((meta, entry_dir));
            }
        }
    }

    let m = unsafe { MobiGuard(mobi_init()) };
    if m.0.is_null() {
        return Err(EbookError::Corrupted("Falha ao inicializar libmobi.".into()));
    }
    #[cfg(windows)]
    let rc = {
        use std::os::windows::ffi::OsStrExt;
        let wpath: Vec<u16> = path.as_os_str().encode_wide().chain(std::iter::once(0)).collect();
        let wmode: Vec<u16> = "rb\0".encode_utf16().collect();
        let fp = unsafe { _wfopen(wpath.as_ptr(), wmode.as_ptr()) };
        if fp.is_null() {
            return Err(EbookError::Io(format!("Não foi possível abrir o arquivo Unicode: {}", path.display())));
        }
        let code = unsafe { mobi_load_file(m.0, fp) };
        unsafe { fclose(fp) };
        code
    };
    #[cfg(not(windows))]
    let rc = {
        let c_path = CString::new(path.to_string_lossy().as_bytes())
            .map_err(|_| EbookError::Corrupted("Caminho inválido.".into()))?;
        let _ = mobi_load_file; // keep declaration used on Unix too
        unsafe { mobi_load_filename(m.0, c_path.as_ptr()) }
    };
    if rc == MOBI_FILE_ENCRYPTED {
        return Err(EbookError::DrmProtected("DRM detectado no carregamento.".into()));
    }
    if rc != MOBI_SUCCESS {
        return Err(EbookError::Corrupted(format!("libmobi retornou código {rc}")));
    }
    if unsafe { mobi_is_encrypted(m.0) } {
        return Err(EbookError::DrmProtected("Arquivo protegido por criptografia DRM.".into()));
    }

    let rawml = unsafe { RawmlGuard(mobi_init_rawml(m.0)) };
    if rawml.0.is_null() {
        return Err(EbookError::Corrupted("Falha alocando RAWML.".into()));
    }
    let prc = unsafe { mobi_parse_rawml(rawml.0, m.0) };
    if prc == MOBI_FILE_ENCRYPTED {
        return Err(EbookError::DrmProtected("DRM detectado ao decodificar conteúdo.".into()));
    }
    if prc != MOBI_SUCCESS {
        return Err(EbookError::Corrupted(format!("Falha ao interpretar MOBI/KF8 (código {prc})")));
    }

    let is_kf8 = unsafe { mobi_is_rawml_kf8(rawml.0) };
    let stem = path.file_stem().and_then(|s| s.to_str()).unwrap_or("Livro").to_string();
        let title = {
            let t = unsafe { take_c_str(mobi_meta_get_title(m.0)) };
            if t.is_empty() { stem.clone() } else { t }
        };
    let author = unsafe { take_c_str(mobi_meta_get_author(m.0)) };
    let description = unsafe { take_c_str(mobi_meta_get_description(m.0)) };
    let language = unsafe { take_c_str(mobi_meta_get_language(m.0)) };
    let publisher = unsafe { take_c_str(mobi_meta_get_publisher(m.0)) };
    let subject = unsafe { take_c_str(mobi_meta_get_subject(m.0)) };

    let img_dir = entry_dir.join("images");
    std::fs::create_dir_all(&img_dir).map_err(|e| EbookError::Io(e.to_string()))?;

    let mut total_bytes = 0usize;
    let mut cover_data: Option<(String, String, Vec<u8>)> = None;
    let mut cover_path: Option<String> = None;
    let mut cover_mime: Option<String> = None;

    // Extract original cover from EXTH_COVEROFFSET record when present.
    unsafe {
        let eh = mobi_get_exthrecord_by_tag(m.0, EXTH_COVEROFFSET);
        if !eh.is_null() && !(*eh).data.is_null() && (*eh).size >= 4 && !(*m.0).mh.is_null() {
            let img_idx_ptr = (*(*m.0).mh).image_index;
            if !img_idx_ptr.is_null() && *img_idx_ptr != MOBI_NOTSET {
                let offset = mobi_decode_exthvalue((*eh).data as *const c_uchar, (*eh).size as usize);
                if offset != MOBI_NOTSET {
                    let rec = mobi_get_record_by_seqnumber(m.0, (*img_idx_ptr as usize) + (offset as usize));
                    if !rec.is_null() && !(*rec).data.is_null() && (*rec).size > 16 && (*rec).size <= MAX_RESOURCE_BYTES {
                        let slice = std::slice::from_raw_parts((*rec).data, (*rec).size).to_vec();
                        let (cext, cmime) = sniff_image_ext(&slice);
                        let cname = format!("cover.{cext}");
                        let cp = entry_dir.join(&cname);
                        if std::fs::write(&cp, &slice).is_ok() {
                            total_bytes += slice.len();
                            cover_path = Some(cp.to_string_lossy().to_string());
                            cover_mime = Some(cmime.to_string());
                            cover_data = Some((cname, cmime.to_string(), slice));
                        }
                    }
                }
            }
        }
    }

    // Extract all resources (images preserving original quality)
    let mut images: Vec<(String, String, Vec<u8>)> = Vec::new();
    let mut res_by_uid: HashMap<usize, String> = HashMap::new();
    let mut res_by_index: HashMap<usize, String> = HashMap::new();
    unsafe {
        let mut part = (*rawml.0).resources;
        let mut img_seq = 0usize;
        while !part.is_null() {
            let p = &*part;
            if !p.data.is_null() && p.size > 0 && p.size <= MAX_RESOURCE_BYTES && total_bytes + p.size <= MAX_TOTAL_BYTES {
                if let Some((ext, mime)) = filetype_ext(p.filetype) {
                    if p.filetype != T_CSS {
                        let slice = std::slice::from_raw_parts(p.data, p.size).to_vec();
                        let fname = format!("res_{:04}.{ext}", p.uid);
                        let out_p = img_dir.join(&fname);
                        if std::fs::write(&out_p, &slice).is_ok() {
                            total_bytes += slice.len();
                            res_by_uid.insert(p.uid, fname.clone());
                            res_by_index.insert(img_seq, fname.clone());
                            res_by_index.insert(p.uid, fname.clone());
                            if cover_data.is_none() {
                                let cname = format!("cover.{ext}");
                                let cp = entry_dir.join(&cname);
                                if std::fs::write(&cp, &slice).is_ok() {
                                    cover_path = Some(cp.to_string_lossy().to_string());
                                    cover_mime = Some(mime.to_string());
                                    cover_data = Some((cname, mime.to_string(), slice.clone()));
                                }
                            }
                            images.push((fname, mime.to_string(), slice));
                            img_seq += 1;
                        }
                    }
                }
            }
            part = p.next;
        }
    }

    // Collect NCX entries (label, filepos, level)
    let mut ncx_labels: Vec<(String, u32, u32)> = Vec::new();
    unsafe {
        let ncx = (*rawml.0).ncx;
        if !ncx.is_null() && !(*ncx).entries.is_null() {
            let count = (*ncx).entries_count.min(MAX_CHAPTERS);
            let entries = std::slice::from_raw_parts((*ncx).entries, count);
            for e in entries {
                let mut label = String::new();
                let mut filepos = MOBI_NOTSET;
                let mut level = 0u32;
                if !e.tags.is_null() {
                    let tags = std::slice::from_raw_parts(e.tags, e.tags_count);
                    for t in tags {
                        if t.tagvalues.is_null() || t.tagvalues_count == 0 {
                            continue;
                        }
                        let vals = std::slice::from_raw_parts(t.tagvalues, t.tagvalues_count);
                        if t.tagid == 1 {
                            filepos = vals[0];
                        } else if t.tagid == 3 && vals.len() >= 2 && !(*ncx).cncx_record.is_null() {
                            label = take_c_str(mobi_get_cncx_string_flat((*ncx).cncx_record, vals[0], vals[1] as usize));
                        } else if t.tagid == 4 {
                            level = vals[0];
                        }
                    }
                }
                if label.is_empty() && !e.label.is_null() {
                    label = CStr::from_ptr(e.label).to_string_lossy().trim().to_string();
                }
                if !label.is_empty() {
                    ncx_labels.push((label, filepos, level));
                }
            }
        }
    }

    // Reconstruct sanitized HTML chapters
    let mut chapters: Vec<(String, String)> = Vec::new();
    unsafe {
        let head = if is_kf8 && !(*rawml.0).markup.is_null() {
            (*rawml.0).markup
        } else if !(*rawml.0).flow.is_null() {
            (*rawml.0).flow
        } else {
            (*rawml.0).markup
        };
        if is_kf8 && !(*rawml.0).markup.is_null() {
            let mut part = head;
            while !part.is_null() && chapters.len() < MAX_CHAPTERS {
                let p = &*part;
                if !p.data.is_null() && p.size > 0 && (p.filetype == T_HTML || p.filetype == T_SVG) {
                    if total_bytes + p.size > MAX_TOTAL_BYTES {
                        break;
                    }
                    let raw = String::from_utf8_lossy(std::slice::from_raw_parts(p.data, p.size)).into_owned();
                    total_bytes += raw.len();
                    let rewritten = rewrite_kf8_resources(&raw, &res_by_uid);
                    let safe_html = sanitize_book_html(&rewritten);
                    let (txt, imgs) = html_to_readable_text(&safe_html, None);
                    if txt.len() >= 10 || !imgs.is_empty() || safe_html.to_ascii_lowercase().contains("<img") {
                        let ch_title = ncx_labels
                            .get(chapters.len())
                            .map(|(l, _, _)| l.clone())
                            .filter(|l| !l.trim().is_empty())
                            .or_else(|| first_heading_title(&safe_html))
                            .unwrap_or_else(|| format!("Capítulo {}", chapters.len() + 1));
                        chapters.push((ch_title, safe_html));
                    }
                }
                part = p.next;
            }
        } else if !head.is_null() {
            let p = &*head;
            if !p.data.is_null() && p.size > 0 {
                let raw = String::from_utf8_lossy(std::slice::from_raw_parts(p.data, p.size)).into_owned();
                let rewritten = rewrite_recindex_images(&raw, &res_by_index);
                let safe_html = sanitize_book_html(&rewritten);
                chapters = split_mobi_html_chapters(&safe_html, &ncx_labels);
            }
        }
    }

    if chapters.is_empty() {
        return Err(EbookError::Corrupted("Nenhum conteúdo legível encontrado no arquivo.".into()));
    }

    let toc: Vec<EbookTocItem> = chapters
        .iter()
        .enumerate()
        .map(|(i, (t, _))| EbookTocItem {
            title: t.clone(),
            chapter_index: i,
            level: ncx_labels.get(i).map(|x| x.2).unwrap_or(0),
        })
        .collect();

    build_cached_epub(
        &epub_cache_path,
        &title,
        &author,
        &description,
        &language,
        &publisher,
        cover_data.as_ref(),
        &images,
        &chapters,
        &toc,
    )?;

    let meta = EbookMetadata {
        title,
        author,
        description,
        language,
        publisher,
        subject,
        format: fmt.as_str().to_string(),
        is_kf8,
        cover_path,
        cover_mime,
        chapter_count: chapters.len(),
        original_path: path.to_string_lossy().to_string(),
        cached_epub_path: Some(epub_cache_path.to_string_lossy().to_string()),
        toc,
        cache_hit: false,
    };
    let meta_str = serde_json::to_string_pretty(&meta).map_err(|e| EbookError::Io(e.to_string()))?;
    std::fs::write(&meta_json_path, meta_str).map_err(|e| EbookError::Io(e.to_string()))?;
    Ok((meta, entry_dir))
}

fn percent_decode_utf8(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            if let (Some(h), Some(l)) = (
                (bytes[i + 1] as char).to_digit(16),
                (bytes[i + 2] as char).to_digit(16),
            ) {
                out.push(((h << 4) | l) as u8);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

fn resolve_zip_rel_path(base_dir: &str, raw_href: &str) -> String {
    let no_frag = raw_href.split('#').next().unwrap_or(raw_href);
    let no_query = no_frag.split('?').next().unwrap_or(no_frag);
    let decoded = percent_decode_utf8(no_query).replace('\\', "/");
    let mut parts: Vec<&str> = Vec::new();
    if !decoded.starts_with('/') {
        for seg in base_dir.split('/') {
            if !seg.is_empty() && seg != "." {
                parts.push(seg);
            }
        }
    }
    for seg in decoded.split('/') {
        match seg {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            other => parts.push(other),
        }
    }
    parts.join("/")
}

fn collect_xml_tags<'a>(xml: &'a str, tag_name: &str) -> Vec<&'a str> {
    let lower = xml.to_ascii_lowercase();
    let needle = format!("<{}", tag_name.to_ascii_lowercase());
    let mut out = Vec::new();
    let mut cur = 0usize;
    while let Some(rel) = lower[cur..].find(&needle) {
        let abs = cur + rel;
        let after = abs + needle.len();
        let next_ch = lower.as_bytes().get(after).copied().unwrap_or(0);
        if next_ch == b' ' || next_ch == b'\t' || next_ch == b'\r' || next_ch == b'\n' || next_ch == b'>' || next_ch == b'/' {
            let Some(gt_rel) = xml[abs..].find('>') else { break };
            out.push(&xml[abs..=abs + gt_rel]);
            cur = abs + gt_rel + 1;
        } else {
            cur = after;
        }
    }
    out
}

fn parse_ncx_titles(ncx_xml: &str, ncx_dir: &str) -> HashMap<String, String> {
    let mut map = HashMap::new();
    let lower = ncx_xml.to_ascii_lowercase();
    let mut cur = 0usize;
    while let Some(rel) = lower[cur..].find("<navpoint") {
        let abs = cur + rel;
        let Some(end_rel) = lower[abs..].find("</navpoint>") else { break };
        let block = &ncx_xml[abs..abs + end_rel];
        let label = extract_xml_tag_text(block, "text")
            .map(|t| decode_html_entities(t.trim()))
            .unwrap_or_default();
        if !label.is_empty() {
            if let Some(content_tag) = collect_xml_tags(block, "content").into_iter().next() {
                if let Some(src) = extract_attr(content_tag, "src") {
                    let resolved = resolve_zip_rel_path(ncx_dir, &src);
                    map.entry(resolved).or_insert(label);
                }
            }
        }
        cur = abs + end_rel + 11;
    }
    map
}

fn parse_nav_xhtml_titles(nav_xml: &str, nav_dir: &str) -> HashMap<String, String> {
    let mut map = HashMap::new();
    let lower = nav_xml.to_ascii_lowercase();
    let mut cur = 0usize;
    while let Some(rel) = lower[cur..].find("<a ") {
        let abs = cur + rel;
        let Some(gt_rel) = nav_xml[abs..].find('>') else { break };
        let open = &nav_xml[abs..=abs + gt_rel];
        let body_start = abs + gt_rel + 1;
        let Some(close_rel) = lower[body_start..].find("</a>") else { break };
        let body = &nav_xml[body_start..body_start + close_rel];
        if let Some(href) = extract_attr(open, "href") {
            let clean_text = decode_html_entities(
                &html_to_readable_text(body, None).0.trim().replace('\n', " "),
            );
            if !clean_text.is_empty() {
                let resolved = resolve_zip_rel_path(nav_dir, &href);
                map.entry(resolved).or_insert(clean_text);
            }
        }
        cur = body_start + close_rel + 4;
    }
    map
}

fn read_epub_spine_list(epub_path: &Path) -> Result<(EbookMetadata, Vec<(String, String)>), EbookError> {
    read_epub_spine_list_with_cache(epub_path, None)
}

fn read_epub_spine_list_with_cache(
    epub_path: &Path,
    cache_root: Option<&Path>,
) -> Result<(EbookMetadata, Vec<(String, String)>), EbookError> {
    let f = std::fs::File::open(epub_path).map_err(|e| EbookError::Io(e.to_string()))?;
    let mut zip = ZipArchive::new(f).map_err(|e| EbookError::Corrupted(e.to_string()))?;
    let mut entry_names = Vec::new();
    for i in 0..zip.len().min(5000) {
        if let Ok(e) = zip.by_index(i) {
            let n = e.name().to_string();
            if !e.is_dir() && !n.contains("..") && !n.starts_with('/') && !n.contains('\\') {
                entry_names.push(n);
            }
        }
    }

    // 1. Honor META-INF/container.xml first (EPUB spec); fall back to first *.opf.
    let mut opf_path: Option<String> = None;
    if let Ok(zf) = zip.by_name("META-INF/container.xml") {
        let mut container_xml = String::new();
        let _ = zf.take(256 * 1024).read_to_string(&mut container_xml);
        for rf in collect_xml_tags(&container_xml, "rootfile") {
            if let Some(fp) = extract_attr(rf, "full-path") {
                let resolved = resolve_zip_rel_path("", &fp);
                if let Some(found) = entry_names.iter().find(|n| n == &&resolved) {
                    opf_path = Some(found.clone());
                    break;
                }
            }
        }
    }
    if opf_path.is_none() {
        opf_path = entry_names
            .iter()
            .find(|n| n.to_ascii_lowercase().ends_with(".opf"))
            .cloned();
    }

    let mut chapters = Vec::new();
    let mut title = epub_path.file_stem().and_then(|s| s.to_str()).unwrap_or("EPUB").to_string();
    let mut author = String::new();
    let mut description = String::new();
    let mut language = String::new();
    let mut publisher = String::new();
    let mut cover_path: Option<String> = None;
    let mut cover_mime: Option<String> = None;

    if let Some(opfp) = opf_path {
        let mut opf = String::new();
        if let Ok(zf) = zip.by_name(&opfp) {
            let _ = zf.take(2 * 1024 * 1024).read_to_string(&mut opf);
        }
        let opf_dir = opfp.rsplit_once('/').map(|(d, _)| d).unwrap_or("");
        for (tag, dst) in [
            ("dc:title", &mut title),
            ("dc:creator", &mut author),
            ("dc:description", &mut description),
            ("dc:language", &mut language),
            ("dc:publisher", &mut publisher),
        ] {
            if let Some(v) = extract_xml_tag_text(&opf, tag) {
                if !v.trim().is_empty() {
                    *dst = decode_html_entities(v.trim());
                }
            }
        }

        let mut meta_cover_id: Option<String> = None;
        for mt in collect_xml_tags(&opf, "meta") {
            if extract_attr(mt, "name").map(|s| s.eq_ignore_ascii_case("cover")).unwrap_or(false) {
                meta_cover_id = extract_attr(mt, "content").filter(|s| !s.trim().is_empty());
            }
        }

        let mut id_to_href = HashMap::new();
        let mut id_to_media = HashMap::new();
        let mut cover_entry: Option<String> = None;
        let mut ncx_entry: Option<String> = None;
        let mut nav_entry: Option<String> = None;

        for tag in collect_xml_tags(&opf, "item") {
            if let (Some(id), Some(href)) = (extract_attr(tag, "id"), extract_attr(tag, "href")) {
                let resolved = resolve_zip_rel_path(opf_dir, &href);
                let media_type = extract_attr(tag, "media-type").unwrap_or_default().to_ascii_lowercase();
                let props = extract_attr(tag, "properties").unwrap_or_default().to_ascii_lowercase();
                if cover_entry.is_none()
                    && (props.split_whitespace().any(|p| p == "cover-image")
                        || meta_cover_id.as_deref() == Some(id.as_str()))
                    && media_type.starts_with("image/")
                {
                    cover_entry = entry_names.iter().find(|n| **n == resolved).cloned();
                }
                if ncx_entry.is_none() && (media_type == "application/x-dtbncx+xml" || resolved.to_ascii_lowercase().ends_with(".ncx")) {
                    ncx_entry = entry_names.iter().find(|n| **n == resolved).cloned();
                }
                if nav_entry.is_none() && props.split_whitespace().any(|p| p == "nav") {
                    nav_entry = entry_names.iter().find(|n| **n == resolved).cloned();
                }
                id_to_media.insert(id.clone(), media_type);
                id_to_href.insert(id, resolved);
            }
        }
        if cover_entry.is_none() {
            cover_entry = entry_names
                .iter()
                .find(|n| {
                    let low = n.to_ascii_lowercase();
                    low.contains("cover")
                        && (low.ends_with(".jpg") || low.ends_with(".jpeg") || low.ends_with(".png") || low.ends_with(".webp"))
                })
                .cloned();
        }

        // Extract cover to cache dir when requested
        if let (Some(croot), Some(ref centry)) = (cache_root, &cover_entry) {
            if let Ok(key) = cache_key_for(epub_path) {
                let base_cache = if croot.file_name().and_then(|s| s.to_str()) == Some("ebook_cache") {
                    croot.join(format!("epub_{key}"))
                } else {
                    croot.join("ebook_cache").join(format!("epub_{key}"))
                };
                if let Ok(zf) = zip.by_name(centry) {
                    let mut buf = Vec::new();
                    if zf.take(MAX_RESOURCE_BYTES as u64).read_to_end(&mut buf).is_ok() && buf.len() > 16 {
                        let (cext, cmime) = sniff_image_ext(&buf);
                        let _ = std::fs::create_dir_all(&base_cache);
                        let out_p = base_cache.join(format!("cover.{cext}"));
                        if std::fs::write(&out_p, &buf).is_ok() {
                            cover_path = Some(out_p.to_string_lossy().to_string());
                            cover_mime = Some(cmime.to_string());
                        }
                    }
                }
            }
        }

        // Parse chapter titles from EPUB3 nav.xhtml or EPUB2 toc.ncx
        let mut title_map: HashMap<String, String> = HashMap::new();
        if let Some(ref navp) = nav_entry {
            let nav_dir = navp.rsplit_once('/').map(|(d, _)| d).unwrap_or("");
            if let Ok(zf) = zip.by_name(navp) {
                let mut xml = String::new();
                if zf.take(2 * 1024 * 1024).read_to_string(&mut xml).is_ok() {
                    title_map.extend(parse_nav_xhtml_titles(&xml, nav_dir));
                }
            }
        }
        if let Some(ref ncxp) = ncx_entry {
            let ncx_dir = ncxp.rsplit_once('/').map(|(d, _)| d).unwrap_or("");
            if let Ok(zf) = zip.by_name(ncxp) {
                let mut xml = String::new();
                if zf.take(2 * 1024 * 1024).read_to_string(&mut xml).is_ok() {
                    for (k, v) in parse_ncx_titles(&xml, ncx_dir) {
                        title_map.entry(k).or_insert(v);
                    }
                }
            }
        }

        for tag in collect_xml_tags(&opf, "itemref") {
            if let Some(idref) = extract_attr(tag, "idref") {
                if let Some(href) = id_to_href.get(&idref) {
                    if let Some(actual) = entry_names.iter().find(|n| **n == *href || n.ends_with(href)) {
                        let ch_title = title_map
                            .get(actual)
                            .cloned()
                            .unwrap_or_else(|| format!("Capítulo {}", chapters.len() + 1));
                        chapters.push((ch_title, actual.clone()));
                    }
                }
            }
            if chapters.len() >= MAX_CHAPTERS {
                break;
            }
        }
    }
    if chapters.is_empty() {
        for n in entry_names {
            let low = n.to_ascii_lowercase();
            if low.ends_with(".xhtml") || low.ends_with(".html") || low.ends_with(".htm") {
                chapters.push((format!("Capítulo {}", chapters.len() + 1), n));
                if chapters.len() >= MAX_CHAPTERS {
                    break;
                }
            }
        }
    }
    let toc = chapters
        .iter()
        .enumerate()
        .map(|(i, (t, _))| EbookTocItem {
            title: t.clone(),
            chapter_index: i,
            level: 0,
        })
        .collect();
    let meta = EbookMetadata {
        title,
        author,
        description,
        language,
        publisher,
        subject: String::new(),
        format: "epub".into(),
        is_kf8: false,
        cover_path,
        cover_mime,
        chapter_count: chapters.len(),
        original_path: epub_path.to_string_lossy().to_string(),
        cached_epub_path: Some(epub_path.to_string_lossy().to_string()),
        toc,
        cache_hit: false,
    };
    Ok((meta, chapters))
}

fn extract_xml_tag_text(xml: &str, tag: &str) -> Option<String> {
    let lower = xml.to_ascii_lowercase();
    let open = format!("<{}", tag.to_ascii_lowercase());
    let close = format!("</{}>", tag.to_ascii_lowercase());
    let s = lower.find(&open)?;
    let gt = lower[s..].find('>')?;
    let start = s + gt + 1;
    let end = lower[start..].find(&close)?;
    Some(xml[start..start + end].to_string())
}

pub fn inspect_ebook(path: &Path, cache_root: &Path) -> Result<EbookMetadata, EbookError> {
    if !path.is_file() {
        return Err(EbookError::Io(format!("Arquivo não encontrado: {}", path.display())));
    }
    let fmt = detect_ebook_format(path)
        .ok_or_else(|| EbookError::Unsupported(path.display().to_string()))?;
    if fmt.is_mobi_family() {
        let (meta, _) = ensure_mobi_cached(path, fmt, cache_root)?;
        return Ok(meta);
    }
    if fmt == EbookFormat::Epub {
        let (meta, _) = read_epub_spine_list_with_cache(path, Some(cache_root))?;
        return Ok(meta);
    }
    let title = path.file_stem().and_then(|s| s.to_str()).unwrap_or("Documento").to_string();
    Ok(EbookMetadata {
        title: title.clone(),
        author: String::new(),
        description: String::new(),
        language: String::new(),
        publisher: String::new(),
        subject: String::new(),
        format: fmt.as_str().into(),
        is_kf8: false,
        cover_path: None,
        cover_mime: None,
        chapter_count: 1,
        original_path: path.to_string_lossy().to_string(),
        cached_epub_path: None,
        toc: vec![EbookTocItem { title, chapter_index: 0, level: 0 }],
        cache_hit: false,
    })
}

pub fn load_ebook_chapter(path: &Path, chapter_index: usize, cache_root: &Path) -> Result<EbookChapter, EbookError> {
    let fmt = detect_ebook_format(path)
        .ok_or_else(|| EbookError::Unsupported(path.display().to_string()))?;
    if fmt.is_mobi_family() {
        let (meta, entry_dir) = ensure_mobi_cached(path, fmt, cache_root)?;
        let epub_path = entry_dir.join("book.epub");
        let idx = chapter_index.min(meta.chapter_count.saturating_sub(1));
        let (_, spine) = read_epub_spine_list(&epub_path)?;
        let (_, entry_name) = spine
            .get(idx)
            .ok_or_else(|| EbookError::Corrupted("Índice de capítulo inválido.".into()))?;
        let f = std::fs::File::open(&epub_path).map_err(|e| EbookError::Io(e.to_string()))?;
        let mut zip = ZipArchive::new(f).map_err(|e| EbookError::Corrupted(e.to_string()))?;
        let mut raw_html = String::new();
        zip.by_name(entry_name)
            .map_err(|e| EbookError::Corrupted(e.to_string()))?
            .take(16 * 1024 * 1024)
            .read_to_string(&mut raw_html)
            .map_err(|e| EbookError::Io(e.to_string()))?;
        let safe_html = sanitize_book_html(&raw_html);
        let (text, imgs) = html_to_readable_text(&safe_html, Some(&entry_dir.join("images")));
        let ch_title = meta
            .toc
            .get(idx)
            .map(|t| t.title.clone())
            .or_else(|| first_heading_title(&safe_html))
            .unwrap_or_else(|| format!("Capítulo {}", idx + 1));
        return Ok(EbookChapter {
            index: idx,
            title: ch_title,
            html: safe_html,
            text,
            image_paths: imgs,
            chapter_count: meta.chapter_count,
        });
    }
    if fmt == EbookFormat::Epub {
        let (meta, spine) = read_epub_spine_list_with_cache(path, Some(cache_root))?;
        let idx = chapter_index.min(spine.len().saturating_sub(1));
        let (toc_title, entry_name) = spine
            .get(idx)
            .ok_or_else(|| EbookError::Corrupted("EPUB sem capítulos legíveis.".into()))?;
        let f = std::fs::File::open(path).map_err(|e| EbookError::Io(e.to_string()))?;
        let mut zip = ZipArchive::new(f).map_err(|e| EbookError::Corrupted(e.to_string()))?;
        let mut raw_html = String::new();
        zip.by_name(entry_name)
            .map_err(|e| EbookError::Corrupted(e.to_string()))?
            .take(16 * 1024 * 1024)
            .read_to_string(&mut raw_html)
            .map_err(|e| EbookError::Io(e.to_string()))?;
        // Extract inline images referenced by this chapter into cache so WebView can display illustrations.
        let ch_dir = entry_name.rsplit_once('/').map(|(d, _)| d).unwrap_or("");
        let img_cache_dir = cache_key_for(path).ok().map(|key| {
            if cache_root.file_name().and_then(|s| s.to_str()) == Some("ebook_cache") {
                cache_root.join(format!("epub_{key}")).join("images")
            } else {
                cache_root.join("ebook_cache").join(format!("epub_{key}")).join("images")
            }
        });
        let safe_html = sanitize_book_html(&raw_html);
        let mut extracted_imgs = Vec::new();
        if let Some(ref img_dir) = img_cache_dir {
            for img_tag in collect_xml_tags(&safe_html, "img") {
                if let Some(src) = extract_attr(img_tag, "src") {
                    if src.starts_with("http") || src.starts_with("data:") {
                        continue;
                    }
                    let resolved = resolve_zip_rel_path(ch_dir, &src);
                    if let Ok(zf) = zip.by_name(&resolved) {
                        let mut ibuf = Vec::new();
                        if zf.take(MAX_RESOURCE_BYTES as u64).read_to_end(&mut ibuf).is_ok() && !ibuf.is_empty() {
                            let fname = resolved.rsplit('/').next().unwrap_or("img.png");
                            let safe_fname: String = fname
                                .chars()
                                .map(|c| if c.is_ascii_alphanumeric() || c == '.' || c == '_' || c == '-' { c } else { '_' })
                                .collect();
                            let _ = std::fs::create_dir_all(img_dir);
                            let dest = img_dir.join(&safe_fname);
                            if std::fs::write(&dest, &ibuf).is_ok() {
                                extracted_imgs.push(dest.to_string_lossy().to_string());
                            }
                        }
                    }
                }
            }
        }
        let (text, imgs) = html_to_readable_text(&safe_html, img_cache_dir.as_deref());
        let all_imgs = if extracted_imgs.is_empty() { imgs } else { extracted_imgs };
        let ch_title = if !toc_title.starts_with("Capítulo ") {
            toc_title.clone()
        } else {
            first_heading_title(&safe_html).unwrap_or_else(|| toc_title.clone())
        };
        return Ok(EbookChapter {
            index: idx,
            title: ch_title,
            html: safe_html,
            text,
            image_paths: all_imgs,
            chapter_count: meta.chapter_count,
        });
    }
    let bytes = std::fs::read(path).map_err(|e| EbookError::Io(e.to_string()))?;
    let raw = String::from_utf8_lossy(&bytes).into_owned();
    let (html, text) = if fmt == EbookFormat::Html {
        let safe = sanitize_book_html(&raw);
        let (t, _) = html_to_readable_text(&safe, None);
        (safe, t)
    } else {
        let t = raw.replace("\r\n", "\n").replace('\r', "\n");
        (xml_escape(&t), t)
    };
    Ok(EbookChapter {
        index: 0,
        title: path.file_stem().and_then(|s| s.to_str()).unwrap_or("Documento").to_string(),
        html,
        text,
        image_paths: Vec::new(),
        chapter_count: 1,
    })
}

pub fn search_ebook_text(path: &Path, query: &str, cache_root: &Path) -> Result<Vec<EbookSearchHit>, EbookError> {
    let q = query.trim().to_lowercase();
    if q.is_empty() {
        return Ok(Vec::new());
    }
    let fmt = detect_ebook_format(path)
        .ok_or_else(|| EbookError::Unsupported(path.display().to_string()))?;
    let mut hits = Vec::new();
    // Open ZIP archive once for EPUB/MOBI instead of re-parsing OPF per chapter (fixes O(N^2)).
    if fmt == EbookFormat::Epub || fmt.is_mobi_family() {
        let epub_path = if fmt.is_mobi_family() {
            let (_, entry_dir) = ensure_mobi_cached(path, fmt, cache_root)?;
            entry_dir.join("book.epub")
        } else {
            path.to_path_buf()
        };
        let (meta, spine) = read_epub_spine_list_with_cache(&epub_path, Some(cache_root))?;
        let f = std::fs::File::open(&epub_path).map_err(|e| EbookError::Io(e.to_string()))?;
        let mut zip = ZipArchive::new(f).map_err(|e| EbookError::Corrupted(e.to_string()))?;
        for (idx, (toc_title, entry_name)) in spine.iter().enumerate() {
            let mut raw_html = String::new();
            if zip.by_name(entry_name).and_then(|zf| Ok(zf.take(16 * 1024 * 1024).read_to_string(&mut raw_html))).is_err() {
                continue;
            }
            let safe_html = sanitize_book_html(&raw_html);
            let (text, _) = html_to_readable_text(&safe_html, None);
            let low = text.to_lowercase();
            if let Some(pos) = low.find(&q) {
                let match_count = low.matches(&q).count();
                let char_pos = low[..pos].chars().count();
                let chars: Vec<char> = text.chars().collect();
                let start = char_pos.saturating_sub(45);
                let end = (char_pos + q.chars().count() + 85).min(chars.len());
                let snippet: String = chars[start..end].iter().collect();
                let ch_title = meta.toc.get(idx).map(|t| t.title.clone()).unwrap_or_else(|| toc_title.clone());
                hits.push(EbookSearchHit {
                    chapter_index: idx,
                    chapter_title: ch_title,
                    snippet: snippet.trim().to_string(),
                    match_count,
                });
                if hits.len() >= MAX_SEARCH_HITS {
                    break;
                }
            }
        }
        return Ok(hits);
    }
    let ch = load_ebook_chapter(path, 0, cache_root)?;
    let low = ch.text.to_lowercase();
    if let Some(pos) = low.find(&q) {
        let match_count = low.matches(&q).count();
        let char_pos = low[..pos].chars().count();
        let chars: Vec<char> = ch.text.chars().collect();
        let start = char_pos.saturating_sub(45);
        let end = (char_pos + q.chars().count() + 85).min(chars.len());
        let snippet: String = chars[start..end].iter().collect();
        hits.push(EbookSearchHit {
            chapter_index: 0,
            chapter_title: ch.title,
            snippet: snippet.trim().to_string(),
            match_count,
        });
    }
    Ok(hits)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitizes_scripts_handlers_and_javascript_urls() {
        let evil = r#"<h1>Oi</h1><script>alert('xss')</script><iframe src="https://evil"></iframe><p onclick="boom()">Texto <a href="javascript:alert(1)">link</a> seguro</p>"#;
        let clean = sanitize_book_html(evil);
        assert!(clean.contains("<h1>Oi</h1>"));
        assert!(clean.contains("Texto"));
        assert!(!clean.to_ascii_lowercase().contains("<script"));
        assert!(!clean.to_ascii_lowercase().contains("<iframe"));
        assert!(!clean.to_ascii_lowercase().contains("onclick"));
        assert!(!clean.to_ascii_lowercase().contains("javascript:"));
    }

    #[test]
    fn handles_corrupted_file_gracefully() {
        let tmp = tempfile::tempdir().unwrap();
        let bad = tmp.path().join("broken.mobi");
        std::fs::write(&bad, b"NOT_A_REAL_MOBI_FILE_DATA_1234567890").unwrap();
        let err = inspect_ebook(&bad, tmp.path()).unwrap_err();
        assert!(matches!(err, EbookError::Corrupted(_)));
    }

    #[test]
    fn handles_corpus_fixtures_when_present() {
        let Ok(dir_env) = std::env::var("NOX_AD7_FIXTURES") else {
            return;
        };
        let dir = std::path::Path::new(&dir_env);
        if !dir.is_dir() {
            return;
        }
        let cache = tempfile::tempdir().unwrap();
        let mut mobi_count = 0usize;
        let mut azw_count = 0usize;
        let mut azw3_count = 0usize;
        let mut drm_rejected = 0usize;
        let mut corrupt_rejected = 0usize;
        for entry in std::fs::read_dir(dir).unwrap().flatten() {
            let p = entry.path();
            let ext = p.extension().and_then(|s| s.to_str()).unwrap_or("").to_ascii_lowercase();
            let name = p.file_name().and_then(|s| s.to_str()).unwrap_or("");
            if name.starts_with("drm_") {
                let err = inspect_ebook(&p, cache.path()).unwrap_err();
                assert!(matches!(err, EbookError::DrmProtected(_)), "DRM file {name} must return DrmProtected, got {err:?}");
                drm_rejected += 1;
                continue;
            }
            if name.starts_with("corrupt_") {
                assert!(inspect_ebook(&p, cache.path()).is_err(), "Corrupt file {name} must fail gracefully");
                corrupt_rejected += 1;
                continue;
            }
            if matches!(ext.as_str(), "mobi" | "azw" | "azw3") {
                let m1 = inspect_ebook(&p, cache.path()).unwrap_or_else(|e| panic!("{name}: {e}"));
                assert!(!m1.cache_hit);
                assert!(m1.chapter_count >= 1, "{name} should have >=1 chapter");
                let ch_idx = if m1.is_kf8 && m1.chapter_count > 1 { 1 } else { 0 };
                let ch0 = load_ebook_chapter(&p, ch_idx, cache.path()).unwrap_or_else(|e| panic!("{name} ch{ch_idx}: {e}"));
                assert!(!ch0.text.trim().is_empty(), "{name} ch{ch_idx} text must be non-empty");
                let low_html = ch0.html.to_ascii_lowercase();
                assert!(!low_html.contains("<script"), "{name} must sanitize <script>");
                assert!(!low_html.contains("<iframe"), "{name} must sanitize <iframe>");
                assert!(!low_html.contains("onerror="), "{name} must sanitize onerror=");
                assert!(!low_html.contains("onclick="), "{name} must sanitize onclick=");
                assert!(!low_html.contains("javascript:"), "{name} must sanitize javascript:");
                if name.starts_with("ja_cjk_ptbr") {
                    assert!(ch0.text.contains("吾輩は猫である"), "{name} must preserve Japanese UTF-8");
                    assert!(ch0.text.contains("coração") && ch0.text.contains("capítulo"), "{name} must preserve PT-BR accents");
                }
                if name.starts_with("xss_") {
                    assert!(!ch0.text.contains("window.__xss"), "{name} must strip script body");
                }
                let m2 = inspect_ebook(&p, cache.path()).unwrap();
                assert!(m2.cache_hit, "{name} second open must hit cache");
                match ext.as_str() {
                    "mobi" => mobi_count += 1,
                    "azw" => azw_count += 1,
                    "azw3" => azw3_count += 1,
                    _ => {}
                }
                println!("CORPUS_OK file={name} fmt={} kf8={} ch={} cover={} title={}", m1.format, m1.is_kf8, m1.chapter_count, m1.cover_path.is_some(), m1.title);
            }
        }
        assert!(mobi_count >= 5, "Expected >=5 mobi fixtures, got {mobi_count}");
        assert!(azw_count >= 5, "Expected >=5 azw fixtures, got {azw_count}");
        assert!(azw3_count >= 5, "Expected >=5 azw3 fixtures, got {azw3_count}");
        assert!(drm_rejected >= 2, "Expected >=2 DRM negative fixtures, got {drm_rejected}");
        assert!(corrupt_rejected >= 1, "Expected >=1 corrupt negative fixture, got {corrupt_rejected}");
        println!("TESTED_CORPUS mobi={mobi_count} azw={azw_count} azw3={azw3_count} drm={drm_rejected} corrupt={corrupt_rejected}");
    }

    #[test]
    fn r26_parses_synthetic_epub_cover_toc_inline_image_and_search() {
        use std::io::Write;
        let tmp = tempfile::tempdir().unwrap();
        let epub = tmp.path().join("r26_synth.epub");
        let cache = tmp.path().join("cache_dir");
        // Tiny valid 1x1 PNG bytes
        let tiny_png: &[u8] = &[
            0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D,
            0x49, 0x48, 0x44, 0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x02, 0x00, 0x00, 0x00, 0x90, 0x77, 0x53, 0xDE, 0x00, 0x00, 0x00,
            0x0C, 0x49, 0x44, 0x41, 0x54, 0x08, 0xD7, 0x63, 0xF8, 0xCF, 0xC0, 0x00,
            0x00, 0x03, 0x01, 0x01, 0x00, 0x18, 0xDD, 0x8D, 0xB0, 0x00, 0x00, 0x00,
            0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE, 0x42, 0x60, 0x82,
        ];
        {
            let f = std::fs::File::create(&epub).unwrap();
            let mut z = zip::ZipWriter::new(f);
            let stored = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
            let def = zip::write::SimpleFileOptions::default();
            z.start_file("mimetype", stored).unwrap();
            z.write_all(b"application/epub+zip").unwrap();
            z.start_file("META-INF/container.xml", def).unwrap();
            z.write_all(br#"<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"#).unwrap();
            z.start_file("OEBPS/images/cover.png", def).unwrap();
            z.write_all(tiny_png).unwrap();
            z.start_file("OEBPS/images/illu.png", def).unwrap();
            z.write_all(tiny_png).unwrap();
            z.start_file("OEBPS/nav.xhtml", def).unwrap();
            z.write_all("<html><body><nav epub:type=\"toc\"><ol><li><a href=\"Text/ch1.xhtml\">Prólogo Real</a></li><li><a href=\"Text/ch2.xhtml\">Capítulo 2</a></li></ol></nav></body></html>".as_bytes()).unwrap();
            z.start_file("OEBPS/Text/ch1.xhtml", def).unwrap();
            z.write_all("<html><body><h1>Prólogo</h1><p>Aventura Coração NoxLab</p><img src=\"../images/illu.png\"/></body></html>".as_bytes()).unwrap();
            z.start_file("OEBPS/Text/ch2.xhtml", def).unwrap();
            z.write_all("<html><body><h1>Dois</h1><p>Segundo capítulo İstanbul</p></body></html>".as_bytes()).unwrap();
            z.start_file("OEBPS/content.opf", def).unwrap();
            z.write_all(br#"<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Nox EPUB R26</dc:title><dc:creator>Lab</dc:creator><dc:language>pt-BR</dc:language></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/><item id="cov" href="images/cover.png" media-type="image/png" properties="cover-image"/><item id="il" href="images/illu.png" media-type="image/png"/><item id="c1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="Text/ch2.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>"#).unwrap();
            z.finish().unwrap();
        }
        let meta = inspect_ebook(&epub, &cache).unwrap();
        assert_eq!(meta.title, "Nox EPUB R26");
        assert_eq!(meta.chapter_count, 2);
        let cover_p = meta.cover_path.expect("cover should be extracted");
        assert!(!cover_p.contains("ebook_cache/ebook_cache") && !cover_p.contains("ebook_cache\\ebook_cache"));
        assert!(std::path::Path::new(&cover_p).is_file());
        let ch0 = load_ebook_chapter(&epub, 0, &cache).unwrap();
        assert_eq!(ch0.title, "Prólogo Real");
        assert!(ch0.text.contains("NoxLab"));
        assert!(!ch0.image_paths.is_empty(), "inline image should be extracted");
        let hits = search_ebook_text(&epub, "noxlab", &cache).unwrap();
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].chapter_index, 0);
        assert_eq!(hits[0].chapter_title, "Prólogo Real");
    }
}
