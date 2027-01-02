use reqwest::dns::{Addrs, Name, Resolve, Resolving};
use serde::Deserialize;
use std::collections::HashMap;
use std::net::{IpAddr, SocketAddr};
use std::sync::atomic::{AtomicI32, Ordering};
use std::sync::{Mutex, OnceLock, RwLock};
use std::time::{Duration, Instant};

const CACHE_TTL: Duration = Duration::from_secs(300);

struct CacheEntry {
    ips: Vec<IpAddr>,
    expires_at: Instant,
}

static DNS_CACHE: OnceLock<Mutex<HashMap<String, CacheEntry>>> = OnceLock::new();
static DOH_CLIENT: OnceLock<reqwest::Client> = OnceLock::new();
static DOH_PROVIDER: AtomicI32 = AtomicI32::new(-1);
static DEFAULT_UA: OnceLock<RwLock<String>> = OnceLock::new();

pub fn set_doh_provider(provider: i32) {
    DOH_PROVIDER.store(provider, Ordering::SeqCst);
    if let Ok(mut guard) = cache().lock() {
        guard.clear();
    }
}

pub fn get_doh_provider() -> i32 {
    DOH_PROVIDER.load(Ordering::SeqCst)
}

pub fn set_default_user_agent(ua: String) {
    let lock = DEFAULT_UA.get_or_init(|| RwLock::new(String::from("ProjectNoxDesktop/0.4.1")));
    if let Ok(mut w) = lock.write() {
        let trimmed = ua.trim();
        *w = if trimmed.is_empty() {
            String::from("ProjectNoxDesktop/0.4.1")
        } else {
            trimmed.to_string()
        };
    }
}

pub fn get_default_user_agent() -> String {
    let lock = DEFAULT_UA.get_or_init(|| RwLock::new(String::from("ProjectNoxDesktop/0.4.1")));
    lock.read().map(|r| r.clone()).unwrap_or_else(|_| String::from("ProjectNoxDesktop/0.4.1"))
}

pub fn doh_endpoints_for(provider: i32, host: &str) -> Vec<String> {
    match provider {
        1 => vec![format!("https://1.1.1.1/dns-query?name={host}&type=A")], // Cloudflare
        2 => vec![format!("https://8.8.8.8/resolve?name={host}&type=A")], // Google
        3 => vec![format!("https://94.140.14.14/dns-query?name={host}&type=A")], // AdGuard
        4 => vec![format!("https://9.9.9.9/dns-query?name={host}&type=A")], // Quad9
        _ => vec![
            format!("https://1.1.1.1/dns-query?name={host}&type=A"),
            format!("https://9.9.9.9/dns-query?name={host}&type=A"),
        ],
    }
}

fn cache() -> &'static Mutex<HashMap<String, CacheEntry>> {
    DNS_CACHE.get_or_init(|| Mutex::new(HashMap::new()))
}

fn doh_client() -> &'static reqwest::Client {
    DOH_CLIENT.get_or_init(|| {
        reqwest::Client::builder()
            .timeout(Duration::from_secs(5))
            .connect_timeout(Duration::from_secs(3))
            .user_agent("ProjectNoxDesktop/0.4.1")
            .build()
            .expect("failed to build DoH client")
    })
}

fn sort_ipv4_first(mut ips: Vec<IpAddr>) -> Vec<IpAddr> {
    ips.sort_by_key(|ip| match ip {
        IpAddr::V4(_) => 0,
        IpAddr::V6(_) => 1,
    });
    ips.dedup();
    ips
}

#[derive(Deserialize)]
struct DohResponse {
    #[serde(rename = "Answer", default)]
    answer: Vec<DohAnswer>,
}

#[derive(Deserialize)]
struct DohAnswer {
    #[serde(rename = "type")]
    rtype: u16,
    data: String,
}

async fn resolve_via_doh(host: &str) -> Result<Vec<IpAddr>, String> {
    // Strict TLS over direct well-known DoH endpoints (never modifies host /etc/resolv.conf).
    let endpoints = doh_endpoints_for(get_doh_provider(), host);
    let ua = get_default_user_agent();
    let mut last_err = String::from("DoH não retornou registros A válidos");
    for url in endpoints {
        match doh_client()
            .get(&url)
            .header("Accept", "application/dns-json")
            .header("User-Agent", &ua)
            .send()
            .await
        {
            Ok(resp) if resp.status().is_success() => {
                if let Ok(parsed) = resp.json::<DohResponse>().await {
                    let ips: Vec<IpAddr> = parsed
                        .answer
                        .into_iter()
                        .filter(|a| a.rtype == 1)
                        .filter_map(|a| a.data.parse::<IpAddr>().ok())
                        .collect();
                    if !ips.is_empty() {
                        return Ok(sort_ipv4_first(ips));
                    }
                }
            }
            Ok(resp) => last_err = format!("DoH HTTP {}", resp.status().as_u16()),
            Err(e) => last_err = format!("DoH erro: {e}"),
        }
    }
    Err(last_err)
}

