//! Minimal, zero-extra-dep protobuf wire decoder for Tachiyomi / Mihon / Project Nox `.tachibk`
//! (gzip-compressed protobuf) backups.
//!
//! Field numbers mirror `app/src/main/java/eu/kanade/tachiyomi/data/backup/models/*.kt`:
//! - Backup: 1=backupManga, 2=backupCategories, 101=backupSources, 104=backupPreferences,
//!   105=backupSourcePreferences, 106=backupExtensionStores, 107=backupPrivateExtensions,
//!   108=backupNovelPlugins, 109=backupMergeGroups, 110=backupEntryMediaTypes.
//! - BackupManga: 1=source(i64), 2=url, 3=title, 4=artist, 5=author, 6=description, 7=genre[],
//!   8=status, 9=thumbnailUrl, 13=dateAdded, 16=chapters[], 17=categories[], 100=favorite(bool),
//!   104=history[], 106=lastModifiedAt.
//! - BackupChapter: 1=url, 2=name, 3=scanlator, 4=read(bool), 5=bookmark(bool),
//!   6=lastPageRead(i64), 7=dateFetch, 8=dateUpload, 9=chapterNumber(f32), 10=sourceOrder,
//!   11=lastModifiedAt.
//! - BackupHistory: 1=url, 2=lastRead(i64), 3=readDuration(i64).
//! - BackupCategory: 1=name, 2=order(i64), 3=id(i64), 100=flags(i64).
//! - BackupSource: 1=name, 2=sourceId(i64).
//! - BackupExtensionStore: 1=indexUrl, 2=name, 3=badgeLabel, 4=contactWebsite, 5=signingKey.
//! - BackupEntryMediaType: 1=source(i64), 2=url, 3=contentType(i64: 0=manga,1=novel,2=anime,3=streaming).

use crate::db::{
    AppDb, ChapterProgressDto, HistoryEntryDto, LibraryItemDto,
};
use flate2::read::GzDecoder;
use prost::bytes::Buf;
use prost::encoding::{decode_key, skip_field, WireType};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::io::Read;
use std::path::Path;

const MAX_DECOMPRESSED_BYTES: u64 = 256 * 1024 * 1024;

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TachibkChapter {
    pub url: String,
    pub name: String,
    pub read: bool,
    pub bookmark: bool,
    pub last_page_read: i64,
    pub last_modified_at: i64,
}

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TachibkHistory {
    pub url: String,
    pub last_read: i64,
    pub read_duration: i64,
}

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TachibkManga {
    pub source: i64,
    pub url: String,
    pub title: String,
    pub author: Option<String>,
    pub thumbnail_url: Option<String>,
    pub favorite: bool,
    pub chapters: Vec<TachibkChapter>,
    pub categories: Vec<i64>,
    pub history: Vec<TachibkHistory>,
    pub last_modified_at: i64,
}

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TachibkCategory {
    pub name: String,
    pub order: i64,
    pub id: i64,
    #[serde(default)]
    pub flags: i64,
}

impl TachibkCategory {
    pub fn media_type(&self) -> &'static str {
        match self.flags & 0x0F00_0000 {
            0x0200_0000 => "anime",
            0x0400_0000 => "novel",
            0x0800_0000 => "streaming",
            _ => "manga",
        }
    }
}

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TachibkSource {
    pub name: String,
    pub source_id: i64,
}

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TachibkExtensionStore {
    pub index_url: String,
    pub name: String,
    pub signing_key: String,
}

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TachibkBackup {
    pub entries: Vec<TachibkManga>,
    pub categories: Vec<TachibkCategory>,
    pub sources: Vec<TachibkSource>,
    pub extension_stores: Vec<TachibkExtensionStore>,
    pub entry_media_types: HashMap<(i64, String), i64>,
    pub preferences_count: usize,
    pub source_preferences_count: usize,
    pub private_extensions_count: usize,
    pub novel_plugins_count: usize,
    pub merge_groups_count: usize,
}

pub fn is_gzip_bytes(bytes: &[u8]) -> bool {
    bytes.len() >= 2 && bytes[0] == 0x1F && bytes[1] == 0x8B
}

pub fn is_tachibk_path_or_bytes(path: &str, bytes: &[u8]) -> bool {
    let low = path.trim().to_ascii_lowercase();
    low.ends_with(".tachibk") || low.ends_with(".proto.gz") || is_gzip_bytes(bytes)
}

fn read_varint(buf: &mut &[u8]) -> Result<u64, String> {
    prost::encoding::decode_varint(buf).map_err(|e| format!("Protobuf varint inválido: {e}"))
}

