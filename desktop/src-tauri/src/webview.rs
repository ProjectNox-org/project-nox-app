use crate::dns_resolver::resolve_host_ips;
use serde::{Deserialize, Serialize};
use std::collections::{HashMap, HashSet};
use std::net::IpAddr;
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};
use std::time::Duration;
use tauri::{AppHandle, Emitter, Manager, WebviewUrl, WebviewWindowBuilder};
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};
use url::Url;

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SyncedCookie {
    pub name: String,
    pub value: String,
    pub domain: String,
    pub path: String,
    pub expires_at: i64,
    pub secure: bool,
    pub http_only: bool,
    pub host_only: bool,
}

static LOOPBACK_PROXY_URL: OnceLock<Mutex<Option<String>>> = OnceLock::new();

fn proxy_slot() -> &'static Mutex<Option<String>> {
    LOOPBACK_PROXY_URL.get_or_init(|| Mutex::new(None))
}

pub(crate) fn is_loopback_host(host: &str) -> bool {
    let clean = host.trim().trim_matches(['[', ']']);
    clean.eq_ignore_ascii_case("localhost")
        || clean.parse::<IpAddr>().is_ok_and(|ip| ip.is_loopback())
}

/// Starts a loopback-only HTTP CONNECT tunnel proxy that preserves strict end-to-end TLS
/// (zero MITM, zero cert bypass) while resolving hostnames via NoxDnsResolver (IPv4-first + DoH).
/// Used for DoH fallback AND dual-stack domains so WebView traffic matches OkHttp's IPv4-first
/// family (Cloudflare binds `cf_clearance` to the client IP family).
pub(crate) async fn ensure_loopback_dns_proxy() -> Result<String, String> {
    if let Ok(guard) = proxy_slot().lock() {
        if let Some(ref existing) = *guard {
            return Ok(existing.clone());
        }
    }
    let listener = TcpListener::bind("127.0.0.1:0")
        .await
        .map_err(|e| format!("Falha iniciando proxy DNS loopback: {e}"))?;
    let port = listener
        .local_addr()
        .map_err(|e| format!("Falha lendo porta loopback: {e}"))?
        .port();
    let proxy_url = format!("http://127.0.0.1:{port}");
    if let Ok(mut guard) = proxy_slot().lock() {
        *guard = Some(proxy_url.clone());
    }
    tokio::spawn(async move {
        loop {
            let Ok((client, _)) = listener.accept().await else {
                break;
            };
            tokio::spawn(async move {
                let _ = handle_connect_client(client).await;
            });
        }
    });
    Ok(proxy_url)
}

pub(crate) async fn resolve_ipv4_aligned_proxy_for_host(host: &str) -> Result<Option<String>, String> {
    let clean = host.trim().trim_matches(['[', ']']).to_ascii_lowercase();
    if clean.is_empty() || is_loopback_host(&clean) || clean.parse::<IpAddr>().is_ok() {
        return Ok(None);
    }
    let (ips, used_doh) = resolve_host_ips(&clean).await?;
    let has_v4 = ips.iter().any(|ip| ip.is_ipv4());
    let has_v6 = ips.iter().any(|ip| ip.is_ipv6());
    if used_doh || (has_v4 && has_v6) {
        let proxy = ensure_loopback_dns_proxy().await?;
        Ok(Some(proxy))
    } else {
        Ok(None)
    }
}

fn is_hop_by_hop_header(name: &str) -> bool {
    matches!(
        name.to_ascii_lowercase().as_str(),
        "proxy-connection"
            | "proxy-authorization"
            | "connection"
            | "keep-alive"
            | "transfer-encoding"
            | "te"
            | "trailer"
            | "upgrade"
    )
}

async fn resolve_proxy_target_ips(host: &str, port: u16) -> Result<Vec<IpAddr>, String> {
    let clean = host.trim().trim_matches(['[', ']']);
    if is_loopback_host(clean) {
        if let Ok(ip) = clean.parse::<IpAddr>() {
            return Ok(vec![ip]);
        }
        let mut ips: Vec<IpAddr> = tokio::net::lookup_host((clean, port))
            .await
            .map_err(|e| e.to_string())?
            .map(|s| s.ip())
            .collect();
        ips.sort_by_key(|ip| if ip.is_ipv4() { 0 } else { 1 });
        ips.dedup();
        return Ok(ips);
    }
    let (mut ips, _) = resolve_host_ips(clean).await?;
    ips.sort_by_key(|ip| if ip.is_ipv4() { 0 } else { 1 });
    ips.dedup();
    Ok(ips)
}