/// Resolve host respecting `network.dohProvider` (DoH-first when provider > 0, system-first
/// with strict-TLS DoH fallback when -1).
pub async fn resolve_host_ips(host: &str) -> Result<(Vec<IpAddr>, bool), String> {
    let key = host.trim().to_ascii_lowercase();
    if let Ok(ip) = key.parse::<IpAddr>() {
        return Ok((vec![ip], false));
    }
    if let Ok(guard) = cache().lock() {
        if let Some(entry) = guard.get(&key) {
            if Instant::now() < entry.expires_at && !entry.ips.is_empty() {
                return Ok((entry.ips.clone(), false));
            }
        }
    }

    let prov = get_doh_provider();
    if prov > 0 {
        if let Ok(doh_ips) = resolve_via_doh(&key).await {
            if let Ok(mut guard) = cache().lock() {
                guard.insert(key.clone(), CacheEntry { ips: doh_ips.clone(), expires_at: Instant::now() + CACHE_TTL });
            }
            return Ok((doh_ips, true));
        }
    }

    // System DNS (IPv4 sorted first)
    if let Ok(iter) = tokio::net::lookup_host((key.as_str(), 443)).await {
        let ips = sort_ipv4_first(iter.map(|s| s.ip()).collect());
        if !ips.is_empty() {
            if let Ok(mut guard) = cache().lock() {
                guard.insert(
                    key.clone(),
                    CacheEntry {
                        ips: ips.clone(),
                        expires_at: Instant::now() + CACHE_TTL,
                    },
                );
            }
            return Ok((ips, false));
        }
    }

    // Fallback: DoH over strict TLS
    let doh_ips = resolve_via_doh(&key).await?;
    if let Ok(mut guard) = cache().lock() {
        guard.insert(
            key,
            CacheEntry {
                ips: doh_ips.clone(),
                expires_at: Instant::now() + CACHE_TTL,
            },
        );
    }
    Ok((doh_ips, true))
}

#[derive(Debug, Default, Clone)]
pub struct NoxDnsResolver;

impl Resolve for NoxDnsResolver {
    fn resolve(&self, name: Name) -> Resolving {
        let host = name.as_str().to_string();
        Box::pin(async move {
            let (ips, _) = resolve_host_ips(&host)
                .await
                .map_err(|e| -> Box<dyn std::error::Error + Send + Sync> {
                    Box::new(std::io::Error::new(std::io::ErrorKind::Other, format!("DNS falhou para {host}: {e}")))
                })?;
            let addrs: Vec<SocketAddr> = ips.into_iter().map(|ip| SocketAddr::new(ip, 0)).collect();
            let iter: Addrs = Box::new(addrs.into_iter());
            Ok(iter)
        })
    }
}

