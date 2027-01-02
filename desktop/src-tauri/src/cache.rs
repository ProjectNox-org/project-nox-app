//! Global shared disk + bounded RAM LRU cache with singleflight deduplication,
//! concurrency cap, atomic writes, 960px Lanczos3 Q95/PNG thumbnail generation (`thumbs_v3`, skipping re-encode <= 1080px),
//! 17-category SWR telemetry, and selective per-category cleanup.
//! Serves covers, thumbnails, extension icons, and reader pages via binary `noxcover://`,
//! `noxthumb://`, and `noxpage://` protocols so multi-megabyte Base64 never bloats SQLite or JS.

use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use image::codecs::jpeg::JpegEncoder;
use image::imageops::FilterType;
use image::{ExtendedColorType, ImageFormat};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap, VecDeque};
use std::io::Cursor;
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use tokio::sync::{Notify, Semaphore};

const MAX_COVER_RAM_BYTES: usize = 64 * 1024 * 1024;
const MAX_THUMB_RAM_BYTES: usize = 32 * 1024 * 1024;
const MAX_PAGE_RAM_BYTES: usize = 128 * 1024 * 1024;
const MAX_ITEM_BYTES: usize = 20 * 1024 * 1024;
const MAX_CONCURRENT_FETCHES: usize = 12;
const THUMB_MAX_WIDTH: u32 = 960;
const THUMB_JPEG_QUALITY: u8 = 95;
const THUMB_SKIP_REENCODE_MAX_WIDTH: u32 = 1080;
const MAX_IMAGE_PIXELS: u64 = 40_000_000;
const NEG_CACHE_TTL_SECS: u64 = 300;
const THUMBS_DIR_NAME: &str = "thumbs_v3";
const LEGACY_THUMBS_DIRS: [&str; 2] = ["thumbs", "thumbs_v2"];

pub const SWR_CATEGORIES: [&str; 17] = [
    "covers",
    "thumbs",
    "pages",
    "translations",
    "icons",
    "repo_catalogs",
    "extension_meta",
    "catalog_lists",
    "work_details",
    "chapters_episodes",
    "video_links",
    "novel_chapters",
    "source_prefs",
    "tracker_catalogs",
    "tracker_search",
    "showcase_assets",
    "update_manifests",
];

#[derive(Debug, Clone)]
pub struct CachedBlob {
    pub mime: String,
    pub bytes: Vec<u8>,
}

struct RamLru {
    map: HashMap<String, CachedBlob>,
    order: VecDeque<String>,
    total_bytes: usize,
    max_bytes: usize,
}

impl RamLru {
    fn new(max_bytes: usize) -> Self {
        Self {
            map: HashMap::new(),
            order: VecDeque::new(),
            total_bytes: 0,
            max_bytes,
        }
    }

    fn get(&mut self, key: &str) -> Option<CachedBlob> {
        let val = self.map.get(key)?.clone();
        if let Some(pos) = self.order.iter().position(|k| k == key) {
            self.order.remove(pos);
            self.order.push_back(key.to_string());
        }
        Some(val)
    }

    fn insert(&mut self, key: String, blob: CachedBlob) {
        let size = blob.bytes.len();
        if size > self.max_bytes || size == 0 {
            return;
        }
        if let Some(old) = self.map.remove(&key) {
            self.total_bytes = self.total_bytes.saturating_sub(old.bytes.len());
            if let Some(pos) = self.order.iter().position(|k| k == &key) {
                self.order.remove(pos);
            }
        }
        while self.total_bytes + size > self.max_bytes {
            let Some(evict_key) = self.order.pop_front() else {
                break;
            };
            if let Some(old) = self.map.remove(&evict_key) {
                self.total_bytes = self.total_bytes.saturating_sub(old.bytes.len());
            }
        }
        self.total_bytes += size;
        self.order.push_back(key.clone());
        self.map.insert(key, blob);
    }

    fn clear(&mut self) {
        self.map.clear();
        self.order.clear();
        self.total_bytes = 0;
    }