async fn connect_first_reachable(ips: &[IpAddr], port: u16) -> Option<TcpStream> {
    for &ip in ips.iter().take(4) {
        match tokio::time::timeout(Duration::from_secs(10), TcpStream::connect((ip, port))).await {
            Ok(Ok(stream)) => return Some(stream),
            _ => continue,
        }
    }
    None
}

async fn handle_connect_client(mut client: TcpStream) -> Result<(), String> {
    let mut reader = BufReader::new(&mut client);
    let mut request_line = String::new();
    let n = reader.read_line(&mut request_line).await.map_err(|e| e.to_string())?;
    if n == 0 {
        return Ok(());
    }
    // Consume headers (preserving non-hop-by-hop headers for plain HTTP fallback)
    let mut req_headers: Vec<(String, String)> = Vec::new();
    let mut header_bytes = 0usize;
    loop {
        let mut line = String::new();
        let read = reader.read_line(&mut line).await.map_err(|e| e.to_string())?;
        if read == 0 || line == "\r\n" || line == "\n" {
            break;
        }
        header_bytes += read;
        if header_bytes <= 65_536 && req_headers.len() < 128 {
            let trimmed = line.trim_end_matches(['\r', '\n']);
            if let Some((k, v)) = trimmed.split_once(':') {
                let name = k.trim();
                if !name.is_empty() && !is_hop_by_hop_header(name) {
                    req_headers.push((name.to_string(), v.trim().to_string()));
                }
            }
        }
    }
    let parts: Vec<&str> = request_line.split_whitespace().collect();
    if parts.len() < 2 {
        return Ok(());
    }
    if parts[0].eq_ignore_ascii_case("CONNECT") {
        let target = parts[1];
        let (host, port) = if let Some(rest) = target.strip_prefix('[') {
            if let Some((h, p_part)) = rest.split_once(']') {
                let p = p_part.strip_prefix(':').and_then(|s| s.parse::<u16>().ok()).unwrap_or(443);
                (h, p)
            } else {
                (target.trim_matches(['[', ']']), 443)
            }
        } else if let Some((h, p)) = target.rsplit_once(':') {
            (h, p.parse::<u16>().unwrap_or(443))
        } else {
            (target, 443)
        };
        let Ok(ips) = resolve_proxy_target_ips(host, port).await else {
            let _ = reader.write_all(b"HTTP/1.1 502 Bad Gateway\r\n\r\n").await;
            return Ok(());
        };
        let Some(mut upstream) = connect_first_reachable(&ips, port).await else {
            let _ = reader.write_all(b"HTTP/1.1 502 Bad Gateway\r\n\r\n").await;
            return Ok(());
        };
        reader
            .write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
            .await
            .map_err(|e| e.to_string())?;
        let _ = tokio::io::copy_bidirectional(&mut reader, &mut upstream).await;
    } else if let Ok(url) = Url::parse(parts[1]) {
        // Basic plain HTTP forward fallback preserving non-hop-by-hop headers
        let host = url.host_str().unwrap_or("");
        let port = url.port_or_known_default().unwrap_or(80);
        if !host.is_empty() {
            if let Ok(ips) = resolve_proxy_target_ips(host, port).await {
                if let Some(mut upstream) = connect_first_reachable(&ips, port).await {
                    let path_q = match url.query() {
                        Some(q) => format!("{}?{q}", url.path()),
                        None => url.path().to_string(),
                    };
                    let mut req = format!("{} {path_q} HTTP/1.1\r\n", parts[0]);
                    let mut has_host = false;
                    for (k, v) in &req_headers {
                        if k.eq_ignore_ascii_case("host") {
                            has_host = true;
                        }
                        req.push_str(&format!("{k}: {v}\r\n"));
                    }
                    if !has_host {
                        let host_hdr = if port == 80 {
                            host.to_string()
                        } else {
                            format!("{host}:{port}")
                        };
                        req.push_str(&format!("Host: {host_hdr}\r\n"));
                    }
                    req.push_str("Connection: close\r\n\r\n");
                    let _ = upstream.write_all(req.as_bytes()).await;
                    let mut buf = Vec::new();
                    let _ = upstream.read_to_end(&mut buf).await;
                    let _ = reader.write_all(&buf).await;
                } else {
                    let _ = reader.write_all(b"HTTP/1.1 502 Bad Gateway\r\n\r\n").await;
                }
            } else {
                let _ = reader.write_all(b"HTTP/1.1 502 Bad Gateway\r\n\r\n").await;
            }
        }
    }
    Ok(())
}

