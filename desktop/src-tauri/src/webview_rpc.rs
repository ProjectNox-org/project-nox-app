//! Reverse-RPC loopback HTTP server backing `android.webkit.WebView` inside the isolated JVM bridge.
//!
//! Each `wv-*` instance maps to a hidden, unprivileged Tauri `WebviewWindow` (zero Tauri IPC
//! capability because `capabilities/default.json` restricts IPC to `"main"`).
//! ALL Tauri GUI operations (`build`, `navigate`, `set_cookie`, `eval`, `cookies_for_url`, `destroy`)
//! are marshalled onto the main UI thread via `AppHandle::run_on_main_thread` + `oneshot` channel
//! for GTK/WebKitGTK (Linux) and WebView2 COM STA (Windows) safety.
//! Subresource URLs (`fetch`, `XMLHttpRequest`, media tags, `PerformanceObserver`) are captured
//! via an injected script and returned alongside real cookies so extensions such as `animeq`,
//! `streambetter`, and `mangafire` receive `shouldInterceptRequest` replays.
//! `evaluateJavascript` results return via `on_document_title_changed` (CSP-proof).
//!
//! Note on Tauri v2.13.1 header limits: `WebviewWindow` / `WebviewWindowBuilder` expose
//! `user_agent(...)` and `set_cookie(...)`, NOT `wry`'s `load_url_with_headers`. Therefore
//! `User-Agent` and `Cookie` headers are applied natively; `Referer` receives a safe
//! `document.referrer` JS fallback only when unset; other HTTP navigation headers are reported
//! in `unappliedHeaders` without adding platform crate dependencies or unsafe code.

use crate::webview::sanitize_profile_key;
use rand::RngCore;
use serde_json::{json, Value};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex as StdMutex};
use std::time::{Duration, Instant};
use tauri::webview::{cookie, Cookie, PageLoadEvent};
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream};
use tokio::sync::{oneshot, Mutex};
use url::Url;

const MAX_REQ_BYTES: usize = 2 * 1024 * 1024;
const TITLE_PREFIX: &str = "__NOX_WV_RES__:";
const TITLE_CHUNK_PREFIX: &str = "__NOX_WV_CHK__:";
const EVAL_CHUNK_SIZE: usize = 700;
const LOAD_OVERALL_BUDGET: Duration = Duration::from_secs(12);
const INITIAL_LOAD_CAP: Duration = Duration::from_secs(8);
const STABILIZE_MAX: Duration = Duration::from_secs(4);
const STABILIZE_POLL_INTERVAL: Duration = Duration::from_millis(400);
const MAX_COOKIE_UNIX_SECS: i64 = 253_402_300_799; // 9999-12-31T23:59:59Z

#[derive(Clone)]
pub struct WebViewRpcConfig {
    pub url: String,
    pub token: String,
}

struct WindowMeta {
    user_agent: Option<String>,
    profile_dir: PathBuf,
    js_iface_keys: HashSet<String>,
    referer_fallback: Option<String>,
    extra_headers_key: Vec<(String, String)>,
    init_scripts_key: Vec<String>,
    proxy_url: Option<String>,
}

struct PendingMap {
    waiters: HashMap<String, oneshot::Sender<String>>,
    chunk_buffers: HashMap<String, (usize, Vec<Option<String>>)>,
    load_waiters: HashMap<String, (bool, oneshot::Sender<String>)>,
    current_urls: HashMap<String, String>,
    window_meta: HashMap<String, WindowMeta>,
    docs: HashMap<String, (String, String, Vec<u8>)>,
    interactive_visible: HashSet<String>,
    user_closed: HashSet<String>,
    close_hook_attached: HashSet<String>,
    compact_dialog: HashSet<String>,
}

pub struct WebViewRpcServer {
    app: AppHandle,
    data_root: PathBuf,
    port: u16,
    config: WebViewRpcConfig,
    pending: Arc<StdMutex<PendingMap>>,
    eval_locks: Mutex<HashMap<String, Arc<Mutex<()>>>>,
    shutdown_tx: Mutex<Option<oneshot::Sender<()>>>,
    active_interactive: Arc<AtomicUsize>,
}

fn interactive_allowed_by_env() -> bool {
    match std::env::var("NOX_WEBVIEW_NO_INTERACTIVE") {
        Ok(v) => {
            let t = v.trim().to_ascii_lowercase();
            !(t == "1" || t == "true" || t == "yes")
        }
        Err(_) => true,
    }
}

fn should_suppress_spoofed_android_ua(ua: &str) -> bool {
    #[cfg(target_os = "linux")]
    {
        // Prevent KeiyoushiWebView / extensions from forcing a synthetic Android Chrome UA
        // onto Linux WebKitGTK (Safari/WebKit engine), which breaks Cloudflare Turnstile widgets.
        let low = ua.to_ascii_lowercase();
        low.contains("linux; android") && low.contains("chrome/")
    }
    #[cfg(not(target_os = "linux"))]
    {
        let _ = ua;
        false
    }
}

fn configure_webview_cookie_policy(win: &tauri::WebviewWindow) {
    #[cfg(target_os = "linux")]
    {
        let _ = win.with_webview(|webview| {
            use webkit2gtk::{CookieAcceptPolicy, CookieManagerExt, WebContextExt, WebViewExt};
            let wv = webview.inner();
            if let Some(ctx) = WebViewExt::context(&wv) {
                if let Some(cm) = ctx.cookie_manager() {
                    // Required so legitimate third-party verification iframes (e.g. Cloudflare Turnstile)
                    // can store session tokens inside this isolated per-host WebView profile.
                    cm.set_accept_policy(CookieAcceptPolicy::Always);
                }
            }
        });
    }
    #[cfg(not(target_os = "linux"))]
    {
        let _ = win;
    }
}

fn mark_interactive_state(
    pm: &mut PendingMap,
    active_counter: &AtomicUsize,
    label: &str,
    visible: bool,
) -> bool {
    if visible {
        pm.user_closed.remove(label);
        if pm.interactive_visible.insert(label.to_string()) {
            active_counter.fetch_add(1, Ordering::SeqCst);
        }
        true
    } else if pm.interactive_visible.remove(label) {
        let _ = active_counter.try_update(Ordering::SeqCst, Ordering::SeqCst, |c| {
            Some(c.saturating_sub(1))
        });
        true
    } else {
        false
    }
}

fn mark_user_closed(
    pm: &mut PendingMap,
    active_counter: &AtomicUsize,
    label: &str,
) {
    pm.user_closed.insert(label.to_string());
    if pm.interactive_visible.remove(label) {
        let _ = active_counter.try_update(Ordering::SeqCst, Ordering::SeqCst, |c| {
            Some(c.saturating_sub(1))
        });
    }
}

fn handle_title_payload(pm: &mut PendingMap, title: &str) {
    if let Some(rest) = title.strip_prefix(TITLE_PREFIX) {
        if let Some((nonce, json_val)) = rest.split_once(':') {
            if let Some(tx) = pm.waiters.remove(nonce) {
                let _ = tx.send(json_val.to_string());
            }
        }
        return;
    }
    if let Some(rest) = title.strip_prefix(TITLE_CHUNK_PREFIX) {
        let mut it = rest.splitn(4, ':');
        let (Some(nonce), Some(idx_s), Some(total_s), Some(slice)) =
            (it.next(), it.next(), it.next(), it.next())
        else {
            return;
        };
        let (Ok(idx), Ok(total)) = (idx_s.parse::<usize>(), total_s.parse::<usize>()) else {
            return;
        };
        if total == 0 || total > 512 || idx >= total {
            return;
        }
        let entry = pm
            .chunk_buffers
            .entry(nonce.to_string())
            .or_insert_with(|| (0, vec![None; total]));
        if entry.1.len() != total {
            *entry = (0, vec![None; total]);
        }
        if entry.1[idx].is_none() {
            entry.1[idx] = Some(slice.to_string());
            entry.0 += 1;
        }
        if entry.0 == total {
            let full = pm
                .chunk_buffers
                .remove(nonce)
                .map(|(_, parts)| {
                    parts
                        .into_iter()
                        .map(|p| p.unwrap_or_default())
                        .collect::<String>()
                })
                .unwrap_or_default();
            if let Some(tx) = pm.waiters.remove(nonce) {
                let _ = tx.send(full);
            }
        }
    }
}

fn random_hex(bytes_len: usize) -> String {
    let mut b = vec![0u8; bytes_len];
    rand::thread_rng().fill_bytes(&mut b);
    hex::encode(b)
}

fn ct_eq(a: &str, b: &str) -> bool {
    if a.len() != b.len() {
        return false;
    }
    let mut diff = 0u8;
    for (x, y) in a.bytes().zip(b.bytes()) {
        diff |= x ^ y;
    }
    diff == 0
}

/// Applies `Referer` (and extra safe HTTP navigation headers) natively via `with_webview`
/// on Linux WebKitGTK (`URIRequest::http_headers`) and Windows WebView2 (`NavigateWithWebResourceRequest`),
/// falling back cleanly to `win.navigate(target)`.
fn navigate_with_native_headers(
    win: &tauri::WebviewWindow,
    target: &Url,
    referer: Option<&str>,
    extra_headers: &[(String, String)],
) -> Result<(), String> {
    if referer.is_none() && extra_headers.is_empty() {
        return win.navigate(target.clone()).map_err(|e| e.to_string());
    }
    #[cfg(target_os = "linux")]
    {
        let uri_str = target.to_string();
        let ref_owned = referer.map(|s| s.to_string());
        let hdrs_owned = extra_headers.to_vec();
        let res = win.with_webview(move |webview| {
            use webkit2gtk::{URIRequest, URIRequestExt, WebViewExt};
            let wv = webview.inner();
            let req = URIRequest::new(&uri_str);
            if let Some(headers) = req.http_headers() {
                if let Some(ref r) = ref_owned {
                    headers.replace("Referer", r);
                }
                for (k, v) in &hdrs_owned {
                    if !k.eq_ignore_ascii_case("cookie") && !k.eq_ignore_ascii_case("host") {
                        headers.replace(k, v);
                    }
                }
            }
            wv.load_request(&req);
        });
        if res.is_ok() {
            return Ok(());
        }
    }
    #[cfg(target_os = "windows")]
    {
        let uri_str = target.to_string();
        let ref_owned = referer.map(|s| s.to_string());
        let hdrs_owned = extra_headers.to_vec();
        let res = win.with_webview(move |webview| {
            use webview2_com::Microsoft::Web::WebView2::Win32::{
                ICoreWebView2Environment2, ICoreWebView2_2,
            };
            use windows_core::{Interface, HSTRING, PCWSTR};
            unsafe {
                if let Ok(core) = webview.controller().CoreWebView2() {
                    if let (Ok(core2), Ok(env_raw)) = (
                        core.cast::<ICoreWebView2_2>(),
                        core.cast::<ICoreWebView2_2>().and_then(|c| c.Environment()),
                    ) {
                        if let Ok(env2) = env_raw.cast::<ICoreWebView2Environment2>() {
                            let mut header_lines = String::new();
                            if let Some(ref r) = ref_owned {
                                header_lines.push_str(&format!("Referer: {r}\r\n"));
                            }
                            for (k, v) in &hdrs_owned {
                                if !k.eq_ignore_ascii_case("cookie") && !k.eq_ignore_ascii_case("host") {
                                    header_lines.push_str(&format!("{k}: {v}\r\n"));
                                }
                            }
                            let u_h = HSTRING::from(&uri_str);
                            let m_h = HSTRING::from("GET");
                            let h_h = HSTRING::from(&header_lines);
                            if let Ok(wreq) = env2.CreateWebResourceRequest(
                                PCWSTR(u_h.as_ptr()),
                                PCWSTR(m_h.as_ptr()),
                                None,
                                PCWSTR(h_h.as_ptr()),
                            ) {
                                let _ = core2.NavigateWithWebResourceRequest(&wreq);
                            }
                        }
                    }
                }
            }
        });
        if res.is_ok() {
            return Ok(());
        }
    }
    win.navigate(target.clone()).map_err(|e| e.to_string())
}

