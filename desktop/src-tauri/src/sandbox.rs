use std::path::{Path, PathBuf};
use std::process::Stdio;
use tokio::process::Command;

#[derive(Debug, Clone)]
pub struct ResourcePaths {
    pub jre_java: PathBuf,
    pub jre_dir: PathBuf,
    pub bridge_jar: PathBuf,
    pub bridge_dir: PathBuf,
}

#[derive(Debug, Clone)]
pub struct SandboxStatus {
    pub available: bool,
    pub detail: String,
    pub bwrap_path: Option<PathBuf>,
}

#[cfg(target_os = "windows")]
fn read_windows_install_dir_reg(is_hklm: bool) -> Option<PathBuf> {
    use windows_sys::Win32::System::Registry::{
        RegGetValueW, HKEY_CURRENT_USER, HKEY_LOCAL_MACHINE, RRF_RT_REG_SZ,
    };
    let hkey = if is_hklm {
        HKEY_LOCAL_MACHINE
    } else {
        HKEY_CURRENT_USER
    };
    let subkey: Vec<u16> = "Software\\ProjectNox\0".encode_utf16().collect();
    let valname: Vec<u16> = "InstallDir\0".encode_utf16().collect();
    let mut buf = vec![0u16; 1024];
    let mut size_bytes: u32 = (buf.len() * std::mem::size_of::<u16>()) as u32;
    let status = unsafe {
        RegGetValueW(
            hkey,
            subkey.as_ptr(),
            valname.as_ptr(),
            RRF_RT_REG_SZ,
            std::ptr::null_mut(),
            buf.as_mut_ptr() as *mut _,
            &mut size_bytes,
        )
    };
    if status != 0 {
        return None;
    }
    let chars = (size_bytes as usize / 2).min(buf.len());
    let len = buf[..chars].iter().position(|&c| c == 0).unwrap_or(chars);
    let s = String::from_utf16_lossy(&buf[..len]).trim().to_string();
    if s.is_empty() {
        None
    } else {
        Some(PathBuf::from(s))
    }
}

pub fn strip_win_verbatim_str(s: &str) -> String {
    if let Some(rest) = s.strip_prefix(r"\\?\UNC\") {
        format!(r"\\{rest}")
    } else if let Some(rest) = s.strip_prefix(r"\\?\") {
        rest.to_string()
    } else {
        s.to_string()
    }
}

pub fn strip_win_verbatim(path: &Path) -> PathBuf {
    #[cfg(target_os = "windows")]
    {
        let s = path.to_string_lossy();
        let cleaned = strip_win_verbatim_str(&s);
        if cleaned != s {
            return PathBuf::from(cleaned);
        }
    }
    path.to_path_buf()
}

pub fn normalize_appcontainer_jvm_args(
    args: &[String],
    rw_tmp: Option<&Path>,
    is_32bit: bool,
) -> Vec<String> {
    let mut has_tmpdir = false;
    let mut has_use_perf_data = false;
    let mut out: Vec<String> = Vec::with_capacity(args.len() + 2);
    for a in args {
        if is_32bit && a == "-Xss8m" {
            out.push("-Xss2m".to_string());
            continue;
        }
        if a == "-XX:-UsePerfData" {
            has_use_perf_data = true;
            out.push(a.clone());
            continue;
        }
        if let Some(val) = a.strip_prefix("-Duser.home=") {
            out.push(format!("-Duser.home={}", strip_win_verbatim_str(val)));
            continue;
        }
        if let Some(val) = a.strip_prefix("-Djava.io.tmpdir=") {
            has_tmpdir = true;
            out.push(format!("-Djava.io.tmpdir={}", strip_win_verbatim_str(val)));
            continue;
        }
        if a.starts_with(r"\\?\") {
            out.push(strip_win_verbatim_str(a));
        } else {
            out.push(a.clone());
        }
    }
    let insert_idx = out.iter().position(|a| a == "-jar").unwrap_or(0);
    let mut extra: Vec<String> = Vec::new();
    if !has_tmpdir {
        if let Some(dir) = rw_tmp {
            let cleaned = strip_win_verbatim_str(&dir.to_string_lossy());
            if !cleaned.is_empty() {
                extra.push(format!("-Djava.io.tmpdir={cleaned}"));
            }
        }
    }
    if !has_use_perf_data {
        extra.push("-XX:-UsePerfData".to_string());
    }
    for (offset, item) in extra.into_iter().enumerate() {
        out.insert(insert_idx + offset, item);
    }
    out
}

fn push_unique_candidate(candidates: &mut Vec<PathBuf>, p: PathBuf) {
    let p = strip_win_verbatim(&p);
    if p.as_os_str().is_empty() {
        return;
    }
    if !candidates.iter().any(|existing| existing == &p) {
        candidates.push(p);
    }
}

