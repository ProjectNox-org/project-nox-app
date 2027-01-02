use crate::dns_resolver::resolve_host_ips;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};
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

/// Starts a loopback-only HTTP CONNECT tunnel proxy that preserves strict end-to-end TLS
/// (zero MITM, zero cert bypass) while resolving hostnames via NoxDnsResolver (IPv4-first + DoH).
/// Only started when the host's system resolver fails for the target WebView domain.
async fn ensure_loopback_dns_proxy() -> Result<String, String> {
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

async fn handle_connect_client(mut client: TcpStream) -> Result<(), String> {
    let mut reader = BufReader::new(&mut client);
    let mut request_line = String::new();
    let n = reader.read_line(&mut request_line).await.map_err(|e| e.to_string())?;
    if n == 0 {
        return Ok(());
    }
    // Consume headers
    loop {
        let mut line = String::new();
        let read = reader.read_line(&mut line).await.map_err(|e| e.to_string())?;
        if read == 0 || line == "\r\n" || line == "\n" {
            break;
        }
    }
    let parts: Vec<&str> = request_line.split_whitespace().collect();
    if parts.len() < 2 {
        return Ok(());
    }
    if parts[0].eq_ignore_ascii_case("CONNECT") {
        let target = parts[1];
        let (host, port) = if let Some((h, p)) = target.rsplit_once(':') {
            (h.trim_matches(['[', ']']), p.parse::<u16>().unwrap_or(443))
        } else {
            (target, 443)
        };
        let (ips, _) = resolve_host_ips(host).await?;
        let Some(ip) = ips.first().copied() else {
            let _ = client.write_all(b"HTTP/1.1 502 Bad Gateway\r\n\r\n").await;
            return Ok(());
        };
        let mut upstream = TcpStream::connect((ip, port))
            .await
            .map_err(|e| e.to_string())?;
        client
            .write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n")
            .await
            .map_err(|e| e.to_string())?;
        let _ = tokio::io::copy_bidirectional(&mut client, &mut upstream).await;
    } else if let Ok(url) = Url::parse(parts[1]) {
        // Basic plain HTTP forward fallback if ever requested
        let host = url.host_str().unwrap_or("");
        let port = url.port_or_known_default().unwrap_or(80);
        if !host.is_empty() {
            let (ips, _) = resolve_host_ips(host).await?;
            if let Some(ip) = ips.first().copied() {
                if let Ok(mut upstream) = TcpStream::connect((ip, port)).await {
                    let path_q = match url.query() {
                        Some(q) => format!("{}?{q}", url.path()),
                        None => url.path().to_string(),
                    };
                    let req = format!("{} {path_q} HTTP/1.1\r\nHost: {host}\r\nConnection: close\r\n\r\n", parts[0]);
                    let _ = upstream.write_all(req.as_bytes()).await;
                    let mut buf = Vec::new();
                    let _ = upstream.read_to_end(&mut buf).await;
                    let _ = client.write_all(&buf).await;
                }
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

    // Check if host system DNS fails for this domain; if so, resolve via strict-TLS DoH + loopback CONNECT tunnel.
    let mut use_proxy_url: Option<String> = None;
    let mut dns_note: Option<String> = None;
    if let Some(host) = parsed.host_str() {
        match resolve_host_ips(host).await {
            Ok((_, used_doh)) => {
                if used_doh {
                    if let Ok(p) = ensure_loopback_dns_proxy().await {
                        use_proxy_url = Some(p);
                    }
                }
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

    // Dark-mode safe fallback script: if WebKitGTK renders its default white error body,
    // replace it with an AMOLED Project Nox error notice so the user never sees a blank page.
    let safe_url_js = serde_json::to_string(parsed.as_str()).unwrap_or_else(|_| "\"\"".into());
    builder = builder.initialization_script(&format!(
        r#"window.addEventListener('DOMContentLoaded',()=>{{
          try {{
            const txt = (document.body && document.body.innerText) || '';
            if (location.protocol === 'about:' || (txt.includes('Name or service not known') || txt.includes('Error resolving'))) {{
              document.documentElement.style.background = '#000';
              document.body.style.cssText = 'margin:0;min-height:100vh;background:#000;color:#f5f3ff;font-family:system-ui,sans-serif;display:flex;align-items:center;justify-content:center;padding:24px';
              document.body.innerHTML = '<div style="max-width:520px;background:#1e0f34;border:1px solid #9333ea;border-radius:20px;padding:28px;text-align:center"><h2 style="color:#fbbf24;margin:0 0 10px">Falha de conexão com a fonte</h2><p style="color:#cbd5e1;line-height:1.5">Não foi possível resolver o endereço da página. Verifique sua rede ou tente novamente.</p><div style="background:#000;border-radius:8px;padding:8px;color:#a78bfa;font-size:12px;word-break:break-all;margin:14px 0">' + {safe_url_js} + '</div><button onclick="location.href=' + {safe_url_js} + '" style="padding:10px 20px;border-radius:999px;background:#9333ea;color:#fff;font-weight:700;border:none;cursor:pointer">Tentar novamente</button></div>';
            }}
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
    let cookies = win
        .cookies_for_url(parsed)
        .map_err(|e| format!("Falha ao ler cookies da sessão WebView: {e}"))?;

    let default_exp = chrono::Utc::now().timestamp_millis() + 30i64 * 24 * 3600 * 1000;
    let mut out = Vec::with_capacity(cookies.len());
    for c in cookies {
        let domain = c.domain().unwrap_or("").to_string();
        let path = c.path().unwrap_or("/").to_string();
        let secure = c.secure().unwrap_or(false);
        let http_only = c.http_only().unwrap_or(false);
        let host_only = !domain.starts_with('.');
        out.push(SyncedCookie {
            name: c.name().to_string(),
            value: c.value().to_string(),
            domain: domain.trim_start_matches('.').to_string(),
            path,
            expires_at: default_exp,
            secure,
            http_only,
            host_only,
        });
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