/// Attaches bounded renderer crash recovery (`web_process_terminated` on Linux,
/// `ProcessFailed` on Windows) so a crashed WebView worker reloads at most twice.
fn attach_crash_recovery(win: &tauri::WebviewWindow) {
    #[cfg(target_os = "linux")]
    {
        let _ = win.with_webview(|webview| {
            use std::sync::atomic::{AtomicU8, Ordering};
            use std::sync::Arc;
            use webkit2gtk::{WebProcessTerminationReason, WebViewExt};
            let wv = webview.inner();
            let retries = Arc::new(AtomicU8::new(0));
            wv.connect_web_process_terminated(move |view, reason| {
                if matches!(reason, WebProcessTerminationReason::Crashed | WebProcessTerminationReason::ExceededMemoryLimit) {
                    let prev = retries.fetch_add(1, Ordering::SeqCst);
                    if prev < 2 {
                        eprintln!("[WV-RPC] Renderer terminated ({reason:?}); reloading attempt {}", prev + 1);
                        view.reload();
                    }
                }
            });
        });
    }
    #[cfg(target_os = "windows")]
    {
        let _ = win.with_webview(|webview| {
            use std::sync::atomic::{AtomicU8, Ordering};
            use std::sync::Arc;
            use webview2_com::ProcessFailedEventHandler;
            unsafe {
                if let Ok(core) = webview.controller().CoreWebView2() {
                    let retries = Arc::new(AtomicU8::new(0));
                    let mut token = 0i64;
                    let core_clone = core.clone();
                    let handler = ProcessFailedEventHandler::create(Box::new(move |_sender, _args| {
                        let prev = retries.fetch_add(1, Ordering::SeqCst);
                        if prev < 2 {
                            let _ = core_clone.Reload();
                        }
                        Ok(())
                    }));
                    let _ = core.add_ProcessFailed(&handler, &mut token);
                }
            }
        });
    }
}

fn window_label_for(id: &str) -> String {
    let safe: String = id
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
        .take(40)
        .collect();
    format!("wv-rpc-{}", if safe.is_empty() { "default" } else { &safe })
}

fn profile_key_for_request(req: &Value, target: Option<&Url>) -> String {
    for field in ["profileKey", "origin", "sourceId"] {
        if let Some(raw) = req.get(field).and_then(|v| v.as_str()) {
            let trimmed = raw.trim();
            if !trimmed.is_empty() {
                let candidate = if trimmed.contains("://") {
                    Url::parse(trimmed)
                        .ok()
                        .and_then(|u| u.host_str().map(|h| h.to_string()))
                        .unwrap_or_else(|| trimmed.to_string())
                } else {
                    trimmed.to_string()
                };
                return sanitize_profile_key(&candidate);
            }
        }
    }
    if let Some(host) = target.and_then(|u| u.host_str()) {
        if !host.trim().is_empty() {
            return sanitize_profile_key(host);
        }
    }
    if let Some(base_raw) = req.get("baseUrl").and_then(|v| v.as_str()) {
        if let Ok(u) = Url::parse(base_raw.trim()) {
            if let Some(host) = u.host_str() {
                if !host.trim().is_empty() {
                    return sanitize_profile_key(host);
                }
            }
        }
    }
    "default".to_string()
}

fn is_origin_stub_html(data: &str, base_url: Option<&Url>) -> bool {
    if data.len() > 512 {
        return false;
    }
    if let Some(u) = base_url {
        if u.path().contains("__") {
            return false;
        }
    }
    let low = data.to_ascii_lowercase();
    !["<script", "<iframe", "<video", "<source", "<embed", "<object", "<meta"]
        .iter()
        .any(|tag| low.contains(tag))
}

fn js_iface_key_set(spec: Option<&Value>) -> HashSet<String> {
    let mut keys = HashSet::new();
    let Some(obj) = spec.and_then(|v| v.as_object()) else {
        return keys;
    };
    for (iface, methods) in obj {
        keys.insert(iface.clone());
        if let Some(arr) = methods.as_array() {
            for m in arr {
                if let Some(ms) = m.as_str() {
                    if !ms.is_empty() {
                        keys.insert(format!("{iface}.{ms}"));
                    }
                }
            }
        }
    }
    keys
}

struct ParsedHeaders {
    user_agent: Option<String>,
    cookie_header: Option<String>,
    referer_fallback: Option<String>,
    extra_headers: Vec<(String, String)>,
    applied_headers: Vec<String>,
    unapplied_headers: Vec<String>,
}

fn is_unsafe_webview_header(name_lower: &str) -> bool {
    matches!(
        name_lower,
        "host"
            | "content-length"
            | "trailer"
            | "te"
            | "upgrade"
            | "cookie2"
            | "keep-alive"
            | "transfer-encoding"
            | "set-cookie"
            | "connection"
    ) || name_lower.starts_with("proxy-")
}

fn extract_headers(req: &Value, explicit_ua: Option<&str>) -> ParsedHeaders {
    let mut user_agent = explicit_ua
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty());
    let mut cookie_header: Option<String> = None;
    let mut referer_fallback: Option<String> = None;
    let mut extra_headers = Vec::new();
    let mut applied_headers = Vec::new();
    let mut unapplied_headers = Vec::new();

    if user_agent.is_some() {
        applied_headers.push("User-Agent".to_string());
    }

    if let Some(obj) = req.get("headers").and_then(|v| v.as_object()) {
        for (k, v) in obj {
            let val = match v.as_str() {
                Some(s) => s.trim(),
                None => continue,
            };
            let key_trimmed = k.trim();
            if val.is_empty() || key_trimmed.is_empty() {
                continue;
            }
            let kl = key_trimmed.to_ascii_lowercase();
            if kl == "user-agent" {
                if user_agent.is_none() {
                    user_agent = Some(val.to_string());
                    applied_headers.push("User-Agent".to_string());
                }
            } else if kl == "cookie" {
                cookie_header = match cookie_header {
                    Some(prev) => Some(format!("{prev}; {val}")),
                    None => Some(val.to_string()),
                };
            } else if kl == "referer" {
                if let Ok(ru) = Url::parse(val) {
                    if matches!(ru.scheme(), "http" | "https") {
                        referer_fallback = Some(ru.to_string());
                        applied_headers.push("Referer".to_string());
                    } else {
                        unapplied_headers.push("Referer".to_string());
                    }
                } else {
                    unapplied_headers.push("Referer".to_string());
                }
            } else if is_unsafe_webview_header(&kl) {
                unapplied_headers.push(key_trimmed.to_string());
            } else {
                extra_headers.push((key_trimmed.to_string(), val.to_string()));
                applied_headers.push(key_trimmed.to_string());
            }
        }
    }
    extra_headers.sort_by(|a, b| a.0.to_ascii_lowercase().cmp(&b.0.to_ascii_lowercase()));

    ParsedHeaders {
        user_agent,
        cookie_header,
        referer_fallback,
        extra_headers,
        applied_headers,
        unapplied_headers,
    }
}

fn valid_cookie_name(name: &str) -> bool {
    !name.is_empty()
        && !name
            .bytes()
            .any(|b| b <= 0x20 || b == 0x7f || matches!(b, b';' | b'=' | b','))
}

fn valid_cookie_value(value: &str) -> bool {
    !value.bytes().any(|b| b == 0 || b == b'\r' || b == b'\n' || b == b';')
}

fn domain_matches_host(domain: &str, host: &str) -> bool {
    let d = domain.trim().trim_start_matches('.').to_ascii_lowercase();
    let h = host.trim().to_ascii_lowercase();
    if d.is_empty() || h.is_empty() {
        return false;
    }
    h == d || h.ends_with(&format!(".{d}"))
}

fn parse_cookie_header_str(
    raw: &str,
    host: &str,
    default_secure: bool,
    out: &mut HashMap<(String, String, String), Cookie<'static>>,
) {
    for part in raw.split(';') {
        let p = part.trim();
        let Some((name_raw, val_raw)) = p.split_once('=') else {
            continue;
        };
        let name = name_raw.trim();
        let val = val_raw.trim();
        if !valid_cookie_name(name) || !valid_cookie_value(val) {
            continue;
        }
        let mut c = Cookie::new(name.to_string(), val.to_string());
        c.set_domain(host.to_string());
        c.set_path("/".to_string());
        c.set_secure(default_secure);
        c.set_http_only(false);
        out.insert((name.to_string(), host.to_ascii_lowercase(), "/".to_string()), c);
    }
}

fn parse_cookies_to_inject(
    req: &Value,
    header_cookie: Option<&str>,
    target: &Url,
) -> Vec<Cookie<'static>> {
    let Some(host) = target.host_str() else {
        return Vec::new();
    };
    let default_secure = target.scheme() == "https";
    let mut map: HashMap<(String, String, String), Cookie<'static>> = HashMap::new();

    if let Some(hc) = header_cookie {
        parse_cookie_header_str(hc, host, default_secure, &mut map);
    }

    if let Some(raw_ck) = req.get("cookies") {
        if let Some(s) = raw_ck.as_str() {
            parse_cookie_header_str(s, host, default_secure, &mut map);
        } else if let Some(arr) = raw_ck.as_array() {
            for item in arr {
                let Some(obj) = item.as_object() else {
                    continue;
                };
                let name = obj.get("name").and_then(|v| v.as_str()).unwrap_or("").trim();
                let value = obj.get("value").and_then(|v| v.as_str()).unwrap_or("");
                if !valid_cookie_name(name) || !valid_cookie_value(value) {
                    continue;
                }
                let raw_domain = obj
                    .get("domain")
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim())
                    .filter(|s| !s.is_empty());
                let domain = match raw_domain {
                    Some(d) if domain_matches_host(d, host) => d.to_string(),
                    Some(_) => continue, // Refuse foreign-domain cookie injection
                    None => host.to_string(),
                };
                let path = obj
                    .get("path")
                    .and_then(|v| v.as_str())
                    .map(|s| s.trim())
                    .filter(|s| !s.is_empty() && s.starts_with('/'))
                    .unwrap_or("/")
                    .to_string();
                let secure = obj
                    .get("secure")
                    .and_then(|v| v.as_bool())
                    .unwrap_or(default_secure);
                let http_only = obj
                    .get("httpOnly")
                    .and_then(|v| v.as_bool())
                    .unwrap_or(false);

                let mut c = Cookie::new(name.to_string(), value.to_string());
                c.set_domain(domain.clone());
                c.set_path(path.clone());
                c.set_secure(secure);
                c.set_http_only(http_only);

                if let Some(exp_raw) = obj.get("expiresAt").and_then(|v| v.as_i64()) {
                    let secs = if exp_raw > 10_000_000_000 {
                        exp_raw / 1000
                    } else {
                        exp_raw
                    };
                    if secs > 0 && secs <= MAX_COOKIE_UNIX_SECS {
                        if let Ok(dt) = cookie::time::OffsetDateTime::from_unix_timestamp(secs) {
                            c.set_expires(cookie::Expiration::DateTime(dt));
                        }
                    }
                }

                // Structured cookie supersedes any header-derived cookie for the same name/host/path
                map.remove(&(name.to_string(), host.to_ascii_lowercase(), path.clone()));
                map.insert((name.to_string(), domain.to_ascii_lowercase(), path), c);
            }
        }
    }

    map.into_values().collect()
}

fn cookie_to_json(c: &Cookie<'static>) -> Value {
    let raw_domain = c.domain().unwrap_or("").trim();
    // Rust `cookie::Cookie::domain()` strips leading '.' and returns `Some(d)` for domain cookies
    // and `None` for host-only cookies. Preserve RFC 6265bis `__Host-` as strictly host-only.
    let host_only = c.name().starts_with("__Host-") || raw_domain.is_empty();
    let expires_at = c
        .expires_datetime()
        .map(|dt| dt.unix_timestamp().saturating_mul(1000));
    json!({
        "name": c.name(),
        "value": c.value(),
        "domain": raw_domain.trim_start_matches('.'),
        "path": c.path().unwrap_or("/"),
        "secure": c.secure().unwrap_or(false),
        "httpOnly": c.http_only().unwrap_or(false),
        "hostOnly": host_only,
        "expiresAt": expires_at,
    })
}