fn read_len_delimited<'a>(buf: &mut &'a [u8]) -> Result<&'a [u8], String> {
    let len = read_varint(buf)? as usize;
    if len > buf.remaining() {
        return Err("Protobuf length-delimited truncado.".into());
    }
    let slice = &buf[..len];
    buf.advance(len);
    Ok(slice)
}

fn read_utf8<'a>(buf: &mut &'a [u8]) -> Result<String, String> {
    let bytes = read_len_delimited(buf)?;
    Ok(String::from_utf8_lossy(bytes).into_owned())
}

fn decode_packed_or_single_i64(
    wire: WireType,
    buf: &mut &[u8],
    out: &mut Vec<i64>,
) -> Result<(), String> {
    match wire {
        WireType::Varint => out.push(read_varint(buf)? as i64),
        WireType::LengthDelimited => {
            let mut sub = read_len_delimited(buf)?;
            while sub.has_remaining() {
                out.push(read_varint(&mut sub)? as i64);
            }
        }
        other => skip_field(other, 0, buf, prost::encoding::DecodeContext::default())
            .map_err(|e| format!("Campo i64 inválido: {e}"))?,
    }
    Ok(())
}

fn decode_chapter(mut buf: &[u8]) -> Result<TachibkChapter, String> {
    let mut ch = TachibkChapter::default();
    let ctx = prost::encoding::DecodeContext::default();
    while buf.has_remaining() {
        let (tag, wire) = decode_key(&mut buf).map_err(|e| format!("Chapter key: {e}"))?;
        match (tag, wire) {
            (1, WireType::LengthDelimited) => ch.url = read_utf8(&mut buf)?,
            (2, WireType::LengthDelimited) => ch.name = read_utf8(&mut buf)?,
            (4, WireType::Varint) => ch.read = read_varint(&mut buf)? != 0,
            (5, WireType::Varint) => ch.bookmark = read_varint(&mut buf)? != 0,
            (6, WireType::Varint) => ch.last_page_read = read_varint(&mut buf)? as i64,
            (11, WireType::Varint) => ch.last_modified_at = read_varint(&mut buf)? as i64,
            _ => skip_field(wire, tag, &mut buf, ctx.clone())
                .map_err(|e| format!("Chapter skip {tag}: {e}"))?,
        }
    }
    Ok(ch)
}

fn decode_history(mut buf: &[u8]) -> Result<TachibkHistory, String> {
    let mut h = TachibkHistory::default();
    let ctx = prost::encoding::DecodeContext::default();
    while buf.has_remaining() {
        let (tag, wire) = decode_key(&mut buf).map_err(|e| format!("History key: {e}"))?;
        match (tag, wire) {
            (1, WireType::LengthDelimited) => h.url = read_utf8(&mut buf)?,
            (2, WireType::Varint) => h.last_read = read_varint(&mut buf)? as i64,
            (3, WireType::Varint) => h.read_duration = read_varint(&mut buf)? as i64,
            _ => skip_field(wire, tag, &mut buf, ctx.clone())
                .map_err(|e| format!("History skip {tag}: {e}"))?,
        }
    }
    Ok(h)
}

fn decode_manga(mut buf: &[u8]) -> Result<TachibkManga, String> {
    let mut m = TachibkManga {
        favorite: true, // Protobuf default in BackupManga.kt
        ..Default::default()
    };
    let ctx = prost::encoding::DecodeContext::default();
    while buf.has_remaining() {
        let (tag, wire) = decode_key(&mut buf).map_err(|e| format!("Manga key: {e}"))?;
        match (tag, wire) {
            (1, WireType::Varint) => m.source = read_varint(&mut buf)? as i64,
            (2, WireType::LengthDelimited) => m.url = read_utf8(&mut buf)?,
            (3, WireType::LengthDelimited) => m.title = read_utf8(&mut buf)?,
            (5, WireType::LengthDelimited) => {
                let s = read_utf8(&mut buf)?;
                if !s.is_empty() {
                    m.author = Some(s);
                }
            }
            (9, WireType::LengthDelimited) => {
                let s = read_utf8(&mut buf)?;
                if !s.is_empty() {
                    m.thumbnail_url = Some(s);
                }
            }
            (16, WireType::LengthDelimited) => {
                let sub = read_len_delimited(&mut buf)?;
                m.chapters.push(decode_chapter(sub)?);
            }
            (17, wire) => decode_packed_or_single_i64(wire, &mut buf, &mut m.categories)?,
            (100, WireType::Varint) => m.favorite = read_varint(&mut buf)? != 0,
            (104, WireType::LengthDelimited) => {
                let sub = read_len_delimited(&mut buf)?;
                m.history.push(decode_history(sub)?);
            }
            (106, WireType::Varint) => m.last_modified_at = read_varint(&mut buf)? as i64,
            _ => skip_field(wire, tag, &mut buf, ctx.clone())
                .map_err(|e| format!("Manga skip {tag}: {e}"))?,
        }
    }
    Ok(m)
}

