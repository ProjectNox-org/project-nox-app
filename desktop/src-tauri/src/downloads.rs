//! Persistent, event-driven multi-category DownloadManager (R9 Adendo 03: AD3-03..AD3-10).
//!
//! Supports all four Project Nox categories without requiring Explore to be opened first:
//! - Manga: `page_list` + concurrent `fetch_image` -> folder or `.cbz` + `.noxmeta.json`
//! - Anime: `anime_videos` (NEVER `page_list`!) -> HTTP Range/resume MP4/MKV OR HLS `.m3u8`
//!   (+ external subtitles) -> atomic `.noxtmp` -> `animes/<Source>/<Work>/<Episode>.{mp4,ts}`
//! - Light Novel: `novel_chapter_content` -> preserves UTF-8 HTML + downloads embedded `<img>`
//!   assets -> `novels/<Source>/<Work>/<Chapter>.html` + `.noxmeta.json`
//! - Streaming: direct non-DRM HTTP/HLS URLs -> `streaming/<Provider>/<Work>/<Item>.{mp4,ts}`
//!
//! Always transports `source_id` as an exact `String` (preserving 64-bit IDs like
//! `6048846597387652068` beyond JavaScript `Number.MAX_SAFE_INTEGER`).

use crate::bridge::BridgeManager;
use crate::cache::{CachedBlob, GlobalCacheManager};
use crate::db::{AppDb, DownloadQueueRowDto};
use crate::storage::{self, DownloadSidecarMeta};
use serde::{Deserialize, Serialize};
use serde_json::json;
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};
use tauri::{AppHandle, Emitter};
use tokio::io::AsyncWriteExt;
use tokio::sync::{Mutex, Semaphore};