pub fn resolve_resources_with_hint(resource_dir_hint: Option<&Path>) -> Result<ResourcePaths, String> {
    let mut candidates: Vec<PathBuf> = Vec::new();
    // 1. Explicit override env var
    if let Ok(env_dir) = std::env::var("NOX_RESOURCES_DIR") {
        let trimmed = env_dir.trim();
        if !trimmed.is_empty() {
            let p = PathBuf::from(trimmed);
            push_unique_candidate(&mut candidates, p.clone());
            push_unique_candidate(&mut candidates, p.join("resources"));
        }
    }
    // 2. Tauri app.path().resource_dir() hint
    if let Some(hint) = resource_dir_hint {
        push_unique_candidate(&mut candidates, hint.to_path_buf());
        push_unique_candidate(&mut candidates, hint.join("resources"));
    }
    // 3. AppImage APPDIR
    if let Ok(appdir) = std::env::var("APPDIR") {
        if !appdir.trim().is_empty() {
            push_unique_candidate(
                &mut candidates,
                PathBuf::from(appdir).join("usr").join("share").join("project-nox-desktop").join("resources"),
            );
        }
    }
    // 4. Executable directory (and canonicalized target for symlinked launchers)
    let mut exe_paths: Vec<PathBuf> = Vec::new();
    if let Ok(exe) = std::env::current_exe() {
        exe_paths.push(exe.clone());
        if let Ok(canon) = std::fs::canonicalize(&exe) {
            if canon != exe {
                exe_paths.push(canon);
            }
        }
    }
    for exe in &exe_paths {
        if let Some(dir) = exe.parent() {
            push_unique_candidate(&mut candidates, dir.join("resources"));
            push_unique_candidate(&mut candidates, dir.join("..").join("resources"));
            push_unique_candidate(
                &mut candidates,
                dir.join("..").join("share").join("project-nox-desktop").join("resources"),
            );
            push_unique_candidate(&mut candidates, dir.join("..").join("..").join("resources"));
        }
    }
    // 5. Working directory
    if let Ok(cwd) = std::env::current_dir() {
        push_unique_candidate(&mut candidates, cwd.join("resources"));
    }
    // 6. Standard Windows install locations & Registry InstallDir
    #[cfg(target_os = "windows")]
    {
        if let Ok(local) = std::env::var("LOCALAPPDATA") {
            let base = PathBuf::from(local);
            push_unique_candidate(&mut candidates, base.join("Programs").join("ProjectNox").join("resources"));
            push_unique_candidate(&mut candidates, base.join("Project Nox").join("resources"));
        }
        if let Ok(pf) = std::env::var("ProgramFiles") {
            push_unique_candidate(&mut candidates, PathBuf::from(pf).join("Project Nox").join("resources"));
        }
        if let Ok(pf86) = std::env::var("ProgramFiles(x86)") {
            push_unique_candidate(&mut candidates, PathBuf::from(pf86).join("Project Nox").join("resources"));
        }
        for is_hklm in [false, true] {
            if let Some(install_dir) = read_windows_install_dir_reg(is_hklm) {
                push_unique_candidate(&mut candidates, install_dir.join("resources"));
                push_unique_candidate(&mut candidates, install_dir);
            }
        }
    }
    // 7. Dev build fallback
    push_unique_candidate(&mut candidates, PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("resources"));

    for root in &candidates {
        let jre_dir = root.join("jre");
        let jre_bin = jre_dir.join("bin");
        let jre_java = if cfg!(target_os = "windows") {
            // Prefer java.exe over javaw.exe for reliable stdio under CREATE_NO_WINDOW.
            let java_exe = jre_bin.join("java.exe");
            if java_exe.is_file() {
                java_exe
            } else {
                jre_bin.join("javaw.exe")
            }
        } else {
            jre_bin.join("java")
        };
        let bridge_dir = root.join("bridge");
        let bridge_jar = bridge_dir.join("nox-ext-bridge.jar");
        if jre_java.is_file() && bridge_jar.is_file() {
            return Ok(ResourcePaths {
                jre_java: strip_win_verbatim(&jre_java),
                jre_dir: strip_win_verbatim(&jre_dir),
                bridge_jar: strip_win_verbatim(&bridge_jar),
                bridge_dir: strip_win_verbatim(&bridge_dir),
            });
        }
    }
    #[cfg(target_os = "windows")]
    {
        if let Ok(exe) = std::env::current_exe() {
            let exe_s = exe.to_string_lossy().to_ascii_lowercase();
            if exe_s.contains("\\appdata\\local\\temp\\") || exe_s.contains(".zip\\") {
                return Err(
                    "Parece que o Project Nox foi aberto diretamente de dentro do arquivo ZIP. Extraia TODO o conteúdo da pasta ZIP antes de executar o aplicativo."
                        .into(),
                );
            }
        }
    }
    Err(format!(
        "Recursos JRE/bridge não encontrados. Procurado em: {}",
        candidates
            .iter()
            .map(|p| p.display().to_string())
            .collect::<Vec<_>>()
            .join(", ")
    ))
}

pub fn resolve_resources() -> Result<ResourcePaths, String> {
    resolve_resources_with_hint(None)
}