fn decode_category(mut buf: &[u8]) -> Result<TachibkCategory, String> {
    let mut c = TachibkCategory::default();
    let ctx = prost::encoding::DecodeContext::default();
    while buf.has_remaining() {
        let (tag, wire) = decode_key(&mut buf).map_err(|e| format!("Category key: {e}"))?;
        match (tag, wire) {
            (1, WireType::LengthDelimited) => c.name = read_utf8(&mut buf)?,
            (2, WireType::Varint) => c.order = read_varint(&mut buf)? as i64,
            (3, WireType::Varint) => c.id = read_varint(&mut buf)? as i64,
            (100, WireType::Varint) => c.flags = read_varint(&mut buf)? as i64,
            _ => skip_field(wire, tag, &mut buf, ctx.clone())
                .map_err(|e| format!("Category skip {tag}: {e}"))?,
        }
    }
    Ok(c)
}

fn decode_source(mut buf: &[u8]) -> Result<TachibkSource, String> {
    let mut s = TachibkSource::default();
    let ctx = prost::encoding::DecodeContext::default();
    while buf.has_remaining() {
        let (tag, wire) = decode_key(&mut buf).map_err(|e| format!("Source key: {e}"))?;
        match (tag, wire) {
            (1, WireType::LengthDelimited) => s.name = read_utf8(&mut buf)?,
            (2, WireType::Varint) => s.source_id = read_varint(&mut buf)? as i64,
            _ => skip_field(wire, tag, &mut buf, ctx.clone())
                .map_err(|e| format!("Source skip {tag}: {e}"))?,
        }
    }
    Ok(s)
}

fn decode_ext_store(mut buf: &[u8]) -> Result<TachibkExtensionStore, String> {
    let mut e = TachibkExtensionStore::default();
    let ctx = prost::encoding::DecodeContext::default();
    while buf.has_remaining() {
        let (tag, wire) = decode_key(&mut buf).map_err(|e| format!("ExtStore key: {e}"))?;
        match (tag, wire) {
            (1, WireType::LengthDelimited) => e.index_url = read_utf8(&mut buf)?,
            (2, WireType::LengthDelimited) => e.name = read_utf8(&mut buf)?,
            (5, WireType::LengthDelimited) => e.signing_key = read_utf8(&mut buf)?,
            _ => skip_field(wire, tag, &mut buf, ctx.clone())
                .map_err(|e| format!("ExtStore skip {tag}: {e}"))?,
        }
    }
    Ok(e)
}

fn decode_entry_media_type(mut buf: &[u8]) -> Result<(i64, String, i64), String> {
    let (mut src, mut url, mut ct) = (0i64, String::new(), 0i64);
    let ctx = prost::encoding::DecodeContext::default();
    while buf.has_remaining() {
        let (tag, wire) = decode_key(&mut buf).map_err(|e| format!("MediaType key: {e}"))?;
        match (tag, wire) {
            (1, WireType::Varint) => src = read_varint(&mut buf)? as i64,
            (2, WireType::LengthDelimited) => url = read_utf8(&mut buf)?,
            (3, WireType::Varint) => ct = read_varint(&mut buf)? as i64,
            _ => skip_field(wire, tag, &mut buf, ctx.clone())
                .map_err(|e| format!("MediaType skip {tag}: {e}"))?,
        }
    }
    Ok((src, url, ct))
}

