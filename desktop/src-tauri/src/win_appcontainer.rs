//! Real Windows AppContainer + JobObject sandbox implementation (Fase 7).
//!
//! - Offline APK/CS3 conversion runs in `ProjectNox.ExtConvert` (0 capabilities: ZERO network,
//!   explicit RX ACLs on JRE & bridge JAR, M ACL ONLY on the scoped conversion `out_dir`).
//! - Extension worker runs in `ProjectNox.ExtWorker` (`WinCapabilityInternetClientSid` only
//!   via `CreateWellKnownSid`, RX ACLs on JRE/bridge/`ext_jars_dir`, M ACL ONLY on `origin_data_dir`).
//! - Every spawned JVM is assigned to a Win32 Job Object with `JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE`
//!   so zero orphaned child processes survive app exit or crash.

#![cfg(target_os = "windows")]

use crate::sandbox::{strip_win_verbatim, ResourcePaths};
use std::collections::HashSet;
use std::ffi::OsStr;
use std::fs::File;
use std::io::Read;
use std::os::windows::ffi::OsStrExt;
use std::os::windows::io::FromRawHandle;
use std::path::{Path, PathBuf};
use std::process::Command as StdCommand;
use std::sync::{Mutex, OnceLock};
use windows_sys::Win32::Foundation::{
    CloseHandle, GetLastError, SetHandleInformation, HANDLE, HANDLE_FLAG_INHERIT,
    INVALID_HANDLE_VALUE, S_OK, WAIT_OBJECT_0, WAIT_TIMEOUT,
};
use windows_sys::Win32::Security::Authorization::ConvertSidToStringSidW;
use windows_sys::Win32::Security::Isolation::{
    CreateAppContainerProfile, DeriveAppContainerSidFromAppContainerName,
};
use windows_sys::Win32::Security::{
    CreateWellKnownSid, WinCapabilityInternetClientSid, SECURITY_ATTRIBUTES,
    SECURITY_CAPABILITIES, SID_AND_ATTRIBUTES,
};
use windows_sys::Win32::System::JobObjects::{
    AssignProcessToJobObject, CreateJobObjectW, JobObjectExtendedLimitInformation,
    SetInformationJobObject, JOBOBJECT_EXTENDED_LIMIT_INFORMATION,
    JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE,
};
use windows_sys::Win32::System::Pipes::CreatePipe;
use windows_sys::Win32::System::Threading::{
    CreateProcessW, DeleteProcThreadAttributeList, GetExitCodeProcess,
    InitializeProcThreadAttributeList, TerminateProcess, UpdateProcThreadAttribute,
    WaitForSingleObject, CREATE_NO_WINDOW, EXTENDED_STARTUPINFO_PRESENT,
    PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES, PROCESS_INFORMATION, STARTF_USESTDHANDLES,
    STARTUPINFOEXW,
};

const SECURITY_MAX_SID_SIZE: usize = 68;
const INFINITE: u32 = 0xFFFF_FFFF;

fn wide_null(s: &str) -> Vec<u16> {
    OsStr::new(s).encode_wide().chain(std::iter::once(0)).collect()
}

pub fn ensure_appcontainer_profile(
    profile_name: &str,
    display_name: &str,
) -> Result<(*mut core::ffi::c_void, String), String> {
    unsafe {
        let wname = wide_null(profile_name);
        let wdisp = wide_null(display_name);
        let wdesc = wide_null("Project Nox isolated extension sandbox");
        let mut sid: *mut core::ffi::c_void = std::ptr::null_mut();
        let hr = CreateAppContainerProfile(
            wname.as_ptr(),
            wdisp.as_ptr(),
            wdesc.as_ptr(),
            std::ptr::null(),
            0,
            &mut sid,
        );
        if hr != S_OK || sid.is_null() {
            let hr2 = DeriveAppContainerSidFromAppContainerName(wname.as_ptr(), &mut sid);
            if hr2 != S_OK || sid.is_null() {
                return Err(format!(
                    "AppContainer indisponível (hr=0x{hr:08x}, derive=0x{hr2:08x}, err={})",
                    GetLastError()
                ));
            }
        }
        let mut sid_str_ptr: *mut u16 = std::ptr::null_mut();
        if ConvertSidToStringSidW(sid, &mut sid_str_ptr) == 0 || sid_str_ptr.is_null() {
            return Err("Falha convertendo SID do AppContainer".into());
        }
        let mut len = 0usize;
        while *sid_str_ptr.add(len) != 0 {
            len += 1;
        }
        let slice = std::slice::from_raw_parts(sid_str_ptr, len);
        let sid_string = String::from_utf16_lossy(slice);
        windows_sys::Win32::Foundation::LocalFree(sid_str_ptr as _);
        Ok((sid, sid_string))
    }
}