#[cfg(target_os = "linux")]
fn find_bwrap_binary() -> Option<PathBuf> {
    let mut candidates: Vec<PathBuf> = Vec::new();
    // Prefer host / Flatpak / NixOS wrapper bwrap first (avoids cross-distro libselinux/SELinux mismatch
    // and respects distro suid/userns policy); fall back to bundled $APPDIR/usr/bin/bwrap.
    if Path::new("/.flatpak-info").is_file() {
        candidates.push(PathBuf::from("/app/bin/bwrap"));
    }
    for fixed in [
        "/run/wrappers/bin/bwrap",
        "/run/current-system/sw/bin/bwrap",
        "/app/bin/bwrap",
    ] {
        candidates.push(PathBuf::from(fixed));
    }
    if let Ok(path_var) = std::env::var("PATH") {
        for p in std::env::split_paths(&path_var) {
            candidates.push(p.join("bwrap"));
        }
    }
    for fixed in ["/usr/bin/bwrap", "/bin/bwrap", "/usr/local/bin/bwrap"] {
        candidates.push(PathBuf::from(fixed));
    }
    if let Ok(appdir) = std::env::var("APPDIR") {
        candidates.push(PathBuf::from(appdir).join("usr/bin/bwrap"));
    }
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            candidates.push(dir.join("bwrap"));
        }
    }
    candidates.into_iter().find(|p| p.is_file())
}

#[cfg(target_os = "linux")]
fn push_adaptive_ro_mounts(cmd: &mut std::process::Command, include_net_etc: bool) {
    // Support traditional FHS distros (Arch/Debian/Ubuntu/Fedora) AND NixOS (/nix/store + /run/current-system/sw)
    if Path::new("/usr").is_dir() {
        cmd.args(["--ro-bind", "/usr", "/usr"]);
        if Path::new("/usr/lib").is_dir() {
            cmd.args(["--symlink", "usr/lib", "/lib"]);
        }
        if Path::new("/usr/lib64").is_dir() {
            cmd.args(["--symlink", "usr/lib64", "/lib64"]);
        }
        if Path::new("/usr/bin").is_dir() && !Path::new("/nix/store").is_dir() {
            cmd.args(["--symlink", "usr/bin", "/bin"]);
        }
    }
    if Path::new("/nix/store").is_dir() {
        cmd.args(["--ro-bind", "/nix/store", "/nix/store"]);
    }
    if Path::new("/run/current-system").exists() {
        cmd.args(["--ro-bind", "/run/current-system", "/run/current-system"]);
    }
    if Path::new("/bin").is_dir() && Path::new("/nix/store").is_dir() {
        cmd.args(["--ro-bind", "/bin", "/bin"]);
    }
    if Path::new("/lib").is_dir() && !Path::new("/usr/lib").is_dir() {
        cmd.args(["--ro-bind", "/lib", "/lib"]);
    }
    if Path::new("/lib64").is_dir() && !Path::new("/usr/lib64").is_dir() {
        cmd.args(["--ro-bind", "/lib64", "/lib64"]);
    }
    if include_net_etc {
        if Path::new("/etc/static").exists() {
            cmd.args(["--ro-bind", "/etc/static", "/etc/static"]);
        }
        for etc_item in ["/etc/resolv.conf", "/etc/hosts", "/etc/nsswitch.conf", "/etc/ssl", "/etc/ca-certificates", "/etc/pki"] {
            if Path::new(etc_item).exists() {
                cmd.args(["--ro-bind", etc_item, etc_item]);
            }
        }
    }
}

#[cfg(target_os = "linux")]
fn push_adaptive_ro_mounts_tokio(cmd: &mut Command, include_net_etc: bool) {
    if Path::new("/usr").is_dir() {
        cmd.args(["--ro-bind", "/usr", "/usr"]);
        if Path::new("/usr/lib").is_dir() {
            cmd.args(["--symlink", "usr/lib", "/lib"]);
        }
        if Path::new("/usr/lib64").is_dir() {
            cmd.args(["--symlink", "usr/lib64", "/lib64"]);
        }
        if Path::new("/usr/bin").is_dir() && !Path::new("/nix/store").is_dir() {
            cmd.args(["--symlink", "usr/bin", "/bin"]);
        }
    }
    if Path::new("/nix/store").is_dir() {
        cmd.args(["--ro-bind", "/nix/store", "/nix/store"]);
    }
    if Path::new("/run/current-system").exists() {
        cmd.args(["--ro-bind", "/run/current-system", "/run/current-system"]);
    }
    if Path::new("/bin").is_dir() && Path::new("/nix/store").is_dir() {
        cmd.args(["--ro-bind", "/bin", "/bin"]);
    }
    if Path::new("/lib").is_dir() && !Path::new("/usr/lib").is_dir() {
        cmd.args(["--ro-bind", "/lib", "/lib"]);
    }
    if Path::new("/lib64").is_dir() && !Path::new("/usr/lib64").is_dir() {
        cmd.args(["--ro-bind", "/lib64", "/lib64"]);
    }
    if include_net_etc {
        if Path::new("/etc/static").exists() {
            cmd.args(["--ro-bind", "/etc/static", "/etc/static"]);
        }
        for etc_item in ["/etc/resolv.conf", "/etc/hosts", "/etc/nsswitch.conf", "/etc/ssl", "/etc/ca-certificates", "/etc/pki"] {
            if Path::new(etc_item).exists() {
                cmd.args(["--ro-bind", etc_item, etc_item]);
            }
        }
    }
}