fn capture_init_script() -> &'static str {
    r#"(() => {
  if (window.__noxWvInstalled) return;
  window.__noxWvInstalled = true;
  window.__noxWvReqs = [];
  window.__noxWvConsole = [];
  window.__noxJsCalls = [];
  window.__noxRegisterJsInterfaces = function(spec) {
    try {
      if (!spec || typeof spec !== 'object') return;
      for (const iface of Object.keys(spec)) {
        if (!window[iface] || typeof window[iface] !== 'object') window[iface] = {};
        const methods = spec[iface];
        if (!Array.isArray(methods)) continue;
        for (const m of methods) {
          if (typeof m !== 'string' || !m) continue;
          if (typeof window[iface][m] === 'function' && window[iface][m].__noxStub) continue;
          const fn = function() {
            const args = Array.prototype.slice.call(arguments).map(function(a) {
              if (a === null || a === undefined) return null;
              if (typeof a === 'string' || typeof a === 'number' || typeof a === 'boolean') return a;
              try { return JSON.stringify(a); } catch (_) { return String(a); }
            });
            if (window.__noxJsCalls.length < 500) {
              window.__noxJsCalls.push({ iface: iface, method: m, args: args });
            }
          };
          fn.__noxStub = true;
          window[iface][m] = fn;
        }
      }
    } catch (_) {}
  };
  const pushConsole = (level, args) => {
    try {
      if (window.__noxWvConsole.length >= 200) return;
      const msg = Array.prototype.slice.call(args).map((a) => {
        try { return typeof a === 'string' ? a : JSON.stringify(a); } catch (_) { return String(a); }
      }).join(' ');
      window.__noxWvConsole.push({ level, message: msg, sourceId: location.href || '', line: 0 });
    } catch (_) {}
  };
  for (const [m, lvl] of [['log', 'LOG'], ['info', 'LOG'], ['warn', 'WARNING'], ['error', 'ERROR']]) {
    const orig = console[m];
    if (typeof orig === 'function') {
      console[m] = function() {
        pushConsole(lvl, arguments);
        return orig.apply(console, arguments);
      };
    }
  }
  const push = (url, method, headers) => {
    try {
      if (!url || typeof url !== 'string') return;
      if (url.startsWith('data:') || url.startsWith('blob:') || url.startsWith('javascript:')) return;
      if (window.__noxWvReqs.length >= 250) return;
      window.__noxWvReqs.push({ url, method: method || 'GET', mainFrame: false, headers: headers || {} });
    } catch (_) {}
  };
  const origFetch = window.fetch;
  if (typeof origFetch === 'function') {
    window.fetch = function(input, init) {
      try {
        const u = (typeof input === 'string') ? input : (input && input.url) || '';
        const m = (init && init.method) || (input && input.method) || 'GET';
        const h = {};
        const rawH = (init && init.headers) || (input && input.headers);
        if (rawH && typeof rawH.forEach === 'function') {
          rawH.forEach((v, k) => { h[k] = String(v); });
        } else if (rawH && typeof rawH === 'object') {
          for (const k of Object.keys(rawH)) h[k] = String(rawH[k]);
        }
        push(u, String(m).toUpperCase(), h);
      } catch (_) {}
      return origFetch.apply(this, arguments);
    };
  }
  const origOpen = XMLHttpRequest.prototype.open;
  XMLHttpRequest.prototype.open = function(method, url) {
    try { this.__noxM = method; this.__noxU = String(url); push(this.__noxU, String(method || 'GET').toUpperCase(), {}); } catch (_) {}
    return origOpen.apply(this, arguments);
  };
  const scanMediaAndFrames = () => {
    try {
      const nodes = document.querySelectorAll('video[src], video source[src], audio[src], iframe[src]');
      for (const el of nodes) {
        const u = el.currentSrc || el.src || el.getAttribute('src') || '';
        if (u && !u.startsWith('data:') && !u.startsWith('blob:') && !u.startsWith('javascript:')) {
          push(u, 'GET', {});
        }
      }
    } catch (_) {}
  };
  try {
    const desc = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
    if (desc && typeof desc.set === 'function') {
      Object.defineProperty(HTMLMediaElement.prototype, 'src', {
        configurable: true,
        enumerable: desc.enumerable,
        get: desc.get,
        set: function(v) {
          try { if (typeof v === 'string') push(v, 'GET', {}); } catch (_) {}
          return desc.set.call(this, v);
        }
      });
    }
  } catch (_) {}
  try {
    const mo = new MutationObserver(() => scanMediaAndFrames());
    if (document.documentElement) mo.observe(document.documentElement, { childList: true, subtree: true, attributes: true, attributeFilter: ['src'] });
  } catch (_) {}
  try {
    const po = new PerformanceObserver((list) => {
      for (const e of list.getEntries()) push(e.name, 'GET', {});
    });
    po.observe({ type: 'resource', buffered: true });
  } catch (_) {}
  window.__noxScanMedia = scanMediaAndFrames;
})();"#
}

fn stabilize_probe_script() -> String {
    format!(
        r#"(() => {{
  const href = String(location.href || '');
  const rs = String(document.readyState || '');
  const metaRefresh = !!document.querySelector('meta[http-equiv="refresh" i]');
  const rawTitle = String(document.title || '');
  const effTitle = rawTitle.startsWith('{TITLE_PREFIX}') ? String(window.__noxOrigTitle || '') : rawTitle;
  const title = effTitle.toLowerCase();
  const bodyText = ((document.body && document.body.innerText) || '').slice(0, 1800).toLowerCase();
  const hasInteractiveEl = !!document.querySelector(
    '#turnstile-wrapper, #challenge-stage, #challenge-error-title, #challenge-error-text, .cf-turnstile, iframe[src*="challenges.cloudflare.com"], input[name="cf-turnstile-response"]'
  );
  const hasCfEl = hasInteractiveEl || !!document.querySelector('#challenge-form, #cf-challenge-running, script[src*="challenge-platform"]');
  const interactiveText = bodyText.includes('verify you are human')
    || bodyText.includes('confirme que você é humano')
    || bodyText.includes('verificando que você é humano')
    || bodyText.includes('verificando se você é humano');
  const interactiveChallenge = hasInteractiveEl || interactiveText;
  const challenge = hasCfEl
    || interactiveChallenge
    || title.includes('just a moment')
    || title.includes('um momento')
    || title.includes('attention required')
    || title.includes('ddos-guard')
    || bodyText.includes('checking your browser')
    || bodyText.includes('cf-browser-verification')
    || bodyText.includes('challenge-platform');
  return {{ href, readyState: rs, metaRefresh, challenge, interactiveChallenge }};
}})()"#
    )
}

async fn run_on_main<T, F>(app: &AppHandle, f: F) -> Result<T, String>
where
    T: Send + 'static,
    F: FnOnce(AppHandle) -> Result<T, String> + Send + 'static,
{
    let (tx, rx) = oneshot::channel::<Result<T, String>>();
    let app_clone = app.clone();
    app.run_on_main_thread(move || {
        let _ = tx.send(f(app_clone));
    })
    .map_err(|e| format!("Falha ao despachar para thread principal: {e}"))?;
    match tokio::time::timeout(Duration::from_secs(15), rx).await {
        Ok(Ok(res)) => res,
        Ok(Err(_)) => Err("Canal de resposta da thread principal encerrado".into()),
        Err(_) => Err("Timeout aguardando thread principal WebView".into()),
    }
}

impl WebViewRpcServer {
    pub async fn start(app: AppHandle, data_root: PathBuf) -> Result<Arc<Self>, String> {
        let listener = TcpListener::bind("127.0.0.1:0")
            .await
            .map_err(|e| format!("Falha iniciando WebView RPC loopback: {e}"))?;
        let port = listener
            .local_addr()
            .map_err(|e| format!("Falha obtendo porta WebView RPC: {e}"))?
            .port();
        let token = random_hex(24);
        let config = WebViewRpcConfig {
            url: format!("http://127.0.0.1:{port}/wv-rpc"),
            token,
        };
        let (tx, mut rx) = oneshot::channel::<()>();
        let srv = Arc::new(Self {
            app,
            data_root,
            port,
            config,
            pending: Arc::new(StdMutex::new(PendingMap {
                waiters: HashMap::new(),
                chunk_buffers: HashMap::new(),
                load_waiters: HashMap::new(),
                current_urls: HashMap::new(),
                window_meta: HashMap::new(),
                docs: HashMap::new(),
                interactive_visible: HashSet::new(),
                user_closed: HashSet::new(),
                close_hook_attached: HashSet::new(),
                compact_dialog: HashSet::new(),
            })),
            eval_locks: Mutex::new(HashMap::new()),
            shutdown_tx: Mutex::new(Some(tx)),
            active_interactive: Arc::new(AtomicUsize::new(0)),
        });
        let srv_loop = srv.clone();
        tokio::spawn(async move {
            loop {
                tokio::select! {
                    _ = &mut rx => break,
                    acc = listener.accept() => {
                        match acc {
                            Ok((stream, _)) => {
                                let s = srv_loop.clone();
                                tokio::spawn(async move {
                                    let _ = s.handle_conn(stream).await;
                                });
                            }
                            Err(_) => break,
                        }
                    }
                }
            }
        });
        Ok(srv)
    }

    pub fn config(&self) -> WebViewRpcConfig {
        self.config.clone()
    }

    pub fn has_active_interactive(&self) -> bool {
        self.active_interactive.load(Ordering::SeqCst) > 0
    }

    pub async fn shutdown(&self) {
        if let Some(tx) = self.shutdown_tx.lock().await.take() {
            let _ = tx.send(());
        }
        self.active_interactive.store(0, Ordering::SeqCst);
        if let Ok(mut pm) = self.pending.lock() {
            pm.interactive_visible.clear();
            pm.user_closed.clear();
            pm.close_hook_attached.clear();
            pm.compact_dialog.clear();
        }
        self.eval_locks.lock().await.clear();
        let _ = run_on_main(&self.app, |app| {
            let labels: Vec<String> = app
                .webview_windows()
                .keys()
                .filter(|k| k.starts_with("wv-rpc-"))
                .cloned()
                .collect();
            for l in labels {
                if let Some(w) = app.get_webview_window(&l) {
                    let _ = w.destroy();
                }
            }
            Ok(())
        })
        .await;
    }

    async fn handle_conn(&self, mut stream: TcpStream) -> Result<(), String> {
        let mut buf = Vec::with_capacity(4096);
        let mut tmp = [0u8; 4096];
        let header_end = loop {
            let n = stream.read(&mut tmp).await.map_err(|e| e.to_string())?;
            if n == 0 {
                return Ok(());
            }
            buf.extend_from_slice(&tmp[..n]);
            if buf.len() > MAX_REQ_BYTES + 16384 {
                write_http(&mut stream, 413, "{\"error\":\"too_large\"}").await;
                return Ok(());
            }
            if let Some(pos) = buf.windows(4).position(|w| w == b"\r\n\r\n") {
                break pos + 4;
            }
        };
        let header_txt = String::from_utf8_lossy(&buf[..header_end]);
        let mut lines = header_txt.lines();
        let req_line = lines.next().unwrap_or("");
        let mut parts = req_line.split_whitespace();
        let method = parts.next().unwrap_or("");
        let path = parts.next().unwrap_or("");
        if method == "GET" {
            if let Some(doc_id) = path.strip_prefix("/wv-doc/") {
                if doc_id.len() == 32 && doc_id.bytes().all(|b| b.is_ascii_hexdigit()) {
                    let doc_entry = self
                        .pending
                        .lock()
                        .ok()
                        .and_then(|pm| pm.docs.get(doc_id).map(|(_, ct, bytes)| (ct.clone(), bytes.clone())));
                    if let Some((ct, bytes)) = doc_entry {
                        let hdr = format!(
                            "HTTP/1.1 200 OK\r\nContent-Type: {ct}\r\nCache-Control: no-store\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
                            bytes.len()
                        );
                        let _ = stream.write_all(hdr.as_bytes()).await;
                        let _ = stream.write_all(&bytes).await;
                        return Ok(());
                    }
                }
            }
            write_http(&mut stream, 404, "{\"error\":\"not_found\"}").await;
            return Ok(());
        }
        if method != "POST" || path != "/wv-rpc" {
            write_http(&mut stream, 404, "{\"error\":\"not_found\"}").await;
            return Ok(());
        }
        let mut content_len: usize = 0;
        let mut auth_tok = String::new();
        for line in lines {
            if let Some((k, v)) = line.split_once(':') {
                let kl = k.trim().to_ascii_lowercase();
                if kl == "content-length" {
                    content_len = v.trim().parse::<usize>().unwrap_or(0);
                } else if kl == "x-nox-wv-token" {
                    auth_tok = v.trim().to_string();
                }
            }
        }
        if !ct_eq(&auth_tok, &self.config.token) {
            write_http(&mut stream, 403, "{\"error\":\"forbidden\"}").await;
            return Ok(());
        }
        if content_len > MAX_REQ_BYTES {
            write_http(&mut stream, 413, "{\"error\":\"too_large\"}").await;
            return Ok(());
        }
        while buf.len() < header_end + content_len {
            let n = stream.read(&mut tmp).await.map_err(|e| e.to_string())?;
            if n == 0 {
                break;
            }
            buf.extend_from_slice(&tmp[..n]);
        }
        let body = &buf[header_end..(header_end + content_len).min(buf.len())];
        let payload: Value = match serde_json::from_slice(body) {
            Ok(v) => v,
            Err(_) => {
                write_http(&mut stream, 400, "{\"error\":\"invalid_json\"}").await;
                return Ok(());
            }
        };
        let resp = self.dispatch(payload).await;
        let resp_str = resp.to_string();
        write_http(&mut stream, 200, &resp_str).await;
        Ok(())
    }