const MAX_GLOBAL_CONCURRENT_DOWNLOADS: usize = 3;
const MAX_PER_SOURCE_DOWNLOADS: usize = 2;
const MAX_CONCURRENT_PAGES: usize = 4;
const MAX_CONCURRENT_HLS_SEGMENTS: usize = 4;
const PROGRESS_EMIT_INTERVAL_MS: u64 = 240;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EnqueueDownloadRequest {
    pub id: Option<String>,
    pub media_type: String,
    pub pkg_name: String,
    pub source_id: String,
    pub source_name: String,
    pub work_title: String,
    pub item_name: String,
    pub item_url: String,
    #[serde(default)]
    pub direct_url: Option<String>,
    #[serde(default)]
    pub headers: Option<HashMap<String, String>>,
    #[serde(default)]
    pub subtitle_urls: Vec<String>,
    #[serde(default)]
    pub preferred_quality: Option<String>,
    #[serde(default)]
    pub save_as_cbz: Option<bool>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct DownloadEventPayload {
    pub id: String,
    pub media_type: String,
    pub pkg_name: String,
    pub source_id: String,
    pub source_name: String,
    pub work_title: String,
    pub item_name: String,
    pub item_url: String,
    pub status: String, // queued | preparing | downloading | paused | done | error | canceled
    pub progress_pct: Option<f32>,
    pub bytes_done: u64,
    pub total_bytes: Option<u64>,
    pub units_done: usize,
    pub total_units: Option<usize>,
    pub speed_bps: u64,
    pub eta_sec: Option<u64>,
    pub saved_path: Option<String>,
    pub error: Option<String>,
    pub updated_at: String,
}

impl From<&DownloadQueueRowDto> for DownloadEventPayload {
    fn from(r: &DownloadQueueRowDto) -> Self {
        Self {
            id: r.id.clone(),
            media_type: r.media_type.clone(),
            pkg_name: r.pkg_name.clone(),
            source_id: r.source_id.clone(),
            source_name: r.source_name.clone(),
            work_title: r.work_title.clone(),
            item_name: r.item_name.clone(),
            item_url: r.item_url.clone(),
            status: r.status.clone(),
            progress_pct: r.progress_pct,
            bytes_done: r.bytes_done,
            total_bytes: r.total_bytes,
            units_done: r.units_done,
            total_units: r.total_units,
            speed_bps: 0,
            eta_sec: None,
            saved_path: r.saved_path.clone(),
            error: r.error.clone(),
            updated_at: r.updated_at.clone(),
        }
    }
}

struct TaskControl {
    cancel: Arc<AtomicBool>,
    pause: Arc<AtomicBool>,
}

pub struct DownloadManager {
    db: AppDb,
    cache: Arc<GlobalCacheManager>,
    bridge: Arc<BridgeManager>,
    http: reqwest::Client,
    data_root: PathBuf,
    app_handle: Mutex<Option<AppHandle>>,
    tasks: Mutex<HashMap<String, DownloadQueueRowDto>>,
    controls: Mutex<HashMap<String, TaskControl>>,
    source_sems: Mutex<HashMap<String, Arc<Semaphore>>>,
    global_sem: Arc<Semaphore>,
    global_paused: AtomicBool,
    active_ids: Mutex<HashSet<String>>,
    last_emit: Mutex<HashMap<String, Instant>>,
    custom_order: Mutex<Vec<String>>,
}

impl DownloadManager {
    pub fn new(
        db: AppDb,
        cache: Arc<GlobalCacheManager>,
        bridge: Arc<BridgeManager>,
        http: reqwest::Client,
        data_root: PathBuf,
    ) -> Self {
        // Hydrate any interrupted tasks from previous run cleanly as `paused` (never silently lost).
        let mut initial = HashMap::new();
        if let Ok(rows) = db.list_download_tasks() {
            for mut r in rows {
                if matches!(r.status.as_str(), "preparing" | "downloading" | "queued") {
                    r.status = "paused".into();
                    let _ = db.upsert_download_task(&r);
                }
                initial.insert(r.id.clone(), r);
            }
        }
        Self {
            db,
            cache,
            bridge,
            http,
            data_root,
            app_handle: Mutex::new(None),
            tasks: Mutex::new(initial),
            controls: Mutex::new(HashMap::new()),
            source_sems: Mutex::new(HashMap::new()),
            global_sem: Arc::new(Semaphore::new(MAX_GLOBAL_CONCURRENT_DOWNLOADS)),
            global_paused: AtomicBool::new(false),
            active_ids: Mutex::new(HashSet::new()),
            last_emit: Mutex::new(HashMap::new()),
            custom_order: Mutex::new(Vec::new()),
        }
    }

    pub async fn attach_app_handle(&self, handle: AppHandle) {
        *self.app_handle.lock().await = Some(handle);
    }

    pub async fn snapshot(&self) -> Vec<DownloadEventPayload> {
        let mut out: Vec<DownloadEventPayload> = self
            .tasks
            .lock()
            .await
            .values()
            .map(DownloadEventPayload::from)
            .collect();
        let order = self.custom_order.lock().await;
        if order.is_empty() {
            out.sort_by(|a, b| b.updated_at.cmp(&a.updated_at));
        } else {
            let pos: HashMap<&str, usize> = order.iter().enumerate().map(|(i, id)| (id.as_str(), i)).collect();
            out.sort_by(|a, b| {
                match (pos.get(a.id.as_str()), pos.get(b.id.as_str())) {
                    (Some(ia), Some(ib)) => ia.cmp(ib),
                    (Some(_), None) => std::cmp::Ordering::Less,
                    (None, Some(_)) => std::cmp::Ordering::Greater,
                    (None, None) => b.updated_at.cmp(&a.updated_at),
                }
            });
        }
        out
    }

    pub async fn cancel_all(&self) -> usize {
        self.global_paused.store(true, Ordering::SeqCst);
        let ids: Vec<String> = self
            .tasks
            .lock()
            .await
            .values()
            .filter(|r| matches!(r.status.as_str(), "queued" | "preparing" | "downloading" | "paused"))
            .map(|r| r.id.clone())
            .collect();
        let count = ids.len();
        for id in ids {
            let _ = self.cancel(&id).await;
        }
        count
    }

    pub async fn reorder(&self, ids: Vec<String>) -> Vec<DownloadEventPayload> {
        *self.custom_order.lock().await = ids;
        self.snapshot().await
    }

    fn make_task_id(req: &EnqueueDownloadRequest) -> String {
        if let Some(ref custom) = req.id.as_deref().map(str::trim).filter(|s| !s.is_empty()) {
            return custom.to_string();
        }
        format!("{}:{}:{}", req.media_type.to_lowercase(), req.source_id.trim(), req.item_url.trim())
    }

    async fn emit_event(&self, payload: &DownloadEventPayload, force: bool) {
        if !force {
            let mut le = self.last_emit.lock().await;
            if let Some(prev) = le.get(&payload.id) {
                if prev.elapsed() < Duration::from_millis(PROGRESS_EMIT_INTERVAL_MS) {
                    return;
                }
            }
            le.insert(payload.id.clone(), Instant::now());
        } else {
            self.last_emit.lock().await.insert(payload.id.clone(), Instant::now());
        }
        if let Some(ref app) = *self.app_handle.lock().await {
            let _ = app.emit("nox://download-state", payload);
        }
    }

    async fn update_task_state(
        &self,
        id: &str,
        status: Option<&str>,
        progress_pct: Option<Option<f32>>,
        bytes_done: Option<u64>,
        total_bytes: Option<Option<u64>>,
        units_done: Option<usize>,
        total_units: Option<Option<usize>>,
        speed_bps: u64,
        saved_path: Option<Option<String>>,
        error: Option<Option<String>>,
        force_emit: bool,
    ) -> Option<DownloadEventPayload> {
        let row = {
            let mut map = self.tasks.lock().await;
            let entry = map.get_mut(id)?;
            if let Some(s) = status {
                entry.status = s.to_string();
            }
            if let Some(p) = progress_pct {
                entry.progress_pct = p.map(|v| v.clamp(0.0, 100.0));
            }
            if let Some(b) = bytes_done {
                entry.bytes_done = b;
            }
            if let Some(tb) = total_bytes {
                entry.total_bytes = tb;
            }
            if let Some(u) = units_done {
                entry.units_done = u;
            }
            if let Some(tu) = total_units {
                entry.total_units = tu;
            }
            if let Some(sp) = saved_path {
                entry.saved_path = sp;
            }
            if let Some(err) = error {
                entry.error = err;
            }
            entry.updated_at = chrono::Utc::now().to_rfc3339();
            entry.clone()
        };
        if force_emit {
            let _ = self.db.upsert_download_task(&row);
        }
        let mut payload = DownloadEventPayload::from(&row);
        payload.speed_bps = speed_bps;
        if speed_bps > 0 {
            if let Some(tb) = payload.total_bytes {
                if tb > payload.bytes_done {
                    payload.eta_sec = Some((tb - payload.bytes_done) / speed_bps);
                }
            }
        }
        self.emit_event(&payload, force_emit).await;
        Some(payload)
    }

    pub async fn enqueue(self: &Arc<Self>, req: EnqueueDownloadRequest) -> Result<DownloadEventPayload, String> {
        let id = Self::make_task_id(&req);
        // Enforce `downloads.onlyOverWifi` honestly when network is explicitly metered/cellular.
        if Self::is_only_over_wifi_enabled(&self.db) && Self::is_current_network_metered() {
            return Err("Downloads pausados: a opção 'Apenas em Wi-Fi' está ativa e a rede atual está marcada como limitada/medida.".into());
        }
        // Check write permission and minimal disk headroom immediately for instant feedback.
        let cfg = storage::load_config(&self.data_root);
        let root_dir = storage::media_root_dir(&cfg, &req.media_type);
        if storage::probe_storage_dir(&root_dir) != storage::StorageState::Ok {
            return Err(format!(
                "Diretório de armazenamento sem permissão ou indisponível: {}",
                root_dir.display()
            ));
        }
        let (avail, _) = storage::disk_space_for(&root_dir);
        if avail > 0 && avail < 20 * 1024 * 1024 {
            return Err("Espaço livre insuficiente no disco (menos de 20 MB disponíveis).".into());
        }

        // Prevent duplicate running/queued tasks for the exact same item.
        if let Some(existing) = self.tasks.lock().await.get(&id).cloned() {
            if matches!(existing.status.as_str(), "queued" | "preparing" | "downloading") {
                return Ok(DownloadEventPayload::from(&existing));
            }
        }

        let headers_json = serde_json::to_string(&req.headers.clone().unwrap_or_default())
            .unwrap_or_else(|_| "{}".into());
        let subs_json = serde_json::to_string(&req.subtitle_urls).unwrap_or_else(|_| "[]".into());
        let row = DownloadQueueRowDto {
            id: id.clone(),
            media_type: req.media_type.to_lowercase(),
            pkg_name: req.pkg_name.trim().to_string(),
            source_id: req.source_id.trim().to_string(),
            source_name: if req.source_name.trim().is_empty() { "Fonte".into() } else { req.source_name.trim().to_string() },
            work_title: if req.work_title.trim().is_empty() { "Obra".into() } else { req.work_title.trim().to_string() },
            item_name: if req.item_name.trim().is_empty() { "Item".into() } else { req.item_name.trim().to_string() },
            item_url: req.item_url.trim().to_string(),
            direct_url: req.direct_url.clone().unwrap_or_default(),
            headers_json,
            subtitle_urls_json: subs_json,
            preferred_quality: req.preferred_quality.clone().unwrap_or_default(),
            save_as_cbz: req.save_as_cbz,
            status: if self.global_paused.load(Ordering::Relaxed) { "paused".into() } else { "queued".into() },
            progress_pct: None,
            bytes_done: 0,
            total_bytes: None,
            units_done: 0,
            total_units: None,
            saved_path: None,
            error: None,
            updated_at: chrono::Utc::now().to_rfc3339(),
        };
        self.db.upsert_download_task(&row)?;
        self.tasks.lock().await.insert(id.clone(), row.clone());
        let payload = DownloadEventPayload::from(&row);
        self.emit_event(&payload, true).await;
        if !self.global_paused.load(Ordering::Relaxed) {
            self.spawn_worker(id);
        }
        Ok(payload)
    }

    pub async fn enqueue_batch(self: &Arc<Self>, items: Vec<EnqueueDownloadRequest>) -> Result<Vec<DownloadEventPayload>, String> {
        let mut out = Vec::with_capacity(items.len());
        for it in items {
            match self.enqueue(it).await {
                Ok(p) => out.push(p),
                Err(e) => return Err(e),
            }
        }
        Ok(out)
    }

    pub async fn pause(&self, id: &str) -> Result<(), String> {
        if let Some(ctrl) = self.controls.lock().await.get(id) {
            ctrl.pause.store(true, Ordering::SeqCst);
        }
        self.update_task_state(id, Some("paused"), None, None, None, None, None, 0, None, None, true).await;
        Ok(())
    }

    pub async fn resume(self: &Arc<Self>, id: &str) -> Result<(), String> {
        self.global_paused.store(false, Ordering::SeqCst);
        if let Some(ctrl) = self.controls.lock().await.get(id) {
            ctrl.pause.store(false, Ordering::SeqCst);
        }
        let exists = self.tasks.lock().await.get(id).cloned();
        if let Some(row) = exists {
            if matches!(row.status.as_str(), "paused" | "error" | "canceled") {
                self.update_task_state(id, Some("queued"), None, None, None, None, None, 0, None, Some(None), true).await;
                self.spawn_worker(id.to_string());
            }
        }
        Ok(())
    }

    pub async fn pause_all(&self) {
        self.global_paused.store(true, Ordering::SeqCst);
        let ids: Vec<String> = self
            .tasks
            .lock()
            .await
            .values()
            .filter(|r| matches!(r.status.as_str(), "queued" | "preparing" | "downloading"))
            .map(|r| r.id.clone())
            .collect();
        for id in ids {
            let _ = self.pause(&id).await;
        }
    }

    pub async fn resume_all(self: &Arc<Self>) {
        self.global_paused.store(false, Ordering::SeqCst);
        let ids: Vec<String> = self
            .tasks
            .lock()
            .await
            .values()
            .filter(|r| r.status == "paused")
            .map(|r| r.id.clone())
            .collect();
        for id in ids {
            let _ = self.resume(&id).await;
        }
    }

    pub async fn cancel(&self, id: &str) -> Result<(), String> {
        if let Some(ctrl) = self.controls.lock().await.get(id) {
            ctrl.cancel.store(true, Ordering::SeqCst);
        }
        self.update_task_state(id, Some("canceled"), Some(None), None, None, None, None, 0, None, Some(Some("Cancelado pelo usuário.".into())), true).await;
        Ok(())
    }

    pub async fn retry(self: &Arc<Self>, id: &str) -> Result<(), String> {
        self.resume(id).await
    }

    pub async fn clear_done(&self) {
        let remove_ids: Vec<String> = self
            .tasks
            .lock()
            .await
            .values()
            .filter(|r| matches!(r.status.as_str(), "done" | "canceled"))
            .map(|r| r.id.clone())
            .collect();
        {
            let mut map = self.tasks.lock().await;
            for id in &remove_ids {
                map.remove(id);
            }
        }
        let _ = self.db.clear_finished_download_tasks();
        if let Some(ref app) = *self.app_handle.lock().await {
            let _ = app.emit("nox://download-state-clear", remove_ids);
        }
    }

    pub async fn remove_task(&self, id: &str) {
        let _ = self.cancel(id).await;
        self.tasks.lock().await.remove(id);
        let _ = self.db.delete_download_task(id);
    }

    fn spawn_worker(self: &Arc<Self>, id: String) {
        let mgr = self.clone();
        tokio::spawn(async move {
            {
                let mut act = mgr.active_ids.lock().await;
                if !act.insert(id.clone()) {
                    return;
                }
            }
            let cancel = Arc::new(AtomicBool::new(false));
            let pause = Arc::new(AtomicBool::new(false));
            mgr.controls.lock().await.insert(
                id.clone(),
                TaskControl {
                    cancel: cancel.clone(),
                    pause: pause.clone(),
                },
            );

            let res = mgr.run_task(&id, cancel.clone(), pause.clone()).await;

            mgr.controls.lock().await.remove(&id);
            mgr.active_ids.lock().await.remove(&id);

            match res {
                Ok(saved_path) => {
                    mgr.update_task_state(
                        &id,
                        Some("done"),
                        Some(Some(100.0)),
                        None,
                        None,
                        None,
                        None,
                        0,
                        Some(Some(saved_path)),
                        Some(None),
                        true,
                    )
                    .await;
                }
                Err(e) if cancel.load(Ordering::SeqCst) || e == "__CANCELED__" => {
                    mgr.update_task_state(
                        &id,
                        Some("canceled"),
                        Some(None),
                        None,
                        None,
                        None,
                        None,
                        0,
                        None,
                        Some(Some("Cancelado pelo usuário.".into())),
                        true,
                    )
                    .await;
                }
                Err(e) if pause.load(Ordering::SeqCst) || e == "__PAUSED__" => {
                    mgr.update_task_state(&id, Some("paused"), None, None, None, None, None, 0, None, None, true).await;
                }
                Err(e) => {
                    mgr.update_task_state(
                        &id,
                        Some("error"),
                        None,
                        None,
                        None,
                        None,
                        None,
                        0,
                        None,
                        Some(Some(e)),
                        true,
                    )
                    .await;
                }
            }
        });
    }

    async fn get_source_sem(&self, key: &str) -> Arc<Semaphore> {
        let mut map = self.source_sems.lock().await;
        map.entry(key.to_string())
            .or_insert_with(|| Arc::new(Semaphore::new(MAX_PER_SOURCE_DOWNLOADS)))
            .clone()
    }

    async fn run_task(
        self: &Arc<Self>,
        id: &str,
        cancel: Arc<AtomicBool>,
        pause: Arc<AtomicBool>,
    ) -> Result<String, String> {
        let row = self.tasks.lock().await.get(id).cloned().ok_or("Tarefa removida.")?;
        let _gpermit = self.global_sem.acquire().await.map_err(|_| "Fila encerrada".to_string())?;
        let ssem = self.get_source_sem(&row.source_id).await;
        let _spermit = ssem.acquire().await.map_err(|_| "Semáforo da fonte encerrado".to_string())?;

        if cancel.load(Ordering::SeqCst) { return Err("__CANCELED__".into()); }
        if pause.load(Ordering::SeqCst) { return Err("__PAUSED__".into()); }

        self.update_task_state(&row.id, Some("preparing"), Some(None), Some(0), Some(None), Some(0), Some(None), 0, None, Some(None), true).await;

        match row.media_type.as_str() {
            "anime" => self.download_anime(&row, cancel, pause).await,
            "novel" => self.download_novel(&row, cancel, pause).await,
            "streaming" => self.download_streaming(&row, cancel, pause).await,
            _ => self.download_manga(&row, cancel, pause).await,
        }
    }

    async fn resolve_ext_meta(&self, row: &DownloadQueueRowDto) -> Result<(String, String, String, String), String> {
        let mut pkg = row.pkg_name.clone();
        if pkg.is_empty() {
            // Auto-locate installed extension matching exact 64-bit sourceId (fixes Library opens!).
            if let Ok(exts) = self.db.list_extensions() {
                for ex in exts {
                    if ex.sources.iter().any(|s| s.id == row.source_id) {
                        pkg = ex.pkg_name;
                        break;
                    }
                }
            }
        }
        if pkg.is_empty() {
            return Err(format!(
                "Extensão para sourceId {} não encontrada. Verifique se a fonte ainda está instalada.",
                row.source_id
            ));
        }
        let ext = self.db.get_extension(&pkg)?;
        let jar_name = BridgeManager::jar_filename(Path::new(&ext.jar_path))?;
        Ok((ext.trust_origin, jar_name, ext.pkg_name, ext.ext_class))
    }

    async fn download_manga(
        &self,
        row: &DownloadQueueRowDto,
        cancel: Arc<AtomicBool>,
        pause: Arc<AtomicBool>,
    ) -> Result<String, String> {
        let (trust, jar_name, ext_pkg, ext_cls) = self.resolve_ext_meta(row).await?;
        let sid = row.source_id.clone();
        let cu = row.item_url.clone();
        let cn = row.item_name.clone();
        let pages_val = self
            .bridge
            .ensure_loaded_and_call(
                &trust,
                &jar_name,
                &ext_pkg,
                &ext_cls,
                "page_list",
                json!({ "sourceId": sid, "chapterUrl": cu, "chapterName": cn }),
            )
            .await?;
        let pages_arr = pages_val
            .get("pages")
            .and_then(|v| v.as_array())
            .ok_or("Lista de páginas inválida.")?
            .clone();
        if pages_arr.is_empty() {
            return Err("Nenhuma página retornada pela fonte.".into());
        }
        let total_pages = pages_arr.len();
        self.update_task_state(
            &row.id,
            Some("downloading"),
            Some(Some(0.0)),
            Some(0),
            Some(None),
            Some(0),
            Some(Some(total_pages)),
            0,
            None,
            None,
            true,
        )
        .await;

        let sem = Arc::new(Semaphore::new(MAX_CONCURRENT_PAGES));
        let done_counter = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let bytes_counter = Arc::new(std::sync::atomic::AtomicU64::new(0));
        let started = Instant::now();
        let mut join_set = tokio::task::JoinSet::new();

        for (idx, p) in pages_arr.into_iter().enumerate() {
            let p_url = p.get("url").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let p_img = p.get("imageUrl").and_then(|v| v.as_str()).unwrap_or("").to_string();
            let sem = sem.clone();
            let bridge = self.bridge.clone();
            let cache = self.cache.clone();
            let trust_c = trust.clone();
            let jar_c = jar_name.clone();
            let pkg_c = ext_pkg.clone();
            let cls_c = ext_cls.clone();
            let sid_c = sid.clone();
            let cancel_c = cancel.clone();
            let pause_c = pause.clone();
            let done_c = done_counter.clone();
            let bytes_c = bytes_counter.clone();
            join_set.spawn(async move {
                if cancel_c.load(Ordering::SeqCst) { return Err("__CANCELED__".to_string()); }
                if pause_c.load(Ordering::SeqCst) { return Err("__PAUSED__".to_string()); }
                let _permit = sem.acquire().await.map_err(|_| "__CANCELED__".to_string())?;
                use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
                let cache_key = GlobalCacheManager::hash_key("page", &format!("{sid_c}\n{p_url}\n{p_img}"));
                let mut last_err = String::new();
                for attempt in 0..3 {
                    if cancel_c.load(Ordering::SeqCst) { return Err("__CANCELED__".to_string()); }
                    if pause_c.load(Ordering::SeqCst) { return Err("__PAUSED__".to_string()); }
                    let res = cache
                        .get_or_fetch("pages", &cache_key, || {
                            let bridge = bridge.clone();
                            let trust_c = trust_c.clone();
                            let jar_c = jar_c.clone();
                            let pkg_c = pkg_c.clone();
                            let cls_c = cls_c.clone();
                            let sid_c = sid_c.clone();
                            let p_url = p_url.clone();
                            let p_img = p_img.clone();
                            async move {
                                let val = bridge
                                    .ensure_loaded_and_call(
                                        &trust_c,
                                        &jar_c,
                                        &pkg_c,
                                        &cls_c,
                                        "fetch_image",
                                        json!({
                                            "sourceId": sid_c,
                                            "index": idx as i32,
                                            "url": p_url,
                                            "imageUrl": p_img,
                                        }),
                                    )
                                    .await?;
                                let mime = val.get("mime").and_then(|v| v.as_str()).unwrap_or("image/jpeg").to_string();
                                let b64 = val.get("dataBase64").and_then(|v| v.as_str()).unwrap_or("");
                                let bytes = B64.decode(b64).map_err(|e| format!("Imagem inválida p{}: {e}", idx + 1))?;
                                if bytes.is_empty() {
                                    return Err(format!("Imagem vazia retornada na página {}", idx + 1));
                                }
                                Ok(CachedBlob { mime, bytes })
                            }
                        })
                        .await;
                    match res {
                        Ok(blob) if !blob.bytes.is_empty() => {
                            let ext = match blob.mime.as_str() {
                                "image/png" => "png",
                                "image/webp" => "webp",
                                "image/gif" => "gif",
                                _ => "jpg",
                            };
                            bytes_c.fetch_add(blob.bytes.len() as u64, Ordering::Relaxed);
                            done_c.fetch_add(1, Ordering::Relaxed);
                            return Ok::<(usize, String, Vec<u8>), String>((idx, ext.into(), blob.bytes));
                        }
                        Ok(_) => last_err = format!("Página {} vazia.", idx + 1),
                        Err(e) => {
                            last_err = e;
                            if attempt < 2 && crate::is_transient_download_error(&last_err) {
                                tokio::time::sleep(Duration::from_millis(500 * (attempt as u64 + 1))).await;
                                continue;
                            }
                            return Err(last_err);
                        }
                    }
                }
                Err(last_err)
            });
        }

        let mut ordered: Vec<Option<(String, Vec<u8>)>> = vec![None; total_pages];
        while let Some(joined) = join_set.join_next().await {
            match joined {
                Ok(Ok((idx, ext, bytes))) => {
                    ordered[idx] = Some((ext, bytes));
                    let done = done_counter.load(Ordering::Relaxed);
                    let bd = bytes_counter.load(Ordering::Relaxed);
                    let elapsed = started.elapsed().as_secs_f64().max(0.1);
                    let pct = (done as f32 / total_pages as f32) * 100.0;
                    self.update_task_state(
                        &row.id,
                        Some("downloading"),
                        Some(Some(pct)),
                        Some(bd),
                        None,
                        Some(done),
                        Some(Some(total_pages)),
                        (bd as f64 / elapsed) as u64,
                        None,
                        None,
                        done == total_pages,
                    )
                    .await;
                }
                Ok(Err(e)) => {
                    join_set.abort_all();
                    return Err(e);
                }
                Err(e) => {
                    join_set.abort_all();
                    return Err(format!("Download interrompido: {e}"));
                }
            }
        }

        let mut pages = Vec::with_capacity(total_pages);
        for (i, slot) in ordered.into_iter().enumerate() {
            pages.push(slot.ok_or_else(|| format!("Página {} ausente.", i + 1))?);
        }
        let cfg = storage::load_config(&self.data_root);
        let as_cbz = row.save_as_cbz.unwrap_or(cfg.save_as_cbz);
        let saved_path = storage::save_chapter_pages(
            &cfg,
            "manga",
            &row.source_name,
            &row.work_title,
            &row.item_name,
            &pages,
            as_cbz,
        )?;
        storage::write_download_sidecar(
            &saved_path,
            &DownloadSidecarMeta {
                media_type: "manga".into(),
                source_id: row.source_id.clone(),
                source_name: row.source_name.clone(),
                work_title: row.work_title.clone(),
                item_name: row.item_name.clone(),
                item_url: row.item_url.clone(),
                subtitle_paths: vec![],
                size_bytes: storage::path_size_bytes(&saved_path),
            },
        );
        Ok(saved_path.to_string_lossy().into_owned())
    }

    async fn extract_anime_candidates(
        &self,
        trust: &str,
        jar_name: &str,
        ext_pkg: &str,
        ext_cls: &str,
        source_id: &str,
        item_url: &str,
        all_hosters: bool,
    ) -> Result<Vec<(String, HashMap<String, String>, Vec<String>)>, String> {
        let val = self
            .bridge
            .ensure_loaded_and_call(
                trust,
                jar_name,
                ext_pkg,
                ext_cls,
                "anime_videos",
                json!({
                    "sourceId": source_id,
                    "url": item_url,
                    "allHosters": all_hosters,
                    "forceRefresh": all_hosters,
                }),
            )
            .await?;
        let vids = val
            .get("videos")
            .and_then(|v| v.as_array())
            .cloned()
            .unwrap_or_default();
        let mut out = Vec::new();
        for v in vids {
            let u = v.get("url").and_then(|x| x.as_str()).unwrap_or("").trim().to_string();
            if u.is_empty() { continue; }
            let mut hdrs = HashMap::new();
            if let Some(hobj) = v.get("headers").and_then(|x| x.as_object()) {
                for (k, hv) in hobj {
                    if let Some(hs) = hv.as_str() { hdrs.insert(k.clone(), hs.to_string()); }
                }
            }
            let subs = v.get("subtitleTracks")
                .and_then(|x| x.as_array())
                .map(|sa| sa.iter().filter_map(|t| t.get("url").and_then(|x| x.as_str()).map(str::to_string)).collect())
                .unwrap_or_default();
            out.push((u, hdrs, subs));
        }
        Ok(out)
    }

    async fn download_anime(
        &self,
        row: &DownloadQueueRowDto,
        cancel: Arc<AtomicBool>,
        pause: Arc<AtomicBool>,
    ) -> Result<String, String> {
        let mut tried_urls: HashSet<String> = HashSet::new();
        let mut candidate_urls: Vec<(String, HashMap<String, String>, Vec<String>)> = Vec::new();
        let ext_meta = if !row.direct_url.trim().is_empty() {
            let hdrs: HashMap<String, String> = serde_json::from_str(&row.headers_json).unwrap_or_default();
            let subs: Vec<String> = serde_json::from_str(&row.subtitle_urls_json).unwrap_or_default();
            candidate_urls.push((row.direct_url.trim().to_string(), hdrs, subs));
            None
        } else {
            let meta = self.resolve_ext_meta(row).await?;
            // AD3-03 CRITICAL: Anime ALWAYS calls `anime_videos`, NEVER `page_list`!
            candidate_urls = self
                .extract_anime_candidates(&meta.0, &meta.1, &meta.2, &meta.3, &row.source_id, &row.item_url, false)
                .await?;
            Some(meta)
        };

        let mut last_err = String::new();
        for (video_url, headers, sub_urls) in candidate_urls {
            if cancel.load(Ordering::SeqCst) { return Err("__CANCELED__".into()); }
            if pause.load(Ordering::SeqCst) { return Err("__PAUSED__".into()); }
            tried_urls.insert(video_url.clone());
            match self.download_video_to_media_root("anime", row, &video_url, &headers, &sub_urls, cancel.clone(), pause.clone()).await {
                Ok(p) => return Ok(p),
                Err(e) if e == "__CANCELED__" || e == "__PAUSED__" => return Err(e),
                Err(e) => last_err = e,
            }
        }

        // One automatic fallback RPC with `allHosters: true` when default pass yields no playable URL or all failed.
        if let Some((trust, jar_name, ext_pkg, ext_cls)) = ext_meta {
            if cancel.load(Ordering::SeqCst) { return Err("__CANCELED__".into()); }
            if pause.load(Ordering::SeqCst) { return Err("__PAUSED__".into()); }
            if let Ok(extra) = self
                .extract_anime_candidates(&trust, &jar_name, &ext_pkg, &ext_cls, &row.source_id, &row.item_url, true)
                .await
            {
                for (video_url, headers, sub_urls) in extra {
                    if tried_urls.contains(&video_url) { continue; }
                    if cancel.load(Ordering::SeqCst) { return Err("__CANCELED__".into()); }
                    if pause.load(Ordering::SeqCst) { return Err("__PAUSED__".into()); }
                    match self.download_video_to_media_root("anime", row, &video_url, &headers, &sub_urls, cancel.clone(), pause.clone()).await {
                        Ok(p) => return Ok(p),
                        Err(e) if e == "__CANCELED__" || e == "__PAUSED__" => return Err(e),
                        Err(e) => last_err = e,
                    }
                }
            }
        }

        if tried_urls.is_empty() && last_err.is_empty() {
            return Err("Nenhum servidor de vídeo baixável encontrado para este episódio.".into());
        }
        Err(if last_err.is_empty() { "Falha ao baixar episódio de todos os servidores.".into() } else { last_err })
    }

    async fn download_streaming(
        &self,
        row: &DownloadQueueRowDto,
        cancel: Arc<AtomicBool>,
        pause: Arc<AtomicBool>,
    ) -> Result<String, String> {
        let video_url = row.direct_url.trim().to_string();
        if video_url.is_empty() || (!video_url.starts_with("http://") && !video_url.starts_with("https://")) {
            return Err("Este item de Streaming não fornece uma URL HTTP/HLS baixável diretamente.".into());
        }
        let hdrs: HashMap<String, String> = serde_json::from_str(&row.headers_json).unwrap_or_default();
        let subs: Vec<String> = serde_json::from_str(&row.subtitle_urls_json).unwrap_or_default();
        self.download_video_to_media_root("streaming", row, &video_url, &hdrs, &subs, cancel, pause).await
    }

    async fn download_video_to_media_root(
        &self,
        media_type: &str,
        row: &DownloadQueueRowDto,
        video_url: &str,
        headers: &HashMap<String, String>,
        sub_urls: &[String],
        cancel: Arc<AtomicBool>,
        pause: Arc<AtomicBool>,
    ) -> Result<String, String> {
        let cfg = storage::load_config(&self.data_root);
        let root = storage::media_root_dir(&cfg, media_type);
        let work_dir = root
            .join(storage::sanitize_segment(&row.source_name))
            .join(storage::sanitize_segment(&row.work_title));
        std::fs::create_dir_all(&work_dir).map_err(|e| format!("Falha criando pasta do vídeo: {e}"))?;
        let base_seg = storage::sanitize_segment(&row.item_name);

        let is_hls = video_url.to_ascii_lowercase().contains(".m3u8");
        let saved_path = if is_hls {
            self.download_hls_stream(row, &work_dir, &base_seg, video_url, headers, cancel, pause).await?
        } else {
            let ext = if video_url.to_ascii_lowercase().contains(".mkv") {
                "mkv"
            } else if video_url.to_ascii_lowercase().contains(".webm") {
                "webm"
            } else {
                "mp4"
            };
            let dst = work_dir.join(format!("{base_seg}.{ext}"));
            match self.download_http_range_file(row, &dst, video_url, headers, cancel.clone(), pause.clone()).await {
                Ok(()) => dst,
                Err(e) if e == "__IS_HLS__" => {
                    self.download_hls_stream(row, &work_dir, &base_seg, video_url, headers, cancel, pause).await?
                }
                Err(e) => return Err(e),
            }
        };

        // Best-effort download external subtitles next to the video so offline playback stays complete.
        let mut local_subs = Vec::new();
        for (i, su) in sub_urls.iter().enumerate() {
            let s = su.trim();
            if !s.starts_with("http://") && !s.starts_with("https://") { continue; }
            let ext = if s.to_ascii_lowercase().contains(".ass") {
                "ass"
            } else if s.to_ascii_lowercase().contains(".vtt") {
                "vtt"
            } else {
                "srt"
            };
            let sub_dst = work_dir.join(format!("{base_seg}.sub{i}.{ext}"));
            if let Ok(resp) = self.http.get(s).send().await {
                if resp.status().is_success() {
                    if let Ok(b) = resp.bytes().await {
                        if !b.is_empty() && std::fs::write(&sub_dst, &b).is_ok() {
                            local_subs.push(sub_dst.to_string_lossy().into_owned());
                        }
                    }
                }
            }
        }

        let sz = std::fs::metadata(&saved_path).map(|m| m.len()).unwrap_or(0);
        if sz < 1024 {
            let _ = std::fs::remove_file(&saved_path);
            return Err("Arquivo de vídeo baixado está vazio ou corrompido.".into());
        }
        storage::write_download_sidecar(
            &saved_path,
            &DownloadSidecarMeta {
                media_type: media_type.into(),
                source_id: row.source_id.clone(),
                source_name: row.source_name.clone(),
                work_title: row.work_title.clone(),
                item_name: row.item_name.clone(),
                item_url: row.item_url.clone(),
                subtitle_paths: local_subs,
                size_bytes: sz,
            },
        );
        Ok(saved_path.to_string_lossy().into_owned())
    }

    async fn download_http_range_file(
        &self,
        row: &DownloadQueueRowDto,
        dst: &Path,
        url: &str,
        headers: &HashMap<String, String>,
        cancel: Arc<AtomicBool>,
        pause: Arc<AtomicBool>,
    ) -> Result<(), String> {
        let part = dst.with_extension(format!(
            "{}.noxtmp",
            dst.extension().and_then(|e| e.to_str()).unwrap_or("mp4")
        ));
        let mut existing_len = std::fs::metadata(&part).map(|m| m.len()).unwrap_or(0);
        let mut req = self.http.get(url);
        for (k, v) in headers {
            if !k.eq_ignore_ascii_case("host") {
                req = req.header(k, v);
            }
        }
        if existing_len > 0 {
            req = req.header("Range", format!("bytes={existing_len}-"));
        }
        let mut resp = req.send().await.map_err(|e| format!("Falha HTTP baixando vídeo: {e}"))?;
        let status = resp.status();
        if status.as_u16() == 416 {
            existing_len = 0;
            let _ = std::fs::remove_file(&part);
            let mut retry_req = self.http.get(url);
            for (k, v) in headers {
                if !k.eq_ignore_ascii_case("host") {
                    retry_req = retry_req.header(k, v);
                }
            }
            resp = retry_req.send().await.map_err(|e| format!("Falha HTTP retry: {e}"))?;
        }
        if !resp.status().is_success() {
            return Err(format!("HTTP {} ao baixar vídeo.", resp.status().as_u16()));
        }
        let ct_low = resp
            .headers()
            .get(reqwest::header::CONTENT_TYPE)
            .and_then(|v| v.to_str().ok())
            .unwrap_or("")
            .to_ascii_lowercase();
        if ct_low.contains("mpegurl") {
            let _ = std::fs::remove_file(&part);
            return Err("__IS_HLS__".into());
        }
        let is_partial = resp.status().as_u16() == 206;
        let total_opt = resp
            .content_length()
            .map(|cl| if is_partial { existing_len + cl } else { cl });
        let mut first_chunk_checked = is_partial && existing_len > 0;
        let mut file: Option<tokio::fs::File> = None;
        let mut done = existing_len;
        let started = Instant::now();
        self.update_task_state(
            &row.id,
            Some("downloading"),
            Some(total_opt.filter(|t| *t > 0).map(|t| (done as f32 / t as f32) * 100.0)),
            Some(done),
            Some(total_opt),
            None,
            None,
            0,
            None,
            None,
            true,
        )
        .await;
        loop {
            if cancel.load(Ordering::SeqCst) {
                drop(file);
                let _ = std::fs::remove_file(&part);
                return Err("__CANCELED__".into());
            }
            if pause.load(Ordering::SeqCst) {
                if let Some(ref mut f) = file {
                    let _ = f.flush().await;
                }
                return Err("__PAUSED__".into());
            }
            match resp.chunk().await {
                Ok(Some(chunk)) => {
                    if !first_chunk_checked {
                        first_chunk_checked = true;
                        let head = chunk.iter().copied().skip_while(|b| *b == 0xEF || *b == 0xBB || *b == 0xBF || b.is_ascii_whitespace()).take(7).collect::<Vec<u8>>();
                        if head == b"#EXTM3U" {
                            let _ = std::fs::remove_file(&part);
                            return Err("__IS_HLS__".into());
                        }
                    }
                    if file.is_none() {
                        let opened = if is_partial && existing_len > 0 {
                            tokio::fs::OpenOptions::new().create(true).append(true).open(&part).await.map_err(|e| e.to_string())?
                        } else {
                            existing_len = 0;
                            tokio::fs::File::create(&part).await.map_err(|e| e.to_string())?
                        };
                        file = Some(opened);
                    }
                    let f = file.as_mut().unwrap();
                    f.write_all(&chunk).await.map_err(|e| e.to_string())?;
                    done += chunk.len() as u64;
                    let elapsed = started.elapsed().as_secs_f64().max(0.1);
                    let pct = total_opt.filter(|t| *t > 0).map(|t| (done as f32 / t as f32) * 100.0);
                    let speed = ((done.saturating_sub(existing_len)) as f64 / elapsed) as u64;
                    self.update_task_state(&row.id, Some("downloading"), Some(pct), Some(done), Some(total_opt), None, None, speed, None, None, false).await;
                }
                Ok(None) => break,
                Err(e) => {
                    if let Some(ref mut f) = file {
                        let _ = f.flush().await;
                    }
                    return Err(format!("Falha lendo fluxo de vídeo: {e}"));
                }
            }
        }
        let mut f = file.ok_or_else(|| "Resposta HTTP vazia ao baixar vídeo.".to_string())?;
        f.flush().await.map_err(|e| e.to_string())?;
        drop(f);
        std::fs::rename(&part, dst).map_err(|e| format!("Falha finalizando arquivo de vídeo: {e}"))?;
        Ok(())
    }

    async fn download_hls_stream(
        &self,
        row: &DownloadQueueRowDto,
        work_dir: &Path,
        base_seg: &str,
        playlist_url: &str,
        headers: &HashMap<String, String>,
        cancel: Arc<AtomicBool>,
        pause: Arc<AtomicBool>,
    ) -> Result<PathBuf, String> {
        let fetch_text = |u: String| {
            let client = self.http.clone();
            let hdrs = headers.clone();
            async move {
                let mut req = client.get(&u);
                for (k, v) in &hdrs {
                    if !k.eq_ignore_ascii_case("host") { req = req.header(k, v); }
                }
                let resp = req.send().await.map_err(|e| format!("Erro HLS: {e}"))?;
                if !resp.status().is_success() {
                    return Err(format!("HTTP {} lendo playlist HLS.", resp.status().as_u16()));
                }
                resp.text().await.map_err(|e| e.to_string())
            }
        };

        let mut cur_url = playlist_url.to_string();
        let mut body = fetch_text(cur_url.clone()).await?;
        if body.contains("#EXT-X-STREAM-INF") {
            let base = url::Url::parse(&cur_url).map_err(|e| e.to_string())?;
            let mut best: Option<(u64, String)> = None;
            let mut last_bw: u64 = 0;
            for line in body.lines() {
                let t = line.trim();
                if t.starts_with("#EXT-X-STREAM-INF") {
                    last_bw = t
                        .split(',')
                        .find_map(|part| part.trim().strip_prefix("BANDWIDTH="))
                        .and_then(|v| v.parse::<u64>().ok())
                        .unwrap_or(0);
                } else if !t.is_empty() && !t.starts_with('#') {
                    if let Ok(resolved) = base.join(t) {
                        if best.as_ref().map(|(b, _)| last_bw >= *b).unwrap_or(true) {
                            best = Some((last_bw, resolved.to_string()));
                        }
                    }
                    last_bw = 0;
                }
            }
            if let Some((_, media_url)) = best {
                cur_url = media_url;
                body = fetch_text(cur_url.clone()).await?;
            }
        }
        // Reject DRM-protected playlists cleanly instead of producing broken files.
        let low_body = body.to_ascii_lowercase();
        if low_body.contains("sample-aes") || low_body.contains("widevine") || low_body.contains("playready") || low_body.contains("fairplay") {
            return Err("Stream protegido por DRM; download não suportado.".into());
        }
        let has_aes128 = low_body.contains("#ext-x-key:method=aes-128");
        if has_aes128 {
            // Let ffmpeg handle standard non-DRM AES-128 HLS when available.
            let dst = work_dir.join(format!("{base_seg}.mp4"));
            let tmp = work_dir.join(format!("{base_seg}.noxtmp.mp4"));
            let mut cmd = tokio::process::Command::new("ffmpeg");
            cmd.arg("-y").arg("-loglevel").arg("error");
            if !headers.is_empty() {
                let hdr_blob = headers
                    .iter()
                    .map(|(k, v)| format!("{k}: {v}\r\n"))
                    .collect::<String>();
                cmd.arg("-headers").arg(hdr_blob);
            }
            cmd.arg("-i").arg(&cur_url).arg("-c").arg("copy").arg("-bsf:a").arg("aac_adtstoasc").arg(&tmp);
            self.update_task_state(&row.id, Some("downloading"), Some(None), None, None, None, None, 0, None, None, true).await;
            let mut child = cmd.spawn().map_err(|e| format!("ffmpeg indisponível para HLS AES-128: {e}"))?;
            let status = loop {
                if cancel.load(Ordering::SeqCst) {
                    let _ = child.kill().await;
                    let _ = child.wait().await;
                    let _ = std::fs::remove_file(&tmp);
                    return Err("__CANCELED__".into());
                }
                if pause.load(Ordering::SeqCst) {
                    let _ = child.kill().await;
                    let _ = child.wait().await;
                    let _ = std::fs::remove_file(&tmp);
                    return Err("__PAUSED__".into());
                }
                match child.try_wait() {
                    Ok(Some(s)) => break s,
                    Ok(None) => tokio::time::sleep(Duration::from_millis(200)).await,
                    Err(e) => {
                        let _ = child.kill().await;
                        let _ = std::fs::remove_file(&tmp);
                        return Err(format!("Erro monitorando ffmpeg HLS AES-128: {e}"));
                    }
                }
            };
            if !status.success() {
                let _ = std::fs::remove_file(&tmp);
                return Err("Falha ao remuxar stream HLS AES-128 com ffmpeg.".into());
            }
            std::fs::rename(&tmp, &dst).map_err(|e| e.to_string())?;
            return Ok(dst);
        }

        let base = url::Url::parse(&cur_url).map_err(|e| e.to_string())?;
        let mut segments = Vec::new();
        for line in body.lines() {
            let t = line.trim();
            if t.is_empty() || t.starts_with('#') { continue; }
            if let Ok(resolved) = base.join(t) {
                segments.push(resolved.to_string());
            }
        }
        if segments.is_empty() {
            return Err("Playlist HLS não contém segmentos de vídeo.".into());
        }
        let total = segments.len();
        let ts_tmp = work_dir.join(format!("{base_seg}.noxtmp.ts"));
        let seg_dir = work_dir.join(format!(".{base_seg}.segs"));
        let _ = std::fs::create_dir_all(&seg_dir);
        self.update_task_state(
            &row.id,
            Some("downloading"),
            Some(Some(0.0)),
            Some(0),
            Some(None),
            Some(0),
            Some(Some(total)),
            0,
            None,
            None,
            true,
        )
        .await;

        let sem = Arc::new(Semaphore::new(MAX_CONCURRENT_HLS_SEGMENTS));
        let done_c = Arc::new(std::sync::atomic::AtomicUsize::new(0));
        let bytes_c = Arc::new(std::sync::atomic::AtomicU64::new(0));
        let started = Instant::now();
        let mut set = tokio::task::JoinSet::new();
        for (idx, seg_url) in segments.into_iter().enumerate() {
            let seg_path = seg_dir.join(format!("{idx:06}.ts"));
            if seg_path.is_file() && std::fs::metadata(&seg_path).map(|m| m.len()).unwrap_or(0) > 0 {
                done_c.fetch_add(1, Ordering::Relaxed);
                continue;
            }
            let sem = sem.clone();
            let client = self.http.clone();
            let hdrs = headers.clone();
            let cancel_c = cancel.clone();
            let pause_c = pause.clone();
            let dcnt = done_c.clone();
            let bcnt = bytes_c.clone();
            set.spawn(async move {
                if cancel_c.load(Ordering::SeqCst) { return Err("__CANCELED__".to_string()); }
                if pause_c.load(Ordering::SeqCst) { return Err("__PAUSED__".to_string()); }
                let _p = sem.acquire().await.map_err(|_| "__CANCELED__".to_string())?;
                for attempt in 0..3 {
                    if cancel_c.load(Ordering::SeqCst) { return Err("__CANCELED__".to_string()); }
                    if pause_c.load(Ordering::SeqCst) { return Err("__PAUSED__".to_string()); }
                    let mut req = client.get(&seg_url);
                    for (k, v) in &hdrs {
                        if !k.eq_ignore_ascii_case("host") { req = req.header(k, v); }
                    }
                    match req.send().await {
                        Ok(r) if r.status().is_success() => {
                            if let Ok(b) = r.bytes().await {
                                if !b.is_empty() {
                                    std::fs::write(&seg_path, &b).map_err(|e| e.to_string())?;
                                    bcnt.fetch_add(b.len() as u64, Ordering::Relaxed);
                                    dcnt.fetch_add(1, Ordering::Relaxed);
                                    return Ok(());
                                }
                            }
                        }
                        _ if attempt < 2 => {
                            tokio::time::sleep(Duration::from_millis(400 * (attempt as u64 + 1))).await;
                            continue;
                        }
                        Ok(r) => return Err(format!("HTTP {} no segmento HLS {}", r.status().as_u16(), idx + 1)),
                        Err(e) => return Err(format!("Erro segmento HLS {}: {e}", idx + 1)),
                    }
                }
                Err(format!("Falha no segmento HLS {}", idx + 1))
            });
        }
        while let Some(res) = set.join_next().await {
            match res {
                Ok(Ok(())) => {
                    let done = done_c.load(Ordering::Relaxed);
                    let bd = bytes_c.load(Ordering::Relaxed);
                    let elapsed = started.elapsed().as_secs_f64().max(0.1);
                    let pct = (done as f32 / total as f32) * 100.0;
                    self.update_task_state(&row.id, Some("downloading"), Some(Some(pct)), Some(bd), None, Some(done), Some(Some(total)), (bd as f64 / elapsed) as u64, None, None, done == total).await;
                }
                Ok(Err(e)) => {
                    set.abort_all();
                    if e == "__CANCELED__" { let _ = std::fs::remove_dir_all(&seg_dir); }
                    return Err(e);
                }
                Err(e) => {
                    set.abort_all();
                    return Err(format!("Segmento HLS abortado: {e}"));
                }
            }
        }
        // Concatenate segments into contiguous `.ts`
        {
            use std::io::Write;
            let mut out = std::fs::File::create(&ts_tmp).map_err(|e| e.to_string())?;
            for idx in 0..total {
                let sp = seg_dir.join(format!("{idx:06}.ts"));
                let bytes = std::fs::read(&sp).map_err(|e| format!("Segmento {idx} ausente: {e}"))?;
                out.write_all(&bytes).map_err(|e| e.to_string())?;
            }
            out.flush().map_err(|e| e.to_string())?;
        }
        let _ = std::fs::remove_dir_all(&seg_dir);

        // Remux cleanly to `.mp4` with `-c copy` if `ffmpeg` is installed; otherwise keep `.ts`.
        let mp4_dst = work_dir.join(format!("{base_seg}.mp4"));
        let mp4_tmp = work_dir.join(format!("{base_seg}.noxremux.mp4"));
        let remux_ok = tokio::process::Command::new("ffmpeg")
            .args(["-y", "-loglevel", "error", "-i"])
            .arg(&ts_tmp)
            .args(["-c", "copy", "-bsf:a", "aac_adtstoasc"])
            .arg(&mp4_tmp)
            .status()
            .await
            .map(|s| s.success())
            .unwrap_or(false);
        if remux_ok && std::fs::metadata(&mp4_tmp).map(|m| m.len()).unwrap_or(0) > 1024 {
            let _ = std::fs::remove_file(&ts_tmp);
            std::fs::rename(&mp4_tmp, &mp4_dst).map_err(|e| e.to_string())?;
            Ok(mp4_dst)
        } else {
            let _ = std::fs::remove_file(&mp4_tmp);
            let ts_dst = work_dir.join(format!("{base_seg}.ts"));
            std::fs::rename(&ts_tmp, &ts_dst).map_err(|e| e.to_string())?;
            Ok(ts_dst)
        }
    }

    async fn download_novel(
        &self,
        row: &DownloadQueueRowDto,
        cancel: Arc<AtomicBool>,
        _pause: Arc<AtomicBool>,
    ) -> Result<String, String> {
        let (plugin_url, js_path) = if row.pkg_name.starts_with("http") {
            (row.pkg_name.clone(), String::new())
        } else if let Ok(ext) = self.db.get_extension(&row.pkg_name) {
            (ext.repo_url, ext.jar_path)
        } else {
            (String::new(), String::new())
        };
        let safe_plugin_url = crate::sanitize_novel_plugin_url(&plugin_url);
        let worker_js_path = crate::stage_novel_js_for_worker(&self.bridge, &js_path);
        let mut rpc_params = json!({ "pluginUrl": safe_plugin_url, "url": row.item_url });
        if !worker_js_path.is_empty() {
            rpc_params["jsPath"] = json!(worker_js_path);
        }
        let res = self
            .bridge
            .call_rpc("__novel_rhino__", "novel_chapter_content", rpc_params)
            .await?;
        if cancel.load(Ordering::SeqCst) { return Err("__CANCELED__".into()); }
        let raw_content = res
            .get("html")
            .and_then(|v| v.as_str())
            .filter(|s| !s.trim().is_empty())
            .or_else(|| res.get("text").and_then(|v| v.as_str()))
            .unwrap_or("");
        if raw_content.trim().is_empty() {
            return Err("Capítulo de Light Novel vazio.".into());
        }
        let sanitized = crate::local_source::sanitize_novel_html(raw_content);
        let text = expand_novel_img_tokens(&sanitized);
        let cfg = storage::load_config(&self.data_root);
        let root = storage::media_root_dir(&cfg, "novel");
        let work_dir = root
            .join(storage::sanitize_segment(&row.source_name))
            .join(storage::sanitize_segment(&row.work_title));
        std::fs::create_dir_all(&work_dir).map_err(|e| format!("Falha criando pasta da novel: {e}"))?;
        let base_seg = storage::sanitize_segment(&row.item_name);
        let dst = work_dir.join(format!("{base_seg}.html"));
        let tmp = work_dir.join(format!("{base_seg}.html.noxtmp"));
        let localized_html = self.localize_novel_images(&text, &work_dir, &base_seg, &row.item_url, cancel.clone()).await;
        if cancel.load(Ordering::SeqCst) { return Err("__CANCELED__".into()); }
        let doc = format!(
            "<!doctype html><html lang=\"pt-BR\"><head><meta charset=\"utf-8\"><title>{}</title></head><body>{}</body></html>",
            row.item_name.replace('<', "&lt;"),
            localized_html
        );
        std::fs::write(&tmp, doc.as_bytes()).map_err(|e| e.to_string())?;
        std::fs::rename(&tmp, &dst).map_err(|e| e.to_string())?;
        let sz = std::fs::metadata(&dst).map(|m| m.len()).unwrap_or(0);
        storage::write_download_sidecar(
            &dst,
            &DownloadSidecarMeta {
                media_type: "novel".into(),
                source_id: row.source_id.clone(),
                source_name: row.source_name.clone(),
                work_title: row.work_title.clone(),
                item_name: row.item_name.clone(),
                item_url: row.item_url.clone(),
                subtitle_paths: vec![],
                size_bytes: sz,
            },
        );
        Ok(dst.to_string_lossy().into_owned())
    }

    async fn localize_novel_images(
        &self,
        html: &str,
        work_dir: &Path,
        base_seg: &str,
        chapter_url: &str,
        cancel: Arc<AtomicBool>,
    ) -> String {
        let lower = html.to_ascii_lowercase();
        let bytes = html.as_bytes();
        let mut out = String::with_capacity(html.len());
        let mut cursor = 0usize;
        let mut img_idx = 0usize;
        let assets_folder = format!("{base_seg}_assets");
        let base_parsed = url::Url::parse(chapter_url).ok();

        while let Some(rel_pos) = lower[cursor..].find("<img") {
            let tag_start = cursor + rel_pos;
            let Some(rel_end) = html[tag_start..].find('>') else { break };
            let tag_end = tag_start + rel_end + 1;
            out.push_str(&html[cursor..tag_start]);
            let tag = &html[tag_start..tag_end];
            let tag_low = &lower[tag_start..tag_end];

            let mut replaced = None;
            if let Some(src_pos) = tag_low.find("src=") {
                let val_start = src_pos + 4;
                if val_start < tag.len() {
                    let q = bytes[tag_start + val_start];
                    let (inner_start, inner_end) = if q == b'"' || q == b'\'' {
                        let s = val_start + 1;
                        let e = tag[s..].find(q as char).map(|p| s + p).unwrap_or(tag.len());
                        (s, e)
                    } else {
                        let s = val_start;
                        let e = tag[s..].find(|c: char| c.is_whitespace() || c == '>' || c == '/').map(|p| s + p).unwrap_or(tag.len());
                        (s, e)
                    };
                    let raw_src = tag[inner_start..inner_end].trim().replace("&amp;", "&");
                    let abs_opt = if raw_src.starts_with("http://") || raw_src.starts_with("https://") {
                        Some(raw_src.clone())
                    } else if raw_src.starts_with("//") {
                        Some(format!("https:{raw_src}"))
                    } else if !raw_src.is_empty() && !raw_src.starts_with("data:") && !raw_src.starts_with("blob:") {
                        base_parsed.as_ref().and_then(|b| b.join(&raw_src).ok().map(|u| u.to_string()))
                    } else {
                        None
                    };
                    if let Some(abs_url) = abs_opt {
                        if !cancel.load(Ordering::SeqCst) {
                            if let Ok(resp) = self.http.get(&abs_url).send().await {
                                if resp.status().is_success() {
                                    let ct = resp
                                        .headers()
                                        .get(reqwest::header::CONTENT_TYPE)
                                        .and_then(|v| v.to_str().ok())
                                        .unwrap_or("")
                                        .to_ascii_lowercase();
                                    let ext = if ct.contains("png") || abs_url.to_ascii_lowercase().contains(".png") {
                                        "png"
                                    } else if ct.contains("webp") || abs_url.to_ascii_lowercase().contains(".webp") {
                                        "webp"
                                    } else if ct.contains("gif") || abs_url.to_ascii_lowercase().contains(".gif") {
                                        "gif"
                                    } else {
                                        "jpg"
                                    };
                                    if let Ok(img_bytes) = resp.bytes().await {
                                        if !img_bytes.is_empty() && img_bytes.len() <= 20 * 1024 * 1024 {
                                            let assets_dir = work_dir.join(&assets_folder);
                                            if std::fs::create_dir_all(&assets_dir).is_ok() {
                                                let file_name = format!("img_{img_idx}.{ext}");
                                                let dst_img = assets_dir.join(&file_name);
                                                if std::fs::write(&dst_img, &img_bytes).is_ok() {
                                                    img_idx += 1;
                                                    let rel_ref = format!("{assets_folder}/{file_name}");
                                                    replaced = Some(format!("{}{}{}", &tag[..inner_start], rel_ref, &tag[inner_end..]));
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
            out.push_str(replaced.as_deref().unwrap_or(tag));
            cursor = tag_end;
        }
        out.push_str(&html[cursor..]);
        out
    }

    pub(crate) fn is_only_over_wifi_enabled(db: &AppDb) -> bool {
        db.get_setting("downloads.onlyOverWifi")
            .ok()
            .flatten()
            .and_then(|raw| serde_json::from_str::<bool>(&raw).ok())
            .unwrap_or(false)
    }

    pub(crate) fn should_block_for_wifi_policy(only_over_wifi: bool, network_metered: bool) -> bool {
        only_over_wifi && network_metered
    }

    /// Detects metered connections without false-positives on standard wired/unmetered desktops.
    pub(crate) fn is_current_network_metered() -> bool {
        if std::env::var("NOX_SIMULATE_METERED_NETWORK").ok().as_deref() == Some("1") {
            return true;
        }
        #[cfg(target_os = "linux")]
        {
            if let Ok(out) = std::process::Command::new("nmcli")
                .args(["-t", "-f", "GENERAL.METERED", "dev", "show"])
                .output()
            {
                if out.status.success() {
                    let s = String::from_utf8_lossy(&out.stdout).to_ascii_lowercase();
                    if s.contains("yes") {
                        return true;
                    }
                }
            }
        }
        false
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_over_wifi_policy_blocks_only_when_both_enabled_and_metered() {
        assert!(!DownloadManager::should_block_for_wifi_policy(false, false));
        assert!(!DownloadManager::should_block_for_wifi_policy(false, true));
        assert!(!DownloadManager::should_block_for_wifi_policy(true, false));
        assert!(DownloadManager::should_block_for_wifi_policy(true, true));
    }
}

fn expand_novel_img_tokens(input: &str) -> String {
    const PREFIX: &str = "[[IMG:";
    const SUFFIX: &str = "]]";
    if !input.contains(PREFIX) {
        return input.to_string();
    }
    let mut out = String::with_capacity(input.len());
    let mut cursor = 0usize;
    while let Some(rel) = input[cursor..].find(PREFIX) {
        let start = cursor + rel;
        out.push_str(&input[cursor..start]);
        let url_start = start + PREFIX.len();
        let Some(rel_end) = input[url_start..].find(SUFFIX) else {
            out.push_str(&input[start..]);
            return out;
        };
        let raw_url = input[url_start..url_start + rel_end].trim();
        let lower = raw_url.to_ascii_lowercase();
        let safe = (lower.starts_with("https://") || lower.starts_with("http://") || lower.starts_with("//"))
            && !raw_url.chars().any(|c| c.is_control() || c.is_whitespace());
        if safe {
            let escaped = raw_url
                .replace('&', "&amp;")
                .replace('"', "&quot;")
                .replace('<', "&lt;")
                .replace('>', "&gt;");
            out.push_str(&format!("<img src=\"{escaped}\" alt=\"\" loading=\"lazy\" />"));
        } else {
            out.push_str(&input[start..url_start + rel_end + SUFFIX.len()]);
        }
        cursor = url_start + rel_end + SUFFIX.len();
    }
    out.push_str(&input[cursor..]);
    out
}