#[cfg(target_os = "linux")]
const MAX_PROBE_STDERR_CHARS: usize = 400;
#[cfg(target_os = "linux")]
const MAX_PROBE_STDERR_KEEP_BYTES: usize = 1600;
#[cfg(target_os = "linux")]
const MAX_PROBE_STDERR_DRAIN_BYTES: usize = 256 * 1024;

#[cfg(target_os = "linux")]
fn read_sysctl_trimmed(path: &str) -> Option<String> {
    std::fs::read_to_string(path)
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

#[cfg(target_os = "linux")]
fn read_stderr_bounded(stderr: Option<std::process::ChildStderr>) -> Vec<u8> {
    use std::io::Read;
    let Some(mut pipe) = stderr else {
        return Vec::new();
    };
    let mut kept = Vec::with_capacity(MAX_PROBE_STDERR_KEEP_BYTES.min(512));
    let mut buf = [0u8; 512];
    let mut drained = 0usize;
    loop {
        match pipe.read(&mut buf) {
            Ok(0) | Err(_) => break,
            Ok(n) => {
                if kept.len() < MAX_PROBE_STDERR_KEEP_BYTES {
                    let take = (MAX_PROBE_STDERR_KEEP_BYTES - kept.len()).min(n);
                    kept.extend_from_slice(&buf[..take]);
                }
                drained += n;
                if drained >= MAX_PROBE_STDERR_DRAIN_BYTES {
                    break;
                }
            }
        }
    }
    kept
}

#[cfg(target_os = "linux")]
fn truncate_diagnostic(raw: &[u8], max_chars: usize) -> String {
    let lossy = String::from_utf8_lossy(raw);
    let mut compact = String::with_capacity(lossy.len().min(max_chars + 16));
    let mut prev_space = true;
    for ch in lossy.chars() {
        if ch.is_control() || ch.is_whitespace() {
            if !prev_space {
                compact.push(' ');
                prev_space = true;
            }
        } else {
            compact.push(ch);
            prev_space = false;
        }
    }
    let trimmed = compact.trim();
    if trimmed.chars().count() <= max_chars {
        return trimmed.to_string();
    }
    let keep = max_chars.saturating_sub(3);
    let mut out: String = trimmed.chars().take(keep).collect();
    out.push_str("...");
    out
}

#[cfg(target_os = "linux")]
fn append_userns_hint(
    detail: &mut String,
    stderr_snippet: &str,
    apparmor_restrict: Option<&str>,
    max_userns: Option<&str>,
) {
    let mut matched_sysctl = false;
    if apparmor_restrict == Some("1") {
        matched_sysctl = true;
        detail.push_str(
            " Diagnóstico: kernel.apparmor_restrict_unprivileged_userns=1 (AppArmor está restringindo user namespaces não privilegiados, comum no Ubuntu 24.04+ e distros endurecidas). Instale/ative o perfil AppArmor oficial do bubblewrap (bwrap) conforme a política da distribuição — a isolação permanece fail-closed.",
        );
    }
    if max_userns == Some("0") {
        matched_sysctl = true;
        detail.push_str(
            " Diagnóstico: user.max_user_namespaces=0 (user namespaces não privilegiados estão desabilitados no kernel). Habilite user namespaces via política sysctl da distribuição para permitir o sandbox — a isolação permanece fail-closed.",
        );
    }
    if !matched_sysctl {
        let low = stderr_snippet.to_ascii_lowercase();
        if low.contains("setting up uid map")
            || low.contains("permission denied")
            || low.contains("operation not permitted")
            || low.contains("no permissions to create new namespace")
        {
            detail.push_str(
                " Diagnóstico: criação de user namespace bloqueada pelo kernel/LSM (ex.: AppArmor/SELinux/seccomp/container). Verifique a política de user namespaces e do bwrap na distribuição — a isolação permanece fail-closed.",
            );
        }
    }
}

#[cfg(target_os = "linux")]
fn format_bwrap_failure_detail(
    bwrap_display: &str,
    exit_code: Option<i32>,
    stderr_raw: &[u8],
    apparmor_restrict: Option<&str>,
    max_userns: Option<&str>,
) -> String {
    let stderr_snippet = truncate_diagnostic(stderr_raw, MAX_PROBE_STDERR_CHARS);
    let mut detail = format!(
        "bubblewrap ({bwrap_display}) falhou no teste de isolamento (exit {exit_code:?}); APKs externos bloqueados (fail-closed)."
    );
    if !stderr_snippet.is_empty() {
        detail.push_str(&format!(" stderr: {stderr_snippet}"));
    }
    append_userns_hint(&mut detail, &stderr_snippet, apparmor_restrict, max_userns);
    detail
}

#[cfg(target_os = "linux")]
pub fn check_sandbox() -> SandboxStatus {
    let Some(bwrap) = find_bwrap_binary() else {
        return SandboxStatus {
            available: false,
            detail: "bubblewrap (bwrap) não encontrado em PATH, /run/wrappers/bin, /run/current-system/sw/bin ou /usr/bin; execução de APKs externos bloqueada (fail-closed).".into(),
            bwrap_path: None,
        };
    };
    let probe_bin = ["/usr/bin/true", "/bin/true", "/run/current-system/sw/bin/true", "/bin/sh"]
        .into_iter()
        .find(|p| Path::new(p).exists())
        .unwrap_or("/bin/true");
    let mut probe = std::process::Command::new(&bwrap);
    probe.args([
        "--unshare-pid",
        "--unshare-ipc",
        "--unshare-uts",
        "--unshare-net",
        "--die-with-parent",
    ]);
    push_adaptive_ro_mounts(&mut probe, false);
    probe.args(["--proc", "/proc", "--dev", "/dev", "--tmpfs", "/tmp"]);
    if probe_bin == "/bin/sh" {
        probe.args([probe_bin, "-c", "exit 0"]);
    } else {
        probe.arg(probe_bin);
    }
    let spawned = probe.stdout(Stdio::null()).stderr(Stdio::piped()).spawn();
    match spawned {
        Ok(mut child) => {
            let stderr_raw = read_stderr_bounded(child.stderr.take());
            match child.wait() {
                Ok(s) if s.success() => SandboxStatus {
                    available: true,
                    detail: format!(
                        "bubblewrap ativo ({}; pid/ipc/uts namespaces; net isolado na conversão; sem acesso a $HOME).",
                        bwrap.display()
                    ),
                    bwrap_path: Some(bwrap),
                },
                Ok(s) => {
                    let apparmor =
                        read_sysctl_trimmed("/proc/sys/kernel/apparmor_restrict_unprivileged_userns");
                    let max_userns = read_sysctl_trimmed("/proc/sys/user/max_user_namespaces");
                    SandboxStatus {
                        available: false,
                        detail: format_bwrap_failure_detail(
                            &bwrap.display().to_string(),
                            s.code(),
                            &stderr_raw,
                            apparmor.as_deref(),
                            max_userns.as_deref(),
                        ),
                        bwrap_path: None,
                    }
                }
                Err(e) => {
                    let apparmor =
                        read_sysctl_trimmed("/proc/sys/kernel/apparmor_restrict_unprivileged_userns");
                    let max_userns = read_sysctl_trimmed("/proc/sys/user/max_user_namespaces");
                    let stderr_snippet = truncate_diagnostic(&stderr_raw, MAX_PROBE_STDERR_CHARS);
                    let mut detail = format!(
                        "Erro aguardando teste do bubblewrap ({}): {e}; APKs externos bloqueados (fail-closed).",
                        bwrap.display()
                    );
                    if !stderr_snippet.is_empty() {
                        detail.push_str(&format!(" stderr: {stderr_snippet}"));
                    }
                    append_userns_hint(&mut detail, &stderr_snippet, apparmor.as_deref(), max_userns.as_deref());
                    SandboxStatus {
                        available: false,
                        detail,
                        bwrap_path: None,
                    }
                }
            }
        }
        Err(e) => {
            let apparmor =
                read_sysctl_trimmed("/proc/sys/kernel/apparmor_restrict_unprivileged_userns");
            let max_userns = read_sysctl_trimmed("/proc/sys/user/max_user_namespaces");
            let mut detail = format!(
                "Erro ao testar bubblewrap ({}): {e}; APKs externos bloqueados (fail-closed).",
                bwrap.display()
            );
            append_userns_hint(&mut detail, &e.to_string(), apparmor.as_deref(), max_userns.as_deref());
            SandboxStatus {
                available: false,
                detail,
                bwrap_path: None,
            }
        }
    }
}

#[cfg(all(test, target_os = "linux"))]
mod tests {
    use super::*;

    #[test]
    fn truncate_diagnostic_caps_at_400_chars_and_collapses_whitespace() {
        let raw = format!("bwrap:\n\t{}\n", "é".repeat(600));
        let out = truncate_diagnostic(raw.as_bytes(), MAX_PROBE_STDERR_CHARS);
        assert!(out.chars().count() <= MAX_PROBE_STDERR_CHARS);
        assert!(out.ends_with("..."));
        assert!(!out.contains('\n'));
        assert!(!out.contains('\t'));
    }

    #[test]
    fn failure_detail_reports_apparmor_and_userns_without_weakening_isolation() {
        let msg = format_bwrap_failure_detail(
            "/usr/bin/bwrap",
            Some(1),
            b"bwrap: setting up uid map: Permission denied\n",
            Some("1"),
            Some("0"),
        );
        assert!(msg.contains("exit Some(1)"));
        assert!(msg.contains("setting up uid map: Permission denied"));
        assert!(msg.contains("apparmor_restrict_unprivileged_userns=1"));
        assert!(msg.contains("user.max_user_namespaces=0"));
        assert!(msg.contains("fail-closed"));
    }

    #[test]
    fn failure_detail_falls_back_to_stderr_userns_hint_when_sysctls_normal() {
        let msg = format_bwrap_failure_detail(
            "/usr/bin/bwrap",
            Some(1),
            b"bwrap: No permissions to create new namespace",
            Some("0"),
            Some("65536"),
        );
        assert!(msg.contains("No permissions to create new namespace"));
        assert!(msg.contains("AppArmor/SELinux/seccomp/container"));
        assert!(!msg.contains("apparmor_restrict_unprivileged_userns=1"));
        assert!(!msg.contains("max_user_namespaces=0"));
    }
}

#[cfg(not(target_os = "linux"))]
pub fn check_sandbox() -> SandboxStatus {
    #[cfg(target_os = "windows")]
    {
        return match crate::win_appcontainer::probe_appcontainer() {
            Ok(msg) => SandboxStatus {
                available: true,
                detail: msg,
                bwrap_path: None,
            },
            Err(e) => SandboxStatus {
                available: false,
                detail: format!("AppContainer indisponível (fail-closed): {e}"),
                bwrap_path: None,
            },
        };
    }
    #[cfg(not(target_os = "windows"))]
    {
        SandboxStatus {
            available: false,
            detail: "Sandbox nativa ainda não validada neste SO; APKs externos bloqueados.".into(),
            bwrap_path: None,
        }
    }
}

#[cfg(target_os = "windows")]
pub fn build_convert_command(
    res: &ResourcePaths,
    _sandbox: &SandboxStatus,
    apk_path: &Path,
    out_dir: &Path,
    out_jar_name: &str,
    out_meta_name: &str,
) -> Result<Command, String> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    std::fs::create_dir_all(out_dir).map_err(|e| format!("Erro criando dir de conversão: {e}"))?;
    let mut cmd = Command::new(&res.jre_java);
    cmd.creation_flags(CREATE_NO_WINDOW);
    cmd.env_clear();
    for k in ["SystemRoot", "TEMP", "TMP", "PATH", "WINDIR"] {
        if let Ok(v) = std::env::var(k) {
            cmd.env(k, v);
        }
    }
    cmd.args(["-Dfile.encoding=UTF-8", "-Xmx1536m", "-jar"])
        .arg(&res.bridge_jar)
        .arg("--convert")
        .arg(apk_path)
        .arg(out_dir.join(out_jar_name))
        .arg(out_dir.join(out_meta_name));
    Ok(cmd)
}

