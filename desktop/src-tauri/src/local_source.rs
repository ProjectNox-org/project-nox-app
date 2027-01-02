//! Unified Local Folder scanner & safe reader for:
//! - Manga (`local/`): work dirs, chapter dirs with loose images, loose images directly in work dir, CBZ/ZIP/CBR
//! - Anime (`localanime/`): series dirs -> seasons -> episodes (10 video formats) + external subtitles
//! - Light Novels (`localnovel/`): EPUB/MOBI/AZW/AZW3/PRC/TXT/HTML/HTM + chapter folders
//! - Streaming (`localstreaming/`): movies or series dirs -> seasons -> episodes + external subtitles
//!
//! Security & integrity guarantees:
//! - Rejects symlinks pointing outside the configured root directory.
//! - Protects ZIP/CBZ/EPUB extraction against ZIP Slip (`..`, leading `/`, backslashes, Windows drive prefixes).
//! - Allows legitimate Unix/Unicode colons inside archive entries (e.g. `Ch 1: Awakening.xhtml`).
//! - Caps individual decompressed entries against zip-bombs (`MAX_ENTRY_UNCOMPRESSED_BYTES`).
//! - Sanitizes HTML/EPUB chapter content with ASCII case-folding (zero UTF-8 byte-offset panics on Turkish `İ`, etc.).
//! - Never modifies or deletes original user files; never creates phantom dirs when storage is unmounted.

use nox_core_domain::natural_cmp;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::io::Read;
use std::path::{Component, Path, PathBuf};
use walkdir::WalkDir;

pub const MAX_ENTRY_UNCOMPRESSED_BYTES: u64 = 64 * 1024 * 1024;
pub const MAX_ARCHIVE_ENTRIES: usize = 5_000;