    #[allow(clippy::too_many_arguments)]
    async fn ensure_and_navigate(
        &self,
        id: &str,
        profile_key: &str,
        target: Url,
        proxy_host_hint: Option<&str>,
        user_agent: Option<String>,
        js_interfaces: Option<Value>,
        init_scripts: Vec<String>,
        cookies: Vec<Cookie<'static>>,
        referer_fallback: Option<String>,
        extra_headers: Vec<(String, String)>,
        load_waiter: Option<(bool, oneshot::Sender<String>)>,
    ) -> Result<usize, String> {
        let label = window_label_for(id);
        let profile_dir = self.data_root.join("webview-profiles").join(profile_key);
        let eff_ua = user_agent
            .filter(|s| !s.trim().is_empty())
            .filter(|s| !should_suppress_spoofed_android_ua(s));
        let req_iface_keys = js_iface_key_set(js_interfaces.as_ref());
        let probe_host = if matches!(target.scheme(), "http" | "https") {
            target
                .host_str()
                .filter(|h| !crate::webview::is_loopback_host(h))
        } else {
            None
        }
        .or(proxy_host_hint);
        let eff_proxy_url = match probe_host {
            Some(h) => crate::webview::resolve_ipv4_aligned_proxy_for_host(h)
                .await
                .ok()
                .flatten(),
            None => None,
        };

        // Destroy and rebuild cleanly if UA, profile dir, JS interface init set, referer fallback, extra headers, initScripts, or proxy changed.
        let needs_recreate = self
            .pending
            .lock()
            .ok()
            .and_then(|pm| {
                pm.window_meta.get(&label).map(|meta| {
                    meta.user_agent != eff_ua
                        || meta.profile_dir != profile_dir
                        || meta.referer_fallback != referer_fallback
                        || meta.extra_headers_key != extra_headers
                        || !req_iface_keys.is_subset(&meta.js_iface_keys)
                        || meta.init_scripts_key != init_scripts
                        || meta.proxy_url != eff_proxy_url
                })
            })
            .unwrap_or(false);

        if needs_recreate {
            let lbl_drop = label.clone();
            let pending_drop = self.pending.clone();
            let _ = run_on_main(&self.app, move |app| {
                if let Some(win) = app.get_webview_window(&lbl_drop) {
                    let _ = win.destroy();
                }
                if let Ok(mut pm) = pending_drop.lock() {
                    pm.window_meta.remove(&lbl_drop);
                }
                Ok(())
            })
            .await;
            tokio::time::sleep(Duration::from_millis(80)).await;
        }

        let pending_title = self.pending.clone();
        let pending_load = self.pending.clone();
        let pending_meta = self.pending.clone();
        let meta_ua = eff_ua.clone();
        let meta_profile_dir = profile_dir.clone();
        let meta_referer = referer_fallback.clone();
        let meta_extra_headers = extra_headers.clone();
        let meta_proxy_url = eff_proxy_url.clone();
        let lbl_meta = label.clone();

        run_on_main(&self.app, move |app| {
            let mut injected = 0usize;

            if let Some(win) = app.get_webview_window(&label) {
                configure_webview_cookie_policy(&win);
                for ck in &cookies {
                    if win.set_cookie(ck.clone()).is_ok() {
                        injected += 1;
                    }
                }
                if let Some(spec) = js_interfaces.as_ref().filter(|v| v.is_object()) {
                    let spec_json = serde_json::to_string(spec).unwrap_or_else(|_| "{}".into());
                    let _ = win.eval(&format!(
                        "try{{if(window.__noxRegisterJsInterfaces)window.__noxRegisterJsInterfaces({spec_json});}}catch(_){{}}"
                    ));
                }
                let has_waiter = load_waiter.is_some();
                if let Some((ignore_blank, ltx)) = load_waiter {
                    if let Ok(mut pm) = pending_meta.lock() {
                        pm.load_waiters.insert(label.clone(), (ignore_blank, ltx));
                    }
                }
                if target.as_str() == "about:blank" && !has_waiter {
                    return Ok(injected);
                }
                navigate_with_native_headers(&win, &target, meta_referer.as_deref(), &meta_extra_headers)
                    .map_err(|e| format!("Falha ao navegar WebView oculta: {e}"))?;
                return Ok(injected);
            }

            let _ = std::fs::create_dir_all(&profile_dir);
            let label_for_load = label.clone();
            let mut init_js = capture_init_script().to_string();
            if let Some(ref ref_url) = referer_fallback {
                let ref_lit = serde_json::to_string(ref_url).unwrap_or_else(|_| "\"\"".into());
                init_js.push_str(&format!(
                    "\ntry{{if(!document.referrer)Object.defineProperty(document,'referrer',{{get:()=>{ref_lit},configurable:true}});}}catch(_){{}}"
                ));
            }
            if let Some(spec) = js_interfaces.as_ref().filter(|v| v.is_object()) {
                let spec_json = serde_json::to_string(spec).unwrap_or_else(|_| "{}".into());
                init_js.push_str(&format!(
                    "\ntry{{if(window.__noxRegisterJsInterfaces)window.__noxRegisterJsInterfaces({spec_json});}}catch(_){{}}"
                ));
            }
            for sc in &init_scripts {
                if !sc.trim().is_empty() {
                    init_js.push_str("\ntry {\n");
                    init_js.push_str(sc);
                    init_js.push_str("\n} catch (_e) {}\n");
                }
            }

            let need_pre_nav = !cookies.is_empty() || meta_referer.is_some() || !meta_extra_headers.is_empty();
            let initial_url = if need_pre_nav {
                Url::parse("about:blank").unwrap_or_else(|_| target.clone())
            } else {
                target.clone()
            };

            if !need_pre_nav {
                if let Some((ignore_blank, ltx)) = load_waiter {
                    if let Ok(mut pm) = pending_meta.lock() {
                        pm.load_waiters.insert(label.clone(), (ignore_blank, ltx));
                    }
                    let mut builder =
                        WebviewWindowBuilder::new(&app, &label, WebviewUrl::External(initial_url))
                            .title("nox-wv-worker")
                            .inner_size(1280.0, 720.0)
                            .visible(false)
                            .skip_taskbar(true)
                            .data_directory(profile_dir)
                            .initialization_script(&init_js)
                            .on_document_title_changed(move |_win, title| {
                                if let Ok(mut pm) = pending_title.lock() {
                                    handle_title_payload(&mut pm, &title);
                                }
                            })
                            .on_page_load(move |_win, payload| {
                                if matches!(payload.event(), PageLoadEvent::Finished) {
                                    let final_u = payload.url().to_string();
                                    if let Ok(mut pm) = pending_load.lock() {
                                        if final_u != "about:blank" {
                                            pm.current_urls
                                                .insert(label_for_load.clone(), final_u.clone());
                                        }
                                        let skip = pm
                                            .load_waiters
                                            .get(&label_for_load)
                                            .is_some_and(|(ign, _)| *ign && final_u == "about:blank");
                                        if skip {
                                            return;
                                        }
                                        if let Some((_, tx)) = pm.load_waiters.remove(&label_for_load) {
                                            let _ = tx.send(final_u);
                                        }
                                    }
                                }
                            });
                    if let Some(ua) = eff_ua {
                        builder = builder.user_agent(&ua);
                    }
                    if let Some(purl) = eff_proxy_url.as_deref().and_then(|s| Url::parse(s).ok()) {
                        builder = builder.proxy_url(purl);
                    }
                    let win = match builder.build() {
                        Ok(w) => w,
                        Err(e) => {
                            if let Ok(mut pm) = pending_meta.lock() {
                                pm.load_waiters.remove(&lbl_meta);
                            }
                            return Err(format!("Falha criando WebView oculta: {e}"));
                        }
                    };
                    configure_webview_cookie_policy(&win);
                    attach_crash_recovery(&win);
                    if let Ok(mut pm) = pending_meta.lock() {
                        pm.window_meta.insert(
                            lbl_meta,
                            WindowMeta {
                                user_agent: meta_ua,
                                profile_dir: meta_profile_dir,
                                js_iface_keys: req_iface_keys,
                                referer_fallback: meta_referer,
                                extra_headers_key: meta_extra_headers,
                                init_scripts_key: init_scripts,
                                proxy_url: meta_proxy_url,
                            },
                        );
                    }
                    return Ok(0);
                }
            }

            // Build on about:blank first so injected cookies and native request headers
            // are applied before the very first HTTP navigation request is sent to `target`.
            let mut builder =
                WebviewWindowBuilder::new(&app, &label, WebviewUrl::External(initial_url))
                    .title("nox-wv-worker")
                    .inner_size(1280.0, 720.0)
                    .visible(false)
                    .skip_taskbar(true)
                    .data_directory(profile_dir)
                    .initialization_script(&init_js)
                    .on_document_title_changed(move |_win, title| {
                        if let Ok(mut pm) = pending_title.lock() {
                            handle_title_payload(&mut pm, &title);
                        }
                    })
                    .on_page_load(move |_win, payload| {
                        if matches!(payload.event(), PageLoadEvent::Finished) {
                            let final_u = payload.url().to_string();
                            if let Ok(mut pm) = pending_load.lock() {
                                if final_u != "about:blank" {
                                    pm.current_urls
                                        .insert(label_for_load.clone(), final_u.clone());
                                }
                                let skip = pm
                                    .load_waiters
                                    .get(&label_for_load)
                                    .is_some_and(|(ign, _)| *ign && final_u == "about:blank");
                                if skip {
                                    return;
                                }
                                if let Some((_, tx)) = pm.load_waiters.remove(&label_for_load) {
                                    let _ = tx.send(final_u);
                                }
                            }
                        }
                    });
            if let Some(ua) = eff_ua {
                builder = builder.user_agent(&ua);
            }
            if let Some(purl) = eff_proxy_url.as_deref().and_then(|s| Url::parse(s).ok()) {
                builder = builder.proxy_url(purl);
            }
            let win = builder
                .build()
                .map_err(|e| format!("Falha criando WebView oculta: {e}"))?;
            configure_webview_cookie_policy(&win);
            attach_crash_recovery(&win);

            if let Ok(mut pm) = pending_meta.lock() {
                pm.window_meta.insert(
                    lbl_meta.clone(),
                    WindowMeta {
                        user_agent: meta_ua,
                        profile_dir: meta_profile_dir,
                        js_iface_keys: req_iface_keys,
                        referer_fallback: meta_referer.clone(),
                        extra_headers_key: meta_extra_headers.clone(),
                        init_scripts_key: init_scripts,
                        proxy_url: meta_proxy_url,
                    },
                );
            }

            if need_pre_nav {
                for ck in &cookies {
                    if win.set_cookie(ck.clone()).is_ok() {
                        injected += 1;
                    }
                }
                if let Some((ignore_blank, ltx)) = load_waiter {
                    if let Ok(mut pm) = pending_meta.lock() {
                        pm.load_waiters.insert(lbl_meta.clone(), (ignore_blank, ltx));
                    }
                }
                if target.as_str() != "about:blank" {
                    let nav_res = navigate_with_native_headers(&win, &target, meta_referer.as_deref(), &meta_extra_headers);
                    if let Err(e) = nav_res {
                        if let Ok(mut pm) = pending_meta.lock() {
                            pm.load_waiters.remove(&lbl_meta);
                        }
                        return Err(format!("Falha ao navegar WebView oculta: {e}"));
                    }
                }
            }
            Ok(injected)
        })
        .await
    }

    async fn eval_lock_for(&self, label: &str) -> Arc<Mutex<()>> {
        let mut map = self.eval_locks.lock().await;
        map.entry(label.to_string())
            .or_insert_with(|| Arc::new(Mutex::new(())))
            .clone()
    }