#[cfg(target_os = "windows")]
pub fn build_worker_command(
    res: &ResourcePaths,
    _sandbox: &SandboxStatus,
    origin_data_dir: &Path,
    _ext_jars_dir: &Path,
    idle_sec: u64,
    wv_rpc: Option<(&str, &str)>,
    wv_stdio: bool,
) -> Result<Command, String> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    std::fs::create_dir_all(origin_data_dir)
        .map_err(|e| format!("Erro criando dir sandbox: {e}"))?;
    let mut cmd = Command::new(&res.jre_java);
    cmd.creation_flags(CREATE_NO_WINDOW);
    cmd.env_clear();
    for k in ["SystemRoot", "TEMP", "TMP", "PATH", "WINDIR"] {
        if let Ok(v) = std::env::var(k) {
            cmd.env(k, v);
        }
    }
    if let Some((url, token)) = wv_rpc {
        cmd.env("NOX_WEBVIEW_RPC_URL", url);
        cmd.env("NOX_WEBVIEW_RPC_TOKEN", token);
    }
    cmd.arg("-Dfile.encoding=UTF-8")
        .arg("-Xmx512m")
        .arg(format!("-Duser.home={}", origin_data_dir.display()));
    if wv_stdio {
        cmd.arg("-Dnox.wv.rpc.stdio=true");
    }
    cmd.arg("-jar")
        .arg(&res.bridge_jar)
        .arg("--serve")
        .arg("--data-dir")
        .arg(origin_data_dir)
        .arg("--idle-sec")
        .arg(idle_sec.to_string());
    Ok(cmd)
}

