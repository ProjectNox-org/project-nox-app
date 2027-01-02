//! Dedicated loopback HTTP/1.1 binary server for MangaReader pages & ultra-tall strip slices.
//! Eliminates base64 JSON IPC for offline chapters, avoids synchronous WebKitGTK custom URI
//! scheme stalls on the main thread, avoids disk-cache floods on chapter open via an in-memory
//! `OfflineSourceRegistry` + bounded RAM LRU, and slices >8192px webtoon strips asynchronously
//! with zero-copy RGB8 encoding.

use crate::cache::{CachedBlob, GlobalCacheManager};
use rand::RngCore;
use serde::Serialize;
use std::collections::{BTreeMap, HashMap, VecDeque};
use std::io::{Cursor, Read};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::SystemTime;
use tokio::io::{AsyncBufReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};

pub const DEFAULT_SLICE_THRESHOLD_PX: u32 = 8192;
pub const DEFAULT_SLICE_CHUNK_PX: u32 = 4096;
const RAM_LRU_MAX_BYTES: usize = 96 * 1024 * 1024;
const HEADER_PROBE_INITIAL_BYTES: usize = 64 * 1024;
const HEADER_PROBE_MAX_BYTES: usize = 2 * 1024 * 1024;
const MAX_OFFLINE_REGISTRY_ENTRIES: usize = 2048;
const MAX_OPEN_CBZ_HANDLES: usize = 4;
const MAX_CROP_CACHE_ENTRIES: usize = 256;

type SliceLocks = Arc<Mutex<HashMap<String, Arc<Mutex<()>>>>>;
type CbzCacheKey = (PathBuf, Option<SystemTime>);

struct CachedZipHandle {
    key: CbzCacheKey,
    archive: zip::ZipArchive<std::fs::File>,
}

#[derive(Default)]
struct CbzHandlePool {
    entries: VecDeque<CachedZipHandle>,
}

impl CbzHandlePool {
    fn read_entry(&mut self, path: &PathBuf, entry_name: &str) -> Option<Vec<u8>> {
        let mtime = std::fs::metadata(path).ok().and_then(|m| m.modified().ok());
        let key = (path.clone(), mtime);
        if let Some(pos) = self.entries.iter().position(|e| e.key == key) {
            if let Some(mut handle) = self.entries.remove(pos) {
                let res = match handle.archive.by_name(entry_name) {
                    Ok(mut entry) => {
                        let mut bytes = Vec::with_capacity(entry.size().min(48 * 1024 * 1024) as usize);
                        if entry.read_to_end(&mut bytes).is_ok() {
                            Some(bytes)
                        } else {
                            None
                        }
                    }
                    Err(_) => None,
                };
                self.entries.push_back(handle);
                return res;
            }
        }
        let f = std::fs::File::open(path).ok()?;
        let mut archive = zip::ZipArchive::new(f).ok()?;
        let mut entry = archive.by_name(entry_name).ok()?;
        let mut bytes = Vec::with_capacity(entry.size().min(48 * 1024 * 1024) as usize);
        entry.read_to_end(&mut bytes).ok()?;
        drop(entry);
        while self.entries.len() >= MAX_OPEN_CBZ_HANDLES {
            self.entries.pop_front();
        }
        self.entries.push_back(CachedZipHandle { key, archive });
        Some(bytes)
    }

    fn clear(&mut self) {
        self.entries.clear();
    }
}

#[derive(Debug, Clone)]
pub enum OfflinePageSource {
    CbzEntry {
        path: PathBuf,
        entry_name: String,
        mime: String,
    },
    File {
        path: PathBuf,
        mime: String,
    },
}

#[derive(Default)]
struct RamBlobCache {
    map: HashMap<String, (CachedBlob, u64)>,
    order: BTreeMap<u64, String>,
    seq: u64,
    total_bytes: usize,
    max_bytes: usize,
}

impl RamBlobCache {
    fn new(max_bytes: usize) -> Self {
        Self {
            map: HashMap::new(),
            order: BTreeMap::new(),
            seq: 0,
            total_bytes: 0,
            max_bytes,
        }
    }

    fn next_seq(&mut self) -> u64 {
        self.seq = self.seq.wrapping_add(1);
        self.seq
    }

    fn get(&mut self, key: &str) -> Option<CachedBlob> {
        let old_seq = self.map.get(key)?.1;
        let new_seq = self.next_seq();
        self.order.remove(&old_seq);
        self.order.insert(new_seq, key.to_string());
        let entry = self.map.get_mut(key)?;
        entry.1 = new_seq;
        Some(entry.0.clone())
    }

    fn put(&mut self, key: String, blob: CachedBlob) {
        let add = blob.bytes.len();
        if add > self.max_bytes / 2 {
            return;
        }
        if let Some((prev, prev_seq)) = self.map.remove(&key) {
            self.total_bytes = self.total_bytes.saturating_sub(prev.bytes.len());
            self.order.remove(&prev_seq);
        }
        while self.total_bytes + add > self.max_bytes {
            let Some((_, oldest)) = self.order.pop_first() else {
                break;
            };
            if let Some((ev, _)) = self.map.remove(&oldest) {
                self.total_bytes = self.total_bytes.saturating_sub(ev.bytes.len());
            }
        }
        let seq = self.next_seq();
        self.total_bytes += add;
        self.order.insert(seq, key.clone());
        self.map.insert(key, (blob, seq));
    }
}

#[derive(Default)]
struct OfflineRegistry {
    sources: HashMap<String, OfflinePageSource>,
    dim_meta: HashMap<String, (u32, u32, Vec<u32>)>,
    order: VecDeque<String>,
}