    async fn eval_and_capture(&self, label: &str, script: &str, timeout: Duration) -> String {
        let label_lock = self.eval_lock_for(label).await;
        let _eval_guard = label_lock.lock().await;
        #[cfg(target_os = "linux")]
        {
            let (tx, rx) = oneshot::channel::<String>();
            let lbl = label.to_string();
            let script_owned = script.to_string();
            let eval_res = run_on_main(&self.app, move |app| {
                let Some(win) = app.get_webview_window(&lbl) else {
                    return Err("WebView não encontrada".into());
                };
                win.with_webview(move |webview| {
                    use java_script_core::ValueExt;
                    use webkit2gtk::WebViewExt;
                    webview.inner().evaluate_javascript(
                        &script_owned,
                        None,
                        None,
                        None::<&webkit2gtk::gio::Cancellable>,
                        move |res| {
                            let out = match res {
                                Ok(val) => {
                                    if val.is_undefined() || val.is_null() {
                                        "null".to_string()
                                    } else if let Some(j) = val.to_json(0) {
                                        j.to_string()
                                    } else {
                                        serde_json::to_string(&val.to_str().to_string())
                                            .unwrap_or_else(|_| "null".into())
                                    }
                                }
                                Err(_) => "null".to_string(),
                            };
                            let _ = tx.send(out);
                        },
                    );
                })
                .map_err(|e| e.to_string())
            })
            .await;
            if eval_res.is_err() {
                return "null".into();
            }
            return match tokio::time::timeout(timeout, rx).await {
                Ok(Ok(v)) => v,
                _ => "null".into(),
            };
        }
        #[cfg(not(target_os = "linux"))]
        {
            let nonce = random_hex(8);
            let (tx, rx) = oneshot::channel::<String>();
            if let Ok(mut pm) = self.pending.lock() {
                pm.waiters.insert(nonce.clone(), tx);
            }
            let script_lit = serde_json::to_string(script).unwrap_or_else(|_| "\"\"".into());
            let wrapper = format!(
                r#"(async () => {{
  try {{
    if (typeof document.title === 'string' && !document.title.startsWith('{TITLE_PREFIX}') && !document.title.startsWith('{TITLE_CHUNK_PREFIX}')) {{
      window.__noxOrigTitle = document.title;
    }}
  }} catch (_e) {{}}
  let __r = null;
  try {{ __r = await (0, eval)({script_lit}); }} catch (_e) {{ __r = null; }}
  let __enc = "null";
  try {{ __enc = JSON.stringify(__r === undefined ? null : __r); }} catch (_e) {{ __enc = JSON.stringify(String(__r)); }}
  if (__enc.length <= {EVAL_CHUNK_SIZE}) {{
    document.title = "{TITLE_PREFIX}{nonce}:" + __enc;
  }} else {{
    const __total = Math.ceil(__enc.length / {EVAL_CHUNK_SIZE});
    for (let __i = 0; __i < __total; __i++) {{
      const __slice = __enc.slice(__i * {EVAL_CHUNK_SIZE}, (__i + 1) * {EVAL_CHUNK_SIZE});
      document.title = "{TITLE_CHUNK_PREFIX}{nonce}:" + __i + ":" + __total + ":" + __slice;
      if (__i + 1 < __total) {{
        await new Promise((res) => setTimeout(res, 8));
      }}
    }}
  }}
}})();"#
            );
            let lbl = label.to_string();
            let eval_res = run_on_main(&self.app, move |app| {
                let Some(win) = app.get_webview_window(&lbl) else {
                    return Err("WebView não encontrada".into());
                };
                win.eval(&wrapper).map_err(|e| e.to_string())
            })
            .await;
            if eval_res.is_err() {
                if let Ok(mut pm) = self.pending.lock() {
                    pm.waiters.remove(&nonce);
                    pm.chunk_buffers.remove(&nonce);
                }
                return "null".into();
            }
            match tokio::time::timeout(timeout, rx).await {
                Ok(Ok(v)) => v,
                _ => {
                    if let Ok(mut pm) = self.pending.lock() {
                        pm.waiters.remove(&nonce);
                        pm.chunk_buffers.remove(&nonce);
                    }
                    "null".into()
                }
            }
        }
    }

    pub(crate) async fn dispatch(&self, req: Value) -> Value {
        let op = req.get("op").and_then(|v| v.as_str()).unwrap_or("");
        let id = req.get("id").and_then(|v| v.as_str()).unwrap_or("default");
        let label = window_label_for(id);

        match op {
            "load_url" => {
                let total_start = Instant::now();
                let raw_url = req.get("url").and_then(|v| v.as_str()).unwrap_or("");
                let parsed = match Url::parse(raw_url) {
                    Ok(u) if matches!(u.scheme(), "http" | "https") => u,
                    _ => return json!({ "error": "invalid_url" }),
                };
                let profile_key = profile_key_for_request(&req, Some(&parsed));
                let explicit_ua = req.get("userAgent").and_then(|v| v.as_str());
                let mut hdrs = extract_headers(&req, explicit_ua);
                let cookies_to_inject =
                    parse_cookies_to_inject(&req, hdrs.cookie_header.as_deref(), &parsed);
                if !cookies_to_inject.is_empty() {
                    hdrs.applied_headers.push("Cookie".to_string());
                }
                let js_ifaces = req.get("jsInterfaces").cloned().filter(|v| v.is_object());
                let init_scripts: Vec<String> = req
                    .get("initScripts")
                    .and_then(|v| v.as_array())
                    .map(|arr| {
                        arr.iter()
                            .filter_map(|x| x.as_str().map(str::to_string))
                            .filter(|s| !s.trim().is_empty())
                            .collect()
                    })
                    .unwrap_or_default();

                let (ltx, lrx) = oneshot::channel::<String>();
                let load_start = Instant::now();
                let cookies_injected = match self
                    .ensure_and_navigate(
                        id,
                        &profile_key,
                        parsed.clone(),
                        None,
                        hdrs.user_agent.clone(),
                        js_ifaces.clone(),
                        init_scripts,
                        cookies_to_inject,
                        hdrs.referer_fallback.clone(),
                        hdrs.extra_headers.clone(),
                        Some((true, ltx)),
                    )
                    .await
                {
                    Ok(n) => n,
                    Err(e) => {
                        if let Ok(mut pm) = self.pending.lock() {
                            pm.load_waiters.remove(&label);
                        }
                        return json!({ "error": e });
                    }
                };

                let load_timeout = LOAD_OVERALL_BUDGET
                    .saturating_sub(total_start.elapsed())
                    .min(INITIAL_LOAD_CAP);
                let mut final_url = match tokio::time::timeout(load_timeout, lrx).await {
                    Ok(Ok(u)) => u,
                    _ => {
                        if let Ok(mut pm) = self.pending.lock() {
                            pm.load_waiters.remove(&label);
                            pm.current_urls
                                .get(&label)
                                .cloned()
                                .unwrap_or_else(|| parsed.to_string())
                        } else {
                            parsed.to_string()
                        }
                    }
                };
                let load_ms = load_start.elapsed().as_millis() as u64;

                // Passive redirect/stability polling (max 8s, bounded inside 18s total budget).
                // Never attempts to bypass or solve CAPTCHA/Cloudflare interstitials.
                let stab_start = Instant::now();
                let stab_budget = LOAD_OVERALL_BUDGET
                    .saturating_sub(total_start.elapsed())
                    .saturating_sub(Duration::from_secs(2))
                    .min(STABILIZE_MAX);
                let probe_js = stabilize_probe_script();
                let mut last_stable_href: Option<String> = None;
                let mut stable_count = 0u32;
                let mut challenge_detected = false;
                let mut interactive_challenge = false;

                if !stab_budget.is_zero() {
                    loop {
                        let remaining = stab_budget.saturating_sub(stab_start.elapsed());
                        if remaining.is_zero() {
                            break;
                        }
                        let probe_timeout = remaining.min(Duration::from_secs(2));
                        let probe_raw = self
                            .eval_and_capture(&label, &probe_js, probe_timeout)
                            .await;
                        if let Ok(probe) = serde_json::from_str::<Value>(&probe_raw) {
                            if probe.is_object() {
                                let href = probe
                                    .get("href")
                                    .and_then(|v| v.as_str())
                                    .unwrap_or("");
                                if let Ok(hu) = Url::parse(href) {
                                    if matches!(hu.scheme(), "http" | "https") {
                                        final_url = hu.to_string();
                                    }
                                }
                                let ready_state = probe
                                    .get("readyState")
                                    .and_then(|v| v.as_str())
                                    .unwrap_or("");
                                let meta_refresh = probe
                                    .get("metaRefresh")
                                    .and_then(|v| v.as_bool())
                                    .unwrap_or(false);
                                let challenge = probe
                                    .get("challenge")
                                    .and_then(|v| v.as_bool())
                                    .unwrap_or(false);
                                let interactive = probe
                                    .get("interactiveChallenge")
                                    .and_then(|v| v.as_bool())
                                    .unwrap_or(false);
                                challenge_detected = challenge;
                                interactive_challenge = interactive;

                                if ready_state == "complete" && interactive && stab_start.elapsed() >= Duration::from_millis(1200) {
                                    break;
                                }
                                if ready_state == "complete" && !meta_refresh && !challenge {
                                    if last_stable_href.as_deref() == Some(href) {
                                        stable_count += 1;
                                    } else {
                                        last_stable_href = Some(href.to_string());
                                        stable_count = 1;
                                    }
                                    if stable_count >= 2 {
                                        break;
                                    }
                                } else {
                                    last_stable_href = None;
                                    stable_count = 0;
                                }
                            } else {
                                last_stable_href = None;
                                stable_count = 0;
                            }
                        } else {
                            last_stable_href = None;
                            stable_count = 0;
                        }

                        if stab_start.elapsed() + STABILIZE_POLL_INTERVAL >= stab_budget {
                            break;
                        }
                        tokio::time::sleep(STABILIZE_POLL_INTERVAL).await;
                    }
                }
                let stabilize_ms = stab_start.elapsed().as_millis() as u64;

                let cookies_start = Instant::now();
                let lbl_ck = label.clone();
                let fu_ck = final_url.clone();
                let init_ck = parsed.clone();
                let (cookies, cookie_list) = run_on_main(&self.app, move |app| {
                    let Some(win) = app.get_webview_window(&lbl_ck) else {
                        return Ok((String::new(), Vec::<Value>::new()));
                    };
                    let mut query_urls: Vec<Url> = vec![init_ck.clone()];
                    if let Ok(fu) = Url::parse(&fu_ck) {
                        if matches!(fu.scheme(), "http" | "https") && fu.as_str() != init_ck.as_str() {
                            query_urls.push(fu);
                        }
                    }
                    let mut seen: HashSet<(String, String, String)> = HashSet::new();
                    let mut legacy_parts: Vec<String> = Vec::new();
                    let mut attrs: Vec<Value> = Vec::new();
                    for qu in query_urls {
                        if let Ok(list) = win.cookies_for_url(qu) {
                            for c in list {
                                let ck_json = cookie_to_json(&c);
                                let key = (
                                    c.name().to_string(),
                                    ck_json["domain"].as_str().unwrap_or("").to_string(),
                                    ck_json["path"].as_str().unwrap_or("/").to_string(),
                                );
                                if seen.insert(key) {
                                    legacy_parts.push(format!("{}={}", c.name(), c.value()));
                                    attrs.push(ck_json);
                                }
                            }
                        }
                    }
                    Ok((legacy_parts.join("; "), attrs))
                })
                .await
                .unwrap_or_else(|_| (String::new(), Vec::new()));
                let cookies_ms = cookies_start.elapsed().as_millis() as u64;

                let eval_start = Instant::now();
                let eval_budget = LOAD_OVERALL_BUDGET
                    .saturating_sub(total_start.elapsed())
                    .max(Duration::from_millis(750))
                    .min(Duration::from_secs(3));
                if let Some(spec) = js_ifaces.as_ref() {
                    let spec_json = serde_json::to_string(spec).unwrap_or_else(|_| "{}".into());
                    let _ = self
                        .eval_and_capture(
                            &label,
                            &format!("(() => {{ if(window.__noxRegisterJsInterfaces)window.__noxRegisterJsInterfaces({spec_json}); return true; }})()"),
                            eval_budget.min(Duration::from_millis(1200)),
                        )
                        .await;
                }
                let reqs_raw = self
                    .eval_and_capture(
                        &label,
                        "((() => { if (window.__noxScanMedia) window.__noxScanMedia(); const jc = (window.__noxJsCalls || []).splice(0, 500); return { ua: navigator.userAgent || '', reqs: (window.__noxWvReqs || []).splice(0, 200), console: (window.__noxWvConsole || []).splice(0, 200), jsCalls: jc }; })())",
                        eval_budget,
                    )
                    .await;
                let eval_ms = eval_start.elapsed().as_millis() as u64;
                let total_ms = total_start.elapsed().as_millis() as u64;

                let captured: Value =
                    serde_json::from_str(&reqs_raw).unwrap_or_else(|_| json!({}));
                let real_ua = captured
                    .get("ua")
                    .and_then(|v| v.as_str())
                    .filter(|s| !s.trim().is_empty())
                    .map(|s| s.to_string())
                    .or_else(|| hdrs.user_agent.clone())
                    .unwrap_or_default();
                let requests = captured.get("reqs").cloned().unwrap_or_else(|| json!([]));
                let console = captured
                    .get("console")
                    .cloned()
                    .unwrap_or_else(|| json!([]));
                let js_calls = captured
                    .get("jsCalls")
                    .cloned()
                    .unwrap_or_else(|| json!([]));
                json!({
                    "finalUrl": final_url,
                    "userAgent": real_ua,
                    "cookies": cookies,
                    "cookieList": cookie_list,
                    "cookiesInjected": cookies_injected,
                    "requests": requests,
                    "console": console,
                    "jsCalls": js_calls,
                    "profileKey": profile_key,
                    "challengeDetected": challenge_detected,
                    "interactiveChallenge": interactive_challenge,
                    "appliedHeaders": hdrs.applied_headers,
                    "unappliedHeaders": hdrs.unapplied_headers,
                    "loadMs": load_ms,
                    "stabilizeMs": stabilize_ms,
                    "cookiesMs": cookies_ms,
                    "evalMs": eval_ms,
                    "totalMs": total_ms
                })
            }
            "load_data" => {
                let data = req.get("data").and_then(|v| v.as_str()).unwrap_or("");
                let mime = req
                    .get("mimeType")
                    .and_then(|v| v.as_str())
                    .unwrap_or("text/html");
                let enc = req
                    .get("encoding")
                    .and_then(|v| v.as_str())
                    .unwrap_or("UTF-8");
                let js_ifaces = req.get("jsInterfaces").cloned().filter(|v| v.is_object());
                let init_scripts: Vec<String> = req
                    .get("initScripts")
                    .and_then(|v| v.as_array())
                    .map(|arr| {
                        arr.iter()
                            .filter_map(|x| x.as_str().map(str::to_string))
                            .filter(|s| !s.trim().is_empty())
                            .collect()
                    })
                    .unwrap_or_default();
                let base_url_opt = req
                    .get("baseUrl")
                    .and_then(|v| v.as_str())
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .and_then(|s| Url::parse(s).ok())
                    .filter(|u| matches!(u.scheme(), "http" | "https"));
                let explicit_ua = req.get("userAgent").and_then(|v| v.as_str());
                let hdrs = extract_headers(&req, explicit_ua);
                let cookies_to_inject = match base_url_opt.as_ref() {
                    Some(b) => parse_cookies_to_inject(&req, hdrs.cookie_header.as_deref(), b),
                    None => Vec::new(),
                };
                let use_doc_store = match base_url_opt {
                    Some(ref b) => !is_origin_stub_html(data, Some(b)),
                    None => true,
                };
                // R10-AD2-09 (Toon Livre Turnstile code 110200): On Linux WebKitGTK, load HTML directly
                // via `load_html(data, Some(base_url))` so `window.location.origin`/hostname equals the
                // real extension domain instead of `http://127.0.0.1:<port>/wv-doc/...`.
                // R27: On Windows WebView2, intercept a one-shot HTTPS URL under the real base origin
                // via `AddWebResourceRequestedFilter` + `WebResourceRequestedEventHandler`.
                #[cfg(target_os = "linux")]
                let use_native_base_html = use_doc_store && base_url_opt.is_some();
                #[cfg(target_os = "windows")]
                let use_native_base_html = use_doc_store && base_url_opt.is_some();
                #[cfg(not(any(target_os = "linux", target_os = "windows")))]
                let use_native_base_html = false;

                let target_url = if use_native_base_html {
                    Url::parse("about:blank").unwrap()
                } else if use_doc_store {
                    let doc_id = random_hex(16);
                    let ct = format!("{mime}; charset={enc}");
                    if let Ok(mut pm) = self.pending.lock() {
                        if pm.docs.len() >= 64 {
                            pm.docs.clear();
                        }
                        pm.docs
                            .insert(doc_id.clone(), (label.clone(), ct, data.as_bytes().to_vec()));
                    }
                    let Ok(parsed) = Url::parse(&format!("http://127.0.0.1:{}/wv-doc/{doc_id}", self.port)) else {
                        return json!({ "error": "invalid_doc_url" });
                    };
                    parsed
                } else {
                    base_url_opt.clone().unwrap()
                };
                let has_module = {
                    let low = data.to_ascii_lowercase();
                    low.contains("type=\"module\"") || low.contains("type='module'")
                };
                let needs_turnstile_stabilize = {
                    let low = data.to_ascii_lowercase();
                    js_ifaces.is_some()
                        || low.contains("turnstile")
                        || low.contains("challenges.cloudflare.com")
                };
                if needs_turnstile_stabilize {
                    if let Ok(mut pm) = self.pending.lock() {
                        pm.compact_dialog.insert(label.clone());
                    }
                }
                let profile_key = profile_key_for_request(&req, base_url_opt.as_ref());
                let (ltx, lrx) = oneshot::channel::<String>();
                let ensure_res = self
                    .ensure_and_navigate(
                        id,
                        &profile_key,
                        target_url,
                        base_url_opt.as_ref().and_then(|u| u.host_str()),
                        hdrs.user_agent.clone(),
                        js_ifaces.clone(),
                        init_scripts,
                        cookies_to_inject,
                        hdrs.referer_fallback.clone(),
                        hdrs.extra_headers.clone(),
                        if use_native_base_html { None } else { Some((true, ltx)) },
                    )
                    .await;
                let mut html_with_boot = data.to_string();
                if let Some(ref spec) = js_ifaces {
                    let spec_json = serde_json::to_string(spec).unwrap_or_else(|_| "{}".into());
                    let boot = format!(
                        "<script>(function(){{try{{window.__noxJsCalls=window.__noxJsCalls||[];window.__noxWvReqs=window.__noxWvReqs||[];window.__noxWvConsole=window.__noxWvConsole||[];var spec={spec_json};for(var iface in spec){{if(!Object.prototype.hasOwnProperty.call(spec,iface))continue;if(!window[iface]||typeof window[iface]!=='object')window[iface]={{}};var ms=spec[iface];if(!Array.isArray(ms))continue;for(var i=0;i<ms.length;i++){{(function(ifc,m){{if(typeof window[ifc][m]==='function'&&window[ifc][m].__noxStub)return;var fn=function(){{var args=[];for(var j=0;j<arguments.length;j++){{var a=arguments[j];if(a===null||a===undefined)args.push(null);else if(typeof a==='string'||typeof a==='number'||typeof a==='boolean')args.push(a);else{{try{{args.push(JSON.stringify(a));}}catch(_){{args.push(String(a));}}}}}}if(window.__noxJsCalls.length<500)window.__noxJsCalls.push({{iface:ifc,method:m,args:args}});}};fn.__noxStub=true;window[ifc][m]=fn;}})(iface,ms[i]);}}}}}}catch(_){{}}}})();</script>"
                    );
                    if let Some(idx) = html_with_boot.to_ascii_lowercase().find("<head>") {
                        html_with_boot.insert_str(idx + 6, &boot);
                    } else if let Some(idx) = html_with_boot.to_ascii_lowercase().find("<head ") {
                        if let Some(gt) = html_with_boot[idx..].find('>') {
                            html_with_boot.insert_str(idx + gt + 1, &boot);
                        } else {
                            html_with_boot = format!("{boot}{html_with_boot}");
                        }
                    } else {
                        html_with_boot = format!("{boot}{html_with_boot}");
                    }
                }
                let mut virtual_final_url: Option<String> = None;
                let native_load_res = if use_native_base_html && ensure_res.is_ok() {
                    #[cfg(target_os = "linux")]
                    {
                        let (nltx, nlrx) = oneshot::channel::<String>();
                        if let Ok(mut pm) = self.pending.lock() {
                            pm.load_waiters.insert(label.clone(), (true, nltx));
                        }
                        let lbl_html = label.clone();
                        let html_owned = html_with_boot;
                        let base_owned = base_url_opt.as_ref().unwrap().to_string();
                        virtual_final_url = Some(base_owned.clone());
                        if let Ok(mut pm) = self.pending.lock() {
                            pm.current_urls.insert(label.clone(), base_owned.clone());
                        }
                        let applied = run_on_main(&self.app, move |app| {
                            let Some(win) = app.get_webview_window(&lbl_html) else {
                                return Err("WebView não encontrada".into());
                            };
                            win.with_webview(move |webview| {
                                use webkit2gtk::WebViewExt;
                                let wv = webview.inner();
                                wv.load_html(&html_owned, Some(&base_owned));
                            })
                            .map_err(|e| format!("Falha ao aplicar load_html com origem real: {e}"))
                        })
                        .await;
                        if applied.is_ok() {
                            let _ = tokio::time::timeout(Duration::from_secs(8), nlrx).await;
                        } else if let Ok(mut pm) = self.pending.lock() {
                            pm.load_waiters.remove(&label);
                        }
                        applied.map(|_| 0usize)
                    }
                    #[cfg(target_os = "windows")]
                    {
                        let base_u = base_url_opt.as_ref().unwrap();
                        let doc_id = random_hex(16);
                        let scheme = base_u.scheme();
                        let host = base_u.host_str().unwrap_or("localhost");
                        let port_part = base_u.port().map(|p| format!(":{p}")).unwrap_or_default();
                        let virtual_url = format!("{scheme}://{host}{port_part}/__nox_wv_doc/{doc_id}");
                        virtual_final_url = Some(virtual_url.clone());
                        if let Ok(mut pm) = self.pending.lock() {
                            pm.current_urls.insert(label.clone(), base_u.to_string());
                        }
                        let ct = format!("{mime}; charset={enc}");
                        let body_bytes = html_with_boot.into_bytes();
                        let (nltx, nlrx) = oneshot::channel::<String>();
                        if let Ok(mut pm) = self.pending.lock() {
                            pm.load_waiters.insert(label.clone(), (true, nltx));
                        }
                        let lbl_html = label.clone();
                        let filter_url = virtual_url.clone();
                        let nav_url = virtual_url.clone();
                        let applied = run_on_main(&self.app, move |app| {
                            let Some(win) = app.get_webview_window(&lbl_html) else {
                                return Err("WebView não encontrada".into());
                            };
                            let filter_u = filter_url.clone();
                            let ct_h = ct.clone();
                            let bytes_arc = Arc::new(body_bytes);
                            let served = Arc::new(std::sync::atomic::AtomicBool::new(false));
                            win.with_webview(move |webview| {
                                use webview2_com::Microsoft::Web::WebView2::Win32::{
                                    COREWEBVIEW2_WEB_RESOURCE_CONTEXT_DOCUMENT,
                                    ICoreWebView2Environment,
                                    ICoreWebView2_2,
                                };
                                use webview2_com::WebResourceRequestedEventHandler;
                                use windows::Win32::Foundation::HGLOBAL;
                                use windows::Win32::System::Com::StructuredStorage::CreateStreamOnHGlobal;
                                use windows::Win32::System::Com::STREAM_SEEK_SET;
                                use windows_core::{Interface, HSTRING, PCWSTR, PWSTR};
                                unsafe {
                                    if let Ok(core) = webview.controller().CoreWebView2() {
                                        if let Ok(env) = core.cast::<ICoreWebView2_2>().and_then(|c| c.Environment()) {
                                            let env_c: ICoreWebView2Environment = env;
                                            let filter_h = HSTRING::from(&filter_u);
                                            let _ = core.AddWebResourceRequestedFilter(
                                                PCWSTR(filter_h.as_ptr()),
                                                COREWEBVIEW2_WEB_RESOURCE_CONTEXT_DOCUMENT,
                                            );
                                            let target_match = filter_u.clone();
                                            let bytes_c = bytes_arc.clone();
                                            let served_c = served.clone();
                                            let mut token = 0i64;
                                            let handler = WebResourceRequestedEventHandler::create(Box::new(move |_sender, args| {
                                                let Some(args) = args else { return Ok(()); };
                                                let Ok(req) = args.Request() else { return Ok(()); };
                                                let mut uri_ptr = PWSTR::null();
                                                let uri_ok = req.Uri(&mut uri_ptr).is_ok() && !uri_ptr.is_null();
                                                let matches = if uri_ok {
                                                    let s = webview2_com::take_pwstr(uri_ptr);
                                                    s == target_match
                                                } else {
                                                    false
                                                };
                                                if !matches || served_c.swap(true, std::sync::atomic::Ordering::SeqCst) {
                                                    return Ok(());
                                                }
                                                if let Ok(stream) = CreateStreamOnHGlobal(HGLOBAL::default(), true) {
                                                    let mut written = 0u32;
                                                    let _ = stream.Write(
                                                        bytes_c.as_ptr() as *const core::ffi::c_void,
                                                        bytes_c.len() as u32,
                                                        Some(&mut written),
                                                    );
                                                    let _ = stream.Seek(0, STREAM_SEEK_SET, None);
                                                    let reason = HSTRING::from("OK");
                                                    let hdrs_h = HSTRING::from(format!("Content-Type: {ct_h}\r\nCache-Control: no-store"));
                                                    if let Ok(resp) = env_c.CreateWebResourceResponse(
                                                        &stream,
                                                        200,
                                                        PCWSTR(reason.as_ptr()),
                                                        PCWSTR(hdrs_h.as_ptr()),
                                                    ) {
                                                        let _ = args.SetResponse(&resp);
                                                    }
                                                }
                                                Ok(())
                                            }));
                                            let _ = core.add_WebResourceRequested(&handler, &mut token);
                                            let nav_h = HSTRING::from(&nav_url);
                                            let _ = core.Navigate(PCWSTR(nav_h.as_ptr()));
                                        }
                                    }
                                }
                            })
                            .map_err(|e| format!("Falha ao aplicar interceptação load_data WebView2: {e}"))
                        })
                        .await;
                        if applied.is_ok() {
                            let _ = tokio::time::timeout(Duration::from_secs(8), nlrx).await;
                        } else if let Ok(mut pm) = self.pending.lock() {
                            pm.load_waiters.remove(&label);
                        }
                        applied.map(|_| 0usize)
                    }
                    #[cfg(not(any(target_os = "linux", target_os = "windows")))]
                    {
                        let _ = tokio::time::timeout(Duration::from_secs(8), lrx).await;
                        ensure_res
                    }
                } else {
                    if ensure_res.is_ok() && !use_native_base_html {
                        let _ = tokio::time::timeout(Duration::from_secs(8), lrx).await;
                    }
                    ensure_res
                };
                match native_load_res {
                    Ok(_) => {
                        if has_module {
                            tokio::time::sleep(Duration::from_millis(250)).await;
                        }
                        if needs_turnstile_stabilize {
                            let stab_start = Instant::now();
                            let stab_cap = Duration::from_secs(4);
                            while stab_start.elapsed() < stab_cap {
                                let probe_raw = self
                                    .eval_and_capture(
                                        &label,
                                        "((() => ({ rs: document.readyState || '', jc: (window.__noxJsCalls || []).length }))())",
                                        Duration::from_millis(1200),
                                    )
                                    .await;
                                if let Ok(p) = serde_json::from_str::<Value>(&probe_raw) {
                                    let rs = p.get("rs").and_then(|v| v.as_str()).unwrap_or("");
                                    let jc_len = p.get("jc").and_then(|v| v.as_u64()).unwrap_or(0);
                                    if jc_len > 0 || (rs == "complete" && stab_start.elapsed() >= Duration::from_millis(600)) {
                                        break;
                                    }
                                }
                                tokio::time::sleep(Duration::from_millis(300)).await;
                            }
                        }
                        if let Some(spec) = js_ifaces {
                            let spec_json = serde_json::to_string(&spec).unwrap_or_else(|_| "{}".into());
                            let _ = self
                                .eval_and_capture(
                                    &label,
                                    &format!("(() => {{ if(window.__noxRegisterJsInterfaces)window.__noxRegisterJsInterfaces({spec_json}); return true; }})()"),
                                    Duration::from_secs(3),
                                )
                                .await;
                        }
                        let final_url = virtual_final_url
                            .or_else(|| base_url_opt.as_ref().map(|u| u.to_string()))
                            .unwrap_or_default();
                        let lbl_ck = label.clone();
                        let fu_ck = final_url.clone();
                        let (cookies_str, cookie_list) = run_on_main(&self.app, move |app| {
                            let Some(win) = app.get_webview_window(&lbl_ck) else {
                                return Ok((String::new(), Vec::<Value>::new()));
                            };
                            let list = Url::parse(&fu_ck)
                                .ok()
                                .and_then(|u| win.cookies_for_url(u).ok())
                                .unwrap_or_default();
                            let legacy = list
                                .iter()
                                .map(|c| format!("{}={}", c.name(), c.value()))
                                .collect::<Vec<_>>()
                                .join("; ");
                            let attrs: Vec<Value> = list.iter().map(cookie_to_json).collect();
                            Ok((legacy, attrs))
                        })
                        .await
                        .unwrap_or_else(|_| (String::new(), Vec::new()));
                        let jc_raw = self
                            .eval_and_capture(
                                &label,
                                "((() => { if (window.__noxScanMedia) window.__noxScanMedia(); return { ua: navigator.userAgent || '', reqs: (window.__noxWvReqs || []).splice(0, 200), console: (window.__noxWvConsole || []).splice(0, 200), jsCalls: (window.__noxJsCalls || []).splice(0, 500) }; })())",
                                Duration::from_secs(3),
                            )
                            .await;
                        let captured: Value =
                            serde_json::from_str(&jc_raw).unwrap_or_else(|_| json!({}));
                        let real_ua = captured
                            .get("ua")
                            .and_then(|v| v.as_str())
                            .filter(|s| !s.trim().is_empty())
                            .map(|s| s.to_string())
                            .or_else(|| hdrs.user_agent.clone())
                            .unwrap_or_default();
                        let requests = captured.get("reqs").cloned().unwrap_or_else(|| json!([]));
                        let console = captured.get("console").cloned().unwrap_or_else(|| json!([]));
                        let js_calls = captured.get("jsCalls").cloned().unwrap_or_else(|| json!([]));
                        json!({
                            "ok": true,
                            "profileKey": profile_key,
                            "finalUrl": final_url,
                            "userAgent": real_ua,
                            "cookies": cookies_str,
                            "cookieList": cookie_list,
                            "jsCalls": js_calls,
                            "requests": requests,
                            "console": console
                        })
                    }
                    Err(e) => {
                        if let Ok(mut pm) = self.pending.lock() {
                            pm.load_waiters.remove(&label);
                        }
                        json!({ "error": e })
                    }
                }
            }
            "engine_info" => {
                let platform = if cfg!(target_os = "linux") {
                    "linux"
                } else if cfg!(target_os = "windows") {
                    "windows"
                } else {
                    "other"
                };
                let native_ua = if cfg!(target_os = "linux") {
                    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/60.5 Safari/605.1.15"
                } else {
                    ""
                };
                json!({
                    "ok": true,
                    "platform": platform,
                    "interactiveAllowed": interactive_allowed_by_env(),
                    "nativeUserAgent": native_ua
                })
            }
            "set_visible" => {
                let visible = req.get("visible").and_then(|v| v.as_bool()).unwrap_or(false);
                if visible && !interactive_allowed_by_env() {
                    return json!({ "ok": false, "interactiveDisabled": true, "visible": false });
                }
                let requested_title = req
                    .get("title")
                    .and_then(|v| v.as_str())
                    .map(str::trim)
                    .filter(|s| !s.is_empty())
                    .map(str::to_string);
                let req_url = req
                    .get("url")
                    .and_then(|v| v.as_str())
                    .and_then(|s| Url::parse(s.trim()).ok());
                let host_hint = req_url
                    .as_ref()
                    .and_then(|u| u.host_str().map(str::to_string))
                    .or_else(|| {
                        self.pending
                            .lock()
                            .ok()
                            .and_then(|pm| pm.current_urls.get(&label).cloned())
                            .and_then(|s| Url::parse(&s).ok())
                            .and_then(|u| u.host_str().map(str::to_string))
                    })
                    .unwrap_or_else(|| "fonte".to_string());
                let win_title = match requested_title {
                    Some(t) if t.contains("Project Nox") => t,
                    Some(t) => format!("{t} — Project Nox"),
                    None => format!("Verificação de Segurança — {host_hint} — Project Nox"),
                };
                let is_compact = self
                    .pending
                    .lock()
                    .ok()
                    .is_some_and(|pm| pm.compact_dialog.contains(&label));
                let attach_hook = visible && self
                    .pending
                    .lock()
                    .ok()
                    .is_some_and(|mut pm| pm.close_hook_attached.insert(label.clone()));

                let lbl_ui = label.clone();
                let title_ui = win_title.clone();
                let pending_close = self.pending.clone();
                let active_close = self.active_interactive.clone();
                let app_close = self.app.clone();
                let id_close = id.to_string();
                let ui_res = run_on_main(&self.app, move |app| {
                    let Some(win) = app.get_webview_window(&lbl_ui) else {
                        return Err("WebView não encontrada".into());
                    };
                    if visible {
                        let _ = win.set_title(&title_ui);
                        let (w, h) = if is_compact { (560.0, 440.0) } else { (980.0, 700.0) };
                        let _ = win.set_size(tauri::Size::Logical(tauri::LogicalSize::new(w, h)));
                        let _ = win.set_skip_taskbar(false);
                        let _ = win.center();
                        let _ = win.unminimize();
                        let _ = win.show();
                        let _ = win.set_focus();
                        if attach_hook {
                            let win_for_hide = win.clone();
                            let lbl_c = lbl_ui.clone();
                            let id_c = id_close.clone();
                            win.on_window_event(move |ev| {
                                if let tauri::WindowEvent::CloseRequested { api, .. } = ev {
                                    api.prevent_close();
                                    let _ = win_for_hide.hide();
                                    let _ = win_for_hide.set_skip_taskbar(true);
                                    if let Ok(mut pm) = pending_close.lock() {
                                        mark_user_closed(&mut pm, &active_close, &lbl_c);
                                    }
                                    let _ = app_close.emit(
                                        "nox-webview-interactive-state",
                                        json!({ "active": false, "id": id_c, "userClosed": true }),
                                    );
                                }
                            });
                        }
                    } else {
                        let _ = win.hide();
                        let _ = win.set_skip_taskbar(true);
                    }
                    Ok(())
                })
                .await;
                if let Err(e) = ui_res {
                    if attach_hook {
                        if let Ok(mut pm) = self.pending.lock() {
                            pm.close_hook_attached.remove(&label);
                        }
                    }
                    return json!({ "ok": false, "error": e, "visible": false });
                }
                if let Ok(mut pm) = self.pending.lock() {
                    mark_interactive_state(&mut pm, &self.active_interactive, &label, visible);
                }
                let _ = self.app.emit(
                    "nox-webview-interactive-state",
                    json!({ "active": visible, "id": id, "title": win_title }),
                );
                json!({ "ok": true, "visible": visible, "title": win_title })
            }
            "poll_js_calls" => {
                let closed_by_user = self
                    .pending
                    .lock()
                    .ok()
                    .is_some_and(|mut pm| pm.user_closed.remove(&label));
                if closed_by_user {
                    return json!({
                        "userClosed": true,
                        "jsCalls": [],
                        "requests": [],
                        "console": []
                    });
                }
                let include_cookies = req.get("includeCookies").and_then(|v| v.as_bool()).unwrap_or(false);
                let include_probe = req.get("includeChallengeProbe").and_then(|v| v.as_bool()).unwrap_or(false);
                let jc_raw = self
                    .eval_and_capture(
                        &label,
                        "((() => { if (window.__noxScanMedia) window.__noxScanMedia(); return { ua: navigator.userAgent || '', href: String(location.href || ''), reqs: (window.__noxWvReqs || []).splice(0, 200), console: (window.__noxWvConsole || []).splice(0, 200), jsCalls: (window.__noxJsCalls || []).splice(0, 500) }; })())",
                        Duration::from_secs(2),
                    )
                    .await;
                let captured: Value =
                    serde_json::from_str(&jc_raw).unwrap_or_else(|_| json!({}));
                let requests = captured.get("reqs").cloned().unwrap_or_else(|| json!([]));
                let console = captured.get("console").cloned().unwrap_or_else(|| json!([]));
                let js_calls = captured.get("jsCalls").cloned().unwrap_or_else(|| json!([]));
                let real_ua = captured.get("ua").and_then(|v| v.as_str()).unwrap_or("").to_string();
                let mut resp = json!({
                    "jsCalls": js_calls,
                    "requests": requests,
                    "console": console,
                    "userAgent": real_ua
                });
                if include_cookies {
                    let fallback_url = req
                        .get("url")
                        .and_then(|v| v.as_str())
                        .map(str::to_string)
                        .or_else(|| {
                            captured
                                .get("href")
                                .and_then(|v| v.as_str())
                                .filter(|s| s.starts_with("http"))
                                .map(str::to_string)
                        })
                        .or_else(|| self.pending.lock().ok().and_then(|pm| pm.current_urls.get(&label).cloned()))
                        .unwrap_or_default();
                    if !fallback_url.is_empty() {
                        let lbl_ck = label.clone();
                        let fu_ck = fallback_url.clone();
                        let (cookies_str, cookie_list) = run_on_main(&self.app, move |app| {
                            let Some(win) = app.get_webview_window(&lbl_ck) else {
                                return Ok((String::new(), Vec::<Value>::new()));
                            };
                            let list = Url::parse(&fu_ck)
                                .ok()
                                .and_then(|u| win.cookies_for_url(u).ok())
                                .unwrap_or_default();
                            let legacy = list
                                .iter()
                                .map(|c| format!("{}={}", c.name(), c.value()))
                                .collect::<Vec<_>>()
                                .join("; ");
                            let attrs: Vec<Value> = list.iter().map(cookie_to_json).collect();
                            Ok((legacy, attrs))
                        })
                        .await
                        .unwrap_or_else(|_| (String::new(), Vec::new()));
                        resp["finalUrl"] = json!(fallback_url);
                        resp["cookies"] = json!(cookies_str);
                        resp["cookieList"] = json!(cookie_list);
                    }
                }
                if include_probe {
                    let probe_js = stabilize_probe_script();
                    let probe_raw = self
                        .eval_and_capture(&label, &probe_js, Duration::from_secs(2))
                        .await;
                    if let Ok(probe) = serde_json::from_str::<Value>(&probe_raw) {
                        if probe.is_object() {
                            resp["challengeDetected"] = probe.get("challenge").cloned().unwrap_or(json!(false));
                            resp["interactiveChallenge"] = probe.get("interactiveChallenge").cloned().unwrap_or(json!(false));
                            resp["readyState"] = probe.get("readyState").cloned().unwrap_or(json!(""));
                            if let Some(h) = probe.get("href").and_then(|v| v.as_str()).filter(|s| s.starts_with("http")) {
                                resp["finalUrl"] = json!(h);
                            }
                        }
                    }
                }
                resp
            }
            "eval_js" => {
                let script = req.get("script").and_then(|v| v.as_str()).unwrap_or("");
                if let Some(spec) = req.get("jsInterfaces").filter(|v| v.is_object()) {
                    let spec_json = serde_json::to_string(spec).unwrap_or_else(|_| "{}".into());
                    let _ = self
                        .eval_and_capture(
                            &label,
                            &format!("(() => {{ if(window.__noxRegisterJsInterfaces)window.__noxRegisterJsInterfaces({spec_json}); return true; }})()"),
                            Duration::from_secs(3),
                        )
                        .await;
                }
                let val = self
                    .eval_and_capture(&label, script, Duration::from_secs(12))
                    .await;
                let jc_raw = self
                    .eval_and_capture(
                        &label,
                        "((() => { if (window.__noxScanMedia) window.__noxScanMedia(); return { reqs: (window.__noxWvReqs || []).splice(0, 200), console: (window.__noxWvConsole || []).splice(0, 200), jsCalls: (window.__noxJsCalls || []).splice(0, 500) }; })())",
                        Duration::from_secs(3),
                    )
                    .await;
                let captured: Value =
                    serde_json::from_str(&jc_raw).unwrap_or_else(|_| json!({}));
                let requests = captured.get("reqs").cloned().unwrap_or_else(|| json!([]));
                let console = captured.get("console").cloned().unwrap_or_else(|| json!([]));
                let js_calls = captured.get("jsCalls").cloned().unwrap_or_else(|| json!([]));
                json!({ "value": val, "jsCalls": js_calls, "requests": requests, "console": console })
            }
            "stop" => {
                let lbl = label.clone();
                if let Ok(mut pm) = self.pending.lock() {
                    pm.load_waiters.remove(&label);
                }
                let _ = run_on_main(&self.app, move |app| {
                    if let Some(win) = app.get_webview_window(&lbl) {
                        let _ = win.eval("window.stop()");
                    }
                    Ok(())
                })
                .await;
                json!({ "ok": true })
            }
            "destroy" => {
                let lbl = label.clone();
                let _ = run_on_main(&self.app, move |app| {
                    if let Some(win) = app.get_webview_window(&lbl) {
                        let _ = win.destroy();
                    }
                    Ok(())
                })
                .await;
                if let Ok(mut pm) = self.pending.lock() {
                    mark_interactive_state(&mut pm, &self.active_interactive, &label, false);
                    pm.user_closed.remove(&label);
                    pm.close_hook_attached.remove(&label);
                    pm.compact_dialog.remove(&label);
                    pm.load_waiters.remove(&label);
                    pm.current_urls.remove(&label);
                    pm.window_meta.remove(&label);
                    pm.docs.retain(|_, (owner, _, _)| owner != &label);
                }
                self.eval_locks.lock().await.remove(&label);
                // Keep persistent webview profile directory on disk so cookies/session/localStorage
                // survive across RPC and interactive WebView sessions.
                json!({ "ok": true })
            }
            _ => json!({ "error": "unknown_op" }),
        }
    }
}