pub fn decode_tachibk_bytes(compressed_or_raw: &[u8]) -> Result<TachibkBackup, String> {
    let proto_bytes: Vec<u8> = if is_gzip_bytes(compressed_or_raw) {
        let dec = GzDecoder::new(compressed_or_raw);
        let mut out = Vec::new();
        dec.take(MAX_DECOMPRESSED_BYTES)
            .read_to_end(&mut out)
            .map_err(|e| format!("Falha ao descomprimir .tachibk gzip: {e}"))?;
        out
    } else {
        compressed_or_raw.to_vec()
    };

    let mut buf = proto_bytes.as_slice();
    let ctx = prost::encoding::DecodeContext::default();
    let mut b = TachibkBackup::default();
    while buf.has_remaining() {
        let (tag, wire) = decode_key(&mut buf).map_err(|e| format!("Backup key inválido: {e}"))?;
        match (tag, wire) {
            (1, WireType::LengthDelimited) => {
                let sub = read_len_delimited(&mut buf)?;
                b.entries.push(decode_manga(sub)?);
            }
            (2, WireType::LengthDelimited) => {
                let sub = read_len_delimited(&mut buf)?;
                b.categories.push(decode_category(sub)?);
            }
            (101, WireType::LengthDelimited) => {
                let sub = read_len_delimited(&mut buf)?;
                b.sources.push(decode_source(sub)?);
            }
            (104, WireType::LengthDelimited) => {
                let _ = read_len_delimited(&mut buf)?;
                b.preferences_count += 1;
            }
            (105, WireType::LengthDelimited) => {
                let _ = read_len_delimited(&mut buf)?;
                b.source_preferences_count += 1;
            }
            (106, WireType::LengthDelimited) => {
                let sub = read_len_delimited(&mut buf)?;
                b.extension_stores.push(decode_ext_store(sub)?);
            }
            (107, WireType::LengthDelimited) => {
                let _ = read_len_delimited(&mut buf)?;
                b.private_extensions_count += 1;
            }
            (108, WireType::LengthDelimited) => {
                let _ = read_len_delimited(&mut buf)?;
                b.novel_plugins_count += 1;
            }
            (109, WireType::LengthDelimited) => {
                let _ = read_len_delimited(&mut buf)?;
                b.merge_groups_count += 1;
            }
            (110, WireType::LengthDelimited) => {
                let sub = read_len_delimited(&mut buf)?;
                let (src, url, ct) = decode_entry_media_type(sub)?;
                b.entry_media_types.insert((src, url), ct);
            }
            _ => skip_field(wire, tag, &mut buf, ctx.clone())
                .map_err(|e| format!("Backup skip {tag}: {e}"))?,
        }
    }
    Ok(b)
}

fn resolve_content_type(b: &TachibkBackup, entry: &TachibkManga) -> &'static str {
    if let Some(&ct) = b.entry_media_types.get(&(entry.source, entry.url.clone())) {
        return match ct {
            1 => "novel",
            2 => "anime",
            3 => "streaming",
            _ => "manga",
        };
    }
    if entry.source < 0 {
        return "anime";
    }
    "manga"
}

fn format_millis_rfc3339(ms: i64) -> String {
    if ms <= 0 {
        return chrono::Utc::now().to_rfc3339();
    }
    chrono::DateTime::from_timestamp_millis(ms)
        .unwrap_or_else(chrono::Utc::now)
        .to_rfc3339()
}

pub fn preview_tachibk(db: &AppDb, bytes: &[u8]) -> Result<Value, String> {
    let b = decode_tachibk_bytes(bytes)?;
    let existing_lib: HashSet<String> = db
        .list_library_items(None)?
        .into_iter()
        .map(|i| i.stable_id)
        .collect();
    let existing_repos: HashSet<String> = db
        .list_repos(None)?
        .into_iter()
        .map(|r| r.url.trim().to_ascii_lowercase())
        .collect();
    let installed_source_ids: HashSet<String> = db
        .list_extensions()
        .unwrap_or_default()
        .into_iter()
        .flat_map(|e| e.sources.into_iter().map(|s| s.id.to_string()))
        .collect();

    let (mut manga_count, mut anime_count, mut novel_count, mut streaming_count) = (0usize, 0usize, 0usize, 0usize);
    let (mut lib_new, mut lib_existing) = (0usize, 0usize);
    let mut chapters_total = 0usize;
    let mut history_total = 0usize;

    for e in &b.entries {
        let ct = resolve_content_type(&b, e);
        match ct {
            "anime" => anime_count += 1,
            "novel" => novel_count += 1,
            "streaming" => streaming_count += 1,
            _ => manga_count += 1,
        }
        chapters_total += e.chapters.len();
        history_total += e.history.len();
        let stable_id = format!("{ct}:{}:{}", e.source, e.url);
        if existing_lib.contains(&stable_id) {
            lib_existing += 1;
        } else {
            lib_new += 1;
        }
    }

    let mut repos_new = 0usize;
    let mut repos_existing = 0usize;
    for st in &b.extension_stores {
        let low = st.index_url.trim().to_ascii_lowercase();
        if low.is_empty() {
            continue;
        }
        if existing_repos.contains(&low) {
            repos_existing += 1;
        } else {
            repos_new += 1;
        }
    }

    let mut missing_sources: Vec<String> = b
        .sources
        .iter()
        .filter(|s| !installed_source_ids.contains(&s.source_id.to_string()))
        .map(|s| {
            let clean = s.name.trim();
            if clean.is_empty() || clean == "-" || clean == "—" {
                format!("Fonte desconhecida ({})", s.source_id)
            } else {
                clean.to_string()
            }
        })
        .collect();
    missing_sources.sort();
    missing_sources.dedup();

    Ok(json!({
        "dryRun": true,
        "previewOk": true,
        "format": "tachibk",
        "entriesTotal": b.entries.len(),
        "mangaCount": manga_count,
        "animeCount": anime_count,
        "novelCount": novel_count,
        "streamingCount": streaming_count,
        "categoriesCount": b.categories.len(),
        "chaptersCount": chapters_total,
        "historyCount": history_total,
        "reposCount": b.extension_stores.len(),
        "privateExtensionsCount": b.private_extensions_count,
        "novelPluginsCount": b.novel_plugins_count,
        "mergeGroupsCount": b.merge_groups_count,
        "preferencesCount": b.preferences_count,
        "sourcePreferencesCount": b.source_preferences_count,
        "missingSources": missing_sources,
        "library": { "new": lib_new, "updated": 0, "unchanged": lib_existing },
        "history": { "new": history_total, "updated": 0, "unchanged": 0 },
        "chapterProgress": { "new": chapters_total, "updated": 0, "unchanged": 0 },
        "repos": { "new": repos_new, "updated": 0, "unchanged": repos_existing },
    }))
}