fn ro_acl_cache() -> &'static Mutex<HashSet<(PathBuf, String, bool)>> {
    static CACHE: OnceLock<Mutex<HashSet<(PathBuf, String, bool)>>> = OnceLock::new();
    CACHE.get_or_init(|| Mutex::new(HashSet::new()))
}

pub fn grant_dir_acl(path: &Path, sid_string: &str, read_write: bool) -> Result<(), String> {
    let clean_path = strip_win_verbatim(path);
    if !clean_path.exists() {
        std::fs::create_dir_all(&clean_path)
            .map_err(|e| format!("Erro criando dir ACL {}: {e}", clean_path.display()))?;
    }
    let cache_key = (clean_path.clone(), sid_string.to_string(), read_write);
    let is_static_ro = !read_write && {
        let lower = clean_path.to_string_lossy().to_ascii_lowercase();
        lower.ends_with(r"\jre") || lower.ends_with(r"\bridge")
    };
    if is_static_ro {
        if let Ok(guard) = ro_acl_cache().lock() {
            if guard.contains(&cache_key) {
                return Ok(());
            }
        }
    }
    let perm = if read_write { "(OI)(CI)M" } else { "(OI)(CI)RX" };
    let grant_arg = format!("*{sid_string}:{perm}");
    let out = {
        let mut c = StdCommand::new("icacls");
        #[cfg(target_os = "windows")]
        {
            use std::os::windows::process::CommandExt;
            c.creation_flags(CREATE_NO_WINDOW);
        }
        c.arg(&clean_path)
            .arg("/grant")
            .arg(grant_arg)
            .arg("/T")
            .arg("/C")
            .arg("/Q")
            .output()
            .map_err(|e| format!("Erro executando icacls: {e}"))?
    };
    if !out.status.success() {
        return Err(format!(
            "icacls falhou em {}: {}",
            clean_path.display(),
            String::from_utf8_lossy(&out.stderr).trim()
        ));
    }
    if is_static_ro {
        if let Ok(mut guard) = ro_acl_cache().lock() {
            guard.insert(cache_key);
        }
    }
    Ok(())
}

pub struct AppContainerProcess {
    pub pid: u32,
    pub process_handle: HANDLE,
    pub job_handle: HANDLE,
    pub stdin: Option<File>,
    pub stdout: Option<File>,
    pub stderr: Option<File>,
}

unsafe impl Send for AppContainerProcess {}

impl AppContainerProcess {
    pub fn is_alive(&self) -> bool {
        if self.process_handle.is_null() || self.process_handle == INVALID_HANDLE_VALUE {
            return false;
        }
        unsafe { WaitForSingleObject(self.process_handle, 0) == WAIT_TIMEOUT }
    }

    pub fn try_exit_code(&self) -> Option<u32> {
        if self.process_handle.is_null() || self.process_handle == INVALID_HANDLE_VALUE {
            return None;
        }
        unsafe {
            if WaitForSingleObject(self.process_handle, 0) == WAIT_OBJECT_0 {
                let mut code: u32 = 1;
                if GetExitCodeProcess(self.process_handle, &mut code) != 0 {
                    return Some(code);
                }
            }
        }
        None
    }

    pub fn kill(&mut self) {
        if !self.process_handle.is_null() && self.process_handle != INVALID_HANDLE_VALUE {
            unsafe {
                TerminateProcess(self.process_handle, 1);
            }
        }
    }