async fn write_http(stream: &mut TcpStream, status: u16, body: &str) {
    let reason = match status {
        200 => "OK",
        400 => "Bad Request",
        403 => "Forbidden",
        404 => "Not Found",
        413 => "Payload Too Large",
        _ => "Error",
    };
    let hdr = format!(
        "HTTP/1.1 {status} {reason}\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    let _ = stream.write_all(hdr.as_bytes()).await;
    let _ = stream.write_all(body.as_bytes()).await;
    let _ = stream.flush().await;
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn profile_key_prefers_explicit_then_origin_source_host() {
        let u = Url::parse("https://Example.COM/manga/1").unwrap();
        assert_eq!(
            profile_key_for_request(&json!({ "id": "wv-uuid-123", "profileKey": "MangaDex_PT" }), Some(&u)),
            "mangadex_pt"
        );
        assert_eq!(
            profile_key_for_request(&json!({ "id": "wv-uuid-123", "origin": "https://cdn.site.org/a" }), Some(&u)),
            "cdn_site_org"
        );
        assert_eq!(
            profile_key_for_request(&json!({ "id": "wv-uuid-123", "sourceId": "12345" }), Some(&u)),
            "12345"
        );
        assert_eq!(
            profile_key_for_request(&json!({ "id": "wv-uuid-123" }), Some(&u)),
            "example_com"
        );
        assert_eq!(
            profile_key_for_request(&json!({ "id": "wv-uuid-123", "profileKey": "../../etc/passwd" }), None),
            "etc_passwd"
        );
        assert_eq!(
            profile_key_for_request(&json!({ "id": "wv-uuid-123" }), None),
            "default"
        );
    }

    #[test]
    fn extract_headers_applies_ua_referer_safe_headers_and_rejects_unsafe() {
        let req = json!({
            "headers": {
                "User-Agent": "CustomUA/1.0",
                "Cookie": "a=1; b=2",
                "Referer": "https://ref.example.com/list",
                "Origin": "https://ref.example.com",
                "Accept-Language": "pt-BR,pt;q=0.9",
                "Host": "evil.example",
                "Content-Length": "99",
                "Proxy-Authorization": "Basic abc"
            }
        });
        let parsed = extract_headers(&req, None);
        assert_eq!(parsed.user_agent.as_deref(), Some("CustomUA/1.0"));
        assert_eq!(parsed.cookie_header.as_deref(), Some("a=1; b=2"));
        assert_eq!(
            parsed.referer_fallback.as_deref(),
            Some("https://ref.example.com/list")
        );
        assert!(parsed.applied_headers.contains(&"User-Agent".to_string()));
        assert!(parsed.applied_headers.contains(&"Referer".to_string()));
        assert!(parsed.applied_headers.contains(&"Origin".to_string()));
        assert!(parsed.applied_headers.contains(&"Accept-Language".to_string()));
        assert!(parsed.extra_headers.iter().any(|(k, v)| k == "Origin" && v == "https://ref.example.com"));
        assert!(parsed.extra_headers.iter().any(|(k, v)| k == "Accept-Language" && v == "pt-BR,pt;q=0.9"));
        assert!(parsed.unapplied_headers.contains(&"Host".to_string()));
        assert!(parsed.unapplied_headers.contains(&"Content-Length".to_string()));
        assert!(parsed.unapplied_headers.contains(&"Proxy-Authorization".to_string()));
    }

    #[test]
    fn parse_cookies_injects_valid_and_rejects_foreign_domain() {
        let target = Url::parse("https://sub.example.com/page").unwrap();
        let req = json!({
            "cookies": [
                {
                    "name": "session",
                    "value": "abc",
                    "domain": ".example.com",
                    "path": "/",
                    "secure": true,
                    "httpOnly": true,
                    "expiresAt": 1900000000000i64
                },
                {
                    "name": "evil",
                    "value": "x",
                    "domain": "evil.org"
                }
            ]
        });
        let list = parse_cookies_to_inject(&req, Some("a=1; session=old"), &target);
        assert!(list.iter().any(|c| c.name() == "a" && c.value() == "1"));
        let sess = list.iter().find(|c| c.name() == "session").unwrap();
        assert_eq!(sess.value(), "abc");
        assert_eq!(sess.http_only(), Some(true));
        assert_eq!(sess.secure(), Some(true));
        assert_eq!(sess.expires_datetime().unwrap().unix_timestamp(), 1_900_000_000);
        assert!(!list.iter().any(|c| c.name() == "evil"));
    }

    #[test]
    fn load_data_origin_stub_detection_and_base_url_profile_key() {
        assert!(is_origin_stub_html(r#"<link rel="icon" href="data:,">"#, None));
        assert!(is_origin_stub_html("", None));
        assert!(!is_origin_stub_html(r#"<div id="challenge"></div><script>onLoad()</script>"#, None));
        assert!(!is_origin_stub_html(r#"<iframe src="https://player.example/embed"></iframe>"#, None));
        assert!(!is_origin_stub_html(r#"<video src="https://cdn.example/v.mp4"></video>"#, None));
        assert!(!is_origin_stub_html(r#"<meta http-equiv="refresh" content="0;url=/x">"#, None));
        assert!(!is_origin_stub_html(&"a".repeat(513), None));
        let synthetic = Url::parse("https://streambetter.me/__embed__").unwrap();
        assert!(!is_origin_stub_html("<html></html>", Some(&synthetic)));
        let base = Url::parse("https://funktoon.com/").unwrap();
        assert!(is_origin_stub_html("", Some(&base)));
        assert_eq!(profile_key_for_request(&json!({}), Some(&base)), "funktoon_com");
        assert_eq!(
            profile_key_for_request(&json!({ "baseUrl": "https://funktoon.com" }), None),
            "funktoon_com"
        );
    }

    #[test]
    fn chunked_title_payload_reassembles_large_eval_result() {
        let mut pm = PendingMap {
            waiters: HashMap::new(),
            chunk_buffers: HashMap::new(),
            load_waiters: HashMap::new(),
            current_urls: HashMap::new(),
            window_meta: HashMap::new(),
            docs: HashMap::new(),
            interactive_visible: HashSet::new(),
            user_closed: HashSet::new(),
            close_hook_attached: HashSet::new(),
            compact_dialog: HashSet::new(),
        };
        // Single-shot test
        let (tx1, mut rx1) = oneshot::channel();
        pm.waiters.insert("n1".into(), tx1);
        handle_title_payload(&mut pm, "__NOX_WV_RES__:n1:\"ok\"");
        assert_eq!(rx1.try_recv().unwrap(), "\"ok\"");

        // 5000-byte chunked payload split across 4 slices
        let large = format!("\"{}\"", "k".repeat(4998));
        assert_eq!(large.len(), 5000);
        let (tx2, mut rx2) = oneshot::channel();
        pm.waiters.insert("n2".into(), tx2);
        let chunks: Vec<&str> = large
            .as_bytes()
            .chunks(EVAL_CHUNK_SIZE)
            .map(|c| std::str::from_utf8(c).unwrap())
            .collect();
        let total = chunks.len();
        assert_eq!(total, 8);
        for (i, sl) in chunks.iter().enumerate() {
            handle_title_payload(&mut pm, &format!("__NOX_WV_CHK__:n2:{i}:{total}:{sl}"));
            if i + 1 < total {
                assert!(rx2.try_recv().is_err());
            }
        }
        assert_eq!(rx2.try_recv().unwrap(), large);
        assert!(!pm.chunk_buffers.contains_key("n2"));
    }

    #[test]
    fn interactive_state_tracks_active_count_and_user_close() {
        let mut pm = PendingMap {
            waiters: HashMap::new(),
            chunk_buffers: HashMap::new(),
            load_waiters: HashMap::new(),
            current_urls: HashMap::new(),
            window_meta: HashMap::new(),
            docs: HashMap::new(),
            interactive_visible: HashSet::new(),
            user_closed: HashSet::new(),
            close_hook_attached: HashSet::new(),
            compact_dialog: HashSet::new(),
        };
        let active = AtomicUsize::new(0);
        // Repeated show on same label increments only once.
        mark_interactive_state(&mut pm, &active, "wv-rpc-a", true);
        mark_interactive_state(&mut pm, &active, "wv-rpc-a", true);
        assert_eq!(active.load(Ordering::SeqCst), 1);

        mark_interactive_state(&mut pm, &active, "wv-rpc-b", true);
        assert_eq!(active.load(Ordering::SeqCst), 2);

        // User closing window marks user_closed and decrements counter cleanly.
        mark_user_closed(&mut pm, &active, "wv-rpc-a");
        assert!(pm.user_closed.contains("wv-rpc-a"));
        assert_eq!(active.load(Ordering::SeqCst), 1);

        // Re-showing clears user_closed; hiding twice never underflows.
        mark_interactive_state(&mut pm, &active, "wv-rpc-a", true);
        assert!(!pm.user_closed.contains("wv-rpc-a"));
        assert_eq!(active.load(Ordering::SeqCst), 2);
        mark_interactive_state(&mut pm, &active, "wv-rpc-a", false);
        mark_interactive_state(&mut pm, &active, "wv-rpc-a", false);
        mark_interactive_state(&mut pm, &active, "wv-rpc-b", false);
        assert_eq!(active.load(Ordering::SeqCst), 0);
    }

    #[test]
    fn spoofed_android_chrome_ua_suppressed_only_on_linux() {
        let spoof = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/145.0.0.0 Mobile Safari/537.36";
        let native_webkit = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/60.5 Safari/605.1.15";
        assert_eq!(should_suppress_spoofed_android_ua(spoof), cfg!(target_os = "linux"));
        assert!(!should_suppress_spoofed_android_ua(native_webkit));
    }

    #[test]
    fn cookie_to_json_sets_host_only_for_prefix_or_missing_domain_only() {
        let cf = Cookie::parse("cf_clearance=abc; Domain=.apenasmaisumyaoi.com; Path=/; Secure; HttpOnly")
            .unwrap()
            .into_owned();
        let cf_json = cookie_to_json(&cf);
        assert_eq!(cf_json["domain"], "apenasmaisumyaoi.com");
        assert_eq!(cf_json["hostOnly"], false);

        let host_pref = Cookie::parse("__Host-tl_reader=xyz; Path=/; Secure; HttpOnly")
            .unwrap()
            .into_owned();
        let host_pref_json = cookie_to_json(&host_pref);
        assert_eq!(host_pref_json["hostOnly"], true);

        let host_only = Cookie::parse("sid=123; Path=/")
            .unwrap()
            .into_owned();
        let host_only_json = cookie_to_json(&host_only);
        assert_eq!(host_only_json["hostOnly"], true);
    }
}