/// Redacts URL embedded credentials, Bearer tokens, auth headers, and sensitive query/KV fields.
/// Shared across `dns_resolver.rs` and `repo.rs` (`PC-R22.1-01` parity with Android `RepoUrlValidator` / TS `errors.ts`).
pub fn redact_sensitive_text(raw: &str) -> String {
    if raw.is_empty() {
        return String::new();
    }
    // 1. Redact URL embedded credentials: scheme://user:pass@
    let mut after_creds = String::with_capacity(raw.len());
    let mut s = raw;
    while !s.is_empty() {
        let lower = s.to_ascii_lowercase();
        let next_scheme = ["https://", "http://"]
            .into_iter()
            .filter_map(|p| lower.find(p).map(|idx| (idx, p.len())))
            .min_by_key(|(idx, _)| *idx);
        let Some((idx, plen)) = next_scheme else {
            after_creds.push_str(s);
            break;
        };
        let auth_start = idx + plen;
        let rest = &s[auth_start..];
        let auth_end = rest
            .find(|c: char| matches!(c, '/' | '?' | '#' | ' ' | '\t' | '\r' | '\n' | '"' | '\''))
            .unwrap_or(rest.len());
        let authority = &rest[..auth_end];
        if let Some(at_pos) = authority.rfind('@') {
            after_creds.push_str(&s[..auth_start]);
            after_creds.push_str("[redacted]@");
            s = &s[auth_start + at_pos + 1..];
        } else {
            after_creds.push_str(&s[..auth_start + auth_end]);
            s = &s[auth_start + auth_end..];
        }
    }

    // 2. Redact Bearer tokens: `Bearer <value>`
    let mut after_bearer = String::with_capacity(after_creds.len());
    let mut b_rest = after_creds.as_str();
    while !b_rest.is_empty() {
        let lower = b_rest.to_ascii_lowercase();
        if let Some(pos) = lower.find("bearer ") {
            let prev_ok = pos == 0
                || !b_rest[..pos]
                    .chars()
                    .last()
                    .is_some_and(|c| c.is_ascii_alphanumeric() || c == '_');
            after_bearer.push_str(&b_rest[..pos]);
            if prev_ok {
                after_bearer.push_str("Bearer [redacted]");
                let val_start = pos + "bearer ".len();
                let tail = &b_rest[val_start..];
                let end = tail
                    .find(|c: char| c.is_whitespace() || matches!(c, ',' | ';' | '"' | '\'' | '&' | '<' | '>' | ')' | '}'))
                    .unwrap_or(tail.len());
                b_rest = &tail[end..];
            } else {
                after_bearer.push_str(&b_rest[pos..pos + "bearer ".len()]);
                b_rest = &b_rest[pos + "bearer ".len()..];
            }
        } else {
            after_bearer.push_str(b_rest);
            break;
        }
    }

    // 3. Redact sensitive key=value / key: value pairs (all 11 PC-R22.1-01 categories + key/set-cookie)
    let keys = [
        "authorization",
        "set-cookie",
        "password",
        "api_hash",
        "api-hash",
        "api_key",
        "api-key",
        "secret",
        "cookie",
        "bearer",
        "token",
        "senha",
        "auth",
        "sig",
        "key",
    ];
    let mut out = String::with_capacity(after_bearer.len());
    let bytes = after_bearer.as_bytes();
    let lower_bytes: Vec<u8> = bytes.iter().map(|b| b.to_ascii_lowercase()).collect();
    let mut i = 0;
    while i < bytes.len() {
        let prev_ok = i == 0 || !(bytes[i - 1].is_ascii_alphanumeric() || bytes[i - 1] == b'_');
        let mut matched: Option<(usize, usize)> = None;
        if prev_ok {
            for k in keys {
                let kb = k.as_bytes();
                if i + kb.len() < bytes.len() && &lower_bytes[i..i + kb.len()] == kb {
                    let mut sep_pos = i + kb.len();
                    let had_closing_quote =
                        sep_pos < bytes.len() && (bytes[sep_pos] == b'"' || bytes[sep_pos] == b'\'');
                    if had_closing_quote {
                        sep_pos += 1;
                    }
                    while sep_pos < bytes.len() && (bytes[sep_pos] == b' ' || bytes[sep_pos] == b'\t') {
                        sep_pos += 1;
                    }
                    if sep_pos < bytes.len() && (bytes[sep_pos] == b'=' || bytes[sep_pos] == b':') {
                        if sep_pos == i + kb.len() || bytes[sep_pos] == b':' || had_closing_quote {
                            matched = Some((kb.len(), sep_pos));
                            break;
                        }
                    }
                }
            }
        }
        if let Some((_, sep_pos)) = matched {
            out.push_str(&after_bearer[i..=sep_pos]);
            let mut val_start = sep_pos + 1;
            while val_start < bytes.len() && bytes[val_start] == b' ' {
                out.push(' ');
                val_start += 1;
            }
            if val_start < bytes.len() && (bytes[val_start] == b'"' || bytes[val_start] == b'\'') {
                let quote = bytes[val_start];
                out.push(quote as char);
                out.push_str("[redacted]");
                let rest = &after_bearer[val_start + 1..];
                if let Some(close) = rest.find(quote as char) {
                    out.push(quote as char);
                    i = val_start + 1 + close + 1;
                } else {
                    i = bytes.len();
                }
            } else {
                out.push_str("[redacted]");
                let sep = bytes[sep_pos];
                let rest = &after_bearer[val_start..];
                let end = rest
                    .find(|c: char| {
                        if sep == b':' {
                            matches!(c, '\r' | '\n' | ';' | ',' | '}' | '&')
                        } else {
                            c.is_whitespace() || matches!(c, '&' | '"' | '\'' | '<' | '>' | ',' | ';' | ')' | '}')
                        }
                    })
                    .unwrap_or(rest.len());
                i = val_start + end;
            }
        } else {
            let ch = after_bearer[i..].chars().next().unwrap();
            out.push(ch);
            i += ch.len_utf8();
        }
    }
    out
}