    pub fn wait_exit_code(&self, timeout_ms: u32) -> Result<u32, String> {
        unsafe {
            let w = WaitForSingleObject(self.process_handle, timeout_ms);
            if w == WAIT_TIMEOUT {
                TerminateProcess(self.process_handle, 1);
                return Err("Processo AppContainer excedeu o tempo limite".into());
            }
            let mut code: u32 = 1;
            GetExitCodeProcess(self.process_handle, &mut code);
            Ok(code)
        }
    }
}

impl Drop for AppContainerProcess {
    fn drop(&mut self) {
        unsafe {
            if !self.process_handle.is_null() && self.process_handle != INVALID_HANDLE_VALUE {
                CloseHandle(self.process_handle);
            }
            if !self.job_handle.is_null() && self.job_handle != INVALID_HANDLE_VALUE {
                CloseHandle(self.job_handle);
            }
        }
    }
}

fn quote_win_arg(arg: &str) -> String {
    if !arg.contains(' ') && !arg.contains('\t') && !arg.contains('"') && !arg.is_empty() {
        return arg.to_string();
    }
    let mut out = String::from("\"");
    let mut bs = 0usize;
    for ch in arg.chars() {
        if ch == '\\' {
            bs += 1;
        } else if ch == '"' {
            out.push_str(&"\\".repeat(bs * 2 + 1));
            out.push('"');
            bs = 0;
        } else {
            out.push_str(&"\\".repeat(bs));
            out.push(ch);
            bs = 0;
        }
    }
    out.push_str(&"\\".repeat(bs * 2));
    out.push('"');
    out
}