#[cfg(target_os = "linux")]
pub fn build_convert_command(
    res: &ResourcePaths,
    sandbox: &SandboxStatus,
    apk_path: &Path,
    out_dir: &Path,
    out_jar_name: &str,
    out_meta_name: &str,
) -> Result<Command, String> {
    let bwrap = sandbox
        .bwrap_path
        .as_ref()
        .ok_or_else(|| format!("Sandbox indisponível: {}", sandbox.detail))?;
    std::fs::create_dir_all(out_dir).map_err(|e| format!("Erro criando dir de conversão: {e}"))?;
    let apk_abs = apk_path
        .canonicalize()
        .map_err(|e| format!("APK inválido: {e}"))?;
    let out_abs = out_dir
        .canonicalize()
        .map_err(|e| format!("Dir de saída inválido: {e}"))?;

    let mut cmd = Command::new(bwrap);
    cmd.args([
        "--unshare-pid",
        "--unshare-ipc",
        "--unshare-uts",
        "--unshare-net", // Conversion is strictly offline
        "--die-with-parent",
        "--new-session",
        "--cap-drop",
        "ALL",
    ]);
    push_adaptive_ro_mounts_tokio(&mut cmd, false);
    cmd.args(["--proc", "/proc", "--dev", "/dev", "--tmpfs", "/tmp"]);
    cmd.arg("--ro-bind").arg(&res.jre_dir).arg("/opt/nox-jre");
    cmd.arg("--ro-bind").arg(&res.bridge_dir).arg("/opt/nox-bridge");
    cmd.arg("--ro-bind").arg(&apk_abs).arg("/in/ext.apk");
    cmd.arg("--bind").arg(&out_abs).arg("/out");
    cmd.args([
        "--setenv",
        "HOME",
        "/tmp",
        "--setenv",
        "PATH",
        "/run/current-system/sw/bin:/usr/bin:/bin",
        "--setenv",
        "LANG",
        "C.UTF-8",
        "--setenv",
        "LC_ALL",
        "C.UTF-8",
        "--",
        "/opt/nox-jre/bin/java",
        "-Dfile.encoding=UTF-8",
        "-Djava.io.tmpdir=/out",
        "-Xmx1536m",
        "-Xss8m",
        "-jar",
        "/opt/nox-bridge/nox-ext-bridge.jar",
        "--convert",
        "/in/ext.apk",
    ]);
    cmd.arg(format!("/out/{out_jar_name}"));
    cmd.arg(format!("/out/{out_meta_name}"));
    Ok(cmd)
}