pub fn import_tachibk(db: &AppDb, bytes: &[u8], db_path: &Path) -> Result<Value, String> {
    let b = decode_tachibk_bytes(bytes)?;
    let bak_path = db_path.with_extension("db.pre_restore.bak");
    if db_path.is_file() {
        let _ = db.create_wal_safe_backup(db_path, &bak_path)?;
    }

    let mut cat_by_order_and_type: HashMap<(i64, &'static str), String> = HashMap::new();
    let mut cat_by_id_and_type: HashMap<(i64, &'static str), String> = HashMap::new();
    for c in &b.categories {
        let name = c.name.trim();
        if name.is_empty() {
            continue;
        }
        let mt = c.media_type();
        cat_by_order_and_type
            .entry((c.order, mt))
            .or_insert_with(|| name.to_string());
        if c.id > 0 {
            cat_by_id_and_type
                .entry((c.id, mt))
                .or_insert_with(|| name.to_string());
        }
    }
    let source_name_by_id: HashMap<i64, String> = b
        .sources
        .iter()
        .map(|s| (s.source_id, s.name.trim().to_string()))
        .collect();

    let mut restored_lib = 0usize;
    let mut restored_progress = 0usize;
    let mut restored_history = 0usize;
    let mut restored_repos = 0usize;

    for e in &b.entries {
        if e.url.trim().is_empty() || e.title.trim().is_empty() {
            continue;
        }
        let ct = resolve_content_type(&b, e);
        let category = e
            .categories
            .first()
            .and_then(|cat_ref| {
                cat_by_order_and_type
                    .get(&(*cat_ref, ct))
                    .or_else(|| cat_by_id_and_type.get(&(*cat_ref, ct)))
            })
            .cloned()
            .unwrap_or_else(|| "Default".into());
        let chapters_read = e.chapters.iter().filter(|c| c.read).count() as i64;
        let chapters_total = e.chapters.len() as i64;
        let stable_id = format!("{ct}:{}:{}", e.source, e.url);
        let item = LibraryItemDto {
            stable_id,
            content_type: ct.to_string(),
            source_id: e.source,
            url: e.url.clone(),
            title: e.title.clone(),
            author: e.author.clone(),
            cover_url: e.thumbnail_url.clone(),
            original_cover_url: e.thumbnail_url.clone(),
            category,
            favorite: e.favorite,
            chapters_read,
            chapters_total,
            updated_at: format_millis_rfc3339(e.last_modified_at),
        };
        if db.upsert_library_item(&item).is_ok() {
            restored_lib += 1;
        }
        let src_pkg = e.source.to_string();
        let _src_name = source_name_by_id
            .get(&e.source)
            .cloned()
            .filter(|s| !s.is_empty() && s != "-")
            .unwrap_or_else(|| format!("Fonte {}", e.source));

        let mut ch_name_by_url: HashMap<&str, &str> = HashMap::new();
        for ch in &e.chapters {
            ch_name_by_url.insert(ch.url.as_str(), ch.name.as_str());
            if !ch.read && ch.last_page_read <= 0 {
                continue;
            }
            let p = ChapterProgressDto {
                content_type: ct.to_string(),
                source_pkg: src_pkg.clone(),
                manga_url: e.url.clone(),
                chapter_url: ch.url.clone(),
                chapter_name: ch.name.clone(),
                page_index: ch.last_page_read.max(0),
                position_sec: 0.0,
                duration_sec: 0.0,
                completed: ch.read,
                read_at: format_millis_rfc3339(ch.last_modified_at),
            };
            if db.upsert_chapter_progress(&p).is_ok() {
                restored_progress += 1;
            }
        }
        for h in &e.history {
            if h.url.trim().is_empty() {
                continue;
            }
            let ch_name = ch_name_by_url
                .get(h.url.as_str())
                .copied()
                .unwrap_or("Capítulo");
            let entry = HistoryEntryDto {
                content_type: ct.to_string(),
                manga_title: e.title.clone(),
                manga_url: e.url.clone(),
                chapter_name: ch_name.to_string(),
                chapter_url: h.url.clone(),
                source_pkg: src_pkg.clone(),
                source_id: src_pkg.clone(),
                cover_url: e.thumbnail_url.clone(),
                page_index: 0,
                position_sec: 0.0,
                duration_sec: (h.read_duration.max(0) as f64) / 1000.0,
                read_at: format_millis_rfc3339(h.last_read),
            };
            if db.record_history(&entry).is_ok() {
                restored_history += 1;
            }
        }
    }

    for st in &b.extension_stores {
        if let Some(clean_url) = nox_core_domain::sanitize_repo_url(&st.index_url) {
            let mt = if clean_url.to_ascii_lowercase().contains("anime") {
                "anime"
            } else if clean_url.to_ascii_lowercase().contains("novel")
                || clean_url.to_ascii_lowercase().contains("lnreader")
            {
                "novel"
            } else {
                "manga"
            };
            if db
                .upsert_repo_full(&clean_url, &st.name, "mihon", &st.signing_key, mt, 0)
                .is_ok()
            {
                restored_repos += 1;
            }
        }
    }

    Ok(json!({
        "kind": "tachibk_restored",
        "format": "tachibk",
        "restoredLibrary": restored_lib,
        "restoredProgress": restored_progress,
        "restoredHistory": restored_history,
        "restoredRepos": restored_repos,
        "categoriesCount": b.categories.len(),
        "message": format!(
            "Backup .tachibk importado: {restored_lib} obras, {restored_progress} progressos, {restored_history} históricos, {restored_repos} repositórios."
        ),
    }))
}

#[cfg(test)]
mod tests {
    use super::*;
    use flate2::write::GzEncoder;
    use flate2::Compression;
    use prost::encoding::{encode_key, encode_varint, WireType};
    use std::io::Write;

    fn pb_str(out: &mut Vec<u8>, tag: u32, s: &str) {
        encode_key(tag, WireType::LengthDelimited, out);
        encode_varint(s.len() as u64, out);
        out.extend_from_slice(s.as_bytes());
    }
    fn pb_varint(out: &mut Vec<u8>, tag: u32, v: u64) {
        encode_key(tag, WireType::Varint, out);
        encode_varint(v, out);
    }
    fn pb_msg(out: &mut Vec<u8>, tag: u32, body: &[u8]) {
        encode_key(tag, WireType::LengthDelimited, out);
        encode_varint(body.len() as u64, out);
        out.extend_from_slice(body);
    }

    fn make_sample_tachibk_gz() -> Vec<u8> {
        let mut ch = Vec::new();
        pb_str(&mut ch, 1, "/cap-1");
        pb_str(&mut ch, 2, "Capítulo 1");
        pb_varint(&mut ch, 4, 1);
        pb_varint(&mut ch, 6, 18);

        let mut hist = Vec::new();
        pb_str(&mut hist, 1, "/cap-1");
        pb_varint(&mut hist, 2, 1735500000000);
        pb_varint(&mut hist, 3, 120000);

        let mut manga = Vec::new();
        pb_varint(&mut manga, 1, 123456);
        pb_str(&mut manga, 2, "/obra/bleach");
        pb_str(&mut manga, 3, "Bleach");
        pb_str(&mut manga, 5, "Tite Kubo");
        pb_msg(&mut manga, 16, &ch);
        pb_varint(&mut manga, 17, 7);
        pb_varint(&mut manga, 100, 1);
        pb_msg(&mut manga, 104, &hist);

        let mut cat = Vec::new();
        pb_str(&mut cat, 1, "Favoritos");
        pb_varint(&mut cat, 3, 7);

        let mut src_ok = Vec::new();
        pb_str(&mut src_ok, 1, "MangaDex");
        pb_varint(&mut src_ok, 2, 123456);

        let mut src_dash = Vec::new();
        pb_str(&mut src_dash, 1, "-");
        pb_varint(&mut src_dash, 2, 999999);

        let mut repo = Vec::new();
        pb_str(&mut repo, 1, "https://example.com/index.min.json");
        pb_str(&mut repo, 2, "Repo Teste");

        let mut mt = Vec::new();
        pb_varint(&mut mt, 1, 123456);
        pb_str(&mut mt, 2, "/obra/bleach");
        pb_varint(&mut mt, 3, 0);

        let mut root = Vec::new();
        pb_msg(&mut root, 1, &manga);
        pb_msg(&mut root, 2, &cat);
        pb_msg(&mut root, 101, &src_ok);
        pb_msg(&mut root, 101, &src_dash);
        pb_msg(&mut root, 106, &repo);
        pb_msg(&mut root, 110, &mt);

        let mut enc = GzEncoder::new(Vec::new(), Compression::default());
        enc.write_all(&root).unwrap();
        enc.finish().unwrap()
    }

    #[test]
    fn tachibk_preview_and_import_decode_gzip_protobuf_and_sanitize_missing_sources() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db_path = tmp.path().join("nox.db");
        let db = AppDb::open(&db_path).unwrap();
        let gz = make_sample_tachibk_gz();

        let prev = preview_tachibk(&db, &gz).unwrap();
        assert_eq!(prev["previewOk"], true);
        assert_eq!(prev["format"], "tachibk");
        assert_eq!(prev["entriesTotal"], 1);
        assert_eq!(prev["mangaCount"], 1);
        assert_eq!(prev["categoriesCount"], 1);
        assert_eq!(prev["chaptersCount"], 1);
        assert_eq!(prev["historyCount"], 1);
        assert_eq!(prev["reposCount"], 1);
        let missing: Vec<String> = serde_json::from_value(prev["missingSources"].clone()).unwrap();
        assert!(missing.contains(&"MangaDex".to_string()));
        assert!(missing.contains(&"Fonte desconhecida (999999)".to_string()));
        assert!(!missing.iter().any(|s| s == "-"));

        let res = import_tachibk(&db, &gz, &db_path).unwrap();
        assert_eq!(res["kind"], "tachibk_restored");
        assert_eq!(res["restoredLibrary"], 1);
        assert_eq!(res["restoredProgress"], 1);
        assert_eq!(res["restoredHistory"], 1);
        assert_eq!(res["restoredRepos"], 1);
        assert_eq!(db.list_library_items(None).unwrap().len(), 1);
    }

    #[test]
    fn tachibk_real_file_preview_smoke_if_present() {
        let Ok(path_str) = std::env::var("NOX_TEST_TACHIBK_PATH") else {
            return;
        };
        let orig = Path::new(&path_str);
        if !orig.is_file() {
            return;
        }
        let tmp = tempfile::TempDir::new().unwrap();
        let db = AppDb::open(&tmp.path().join("nox.db")).unwrap();
        let bytes = std::fs::read(orig).unwrap();
        let prev = preview_tachibk(&db, &bytes).unwrap();
        assert_eq!(prev["previewOk"], true);
        assert!(prev["entriesTotal"].as_u64().unwrap() > 0);
        let missing: Vec<String> = serde_json::from_value(prev["missingSources"].clone()).unwrap();
        assert!(!missing.iter().any(|s| s.trim().is_empty() || s.trim() == "-"));
    }

    #[test]
    fn tachibk_import_resolves_homonymous_categories_strictly_by_media_type() {
        let tmp = tempfile::TempDir::new().unwrap();
        let db_path = tmp.path().join("nox.db");
        let db = AppDb::open(&db_path).unwrap();

        let make_cat = |name: &str, order: u64, id: u64, flags: u64| {
            let mut c = Vec::new();
            pb_str(&mut c, 1, name);
            pb_varint(&mut c, 2, order);
            pb_varint(&mut c, 3, id);
            if flags != 0 {
                pb_varint(&mut c, 100, flags);
            }
            c
        };
        let make_entry = |source: u64, url: &str, title: &str, cat_ref: u64| {
            let mut m = Vec::new();
            pb_varint(&mut m, 1, source);
            pb_str(&mut m, 2, url);
            pb_str(&mut m, 3, title);
            pb_varint(&mut m, 17, cat_ref);
            pb_varint(&mut m, 100, 1);
            m
        };
        let make_mt = |source: u64, url: &str, ct: u64| {
            let mut mt = Vec::new();
            pb_varint(&mut mt, 1, source);
            pb_str(&mut mt, 2, url);
            pb_varint(&mut mt, 3, ct);
            mt
        };

        let mut root = Vec::new();
        // Homonymous "Concluídos" across Anime (order 1, id 20) and Novel (order 1, id 30),
        // plus a Manga "Concluídos" at order 2, id 10, and a legacy Manga category (flags=0) at order 4, id 40.
        // Also an Anime-only category at order 5, id 50 and a legacy-id-only Anime category (order 0, id 77).
        pb_msg(&mut root, 2, &make_cat("Concluídos", 1, 20, 0x0200_0000));
        pb_msg(&mut root, 2, &make_cat("Concluídos", 1, 30, 0x0400_0000));
        pb_msg(&mut root, 2, &make_cat("Concluídos", 2, 10, 0x0100_0000));
        pb_msg(&mut root, 2, &make_cat("Legado", 4, 40, 0));
        pb_msg(&mut root, 2, &make_cat("Só Anime", 5, 50, 0x0200_0000));
        pb_msg(&mut root, 2, &make_cat("Só Anime Legacy ID", 0, 77, 0x0200_0000));

        // Manga pointing to order 1 must NOT bind to Anime/Novel "Concluídos"
        pb_msg(&mut root, 1, &make_entry(101, "/m/no-cross", "No Cross Manga", 1));
        pb_msg(&mut root, 110, &make_mt(101, "/m/no-cross", 0));

        // Manga pointing to order 2 resolves its own Manga "Concluídos"
        pb_msg(&mut root, 1, &make_entry(102, "/m/done", "Done Manga", 2));
        pb_msg(&mut root, 110, &make_mt(102, "/m/done", 0));

        // Anime and Novel pointing to order 1 resolve their own homonymous "Concluídos"
        pb_msg(&mut root, 1, &make_entry(201, "/a/done", "Done Anime", 1));
        pb_msg(&mut root, 110, &make_mt(201, "/a/done", 2));
        pb_msg(&mut root, 1, &make_entry(301, "/n/done", "Done Novel", 1));
        pb_msg(&mut root, 110, &make_mt(301, "/n/done", 1));

        // Legacy Manga category (flags=0) resolves for Manga, never for Anime
        pb_msg(&mut root, 1, &make_entry(103, "/m/legacy", "Legacy Manga", 4));
        pb_msg(&mut root, 110, &make_mt(103, "/m/legacy", 0));
        pb_msg(&mut root, 1, &make_entry(202, "/a/legacy-miss", "Anime Legacy Miss", 4));
        pb_msg(&mut root, 110, &make_mt(202, "/a/legacy-miss", 2));

        // Manga pointing to Anime-only order 5 or id 77 must NOT bind across content_type
        pb_msg(&mut root, 1, &make_entry(104, "/m/anime-only-order", "Manga Miss Order", 5));
        pb_msg(&mut root, 110, &make_mt(104, "/m/anime-only-order", 0));
        pb_msg(&mut root, 1, &make_entry(105, "/m/anime-only-id", "Manga Miss ID", 77));
        pb_msg(&mut root, 110, &make_mt(105, "/m/anime-only-id", 0));
        // Anime pointing to legacy id 77 resolves its own Anime category
        pb_msg(&mut root, 1, &make_entry(203, "/a/legacy-id", "Anime Hit ID", 77));
        pb_msg(&mut root, 110, &make_mt(203, "/a/legacy-id", 2));

        let mut enc = GzEncoder::new(Vec::new(), Compression::default());
        enc.write_all(&root).unwrap();
        let gz = enc.finish().unwrap();

        let decoded = decode_tachibk_bytes(&gz).unwrap();
        assert_eq!(decoded.categories.len(), 6);
        assert_eq!(decoded.categories[0].flags, 0x0200_0000);
        assert_eq!(decoded.categories[0].media_type(), "anime");
        assert_eq!(decoded.categories[1].media_type(), "novel");
        assert_eq!(decoded.categories[2].media_type(), "manga");
        assert_eq!(decoded.categories[3].flags, 0);
        assert_eq!(decoded.categories[3].media_type(), "manga");

        let res = import_tachibk(&db, &gz, &db_path).unwrap();
        assert_eq!(res["restoredLibrary"], 9);

        let by_url: HashMap<String, String> = db
            .list_library_items(None)
            .unwrap()
            .into_iter()
            .map(|item| (item.url, item.category))
            .collect();
        assert_eq!(by_url["/m/no-cross"], "Default");
        assert_eq!(by_url["/m/done"], "Concluídos");
        assert_eq!(by_url["/a/done"], "Concluídos");
        assert_eq!(by_url["/n/done"], "Concluídos");
        assert_eq!(by_url["/m/legacy"], "Legado");
        assert_eq!(by_url["/a/legacy-miss"], "Default");
        assert_eq!(by_url["/m/anime-only-order"], "Default");
        assert_eq!(by_url["/m/anime-only-id"], "Default");
        assert_eq!(by_url["/a/legacy-id"], "Só Anime Legacy ID");
    }
}
