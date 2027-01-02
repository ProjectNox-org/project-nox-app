use crate::sandbox::{build_worker_command, check_sandbox, ResourcePaths, SandboxStatus};
use serde::Serialize;
use serde_json::{json, Value};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::process::Stdio;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::Duration;
#[cfg(target_os = "windows")]
use tokio::fs::File as TokioFile;
use tokio::io::{AsyncBufReadExt, AsyncRead, AsyncWriteExt, BufReader};
#[cfg(not(target_os = "windows"))]
use tokio::process::{Child, ChildStdin, ChildStdout};
use tokio::sync::{oneshot, Mutex};

const MEDIA_RPC_TIMEOUT_SEC: u64 = 18;
const PAGE_LIST_RPC_TIMEOUT_SEC: u64 = 45;
const MAX_CONSECUTIVE_GENERAL_TIMEOUTS: u32 = 2;

#[cfg(not(target_os = "windows"))]
enum WorkerProc {
    Tokio(Child),
}
#[cfg(target_os = "windows")]
enum WorkerProc {
    AppContainer(crate::win_appcontainer::AppContainerProcess),
}

impl WorkerProc {
    fn is_alive(&mut self) -> bool {
        match self {
            #[cfg(not(target_os = "windows"))]
            WorkerProc::Tokio(c) => matches!(c.try_wait(), Ok(None)),
            #[cfg(target_os = "windows")]
            WorkerProc::AppContainer(p) => p.is_alive(),
        }
    }
    fn pid(&self) -> Option<u32> {
        match self {
            #[cfg(not(target_os = "windows"))]
            WorkerProc::Tokio(c) => c.id(),
            #[cfg(target_os = "windows")]
            WorkerProc::AppContainer(p) => Some(p.pid),
        }
    }
    async fn kill_proc(&mut self) {
        match self {
            #[cfg(not(target_os = "windows"))]
            WorkerProc::Tokio(c) => {
                let _ = c.kill().await;
            }
            #[cfg(target_os = "windows")]
            WorkerProc::AppContainer(p) => p.kill(),
        }
    }
    async fn wait_brief(&mut self) -> Result<(), String> {
        match self {
            #[cfg(not(target_os = "windows"))]
            WorkerProc::Tokio(c) => c.wait().await.map(|_| ()).map_err(|e| e.to_string()),
            #[cfg(target_os = "windows")]
            WorkerProc::AppContainer(p) => {
                let _ = p.wait_exit_code(2000)?;
                Ok(())
            }
        }
    }
}

#[cfg(not(target_os = "windows"))]
type PipeIn = ChildStdin;
#[cfg(not(target_os = "windows"))]
type PipeOut = ChildStdout;
#[cfg(target_os = "windows")]
type PipeIn = TokioFile;
#[cfg(target_os = "windows")]
type PipeOut = TokioFile;

enum RpcOutcome {
    Response(Result<Value, String>),
    Cancelled(String),
    TransportDead(String),
}

struct PendingRpc {
    method: String,
    tag: Option<String>,
    tx: oneshot::Sender<RpcOutcome>,
}

type PendingRpcMap = Arc<StdMutex<HashMap<u64, PendingRpc>>>;

fn cancel_pending_matching(
    pending: &PendingRpcMap,
    method_filter: Option<&str>,
    reason: &str,
) -> Vec<u64> {
    cancel_pending_matching_with_tag(pending, method_filter, None, reason)
}

fn cancel_pending_matching_with_tag(
    pending: &PendingRpcMap,
    method_filter: Option<&str>,
    tag_filter: Option<&str>,
    reason: &str,
) -> Vec<u64> {
    let filter = method_filter.map(str::trim).filter(|s| !s.is_empty());
    let tag = tag_filter.map(str::trim).filter(|s| !s.is_empty());
    let mut cancelled_ids = Vec::new();
    let mut waiters = Vec::new();
    if let Ok(mut map) = pending.lock() {
        let keys: Vec<u64> = map
            .iter()
            .filter(|(_, entry)| {
                let method_ok = match filter {
                    Some(m) => entry.method == m,
                    None => !is_control_method(&entry.method),
                };
                let tag_ok = match tag {
                    Some(t) => entry.tag.as_deref() == Some(t),
                    None => true,
                };
                method_ok && tag_ok
            })
            .map(|(id, _)| *id)
            .collect();
        for id in keys {
            if let Some(entry) = map.remove(&id) {
                cancelled_ids.push(id);
                waiters.push(entry.tx);
            }
        }
    }
    for tx in waiters {
        let _ = tx.send(RpcOutcome::Cancelled(reason.to_string()));
    }
    cancelled_ids
}

fn is_isolated_media_method(method: &str) -> bool {
    matches!(method, "fetch_cover" | "fetch_image" | "fetch_page_image")
}

fn is_control_method(method: &str) -> bool {
    matches!(method, "ping" | "keiyoushi_status")
}

fn rpc_timeout_for(method: &str, default_timeout_sec: u64) -> Duration {
    if is_isolated_media_method(method) {
        Duration::from_secs(default_timeout_sec.min(MEDIA_RPC_TIMEOUT_SEC))
    } else if method == "page_list" {
        Duration::from_secs(default_timeout_sec.min(PAGE_LIST_RPC_TIMEOUT_SEC))
    } else {
        Duration::from_secs(default_timeout_sec)
    }
}

fn parse_rpc_response_line(line: &str) -> Result<(Option<u64>, Result<Value, String>), String> {
    let val: Value =
        serde_json::from_str(line).map_err(|e| format!("Resposta IPC inválida: {e}"))?;
    let id = val.get("id").and_then(|v| v.as_u64());
    let result = if val.get("ok").and_then(|v| v.as_bool()) == Some(true) {
        Ok(val.get("result").cloned().unwrap_or(Value::Null))
    } else {
        let code = val
            .pointer("/error/code")
            .and_then(|v| v.as_str())
            .unwrap_or("ERROR");
        let msg = val
            .pointer("/error/message")
            .and_then(|v| v.as_str())
            .unwrap_or("Erro desconhecido");
        Err(format!("[{code}] {msg}"))
    };
    Ok((id, result))
}

fn route_rpc_response(pending: &PendingRpcMap, line: &str) -> Result<bool, String> {
    let (id_opt, result) = parse_rpc_response_line(line)?;
    let Some(id) = id_opt else {
        return Ok(false);
    };
    let waiter = pending.lock().ok().and_then(|mut map| map.remove(&id));
    if let Some(entry) = waiter {
        let _ = entry.tx.send(RpcOutcome::Response(result));
        Ok(true)
    } else {
        Ok(false)
    }
}

fn fail_all_pending(pending: &PendingRpcMap, alive: &AtomicBool, reason: &str) {
    alive.store(false, Ordering::SeqCst);
    let waiters: Vec<PendingRpc> = match pending.lock() {
        Ok(mut map) => map.drain().map(|(_, entry)| entry).collect(),
        Err(poisoned) => poisoned.into_inner().drain().map(|(_, entry)| entry).collect(),
    };
    for entry in waiters {
        let _ = entry.tx.send(RpcOutcome::TransportDead(reason.to_string()));
    }
}

type WvRpcHandler = Arc<
    dyn Fn(Value) -> std::pin::Pin<Box<dyn std::future::Future<Output = Value> + Send>>
        + Send
        + Sync,