pub const MANGA_ARCHIVE_EXTS: &[&str] = &["cbz", "cbr", "zip", "cb7"];
pub const IMAGE_EXTS: &[&str] = &["jpg", "jpeg", "png", "webp", "gif", "avif", "bmp"];
pub const VIDEO_EXTS: &[&str] = &[
    "mp4", "mkv", "avi", "mov", "flv", "webm", "ts", "m4v", "wmv", "3gp",
];
pub const SUBTITLE_EXTS: &[&str] = &["srt", "ass", "ssa", "vtt", "sub"];
pub const NOVEL_EXTS: &[&str] = &["epub", "mobi", "azw", "azw3", "prc", "txt", "html", "htm"];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum LocalMediaKind {
    Manga,
    Anime,
    Novel,
    Streaming,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct LocalItem {
    pub id: String,
    pub title: String,
    pub kind: LocalMediaKind,
    pub path: String,
    pub format: String,
    pub size_bytes: u64,
    #[serde(default)]
    pub work_title: Option<String>,
    #[serde(default)]
    pub season: Option<String>,
    #[serde(default)]
    pub subtitle_paths: Vec<String>,
    #[serde(default)]
    pub cover_path: Option<String>,
    #[serde(default)]
    pub is_directory: bool,
    #[serde(default)]
    pub entry_count: usize,
    #[serde(default)]
    pub modified_epoch_ms: u64,
    #[serde(default)]
    pub unsupported_reason: Option<String>,
}

/// Strips Windows `\\?\` verbatim prefix so mpv/WebView/URI consumers receive standard paths.
pub fn strip_verbatim_prefix(path: &Path) -> String {
    let raw = path.to_string_lossy();
    if let Some(rest) = raw.strip_prefix(r"\\?\UNC\") {
        format!(r"\\{rest}")
    } else if let Some(rest) = raw.strip_prefix(r"\\?\") {
        rest.to_string()
    } else {
        raw.into_owned()
    }
}

fn rel_forward_id(canon_root: &Path, canon_path: &Path) -> String {
    canon_path
        .strip_prefix(canon_root)
        .unwrap_or(canon_path)
        .to_string_lossy()
        .replace('\\', "/")
}

fn file_mtime_ms(meta: &std::fs::Metadata) -> u64 {
    meta.modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn is_ext_in(path: &Path, list: &[&str]) -> bool {
    let ext = path.extension().and_then(|s| s.to_str()).unwrap_or("").to_ascii_lowercase();
    list.contains(&ext.as_str())
}

fn is_cover_stem(path: &Path) -> bool {
    path.file_stem()
        .and_then(|s| s.to_str())
        .map(|s| s.eq_ignore_ascii_case("cover"))
        .unwrap_or(false)
}

fn find_dir_cover(dir: &Path) -> Option<String> {
    let entries = std::fs::read_dir(dir).ok()?;
    let mut covers = Vec::new();
    let priority = ["cover.png", "cover.jpg", "cover.jpeg", "cover.webp", "cover.avif"];
    for ent in entries.flatten() {
        let p = ent.path();
        if !p.is_file() {
            continue;
        }
        let name = ent.file_name().to_string_lossy().to_lowercase();
        if priority.contains(&name.as_str()) {
            return Some(strip_verbatim_prefix(&p));
        }
        if is_cover_stem(&p) && is_ext_in(&p, IMAGE_EXTS) {
            covers.push(p);
        }
    }
    covers.sort_by(|a, b| natural_cmp(&a.to_string_lossy(), &b.to_string_lossy()));
    covers.first().map(|p| strip_verbatim_prefix(p))
}

fn discover_sidecar_subtitles(video_path: &Path, canon_root: &Path) -> Vec<String> {
    let Some(parent) = video_path.parent() else { return Vec::new() };
    let stem = video_path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("")
        .to_lowercase();
    if stem.is_empty() {
        return Vec::new();
    }
    let Ok(rd) = std::fs::read_dir(parent) else { return Vec::new() };
    let mut subs = Vec::new();
    for ent in rd.flatten() {
        let p = ent.path();
        if ent.file_type().map(|t| t.is_symlink()).unwrap_or(true) || !p.is_file() {
            continue;
        }
        if !is_ext_in(&p, SUBTITLE_EXTS) {
            continue;
        }
        let sub_stem = p
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("")
            .to_lowercase();
        if sub_stem == stem || sub_stem.starts_with(&format!("{stem}.")) {
            if let Ok(canon) = std::fs::canonicalize(&p) {
                if canon.starts_with(canon_root) {
                    subs.push(strip_verbatim_prefix(&canon));
                }
            }
        }
    }
    subs.sort_by(|a, b| natural_cmp(a, b));
    subs
}

fn dir_kind_hint(root: &Path) -> Option<LocalMediaKind> {
    let folder = root.file_name().and_then(|s| s.to_str()).unwrap_or("").to_ascii_lowercase();
    match folder.as_str() {
        "localanime" => Some(LocalMediaKind::Anime),
        "localnovel" => Some(LocalMediaKind::Novel),
        "localstreaming" => Some(LocalMediaKind::Streaming),
        "local" => Some(LocalMediaKind::Manga),
        _ => None,
    }
}

fn count_loose_images(dir: &Path) -> (usize, u64) {
    let Ok(rd) = std::fs::read_dir(dir) else { return (0, 0) };
    let mut count = 0usize;
    let mut bytes = 0u64;
    for ent in rd.flatten() {
        let p = ent.path();
        if ent.file_type().map(|t| t.is_symlink()).unwrap_or(true) || !p.is_file() {
            continue;
        }
        if is_ext_in(&p, IMAGE_EXTS) && !is_cover_stem(&p) {
            count += 1;
            bytes += ent.metadata().map(|m| m.len()).unwrap_or(0);
        }
    }
    (count, bytes)
}

fn has_nested_supported_content(dir: &Path) -> bool {
    let Ok(rd) = std::fs::read_dir(dir) else { return false };
    for ent in rd.flatten() {
        let p = ent.path();
        let name = ent.file_name().to_string_lossy().to_string();
        if name.starts_with('.') {
            continue;
        }
        if p.is_file() && (is_ext_in(&p, MANGA_ARCHIVE_EXTS) || is_ext_in(&p, VIDEO_EXTS) || is_ext_in(&p, NOVEL_EXTS)) {
            return true;
        }
        if p.is_dir() && count_loose_images(&p).0 > 0 {
            return true;
        }
    }
    false
}

pub fn scan_unified_local_folder(root: &Path) -> Result<Vec<LocalItem>, String> {
    if !root.exists() {
        return Ok(Vec::new());
    }
    let canon_root = std::fs::canonicalize(root).map_err(|e| format!("Erro acessando pasta local: {e}"))?;
    let hint = dir_kind_hint(root);
    let mut items = Vec::new();
    let mut seen_paths = HashSet::new();

    for entry in WalkDir::new(&canon_root).follow_links(false).max_depth(4) {
        let Ok(entry) = entry else { continue };
        let path = entry.path();
        if path == canon_root {
            continue;
        }
        let file_name = entry.file_name().to_string_lossy();
        if file_name.starts_with('.') {
            continue;
        }
        if entry.file_type().is_symlink() {
            continue;
        }
        let Ok(canon) = std::fs::canonicalize(path) else { continue };
        if !canon.starts_with(&canon_root) {
            continue;
        }

        let rel_path = rel_forward_id(&canon_root, &canon);
        let rel_parts: Vec<&str> = rel_path.split('/').filter(|s| !s.is_empty()).collect();
        let work_title = if rel_parts.len() >= 2 {
            Some(rel_parts[0].to_string())
        } else {
            None
        };
        let season = if rel_parts.len() >= 3 {
            Some(rel_parts[1].to_string())
        } else {
            None
        };
        let meta = entry.metadata().ok();
        let mtime_ms = meta.as_ref().map(file_mtime_ms).unwrap_or(0);

        if entry.file_type().is_dir() {
            // Only emit leaf chapter directories containing loose images (or a manga work dir with loose images).
            let (img_count, img_bytes) = count_loose_images(&canon);
            if img_count > 0 && !has_nested_supported_content(&canon) {
                let kind = hint.unwrap_or(LocalMediaKind::Manga);
                if matches!(kind, LocalMediaKind::Manga) {
                    let clean_path = strip_verbatim_prefix(&canon);
                    if seen_paths.insert(clean_path.clone()) {
                        let cover = find_dir_cover(&canon)
                            .or_else(|| canon.parent().filter(|p| *p != canon_root).and_then(find_dir_cover));
                        items.push(LocalItem {
                            id: format!("local:manga:{rel_path}"),
                            title: file_name.into_owned(),
                            kind: LocalMediaKind::Manga,
                            path: clean_path,
                            format: "dir".into(),
                            size_bytes: img_bytes,
                            work_title,
                            season,
                            subtitle_paths: Vec::new(),
                            cover_path: cover,
                            is_directory: true,
                            entry_count: img_count,
                            modified_epoch_ms: mtime_ms,
                            unsupported_reason: None,
                        });
                    }
                }
            }
            continue;
        }

        if !entry.file_type().is_file() {
            continue;
        }
        let ext = path
            .extension()
            .and_then(|s| s.to_str())
            .unwrap_or("")
            .to_ascii_lowercase();
        if ext == "pdf" {
            let clean_path = strip_verbatim_prefix(&canon);
            if seen_paths.insert(clean_path.clone()) {
                let size_bytes = meta.as_ref().map(|m| m.len()).unwrap_or(0);
                let title = path.file_stem().and_then(|s| s.to_str()).unwrap_or("Untitled").to_string();
                items.push(LocalItem {
                    id: format!("local:manga:{rel_path}"),
                    title,
                    kind: LocalMediaKind::Manga,
                    path: clean_path,
                    format: ext,
                    size_bytes,
                    work_title,
                    season,
                    subtitle_paths: Vec::new(),
                    cover_path: canon.parent().and_then(find_dir_cover),
                    is_directory: false,
                    entry_count: 1,
                    modified_epoch_ms: mtime_ms,
                    unsupported_reason: Some("Leitura nativa de PDF ainda não disponível no Desktop.".into()),
                });
            }
            continue;
        }
        let (kind, unsupported_reason) = if MANGA_ARCHIVE_EXTS.contains(&ext.as_str()) {
            let reason = if matches!(ext.as_str(), "cbr" | "cb7") {
                Some(format!("Arquivo .{ext} detectado; conversão para .cbz/.zip necessária para leitura nativa."))
            } else {
                None
            };
            (LocalMediaKind::Manga, reason)
        } else if VIDEO_EXTS.contains(&ext.as_str()) {
            let video_kind = match hint {
                Some(LocalMediaKind::Streaming) => LocalMediaKind::Streaming,
                _ => LocalMediaKind::Anime,
            };
            (video_kind, None)
        } else if NOVEL_EXTS.contains(&ext.as_str()) {
            if file_name.eq_ignore_ascii_case("details.json") {
                continue;
            }
            (LocalMediaKind::Novel, None)
        } else {
            continue;
        };
        let clean_path = strip_verbatim_prefix(&canon);
        if !seen_paths.insert(clean_path.clone()) {
            continue;
        }
        let title = path
            .file_stem()
            .and_then(|s| s.to_str())
            .unwrap_or("Untitled")
            .to_string();
        let size_bytes = meta.as_ref().map(|m| m.len()).unwrap_or(0);
        let subtitle_paths = if matches!(kind, LocalMediaKind::Anime | LocalMediaKind::Streaming) {
            discover_sidecar_subtitles(&canon, &canon_root)
        } else {
            Vec::new()
        };
        let cover_path = canon
            .parent()
            .filter(|p| *p != canon_root)
            .and_then(find_dir_cover)
            .or_else(|| canon.parent().and_then(|p| p.parent()).filter(|p| *p != canon_root && p.starts_with(&canon_root)).and_then(find_dir_cover));
        items.push(LocalItem {
            id: format!("local:{}:{rel_path}", format!("{kind:?}").to_lowercase()),
            title,
            kind,
            path: clean_path,
            format: ext,
            size_bytes,
            work_title,
            season,
            subtitle_paths,
            cover_path,
            is_directory: false,
            entry_count: 1,
            modified_epoch_ms: mtime_ms,
            unsupported_reason,
        });
    }
    items.sort_by(|a, b| {
        natural_cmp(a.work_title.as_deref().unwrap_or(&a.title), b.work_title.as_deref().unwrap_or(&b.title))
            .then_with(|| natural_cmp(a.season.as_deref().unwrap_or(""), b.season.as_deref().unwrap_or("")))
            .then_with(|| natural_cmp(&a.title, &b.title))
    });
    Ok(items)
}

fn has_windows_drive_prefix(name: &str) -> bool {
    let b = name.as_bytes();
    b.len() >= 2 && b[0].is_ascii_alphabetic() && b[1] == b':'
}

pub fn validate_zip_entry_name(name: &str) -> Result<(), String> {
    if name.contains('\0') || name.contains('\\') || name.starts_with('/') || has_windows_drive_prefix(name) {
        return Err(format!("Entrada ZIP insegura bloqueada: {name}"));
    }
    for comp in Path::new(name).components() {
        match comp {
            Component::ParentDir | Component::RootDir | Component::Prefix(_) => {
                return Err(format!("ZIP Slip bloqueado: {name}"));
            }
            _ => {}
        }
    }
    Ok(())
}

/// Safely reads an archive listing (CBZ/ZIP/EPUB) blocking ZIP Slip and entry bombs.
pub fn list_archive_entries_safe(archive_path: &Path) -> Result<Vec<String>, String> {
    let f = std::fs::File::open(archive_path).map_err(|e| format!("Erro abrindo arquivo: {e}"))?;
    let mut zip = zip::ZipArchive::new(f).map_err(|e| format!("Arquivo ZIP/CBZ/EPUB inválido: {e}"))?;
    if zip.len() > MAX_ARCHIVE_ENTRIES {
        return Err(format!("Arquivo excede limite seguro de entradas ({MAX_ARCHIVE_ENTRIES})"));
    }
    let mut names = Vec::with_capacity(zip.len());
    for i in 0..zip.len() {
        let entry = zip.by_index(i).map_err(|e| format!("Erro lendo entrada ZIP: {e}"))?;
        let name = entry.name().to_string();
        validate_zip_entry_name(&name)?;
        if entry.size() > MAX_ENTRY_UNCOMPRESSED_BYTES {
            return Err(format!("Entrada excede limite de proteção contra zip-bomb: {name}"));
        }
        if !entry.is_dir() {
            names.push(name);
        }
    }
    names.sort_by(|a, b| natural_cmp(a, b));
    Ok(names)
}

/// Safely extracts one entry from a CBZ/EPUB/ZIP with bounded decompression size.
pub fn read_archive_entry_safe(archive_path: &Path, entry_name: &str) -> Result<Vec<u8>, String> {
    validate_zip_entry_name(entry_name)?;
    let f = std::fs::File::open(archive_path).map_err(|e| format!("Erro abrindo arquivo: {e}"))?;
    let mut zip = zip::ZipArchive::new(f).map_err(|e| format!("ZIP inválido: {e}"))?;
    let entry = zip.by_name(entry_name).map_err(|e| format!("Entrada não encontrada: {e}"))?;
    let mut buf = Vec::new();
    entry
        .take(MAX_ENTRY_UNCOMPRESSED_BYTES + 1)
        .read_to_end(&mut buf)
        .map_err(|e| format!("Erro extraindo entrada: {e}"))?;
    if (buf.len() as u64) > MAX_ENTRY_UNCOMPRESSED_BYTES {
        return Err("Entrada excedeu limite anti zip-bomb durante extração".into());
    }
    Ok(buf)
}

/// Strips dangerous HTML tags/scripts before displaying Light Novel chapters in WebView.
/// Uses `to_ascii_lowercase()` so byte indices ALWAYS match `out` 1:1 for all Unicode text.
pub fn sanitize_novel_html(raw: &str) -> String {
    let mut out = raw.to_string();
    for tag in ["script", "iframe", "object", "embed", "style"] {
        loop {
            let lower = out.to_ascii_lowercase();
            let open = format!("<{tag}");
            let close = format!("</{tag}>");
            let Some(start) = lower.find(&open) else { break };
            if let Some(end_rel) = lower[start..].find(&close) {
                let end = start + end_rel + close.len();
                out.replace_range(start..end, "");
            } else if let Some(gt) = lower[start..].find('>') {
                out.replace_range(start..start + gt + 1, "");
            } else {
                out.truncate(start);
                break;
            }
        }
    }
    let bytes = out.as_bytes();
    let mut cleaned = String::with_capacity(out.len());
    let mut i = 0;
    let mut in_tag = false;
    while i < bytes.len() {
        let ch = out[i..].chars().next().unwrap();
        let ch_len = ch.len_utf8();
        if ch == '<' {
            in_tag = true;
            cleaned.push(ch);
            i += ch_len;
            continue;
        }
        if ch == '>' {
            in_tag = false;
            cleaned.push(ch);
            i += ch_len;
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
                        let quote = bytes[m];
                        m += 1;
                        while m < bytes.len() && bytes[m] != quote {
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
        i += ch_len;
    }
    let mut out = cleaned;
    for scheme in ["javascript:", "vbscript:", "data:text/html"] {
        loop {
            let lower = out.to_ascii_lowercase();
            let Some(pos) = lower.find(scheme) else { break };
            out.replace_range(pos..pos + scheme.len(), "");
        }
    }
    out
}

pub fn ensure_canonical_under_root(root: &Path, candidate: &Path) -> Result<PathBuf, String> {
    let cr = std::fs::canonicalize(root).map_err(|e| e.to_string())?;
    let cc = std::fs::canonicalize(candidate).map_err(|e| e.to_string())?;
    if !cc.starts_with(&cr) {
        return Err("Acesso fora da Pasta Local Unificada bloqueado".into());
    }
    Ok(cc)
}

pub fn ensure_canonical_under_any_root(roots: &[PathBuf], candidate: &Path) -> Result<PathBuf, String> {
    let cc = std::fs::canonicalize(candidate).map_err(|e| e.to_string())?;
    for root in roots {
        if let Ok(cr) = std::fs::canonicalize(root) {
            if cc.starts_with(&cr) {
                return Ok(cc);
            }
        }
    }
    Err("Acesso fora das pastas permitidas bloqueado".into())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::Write;
    use tempfile::TempDir;

    #[test]
    fn scans_unified_folder_blocks_zip_slip_and_sanitizes_html() {
        let tmp = TempDir::new().unwrap();
        let cbz = tmp.path().join("manga1.cbz");
        {
            let f = std::fs::File::create(&cbz).unwrap();
            let mut z = zip::ZipWriter::new(f);
            let opt = zip::write::SimpleFileOptions::default();
            z.start_file("010.png", opt).unwrap();
            z.write_all(b"PNG").unwrap();
            z.start_file("002.png", opt).unwrap();
            z.write_all(b"PNG").unwrap();
            z.finish().unwrap();
        }
        std::fs::write(tmp.path().join("ep1.mp4"), b"MP4").unwrap();
        std::fs::write(tmp.path().join("ep1.pt-BR.srt"), b"SRT").unwrap();
        std::fs::write(tmp.path().join("vol1.epub"), b"EPUB").unwrap();

        let items = scan_unified_local_folder(tmp.path()).unwrap();
        assert_eq!(items.len(), 3);
        assert!(items.iter().any(|i| i.kind == LocalMediaKind::Manga));
        let anime = items.iter().find(|i| i.kind == LocalMediaKind::Anime).unwrap();
        assert_eq!(anime.subtitle_paths.len(), 1);
        assert!(items.iter().any(|i| i.kind == LocalMediaKind::Novel));

        // Natural ordering in CBZ entries
        assert_eq!(list_archive_entries_safe(&cbz).unwrap(), vec!["002.png", "010.png"]);
        assert!(validate_zip_entry_name("Ch 1: Awakening.xhtml").is_ok());
        assert!(validate_zip_entry_name("../evil").is_err());
        assert!(validate_zip_entry_name("/etc/passwd").is_err());
        assert!(validate_zip_entry_name("C:\\evil").is_err());
        assert!(validate_zip_entry_name("C:evil.txt").is_err());

        // Turkish dotted I (U+0130) must NEVER panic on byte offsets
        let dirty = "<p>İstanbul İİİ</p><script>alert(1)</script><iframe src='x'></iframe><img src=x onerror=alert(1)><a href=\"JaVaScRiPt:alert(2)\" ONCLICK='evil()'>Link K</a><p>World</p>";
        let clean = sanitize_novel_html(dirty);
        assert!(!clean.to_ascii_lowercase().contains("<script"));
        assert!(!clean.to_ascii_lowercase().contains("<iframe"));
        assert!(!clean.to_ascii_lowercase().contains("onerror="));
        assert!(!clean.to_ascii_lowercase().contains("onclick="));
        assert!(!clean.to_ascii_lowercase().contains("javascript:"));
        assert!(clean.contains("İstanbul") && clean.contains("World") && clean.contains("Link"));
    }

    #[test]
    fn scans_four_modalities_nested_loose_images_and_streaming() {
        let tmp = TempDir::new().unwrap();
        let manga_ch = tmp.path().join("local/Obra/Cap 2");
        std::fs::create_dir_all(&manga_ch).unwrap();
        std::fs::write(manga_ch.join("1.jpg"), b"J").unwrap();
        std::fs::write(tmp.path().join("local/Obra/cover.png"), b"C").unwrap();
        assert_eq!(scan_unified_local_folder(&tmp.path().join("local")).unwrap().len(), 1);
        assert!(scan_unified_local_folder(&tmp.path().join("local")).unwrap()[0].cover_path.is_some());

        let stream_dir = tmp.path().join("localstreaming/Serie/Season 1");
        std::fs::create_dir_all(&stream_dir).unwrap();
        std::fs::write(stream_dir.join("S01E01.mkv"), b"V").unwrap();
        std::fs::write(stream_dir.join("S01E01.srt"), b"S").unwrap();
        let s_items = scan_unified_local_folder(&tmp.path().join("localstreaming")).unwrap();
        assert_eq!(s_items.len(), 1);
        assert_eq!(s_items[0].kind, LocalMediaKind::Streaming);
        assert_eq!(s_items[0].season.as_deref(), Some("Season 1"));
        assert_eq!(s_items[0].subtitle_paths.len(), 1);
    }

    #[test]
    fn corrupt_archive_does_not_abort_folder_scan() {
        let tmp = TempDir::new().unwrap();
        let corrupt = tmp.path().join("broken.cbz");
        std::fs::write(&corrupt, b"not-a-valid-zip-header").unwrap();
        std::fs::write(tmp.path().join("good.mp4"), b"MP4").unwrap();
        std::fs::write(tmp.path().join("book.epub"), b"EPUB").unwrap();
        let items = scan_unified_local_folder(tmp.path()).unwrap();
        assert_eq!(items.len(), 3);
        assert!(list_archive_entries_safe(&corrupt).is_err());
    }

    #[test]
    fn scans_unsupported_markers_and_blocks_symlink_escape() {
        let tmp = TempDir::new().unwrap();
        let root = tmp.path().join("root");
        let outside = tmp.path().join("outside.txt");
        std::fs::create_dir_all(&root).unwrap();
        std::fs::write(&outside, b"secret").unwrap();
        std::fs::write(root.join("ch1.cbr"), b"Rar!").unwrap();
        std::fs::write(root.join("ch2.cb7"), b"7z").unwrap();
        std::fs::write(root.join("ch3.pdf"), b"%PDF").unwrap();
        std::fs::write(root.join("ch4.zip"), b"not-a-zip").unwrap();
        let items = scan_unified_local_folder(&root).unwrap();
        for ext in ["cbr", "cb7", "pdf"] {
            let found = items.iter().find(|i| i.format == ext).expect(ext);
            assert!(found.unsupported_reason.is_some(), "Expected unsupported_reason for {ext}");
        }

        #[cfg(unix)]
        {
            let link = root.join("escape.txt");
            std::os::unix::fs::symlink(&outside, &link).unwrap();
            assert!(ensure_canonical_under_any_root(&[root.clone()], &link).is_err());
        }
    }

    #[test]
    fn preserves_details_json_unknown_fields_and_creates_no_noxml() {
        use sha2::{Digest, Sha256};
        let tmp = TempDir::new().unwrap();
        let work_dir = tmp.path().join("local/Obra Coração 日本語");
        std::fs::create_dir_all(&work_dir).unwrap();
        let details_path = work_dir.join("details.json");
        let raw_details = r#"{
  "title": "Obra Customizada",
  "author": "Autor Teste",
  "description": "Descrição com acentuação e emoji 🔥",
  "r26_1_custom_meta": "keep-verbatim",
  "extra_nested": { "flag": true, "count": 42 }
}"#;
        let cover_path = work_dir.join("cover.png");
        let ch_path = work_dir.join("Cap 1.cbz");
        std::fs::write(&details_path, raw_details.as_bytes()).unwrap();
        std::fs::write(&cover_path, b"\x89PNG\r\n\x1a\nFAKECOVER").unwrap();
        std::fs::write(&ch_path, b"PK\x03\x04FAKECBZ").unwrap();

        let hash_file = |p: &Path| -> String {
            let bytes = std::fs::read(p).unwrap();
            hex::encode(Sha256::digest(&bytes))
        };
        let h_details_before = hash_file(&details_path);
        let h_cover_before = hash_file(&cover_path);
        let h_ch_before = hash_file(&ch_path);

        // Multiple consecutive scans must never rewrite, delete, or create `.noxml`
        for _ in 0..3 {
            let items = scan_unified_local_folder(&tmp.path().join("local")).unwrap();
            assert_eq!(items.len(), 1);
            assert!(items[0].cover_path.is_some());
            assert!(!items.iter().any(|i| i.path.ends_with("details.json")));
        }

        assert!(!work_dir.join(".noxml").exists(), ".noxml must never be created");
        assert_eq!(hash_file(&details_path), h_details_before);
        assert_eq!(hash_file(&cover_path), h_cover_before);
        assert_eq!(hash_file(&ch_path), h_ch_before);
    }
}