static FRIENDLY_ERROR_CACHE: OnceLock<Mutex<HashMap<String, String>>> = OnceLock::new();

fn validate_webview_url(raw: &str) -> Result<Url, String> {
    let trimmed = raw.trim();
    let parsed = Url::parse(trimmed).map_err(|e| format!("URL inválida: {e}"))?;
    match parsed.scheme() {
        "https" | "http" => Ok(parsed),
        other => Err(format!("Esquema não permitido na WebView: {other}")),
    }
}

pub(crate) fn sanitize_profile_key(raw: &str) -> String {
    let mapped: String = raw
        .trim()
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                c.to_ascii_lowercase()
            } else {
                '_'
            }
        })
        .take(64)
        .collect();
    let cleaned = mapped.trim_matches('_').to_string();
    if cleaned.is_empty() {
        "default".to_string()
    } else {
        cleaned
    }
}

pub fn source_window_label(source_id: &str) -> String {
    let safe: String = source_id
        .chars()
        .filter(|c| c.is_ascii_alphanumeric() || *c == '-' || *c == '_')
        .collect();
    format!("ext-webview-{}", if safe.is_empty() { "default" } else { &safe })
}

fn friendly_error_html(url: &str, reason: &str) -> String {
    let esc_url = url.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;");
    let esc_reason = reason.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;");
    format!(
        r#"<!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Falha ao abrir página — Project Nox</title>
<style>
body{{margin:0;min-height:100vh;background:#000;color:#f5f3ff;font-family:system-ui,-apple-system,sans-serif;display:flex;align-items:center;justify-content:center;padding:24px}}
.card{{max-width:520px;width:100%;background:rgba(30,15,52,0.92);border:1px solid rgba(147,51,234,0.45);border-radius:20px;padding:28px;text-align:center;box-shadow:0 16px 48px rgba(0,0,0,0.65)}}
h2{{margin:0 0 10px;font-size:1.35rem;color:#fbbf24}}
p{{margin:0 0 14px;color:#cbd5e1;line-height:1.5;font-size:.95rem}}
.url{{background:rgba(0,0,0,0.45);border-radius:10px;padding:8px 12px;font-size:.82rem;color:#a78bfa;word-break:break-all;margin-bottom:18px}}
.btn{{display:inline-block;padding:10px 20px;border-radius:999px;background:#9333ea;color:#fff;font-weight:700;text-decoration:none;border:none;cursor:pointer;font-size:.95rem}}
</style></head><body><div class="card">
<h2>Não foi possível carregar esta página</h2>
<p>{esc_reason}</p>
<div class="url">{esc_url}</div>
<button class="btn" onclick="location.reload()">Tentar novamente</button>
</div></body></html>"#
    )
}

pub async fn open_isolated_webview_async(
    app: &AppHandle,
    data_root: &PathBuf,
    source_id: &str,
    url_str: &str,
    title: &str,
    user_agent: Option<&str>,
    incognito: bool,
) -> Result<String, String> {
    let parsed = validate_webview_url(url_str)?;
    let label = source_window_label(source_id);

    if let Some(existing) = app.get_webview_window(&label) {
        let _ = existing.navigate(parsed);
        let _ = existing.show();
        let _ = existing.set_focus();
        return Ok(label);
    }

    // Route WebView through our IPv4-first loopback CONNECT tunnel for dual-stack or DoH-fallback
    // domains so Cloudflare cf_clearance matches OkHttp's IP family.
    let mut use_proxy_url: Option<String> = None;
    let mut dns_note: Option<String> = None;
    if let Some(host) = parsed.host_str() {
        match resolve_ipv4_aligned_proxy_for_host(host).await {
            Ok(proxy_opt) => {
                use_proxy_url = proxy_opt;
            }
            Err(e) => {
                dns_note = Some(format!(
                    "Não foi possível encontrar o endereço \"{host}\" na rede atual ({e}). Verifique sua conexão e tente novamente."
                ));
            }
        }
    }

    // Unify WebView profile key with WebViewRpcServer (host-derived) so interactive CF/login
    // sessions immediately share cookies with headless WebView RPC requests.
    let safe_dir = parsed
        .host_str()
        .filter(|h| !h.trim().is_empty())
        .map(sanitize_profile_key)
        .unwrap_or_else(|| sanitize_profile_key(source_id));
    let data_dir = data_root.join("webview-profiles").join(&safe_dir);
    let _ = std::fs::create_dir_all(&data_dir);

    let win_title = if title.trim().is_empty() {
        "Navegador da Fonte — Project Nox".to_string()
    } else {
        format!("{title} — Project Nox")
    };

    let target_url = if let Some(note) = dns_note {
        let html = friendly_error_html(parsed.as_str(), &note);
        let encoded = {
            use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
            format!("data:text/html;base64,{}", B64.encode(html.as_bytes()))
        };
        let _ = FRIENDLY_ERROR_CACHE
            .get_or_init(|| Mutex::new(HashMap::new()))
            .lock()
            .map(|mut m| m.insert(label.clone(), parsed.to_string()));
        WebviewUrl::External(Url::parse(&encoded).unwrap_or(parsed.clone()))
    } else {
        WebviewUrl::External(parsed.clone())
    };

    // NOTE: External WebView windows intentionally have NO capability entry in
    // capabilities/default.json (which restricts privileged Tauri IPC to "main").
    let mut builder = WebviewWindowBuilder::new(app, &label, target_url)
        .title(&win_title)
        .inner_size(1100.0, 720.0)
        .min_inner_size(640.0, 480.0)
        .center()
        .incognito(incognito);
    if !incognito {
        builder = builder.data_directory(data_dir);
    }

    if let Some(proxy_str) = use_proxy_url {
        if let Ok(purl) = Url::parse(&proxy_str) {
            builder = builder.proxy_url(purl);
        }
    }

    if let Some(ua) = user_agent.filter(|s| !s.trim().is_empty()) {
        builder = builder.user_agent(ua);
    }

    // Dark-mode safe fallback script: runs ONLY on top-level non-about error pages rendered by
    // WebKitGTK, and differentiates real DNS failures vs connection vs TLS errors.
    let safe_url_js = serde_json::to_string(parsed.as_str()).unwrap_or_else(|_| "\"\"".into());
    builder = builder.initialization_script(&format!(
        r#"window.addEventListener('DOMContentLoaded',()=>{{
          try {{
            if (window !== window.top) return;
            if (location.protocol !== 'http:' && location.protocol !== 'https:') return;
            const txt = (document.body && document.body.innerText) || '';
            const isDns = /Name or service not known|Error resolving|Temporary failure in name resolution|ERR_NAME_NOT_RESOLVED/i.test(txt);
            const isTls = /Unacceptable TLS certificate|SSL handshake failed|ERR_CERT_/i.test(txt);
            const isConn = /Could not connect|Connection refused|Connection timed out|502 Bad Gateway|ERR_CONNECTION_/i.test(txt);
            if (!isDns && !isTls && !isConn) return;
            const heading = isDns ? 'Endereço não encontrado (DNS)' : isTls ? 'Falha de certificado TLS' : 'Falha de conexão com a fonte';
            const detail = isDns
              ? 'Não foi possível resolver o domínio da página na rede atual. Verifique a URL ou sua conexão DNS.'
              : isTls
                ? 'O certificado de segurança do servidor não pôde ser validado. Nenhuma proteção foi desativada.'
                : 'O servidor recusou ou não respondeu à conexão. Tente novamente em instantes.';
            document.documentElement.style.background = '#090610';
            document.body.style.cssText = 'margin:0;min-height:100vh;background:#090610;color:#f5f2ff;font-family:system-ui,sans-serif;display:flex;align-items:center;justify-content:center;padding:24px';
            document.body.innerHTML = '<div style="max-width:520px;background:#1b122c;border:1px solid #9333ea;border-radius:20px;padding:28px;text-align:center"><h2 style="color:#fbbf24;margin:0 0 10px">' + heading + '</h2><p style="color:#d4c6f7;line-height:1.5">' + detail + '</p><div style="background:#090610;border-radius:8px;padding:8px;color:#c4b5fd;font-size:12px;word-break:break-all;margin:14px 0">' + {safe_url_js} + '</div><button onclick="location.href=' + {safe_url_js} + '" style="padding:10px 20px;border-radius:999px;background:#9333ea;color:#fff;font-weight:700;border:none;cursor:pointer">Tentar novamente</button></div>';
          }} catch (_) {{}}
        }});"#
    ));

    let label_for_events = label.clone();
    let src_for_events = source_id.to_string();
    let url_for_events = parsed.to_string();
    let app_for_load = app.clone();
    let app_for_close = app.clone();
    let src_for_load = src_for_events.clone();
    let url_for_load = url_for_events.clone();
    let win = builder
        .on_page_load(move |_wv, payload| {
            if matches!(payload.event(), tauri::webview::PageLoadEvent::Finished) {
                if let Ok((cookies, ua)) = collect_cookies_and_ua_for_url(&app_for_load, &src_for_load, &url_for_load) {
                    let _ = app_for_load.emit(
                        "nox-source-session-ready",
                        serde_json::json!({
                            "sourceId": src_for_load,
                            "url": url_for_load,
                            "cookies": cookies,
                            "userAgent": ua,
                            "trigger": "page_load",
                        }),
                    );
                }
            }
        })
        .build()
        .map_err(|e| format!("Falha ao abrir WebView isolada: {e}"))?;
    #[cfg(target_os = "linux")]
    {
        let _ = win.with_webview(|webview| {
            use webkit2gtk::{CookieAcceptPolicy, CookieManagerExt, WebContextExt, WebViewExt};
            let wv = webview.inner();
            if let Some(ctx) = WebViewExt::context(&wv) {
                if let Some(cm) = ctx.cookie_manager() {
                    cm.set_accept_policy(CookieAcceptPolicy::Always);
                }
            }
        });
    }
    win.on_window_event(move |ev| {
        if matches!(ev, tauri::WindowEvent::CloseRequested { .. } | tauri::WindowEvent::Destroyed) {
            if let Ok((cookies, ua)) = collect_cookies_and_ua_for_url(&app_for_close, &src_for_events, &url_for_events) {
                let _ = app_for_close.emit(
                    "nox-source-session-ready",
                    serde_json::json!({
                        "sourceId": src_for_events,
                        "url": url_for_events,
                        "cookies": cookies,
                        "userAgent": ua,
                        "trigger": "window_close",
                    }),
                );
            }
            let _ = &label_for_events;
        }
    });
    Ok(label)
}

pub fn collect_cookies_and_ua_for_url(
    app: &AppHandle,
    source_id: &str,
    url_str: &str,
) -> Result<(Vec<SyncedCookie>, Option<String>), String> {
    let cookies = collect_cookies_for_url(app, source_id, url_str)?;
    let label = source_window_label(source_id);
    let ua = app.get_webview_window(&label).and_then(|win| {
        #[cfg(target_os = "linux")]
        {
            use std::sync::{Arc, Mutex};
            let slot = Arc::new(Mutex::new(None::<String>));
            let s2 = slot.clone();
            let _ = win.with_webview(move |wv| {
                use webkit2gtk::{SettingsExt, WebViewExt};
                if let Some(settings) = WebViewExt::settings(&wv.inner()) {
                    if let Some(u) = settings.user_agent() {
                        let s = u.to_string();
                        if !s.trim().is_empty() {
                            if let Ok(mut g) = s2.lock() {
                                *g = Some(s);
                            }
                        }
                    }
                }
            });
            return slot.lock().ok().and_then(|g| g.clone());
        }
        #[cfg(target_os = "windows")]
        {
            use std::sync::{Arc, Mutex};
            let slot = Arc::new(Mutex::new(None::<String>));
            let s2 = slot.clone();
            let _ = win.with_webview(move |wv| {
                use webview2_com::Microsoft::Web::WebView2::Win32::ICoreWebView2Settings2;
                use windows_core::{Interface, PWSTR};
                unsafe {
                    if let Ok(core) = wv.controller().CoreWebView2() {
                        if let Ok(settings) = core.Settings() {
                            if let Ok(settings2) = settings.cast::<ICoreWebView2Settings2>() {
                                let mut ptr = PWSTR::null();
                                if settings2.UserAgent(&mut ptr).is_ok() && !ptr.is_null() {
                                    let ua_str = webview2_com::take_pwstr(ptr);
                                    let trimmed = ua_str.trim().to_string();
                                    if !trimmed.is_empty() {
                                        if let Ok(mut g) = s2.lock() {
                                            *g = Some(trimmed);
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            });
            return slot.lock().ok().and_then(|g| g.clone());
        }
        #[cfg(not(any(target_os = "linux", target_os = "windows")))]
        {
            let _ = win;
            None
        }
    });
    Ok((cookies, ua))
}

pub fn collect_cookies_for_url(
    app: &AppHandle,
    source_id: &str,
    url_str: &str,
) -> Result<Vec<SyncedCookie>, String> {
    let label = source_window_label(source_id);
    let win = app
        .get_webview_window(&label)
        .ok_or("WebView da fonte não está aberta.")?;
    let parsed = validate_webview_url(url_str)?;
    let mut query_urls: Vec<Url> = vec![parsed.clone()];
    if let Ok(cur) = win.url() {
        if matches!(cur.scheme(), "http" | "https") && cur.as_str() != parsed.as_str() {
            query_urls.push(cur);
        }
    }

    let default_exp = chrono::Utc::now().timestamp_millis() + 30i64 * 24 * 3600 * 1000;
    let mut seen: HashSet<(String, String, String)> = HashSet::new();
    let mut out = Vec::new();
    let mut last_err: Option<String> = None;
    for qu in query_urls {
        let fallback_host = qu.host_str().unwrap_or("").trim().to_ascii_lowercase();
        let cookies = match win.cookies_for_url(qu) {
            Ok(list) => list,
            Err(e) => {
                last_err = Some(format!("Falha ao ler cookies da sessão WebView: {e}"));
                continue;
            }
        };
        for c in cookies {
            let name = c.name().to_string();
            let raw_domain = c.domain().unwrap_or("").trim();
            // Rust `cookie::Cookie::domain()` strips any leading dot and returns `Some(d)` for
            // domain cookies and `None` for host-only cookies. Always keep `__Host-` host-only.
            let host_only = name.starts_with("__Host-") || raw_domain.is_empty();
            let domain = if raw_domain.is_empty() {
                fallback_host.clone()
            } else {
                raw_domain.trim_start_matches('.').to_ascii_lowercase()
            };
            let path = c.path().unwrap_or("/").to_string();
            let key = (name.clone(), domain.clone(), path.clone());
            if !seen.insert(key) {
                continue;
            }
            let secure = c.secure().unwrap_or(false);
            let http_only = c.http_only().unwrap_or(false);
            out.push(SyncedCookie {
                name,
                value: c.value().to_string(),
                domain,
                path,
                expires_at: default_exp,
                secure,
                http_only,
                host_only,
            });
        }
    }
    if out.is_empty() {
        if let Some(e) = last_err {
            return Err(e);
        }
    }
    Ok(out)
}

pub fn webview_action(app: &AppHandle, source_id: &str, action: &str, url: Option<&str>) -> Result<(), String> {
    let label = source_window_label(source_id);
    let win = app
        .get_webview_window(&label)
        .ok_or("WebView da fonte não está aberta.")?;
    match action {
        "reload" => {
            win.eval("window.location.reload()").map_err(|e| e.to_string())?;
        }
        "back" => {
            win.eval("window.history.back()").map_err(|e| e.to_string())?;
        }
        "forward" => {
            win.eval("window.history.forward()").map_err(|e| e.to_string())?;
        }
        "navigate" => {
            if let Some(u) = url {
                let parsed = validate_webview_url(u)?;
                win.navigate(parsed).map_err(|e| e.to_string())?;
            }
        }
        "close" => {
            win.close().map_err(|e| e.to_string())?;
        }
        _ => return Err(format!("Ação WebView desconhecida: {action}")),
    }
    Ok(())
}

#[allow(dead_code)]
pub fn clear_webview_profile(app: &AppHandle, data_root: &PathBuf, source_id: &str) -> Result<(), String> {
    clear_webview_profile_for_url(app, data_root, source_id, None)
}

pub fn clear_webview_profile_for_url(
    app: &AppHandle,
    data_root: &PathBuf,
    source_id: &str,
    url: Option<&str>,
) -> Result<(), String> {
    let label = source_window_label(source_id);
    if let Some(win) = app.get_webview_window(&label) {
        let _ = win.clear_all_browsing_data();
        let _ = win.close();
    }
    let profiles_root = data_root.join("webview-profiles");
    let mut keys = vec![sanitize_profile_key(source_id)];
    if let Some(raw_url) = url.map(str::trim).filter(|s| !s.is_empty()) {
        if let Ok(parsed) = Url::parse(raw_url) {
            if let Some(host) = parsed.host_str().filter(|h| !h.trim().is_empty()) {
                let host_key = sanitize_profile_key(host);
                if !keys.contains(&host_key) {
                    keys.push(host_key);
                }
            }
        }
    }
    for safe_dir in keys {
        let data_dir = profiles_root.join(&safe_dir);
        if data_dir.exists() {
            let _ = std::fs::remove_dir_all(&data_dir);
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn loopback_proxy_tunnels_connect_to_local_echo_listener() {
        assert_eq!(resolve_ipv4_aligned_proxy_for_host("127.0.0.1").await.unwrap(), None);
        assert_eq!(resolve_ipv4_aligned_proxy_for_host("localhost").await.unwrap(), None);
        assert_eq!(resolve_ipv4_aligned_proxy_for_host("::1").await.unwrap(), None);

        let echo = TcpListener::bind("127.0.0.1:0").await.expect("bind echo");
        let echo_port = echo.local_addr().unwrap().port();
        tokio::spawn(async move {
            if let Ok((mut sock, _)) = echo.accept().await {
                let mut buf = [0u8; 64];
                if let Ok(n) = sock.read(&mut buf).await {
                    let _ = sock.write_all(&buf[..n]).await;
                }
            }
        });

        let proxy_url = ensure_loopback_dns_proxy().await.expect("start loopback proxy");
        let parsed = Url::parse(&proxy_url).expect("parse proxy url");
        assert_eq!(parsed.host_str(), Some("127.0.0.1"));
        let proxy_port = parsed.port().expect("proxy port");

        let mut client = TcpStream::connect(("127.0.0.1", proxy_port))
            .await
            .expect("connect proxy");
        let connect_req = format!(
            "CONNECT 127.0.0.1:{echo_port} HTTP/1.1\r\nHost: 127.0.0.1:{echo_port}\r\n\r\n"
        );
        client.write_all(connect_req.as_bytes()).await.unwrap();

        let mut reader = BufReader::new(&mut client);
        let mut status_line = String::new();
        reader.read_line(&mut status_line).await.unwrap();
        assert!(status_line.contains("200"), "unexpected status: {status_line}");
        loop {
            let mut hdr = String::new();
            let n = reader.read_line(&mut hdr).await.unwrap();
            if n == 0 || hdr == "\r\n" || hdr == "\n" {
                break;
            }
        }

        reader.write_all(b"ping-r27").await.unwrap();
        let mut reply = [0u8; 8];
        reader.read_exact(&mut reply).await.unwrap();
        assert_eq!(&reply, b"ping-r27");
    }
}