/// Formats full error source chain (DNS vs TLS vs timeout vs HTTP status) without altering TLS checks.
pub fn format_reqwest_error(err: &reqwest::Error) -> String {
    let mut parts = vec![redact_sensitive_text(&err.to_string())];
    let mut src: Option<&(dyn std::error::Error + 'static)> = std::error::Error::source(err);
    while let Some(s) = src {
        let txt = redact_sensitive_text(&s.to_string());
        if !txt.is_empty() && !parts.iter().any(|p| p == &txt) {
            parts.push(txt);
        }
        src = s.source();
    }
    parts.join(" | causa: ")
}

/// Builds a strict-TLS reqwest Client using NoxDnsResolver (IPv4-first + DoH fallback) and
/// BOTH WebPKI roots + OS native roots (fixes fresh Win10 VMs lacking updated WinINet CTLs).
pub fn build_nox_http_client(timeout_sec: u64, connect_timeout_sec: u64) -> Result<reqwest::Client, String> {
    reqwest::Client::builder()
        .dns_resolver(std::sync::Arc::new(NoxDnsResolver))
        .timeout(Duration::from_secs(timeout_sec))
        .connect_timeout(Duration::from_secs(connect_timeout_sec))
        .pool_max_idle_per_host(16)
        .pool_idle_timeout(Duration::from_secs(90))
        .tcp_keepalive(Duration::from_secs(60))
        .user_agent(get_default_user_agent())
        .build()
        .map_err(|e| format!("Falha criando cliente HTTP: {}", format_reqwest_error(&e)))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn doh_provider_and_user_agent_mapping_work() {
        set_doh_provider(2);
        assert_eq!(get_doh_provider(), 2);
        assert!(doh_endpoints_for(2, "example.com")[0].contains("8.8.8.8"));
        assert!(doh_endpoints_for(3, "example.com")[0].contains("94.140.14.14"));
        assert!(doh_endpoints_for(4, "example.com")[0].contains("9.9.9.9"));
        assert!(doh_endpoints_for(1, "example.com")[0].contains("1.1.1.1"));
        set_doh_provider(-1);
        assert_eq!(doh_endpoints_for(-1, "example.com").len(), 2);
        set_default_user_agent("NoxTestUA/1.0".into());
        assert_eq!(get_default_user_agent(), "NoxTestUA/1.0");
        set_default_user_agent("   ".into());
        assert_eq!(get_default_user_agent(), "ProjectNoxDesktop/0.4.1");
    }

    #[test]
    fn build_nox_http_client_succeeds_with_strict_tls() {
        let cli = build_nox_http_client(15, 8);
        assert!(cli.is_ok());
    }

    #[test]
    fn redact_sensitive_text_covers_all_11_categories_and_urls() {
        let samples = [
            ("https://user:superpass@example.invalid/repo?secret=S1&sig=S2&auth=S3&token=S4", &["superpass", "S1", "S2", "S3", "S4"][..]),
            ("api_key=AK123&api_hash=AH456&password=PW789&senha=SN012&cookie=CK345", &["AK123", "AH456", "PW789", "SN012", "CK345"][..]),
            ("Authorization: Basic dXNlcjpwYXNz\nBearer myJwtToken.abc.def", &["dXNlcjpwYXNz", "myJwtToken.abc.def"][..]),
            ("{\"secret\":\"SECVAL\",\"token\":\"TOKVAL\"}", &["SECVAL", "TOKVAL"][..]),
        ];
        for (input, forbidden) in samples {
            let out = redact_sensitive_text(input);
            for f in forbidden {
                assert!(!out.contains(f), "sensitive value '{f}' leaked in: {out}");
            }
            assert!(out.contains("[redacted]"), "expected [redacted] marker in: {out}");
        }
        // Non-sensitive words containing substring 'auth' or 'key' remain intact
        let benign = "author=Machado&monkey=happy&status=ok";
        assert_eq!(redact_sensitive_text(benign), benign);
    }
}