    fn set_max_bytes(&mut self, max_bytes: usize) {
        self.max_bytes = max_bytes.max(1024 * 1024);
        while self.total_bytes > self.max_bytes {
            let Some(evict_key) = self.order.pop_front() else {
                break;
            };
            if let Some(old) = self.map.remove(&evict_key) {
                self.total_bytes = self.total_bytes.saturating_sub(old.bytes.len());
            }
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CoverPaletteDto {
    pub primary_hex: String,
    pub secondary_hex: String,
    pub glow_rgb: String,
    pub secondary_rgb: String,
    pub contrast_safe: bool,
    pub cached: bool,
}

impl Default for CoverPaletteDto {
    fn default() -> Self {
        Self {
            primary_hex: "#9333EA".to_string(),
            secondary_hex: "#FBBF24".to_string(),
            glow_rgb: "147, 51, 234".to_string(),
            secondary_rgb: "251, 191, 36".to_string(),
            contrast_safe: true,
            cached: false,
        }
    }
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct NoxSmartCacheStatusDto {
    pub mode: String,
    pub effective_tier: String,
    pub total_ram_mb: u64,
    pub available_ram_mb: u64,
    pub cpu_cores: usize,
    pub data_saver: bool,
    pub cover_ram_budget_mb: u64,
    pub thumb_ram_budget_mb: u64,
    pub page_ram_budget_mb: u64,
    pub recommended_concurrency: usize,
    pub recommended_prefetch_pages: usize,
    pub recommended_effects_lite: bool,
}

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CategoryCacheStats {
    pub hits: u64,
    pub misses: u64,
    pub revalidations: u64,
    pub bytes: u64,
}

#[derive(Debug, Default, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CacheMetrics {
    pub ram_hits: u64,
    pub disk_hits: u64,
    pub misses: u64,
    pub dedup_waits: u64,
    pub by_category: BTreeMap<String, CategoryCacheStats>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CacheStatsDto {
    pub covers_bytes: u64,
    pub covers_count: u64,
    pub thumbs_bytes: u64,
    pub thumbs_count: u64,
    pub icons_bytes: u64,
    pub icons_count: u64,
    pub pages_bytes: u64,
    pub pages_count: u64,
    #[serde(default)]
    pub translations_bytes: u64,
    #[serde(default)]
    pub translations_count: u64,
    pub temp_bytes: u64,
    pub temp_count: u64,
    pub ram_covers_bytes: u64,
    pub ram_thumbs_bytes: u64,
    pub ram_pages_bytes: u64,
    pub metadata_entries: u64,
    pub total_bytes: u64,
    pub metrics: CacheMetrics,
}

pub struct GlobalCacheManager {
    pub root: PathBuf,
    covers_lru: Mutex<RamLru>,
    thumbs_lru: Mutex<RamLru>,
    pages_lru: Mutex<RamLru>,
    metrics: Mutex<CacheMetrics>,
    in_flight: Mutex<HashMap<String, Arc<Notify>>>,
    negative_cache: Mutex<HashMap<String, std::time::Instant>>,
    palette_cache: Mutex<HashMap<String, CoverPaletteDto>>,
    fetch_sem: Arc<Semaphore>,
}

impl GlobalCacheManager {
    pub fn new(data_root: &Path) -> Self {
        let root = data_root.join("cache");
        for sub in ["covers", THUMBS_DIR_NAME, "icons", "pages", "translations", "temp"] {
            let _ = std::fs::create_dir_all(root.join(sub));
        }
        // R21.1 / R23.1: Automatically remove obsolete derived thumbnail caches (`thumbs/`, `thumbs_v2/`)
        // without touching `covers/`, SQLite, or custom covers; thumbs regenerate lazily on demand.
        for legacy in LEGACY_THUMBS_DIRS {
            let legacy_dir = root.join(legacy);
            if legacy_dir.is_dir() {
                let _ = std::fs::remove_dir_all(&legacy_dir);
            }
        }
        let mut by_category = BTreeMap::new();
        for cat in SWR_CATEGORIES {
            by_category.insert(cat.to_string(), CategoryCacheStats::default());
        }
        Self {
            root,
            covers_lru: Mutex::new(RamLru::new(MAX_COVER_RAM_BYTES)),
            thumbs_lru: Mutex::new(RamLru::new(MAX_THUMB_RAM_BYTES)),
            pages_lru: Mutex::new(RamLru::new(MAX_PAGE_RAM_BYTES)),
            metrics: Mutex::new(CacheMetrics {
                by_category,
                ..Default::default()
            }),
            in_flight: Mutex::new(HashMap::new()),
            negative_cache: Mutex::new(HashMap::new()),
            palette_cache: Mutex::new(HashMap::new()),
            fetch_sem: Arc::new(Semaphore::new(MAX_CONCURRENT_FETCHES)),
        }
    }

    pub fn is_negatively_cached(&self, bucket: &str, key: &str) -> bool {
        let fk = format!("{bucket}:{key}");
        if let Ok(mut neg) = self.negative_cache.lock() {
            if let Some(exp) = neg.get(&fk).copied() {
                if std::time::Instant::now() < exp {
                    return true;
                }
                neg.remove(&fk);
            }
        }
        false
    }

    pub fn mark_negative(&self, bucket: &str, key: &str) {
        let fk = format!("{bucket}:{key}");
        if let Ok(mut neg) = self.negative_cache.lock() {
            neg.insert(fk, std::time::Instant::now() + std::time::Duration::from_secs(NEG_CACHE_TTL_SECS));
        }
    }

    pub fn clear_negative(&self, bucket: &str, key: &str) {
        let fk = format!("{bucket}:{key}");
        if let Ok(mut neg) = self.negative_cache.lock() {
            neg.remove(&fk);
        }
    }

    pub fn image_dimensions_header(bytes: &[u8]) -> Option<(u32, u32)> {
        image::ImageReader::new(Cursor::new(bytes))
            .with_guessed_format()
            .ok()?
            .into_dimensions()
            .ok()
    }

    pub fn cover_dimensions(&self, key: &str) -> Option<(u32, u32)> {
        let blob = self.get_sync("covers", key)?;
        Self::image_dimensions_header(&blob.bytes)
    }

    pub fn cover_pixel_area(&self, key: &str) -> Option<u64> {
        let (w, h) = self.cover_dimensions(key)?;
        Some((w as u64) * (h as u64))
    }

    pub fn cover_metadata(&self, bucket: &str, key: &str) -> Option<(u32, u32, usize, String)> {
        let blob = self.get_sync(bucket, key)?;
        let (w, h) = Self::image_dimensions_header(&blob.bytes).unwrap_or((0, 0));
        Some((w, h, blob.bytes.len(), blob.mime))
    }

    /// Saves `bytes` as the original cover ONLY if no higher-resolution cover already exists.
    /// Returns `true` if stored/upgraded, `false` if an equal or higher-resolution cover was preserved.
    pub fn put_cover_if_higher_res(&self, key: &str, mime: &str, bytes: &[u8]) -> Result<bool, String> {
        let new_dims = Self::image_dimensions_header(bytes);
        if let Some((nw, nh)) = new_dims {
            if (nw as u64) * (nh as u64) > MAX_IMAGE_PIXELS {
                return Err(format!("Imagem excede limite seguro de 40 MP ({nw}x{nh})"));
            }
        }
        if let Some((ow, oh)) = self.cover_dimensions(key) {
            let old_area = (ow as u64) * (oh as u64);
            let new_area = new_dims.map(|(w, h)| (w as u64) * (h as u64)).unwrap_or(0);
            if new_area <= old_area {
                return Ok(false);
            }
        }
        self.clear_negative("covers", key);
        self.put_cover_with_thumb(key, mime, bytes)?;
        Ok(true)
    }

    pub fn hash_key(namespace: &str, raw: &str) -> String {
        hex::encode(Sha256::digest(format!("{namespace}\n{}", raw.trim()).as_bytes()))
    }

    fn is_safe_key(key: &str) -> bool {
        !key.is_empty() && key.len() <= 128 && key.bytes().all(|b| b.is_ascii_hexdigit())
    }

    fn dir_for(&self, bucket: &str) -> PathBuf {
        match bucket {
            "covers" => self.root.join("covers"),
            "thumbs" => self.root.join(THUMBS_DIR_NAME),
            "icons" => self.root.join("icons"),
            "pages" => self.root.join("pages"),
            "translations" => self.root.join("translations"),
            _ => self.root.join("temp"),
        }
    }

    fn lru_for(&self, bucket: &str) -> Option<&Mutex<RamLru>> {
        match bucket {
            "pages" => Some(&self.pages_lru),
            "thumbs" => Some(&self.thumbs_lru),
            "covers" | "icons" => Some(&self.covers_lru),
            _ => None,
        }
    }

    pub fn record_category_event(&self, category: &str, hit: bool, revalidated: bool, bytes: u64) {
        if let Ok(mut met) = self.metrics.lock() {
            let entry = met
                .by_category
                .entry(category.to_string())
                .or_default();
            if hit {
                entry.hits += 1;
            } else {
                entry.misses += 1;
            }
            if revalidated {
                entry.revalidations += 1;
            }
            if bytes > 0 {
                entry.bytes = entry.bytes.saturating_add(bytes);
            }
        }
    }

    pub fn has_key(&self, bucket: &str, key: &str) -> bool {
        if !Self::is_safe_key(key) {
            return false;
        }
        if let Some(m) = self.lru_for(bucket) {
            if let Ok(g) = m.lock() {
                if g.map.contains_key(key) {
                    return true;
                }
            }
        }
        self.dir_for(bucket).join(format!("{key}.bin")).is_file()
    }

    pub fn get_sync(&self, bucket: &str, key: &str) -> Option<CachedBlob> {
        if !Self::is_safe_key(key) {
            return None;
        }
        if let Some(m) = self.lru_for(bucket) {
            if let Ok(mut g) = m.lock() {
                if let Some(hit) = g.get(key) {
                    if let Ok(mut met) = self.metrics.lock() {
                        met.ram_hits += 1;
                        let e = met.by_category.entry(bucket.to_string()).or_default();
                        e.hits += 1;
                    }
                    return Some(hit);
                }
            }
        }
        let dir = self.dir_for(bucket);
        let data_path = dir.join(format!("{key}.bin"));
        let mime_path = dir.join(format!("{key}.mime"));
        let bytes = std::fs::read(&data_path).ok()?;
        if bytes.is_empty() {
            return None;
        }
        let mime = std::fs::read_to_string(&mime_path)
            .ok()
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| detect_image_mime(&bytes).to_string());
        let blob = CachedBlob { mime, bytes };
        if let Some(m) = self.lru_for(bucket) {
            if let Ok(mut g) = m.lock() {
                g.insert(key.to_string(), blob.clone());
            }
        }
        if let Ok(mut met) = self.metrics.lock() {
            met.disk_hits += 1;
            let e = met.by_category.entry(bucket.to_string()).or_default();
            e.hits += 1;
        }
        Some(blob)
    }

    pub fn put_sync(&self, bucket: &str, key: &str, mime: &str, bytes: &[u8]) -> Result<(), String> {
        if !Self::is_safe_key(key) {
            return Err("Chave de cache inválida".into());
        }
        if bytes.is_empty() || bytes.len() > MAX_ITEM_BYTES {
            return Err("Tamanho de item fora do limite de cache".into());
        }
        let resolved_mime = if mime.trim().is_empty() || mime == "application/octet-stream" {
            detect_image_mime(bytes).to_string()
        } else {
            mime.trim().to_string()
        };
        let dir = self.dir_for(bucket);
        std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
        let data_path = dir.join(format!("{key}.bin"));
        let mime_path = dir.join(format!("{key}.mime"));
        let tmp_path = dir.join(format!("{key}.{}.tmp", std::process::id()));
        std::fs::write(&tmp_path, bytes).map_err(|e| e.to_string())?;
        std::fs::rename(&tmp_path, &data_path).map_err(|e| {
            let _ = std::fs::remove_file(&tmp_path);
            e.to_string()
        })?;
        let _ = std::fs::write(&mime_path, resolved_mime.as_bytes());

        if let Some(m) = self.lru_for(bucket) {
            if let Ok(mut g) = m.lock() {
                g.insert(
                    key.to_string(),
                    CachedBlob {
                        mime: resolved_mime,
                        bytes: bytes.to_vec(),
                    },
                );
            }
        }
        if let Ok(mut met) = self.metrics.lock() {
            let e = met.by_category.entry(bucket.to_string()).or_default();
            e.bytes = e.bytes.saturating_add(bytes.len() as u64);
        }
        Ok(())
    }

    /// Persists full cover image in `covers/` and generates a downscaled <=640px Lanczos3 thumbnail in `thumbs_v2/`.
    pub fn put_cover_with_thumb(&self, key: &str, mime: &str, bytes: &[u8]) -> Result<(), String> {
        self.put_sync("covers", key, mime, bytes)?;
        let (thumb_mime, thumb_bytes) = make_thumbnail(bytes, mime, THUMB_MAX_WIDTH);
        let _ = self.put_sync("thumbs", key, &thumb_mime, &thumb_bytes);
        Ok(())
    }

    /// Ensures a thumbnail exists for an already-cached cover key.
    #[allow(dead_code)]
    pub fn ensure_thumb_for_key(&self, key: &str) -> bool {
        if self.has_key("thumbs", key) {
            return true;
        }
        if let Some(full) = self.get_sync("covers", key) {
            let (tm, tb) = make_thumbnail(&full.bytes, &full.mime, THUMB_MAX_WIDTH);
            return self.put_sync("thumbs", key, &tm, &tb).is_ok();
        }
        false
    }

    /// Returns a cached thumbnail for `key`, generating and persisting it lazily
    /// from `covers/` on first `noxthumb://` request without blocking `list_library`.
    pub fn get_or_make_thumb_sync(&self, key: &str) -> Option<CachedBlob> {
        if !Self::is_safe_key(key) {
            return None;
        }
        if let Some(blob) = self.get_sync("thumbs", key) {
            return Some(blob);
        }
        let full = self.get_sync("covers", key)?;
        let (tm, tb) = make_thumbnail(&full.bytes, &full.mime, THUMB_MAX_WIDTH);
        let _ = self.put_sync("thumbs", key, &tm, &tb);
        Some(CachedBlob {
            mime: tm,
            bytes: tb,
        })
    }

    /// Saves a `data:<mime>;base64,...` URI into the covers+thumbs cache and returns `noxcover://<key>`.
    pub fn offload_data_uri_cover(&self, raw: &str) -> Option<String> {
        let trimmed = raw.trim();
        if !trimmed.starts_with("data:") {
            return None;
        }
        let (meta, b64) = trimmed.split_once(',')?;
        let mime = meta
            .trim_start_matches("data:")
            .split(';')
            .next()
            .unwrap_or("image/jpeg")
            .trim();
        let bytes = B64.decode(b64.trim()).ok()?;
        if bytes.is_empty() {
            return None;
        }
        let key = hex::encode(Sha256::digest(&bytes));
        self.put_cover_with_thumb(&key, mime, &bytes).ok()?;
        Some(format!("noxcover://{key}"))
    }

    /// Runs `fetcher` with singleflight deduplication and bounded concurrency (max 6).
    pub async fn get_or_fetch<F, Fut>(
        &self,
        bucket: &str,
        key: &str,
        fetcher: F,
    ) -> Result<CachedBlob, String>
    where
        F: FnOnce() -> Fut,
        Fut: std::future::Future<Output = Result<CachedBlob, String>>,
    {
        if let Some(hit) = self.get_sync(bucket, key) {
            return Ok(hit);
        }
        if self.is_negatively_cached(bucket, key) {
            return Err("Recurso temporariamente indisponível (cache negativo 5m)".into());
        }
        let flight_key = format!("{bucket}:{key}");
        let (notify, is_leader) = {
            let mut map = self.in_flight.lock().map_err(|_| "Cache lock poisoned")?;
            if let Some(existing) = map.get(&flight_key) {
                (existing.clone(), false)
            } else {
                let n = Arc::new(Notify::new());
                map.insert(flight_key.clone(), n.clone());
                (n, true)
            }
        };

        if !is_leader {
            if let Ok(mut met) = self.metrics.lock() {
                met.dedup_waits += 1;
            }
            notify.notified().await;
            if let Some(hit) = self.get_sync(bucket, key) {
                return Ok(hit);
            }
            return Err("Falha ao buscar recurso em cache compartilhado".into());
        }

        if let Ok(mut met) = self.metrics.lock() {
            met.misses += 1;
            let e = met.by_category.entry(bucket.to_string()).or_default();
            e.misses += 1;
        }

        let result = async {
            let _permit = self
                .fetch_sem
                .acquire()
                .await
                .map_err(|_| "Semáforo de cache encerrado".to_string())?;
            if let Some(hit) = self.get_sync(bucket, key) {
                return Ok(hit);
            }
            let blob = match fetcher().await {
                Ok(b) => {
                    self.clear_negative(bucket, key);
                    b
                }
                Err(e) => {
                    if e.contains("HTTP 404") || e.contains("HTTP 410") {
                        self.mark_negative(bucket, key);
                    }
                    return Err(e);
                }
            };
            if bucket == "covers" {
                if blob.bytes.is_empty() || blob.bytes.len() > MAX_ITEM_BYTES {
                    return Err("Imagem de capa vazia ou excede limite de tamanho".into());
                }
                self.put_sync("covers", key, &blob.mime, &blob.bytes)
                    .map_err(|e| format!("Falha persistindo capa: {e}"))?;
                let root = self.root.clone();
                let key_bg = key.to_string();
                let mime_bg = blob.mime.clone();
                let bytes_bg = blob.bytes.clone();
                tokio::task::spawn_blocking(move || {
                    let (thumb_mime, thumb_bytes) = make_thumbnail(&bytes_bg, &mime_bg, THUMB_MAX_WIDTH);
                    let dir = root.join(THUMBS_DIR_NAME);
                    if std::fs::create_dir_all(&dir).is_ok() {
                        let data_path = dir.join(format!("{key_bg}.bin"));
                        let mime_path = dir.join(format!("{key_bg}.mime"));
                        let tmp_path = dir.join(format!("{key_bg}.{}.thumb.tmp", std::process::id()));
                        if std::fs::write(&tmp_path, &thumb_bytes).is_ok() {
                            if std::fs::rename(&tmp_path, &data_path).is_ok() {
                                let _ = std::fs::write(&mime_path, thumb_mime.as_bytes());
                            } else {
                                let _ = std::fs::remove_file(&tmp_path);
                            }
                        }
                    }
                });
            } else {
                let _ = self.put_sync(bucket, key, &blob.mime, &blob.bytes);
            }
            Ok(blob)
        }
        .await;

        if let Ok(mut map) = self.in_flight.lock() {
            map.remove(&flight_key);
        }
        notify.notify_waiters();
        result
    }

    pub fn stats(&self, metadata_entries: u64) -> CacheStatsDto {
        let (covers_bytes, covers_count) = dir_usage(&self.root.join("covers"));
        let (thumbs_bytes, thumbs_count) = dir_usage(&self.root.join(THUMBS_DIR_NAME));
        let (icons_bytes, icons_count) = dir_usage(&self.root.join("icons"));
        let (pages_bytes, pages_count) = dir_usage(&self.root.join("pages"));
        let (translations_bytes, translations_count) = dir_usage(&self.root.join("translations"));
        let (temp_bytes, temp_count) = dir_usage(&self.root.join("temp"));
        let ram_covers_bytes = self.covers_lru.lock().map(|g| g.total_bytes as u64).unwrap_or(0);
        let ram_thumbs_bytes = self.thumbs_lru.lock().map(|g| g.total_bytes as u64).unwrap_or(0);
        let ram_pages_bytes = self.pages_lru.lock().map(|g| g.total_bytes as u64).unwrap_or(0);
        let mut metrics = self.metrics.lock().map(|g| g.clone()).unwrap_or_default();
        if let Some(c) = metrics.by_category.get_mut("covers") {
            c.bytes = covers_bytes;
        }
        if let Some(c) = metrics.by_category.get_mut("thumbs") {
            c.bytes = thumbs_bytes;
        }
        if let Some(c) = metrics.by_category.get_mut("icons") {
            c.bytes = icons_bytes;
        }
        if let Some(c) = metrics.by_category.get_mut("pages") {
            c.bytes = pages_bytes;
        }
        if let Some(c) = metrics.by_category.get_mut("translations") {
            c.bytes = translations_bytes;
        }
        CacheStatsDto {
            covers_bytes,
            covers_count,
            thumbs_bytes,
            thumbs_count,
            icons_bytes,
            icons_count,
            pages_bytes,
            pages_count,
            translations_bytes,
            translations_count,
            temp_bytes,
            temp_count,
            ram_covers_bytes,
            ram_thumbs_bytes,
            ram_pages_bytes,
            metadata_entries,
            total_bytes: covers_bytes + thumbs_bytes + icons_bytes + pages_bytes + translations_bytes + temp_bytes,
            metrics,
        }
    }

    pub fn clear_category(&self, category: &str) -> u64 {
        let mut freed = 0u64;
        let targets: Vec<&str> = match category {
            "covers" => vec!["covers", "thumbs"],
            "thumbs" => vec!["thumbs"],
            "icons" => vec!["icons"],
            "pages" => vec!["pages"],
            "translations" => vec!["translations"],
            "temp" => vec!["temp"],
            "all" | "all_cache" => vec!["covers", "thumbs", "icons", "pages", "translations", "temp"],
            _ => vec![],
        };
        for sub in targets {
            let dir = self.dir_for(sub);
            if let Ok(rd) = std::fs::read_dir(&dir) {
                for ent in rd.flatten() {
                    let p = ent.path();
                    if p.is_file() {
                        freed += ent.metadata().map(|m| m.len()).unwrap_or(0);
                        let _ = std::fs::remove_file(p);
                    }
                }
            }
            if sub == "covers" || sub == "icons" {
                if let Ok(mut g) = self.covers_lru.lock() {
                    g.clear();
                }
            } else if sub == "thumbs" {
                for legacy in LEGACY_THUMBS_DIRS {
                    let lp = self.root.join(legacy);
                    if lp.is_dir() {
                        let _ = std::fs::remove_dir_all(&lp);
                    }
                }
                if let Ok(mut g) = self.thumbs_lru.lock() {
                    g.clear();
                }
            } else if sub == "pages" {
                if let Ok(mut g) = self.pages_lru.lock() {
                    g.clear();
                }
            }
        }
        freed
    }

    /// Drops in-memory decoded blobs (RAM LRUs) without deleting on-disk cached covers/pages.
    pub fn trim_ram_caches(&self) -> u64 {
        let mut freed = 0u64;
        for lru in [&self.covers_lru, &self.thumbs_lru, &self.pages_lru] {
            if let Ok(mut g) = lru.lock() {
                freed += g.total_bytes as u64;
                g.clear();
            }
        }
        freed
    }

    pub fn apply_ram_budgets(&self, covers_mb: u64, thumbs_mb: u64, pages_mb: u64) {
        if let Ok(mut g) = self.covers_lru.lock() {
            g.set_max_bytes((covers_mb as usize) * 1024 * 1024);
        }
        if let Ok(mut g) = self.thumbs_lru.lock() {
            g.set_max_bytes((thumbs_mb as usize) * 1024 * 1024);
        }
        if let Ok(mut g) = self.pages_lru.lock() {
            g.set_max_bytes((pages_mb as usize) * 1024 * 1024);
        }
    }

    pub fn extract_cover_palette(&self, key_or_url: &str) -> CoverPaletteDto {
        let raw = key_or_url.trim();
        if raw.is_empty() {
            return CoverPaletteDto::default();
        }
        let key = extract_cache_key_from_ref(raw);
        if let Ok(g) = self.palette_cache.lock() {
            if let Some(hit) = g.get(&key) {
                let mut out = hit.clone();
                out.cached = true;
                return out;
            }
        }
        let blob = if Self::is_safe_key(&key) {
            self.get_sync("covers", &key)
                .or_else(|| self.get_sync("thumbs", &key))
        } else {
            None
        };
        let Some(blob) = blob else {
            return CoverPaletteDto::default();
        };
        let dto = extract_palette_from_bytes(&blob.bytes).unwrap_or_default();
        if let Ok(mut g) = self.palette_cache.lock() {
            if g.len() >= 256 {
                g.clear();
            }
            g.insert(key, dto.clone());
        }
        dto
    }
}

fn extract_cache_key_from_ref(raw: &str) -> String {
    let trimmed = raw.trim();
    for prefix in [
        "http://noxcover.localhost/",
        "https://noxcover.localhost/",
        "http://noxthumb.localhost/",
        "https://noxthumb.localhost/",
        "noxcover://localhost/",
        "noxthumb://localhost/",
        "noxcover://",
        "noxthumb://",
    ] {
        if let Some(rest) = trimmed.strip_prefix(prefix) {
            return rest.split(['?', '#']).next().unwrap_or(rest).to_string();
        }
    }
    if trimmed.starts_with("http://") || trimmed.starts_with("https://") {
        let without_q = trimmed.split('#').next().unwrap_or(trimmed);
        if let Some(pos) = without_q.rfind("/cover/") {
            return without_q[pos + 7..].split('?').next().unwrap_or("").to_string();
        }
        if let Some(pos) = without_q.rfind("/thumb/") {
            return without_q[pos + 7..].split('?').next().unwrap_or("").to_string();
        }
    }
    trimmed.to_string()
}

fn rgb_to_hsl(r: u8, g: u8, b: u8) -> (f32, f32, f32) {
    let rf = r as f32 / 255.0;
    let gf = g as f32 / 255.0;
    let bf = b as f32 / 255.0;
    let max = rf.max(gf).max(bf);
    let min = rf.min(gf).min(bf);
    let l = (max + min) / 2.0;
    let d = max - min;
    if d < 1e-5 {
        return (0.0, 0.0, l);
    }
    let s = if l > 0.5 { d / (2.0 - max - min) } else { d / (max + min) };
    let h = if (max - rf).abs() < 1e-5 {
        ((gf - bf) / d + if gf < bf { 6.0 } else { 0.0 }) / 6.0
    } else if (max - gf).abs() < 1e-5 {
        ((bf - rf) / d + 2.0) / 6.0
    } else {
        ((rf - gf) / d + 4.0) / 6.0
    };
    (h, s, l)
}

fn hsl_to_rgb(h: f32, s: f32, l: f32) -> (u8, u8, u8) {
    if s < 1e-5 {
        let v = (l * 255.0).round().clamp(0.0, 255.0) as u8;
        return (v, v, v);
    }
    let q = if l < 0.5 { l * (1.0 + s) } else { l + s - l * s };
    let p = 2.0 * l - q;
    let hue = |mut t: f32| {
        if t < 0.0 { t += 1.0; }
        if t > 1.0 { t -= 1.0; }
        if t < 1.0 / 6.0 { p + (q - p) * 6.0 * t }
        else if t < 1.0 / 2.0 { q }
        else if t < 2.0 / 3.0 { p + (q - p) * (2.0 / 3.0 - t) * 6.0 }
        else { p }
    };
    (
        (hue(h + 1.0 / 3.0) * 255.0).round().clamp(0.0, 255.0) as u8,
        (hue(h) * 255.0).round().clamp(0.0, 255.0) as u8,
        (hue(h - 1.0 / 3.0) * 255.0).round().clamp(0.0, 255.0) as u8,
    )
}

pub fn extract_palette_from_bytes(bytes: &[u8]) -> Option<CoverPaletteDto> {
    let img = image::load_from_memory(bytes).ok()?;
    let small = img.resize_exact(32, 48, FilterType::Triangle).to_rgba8();
    let mut r_sum = 0.0f64;
    let mut g_sum = 0.0f64;
    let mut b_sum = 0.0f64;
    let mut w_sum = 0.0f64;
    let mut sec_r = 0.0f64;
    let mut sec_g = 0.0f64;
    let mut sec_b = 0.0f64;
    let mut sec_w = 0.0f64;
    for px in small.pixels() {
        if px[3] < 128 {
            continue;
        }
        let (_h, s, l) = rgb_to_hsl(px[0], px[1], px[2]);
        let lum_w = if (0.14..=0.86).contains(&l) { 1.0 } else { 0.12 };
        let w = (0.2 + s as f64 * 1.8) * lum_w;
        r_sum += px[0] as f64 * w;
        g_sum += px[1] as f64 * w;
        b_sum += px[2] as f64 * w;
        w_sum += w;
        if s >= 0.35 && (0.25..=0.78).contains(&l) {
            sec_r += px[0] as f64 * s as f64;
            sec_g += px[1] as f64 * s as f64;
            sec_b += px[2] as f64 * s as f64;
            sec_w += s as f64;
        }
    }
    if w_sum <= 0.0 {
        return Some(CoverPaletteDto::default());
    }
    let avg_r = (r_sum / w_sum).round().clamp(0.0, 255.0) as u8;
    let avg_g = (g_sum / w_sum).round().clamp(0.0, 255.0) as u8;
    let avg_b = (b_sum / w_sum).round().clamp(0.0, 255.0) as u8;
    let (h, s, l) = rgb_to_hsl(avg_r, avg_g, avg_b);
    let (pr, pg, pb) = hsl_to_rgb(h, s.clamp(0.22, 0.72), l.clamp(0.42, 0.62));
    let (sr, sg, sb) = if sec_w > 0.0 {
        let (sh, ss, sl) = rgb_to_hsl(
            (sec_r / sec_w).round().clamp(0.0, 255.0) as u8,
            (sec_g / sec_w).round().clamp(0.0, 255.0) as u8,
            (sec_b / sec_w).round().clamp(0.0, 255.0) as u8,
        );
        hsl_to_rgb((sh + 0.08).fract(), ss.clamp(0.35, 0.85), sl.clamp(0.52, 0.72))
    } else {
        (251, 191, 36)
    };
    Some(CoverPaletteDto {
        primary_hex: format!("#{pr:02X}{pg:02X}{pb:02X}"),
        secondary_hex: format!("#{sr:02X}{sg:02X}{sb:02X}"),
        glow_rgb: format!("{pr}, {pg}, {pb}"),
        secondary_rgb: format!("{sr}, {sg}, {sb}"),
        contrast_safe: true,
        cached: false,
    })
}

pub fn read_system_ram_mb() -> (u64, u64) {
    #[cfg(target_os = "linux")]
    {
        if let Ok(txt) = std::fs::read_to_string("/proc/meminfo") {
            let mut total_kb = 0u64;
            let mut avail_kb = 0u64;
            for line in txt.lines() {
                if let Some(rest) = line.strip_prefix("MemTotal:") {
                    total_kb = rest.split_whitespace().next().and_then(|s| s.parse().ok()).unwrap_or(0);
                } else if let Some(rest) = line.strip_prefix("MemAvailable:") {
                    avail_kb = rest.split_whitespace().next().and_then(|s| s.parse().ok()).unwrap_or(0);
                }
            }
            if total_kb > 0 {
                return (total_kb / 1024, avail_kb / 1024);
            }
        }
    }
    (8192, 4096)
}

pub fn compute_smart_cache_status(mode: &str, data_saver: bool, total_ram_mb: u64, avail_ram_mb: u64, cpu_cores: usize) -> NoxSmartCacheStatusDto {
    let norm = match mode.trim().to_ascii_lowercase().as_str() {
        "eco" | "lite" => "eco",
        "balanced" => "balanced",
        "performance" | "high" => "performance",
        _ => "auto",
    };
    let effective_tier = if norm == "auto" {
        if total_ram_mb <= 6144 || avail_ram_mb <= 1536 || cpu_cores <= 2 {
            "eco"
        } else if total_ram_mb >= 16384 && avail_ram_mb >= 5120 && cpu_cores >= 6 {
            "performance"
        } else {
            "balanced"
        }
    } else {
        norm
    };
    let (cov, thm, pg, mut conc, mut pref, lite) = match effective_tier {
        "eco" => (24u64, 12u64, 48u64, 3usize, 2usize, true),
        "performance" => (96, 48, 192, 10, 6, false),
        _ => (64, 32, 128, 6, 4, false),
    };
    if data_saver {
        conc = conc.min(3);
        pref = pref.min(2);
    }
    NoxSmartCacheStatusDto {
        mode: norm.to_string(),
        effective_tier: effective_tier.to_string(),
        total_ram_mb,
        available_ram_mb: avail_ram_mb,
        cpu_cores,
        data_saver,
        cover_ram_budget_mb: cov,
        thumb_ram_budget_mb: thm,
        page_ram_budget_mb: pg,
        recommended_concurrency: conc,
        recommended_prefetch_pages: pref,
        recommended_effects_lite: lite,
    }
}

fn is_animated_gif(bytes: &[u8]) -> bool {
    if bytes.len() < 14 || (&bytes[0..6] != b"GIF87a" && &bytes[0..6] != b"GIF89a") {
        return false;
    }
    let packed = bytes[10];
    let mut pos = 13usize;
    if packed & 0x80 != 0 {
        let gct_size = 3 * (1usize << ((packed & 0x07) + 1));
        pos = pos.saturating_add(gct_size);
    }
    let mut image_frames = 0usize;
    while pos < bytes.len() {
        match bytes[pos] {
            0x2C => {
                // Image Descriptor
                image_frames += 1;
                if image_frames > 1 {
                    return true;
                }
                if pos + 10 > bytes.len() {
                    break;
                }
                let local_packed = bytes[pos + 9];
                pos += 10;
                if local_packed & 0x80 != 0 {
                    pos = pos.saturating_add(3 * (1usize << ((local_packed & 0x07) + 1)));
                }
                if pos >= bytes.len() {
                    break;
                }
                pos += 1; // LZW min code size
                while pos < bytes.len() {
                    let sub_len = bytes[pos] as usize;
                    pos += 1;
                    if sub_len == 0 {
                        break;
                    }
                    pos = pos.saturating_add(sub_len);
                }
            }
            0x21 => {
                // Extension block
                pos += 2;
                while pos < bytes.len() {
                    let sub_len = bytes[pos] as usize;
                    pos += 1;
                    if sub_len == 0 {
                        break;
                    }
                    pos = pos.saturating_add(sub_len);
                }
            }
            0x3B => break,
            _ => break,
        }
    }
    false
}

fn is_animated_webp(bytes: &[u8]) -> bool {
    if bytes.len() < 16 || &bytes[0..4] != b"RIFF" || &bytes[8..12] != b"WEBP" {
        return false;
    }
    let mut pos = 12usize;
    while pos + 8 <= bytes.len() {
        let fourcc = &bytes[pos..pos + 4];
        let size = u32::from_le_bytes([bytes[pos + 4], bytes[pos + 5], bytes[pos + 6], bytes[pos + 7]]) as usize;
        if fourcc == b"ANIM" || fourcc == b"ANMF" {
            return true;
        }
        if fourcc == b"VP8X" && pos + 9 <= bytes.len() && (bytes[pos + 8] & 0x02) != 0 {
            return true;
        }
        let padded = size.saturating_add(size & 1);
        pos = pos.saturating_add(8).saturating_add(padded);
    }
    false
}

pub fn is_animated_image(bytes: &[u8]) -> bool {
    is_animated_gif(bytes) || is_animated_webp(bytes)
}

pub fn has_embedded_icc_profile(bytes: &[u8]) -> bool {
    // JPEG APP2 ICC_PROFILE\0
    if bytes.len() >= 4 && bytes[0] == 0xFF && bytes[1] == 0xD8 {
        let mut pos = 2usize;
        while pos + 4 <= bytes.len() {
            if bytes[pos] != 0xFF {
                break;
            }
            let marker = bytes[pos + 1];
            if marker == 0xDA || marker == 0xD9 {
                break;
            }
            if marker == 0x00 || (0xD0..=0xD7).contains(&marker) || marker == 0x01 {
                pos += 2;
                continue;
            }
            let seg_len = u16::from_be_bytes([bytes[pos + 2], bytes[pos + 3]]) as usize;
            if seg_len < 2 || pos + 2 + seg_len > bytes.len() {
                break;
            }
            if (marker == 0xE2 && seg_len >= 14 && &bytes[pos + 4..pos + 16] == b"ICC_PROFILE\0")
                || (marker == 0xEE && seg_len >= 7 && &bytes[pos + 4..pos + 9] == b"Adobe")
            {
                return true;
            }
            pos += 2 + seg_len;
        }
        return false;
    }
    // PNG color-management chunks (`iCCP`, `cICP`, `cHRM`, `gAMA`, `sRGB`)
    if bytes.len() >= 8 && &bytes[0..8] == b"\x89PNG\r\n\x1a\n" {
        let mut pos = 8usize;
        while pos + 8 <= bytes.len() {
            let chunk_len = u32::from_be_bytes([bytes[pos], bytes[pos + 1], bytes[pos + 2], bytes[pos + 3]]) as usize;
            let ctype = &bytes[pos + 4..pos + 8];
            if matches!(ctype, b"iCCP" | b"cICP" | b"cHRM" | b"gAMA" | b"sRGB") {
                return true;
            }
            if ctype == b"IDAT" || ctype == b"IEND" {
                break;
            }
            pos = pos.saturating_add(12).saturating_add(chunk_len);
        }
        return false;
    }
    // WebP ICCP chunk
    if bytes.len() >= 16 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        let mut pos = 12usize;
        while pos + 8 <= bytes.len() {
            let fourcc = &bytes[pos..pos + 4];
            let size = u32::from_le_bytes([bytes[pos + 4], bytes[pos + 5], bytes[pos + 6], bytes[pos + 7]]) as usize;
            if fourcc == b"ICCP" {
                return true;
            }
            let padded = size.saturating_add(size & 1);
            pos = pos.saturating_add(8).saturating_add(padded);
        }
    }
    false
}

fn has_non_default_exif_orientation(bytes: &[u8]) -> bool {
    // JPEG APP1 Exif\0\0 TIFF Orientation tag (0x0112) != 1
    if bytes.len() < 16 || bytes[0] != 0xFF || bytes[1] != 0xD8 {
        return false;
    }
    let mut pos = 2usize;
    while pos + 4 <= bytes.len() {
        if bytes[pos] != 0xFF {
            break;
        }
        let marker = bytes[pos + 1];
        if marker == 0xDA || marker == 0xD9 {
            break;
        }
        let seg_len = u16::from_be_bytes([bytes[pos + 2], bytes[pos + 3]]) as usize;
        if seg_len < 2 || pos + 2 + seg_len > bytes.len() {
            break;
        }
        if marker == 0xE1 && seg_len >= 16 && &bytes[pos + 4..pos + 10] == b"Exif\0\0" {
            let tiff = &bytes[pos + 10..pos + 2 + seg_len];
            if tiff.len() >= 10 {
                let le = &tiff[0..2] == b"II";
                let be = &tiff[0..2] == b"MM";
                if le || be {
                    let read_u16 = |off: usize| -> u16 {
                        if le { u16::from_le_bytes([tiff[off], tiff[off + 1]]) } else { u16::from_be_bytes([tiff[off], tiff[off + 1]]) }
                    };
                    let read_u32 = |off: usize| -> u32 {
                        if le { u32::from_le_bytes([tiff[off], tiff[off + 1], tiff[off + 2], tiff[off + 3]]) } else { u32::from_be_bytes([tiff[off], tiff[off + 1], tiff[off + 2], tiff[off + 3]]) }
                    };
                    let ifd_off = read_u32(4) as usize;
                    if ifd_off + 2 <= tiff.len() {
                        let count = read_u16(ifd_off) as usize;
                        for i in 0..count {
                            let e = ifd_off + 2 + i * 12;
                            if e + 12 > tiff.len() {
                                break;
                            }
                            let tag = read_u16(e);
                            if tag == 0x0112 {
                                let orient = read_u16(e + 8);
                                return orient > 1 && orient <= 8;
                            }
                        }
                    }
                }
            }
        }
        pos += 2 + seg_len;
    }
    false
}

fn make_thumbnail(bytes: &[u8], fallback_mime: &str, max_width: u32) -> (String, Vec<u8>) {
    let resolved_fallback = if fallback_mime.trim().is_empty()
        || fallback_mime == "application/octet-stream"
    {
        detect_image_mime(bytes).to_string()
    } else {
        fallback_mime.to_string()
    };
    // R21.1: Never flatten animated GIF/WebP or re-encode AVIF covers.
    if is_animated_image(bytes) || detect_image_mime(bytes) == "image/avif" {
        return (resolved_fallback, bytes.to_vec());
    }
    let Ok(dims) = image::ImageReader::new(Cursor::new(bytes))
        .with_guessed_format()
        .and_then(|r| r.into_dimensions().map_err(|e| std::io::Error::new(std::io::ErrorKind::InvalidData, e)))
    else {
        return (resolved_fallback, bytes.to_vec());
    };
    if (dims.0 as u64) * (dims.1 as u64) > MAX_IMAGE_PIXELS || dims.0 <= THUMB_SKIP_REENCODE_MAX_WIDTH.max(max_width) {
        return (resolved_fallback, bytes.to_vec());
    }
    // R21.1 / R23.1: Always preserve embedded color profiles (ICC/cICP/cHRM/gAMA/sRGB/Adobe APP14) and non-default
    // EXIF orientation verbatim (up to MAX_ITEM_BYTES) so WebKit/WebView2 applies exact color management and rotation.
    if (has_embedded_icc_profile(bytes) || has_non_default_exif_orientation(bytes))
        && bytes.len() <= MAX_ITEM_BYTES
    {
        return (resolved_fallback, bytes.to_vec());
    }
    let Ok(img) = image::load_from_memory(bytes) else {
        return (resolved_fallback, bytes.to_vec());
    };
    if img.width() <= max_width {
        return (resolved_fallback, bytes.to_vec());
    }
    let has_alpha = img.color().has_alpha();
    // Preserve exact target width (e.g. 1200x3000 -> 960x2400) with Lanczos3 and zero color filters.
    let target_h = ((img.height() as u64 * max_width as u64) / img.width().max(1) as u64)
        .max(1)
        .min(4096) as u32;
    let resized = img.resize(max_width, target_h, FilterType::Lanczos3);
    if has_alpha {
        let mut out = Cursor::new(Vec::new());
        if resized.write_to(&mut out, ImageFormat::Png).is_ok() {
            return ("image/png".to_string(), out.into_inner());
        }
        return (resolved_fallback, bytes.to_vec());
    }
    let rgb = resized.to_rgb8();
    let mut out = Vec::new();
    let mut encoder = JpegEncoder::new_with_quality(&mut out, THUMB_JPEG_QUALITY);
    if encoder
        .encode(rgb.as_raw(), rgb.width(), rgb.height(), ExtendedColorType::Rgb8)
        .is_ok()
    {
        ("image/jpeg".to_string(), out)
    } else {
        (resolved_fallback, bytes.to_vec())
    }
}

fn dir_usage(dir: &Path) -> (u64, u64) {
    let mut bytes = 0u64;
    let mut count = 0u64;
    if let Ok(rd) = std::fs::read_dir(dir) {
        for ent in rd.flatten() {
            let p = ent.path();
            if p.is_file() {
                bytes += ent.metadata().map(|m| m.len()).unwrap_or(0);
                if p.extension().and_then(|e| e.to_str()) == Some("bin") {
                    count += 1;
                }
            }
        }
    }
    (bytes, count)
}

pub fn validate_cover_payload(bytes: &[u8]) -> Result<&'static str, String> {
    if bytes.len() < 32 || bytes.len() > 20 * 1024 * 1024 {
        return Err(format!("invalid_size:{} bytes", bytes.len()));
    }
    let head = String::from_utf8_lossy(&bytes[..bytes.len().min(96)]).to_ascii_lowercase();
    if head.contains("<!doctype") || head.contains("<html") {
        return Err("html_payload".into());
    }
    let detected = detect_image_mime(bytes);
    if detected == "application/octet-stream" {
        return Err("unsupported_mime".into());
    }
    if detected != "image/avif" {
        if GlobalCacheManager::image_dimensions_header(bytes).is_none() {
            return Err("invalid_header_dims".into());
        }
        if !is_animated_image(bytes) && image::load_from_memory(bytes).is_err() {
            return Err("decode_failed".into());
        }
    }
    Ok(detected)
}

pub fn detect_image_mime(bytes: &[u8]) -> &'static str {
    if bytes.len() >= 3 && bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF {
        "image/jpeg"
    } else if bytes.len() >= 8 && &bytes[0..8] == b"\x89PNG\r\n\x1a\n" {
        "image/png"
    } else if bytes.len() >= 6 && (&bytes[0..6] == b"GIF87a" || &bytes[0..6] == b"GIF89a") {
        "image/gif"
    } else if bytes.len() >= 12 && &bytes[0..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        "image/webp"
    } else if bytes.len() >= 12 && &bytes[4..8] == b"ftyp" {
        let brand = &bytes[8..12];
        if brand == b"avif" || brand == b"avis" || brand == b"mif1" || brand == b"msf1" {
            "image/avif"
        } else {
            "application/octet-stream"
        }
    } else {
        "application/octet-stream"
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{Rgb, RgbImage};
    use tempfile::TempDir;

    #[tokio::test]
    async fn singleflight_deduplicates_and_selective_clear_works() {
        let tmp = TempDir::new().unwrap();
        let cache = Arc::new(GlobalCacheManager::new(tmp.path()));
        let key = GlobalCacheManager::hash_key("src", "https://example.com/cover.png");
        let calls = Arc::new(std::sync::atomic::AtomicUsize::new(0));

        let mut handles = Vec::new();
        for _ in 0..8 {
            let c = cache.clone();
            let k = key.clone();
            let cnt = calls.clone();
            handles.push(tokio::spawn(async move {
                c.get_or_fetch("covers", &k, || async move {
                    cnt.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                    tokio::time::sleep(std::time::Duration::from_millis(20)).await;
                    Ok(CachedBlob {
                        mime: "image/png".into(),
                        bytes: vec![0x89, b'P', b'N', b'G', b'\r', b'\n', 0x1a, b'\n', 1, 2, 3],
                    })
                })
                .await
                .unwrap()
            }));
        }
        for h in handles {
            let b = h.await.unwrap();
            assert_eq!(b.mime, "image/png");
        }
        assert_eq!(calls.load(std::sync::atomic::Ordering::SeqCst), 1);

        let st = cache.stats(3);
        assert_eq!(st.covers_count, 1);
        assert_eq!(st.metadata_entries, 3);
        assert_eq!(st.metrics.by_category.len(), 17);
        assert!(st.metrics.by_category.contains_key("translations"));
        assert!(cache.clear_category("covers") > 0);
        assert_eq!(cache.stats(3).covers_count, 0);
    }

    #[test]
    fn put_cover_with_thumb_downscales_to_720px_in_thumbs_v2_and_tracks_swr_categories() {
        let tmp = TempDir::new().unwrap();
        let cache = GlobalCacheManager::new(tmp.path());
        let mut buf = Cursor::new(Vec::new());
        let img = RgbImage::from_fn(1600, 2400, |x, y| Rgb([(x % 255) as u8, (y % 255) as u8, 120]));
        img.write_to(&mut buf, ImageFormat::Png).unwrap();
        let raw = buf.into_inner();
        let key = GlobalCacheManager::hash_key("src", "big_cover");
        cache.put_cover_with_thumb(&key, "image/png", &raw).unwrap();
        let thumb = cache.get_sync("thumbs", &key).unwrap();
        assert_eq!(thumb.mime, "image/jpeg");
        let decoded = image::load_from_memory(&thumb.bytes).unwrap();
        assert_eq!(decoded.width(), THUMB_MAX_WIDTH, "expected {}px thumb, got {}", THUMB_MAX_WIDTH, decoded.width());
        assert_eq!(decoded.height(), 1440);
        // Never downgrade a high-res cover with a lower-res one
        let mut low_buf = Cursor::new(Vec::new());
        RgbImage::from_fn(400, 600, |x, y| Rgb([(x % 255) as u8, (y % 255) as u8, 40]))
            .write_to(&mut low_buf, ImageFormat::Png)
            .unwrap();
        assert!(!cache.put_cover_if_higher_res(&key, "image/png", &low_buf.into_inner()).unwrap());
        assert_eq!(cache.cover_dimensions(&key), Some((1600, 2400)));
        assert!(tmp.path().join("cache").join("thumbs_v3").join(format!("{key}.bin")).is_file());
        assert!(!tmp.path().join("cache").join("thumbs").exists());
        assert!(!tmp.path().join("cache").join("thumbs_v2").exists());
        cache.record_category_event("work_details", true, false, 1024);
        cache.record_category_event("video_links", false, true, 512);
        let st = cache.stats(0);
        assert_eq!(st.thumbs_count, 1);
        assert_eq!(st.metrics.by_category["work_details"].hits, 1);
        assert_eq!(st.metrics.by_category["video_links"].revalidations, 1);
        assert!(cache.clear_category("thumbs") > 0);
        assert_eq!(cache.stats(0).thumbs_count, 0);
        assert_eq!(cache.stats(0).covers_count, 1);
    }

    #[test]
    fn make_thumbnail_lanczos3_q92_preserves_png_alpha_and_color_fidelity() {
        use image::{Rgba, RgbaImage};

        // 1. Alpha PNG stays PNG with transparency preserved and <= THUMB_MAX_WIDTH width.
        let alpha_src = RgbaImage::from_fn(1600, 1600, |x, y| {
            if x < 160 && y < 160 {
                Rgba([0, 0, 0, 0])
            } else if x < 800 {
                Rgba([210, 65, 90, 128])
            } else {
                Rgba([45, 130, 195, 255])
            }
        });
        let mut alpha_buf = Cursor::new(Vec::new());
        alpha_src.write_to(&mut alpha_buf, ImageFormat::Png).unwrap();
        let (alpha_mime, alpha_bytes) = make_thumbnail(&alpha_buf.into_inner(), "image/png", THUMB_MAX_WIDTH);
        assert_eq!(alpha_mime, "image/png");
        let alpha_decoded = image::load_from_memory(&alpha_bytes).unwrap();
        assert!(alpha_decoded.color().has_alpha(), "alpha channel must be preserved");
        assert_eq!(alpha_decoded.width(), THUMB_MAX_WIDTH);
        assert_eq!(alpha_decoded.height(), THUMB_MAX_WIDTH);
        let alpha_rgba = alpha_decoded.to_rgba8();
        assert!(alpha_rgba.get_pixel(10, 10)[3] < 10, "transparent corner must stay transparent");
        assert!(alpha_rgba.get_pixel(700, 700)[3] > 245, "opaque area must stay opaque");

        // 2. Opaque sRGB image uses Lanczos3 JPEG Q95 with negligible RGB & saturation drift.
        let palette = [
            [218u8, 178, 152],
            [32, 54, 102],
            [188, 42, 58],
            [92, 138, 106],
            [128, 128, 128],
            [240, 236, 228],
            [28, 28, 34],
            [205, 155, 62],
        ];
        let rgb_src = RgbImage::from_fn(1600, 2000, |x, y| {
            let col = (x / 400).min(3);
            let row = (y / 1000).min(1);
            let base = palette[(row * 4 + col) as usize];
            let grad = ((x % 400) as f32 / 400.0 * 16.0 - 8.0) as i16;
            Rgb([
                (base[0] as i16 + grad).clamp(0, 255) as u8,
                (base[1] as i16 + grad).clamp(0, 255) as u8,
                (base[2] as i16 + grad).clamp(0, 255) as u8,
            ])
        });
        let mut rgb_buf = Cursor::new(Vec::new());
        rgb_src.write_to(&mut rgb_buf, ImageFormat::Png).unwrap();
        let (jpg_mime, jpg_bytes) = make_thumbnail(&rgb_buf.into_inner(), "image/png", THUMB_MAX_WIDTH);
        assert_eq!(jpg_mime, "image/jpeg");
        assert_eq!(&jpg_bytes[0..3], &[0xFF, 0xD8, 0xFF]);
        let jpg_decoded = image::load_from_memory(&jpg_bytes).unwrap().to_rgb8();
        assert_eq!(jpg_decoded.width(), THUMB_MAX_WIDTH);
        assert!(jpg_decoded.height() <= 2000);

        let reference = image::DynamicImage::ImageRgb8(rgb_src)
            .resize(THUMB_MAX_WIDTH, 4096, FilterType::Lanczos3)
            .to_rgb8();
        assert_eq!(jpg_decoded.dimensions(), reference.dimensions());

        let mut abs_rgb_sum = 0f64;
        let mut chroma_diff_sum = 0f64;
        let pixel_count = (reference.width() as usize * reference.height() as usize) as f64;
        for (p_ref, p_out) in reference.pixels().zip(jpg_decoded.pixels()) {
            abs_rgb_sum += (p_ref[0] as f64 - p_out[0] as f64).abs()
                + (p_ref[1] as f64 - p_out[1] as f64).abs()
                + (p_ref[2] as f64 - p_out[2] as f64).abs();
            let c_ref = p_ref[0].max(p_ref[1]).max(p_ref[2]) as f64
                - p_ref[0].min(p_ref[1]).min(p_ref[2]) as f64;
            let c_out = p_out[0].max(p_out[1]).max(p_out[2]) as f64
                - p_out[0].min(p_out[1]).min(p_out[2]) as f64;
            chroma_diff_sum += (c_out - c_ref).abs();
        }
        let mean_abs_rgb = abs_rgb_sum / (pixel_count * 3.0);
        let mean_chroma_shift = chroma_diff_sum / pixel_count;
        assert!(
            mean_abs_rgb < 4.0,
            "Lanczos3 Q92 RGB delta too high: {mean_abs_rgb:.3}"
        );
        assert!(
            mean_chroma_shift < 3.0,
            "Lanczos3 Q92 saturation/chroma shift too high: {mean_chroma_shift:.3}"
        );

        // 3. Images already <= 640px are returned verbatim without lossy re-encode.
        let small = RgbImage::from_fn(320, 480, |x, y| Rgb([(x % 255) as u8, (y % 255) as u8, 80]));
        let mut small_buf = Cursor::new(Vec::new());
        small.write_to(&mut small_buf, ImageFormat::Png).unwrap();
        let small_raw = small_buf.into_inner();
        let (small_mime, small_out) = make_thumbnail(&small_raw, "application/octet-stream", THUMB_MAX_WIDTH);
        assert_eq!(small_mime, "image/png");
        assert_eq!(small_out, small_raw);
    }

    #[test]
    fn get_or_make_thumb_sync_generates_and_caches_lazily() {
        let tmp = tempfile::TempDir::new().unwrap();
        let mgr = GlobalCacheManager::new(tmp.path());
        let img = image::RgbImage::from_fn(1600, 2400, |x, y| {
            image::Rgb([(x % 256) as u8, (y % 256) as u8, 128])
        });
        let mut buf = Vec::new();
        image::DynamicImage::ImageRgb8(img)
            .write_to(&mut Cursor::new(&mut buf), ImageFormat::Png)
            .unwrap();
        let key = "0123456789abcdef";
        mgr.put_sync("covers", key, "image/png", &buf).unwrap();
        assert!(!mgr.has_key("thumbs", key));
        let thumb = mgr.get_or_make_thumb_sync(key).expect("thumb generated");
        let decoded = image::load_from_memory(&thumb.bytes).unwrap();
        assert!(decoded.width() <= THUMB_MAX_WIDTH);
        assert!(mgr.has_key("thumbs", key));
        assert!(mgr.get_or_make_thumb_sync("../bad").is_none());
    }

    #[test]
    fn extract_cover_palette_caches_and_guards_extremes() {
        let tmp = tempfile::TempDir::new().unwrap();
        let mgr = GlobalCacheManager::new(tmp.path());
        let img = image::RgbImage::from_fn(64, 96, |_x, _y| image::Rgb([20, 140, 220]));
        let mut buf = Vec::new();
        image::DynamicImage::ImageRgb8(img)
            .write_to(&mut Cursor::new(&mut buf), ImageFormat::Png)
            .unwrap();
        mgr.put_sync("covers", "abcdef0123456789", "image/png", &buf).unwrap();
        let p1 = mgr.extract_cover_palette("noxcover://localhost/abcdef0123456789");
        assert!(!p1.cached);
        assert!(p1.contrast_safe);
        let p2 = mgr.extract_cover_palette("noxcover://localhost/abcdef0123456789");
        assert!(p2.cached);
        assert_eq!(p1.primary_hex, p2.primary_hex);
        // Windows WebView2 custom protocol format (http://noxcover.localhost/<hash>)
        let p3 = mgr.extract_cover_palette("http://noxcover.localhost/abcdef0123456789");
        assert!(p3.cached);
        assert_eq!(p1.primary_hex, p3.primary_hex);
        assert_ne!(p3.primary_hex, "#9333EA");
        let p4 = mgr.extract_cover_palette("https://noxthumb.localhost/abcdef0123456789?v=1");
        assert!(p4.cached);
        assert_eq!(p1.primary_hex, p4.primary_hex);
        let white = image::RgbImage::from_fn(32, 32, |_, _| image::Rgb([255, 255, 255]));
        let mut wbuf = Vec::new();
        image::DynamicImage::ImageRgb8(white).write_to(&mut Cursor::new(&mut wbuf), ImageFormat::Png).unwrap();
        let pw = extract_palette_from_bytes(&wbuf).unwrap();
        assert_ne!(pw.primary_hex, "#FFFFFF");
    }

    #[test]
    fn smart_cache_computes_tiers_and_respects_data_saver() {
        let eco = compute_smart_cache_status("auto", false, 4096, 1200, 2);
        assert_eq!(eco.effective_tier, "eco");
        assert!(eco.recommended_effects_lite);
        let perf = compute_smart_cache_status("auto", true, 32768, 16384, 12);
        assert_eq!(perf.effective_tier, "performance");
        assert_eq!(perf.recommended_prefetch_pages, 2);
        assert_eq!(perf.recommended_concurrency, 3);
    }

    #[test]
    fn r21_preserves_animated_gif_animated_webp_icc_exif_and_avif() {
        // 1. Minimal 2-frame GIF89a must be preserved verbatim (not flattened).
        let mut gif = Vec::new();
        gif.extend_from_slice(b"GIF89a");
        gif.extend_from_slice(&[0x01, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00]); // LSD, no GCT
        // Frame 1
        gif.extend_from_slice(&[0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 0x01, 0]);
        // Frame 2
        gif.extend_from_slice(&[0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 0x01, 0]);
        gif.push(0x3B);
        assert!(is_animated_image(&gif));
        let (gm, gb) = make_thumbnail(&gif, "application/octet-stream", THUMB_MAX_WIDTH);
        assert_eq!(gm, "image/gif");
        assert_eq!(gb, gif);

        // 2. Minimal animated WebP (RIFF/WEBP + ANIM chunk) must be preserved verbatim.
        let mut webp_anim = Vec::new();
        webp_anim.extend_from_slice(b"RIFF");
        webp_anim.extend_from_slice(&16u32.to_le_bytes());
        webp_anim.extend_from_slice(b"WEBP");
        webp_anim.extend_from_slice(b"ANIM");
        webp_anim.extend_from_slice(&6u32.to_le_bytes());
        webp_anim.extend_from_slice(&[0, 0, 0, 0, 0, 0]);
        assert!(is_animated_image(&webp_anim));
        let (wm, wb) = make_thumbnail(&webp_anim, "image/webp", THUMB_MAX_WIDTH);
        assert_eq!(wm, "image/webp");
        assert_eq!(wb, webp_anim);

        // 3. AVIF magic bytes pass through cleanly without corruption.
        let mut avif = Vec::new();
        avif.extend_from_slice(&[0, 0, 0, 24]);
        avif.extend_from_slice(b"ftypavif");
        avif.extend_from_slice(&[0; 16]);
        assert_eq!(detect_image_mime(&avif), "image/avif");
        let (am, ab) = make_thumbnail(&avif, "application/octet-stream", THUMB_MAX_WIDTH);
        assert_eq!(am, "image/avif");
        assert_eq!(ab, avif);

        // 4. JPEG with APP2 ICC_PROFILE marker keeps exact bytes when <= 2.5 MB and <= 2400px.
        let base_img = RgbImage::from_fn(1200, 1800, |x, y| Rgb([(x % 255) as u8, (y % 255) as u8, 90]));
        let mut jpg_bytes = Vec::new();
        JpegEncoder::new_with_quality(&mut jpg_bytes, 90)
            .encode(base_img.as_raw(), 1200, 1800, ExtendedColorType::Rgb8)
            .unwrap();
        let mut jpg_icc = Vec::new();
        jpg_icc.extend_from_slice(&jpg_bytes[0..2]); // SOI
        let icc_payload = b"ICC_PROFILE\0\x01\x01dummy";
        let seg_len = (icc_payload.len() + 2) as u16;
        jpg_icc.extend_from_slice(&[0xFF, 0xE2]);
        jpg_icc.extend_from_slice(&seg_len.to_be_bytes());
        jpg_icc.extend_from_slice(icc_payload);
        jpg_icc.extend_from_slice(&jpg_bytes[2..]);
        assert!(has_embedded_icc_profile(&jpg_icc));
        let (im, ib) = make_thumbnail(&jpg_icc, "image/jpeg", THUMB_MAX_WIDTH);
        assert_eq!(im, "image/jpeg");
        assert_eq!(ib, jpg_icc);

        // 5. Corrupted/HTML payload is not falsely identified as an image MIME.
        assert_eq!(detect_image_mime(b"<html>403 Forbidden</html>"), "application/octet-stream");
    }

    #[test]
    fn r21_1_migrates_legacy_thumbs_preserves_tall_width_and_large_icc() {
        let tmp = TempDir::new().unwrap();
        let covers_dir = tmp.path().join("cache").join("covers");
        let old_t1 = tmp.path().join("cache").join("thumbs");
        let old_t2 = tmp.path().join("cache").join("thumbs_v2");
        std::fs::create_dir_all(&covers_dir).unwrap();
        std::fs::create_dir_all(&old_t1).unwrap();
        std::fs::create_dir_all(&old_t2).unwrap();
        std::fs::write(covers_dir.join("keep.bin"), b"orig").unwrap();
        std::fs::write(old_t1.join("stale.bin"), b"old1").unwrap();
        std::fs::write(old_t2.join("stale.bin"), b"old2").unwrap();

        let _mgr = GlobalCacheManager::new(tmp.path());
        assert!(covers_dir.join("keep.bin").is_file(), "covers/ must never be removed");
        assert!(!old_t1.exists(), "legacy thumbs/ must be migrated away");
        assert!(!old_t2.exists(), "legacy thumbs_v2/ must be migrated away");
        assert!(tmp.path().join("cache").join("thumbs_v3").is_dir());

        // Tall cover 1200x3000 must stay 960px wide (960x2400), not shrink width to 768px.
        let tall = RgbImage::from_fn(1200, 3000, |x, y| Rgb([(x % 255) as u8, (y % 255) as u8, 100]));
        let mut tall_buf = Cursor::new(Vec::new());
        tall.write_to(&mut tall_buf, ImageFormat::Png).unwrap();
        let (_tm, tb) = make_thumbnail(&tall_buf.into_inner(), "image/png", THUMB_MAX_WIDTH);
        let tall_dec = image::load_from_memory(&tb).unwrap();
        assert_eq!(tall_dec.width(), THUMB_MAX_WIDTH);
        assert_eq!(tall_dec.height(), 2400);

        // Large 2600x3900 JPEG with ICC profile must stay verbatim.
        let big = RgbImage::from_fn(2600, 3900, |x, y| Rgb([(x % 255) as u8, (y % 255) as u8, 70]));
        let mut big_jpg = Vec::new();
        JpegEncoder::new_with_quality(&mut big_jpg, 85)
            .encode(big.as_raw(), 2600, 3900, ExtendedColorType::Rgb8)
            .unwrap();
        let mut big_icc = Vec::new();
        big_icc.extend_from_slice(&big_jpg[0..2]);
        let icc_payload = b"ICC_PROFILE\0\x01\x01large";
        big_icc.extend_from_slice(&[0xFF, 0xE2]);
        big_icc.extend_from_slice(&((icc_payload.len() + 2) as u16).to_be_bytes());
        big_icc.extend_from_slice(icc_payload);
        big_icc.extend_from_slice(&big_jpg[2..]);
        let (_lm, lb) = make_thumbnail(&big_icc, "image/jpeg", THUMB_MAX_WIDTH);
        assert_eq!(lb, big_icc, "large ICC JPEG must be preserved verbatim");
    }

    #[test]
    fn r23_1_large_icc_and_png_color_chunks_and_tall_covers_and_legacy_thumb_cleanup() {
        // 1. Large (>2400px) JPEG with APP2 ICC_PROFILE must keep exact bytes (no oversaturation stripping).
        let big = RgbImage::from_fn(2600, 3900, |x, y| Rgb([(x % 255) as u8, (y % 255) as u8, 120]));
        let mut big_jpg = Vec::new();
        JpegEncoder::new_with_quality(&mut big_jpg, 92)
            .encode(big.as_raw(), 2600, 3900, ExtendedColorType::Rgb8)
            .unwrap();
        let mut big_icc = Vec::new();
        big_icc.extend_from_slice(&big_jpg[0..2]);
        let icc_payload = b"ICC_PROFILE\0\x01\x01DisplayP3Dummy";
        big_icc.extend_from_slice(&[0xFF, 0xE2]);
        big_icc.extend_from_slice(&((icc_payload.len() + 2) as u16).to_be_bytes());
        big_icc.extend_from_slice(icc_payload);
        big_icc.extend_from_slice(&big_jpg[2..]);
        let (bm, bb) = make_thumbnail(&big_icc, "image/jpeg", THUMB_MAX_WIDTH);
        assert_eq!(bm, "image/jpeg");
        assert_eq!(bb, big_icc);

        // 2. PNG with cICP chunk must be detected and preserved verbatim.
        let mut png_chrm = Vec::new();
        let small = RgbImage::from_fn(1400, 2100, |x, y| Rgb([(x % 255) as u8, (y % 255) as u8, 40]));
        image::DynamicImage::ImageRgb8(small).write_to(&mut Cursor::new(&mut png_chrm), ImageFormat::Png).unwrap();
        let ihdr_end = 8 + 12 + 13; // sig + IHDR chunk
        let mut with_chrm = Vec::new();
        with_chrm.extend_from_slice(&png_chrm[..ihdr_end]);
        with_chrm.extend_from_slice(&4u32.to_be_bytes());
        with_chrm.extend_from_slice(b"cICP");
        with_chrm.extend_from_slice(&[9, 16, 0, 1]); // Rec.2020 PQ example bytes
        with_chrm.extend_from_slice(&0u32.to_be_bytes());
        with_chrm.extend_from_slice(&png_chrm[ihdr_end..]);
        assert!(has_embedded_icc_profile(&with_chrm));
        let (pm, pb) = make_thumbnail(&with_chrm, "image/png", THUMB_MAX_WIDTH);
        assert_eq!(pm, "image/png");
        assert_eq!(pb, with_chrm);

        // 3. Tall 1400x3500 cover (no ICC) must resize to width 960 (NOT shrink width to 576 or 480).
        let tall = RgbImage::from_fn(1400, 3500, |x, y| Rgb([(x % 255) as u8, (y % 255) as u8, 180]));
        let mut tall_jpg = Vec::new();
        JpegEncoder::new_with_quality(&mut tall_jpg, 90)
            .encode(tall.as_raw(), 1400, 3500, ExtendedColorType::Rgb8)
            .unwrap();
        let (_, tall_thumb) = make_thumbnail(&tall_jpg, "image/jpeg", THUMB_MAX_WIDTH);
        let (tw, th) = GlobalCacheManager::image_dimensions_header(&tall_thumb).unwrap();
        assert_eq!(tw, THUMB_MAX_WIDTH);
        assert_eq!(th, 2400);

        // 4. Legacy thumbs/ and thumbs_v2/ are cleaned automatically on init while covers/ stays intact.
        let tmp = tempfile::TempDir::new().unwrap();
        let croot = tmp.path().join("cache");
        std::fs::create_dir_all(croot.join("thumbs")).unwrap();
        std::fs::create_dir_all(croot.join("thumbs_v2")).unwrap();
        std::fs::create_dir_all(croot.join("covers")).unwrap();
        std::fs::write(croot.join("thumbs").join("old.bin"), b"old").unwrap();
        std::fs::write(croot.join("thumbs_v2").join("old2.bin"), b"old2").unwrap();
        std::fs::write(croot.join("covers").join("keep.bin"), b"keep").unwrap();
        let _mgr = GlobalCacheManager::new(tmp.path());
        assert!(!croot.join("thumbs").exists());
        assert!(!croot.join("thumbs_v2").exists());
        assert!(croot.join("thumbs_v3").exists());
        assert!(croot.join("covers").join("keep.bin").exists());
    }

    #[test]
    fn r21_1_validate_cover_payload_rejects_html_and_corrupt_jpeg() {
        assert_eq!(
            validate_cover_payload(b"<!doctype html><html><body>403 Forbidden</body></html>"),
            Err("html_payload".to_string())
        );
        assert_eq!(
            validate_cover_payload(b"\xff\xd8\xff\xe0CORRUPTED_TRUNCATED_DATA_NOX"),
            Err("invalid_header_dims".to_string())
        );
        assert!(validate_cover_payload(b"tiny").is_err());
    }

    #[test]
    #[ignore]
    fn r21_1_real_cover_fixture_audit() {
        let in_dir = std::path::PathBuf::from(
            std::env::var("NOX_COVER_AUDIT_IN").expect("NOX_COVER_AUDIT_IN required"),
        );
        let out_dir = std::path::PathBuf::from(
            std::env::var("NOX_COVER_AUDIT_OUT").expect("NOX_COVER_AUDIT_OUT required"),
        );
        let thumbs_out = out_dir.join("thumbs");
        std::fs::create_dir_all(&thumbs_out).unwrap();

        let mut files: Vec<std::path::PathBuf> = std::fs::read_dir(&in_dir)
            .unwrap()
            .filter_map(|e| e.ok().map(|x| x.path()))
            .filter(|p| p.is_file() && p.file_name().and_then(|n| n.to_str()) != Some("manifest.json"))
            .collect();
        files.sort();

        let mut entries = Vec::new();
        for fp in files {
            let fname = fp.file_name().unwrap().to_string_lossy().to_string();
            let raw = std::fs::read(&fp).unwrap();
            let orig_bytes = raw.len();
            match validate_cover_payload(&raw) {
                Err(reason) => {
                    entries.push(serde_json::json!({
                        "file": fname,
                        "orig_bytes": orig_bytes,
                        "accepted": false,
                        "reject_reason": reason,
                    }));
                }
                Ok(detected_mime) => {
                    let tmp = TempDir::new().unwrap();
                    let cache = GlobalCacheManager::new(tmp.path());
                    let key = GlobalCacheManager::hash_key("r21_1_audit", &fname);
                    cache.put_cover_with_thumb(&key, detected_mime, &raw).unwrap();
                    let thumb_blob = cache.get_sync("thumbs", &key).expect("thumbs_v3 output missing");
                    let out_bin = thumbs_out.join(format!("{fname}.bin"));
                    std::fs::write(&out_bin, &thumb_blob.bytes).unwrap();
                    let orig_dims = GlobalCacheManager::image_dimensions_header(&raw).map(|(w, h)| vec![w, h]);
                    let thumb_dims = GlobalCacheManager::image_dimensions_header(&thumb_blob.bytes).map(|(w, h)| vec![w, h]);
                    entries.push(serde_json::json!({
                        "file": fname,
                        "orig_bytes": orig_bytes,
                        "accepted": true,
                        "detected_mime": detected_mime,
                        "thumb_mime": thumb_blob.mime,
                        "thumb_bytes": thumb_blob.bytes.len(),
                        "thumb_file": format!("thumbs/{fname}.bin"),
                        "is_verbatim": thumb_blob.bytes == raw,
                        "has_icc": has_embedded_icc_profile(&raw),
                        "non_default_exif": has_non_default_exif_orientation(&raw),
                        "is_animated": is_animated_image(&raw),
                        "orig_header_dims": orig_dims,
                        "thumb_header_dims": thumb_dims,
                    }));
                }
            }
        }
        let report = serde_json::json!({
            "engine": "rust:project-nox-desktop::cache::GlobalCacheManager::put_cover_with_thumb",
            "thumbs_dir_name": THUMBS_DIR_NAME,
            "thumb_max_width": THUMB_MAX_WIDTH,
            "thumb_skip_reencode_max_width": THUMB_SKIP_REENCODE_MAX_WIDTH,
            "thumb_jpeg_quality": THUMB_JPEG_QUALITY,
            "count": entries.len(),
            "entries": entries,
        });
        std::fs::write(out_dir.join("rust_cover_audit.json"), serde_json::to_string_pretty(&report).unwrap()).unwrap();
        println!("RUST_COVER_AUDIT_DONE count={}", entries.len());
    }
}