impl OfflineRegistry {
    fn insert(&mut self, key: String, src: OfflinePageSource, dims: Option<(u32, u32, Vec<u32>)>) {
        if !self.sources.contains_key(&key) {
            while self.order.len() >= MAX_OFFLINE_REGISTRY_ENTRIES {
                if let Some(oldest) = self.order.pop_front() {
                    self.sources.remove(&oldest);
                    self.dim_meta.remove(&oldest);
                }
            }
            self.order.push_back(key.clone());
        }
        self.sources.insert(key.clone(), src);
        if let Some(d) = dims {
            self.dim_meta.insert(key, d);
        }
    }
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReaderSliceDto {
    pub url: String,
    pub width: u32,
    pub height: u32,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ReaderPageRefDto {
    pub index: usize,
    pub name: String,
    pub url: String,
    pub width: Option<u32>,
    pub height: Option<u32>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub slices: Option<Vec<ReaderSliceDto>>,
}

#[derive(Clone)]
pub struct ReaderHttpServer {
    port: u16,
    token: String,
    cache: Arc<GlobalCacheManager>,
    ram: Arc<Mutex<RamBlobCache>>,
    offline: Arc<Mutex<OfflineRegistry>>,
    cbz_pool: Arc<Mutex<CbzHandlePool>>,
    crop_cache: Arc<Mutex<HashMap<String, PageCropMarginsDto>>>,
    slice_locks: SliceLocks,
    pre_slice_sem: Arc<tokio::sync::Semaphore>,
    started: Arc<OnceLock<()>>,
}

impl ReaderHttpServer {
    /// Reserves `127.0.0.1:0` immediately so `base_url()` is valid before any WebView loads.
    /// Call `spawn_accept_loop()` once inside the Tokio / Tauri async runtime.
    pub fn bind_sync(cache: Arc<GlobalCacheManager>) -> Result<(Self, std::net::TcpListener), String> {
        let listener = std::net::TcpListener::bind("127.0.0.1:0")
            .map_err(|e| format!("Falha ao reservar servidor HTTP do leitor: {e}"))?;
        listener
            .set_nonblocking(true)
            .map_err(|e| format!("Falha ao configurar socket não-bloqueante: {e}"))?;
        let port = listener
            .local_addr()
            .map_err(|e| format!("Falha ao obter porta local do leitor: {e}"))?
            .port();
        let mut raw = [0u8; 16];
        rand::rngs::OsRng.fill_bytes(&mut raw);
        let token = hex::encode(raw);
        let srv = Self {
            port,
            token,
            cache,
            ram: Arc::new(Mutex::new(RamBlobCache::new(RAM_LRU_MAX_BYTES))),
            offline: Arc::new(Mutex::new(OfflineRegistry::default())),
            cbz_pool: Arc::new(Mutex::new(CbzHandlePool::default())),
            crop_cache: Arc::new(Mutex::new(HashMap::new())),
            slice_locks: Arc::new(Mutex::new(HashMap::new())),
            pre_slice_sem: Arc::new(tokio::sync::Semaphore::new(2)),
            started: Arc::new(OnceLock::new()),
        };
        Ok((srv, listener))
    }

    pub fn spawn_accept_loop(&self, std_listener: std::net::TcpListener) {
        if self.started.set(()).is_err() {
            return;
        }
        let srv = self.clone();
        tauri::async_runtime::spawn(async move {
            let listener = match TcpListener::from_std(std_listener) {
                Ok(l) => l,
                Err(e) => {
                    eprintln!("[NOX] Reader HTTP server disabled: {e}");
                    return;
                }
            };
            run_accept_loop(listener, srv).await;
        });
    }

    pub fn base_url(&self) -> String {
        format!("http://127.0.0.1:{}/r/{}", self.port, self.token)
    }

    pub fn page_url(&self, key: &str) -> String {
        format!("{}/page/{key}", self.base_url())
    }

    pub fn slice_url(&self, key: &str, slice_idx: usize) -> String {
        format!("{}/slice/{key}/{slice_idx}", self.base_url())
    }

    /// Clears RAM LRU blobs and open CBZ handles when a reader session closes to free memory promptly.
    pub fn trim_ram_cache(&self) {
        if let Ok(mut ram) = self.ram.lock() {
            ram.map.clear();
            ram.order.clear();
            ram.total_bytes = 0;
        }
        if let Ok(mut pool) = self.cbz_pool.lock() {
            pool.clear();
        }
        if let Ok(mut locks) = self.slice_locks.lock() {
            locks.retain(|_, v| Arc::strong_count(v) > 1);
        }
    }

    pub fn get_cached_offline_ref(
        &self,
        index: usize,
        name: &str,
        key: &str,
    ) -> Option<ReaderPageRefDto> {
        let reg = self.offline.lock().ok()?;
        if !reg.sources.contains_key(key) {
            return None;
        }
        let (w, h, heights) = reg.dim_meta.get(key)?;
        Some(make_page_ref_dto(self, index, name.to_string(), key, *w, *h, heights))
    }

    /// Registers an offline CBZ entry or file directly in memory with header-only dimension
    /// probing — ZERO full-file read and ZERO disk-cache write during chapter open.
    pub fn register_offline_page<R: Read>(
        &self,
        index: usize,
        name: String,
        key: &str,
        source: OfflinePageSource,
        max_slice_height: Option<u32>,
        probe_reader: impl FnOnce() -> Option<R>,
    ) -> ReaderPageRefDto {
        if let Some(cached) = self.get_cached_offline_ref(index, &name, key) {
            return cached;
        }
        let threshold = max_slice_height
            .unwrap_or(DEFAULT_SLICE_THRESHOLD_PX)
            .max(DEFAULT_SLICE_CHUNK_PX);
        let dims = probe_reader().and_then(probe_dimensions_streaming);
        let meta = dims.map(|(w, h)| {
            if h <= threshold || w == 0 {
                (w, h, Vec::new())
            } else {
                let chunk_h = DEFAULT_SLICE_CHUNK_PX.min(threshold);
                (w, h, compute_slice_heights(h, chunk_h))
            }
        });
        {
            let mut reg = self.offline.lock().unwrap_or_else(|e| e.into_inner());
            reg.insert(key.to_string(), source, meta.clone());
        }
        if let Some((w, h, heights)) = meta {
            make_page_ref_dto(self, index, name, key, w, h, &heights)
        } else {
            ReaderPageRefDto {
                index,
                name,
                url: self.page_url(key),
                width: None,
                height: None,
                slices: None,
            }
        }
    }

    /// Probes cached image dimensions from headers only and plans GPU-safe slice URLs
    /// for ultra-tall webtoon strips (>8192px). Used for online pages stored in GlobalCacheManager.
    pub fn build_page_ref(
        &self,
        index: usize,
        name: String,
        key: &str,
        max_slice_height: Option<u32>,
    ) -> ReaderPageRefDto {
        let threshold = max_slice_height
            .unwrap_or(DEFAULT_SLICE_THRESHOLD_PX)
            .max(DEFAULT_SLICE_CHUNK_PX);
        if let Ok(reg) = self.offline.lock() {
            if let Some((w, h, heights)) = reg.dim_meta.get(key) {
                return make_page_ref_dto(self, index, name, key, *w, *h, heights);
            }
        }
        let meta_key = GlobalCacheManager::hash_key("page_dim", key);
        if let Some(meta_blob) = self.cache.get_sync("pages", &meta_key) {
            if let Ok(text) = std::str::from_utf8(&meta_blob.bytes) {
                if let Some(r) = parse_dim_meta(self, index, &name, key, text.trim()) {
                    return r;
                }
            }
        }
        let Some(blob) = self.cache.get_sync("pages", key) else {
            return ReaderPageRefDto {
                index,
                name,
                url: self.page_url(key),
                width: None,
                height: None,
                slices: None,
            };
        };
        let dims = image::ImageReader::new(Cursor::new(&blob.bytes))
            .with_guessed_format()
            .ok()
            .and_then(|r| r.into_dimensions().ok());
        let Some((w, h)) = dims else {
            return ReaderPageRefDto {
                index,
                name,
                url: self.page_url(key),
                width: None,
                height: None,
                slices: None,
            };
        };

        let heights = if h <= threshold || w == 0 {
            Vec::new()
        } else {
            compute_slice_heights(h, DEFAULT_SLICE_CHUNK_PX.min(threshold))
        };
        let meta = if heights.is_empty() {
            format!("{w},{h},0,0")
        } else {
            format!(
                "{w},{h},{},{}",
                heights.len(),
                heights.iter().map(|sh| sh.to_string()).collect::<Vec<_>>().join(":")
            )
        };
        let _ = self.cache.put_sync("pages", &meta_key, "text/plain", meta.as_bytes());
        make_page_ref_dto(self, index, name, key, w, h, &heights)
    }

    fn load_page_blob(&self, key: &str) -> Option<CachedBlob> {
        if let Ok(mut ram) = self.ram.lock() {
            if let Some(hit) = ram.get(key) {
                return Some(hit);
            }
        }
        let offline_src = self.offline.lock().ok().and_then(|r| r.sources.get(key).cloned());
        if let Some(src) = offline_src {
            let blob = self.read_offline_source_pooled(&src)?;
            if let Ok(mut ram) = self.ram.lock() {
                ram.put(key.to_string(), blob.clone());
            }
            return Some(blob);
        }
        let disk = self.cache.get_sync("pages", key)?;
        if let Ok(mut ram) = self.ram.lock() {
            ram.put(key.to_string(), disk.clone());
        }
        Some(disk)
    }

    fn slice_cache_key(parent_key: &str, idx: usize) -> String {
        GlobalCacheManager::hash_key("page_slice", &format!("{parent_key}:{idx}"))
    }

    fn get_cached_slice(&self, parent_key: &str, idx: usize) -> Option<CachedBlob> {
        let skey = Self::slice_cache_key(parent_key, idx);
        if let Ok(mut ram) = self.ram.lock() {
            if let Some(hit) = ram.get(&skey) {
                return Some(hit);
            }
        }
        if let Some(disk) = self.cache.get_sync("pages", &skey) {
            if let Ok(mut ram) = self.ram.lock() {
                ram.put(skey, disk.clone());
            }
            return Some(disk);
        }
        None
    }

    fn read_offline_source_pooled(&self, src: &OfflinePageSource) -> Option<CachedBlob> {
        match src {
            OfflinePageSource::File { path, mime } => {
                let bytes = std::fs::read(path).ok()?;
                Some(CachedBlob {
                    mime: mime.clone(),
                    bytes,
                })
            }
            OfflinePageSource::CbzEntry {
                path,
                entry_name,
                mime,
            } => {
                let bytes = if let Ok(mut pool) = self.cbz_pool.lock() {
                    pool.read_entry(path, entry_name)?
                } else {
                    return read_offline_source(src);
                };
                Some(CachedBlob {
                    mime: mime.clone(),
                    bytes,
                })
            }
        }
    }

    fn ensure_target_slice_and_warm_siblings(
        &self,
        parent_key: &str,
        target_idx: usize,
        chunk_h: u32,
    ) -> Option<(CachedBlob, usize, Option<Arc<image::DynamicImage>>)> {
        if let Some(hit) = self.get_cached_slice(parent_key, target_idx) {
            return Some((hit, 0, None));
        }

        let key_lock = {
            let mut map = self.slice_locks.lock().unwrap_or_else(|e| e.into_inner());
            if map.len() > 256 {
                map.retain(|_, v| Arc::strong_count(v) > 1);
            }
            map.entry(format!("{parent_key}:{target_idx}"))
                .or_insert_with(|| Arc::new(Mutex::new(())))
                .clone()
        };
        let _guard = key_lock.lock().unwrap_or_else(|e| e.into_inner());

        if let Some(hit) = self.get_cached_slice(parent_key, target_idx) {
            return Some((hit, 0, None));
        }

        let parent_blob = self.load_page_blob(parent_key)?;
        let decoded = Arc::new(image::load_from_memory(&parent_blob.bytes).ok()?);
        let w = decoded.width();
        let h = decoded.height();
        if w == 0 || h == 0 {
            return None;
        }
        let heights = compute_slice_heights(h, chunk_h);
        let total_slices = heights.len();
        if target_idx >= total_slices {
            return None;
        }

        // Encode the requested slice FIRST and hand the shared Arc<DynamicImage> to the
        // background warmer so ultra-tall strips are decoded only ONCE.
        let target_blob = encode_slice_zero_copy(&decoded, &heights, target_idx)?;
        let target_skey = Self::slice_cache_key(parent_key, target_idx);
        if let Ok(mut ram) = self.ram.lock() {
            ram.put(target_skey, target_blob.clone());
        }

        let shared = if total_slices > 1 { Some(decoded) } else { None };
        Some((target_blob, total_slices, shared))
    }

    fn warm_all_slices_bg(
        &self,
        parent_key: String,
        chunk_h: u32,
        pre_decoded: Option<Arc<image::DynamicImage>>,
    ) {
        let srv = self.clone();
        let sem = self.pre_slice_sem.clone();
        tokio::spawn(async move {
            let Ok(_permit) = sem.try_acquire() else {
                return;
            };
            let _ = tokio::task::spawn_blocking(move || {
                let decoded = match pre_decoded {
                    Some(d) => d,
                    None => {
                        let Some(parent_blob) = srv.load_page_blob(&parent_key) else {
                            return;
                        };
                        match image::load_from_memory(&parent_blob.bytes) {
                            Ok(img) => Arc::new(img),
                            Err(_) => return,
                        }
                    }
                };
                let heights = compute_slice_heights(decoded.height(), chunk_h);
                for idx in 0..heights.len() {
                    if srv.get_cached_slice(&parent_key, idx).is_some() {
                        continue;
                    }
                    let slice_lock = {
                        let mut map = srv.slice_locks.lock().unwrap_or_else(|e| e.into_inner());
                        if map.len() > 256 {
                            map.retain(|_, v| Arc::strong_count(v) > 1);
                        }
                        map.entry(format!("{parent_key}:{idx}"))
                            .or_insert_with(|| Arc::new(Mutex::new(())))
                            .clone()
                    };
                    let Ok(_guard) = slice_lock.try_lock() else {
                        continue;
                    };
                    if srv.get_cached_slice(&parent_key, idx).is_some() {
                        continue;
                    }
                    if let Some(blob) = encode_slice_zero_copy(&decoded, &heights, idx) {
                        let skey = Self::slice_cache_key(&parent_key, idx);
                        if let Ok(mut ram) = srv.ram.lock() {
                            ram.put(skey, blob);
                        }
                    }
                }
            })
            .await;
        });
    }
}

fn read_offline_source(src: &OfflinePageSource) -> Option<CachedBlob> {
    match src {
        OfflinePageSource::File { path, mime } => {
            let bytes = std::fs::read(path).ok()?;
            Some(CachedBlob {
                mime: mime.clone(),
                bytes,
            })
        }
        OfflinePageSource::CbzEntry {
            path,
            entry_name,
            mime,
        } => {
            let f = std::fs::File::open(path).ok()?;
            let mut zip = zip::ZipArchive::new(f).ok()?;
            let mut entry = zip.by_name(entry_name).ok()?;
            let mut bytes = Vec::with_capacity(entry.size().min(32 * 1024 * 1024) as usize);
            entry.read_to_end(&mut bytes).ok()?;
            Some(CachedBlob {
                mime: mime.clone(),
                bytes,
            })
        }
    }
}

/// Reads only enough leading bytes to parse image header dimensions (64 KiB fast path,
/// expanding up to 2 MiB only if a large EXIF/APP segment pushes SOF/IHDR deeper).
fn probe_dimensions_streaming<R: Read>(mut reader: R) -> Option<(u32, u32)> {
    let mut buf = Vec::with_capacity(HEADER_PROBE_INITIAL_BYTES);
    let mut chunk = [0u8; 16 * 1024];
    while buf.len() < HEADER_PROBE_INITIAL_BYTES {
        match reader.read(&mut chunk) {
            Ok(0) => break,
            Ok(n) => buf.extend_from_slice(&chunk[..n]),
            Err(_) => return None,
        }
    }
    if let Some(d) = image::ImageReader::new(Cursor::new(&buf))
        .with_guessed_format()
        .ok()
        .and_then(|r| r.into_dimensions().ok())
    {
        return Some(d);
    }
    while buf.len() < HEADER_PROBE_MAX_BYTES {
        match reader.read(&mut chunk) {
            Ok(0) => break,
            Ok(n) => buf.extend_from_slice(&chunk[..n]),
            Err(_) => return None,
        }
        if buf.len() >= 256 * 1024 && buf.len() % (256 * 1024) < chunk.len() {
            if let Some(d) = image::ImageReader::new(Cursor::new(&buf))
                .with_guessed_format()
                .ok()
                .and_then(|r| r.into_dimensions().ok())
            {
                return Some(d);
            }
        }
    }
    image::ImageReader::new(Cursor::new(&buf))
        .with_guessed_format()
        .ok()
        .and_then(|r| r.into_dimensions().ok())
}

fn slice_has_transparent_pixel(decoded: &image::DynamicImage, y: u32, sh: u32) -> bool {
    if !decoded.color().has_alpha() {
        return false;
    }
    if let Some(rgba) = decoded.as_rgba8() {
        let w = decoded.width() as usize;
        let start = (y as usize).saturating_mul(w).saturating_mul(4);
        let end = start
            .saturating_add((sh as usize).saturating_mul(w).saturating_mul(4))
            .min(rgba.as_raw().len());
        return rgba.as_raw()[start..end].chunks_exact(4).any(|px| px[3] < 255);
    }
    let sub = decoded.crop_imm(0, y, decoded.width(), sh).to_rgba8();
    sub.as_raw().chunks_exact(4).any(|px| px[3] < 255)
}

fn encode_slice_zero_copy(
    decoded: &image::DynamicImage,
    heights: &[u32],
    target_idx: usize,
) -> Option<CachedBlob> {
    let w = decoded.width();
    let y: u32 = heights[..target_idx].iter().copied().sum();
    let sh = heights[target_idx];
    let mut out = Vec::with_capacity((w as usize).saturating_mul(sh as usize) / 6);
    let has_transparency = slice_has_transparent_pixel(decoded, y, sh);
    if !has_transparency {
        if let Some(rgb) = decoded.as_rgb8() {
            let row_bytes = (w as usize) * 3;
            let start = (y as usize) * row_bytes;
            let end = start + (sh as usize) * row_bytes;
            if end <= rgb.as_raw().len() {
                let mut enc = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, 90);
                enc.encode(&rgb.as_raw()[start..end], w, sh, image::ExtendedColorType::Rgb8)
                    .ok()?;
                return Some(CachedBlob {
                    mime: "image/jpeg".to_string(),
                    bytes: out,
                });
            }
        }
        let sub = decoded.crop_imm(0, y, w, sh);
        let mut enc = image::codecs::jpeg::JpegEncoder::new_with_quality(&mut out, 90);
        enc.encode_image(&sub.to_rgb8()).ok()?;
        Some(CachedBlob {
            mime: "image/jpeg".to_string(),
            bytes: out,
        })
    } else {
        use image::ImageEncoder;
        let sub = decoded.crop_imm(0, y, w, sh).to_rgba8();
        let enc = image::codecs::png::PngEncoder::new_with_quality(
            &mut out,
            image::codecs::png::CompressionType::Fast,
            image::codecs::png::FilterType::NoFilter,
        );
        enc.write_image(sub.as_raw(), w, sh, image::ExtendedColorType::Rgba8)
            .ok()?;
        Some(CachedBlob {
            mime: "image/png".to_string(),
            bytes: out,
        })
    }
}

fn make_page_ref_dto(
    srv: &ReaderHttpServer,
    index: usize,
    name: String,
    key: &str,
    w: u32,
    h: u32,
    heights: &[u32],
) -> ReaderPageRefDto {
    if heights.is_empty() {
        ReaderPageRefDto {
            index,
            name,
            url: srv.page_url(key),
            width: Some(w),
            height: Some(h),
            slices: None,
        }
    } else {
        let slices = heights
            .iter()
            .enumerate()
            .map(|(idx, &sh)| ReaderSliceDto {
                url: srv.slice_url(key, idx),
                width: w,
                height: sh,
            })
            .collect();
        ReaderPageRefDto {
            index,
            name,
            url: srv.page_url(key),
            width: Some(w),
            height: Some(h),
            slices: Some(slices),
        }
    }
}

fn compute_slice_heights(h: u32, chunk_h: u32) -> Vec<u32> {
    let mut out = Vec::new();
    let step = chunk_h.max(1);
    let mut y = 0u32;
    while y < h {
        let sh = step.min(h - y);
        out.push(sh);
        y += sh;
    }
    out
}

fn parse_dim_meta(
    srv: &ReaderHttpServer,
    index: usize,
    name: &str,
    key: &str,
    text: &str,
) -> Option<ReaderPageRefDto> {
    let mut parts = text.split(',');
    let w: u32 = parts.next()?.parse().ok()?;
    let h: u32 = parts.next()?.parse().ok()?;
    let count: usize = parts.next()?.parse().ok()?;
    if count == 0 {
        return Some(make_page_ref_dto(srv, index, name.to_string(), key, w, h, &[]));
    }
    let heights_str = parts.next()?;
    let heights: Option<Vec<u32>> = heights_str.split(':').map(|hs| hs.parse::<u32>().ok()).collect();
    let heights = heights?;
    if heights.len() != count {
        return None;
    }
    Some(make_page_ref_dto(srv, index, name.to_string(), key, w, h, &heights))
}

/// Extracts the `pages` cache key from a loopback URL generated by `ReaderHttpServer`.
pub fn extract_reader_http_key(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if !trimmed.starts_with("http://127.0.0.1:") {
        return None;
    }
    let idx = trimmed.find("/r/")?;
    let rest = &trimmed[idx + 3..];
    let mut segs = rest.split('/');
    let _token = segs.next()?;
    let kind = segs.next()?;
    match kind {
        "page" => {
            let key = segs.next()?.split('?').next()?.trim();
            if is_valid_key(key) {
                Some(key.to_string())
            } else {
                None
            }
        }
        "slice" => {
            let key = segs.next()?.trim();
            let sidx = segs.next()?.split('?').next()?.trim();
            if is_valid_key(key) && !sidx.is_empty() && sidx.bytes().all(|b| b.is_ascii_digit()) {
                Some(GlobalCacheManager::hash_key("page_slice", &format!("{key}:{sidx}")))
            } else {
                None
            }
        }
        _ => None,
    }
}

fn is_valid_key(k: &str) -> bool {
    !k.is_empty() && k.len() <= 128 && k.bytes().all(|b| b.is_ascii_hexdigit())
}

async fn run_accept_loop(listener: TcpListener, srv: ReaderHttpServer) {
    loop {
        match listener.accept().await {
            Ok((stream, _addr)) => {
                let _ = stream.set_nodelay(true);
                let srv_c = srv.clone();
                tokio::spawn(async move {
                    let _ = handle_conn(stream, srv_c).await;
                });
            }
            Err(_) => {
                tokio::time::sleep(std::time::Duration::from_millis(25)).await;
            }
        }
    }
}

async fn handle_conn(stream: TcpStream, srv: ReaderHttpServer) -> std::io::Result<()> {
    let (rd, mut wr) = stream.into_split();
    let mut reader = BufReader::with_capacity(8192, rd);
    let mut line = String::with_capacity(256);

    loop {
        line.clear();
        let n = match tokio::time::timeout(
            std::time::Duration::from_secs(20),
            reader.read_line(&mut line),
        )
        .await
        {
            Ok(Ok(n)) => n,
            _ => break,
        };
        if n == 0 {
            break;
        }
        let req_line = line.trim_end_matches(&['\r', '\n'][..]).to_string();
        if req_line.is_empty() {
            continue;
        }
        let mut keep_alive = true;
        loop {
            line.clear();
            let hn = match tokio::time::timeout(
                std::time::Duration::from_secs(5),
                reader.read_line(&mut line),
            )
            .await
            {
                Ok(Ok(n)) => n,
                _ => return Ok(()),
            };
            if hn == 0 || line == "\r\n" || line == "\n" {
                break;
            }
            let lower = line.to_ascii_lowercase();
            if lower.starts_with("connection:") && lower.contains("close") {
                keep_alive = false;
            }
        }

        let mut parts = req_line.split_whitespace();
        let method = parts.next().unwrap_or("");
        let path = parts.next().unwrap_or("").split('?').next().unwrap_or("");

        if method == "OPTIONS" {
            let hdr = "HTTP/1.1 204 No Content\r\nAccess-Control-Allow-Origin: *\r\nAccess-Control-Allow-Methods: GET, HEAD, OPTIONS\r\nContent-Length: 0\r\nConnection: keep-alive\r\n\r\n";
            wr.write_all(hdr.as_bytes()).await?;
            wr.flush().await?;
            continue;
        }
        if method != "GET" && method != "HEAD" {
            write_simple(&mut wr, "405 Method Not Allowed", "text/plain", b"", keep_alive).await?;
            if !keep_alive {
                break;
            }
            continue;
        }

        let prefix = format!("/r/{}/", srv.token.as_str());
        let Some(rest) = path.strip_prefix(&prefix) else {
            write_simple(&mut wr, "403 Forbidden", "text/plain", b"", keep_alive).await?;
            if !keep_alive {
                break;
            }
            continue;
        };

        enum ReqTarget {
            Page(String),
            Slice(String, usize),
        }

        let target_opt = if let Some(k) = rest.strip_prefix("page/") {
            if is_valid_key(k) {
                Some(ReqTarget::Page(k.to_string()))
            } else {
                None
            }
        } else if let Some(tail) = rest.strip_prefix("slice/") {
            let mut sp = tail.split('/');
            let k = sp.next().unwrap_or("");
            let idx_s = sp.next().unwrap_or("");
            if is_valid_key(k) && !idx_s.is_empty() && idx_s.bytes().all(|b| b.is_ascii_digit()) {
                idx_s.parse::<usize>().ok().map(|i| ReqTarget::Slice(k.to_string(), i))
            } else {
                None
            }
        } else {
            None
        };

        let Some(target) = target_opt else {
            write_simple(&mut wr, "404 Not Found", "text/plain", b"", keep_alive).await?;
            if !keep_alive {
                break;
            }
            continue;
        };

        let srv_b = srv.clone();
        let (blob_opt, warm_parent): (Option<CachedBlob>, Option<(String, Option<Arc<image::DynamicImage>>)>) =
            tokio::task::spawn_blocking(move || match target {
                ReqTarget::Page(key) => (srv_b.load_page_blob(&key), None),
                ReqTarget::Slice(parent_key, idx) => {
                    match srv_b.ensure_target_slice_and_warm_siblings(
                        &parent_key,
                        idx,
                        DEFAULT_SLICE_CHUNK_PX,
                    ) {
                        Some((b, total, shared)) if total > 1 => (Some(b), Some((parent_key, shared))),
                        Some((b, _, _)) => (Some(b), None),
                        None => (None, None),
                    }
                }
            })
            .await
            .ok()
            .unwrap_or((None, None));

        let Some(blob) = blob_opt else {
            write_simple(&mut wr, "404 Not Found", "text/plain", b"", keep_alive).await?;
            if !keep_alive {
                break;
            }
            continue;
        };

        let conn_hdr = if keep_alive { "keep-alive" } else { "close" };
        let hdr = format!(
            "HTTP/1.1 200 OK\r\nContent-Type: {}\r\nContent-Length: {}\r\nCache-Control: public, max-age=31536000, immutable\r\nAccess-Control-Allow-Origin: *\r\nConnection: {conn_hdr}\r\n\r\n",
            blob.mime,
            blob.bytes.len()
        );
        wr.write_all(hdr.as_bytes()).await?;
        if method == "GET" {
            wr.write_all(&blob.bytes).await?;
        }
        wr.flush().await?;
        if let Some((pk, shared)) = warm_parent {
            srv.warm_all_slices_bg(pk, DEFAULT_SLICE_CHUNK_PX, shared);
        }
        if !keep_alive {
            break;
        }
    }
    Ok(())
}

async fn write_simple(
    wr: &mut tokio::net::tcp::OwnedWriteHalf,
    status: &str,
    mime: &str,
    body: &[u8],
    keep_alive: bool,
) -> std::io::Result<()> {
    let conn = if keep_alive { "keep-alive" } else { "close" };
    let hdr = format!(
        "HTTP/1.1 {status}\r\nContent-Type: {mime}\r\nContent-Length: {}\r\nAccess-Control-Allow-Origin: *\r\nConnection: {conn}\r\n\r\n",
        body.len()
    );
    wr.write_all(hdr.as_bytes()).await?;
    if !body.is_empty() {
        wr.write_all(body).await?;
    }
    wr.flush().await
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct PageCropMarginsDto {
    pub top_pct: f32,
    pub right_pct: f32,
    pub bottom_pct: f32,
    pub left_pct: f32,
    pub has_crop: bool,
    pub width: u32,
    pub height: u32,
}

/// Detects uniform white (luma >= 242) or dark (luma <= 16) margins independently on all 4 edges.
/// Preserves a safety padding (>= 3 px or 0.4%) so text/panels near edges are never clipped.
/// Clamps each side to <= 18% to prevent over-cropping solid-background splash panels.
pub fn compute_crop_margins_from_image(img: &image::DynamicImage) -> PageCropMarginsDto {
    let rgba = img.to_rgba8();
    let (w, h) = rgba.dimensions();
    if w < 16 || h < 16 {
        return PageCropMarginsDto {
            top_pct: 0.0,
            right_pct: 0.0,
            bottom_pct: 0.0,
            left_pct: 0.0,
            has_crop: false,
            width: w,
            height: h,
        };
    }

    let step_x = ((w / 160).max(1)) as usize;
    let step_y = ((h / 160).max(1)) as usize;
    let raw = rgba.as_raw();
    let stride = (w as usize) * 4;

    let sample_luma = |x: u32, y: u32| -> Option<f32> {
        let idx = (y as usize) * stride + (x as usize) * 4;
        let a = raw[idx + 3];
        if a < 16 {
            return None; // transparent treated as uniform background
        }
        let r = raw[idx] as f32;
        let g = raw[idx + 1] as f32;
        let b = raw[idx + 2] as f32;
        Some(0.299 * r + 0.587 * g + 0.114 * b)
    };

    let row_is_uniform_border = |y: u32, target_white: bool| -> bool {
        let mut count = 0u32;
        let mut off = 0u32;
        let mut x = 0u32;
        while x < w {
            if let Some(luma) = sample_luma(x, y) {
                count += 1;
                let ok = if target_white { luma >= 242.0 } else { luma <= 16.0 };
                if !ok {
                    off += 1;
                }
            }
            x += step_x as u32;
        }
        if count == 0 {
            return true;
        }
        // Require >=99.0% uniform pixels so even thin text/line-art stops cropping immediately.
        (off as f32 / count as f32) <= 0.01
    };

    let col_is_uniform_border = |x: u32, target_white: bool| -> bool {
        let mut count = 0u32;
        let mut off = 0u32;
        let mut y = 0u32;
        while y < h {
            if let Some(luma) = sample_luma(x, y) {
                count += 1;
                let ok = if target_white { luma >= 242.0 } else { luma <= 16.0 };
                if !ok {
                    off += 1;
                }
            }
            y += step_y as u32;
        }
        if count == 0 {
            return true;
        }
        (off as f32 / count as f32) <= 0.01
    };

    let pick_edge_mode = |is_row: bool, coord: u32| -> Option<bool> {
        if is_row {
            if row_is_uniform_border(coord, true) {
                Some(true)
            } else if row_is_uniform_border(coord, false) {
                Some(false)
            } else {
                None
            }
        } else if col_is_uniform_border(coord, true) {
            Some(true)
        } else if col_is_uniform_border(coord, false) {
            Some(false)
        } else {
            None
        }
    };

    let max_x = ((w as f32) * 0.18).floor() as u32;
    let max_y = ((h as f32) * 0.18).floor() as u32;
    let pad_x = ((w as f32) * 0.004).ceil().max(3.0) as u32;
    let pad_y = ((h as f32) * 0.004).ceil().max(3.0) as u32;

    let scan_top = pick_edge_mode(true, 0).map(|is_w| {
        let mut y = 0u32;
        while y < max_y && row_is_uniform_border(y, is_w) {
            y += 1;
        }
        y.saturating_sub(pad_y)
    }).unwrap_or(0);

    let scan_bottom = pick_edge_mode(true, h - 1).map(|is_w| {
        let mut y = 0u32;
        while y < max_y && row_is_uniform_border(h - 1 - y, is_w) {
            y += 1;
        }
        y.saturating_sub(pad_y)
    }).unwrap_or(0);

    let scan_left = pick_edge_mode(false, 0).map(|is_w| {
        let mut x = 0u32;
        while x < max_x && col_is_uniform_border(x, is_w) {
            x += 1;
        }
        x.saturating_sub(pad_x)
    }).unwrap_or(0);

    let scan_right = pick_edge_mode(false, w - 1).map(|is_w| {
        let mut x = 0u32;
        while x < max_x && col_is_uniform_border(w - 1 - x, is_w) {
            x += 1;
        }
        x.saturating_sub(pad_x)
    }).unwrap_or(0);

    // Avoid cropping huge vertical webtoon inter-panel blank space if side margins are absent
    // and top/bottom would merely shave intentional story pacing.
    let (eff_top, eff_bottom) = if h > w * 3 && scan_left == 0 && scan_right == 0 {
        (0, 0)
    } else {
        (scan_top, scan_bottom)
    };

    let to_pct = |px: u32, dim: u32| -> f32 {
        let pct = (px as f32 * 100.0) / (dim as f32);
        if pct < 0.75 { 0.0 } else { (pct * 100.0).round() / 100.0 }
    };
    let top_pct = to_pct(eff_top, h);
    let right_pct = to_pct(scan_right, w);
    let bottom_pct = to_pct(eff_bottom, h);
    let left_pct = to_pct(scan_left, w);
    let has_crop = top_pct > 0.0 || right_pct > 0.0 || bottom_pct > 0.0 || left_pct > 0.0;

    PageCropMarginsDto {
        top_pct,
        right_pct,
        bottom_pct,
        left_pct,
        has_crop,
        width: w,
        height: h,
    }
}

impl ReaderHttpServer {
    pub fn detect_crop_margins_for_key(&self, key: &str) -> Result<PageCropMarginsDto, String> {
        if let Ok(cache) = self.crop_cache.lock() {
            if let Some(hit) = cache.get(key) {
                return Ok(hit.clone());
            }
        }
        let blob = self
            .load_page_blob(key)
            .ok_or_else(|| "Imagem da página não encontrada no cache/leitor.".to_string())?;
        let decoded = image::load_from_memory(&blob.bytes)
            .map_err(|e| format!("Falha ao decodificar página para detecção de bordas: {e}"))?;
        let res = compute_crop_margins_from_image(&decoded);
        if let Ok(mut cache) = self.crop_cache.lock() {
            if cache.len() >= MAX_CROP_CACHE_ENTRIES {
                if let Some(evict) = cache.keys().next().cloned() {
                    cache.remove(&evict);
                }
            }
            cache.insert(key.to_string(), res.clone());
        }
        Ok(res)
    }
}

pub fn mime_for_ext(ext: &str) -> &'static str {
    match ext.to_ascii_lowercase().as_str() {
        "png" => "image/png",
        "webp" => "image/webp",
        "gif" => "image/gif",
        "avif" => "image/avif",
        "bmp" => "image/bmp",
        _ => "image/jpeg",
    }
}

pub fn is_supported_image_ext(ext: &str) -> bool {
    matches!(
        ext.to_ascii_lowercase().as_str(),
        "jpg" | "jpeg" | "png" | "webp" | "gif" | "avif" | "bmp"
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn crop_margins_handles_white_dark_asymmetric_edge_text_color_webtoon_spread() {
        // 1. Full-bleed color image: zero crop
        let full = image::DynamicImage::ImageRgb8(image::RgbImage::from_fn(200, 300, |x, y| {
            image::Rgb([(x % 200) as u8, (y % 200) as u8, 120])
        }));
        assert!(!compute_crop_margins_from_image(&full).has_crop);

        // 2. White margins on all sides
        let white_border = image::DynamicImage::ImageRgb8(image::RgbImage::from_fn(200, 300, |x, y| {
            if x < 20 || x >= 180 || y < 24 || y >= 276 {
                image::Rgb([255, 255, 255])
            } else {
                image::Rgb([60, 60, 70])
            }
        }));
        let cw = compute_crop_margins_from_image(&white_border);
        assert!(cw.has_crop);
        assert!(cw.left_pct > 5.0 && cw.left_pct < 10.0);
        assert!(cw.right_pct > 5.0 && cw.right_pct < 10.0);
        assert!(cw.top_pct > 4.0 && cw.top_pct < 8.5);
        assert!(cw.bottom_pct > 4.0 && cw.bottom_pct < 8.5);

        // 3. Dark asymmetric margins (left only thick, right none)
        let dark_asym = image::DynamicImage::ImageRgb8(image::RgbImage::from_fn(200, 200, |x, _| {
            if x < 30 { image::Rgb([5, 5, 5]) } else { image::Rgb([150, 120, 90]) }
        }));
        let cd = compute_crop_margins_from_image(&dark_asym);
        assert!(cd.has_crop);
        assert!(cd.left_pct > 10.0 && cd.right_pct == 0.0);

        // 4. Text/content near edge: safety padding prevents clipping
        let near_edge = image::DynamicImage::ImageRgb8(image::RgbImage::from_fn(200, 200, |x, y| {
            if (x == 4 && y >= 10 && y <= 190) || (x > 25 && x < 175) {
                image::Rgb([10, 10, 10])
            } else {
                image::Rgb([255, 255, 255])
            }
        }));
        let cn = compute_crop_margins_from_image(&near_edge);
        assert_eq!(cn.left_pct, 0.0);

        // 5. Tall vertical webtoon with blank top/bottom but no side margins keeps vertical pacing
        let webtoon = image::DynamicImage::ImageRgb8(image::RgbImage::from_fn(100, 450, |_, y| {
            if y < 60 || y >= 390 { image::Rgb([255, 255, 255]) } else { image::Rgb([80, 90, 110]) }
        }));
        let ct = compute_crop_margins_from_image(&webtoon);
        assert!(!ct.has_crop);

        // 6. Double-page wide spread with white outer margins preserves center
        let spread = image::DynamicImage::ImageRgb8(image::RgbImage::from_fn(400, 200, |x, _| {
            if x < 32 || x >= 368 { image::Rgb([255, 255, 255]) } else { image::Rgb([40, 50, 60]) }
        }));
        let cs = compute_crop_margins_from_image(&spread);
        assert!(cs.has_crop);
        assert!(cs.left_pct > 4.0 && cs.right_pct > 4.0);
    }

    #[tokio::test]
    async fn serves_raw_bytes_and_rejects_bad_token_or_traversal() {
        let dir = tempfile::tempdir().unwrap();
        let cache = Arc::new(GlobalCacheManager::new(dir.path()));
        let key = "abc123def456";
        let payload = b"\x89PNG\r\n\x1a\nfakebytes";
        cache.put_sync("pages", key, "image/png", payload).unwrap();

        let (srv, std_l) = ReaderHttpServer::bind_sync(cache.clone()).unwrap();
        let listener = TcpListener::from_std(std_l).unwrap();
        let task = tokio::spawn(run_accept_loop(listener, srv.clone()));

        let client = reqwest::Client::new();
        let ok_resp = client.get(srv.page_url(key)).send().await.unwrap();
        assert_eq!(ok_resp.status(), 200);
        assert_eq!(ok_resp.headers().get("content-type").unwrap(), "image/png");
        assert!(ok_resp.headers().get("cache-control").unwrap().to_str().unwrap().contains("immutable"));
        assert_eq!(ok_resp.bytes().await.unwrap().as_ref(), payload);

        let bad_tok = format!("http://127.0.0.1:{}/r/wrongtoken/page/{key}", srv.port);
        assert_eq!(client.get(bad_tok).send().await.unwrap().status(), 403);

        let trav = format!("{}/page/..%2Fsecret", srv.base_url());
        assert_eq!(client.get(trav).send().await.unwrap().status(), 404);

        assert_eq!(extract_reader_http_key(&srv.page_url(key)).as_deref(), Some(key));
        assert_eq!(
            extract_reader_http_key(&srv.slice_url(key, 2)).as_deref(),
            Some(GlobalCacheManager::hash_key("page_slice", "abc123def456:2").as_str())
        );

        task.abort();
    }

    #[tokio::test]
    async fn offline_cbz_zero_disk_cache_and_lazy_zero_copy_slices() {
        let dir = tempfile::tempdir().unwrap();
        let cache = Arc::new(GlobalCacheManager::new(dir.path()));
        let cbz_path = dir.path().join("strip.cbz");
        let img = image::RgbImage::from_fn(200, 9600, |x, y| {
            image::Rgb([(x % 255) as u8, ((y / 40) % 255) as u8, 120])
        });
        let mut buf = Vec::new();
        image::codecs::jpeg::JpegEncoder::new_with_quality(&mut buf, 80)
            .encode_image(&img)
            .unwrap();
        {
            use std::io::Write;
            let f = std::fs::File::create(&cbz_path).unwrap();
            let mut z = zip::ZipWriter::new(f);
            let opts = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
            z.start_file("001.jpg", opts).unwrap();
            z.write_all(&buf).unwrap();
            z.finish().unwrap();
        }

        let (srv, std_l) = ReaderHttpServer::bind_sync(cache.clone()).unwrap();
        let key = GlobalCacheManager::hash_key("offline_cbz", "strip_test");
        let r1 = srv.register_offline_page(
            0,
            "001.jpg".into(),
            &key,
            OfflinePageSource::CbzEntry {
                path: cbz_path.clone(),
                entry_name: "001.jpg".into(),
                mime: "image/jpeg".into(),
            },
            Some(8192),
            || {
                let f = std::fs::File::open(&cbz_path).ok()?;
                let mut z = zip::ZipArchive::new(f).ok()?;
                let mut e = z.by_name("001.jpg").ok()?;
                let mut head = Vec::new();
                e.by_ref().take(HEADER_PROBE_MAX_BYTES as u64).read_to_end(&mut head).ok()?;
                Some(Cursor::new(head))
            },
        );
        assert_eq!(r1.width, Some(200));
        assert_eq!(r1.height, Some(9600));
        let slices = r1.slices.as_ref().expect("should plan slices for >8192px strip");
        assert_eq!(slices.len(), 3);
        // Zero disk-cache flood on chapter open!
        assert!(!cache.has_key("pages", &key));

        let listener = TcpListener::from_std(std_l).unwrap();
        let task = tokio::spawn(run_accept_loop(listener, srv.clone()));
        let client = reqwest::Client::new();
        let mut decoded_sum = 0u32;
        for (idx, s) in slices.iter().enumerate() {
            let resp = client.get(&s.url).send().await.unwrap();
            assert_eq!(resp.status(), 200, "slice {idx} failed");
            let bytes = resp.bytes().await.unwrap();
            let (sw, sh) = image::ImageReader::new(Cursor::new(&bytes))
                .with_guessed_format()
                .unwrap()
                .into_dimensions()
                .unwrap();
            assert_eq!(sw, 200);
            assert_eq!(sh, s.height);
            decoded_sum += sh;
        }
        assert_eq!(decoded_sum, 9600);
        // Warm reopen hits in-memory metadata directly.
        let r2 = srv.get_cached_offline_ref(0, "001.jpg", &key).unwrap();
        assert_eq!(r2.slices.as_ref().unwrap().len(), 3);
        srv.trim_ram_cache();
        task.abort();
    }

    #[test]
    fn r21_1_cbz_pool_crop_cache_alpha_encoding_and_ram_lru_eviction() {
        let dir = tempfile::tempdir().unwrap();
        let cache = Arc::new(GlobalCacheManager::new(dir.path()));
        let cbz_path = dir.path().join("multi.cbz");
        let opaque_rgba = image::RgbaImage::from_fn(120, 160, |x, y| {
            image::Rgba([(x % 255) as u8, (y % 255) as u8, 110, 255])
        });
        let alpha_rgba = image::RgbaImage::from_fn(120, 160, |x, y| {
            if x < 16 && y < 16 {
                image::Rgba([0, 0, 0, 0])
            } else {
                image::Rgba([100, 180, 220, 255])
            }
        });
        let mut opaque_png = Vec::new();
        image::DynamicImage::ImageRgba8(opaque_rgba.clone())
            .write_to(&mut Cursor::new(&mut opaque_png), image::ImageFormat::Png)
            .unwrap();
        let mut alpha_png = Vec::new();
        image::DynamicImage::ImageRgba8(alpha_rgba.clone())
            .write_to(&mut Cursor::new(&mut alpha_png), image::ImageFormat::Png)
            .unwrap();
        {
            use std::io::Write;
            let f = std::fs::File::create(&cbz_path).unwrap();
            let mut z = zip::ZipWriter::new(f);
            let opts = zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
            z.start_file("001.png", opts).unwrap();
            z.write_all(&opaque_png).unwrap();
            z.start_file("002.png", opts).unwrap();
            z.write_all(&alpha_png).unwrap();
            z.finish().unwrap();
        }

        // Opaque RGBA encodes as JPEG Q90; real transparency encodes as fast PNG.
        let opaque_dyn = image::DynamicImage::ImageRgba8(opaque_rgba);
        let alpha_dyn = image::DynamicImage::ImageRgba8(alpha_rgba);
        let b_opaque = encode_slice_zero_copy(&opaque_dyn, &[160], 0).unwrap();
        assert_eq!(b_opaque.mime, "image/jpeg");
        let b_alpha = encode_slice_zero_copy(&alpha_dyn, &[160], 0).unwrap();
        assert_eq!(b_alpha.mime, "image/png");

        // CbzHandlePool serves multiple entries without re-opening archive on each page.
        let (srv, _l) = ReaderHttpServer::bind_sync(cache).unwrap();
        let k1 = GlobalCacheManager::hash_key("offline_cbz", "r21_1_p1");
        let k2 = GlobalCacheManager::hash_key("offline_cbz", "r21_1_p2");
        srv.register_offline_page(
            0,
            "001.png".into(),
            &k1,
            OfflinePageSource::CbzEntry { path: cbz_path.clone(), entry_name: "001.png".into(), mime: "image/png".into() },
            None,
            || None::<Cursor<Vec<u8>>>,
        );
        srv.register_offline_page(
            1,
            "002.png".into(),
            &k2,
            OfflinePageSource::CbzEntry { path: cbz_path.clone(), entry_name: "002.png".into(), mime: "image/png".into() },
            None,
            || None::<Cursor<Vec<u8>>>,
        );
        assert_eq!(srv.load_page_blob(&k1).unwrap().bytes, opaque_png);
        assert_eq!(srv.load_page_blob(&k2).unwrap().bytes, alpha_png);
        assert_eq!(srv.cbz_pool.lock().unwrap().entries.len(), 1);
        // Requesting a missing entry from a pooled handle must return None without leaking the handle.
        assert!(srv.cbz_pool.lock().unwrap().read_entry(&cbz_path, "missing_999.png").is_none());
        assert_eq!(srv.cbz_pool.lock().unwrap().entries.len(), 1);
        assert_eq!(srv.load_page_blob(&k1).unwrap().bytes, opaque_png);

        // Uncontended slice_locks entries must be pruned on trim_ram_cache().
        {
            let mut locks = srv.slice_locks.lock().unwrap();
            locks.insert("stale_parent:0".into(), Arc::new(Mutex::new(())));
        }
        assert_eq!(srv.slice_locks.lock().unwrap().len(), 1);

        // Crop margins memoized by key.
        let m1 = srv.detect_crop_margins_for_key(&k1).unwrap();
        let m2 = srv.detect_crop_margins_for_key(&k1).unwrap();
        assert_eq!(m1.width, m2.width);
        assert!(srv.crop_cache.lock().unwrap().contains_key(&k1));

        // BTreeMap RAM LRU evicts oldest entries cleanly under 96 MiB budget.
        assert_eq!(RAM_LRU_MAX_BYTES, 96 * 1024 * 1024);
        let mut lru = RamBlobCache::new(1024);
        lru.put("a".into(), CachedBlob { mime: "image/png".into(), bytes: vec![1; 400] });
        lru.put("b".into(), CachedBlob { mime: "image/png".into(), bytes: vec![2; 400] });
        assert!(lru.get("a").is_some()); // promotes "a"
        lru.put("c".into(), CachedBlob { mime: "image/png".into(), bytes: vec![3; 400] });
        assert!(lru.get("b").is_none(), "oldest unaccessed entry must be evicted");
        assert!(lru.get("a").is_some());
        assert!(lru.get("c").is_some());

        srv.trim_ram_cache();
        assert_eq!(srv.cbz_pool.lock().unwrap().entries.len(), 0);
        assert!(srv.slice_locks.lock().unwrap().is_empty());
    }
}