pub fn spawn_jvm_in_appcontainer(
    profile_name: &str,
    display_name: &str,
    allow_internet: bool,
    ro_dirs: &[&Path],
    rw_dirs: &[&Path],
    exe: &Path,
    args: &[String],
) -> Result<AppContainerProcess, String> {
    let (pkg_sid, sid_str) = ensure_appcontainer_profile(profile_name, display_name)?;
    let clean_exe = strip_win_verbatim(exe);
    let clean_ro: Vec<PathBuf> = ro_dirs.iter().map(|d| strip_win_verbatim(d)).collect();
    let clean_rw: Vec<PathBuf> = rw_dirs.iter().map(|d| strip_win_verbatim(d)).collect();
    for d in &clean_ro {
        if let Err(e) = grant_dir_acl(d, &sid_str, false) {
            eprintln!("[NOX] aviso icacls RO em {}: {e}", d.display());
        }
    }
    for d in &clean_rw {
        grant_dir_acl(d, &sid_str, true)?;
    }

    unsafe {
        // Exact S-1-15-3-1 capability via CreateWellKnownSid (no FreeSid needed; stack buffer).
        let mut cap_buf = [0u8; SECURITY_MAX_SID_SIZE];
        let mut cap_arr: Vec<SID_AND_ATTRIBUTES> = Vec::new();
        if allow_internet {
            let mut cb = SECURITY_MAX_SID_SIZE as u32;
            let ok = CreateWellKnownSid(
                WinCapabilityInternetClientSid,
                std::ptr::null_mut(),
                cap_buf.as_mut_ptr() as *mut _,
                &mut cb,
            );
            if ok == 0 {
                return Err(format!("CreateWellKnownSid(internetClient) falhou: {}", GetLastError()));
            }
            cap_arr.push(SID_AND_ATTRIBUTES {
                Sid: cap_buf.as_mut_ptr() as *mut _,
                Attributes: 0x0000_0004, // SE_GROUP_ENABLED
            });
        }

        let sec_caps = SECURITY_CAPABILITIES {
            AppContainerSid: pkg_sid,
            Capabilities: if cap_arr.is_empty() {
                std::ptr::null_mut()
            } else {
                cap_arr.as_mut_ptr()
            },
            CapabilityCount: cap_arr.len() as u32,
            Reserved: 0,
        };

        let sa = SECURITY_ATTRIBUTES {
            nLength: std::mem::size_of::<SECURITY_ATTRIBUTES>() as u32,
            lpSecurityDescriptor: std::ptr::null_mut(),
            bInheritHandle: 1,
        };
        let (mut in_r, mut in_w) = (std::ptr::null_mut(), std::ptr::null_mut());
        let (mut out_r, mut out_w) = (std::ptr::null_mut(), std::ptr::null_mut());
        let (mut err_r, mut err_w) = (std::ptr::null_mut(), std::ptr::null_mut());
        if CreatePipe(&mut in_r, &mut in_w, &sa, 0) == 0
            || CreatePipe(&mut out_r, &mut out_w, &sa, 0) == 0
            || CreatePipe(&mut err_r, &mut err_w, &sa, 0) == 0
        {
            return Err(format!("CreatePipe falhou: {}", GetLastError()));
        }
        SetHandleInformation(in_w, HANDLE_FLAG_INHERIT, 0);
        SetHandleInformation(out_r, HANDLE_FLAG_INHERIT, 0);
        SetHandleInformation(err_r, HANDLE_FLAG_INHERIT, 0);

        let mut attr_size = 0usize;
        InitializeProcThreadAttributeList(std::ptr::null_mut(), 1, 0, &mut attr_size);
        let mut attr_buf = vec![0u8; attr_size.max(64)];
        let attr_list = attr_buf.as_mut_ptr() as *mut _;
        if InitializeProcThreadAttributeList(attr_list, 1, 0, &mut attr_size) == 0 {
            return Err(format!("InitializeProcThreadAttributeList falhou: {}", GetLastError()));
        }
        if UpdateProcThreadAttribute(
            attr_list,
            0,
            PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES as usize,
            (&sec_caps as *const SECURITY_CAPABILITIES) as *const _,
            std::mem::size_of::<SECURITY_CAPABILITIES>(),
            std::ptr::null_mut(),
            std::ptr::null_mut(),
        ) == 0
        {
            DeleteProcThreadAttributeList(attr_list);
            return Err(format!("UpdateProcThreadAttribute falhou: {}", GetLastError()));
        }

        let mut si: STARTUPINFOEXW = std::mem::zeroed();
        si.StartupInfo.cb = std::mem::size_of::<STARTUPINFOEXW>() as u32;
        si.StartupInfo.dwFlags = STARTF_USESTDHANDLES;
        si.StartupInfo.hStdInput = in_r;
        si.StartupInfo.hStdOutput = out_w;
        si.StartupInfo.hStdError = err_w;
        si.lpAttributeList = attr_list;

        let eff_args = crate::sandbox::normalize_appcontainer_jvm_args(
            args,
            clean_rw.first().map(|p| p.as_path()),
            cfg!(target_pointer_width = "32"),
        );
        let mut cmdline = quote_win_arg(&clean_exe.to_string_lossy());
        for a in &eff_args {
            cmdline.push(' ');
            cmdline.push_str(&quote_win_arg(a));
        }
        let mut wcmd = wide_null(&cmdline);
        let cwd_w: Option<Vec<u16>> = clean_rw.first().map(|d| wide_null(&d.to_string_lossy()));
        let cwd_ptr = cwd_w
            .as_ref()
            .map(|v| v.as_ptr())
            .unwrap_or(std::ptr::null());
        let mut pi: PROCESS_INFORMATION = std::mem::zeroed();
        let created = CreateProcessW(
            std::ptr::null(),
            wcmd.as_mut_ptr(),
            std::ptr::null(),
            std::ptr::null(),
            1,
            EXTENDED_STARTUPINFO_PRESENT | CREATE_NO_WINDOW,
            std::ptr::null(),
            cwd_ptr,
            &si.StartupInfo,
            &mut pi,
        );
        DeleteProcThreadAttributeList(attr_list);
        CloseHandle(in_r);
        CloseHandle(out_w);
        CloseHandle(err_w);
        if created == 0 {
            let err = GetLastError();
            CloseHandle(in_w);
            CloseHandle(out_r);
            CloseHandle(err_r);
            return Err(format!("CreateProcessW em AppContainer falhou (err={err})"));
        }
        eprintln!(
            "[NOX-AC] spawn pid={} profile={} exe={} cwd={}",
            pi.dwProcessId,
            profile_name,
            clean_exe.display(),
            clean_rw
                .first()
                .map(|p| p.display().to_string())
                .unwrap_or_default()
        );

        let job = CreateJobObjectW(std::ptr::null(), std::ptr::null());
        if !job.is_null() && job != INVALID_HANDLE_VALUE {
            let mut info: JOBOBJECT_EXTENDED_LIMIT_INFORMATION = std::mem::zeroed();
            info.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
            SetInformationJobObject(
                job,
                JobObjectExtendedLimitInformation,
                (&info as *const JOBOBJECT_EXTENDED_LIMIT_INFORMATION) as *const _,
                std::mem::size_of::<JOBOBJECT_EXTENDED_LIMIT_INFORMATION>() as u32,
            );
            AssignProcessToJobObject(job, pi.hProcess);
        }
        CloseHandle(pi.hThread);

        Ok(AppContainerProcess {
            pid: pi.dwProcessId,
            process_handle: pi.hProcess,
            job_handle: job,
            stdin: Some(File::from_raw_handle(in_w as _)),
            stdout: Some(File::from_raw_handle(out_r as _)),
            stderr: Some(File::from_raw_handle(err_r as _)),
        })
    }
}