#[cfg(target_os = "linux")]
pub fn build_worker_command(
    res: &ResourcePaths,
    sandbox: &SandboxStatus,
    origin_data_dir: &Path,
    ext_jars_dir: &Path,
    idle_sec: u64,
    wv_rpc: Option<(&str, &str)>,
    wv_stdio: bool,
) -> Result<Command, String> {
    let bwrap = sandbox
        .bwrap_path
        .as_ref()
        .ok_or_else(|| format!("Sandbox indisponível: {}", sandbox.detail))?;
    std::fs::create_dir_all(origin_data_dir)
        .map_err(|e| format!("Erro criando dir sandbox: {e}"))?;
    std::fs::create_dir_all(ext_jars_dir)
        .map_err(|e| format!("Erro criando dir de extensões: {e}"))?;
    let data_abs = origin_data_dir
        .canonicalize()
        .map_err(|e| format!("Dir sandbox inválido: {e}"))?;
    let ext_abs = ext_jars_dir
        .canonicalize()
        .map_err(|e| format!("Dir extensões inválido: {e}"))?;

    let mut cmd = Command::new(bwrap);
    cmd.args([
        "--unshare-pid",
        "--unshare-ipc",
        "--unshare-uts",
        "--die-with-parent",
        "--new-session",
        "--cap-drop",
        "ALL",
    ]);
    push_adaptive_ro_mounts_tokio(&mut cmd, true);
    cmd.args(["--proc", "/proc", "--dev", "/dev", "--tmpfs", "/tmp"]);
    cmd.arg("--ro-bind").arg(&res.jre_dir).arg("/opt/nox-jre");
    cmd.arg("--ro-bind").arg(&res.bridge_dir).arg("/opt/nox-bridge");
    cmd.arg("--ro-bind").arg(&ext_abs).arg("/ext");
    cmd.arg("--bind").arg(&data_abs).arg("/data");
    cmd.args([
        "--setenv",
        "HOME",
        "/data",
        "--setenv",
        "PATH",
        "/run/current-system/sw/bin:/usr/bin:/bin",
        "--setenv",
        "LANG",
        "C.UTF-8",
        "--setenv",
        "LC_ALL",
        "C.UTF-8",
    ]);
    if let Some((url, token)) = wv_rpc {
        cmd.args(["--setenv", "NOX_WEBVIEW_RPC_URL", url]);
        cmd.args(["--setenv", "NOX_WEBVIEW_RPC_TOKEN", token]);
    }
    if wv_stdio {
        cmd.args(["--setenv", "NOX_WEBVIEW_RPC_STDIO", "true"]);
    }
    cmd.args([
        "--",
        "/opt/nox-jre/bin/java",
        "-Dfile.encoding=UTF-8",
        "-Xmx256m",
        "-Xss8m",
    ]);
    if wv_stdio {
        cmd.arg("-Dnox.wv.rpc.stdio=true");
    }
    cmd.args([
        "-jar",
        "/opt/nox-bridge/nox-ext-bridge.jar",
        "--serve",
        "--data-dir",
        "/data",
        "--idle-sec",
    ]);
    cmd.arg(idle_sec.to_string());
    Ok(cmd)
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
pub fn build_convert_command(
    _res: &ResourcePaths,
    sandbox: &SandboxStatus,
    _apk_path: &Path,
    _out_dir: &Path,
    _out_jar_name: &str,
    _out_meta_name: &str,
) -> Result<Command, String> {
    Err(format!("Sandbox indisponível: {}", sandbox.detail))
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
pub fn build_worker_command(
    _res: &ResourcePaths,
    sandbox: &SandboxStatus,
    _origin_data_dir: &Path,
    _ext_jars_dir: &Path,
    _idle_sec: u64,
    _wv_rpc: Option<(&str, &str)>,
    _wv_stdio: bool,
) -> Result<Command, String> {
    Err(format!("Sandbox indisponível: {}", sandbox.detail))
}

#[cfg(test)]
mod resource_tests {
    use super::*;
    use std::sync::Mutex;

    static ENV_LOCK: Mutex<()> = Mutex::new(());

    #[test]
    fn resolve_resources_with_hint_finds_synthetic_layout() {
        let _guard = ENV_LOCK.lock().unwrap();
        let prev = std::env::var_os("NOX_RESOURCES_DIR");
        std::env::remove_var("NOX_RESOURCES_DIR");
        let tmp = std::env::temp_dir().join(format!("nox_res_hint_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&tmp);
        let jre_bin = tmp.join("resources").join("jre").join("bin");
        let bridge_dir = tmp.join("resources").join("bridge");
        std::fs::create_dir_all(&jre_bin).unwrap();
        std::fs::create_dir_all(&bridge_dir).unwrap();
        let java_name = if cfg!(target_os = "windows") { "java.exe" } else { "java" };
        std::fs::write(jre_bin.join(java_name), b"stub").unwrap();
        std::fs::write(bridge_dir.join("nox-ext-bridge.jar"), b"stub").unwrap();

        let found = resolve_resources_with_hint(Some(&tmp)).expect("hint should resolve");
        if let Some(v) = prev {
            std::env::set_var("NOX_RESOURCES_DIR", v);
        }
        assert!(found.jre_java.starts_with(&tmp));
        assert!(found.bridge_jar.starts_with(&tmp));
        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[test]
    fn resolve_resources_with_hint_respects_env_override() {
        let _guard = ENV_LOCK.lock().unwrap();
        let prev = std::env::var_os("NOX_RESOURCES_DIR");
        let tmp = std::env::temp_dir().join(format!("nox_res_env_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&tmp);
        let jre_bin = tmp.join("jre").join("bin");
        let bridge_dir = tmp.join("bridge");
        std::fs::create_dir_all(&jre_bin).unwrap();
        std::fs::create_dir_all(&bridge_dir).unwrap();
        let java_name = if cfg!(target_os = "windows") { "java.exe" } else { "java" };
        std::fs::write(jre_bin.join(java_name), b"stub").unwrap();
        std::fs::write(bridge_dir.join("nox-ext-bridge.jar"), b"stub").unwrap();

        std::env::set_var("NOX_RESOURCES_DIR", &tmp);
        let found = resolve_resources_with_hint(None);
        match prev {
            Some(v) => std::env::set_var("NOX_RESOURCES_DIR", v),
            None => std::env::remove_var("NOX_RESOURCES_DIR"),
        }
        let res = found.expect("NOX_RESOURCES_DIR should resolve");
        assert_eq!(res.bridge_jar, bridge_dir.join("nox-ext-bridge.jar"));
        let _ = std::fs::remove_dir_all(&tmp);
    }

    #[test]
    fn strip_win_verbatim_str_normalizes_extended_prefixes() {
        assert_eq!(
            strip_win_verbatim_str(r"\\?\C:\Users\nox\AppData\Local\Programs\ProjectNox\resources"),
            r"C:\Users\nox\AppData\Local\Programs\ProjectNox\resources"
        );
        assert_eq!(
            strip_win_verbatim_str(r"\\?\UNC\server\share\nox"),
            r"\\server\share\nox"
        );
        assert_eq!(
            strip_win_verbatim_str(r"C:\nox\app\resources"),
            r"C:\nox\app\resources"
        );
        assert_eq!(strip_win_verbatim_str("/opt/nox/resources"), "/opt/nox/resources");
    }

    #[test]
    fn normalize_appcontainer_jvm_args_injects_flags_strips_verbatim_and_caps_32bit_stack() {
        let raw = vec![
            "-Dfile.encoding=UTF-8".to_string(),
            "-Xmx256m".to_string(),
            "-Xss8m".to_string(),
            r"-Duser.home=\\?\C:\nox\sandbox\origin".to_string(),
            "-jar".to_string(),
            r"\\?\C:\nox\app\resources\bridge\nox-ext-bridge.jar".to_string(),
            "--serve".to_string(),
        ];
        let tmp = Path::new(r"\\?\C:\nox\sandbox\origin");
        let n32 = normalize_appcontainer_jvm_args(&raw, Some(tmp), true);
        let jar_pos = n32.iter().position(|x| x == "-jar").unwrap();
        assert_eq!(n32[2], "-Xss2m");
        assert_eq!(n32[3], r"-Duser.home=C:\nox\sandbox\origin");
        assert_eq!(n32[jar_pos + 1], r"C:\nox\app\resources\bridge\nox-ext-bridge.jar");
        assert!(n32[..jar_pos].iter().any(|x| x == r"-Djava.io.tmpdir=C:\nox\sandbox\origin"));
        assert!(n32[..jar_pos].iter().any(|x| x == "-XX:-UsePerfData"));

        let n64 = normalize_appcontainer_jvm_args(&raw, Some(tmp), false);
        assert!(n64.iter().any(|x| x == "-Xss8m"));
        assert!(!n64.iter().any(|x| x == "-Xss2m"));

        // Must not duplicate when already provided
        let already = normalize_appcontainer_jvm_args(&n64, Some(tmp), false);
        assert_eq!(
            already.iter().filter(|x| x.starts_with("-Djava.io.tmpdir=")).count(),
            1
        );
        assert_eq!(already.iter().filter(|x| *x == "-XX:-UsePerfData").count(), 1);
    }
}