>;

fn spawn_stdout_reader<R, W>(
    stdout: R,
    pending: PendingRpcMap,
    alive: Arc<AtomicBool>,
    stdin_writer: Option<Arc<Mutex<W>>>,
    wv_handler: Option<WvRpcHandler>,
    wv_sem: Arc<tokio::sync::Semaphore>,
) -> tokio::task::JoinHandle<()>
where
    R: AsyncRead + Unpin + Send + 'static,
    W: AsyncWriteExt + Unpin + Send + 'static,
{
    tokio::spawn(async move {
        let mut lines = BufReader::new(stdout).lines();
        loop {
            match lines.next_line().await {
                Ok(Some(line)) => {
                    if line.trim().is_empty() {
                        continue;
                    }
                    // R10-03/04: Bidirectional WebView reverse-RPC over multiplexed stdio pipes
                    // (eliminates Windows AppContainer loopback WFP block without extra sockets).
                    if line.contains("\"wvReqId\"") {
                        if let Ok(val) = serde_json::from_str::<Value>(&line) {
                            if let (Some(req_id), Some(wv_rpc)) = (
                                val.get("wvReqId").and_then(|v| v.as_str()).map(str::to_string),
                                val.get("wvRpc").cloned().filter(|v| v.is_object()),
                            ) {
                                let w_opt = stdin_writer.clone();
                                let h_opt = wv_handler.clone();
                                let sem = wv_sem.clone();
                                tokio::spawn(async move {
                                    let _permit = match sem.acquire_owned().await {
                                        Ok(p) => p,
                                        Err(_) => return,
                                    };
                                    let resp = match h_opt {
                                        Some(h) => h(wv_rpc).await,
                                        None => json!({ "ok": false, "error": "webview_rpc_unavailable" }),
                                    };
                                    if let Some(w_arc) = w_opt {
                                        if let Ok(serialized) = serde_json::to_string(&json!({
                                            "wvRespId": req_id,
                                            "wvResp": resp
                                        })) {
                                            let frame = format!("{serialized}\n");
                                            let mut guard = w_arc.lock().await;
                                            let _ = guard.write_all(frame.as_bytes()).await;
                                            let _ = guard.flush().await;
                                        }
                                    }
                                });
                                continue;
                            }
                        }
                    }
                    // Ignore stray non-JSON output or late responses for timed-out IDs
                    // so a single noisy line cannot tear down healthy multiplexed waiters.
                    let _ = route_rpc_response(&pending, &line);
                }
                Ok(None) => {
                    fail_all_pending(
                        &pending,
                        &alive,
                        "Processo JVM auxiliar encerrou inesperadamente (EOF). Tente novamente para recuperar.",
                    );
                    break;
                }
                Err(e) => {
                    fail_all_pending(
                        &pending,
                        &alive,
                        &format!("Falha lendo resposta do worker JVM: {e}"),
                    );
                    break;
                }
            }
        }
    })
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct WorkerInfo {
    pub origin_hash: String,
    pub pid: Option<u32>,
    pub alive: bool,
}

struct WorkerHandle {
    child: Mutex<WorkerProc>,
    stdin: Arc<Mutex<PipeIn>>,
    next_id: AtomicU64,
    alive: Arc<AtomicBool>,
    pending: PendingRpcMap,
    loaded_jars: Mutex<HashSet<String>>,
    load_lock: Mutex<()>,
    last_used: StdMutex<std::time::Instant>,
    consecutive_general_timeouts: AtomicU32,
    stderr_tail: Arc<Mutex<std::collections::VecDeque<String>>>,
    reader_task: Mutex<Option<tokio::task::JoinHandle<()>>>,
}

impl WorkerHandle {
    fn touch(&self) {
        if let Ok(mut ts) = self.last_used.lock() {
            *ts = std::time::Instant::now();
        }
    }

    fn last_used(&self) -> std::time::Instant {
        self.last_used
            .lock()
            .map(|ts| *ts)
            .unwrap_or_else(|_| std::time::Instant::now())
    }

    fn is_alive_fast(&self) -> bool {
        if !self.alive.load(Ordering::SeqCst) {
            return false;
        }
        if let Ok(mut c) = self.child.try_lock() {
            let alive = c.is_alive();
            if !alive {
                self.alive.store(false, Ordering::SeqCst);
            }
            alive
        } else {
            self.alive.load(Ordering::SeqCst)
        }
    }

    fn remove_waiter(&self, id: u64) {
        if let Ok(mut map) = self.pending.lock() {
            map.remove(&id);
        }
    }
}

async fn shutdown_worker(w: Arc<WorkerHandle>, reason: &str) {
    w.alive.store(false, Ordering::SeqCst);
    let _ = tokio::time::timeout(Duration::from_millis(500), async {
        let mut stdin = w.stdin.lock().await;
        let _ = stdin
            .write_all(b"{\"id\":0,\"method\":\"shutdown\",\"params\":{}}\n")
            .await;
        let _ = stdin.flush().await;
    })
    .await;
    {
        let mut child = w.child.lock().await;
        if tokio::time::timeout(Duration::from_secs(2), child.wait_brief())
            .await
            .is_err()
        {
            child.kill_proc().await;
            let _ = child.wait_brief().await;
        }
    }
    if let Some(task) = w.reader_task.lock().await.take() {
        task.abort();
    }
    fail_all_pending(&w.pending, &w.alive, reason);
}

async fn force_kill_worker(w: Arc<WorkerHandle>, reason: &str) {
    fail_all_pending(&w.pending, &w.alive, reason);
    {
        let mut child = w.child.lock().await;
        child.kill_proc().await;
        let _ = tokio::time::timeout(Duration::from_secs(2), child.wait_brief()).await;
    }
    if let Some(task) = w.reader_task.lock().await.take() {
        task.abort();
    }
}

pub struct BridgeManager {
    resources: std::sync::RwLock<Option<ResourcePaths>>,
    resource_hint: std::sync::RwLock<Option<PathBuf>>,
    pub sandbox: SandboxStatus,
    pub data_root: PathBuf,
    pub bridge_sha256: String,
    bridge_sha256_lock: std::sync::RwLock<String>,
    timeout_sec: u64,
    idle_sec: u64,
    max_warm_workers: usize,
    workers: Mutex<HashMap<String, Arc<WorkerHandle>>>,
    spawn_locks: Mutex<HashMap<String, Arc<Mutex<()>>>>,
    wv_rpc: std::sync::Mutex<Option<crate::webview_rpc::WebViewRpcConfig>>,
    wv_rpc_srv: std::sync::Mutex<Option<Arc<crate::webview_rpc::WebViewRpcServer>>>,
    wv_rpc_sem: Arc<tokio::sync::Semaphore>,
}

fn sha256_file_hex(path: &Path) -> String {
    match std::fs::read(path) {
        Ok(bytes) => hex::encode(Sha256::digest(&bytes)),
        Err(_) => String::new(),
    }
}

impl BridgeManager {
    pub fn new(data_root: PathBuf, resources: Option<ResourcePaths>) -> Self {
        let sandbox = check_sandbox();
        let bridge_sha256 = resources
            .as_ref()
            .map(|r| sha256_file_hex(&r.bridge_jar))
            .unwrap_or_default();
        let timeout_sec = std::env::var("NOX_BRIDGE_TIMEOUT_SEC")
            .ok()
            .and_then(|v| v.parse::<u64>().ok())
            .filter(|v| *v >= 1 && *v <= 300)
            .unwrap_or(30);
        let idle_sec = std::env::var("NOX_BRIDGE_IDLE_SEC")
            .ok()
            .and_then(|v| v.parse::<u64>().ok())
            .unwrap_or(180);
        let max_warm_workers = std::env::var("NOX_BRIDGE_MAX_WORKERS")
            .ok()
            .and_then(|v| v.parse::<usize>().ok())
            .filter(|v| *v >= 1 && *v <= 64)
            .unwrap_or(6);
        Self {
            resources: std::sync::RwLock::new(resources),
            resource_hint: std::sync::RwLock::new(None),
            sandbox,
            data_root,
            bridge_sha256: bridge_sha256.clone(),
            bridge_sha256_lock: std::sync::RwLock::new(bridge_sha256),
            timeout_sec,
            idle_sec,
            max_warm_workers,
            workers: Mutex::new(HashMap::new()),
            spawn_locks: Mutex::new(HashMap::new()),
            wv_rpc: std::sync::Mutex::new(None),
            wv_rpc_srv: std::sync::Mutex::new(None),
            wv_rpc_sem: Arc::new(tokio::sync::Semaphore::new(8)),
        }
    }

    pub fn set_resource_hint(&self, dir: PathBuf) {
        if let Ok(mut g) = self.resource_hint.write() {
            *g = Some(dir);
        }
        let _ = self.ensure_resources();
    }

    pub fn current_resources(&self) -> Option<ResourcePaths> {
        if let Ok(g) = self.resources.read() {
            if let Some(ref r) = *g {
                if r.jre_java.is_file() && r.bridge_jar.is_file() {
                    return Some(r.clone());
                }
            }
        }
        self.ensure_resources().ok()
    }

    pub fn current_bridge_sha256(&self) -> String {
        if let Ok(g) = self.bridge_sha256_lock.read() {
            if !g.is_empty() {
                return g.clone();
            }
        }
        self.bridge_sha256.clone()
    }

    pub fn ensure_resources(&self) -> Result<ResourcePaths, String> {
        if let Ok(g) = self.resources.read() {
            if let Some(ref r) = *g {
                if r.jre_java.is_file() && r.bridge_jar.is_file() {
                    return Ok(r.clone());
                }
            }
        }
        let hint = self.resource_hint.read().ok().and_then(|g| g.clone());
        let resolved = crate::sandbox::resolve_resources_with_hint(hint.as_deref())?;
        let sha = sha256_file_hex(&resolved.bridge_jar);
        if let Ok(mut g) = self.resources.write() {
            *g = Some(resolved.clone());
        }
        if let Ok(mut s) = self.bridge_sha256_lock.write() {
            *s = sha;
        }
        Ok(resolved)
    }

    pub fn set_webview_rpc_config(&self, cfg: crate::webview_rpc::WebViewRpcConfig) {
        if let Ok(mut g) = self.wv_rpc.lock() {
            *g = Some(cfg);
        }
    }

    pub fn set_webview_rpc_server(&self, srv: Arc<crate::webview_rpc::WebViewRpcServer>) {
        if let Ok(mut g) = self.wv_rpc_srv.lock() {
            *g = Some(srv);
        }
    }

    fn get_webview_rpc_config(&self) -> Option<crate::webview_rpc::WebViewRpcConfig> {
        self.wv_rpc.lock().ok().and_then(|g| g.clone())
    }

    fn get_webview_rpc_server(&self) -> Option<Arc<crate::webview_rpc::WebViewRpcServer>> {
        self.wv_rpc_srv.lock().ok().and_then(|g| g.clone())
    }

    pub fn origin_hash(trust_origin: &str) -> String {
        let h = Sha256::digest(trust_origin.as_bytes());
        hex::encode(&h[..8])
    }

    pub fn ext_jars_dir(&self, origin_hash: &str) -> PathBuf {
        self.data_root.join("extensions").join(origin_hash)
    }

    pub fn sandbox_data_dir(&self, origin_hash: &str) -> PathBuf {
        self.data_root.join("sandbox").join(origin_hash)
    }

    async fn remove_worker_if_same(&self, origin_hash: &str, handle: &Arc<WorkerHandle>) {
        let mut map = self.workers.lock().await;
        if map
            .get(origin_hash)
            .is_some_and(|cur| Arc::ptr_eq(cur, handle))
        {
            map.remove(origin_hash);
        }
    }

    pub async fn active_workers(&self) -> Vec<WorkerInfo> {
        let map = self.workers.lock().await;
        let mut out = Vec::new();
        for (k, w) in map.iter() {
            let (alive, pid) = if let Ok(mut c) = w.child.try_lock() {
                let proc_alive = c.is_alive();
                let flag_alive = w.alive.load(Ordering::SeqCst);
                if !proc_alive && flag_alive {
                    w.alive.store(false, Ordering::SeqCst);
                }
                (proc_alive && flag_alive, c.pid())
            } else {
                (w.alive.load(Ordering::SeqCst), None)
            };
            out.push(WorkerInfo {
                origin_hash: k.clone(),
                pid,
                alive,
            });
        }
        out
    }

    async fn spawn_lock_for(&self, origin_hash: &str) -> Arc<Mutex<()>> {
        let mut locks = self.spawn_locks.lock().await;
        locks
            .entry(origin_hash.to_string())
            .or_insert_with(|| Arc::new(Mutex::new(())))
            .clone()
    }

    async fn get_or_spawn(&self, origin_hash: &str) -> Result<Arc<WorkerHandle>, String> {
        let res = self.ensure_resources()?;
        let res = &res;
        let origin_lock = self.spawn_lock_for(origin_hash).await;
        let _spawn_guard = origin_lock.lock().await;
        let mut map = self.workers.lock().await;
        if let Some(existing) = map.get(origin_hash) {
            if existing.is_alive_fast() {
                existing.touch();
                return Ok(existing.clone());
            }
            if let Some(dead) = map.remove(origin_hash) {
                tokio::spawn(async move {
                    force_kill_worker(dead, "Worker JVM encerrado antes de reiniciar.").await;
                });
            }
        }

        // Prune dead workers and evict least-recently-used IDLE worker when pool is full.
        // Never kill a worker that has in-flight RPCs or an active load_lock; allow temporary burst instead.
        let mut dead_keys = Vec::new();
        let mut lru_candidate: Option<(String, std::time::Instant)> = None;
        for (k, w) in map.iter() {
            if !w.is_alive_fast() {
                dead_keys.push(k.clone());
            } else {
                let is_idle = w
                    .pending
                    .lock()
                    .map(|p| p.is_empty())
                    .unwrap_or(false)
                    && w.load_lock.try_lock().is_ok();
                if is_idle {
                    let ts = w.last_used();
                    if lru_candidate.as_ref().map(|(_, cur)| ts < *cur).unwrap_or(true) {
                        lru_candidate = Some((k.clone(), ts));
                    }
                }
            }
        }
        for k in dead_keys {
            if let Some(dead) = map.remove(&k) {
                tokio::spawn(async move {
                    force_kill_worker(dead, "Worker JVM inativo removido.").await;
                });
            }
        }
        if map.len() >= self.max_warm_workers {
            if let Some((evict_key, _)) = lru_candidate {
                if let Some(evicted) = map.remove(&evict_key) {
                    tokio::spawn(async move {
                        shutdown_worker(evicted, "Worker JVM removido por limite de pool.").await;
                    });
                }
            }
        }

        let origin_data = self.sandbox_data_dir(origin_hash);
        let ext_dir = self.ext_jars_dir(origin_hash);
        let stderr_tail: Arc<Mutex<std::collections::VecDeque<String>>> =
            Arc::new(Mutex::new(std::collections::VecDeque::with_capacity(40)));

        let wv_cfg = self.get_webview_rpc_config();
        let wv_pair = wv_cfg.as_ref().map(|c| (c.url.as_str(), c.token.as_str()));
        let wv_srv = self.get_webview_rpc_server();
        let wv_stdio = wv_srv.is_some();

        #[cfg(not(target_os = "windows"))]
        let (child, stdin, stdout) = {
            let mut cmd = build_worker_command(
                res,
                &self.sandbox,
                &origin_data,
                &ext_dir,
                self.idle_sec,
                wv_pair,
                wv_stdio,
            )?;
            cmd.stdin(Stdio::piped())
                .stdout(Stdio::piped())
                .stderr(Stdio::piped())
                .kill_on_drop(true);
            let mut c = cmd
                .spawn()
                .map_err(|e| format!("Falha ao iniciar processo JVM isolado: {e}"))?;
            let si = c.stdin.take().ok_or("Falha ao abrir stdin do worker")?;
            let so = c.stdout.take().ok_or("Falha ao abrir stdout do worker")?;
            if let Some(stderr) = c.stderr.take() {
                let tail_clone = stderr_tail.clone();
                tokio::spawn(async move {
                    let mut reader = BufReader::new(stderr).lines();
                    while let Ok(Some(line)) = reader.next_line().await {
                        let lower = line.to_ascii_lowercase();
                        if lower.contains("cookie")
                            || lower.contains("password")
                            || lower.contains("senha")
                            || lower.contains("authorization")
                            || lower.contains("token")
                        {
                            continue;
                        }
                        let clipped: String = line.chars().take(240).collect();
                        let mut q = tail_clone.lock().await;
                        if q.len() >= 40 {
                            q.pop_front();
                        }
                        q.push_back(clipped);
                    }
                });
            }
            (WorkerProc::Tokio(c), si, so)
        };

        #[cfg(target_os = "windows")]
        let (child, stdin, stdout) = {
            std::fs::create_dir_all(&origin_data).map_err(|e| e.to_string())?;
            std::fs::create_dir_all(&ext_dir).map_err(|e| e.to_string())?;
            let mut args = vec![
                "-Dfile.encoding=UTF-8".into(),
                "-Xmx256m".into(),
                "-Xss8m".into(),
                format!("-Duser.home={}", origin_data.display()),
            ];
            if let Some((url, token)) = wv_pair {
                args.push(format!("-Dnox.wv.rpc.url={url}"));
                args.push(format!("-Dnox.wv.rpc.token={token}"));
            }
            if wv_stdio {
                args.push("-Dnox.wv.rpc.stdio=true".into());
            }
            args.extend([
                "-jar".into(),
                res.bridge_jar.to_string_lossy().into_owned(),
                "--serve".into(),
                "--data-dir".into(),
                origin_data.to_string_lossy().into_owned(),
                "--idle-sec".into(),
                self.idle_sec.to_string(),
            ]);
            let mut proc = crate::win_appcontainer::spawn_jvm_in_appcontainer(
                "ProjectNox.ExtWorker",
                "Project Nox Extension Worker",
                true,
                &[
                    res.jre_dir.as_path(),
                    res.bridge_dir.as_path(),
                    ext_dir.as_path(),
                ],
                &[origin_data.as_path()],
                &res.jre_java,
                &args,
            )?;
            let si = TokioFile::from_std(
                proc.stdin
                    .take()
                    .ok_or("Falha abrindo stdin AppContainer")?,
            );
            let so = TokioFile::from_std(
                proc.stdout
                    .take()
                    .ok_or("Falha abrindo stdout AppContainer")?,
            );
            if let Some(se) = proc.stderr.take() {
                let se_async = TokioFile::from_std(se);
                let tail_clone = stderr_tail.clone();
                tokio::spawn(async move {
                    let mut reader = BufReader::new(se_async).lines();
                    while let Ok(Some(line)) = reader.next_line().await {
                        let lower = line.to_ascii_lowercase();
                        if lower.contains("cookie")
                            || lower.contains("password")
                            || lower.contains("senha")
                            || lower.contains("authorization")
                            || lower.contains("token")
                        {
                            continue;
                        }
                        let clipped: String = line.chars().take(240).collect();
                        let mut q = tail_clone.lock().await;
                        if q.len() >= 40 {
                            q.pop_front();
                        }
                        q.push_back(clipped);
                    }
                });
            }
            (WorkerProc::AppContainer(proc), si, so)
        };

        let alive = Arc::new(AtomicBool::new(true));
        let pending: PendingRpcMap = Arc::new(StdMutex::new(HashMap::new()));
        let stdin_arc = Arc::new(Mutex::new(stdin));
        let wv_handler: Option<WvRpcHandler> = wv_srv.map(|srv| {
            let h: WvRpcHandler = Arc::new(move |payload| {
                let s = srv.clone();
                Box::pin(async move { s.dispatch(payload).await })
            });
            h
        });
        let reader_handle = spawn_stdout_reader(
            stdout,
            pending.clone(),
            alive.clone(),
            Some(stdin_arc.clone()),
            wv_handler,
            self.wv_rpc_sem.clone(),
        );

        let handle = Arc::new(WorkerHandle {
            child: Mutex::new(child),
            stdin: stdin_arc,
            next_id: AtomicU64::new(1),
            alive,
            pending,
            loaded_jars: Mutex::new(HashSet::new()),
            load_lock: Mutex::new(()),
            last_used: StdMutex::new(std::time::Instant::now()),
            consecutive_general_timeouts: AtomicU32::new(0),
            stderr_tail,
            reader_task: Mutex::new(Some(reader_handle)),
        });
        map.insert(origin_hash.to_string(), handle.clone());
        Ok(handle)
    }

    async fn send_rpc(
        &self,
        origin_hash: &str,
        method: &str,
        params: Value,
    ) -> Result<Value, String> {
        self.send_rpc_with_timeout(origin_hash, method, params, None)
            .await
    }

    async fn send_rpc_with_timeout(
        &self,
        origin_hash: &str,
        method: &str,
        params: Value,
        custom_timeout_sec: Option<u64>,
    ) -> Result<Value, String> {
        let handle = self.get_or_spawn(origin_hash).await?;
        self.send_rpc_on_handle(origin_hash, handle, method, params, custom_timeout_sec, None)
            .await
    }

    async fn send_rpc_on_handle(
        &self,
        origin_hash: &str,
        handle: Arc<WorkerHandle>,
        method: &str,
        params: Value,
        custom_timeout_sec: Option<u64>,
        tag_override: Option<&str>,
    ) -> Result<Value, String> {
        let req_tag = tag_override
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .or_else(|| {
                params
                    .get("tag")
                    .or_else(|| params.get("cancelTag"))
                    .and_then(|v| v.as_str())
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string)
            });
        let id = handle.next_id.fetch_add(1, Ordering::Relaxed);
        let line = serde_json::to_string(&json!({
            "id": id,
            "method": method,
            "params": params
        }))
        .map_err(|e| format!("Erro serializando RPC: {e}"))?;

        let (tx, mut rx) = oneshot::channel::<RpcOutcome>();
        {
            let mut pending = handle
                .pending
                .lock()
                .map_err(|_| "Fila IPC do worker JVM corrompida.".to_string())?;
            pending.insert(
                id,
                PendingRpc {
                    method: method.to_string(),
                    tag: req_tag,
                    tx,
                },
            );
        }

        // Remove waiter automatically if the caller drops/cancels this future.
        struct WaiterGuard {
            handle: Arc<WorkerHandle>,
            id: u64,
            armed: bool,
        }
        impl Drop for WaiterGuard {
            fn drop(&mut self) {
                if self.armed {
                    self.handle.remove_waiter(self.id);
                }
            }
        }
        let mut waiter_guard = WaiterGuard {
            handle: handle.clone(),
            id,
            armed: true,
        };

        if !handle.alive.load(Ordering::SeqCst) {
            waiter_guard.armed = false;
            handle.remove_waiter(id);
            self.remove_worker_if_same(origin_hash, &handle).await;
            return Err("Processo JVM auxiliar já encerrou. Tente novamente para recuperar.".into());
        }

        let timeout = match custom_timeout_sec {
            Some(sec) => Duration::from_secs(sec.clamp(5, 135)),
            None => rpc_timeout_for(method, self.timeout_sec),
        };
        let write_timeout = timeout.min(Duration::from_secs(5));
        let payload = format!("{line}\n");

        // Lock stdin ONLY while writing one RPC line and flushing; release immediately
        // so concurrent calls can pipeline/multiplex without blocking on stdout reads.
        let write_res = tokio::time::timeout(write_timeout, async {
            let mut stdin = handle.stdin.lock().await;
            stdin
                .write_all(payload.as_bytes())
                .await
                .map_err(|e| format!("Falha enviando comando ao worker JVM: {e}"))?;
            stdin
                .flush()
                .await
                .map_err(|e| format!("Falha no flush IPC: {e}"))?;
            Ok::<(), String>(())
        })
        .await;

        let write_err = match write_res {
            Ok(Ok(())) => None,
            Ok(Err(e)) => Some(e),
            Err(_) => Some(format!(
                "Timeout ({}s) ao enviar comando '{method}' ao worker JVM.",
                write_timeout.as_secs()
            )),
        };
        if let Some(err) = write_err {
            waiter_guard.armed = false;
            handle.remove_waiter(id);
            self.remove_worker_if_same(origin_hash, &handle).await;
            force_kill_worker(handle, &err).await;
            return Err(err);
        }

        handle.touch();

        // Wait in 2s slices so an active interactive verification WebView (e.g. Cloudflare Turnstile
        // dialog opened visibly for the user) automatically extends the RPC timeout up to 180s
        // instead of aborting `page_list` at 45s mid-interaction, and resumes cleanly afterwards.
        const INTERACTIVE_MAX_WAIT: Duration = Duration::from_secs(180);
        let wait_start = std::time::Instant::now();
        let mut saw_interactive = false;
        let mut post_interactive_grace_end: Option<std::time::Instant> = None;
        let wait_result = loop {
            let now_interactive = self
                .get_webview_rpc_server()
                .is_some_and(|s| s.has_active_interactive());
            if now_interactive {
                saw_interactive = true;
                post_interactive_grace_end = None;
            } else if saw_interactive && post_interactive_grace_end.is_none() {
                post_interactive_grace_end = Some(std::time::Instant::now() + Duration::from_secs(15));
            }
            let elapsed = wait_start.elapsed();
            let effective_cap = if now_interactive {
                timeout.max(INTERACTIVE_MAX_WAIT)
            } else if let Some(grace_end) = post_interactive_grace_end {
                let rem_grace = grace_end.saturating_duration_since(std::time::Instant::now());
                timeout.max(elapsed + rem_grace).min(INTERACTIVE_MAX_WAIT + Duration::from_secs(20))
            } else {
                timeout
            };
            if elapsed >= effective_cap {
                break Err(());
            }
            let slice = effective_cap
                .saturating_sub(elapsed)
                .min(Duration::from_secs(2));
            match tokio::time::timeout(slice, &mut rx).await {
                Ok(inner) => break Ok(inner),
                Err(_) => continue,
            }
        };

        match wait_result {
            Ok(Ok(RpcOutcome::Response(res))) => {
                waiter_guard.armed = false;
                if !is_isolated_media_method(method) {
                    handle
                        .consecutive_general_timeouts
                        .store(0, Ordering::SeqCst);
                }
                handle.touch();
                res
            }
            Ok(Ok(RpcOutcome::Cancelled(reason))) => {
                waiter_guard.armed = false;
                handle.remove_waiter(id);
                Err(reason)
            }
            Ok(Ok(RpcOutcome::TransportDead(reason))) => {
                waiter_guard.armed = false;
                self.remove_worker_if_same(origin_hash, &handle).await;
                force_kill_worker(handle, &reason).await;
                Err(reason)
            }
            Ok(Err(_)) => {
                waiter_guard.armed = false;
                let reason = "Processo JVM auxiliar encerrou inesperadamente (canal IPC fechado). Tente novamente para recuperar.".to_string();
                self.remove_worker_if_same(origin_hash, &handle).await;
                force_kill_worker(handle, &reason).await;
                Err(reason)
            }
            Err(_) => {
                waiter_guard.armed = false;
                handle.remove_waiter(id);
                // Best-effort cancel notification so JVM worker destroys any WebView & releases semaphores.
                if handle.alive.load(Ordering::SeqCst) {
                    let cancel_notif = json!({
                        "id": 0,
                        "method": "cancel_request",
                        "params": { "id": id, "method": method }
                    });
                    if let Ok(cl) = serde_json::to_string(&cancel_notif) {
                        let cp = format!("{cl}\n");
                        let _ = tokio::time::timeout(Duration::from_millis(250), async {
                            let mut stdin = handle.stdin.lock().await;
                            let _ = stdin.write_all(cp.as_bytes()).await;
                            let _ = stdin.flush().await;
                        })
                        .await;
                    }
                }
                if is_isolated_media_method(method) {
                    return Err(format!(
                        "Timeout ({}s) aguardando resposta de '{method}'; worker JVM mantido ativo.",
                        timeout.as_secs()
                    ));
                }
                if method == "page_list" {
                    let msg = format!(
                        "Timeout ({}s) aguardando resposta de 'page_list'; requisição cancelada.",
                        timeout.as_secs()
                    );
                    if !handle.is_alive_fast() {
                        self.remove_worker_if_same(origin_hash, &handle).await;
                        force_kill_worker(handle, &msg).await;
                    } else {
                        // Probe worker responsiveness within 2s after cancel; recycle if stuck (e.g. semaphore wedge).
                        let ping_id = handle.next_id.fetch_add(1, Ordering::Relaxed);
                        let (ptx, prx) = oneshot::channel::<RpcOutcome>();
                        if let Ok(mut pending) = handle.pending.lock() {
                            pending.insert(
                                ping_id,
                                PendingRpc {
                                    method: "ping".to_string(),
                                    tag: None,
                                    tx: ptx,
                                },
                            );
                        }
                        let ping_line = format!("{}\n", json!({ "id": ping_id, "method": "ping", "params": {} }));
                        let sent = tokio::time::timeout(Duration::from_millis(500), async {
                            let mut stdin = handle.stdin.lock().await;
                            stdin.write_all(ping_line.as_bytes()).await?;
                            stdin.flush().await
                        }).await;
                        let alive = sent.is_ok()
                            && matches!(tokio::time::timeout(Duration::from_secs(2), prx).await, Ok(Ok(RpcOutcome::Response(_))));
                        handle.remove_waiter(ping_id);
                        if !alive {
                            self.remove_worker_if_same(origin_hash, &handle).await;
                            force_kill_worker(handle, &msg).await;
                            return Err(format!("{msg} Worker JVM reiniciado."));
                        }
                    }
                    return Err(msg);
                }
                if custom_timeout_sec.is_some() && handle.is_alive_fast() && is_isolated_media_method(method) {
                    return Err(format!(
                        "Timeout ({}s) aguardando resposta de '{method}'; worker JVM mantido ativo.",
                        timeout.as_secs()
                    ));
                }
                if is_control_method(method) {
                    let msg = format!(
                        "Timeout ({}s) no controle/ping '{method}' do worker JVM; worker reiniciado.",
                        timeout.as_secs()
                    );
                    self.remove_worker_if_same(origin_hash, &handle).await;
                    force_kill_worker(handle, &msg).await;
                    return Err(msg);
                }
                let stalls = handle
                    .consecutive_general_timeouts
                    .fetch_add(1, Ordering::SeqCst)
                    + 1;
                if stalls >= MAX_CONSECUTIVE_GENERAL_TIMEOUTS || !handle.is_alive_fast() {
                    let msg = format!(
                        "Timeout ({}s) repetido ({stalls}x) aguardando '{method}' do processo JVM auxiliar; worker reiniciado.",
                        timeout.as_secs()
                    );
                    self.remove_worker_if_same(origin_hash, &handle).await;
                    force_kill_worker(handle, &msg).await;
                    Err(msg)
                } else {
                    Err(format!(
                        "Timeout ({}s) aguardando resposta de '{method}'; worker JVM mantido ativo ({stalls}/{MAX_CONSECUTIVE_GENERAL_TIMEOUTS}).",
                        timeout.as_secs()
                    ))
                }
            }
        }
    }

    pub async fn ensure_loaded_and_call(
        &self,
        trust_origin: &str,
        jar_file_name: &str,
        pkg_name: &str,
        ext_class: &str,
        method: &str,
        params: Value,
    ) -> Result<Value, String> {
        self.ensure_loaded_and_call_with_timeout(
            trust_origin,
            jar_file_name,
            pkg_name,
            ext_class,
            method,
            params,
            None,
        )
        .await
    }

    pub async fn ensure_loaded_and_call_with_timeout(
        &self,
        trust_origin: &str,
        jar_file_name: &str,
        pkg_name: &str,
        ext_class: &str,
        method: &str,
        params: Value,
        custom_timeout_sec: Option<u64>,
    ) -> Result<Value, String> {
        let origin_hash = Self::origin_hash(trust_origin);
        let handle = self.get_or_spawn(&origin_hash).await?;
        let jar_path_host = self.ext_jars_dir(&origin_hash).join(jar_file_name);
        let jar_key = match std::fs::metadata(&jar_path_host) {
            Ok(meta) => {
                let mtime_ns = meta
                    .modified()
                    .ok()
                    .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                    .map(|d| d.as_nanos())
                    .unwrap_or(0);
                format!("{jar_file_name}:{}:{mtime_ns}", meta.len())
            }
            Err(_) => jar_file_name.to_string(),
        };
        let already_loaded = handle.loaded_jars.lock().await.contains(&jar_key);
        if !already_loaded {
            let _load_guard = handle.load_lock.lock().await;
            let still_missing = !handle.loaded_jars.lock().await.contains(&jar_key);
            if still_missing {
                #[cfg(target_os = "linux")]
                let container_jar = format!("/ext/{jar_file_name}");
                #[cfg(not(target_os = "linux"))]
                let container_jar = jar_path_host.to_string_lossy().to_string();
                let load_timeout_sec = custom_timeout_sec
                    .map(|s| s.max(self.timeout_sec.max(30)))
                    .or(Some(self.timeout_sec.max(30)));
                self.send_rpc_on_handle(
                    &origin_hash,
                    handle.clone(),
                    "load_extension",
                    json!({
                        "jarPath": container_jar,
                        "packageName": pkg_name,
                        "extensionClass": ext_class
                    }),
                    load_timeout_sec,
                    None,
                )
                .await?;
                let mut loaded = handle.loaded_jars.lock().await;
                let prefix = format!("{jar_file_name}:");
                loaded.retain(|k| k != jar_file_name && !k.starts_with(&prefix));
                loaded.insert(jar_key);
            }
        }
        self.send_rpc_on_handle(&origin_hash, handle, method, params, custom_timeout_sec, None)
            .await
    }

    pub async fn call_rpc(
        &self,
        trust_origin: &str,
        method: &str,
        params: Value,
    ) -> Result<Value, String> {
        let origin_hash = Self::origin_hash(trust_origin);
        self.send_rpc_with_timeout(&origin_hash, method, params, None)
            .await
    }

    pub async fn call_rpc_with_timeout(
        &self,
        trust_origin: &str,
        method: &str,
        params: Value,
        custom_timeout_sec: Option<u64>,
    ) -> Result<Value, String> {
        let origin_hash = Self::origin_hash(trust_origin);
        self.send_rpc_with_timeout(&origin_hash, method, params, custom_timeout_sec)
            .await
    }

    pub async fn recent_diagnostics(&self) -> Vec<String> {
        let map = self.workers.lock().await;
        let mut out = Vec::new();
        for (origin, w) in map.iter() {
            if let Ok(q) = w.stderr_tail.try_lock() {
                for line in q.iter() {
                    out.push(format!("[{origin}] {line}"));
                }
            }
        }
        out
    }

    pub async fn probe_sentinel(&self, trust_origin: &str, host_path: &str) -> Result<Value, String> {
        let origin_hash = Self::origin_hash(trust_origin);
        self.send_rpc(&origin_hash, "probe_read_file", json!({ "path": host_path }))
            .await
    }

    pub async fn unload_worker(&self, trust_origin: &str) {
        let origin_hash = Self::origin_hash(trust_origin);
        let origin_lock = self.spawn_lock_for(&origin_hash).await;
        let _spawn_guard = origin_lock.lock().await;
        let removed = {
            let mut map = self.workers.lock().await;
            map.remove(&origin_hash)
        };
        if let Some(w) = removed {
            shutdown_worker(w, "Worker JVM descarregado.").await;
        }
    }

    /// Drops pending RPC waiters matching `method_filter` (or all non-control requests if `None`)
    /// and sends a best-effort `cancel_request` notification to each affected JVM worker.
    pub async fn cancel_active_requests(&self, method_filter: Option<&str>) -> usize {
        self.cancel_active_requests_tagged(method_filter, None).await
    }

    pub async fn cancel_active_requests_tagged(
        &self,
        method_filter: Option<&str>,
        tag_filter: Option<&str>,
    ) -> usize {
        let workers: Vec<Arc<WorkerHandle>> = {
            let map = self.workers.lock().await;
            map.values().cloned().collect()
        };
        let mut total = 0usize;
        for w in workers {
            let ids = cancel_pending_matching_with_tag(
                &w.pending,
                method_filter,
                tag_filter,
                "Requisição cancelada pelo usuário.",
            );
            if ids.is_empty() {
                continue;
            }
            total += ids.len();
            if !w.alive.load(Ordering::SeqCst) {
                continue;
            }
            for req_id in ids {
                let notif = json!({
                    "id": 0,
                    "method": "cancel_request",
                    "params": {
                        "id": req_id,
                        "method": method_filter.unwrap_or(""),
                        "tag": tag_filter.unwrap_or(""),
                    }
                });
                if let Ok(line) = serde_json::to_string(&notif) {
                    let payload = format!("{line}\n");
                    let _ = tokio::time::timeout(Duration::from_millis(250), async {
                        let mut stdin = w.stdin.lock().await;
                        let _ = stdin.write_all(payload.as_bytes()).await;
                        let _ = stdin.flush().await;
                    })
                    .await;
                }
            }
        }
        total
    }

    pub async fn shutdown_all(&self) {
        let entries: Vec<(String, Arc<WorkerHandle>)> = {
            let mut map = self.workers.lock().await;
            map.drain().collect()
        };
        for (_k, w) in entries {
            shutdown_worker(w, "Bridge encerrada.").await;
        }
    }

    pub fn jar_filename(jar_path: &Path) -> Result<String, String> {
        jar_path
            .file_name()
            .and_then(|s| s.to_str())
            .map(|s| s.to_string())
            .ok_or_else(|| "Nome de arquivo JAR inválido.".into())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn timeout_isolation_uses_short_media_timeout() {
        assert!(MEDIA_RPC_TIMEOUT_SEC < 30);
        let expected = Duration::from_secs(MEDIA_RPC_TIMEOUT_SEC);
        assert_eq!(rpc_timeout_for("fetch_cover", 30), expected);
        assert_eq!(rpc_timeout_for("fetch_image", 30), expected);
        assert_eq!(rpc_timeout_for("fetch_page_image", 30), expected);
        assert_eq!(rpc_timeout_for("fetch_cover", 4), Duration::from_secs(4));
        assert_eq!(rpc_timeout_for("anime_search", 30), Duration::from_secs(30));
        assert_eq!(rpc_timeout_for("search_manga", 45), Duration::from_secs(45));
    }

    #[test]
    fn route_rpc_response_matches_out_of_order_and_ignores_stale() {
        let pending: PendingRpcMap = Arc::new(StdMutex::new(HashMap::new()));
        let (tx1, mut rx1) = oneshot::channel();
        let (tx2, mut rx2) = oneshot::channel();
        {
            let mut map = pending.lock().unwrap();
            map.insert(1, PendingRpc { method: "a".into(), tag: None, tx: tx1 });
            map.insert(2, PendingRpc { method: "b".into(), tag: None, tx: tx2 });
        }

        // Stray non-JSON log line must not break pending waiters
        assert!(route_rpc_response(&pending, "not-json").is_err());
        assert_eq!(pending.lock().unwrap().len(), 2);

        // Unknown / timed-out ID is ignored cleanly
        assert_eq!(
            route_rpc_response(&pending, r#"{"id":99,"ok":true,"result":{"late":true}}"#).unwrap(),
            false
        );

        // ID 2 arrives before ID 1 (error envelope)
        assert_eq!(
            route_rpc_response(
                &pending,
                r#"{"id":2,"ok":false,"error":{"code":"BRIDGE_ERROR","message":"boom"}}"#
            )
            .unwrap(),
            true
        );
        // ID 1 arrives second (ok envelope)
        assert_eq!(
            route_rpc_response(&pending, r#"{"id":1,"ok":true,"result":{"items":[1,2]}}"#).unwrap(),
            true
        );

        match rx2.try_recv().unwrap() {
            RpcOutcome::Response(Err(e)) => assert_eq!(e, "[BRIDGE_ERROR] boom"),
            _ => panic!("expected error response for id 2"),
        }
        match rx1.try_recv().unwrap() {
            RpcOutcome::Response(Ok(v)) => assert_eq!(v, json!({"items": [1, 2]})),
            _ => panic!("expected ok response for id 1"),
        }
    }

    #[tokio::test]
    async fn stdout_reader_multiplexes_and_fails_pending_on_eof() {
        let (read_half, mut write_half) = tokio::io::duplex(4096);
        let pending: PendingRpcMap = Arc::new(StdMutex::new(HashMap::new()));
        let alive = Arc::new(AtomicBool::new(true));

        let (tx1, rx1) = oneshot::channel();
        let (tx2, rx2) = oneshot::channel();
        let (tx3, rx3) = oneshot::channel();
        {
            let mut map = pending.lock().unwrap();
            map.insert(1, PendingRpc { method: "a".into(), tag: None, tx: tx1 });
            map.insert(2, PendingRpc { method: "b".into(), tag: None, tx: tx2 });
            map.insert(3, PendingRpc { method: "c".into(), tag: None, tx: tx3 });
        }

        let reader = spawn_stdout_reader(
            read_half,
            pending.clone(),
            alive.clone(),
            None::<Arc<Mutex<tokio::io::DuplexStream>>>,
            None,
            Arc::new(tokio::sync::Semaphore::new(8)),
        );

        write_half
            .write_all(b"stray-noise-line\n{\"id\":2,\"ok\":true,\"result\":\"second\"}\n{\"id\":1,\"ok\":true,\"result\":\"first\"}\n")
            .await
            .unwrap();
        write_half.flush().await.unwrap();

        match rx2.await.unwrap() {
            RpcOutcome::Response(Ok(v)) => assert_eq!(v, json!("second")),
            _ => panic!("expected second response"),
        }
        match rx1.await.unwrap() {
            RpcOutcome::Response(Ok(v)) => assert_eq!(v, json!("first")),
            _ => panic!("expected first response"),
        }

        // Simulate worker crash / EOF with waiter 3 still pending
        drop(write_half);
        reader.await.unwrap();

        assert!(!alive.load(Ordering::SeqCst));
        assert!(pending.lock().unwrap().is_empty());
        match rx3.await.unwrap() {
            RpcOutcome::TransportDead(msg) => assert!(msg.contains("EOF")),
            _ => panic!("expected TransportDead on EOF"),
        }
    }

    #[test]
    fn cancel_pending_matching_drops_only_matching_waiters() {
        let pending: PendingRpcMap = Arc::new(StdMutex::new(HashMap::new()));
        let (tx_vid, mut rx_vid) = oneshot::channel();
        let (tx_ping, mut rx_ping) = oneshot::channel();
        let (tx_page, mut rx_page) = oneshot::channel();
        {
            let mut map = pending.lock().unwrap();
            map.insert(1, PendingRpc { method: "anime_videos".into(), tag: Some("ep1".into()), tx: tx_vid });
            map.insert(2, PendingRpc { method: "ping".into(), tag: None, tx: tx_ping });
            map.insert(3, PendingRpc { method: "page_list".into(), tag: Some("pg".into()), tx: tx_page });
        }
        let wrong_tag = cancel_pending_matching_with_tag(&pending, Some("anime_videos"), Some("ep2"), "cancelled");
        assert!(wrong_tag.is_empty());
        let ids = cancel_pending_matching_with_tag(&pending, Some("anime_videos"), Some("ep1"), "cancelled");
        assert_eq!(ids, vec![1]);
        assert!(matches!(rx_vid.try_recv().unwrap(), RpcOutcome::Cancelled(m) if m == "cancelled"));
        assert!(rx_ping.try_recv().is_err());
        assert!(rx_page.try_recv().is_err());

        // Reteste 11: cancelling tag="global_search" must NEVER cancel an active tag="browse" waiter
        let (tx_browse, mut rx_browse) = oneshot::channel();
        let (tx_global, mut rx_global) = oneshot::channel();
        {
            let mut map = pending.lock().unwrap();
            map.insert(10, PendingRpc { method: "search_manga".into(), tag: Some("browse".into()), tx: tx_browse });
            map.insert(11, PendingRpc { method: "search_manga".into(), tag: Some("global_search".into()), tx: tx_global });
        }
        let cancelled_gs = cancel_pending_matching_with_tag(&pending, Some("search_manga"), Some("global_search"), "cancelled-gs");
        assert_eq!(cancelled_gs, vec![11]);
        assert!(matches!(rx_global.try_recv().unwrap(), RpcOutcome::Cancelled(m) if m == "cancelled-gs"));
        assert!(rx_browse.try_recv().is_err(), "global_search cancel must never drop browse request");

        // None cancels all remaining non-control methods while preserving ping
        let rest = cancel_pending_matching(&pending, None, "cancelled-all");
        assert_eq!(rest.len(), 2);
        assert!(rest.contains(&3) && rest.contains(&10));
        assert!(matches!(rx_page.try_recv().unwrap(), RpcOutcome::Cancelled(m) if m == "cancelled-all"));
        assert!(matches!(rx_browse.try_recv().unwrap(), RpcOutcome::Cancelled(m) if m == "cancelled-all"));
        assert!(rx_ping.try_recv().is_err());
        assert_eq!(pending.lock().unwrap().len(), 1);
    }

    #[tokio::test]
    async fn stdout_reader_routes_bidirectional_wv_rpc_over_stdio_without_blocking_normal_rpcs() {
        let (out_read, mut out_write) = tokio::io::duplex(4096);
        let (mut in_read, in_write) = tokio::io::duplex(4096);
        let stdin_arc = Arc::new(Mutex::new(in_write));
        let pending: PendingRpcMap = Arc::new(StdMutex::new(HashMap::new()));
        let alive = Arc::new(AtomicBool::new(true));

        let (tx1, rx1) = oneshot::channel();
        pending.lock().unwrap().insert(
            7,
            PendingRpc {
                method: "get_manga_details".into(),
                tag: None,
                tx: tx1,
            },
        );

        let handler: WvRpcHandler = Arc::new(|payload| {
            Box::pin(async move {
                let op = payload.get("op").and_then(|v| v.as_str()).unwrap_or("");
                json!({ "ok": true, "echoOp": op })
            })
        });
        let reader = spawn_stdout_reader(
            out_read,
            pending.clone(),
            alive.clone(),
            Some(stdin_arc),
            Some(handler),
            Arc::new(tokio::sync::Semaphore::new(8)),
        );

        out_write
            .write_all(b"{\"wvReqId\":\"wv-1\",\"wvRpc\":{\"op\":\"load_url\",\"url\":\"https://example.org\"}}\n{\"id\":7,\"ok\":true,\"result\":{\"done\":true}}\n")
            .await
            .unwrap();
        out_write.flush().await.unwrap();

        // Normal RPC resolves immediately without being blocked or swallowed
        match rx1.await.unwrap() {
            RpcOutcome::Response(Ok(v)) => assert_eq!(v, json!({ "done": true })),
            _ => panic!("expected normal RPC result"),
        }

        // Reverse-RPC response written back to stdin pipe
        let mut lines = BufReader::new(&mut in_read).lines();
        let reply_line = tokio::time::timeout(Duration::from_secs(2), lines.next_line())
            .await
            .unwrap()
            .unwrap()
            .unwrap();
        let reply: Value = serde_json::from_str(&reply_line).unwrap();
        assert_eq!(reply["wvRespId"], "wv-1");
        assert_eq!(reply["wvResp"]["ok"], true);
        assert_eq!(reply["wvResp"]["echoOp"], "load_url");

        drop(out_write);
        reader.await.unwrap();
    }

    #[tokio::test]
    async fn r27_wv_rpc_semaphore_bounds_concurrent_reverse_handlers() {
        let (out_read, mut out_write) = tokio::io::duplex(8192);
        let (_in_read, in_write) = tokio::io::duplex(8192);
        let stdin_arc = Arc::new(Mutex::new(in_write));
        let pending: PendingRpcMap = Arc::new(StdMutex::new(HashMap::new()));
        let alive = Arc::new(AtomicBool::new(true));

        let active = Arc::new(AtomicU32::new(0));
        let max_active = Arc::new(AtomicU32::new(0));
        let done_count = Arc::new(AtomicU32::new(0));
        let active_c = active.clone();
        let max_c = max_active.clone();
        let done_c = done_count.clone();
        let handler: WvRpcHandler = Arc::new(move |_payload| {
            let a = active_c.clone();
            let m = max_c.clone();
            let d = done_c.clone();
            Box::pin(async move {
                let cur = a.fetch_add(1, Ordering::SeqCst) + 1;
                m.fetch_max(cur, Ordering::SeqCst);
                tokio::time::sleep(Duration::from_millis(60)).await;
                a.fetch_sub(1, Ordering::SeqCst);
                d.fetch_add(1, Ordering::SeqCst);
                json!({ "ok": true })
            })
        });
        let reader = spawn_stdout_reader(
            out_read,
            pending,
            alive,
            Some(stdin_arc),
            Some(handler),
            Arc::new(tokio::sync::Semaphore::new(2)),
        );
        for i in 0..6 {
            let line = format!("{{\"wvReqId\":\"wv-{i}\",\"wvRpc\":{{\"op\":\"poll_js_calls\"}}}}\n");
            out_write.write_all(line.as_bytes()).await.unwrap();
        }
        out_write.flush().await.unwrap();
        let deadline = tokio::time::Instant::now() + Duration::from_secs(3);
        while done_count.load(Ordering::SeqCst) < 6 && tokio::time::Instant::now() < deadline {
            tokio::time::sleep(Duration::from_millis(15)).await;
        }
        drop(out_write);
        reader.await.unwrap();
        assert_eq!(done_count.load(Ordering::SeqCst), 6);
        assert!(max_active.load(Ordering::SeqCst) <= 2, "semaphore must cap concurrent wvReqId handlers");
    }

    #[test]
    fn r27_sanitize_error_classification_and_media_isolation() {
        assert!(is_isolated_media_method("fetch_image"));
        assert!(is_isolated_media_method("fetch_cover"));
        assert!(is_isolated_media_method("fetch_page_image"));
        assert!(!is_isolated_media_method("get_manga_details"));
        assert!(!is_isolated_media_method("page_list"));
        assert!(!is_isolated_media_method("load_extension"));
    }
}