/// Runs APK/CS3 -> JAR conversion strictly offline inside `ProjectNox.ExtConvert` AppContainer.
pub fn run_convert_in_appcontainer(
    res: &ResourcePaths,
    apk_path: &Path,
    out_dir: &Path,
    out_jar_name: &str,
    out_meta_name: &str,
) -> Result<(), String> {
    let clean_out_dir = strip_win_verbatim(out_dir);
    let clean_bridge_jar = strip_win_verbatim(&res.bridge_jar);
    let clean_jre_dir = strip_win_verbatim(&res.jre_dir);
    let clean_bridge_dir = strip_win_verbatim(&res.bridge_dir);
    let clean_jre_java = strip_win_verbatim(&res.jre_java);
    std::fs::create_dir_all(&clean_out_dir).map_err(|e| format!("Erro criando dir conversão: {e}"))?;
    let nonce = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let staged_apk = clean_out_dir.join(format!("_input_{}_{nonce}.apk", std::process::id()));
    std::fs::copy(apk_path, &staged_apk).map_err(|e| format!("Erro copiando APK para sandbox: {e}"))?;
    let out_jar = clean_out_dir.join(out_jar_name);
    let out_meta = clean_out_dir.join(out_meta_name);
    let tmp_arg = format!("-Djava.io.tmpdir={}", clean_out_dir.display());
    let xmx_arg = if cfg!(target_pointer_width = "64") {
        "-Xmx1024m"
    } else {
        "-Xmx512m"
    };
    let args = vec![
        "-Dfile.encoding=UTF-8".into(),
        xmx_arg.into(),
        tmp_arg,
        "-jar".into(),
        clean_bridge_jar.to_string_lossy().into_owned(),
        "--convert".into(),
        staged_apk.to_string_lossy().into_owned(),
        out_jar.to_string_lossy().into_owned(),
        out_meta.to_string_lossy().into_owned(),
    ];
    let mut proc = spawn_jvm_in_appcontainer(
        "ProjectNox.ExtConvert",
        "Project Nox Extension Converter",
        false,
        &[clean_jre_dir.as_path(), clean_bridge_dir.as_path()],
        &[clean_out_dir.as_path()],
        &clean_jre_java,
        &args,
    )?;
    let mut stderr_buf = Vec::new();
    if let Some(mut se) = proc.stderr.take() {
        let _ = se.read_to_end(&mut stderr_buf);
    }
    let code = proc.wait_exit_code(120_000.min(INFINITE));
    let _ = std::fs::remove_file(&staged_apk);
    match code {
        Ok(0) => Ok(()),
        Ok(c) => Err(format!(
            "Conversão AppContainer falhou (exit {c}): {}",
            String::from_utf8_lossy(&stderr_buf).chars().take(320).collect::<String>()
        )),
        Err(e) => Err(e),
    }
}

pub fn probe_appcontainer() -> Result<String, String> {
    let (_sid, sid_str) =
        ensure_appcontainer_profile("ProjectNox.ExtConvert", "Project Nox Extension Converter")?;
    Ok(format!("AppContainer ativo + JobObject KILL_ON_JOB_CLOSE (SID {sid_str})"))
}
