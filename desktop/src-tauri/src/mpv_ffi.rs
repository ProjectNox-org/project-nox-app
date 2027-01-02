//! Native embedded `libmpv` FFI integration (`client.h` + `render.h` software rendering API)
//! loaded dynamically via `libloading` so:
//! - On Linux AppImage: loads bundled `$APPDIR/usr/lib/mpv/libmpv.so.2` first (zero host `mpv` needed!).
//! - On Linux Flatpak: loads bundled `/app/lib/mpv/libmpv.so.2`.
//! - On Windows: loads bundled `libmpv-2.dll` beside `project-nox-desktop.exe`.
//! - Forces `LC_NUMERIC=C` on Unix so `mpv_create()` never returns NULL under `pt_BR.UTF-8`/`en_CA.UTF-8`.
//! - Tracks `frame_seq` so `mpv_get_frame(last_seq)` skips copying unchanged frames across IPC.

use libloading::Library;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

// Opaque C handles
#[repr(C)]
struct MpvHandle(c_void);
#[repr(C)]
struct MpvRenderContext(c_void);

#[repr(C)]
struct MpvRenderParam {
    param_type: c_int,
    data: *mut c_void,
}

const MPV_FORMAT_STRING: c_int = 1;
const MPV_FORMAT_FLAG: c_int = 3;
const MPV_FORMAT_INT64: c_int = 4;
const MPV_FORMAT_DOUBLE: c_int = 5;

const MPV_RENDER_PARAM_API_TYPE: c_int = 1;
const MPV_RENDER_PARAM_OPENGL_INIT_PARAMS: c_int = 2;
const MPV_RENDER_PARAM_OPENGL_FBO: c_int = 3;
const MPV_RENDER_PARAM_FLIP_Y: c_int = 4;
const MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME: c_int = 12;
const MPV_RENDER_PARAM_SW_SIZE: c_int = 17;
const MPV_RENDER_PARAM_SW_FORMAT: c_int = 18;
const MPV_RENDER_PARAM_SW_STRIDE: c_int = 19;
const MPV_RENDER_PARAM_SW_POINTER: c_int = 20;

#[repr(C)]
struct MpvOpenGlInitParams {
    get_proc_address: Option<unsafe extern "C" fn(*mut c_void, *const c_char) -> *mut c_void>,
    get_proc_address_ctx: *mut c_void,
    /// Mandatory 3rd C field in `<mpv/render_gl.h>` (`const char *extra_exts`, offset 0x10).
    /// Omitting it caused `libmpv.so.2` to read adjacent stack bytes as a pointer and SIGSEGV
    /// inside `strlen`/`ta_strdup` during `mpv_render_context_create()` (R9 Adendo 01 PID 2852413).
    extra_exts: *const c_char,
}

#[repr(C)]
struct MpvOpenGlFbo {
    fbo: c_int,
    w: c_int,
    h: c_int,
    internal_format: c_int,
}

const DEFAULT_FRAME_W: usize = 1280;
const DEFAULT_FRAME_H: usize = 720;

type FnCreate = unsafe extern "C" fn() -> *mut MpvHandle;
type FnInitialize = unsafe extern "C" fn(*mut MpvHandle) -> c_int;
type FnTerminateDestroy = unsafe extern "C" fn(*mut MpvHandle);
type FnSetOptionString = unsafe extern "C" fn(*mut MpvHandle, *const c_char, *const c_char) -> c_int;
type FnCommand = unsafe extern "C" fn(*mut MpvHandle, *mut *const c_char) -> c_int;
type FnGetProperty = unsafe extern "C" fn(*mut MpvHandle, *const c_char, c_int, *mut c_void) -> c_int;
type FnSetPropertyString = unsafe extern "C" fn(*mut MpvHandle, *const c_char, *const c_char) -> c_int;
type FnFree = unsafe extern "C" fn(*mut c_void);
type FnRenderCreate =
    unsafe extern "C" fn(*mut *mut MpvRenderContext, *mut MpvHandle, *mut MpvRenderParam) -> c_int;
type FnRenderFree = unsafe extern "C" fn(*mut MpvRenderContext);
type FnRender = unsafe extern "C" fn(*mut MpvRenderContext, *mut MpvRenderParam) -> c_int;
type FnWaitEvent = unsafe extern "C" fn(*mut MpvHandle, f64) -> *mut MpvEvent;
type FnRequestLogMessages = unsafe extern "C" fn(*mut MpvHandle, *const c_char) -> c_int;

#[repr(C)]
struct MpvEvent {
    event_id: c_int,
    error: c_int,
    reply_userdata: u64,
    data: *mut c_void,
}

#[repr(C)]
struct MpvEventLogMessage {
    prefix: *const c_char,
    level: *const c_char,
    text: *const c_char,
    log_level: c_int,
}

#[repr(C)]
struct MpvEventEndFile {
    reason: c_int,
    error: c_int,
}

const MPV_EVENT_NONE: c_int = 0;
const MPV_EVENT_LOG_MESSAGE: c_int = 2;
const MPV_EVENT_END_FILE: c_int = 7;
const MPV_END_FILE_REASON_ERROR: c_int = 4;

fn find_bundled_cacert() -> Option<PathBuf> {
    if let Ok(exe) = std::env::current_exe() {
        if let Some(dir) = exe.parent() {
            for rel in [
                "resources/certs/cacert.pem",
                "certs/cacert.pem",
                "../share/project-nox-desktop/resources/certs/cacert.pem",
            ] {
                let p = dir.join(rel);
                if p.is_file() {
                    return Some(p);
                }
            }
        }
    }
    None
}

const DEFAULT_HTTP_USER_AGENT: &str =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

const BASE_DEMUXER_LAVF_O: &str = "reconnect=1,reconnect_streamed=1,reconnect_delay_max=2";
const REMOTE_HLS_DEMUXER_LAVF_O: &str = "reconnect=1,reconnect_streamed=1,reconnect_delay_max=2,protocol_whitelist=%30%http,https,tls,tcp,crypto,data,allowed_extensions=ALL,allowed_segment_extensions=ALL,extension_picky=0,http_persistent=0";

/// Returns FFmpeg `demuxer-lavf-o` scoped so disguised CDN HLS segments (`.js`, `.jpg`,
/// `.woff2`, `.webp`) work for remote HTTP(S) streams without weakening local-file checks
/// or adding the `file` protocol to remote playlists.
pub(crate) fn build_demuxer_lavf_o(source: &str) -> &'static str {
    let low = source.trim().to_ascii_lowercase();
    if low.starts_with("http://") || low.starts_with("https://") {
        REMOTE_HLS_DEMUXER_LAVF_O
    } else {
        BASE_DEMUXER_LAVF_O
    }
}

/// `libmpv` aborts `mpv_create()` returning NULL if `LC_NUMERIC` is not `"C"`.
/// Called once at application startup AND right before `mpv_create()`.
#[cfg(unix)]
pub fn ensure_c_numeric_locale() {
    unsafe {
        libc::setlocale(libc::LC_NUMERIC, b"C\0".as_ptr() as *const c_char);
    }
}

#[cfg(not(unix))]
pub fn ensure_c_numeric_locale() {}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrackInfo {
    pub id: i64,
    pub title: String,
    pub lang: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ChapterInfo {
    pub title: String,
    pub time_sec: f64,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EmbeddedPlayerStatus {
    pub embedded_available: bool,
    pub backend_name: String,
    pub playing: bool,
    pub paused: bool,
    pub title: String,
    pub position_sec: f64,
    pub duration_sec: f64,
    pub volume: f64,
    pub muted: bool,
    pub speed: f64,
    pub hwdec_current: String,
    pub gpu_renderer: String,
    pub width: usize,
    pub height: usize,
    pub frame_seq: u64,
    pub audio_tracks: Vec<TrackInfo>,
    pub subtitle_tracks: Vec<TrackInfo>,
    pub active_audio: i64,
    pub active_sub: i64,
    pub chapters: Vec<ChapterInfo>,
    pub active_chapter: i64,
    pub video_codec: String,
    pub audio_codec: String,
    pub fps: f64,
    pub cache_duration_sec: f64,
    pub dropped_frames: i64,
    pub video_width: i64,
    pub video_height: i64,
    pub brightness: i64,
    pub contrast: i64,
    pub saturation: i64,
    pub gamma: i64,
    pub hue: i64,
    pub audio_delay: f64,
    pub sub_secondary_delay: f64,
    pub active_secondary_sub: i64,
    pub last_screenshot_path: Option<String>,
    pub error: Option<String>,
    pub t_loadfile_ms: u64,
    pub t_first_frame_ms: u64,
}

impl Default for EmbeddedPlayerStatus {
    fn default() -> Self {
        Self {
            embedded_available: false,
            backend_name: "libmpv".into(),
            playing: false,
            paused: true,
            title: String::new(),
            position_sec: 0.0,
            duration_sec: 0.0,
            volume: 100.0,
            muted: false,
            speed: 1.0,
            hwdec_current: "auto".into(),
            gpu_renderer: String::new(),
            width: 0,
            height: 0,
            frame_seq: 0,
            audio_tracks: vec![],
            subtitle_tracks: vec![],
            active_audio: -1,
            active_sub: -1,
            chapters: vec![],
            active_chapter: -1,
            video_codec: String::new(),
            audio_codec: String::new(),
            fps: 0.0,
            cache_duration_sec: 0.0,
            dropped_frames: 0,
            video_width: 0,
            video_height: 0,
            brightness: 0,
            contrast: 0,
            saturation: 0,
            gamma: 0,
            hue: 0,
            audio_delay: 0.0,
            sub_secondary_delay: 0.0,
            active_secondary_sub: -1,
            last_screenshot_path: None,
            error: None,
            t_loadfile_ms: 0,
            t_first_frame_ms: 0,
        }
    }
}

pub struct FrameBuffer {
    pub seq: u64,
    pub width: usize,
    pub height: usize,
    pub rgba: Vec<u8>,
}

struct MpvRuntime {
    _lib: Library,
    ctx: *mut MpvHandle,
    fn_terminate: FnTerminateDestroy,
    fn_command: FnCommand,
    fn_get_prop: FnGetProperty,
    fn_set_prop_str: FnSetPropertyString,
    fn_free: FnFree,
    render_stop: Arc<AtomicBool>,
    render_wake: Arc<(Mutex<()>, std::sync::Condvar)>,
    render_thread: Mutex<Option<std::thread::JoinHandle<()>>>,
    title: Mutex<String>,
    playing: Arc<AtomicBool>,
    render_api: String,
}

unsafe impl Send for MpvRuntime {}
// Safe because `mpv_render_context` is created, rendered, and freed exclusively on the
// dedicated persistent render thread owned by `MpvRuntime`, control calls run serialized
// under `runtime` mutex, and `Drop` joins the render thread strictly before calling
// `mpv_terminate_destroy(ctx)` and dropping `_lib`.
unsafe impl Sync for MpvRuntime {}

impl Drop for MpvRuntime {
    fn drop(&mut self) {
        self.render_stop.store(true, Ordering::SeqCst);
        self.playing.store(false, Ordering::SeqCst);
        self.render_wake.1.notify_all();
        if let Ok(mut g) = self.render_thread.lock() {
            if let Some(h) = g.take() {
                let _ = h.join();
            }
        }
        unsafe {
            if !self.ctx.is_null() {
                (self.fn_terminate)(self.ctx);
                self.ctx = std::ptr::null_mut();
            }
        }
    }
}

#[cfg(target_os = "linux")]
struct GlProcLookup {
    egl_get_proc: unsafe extern "C" fn(*const c_char) -> *mut c_void,
    gl_lib: Library,
}

#[cfg(target_os = "linux")]
unsafe extern "C" fn egl_get_proc_cb(ctx: *mut c_void, name: *const c_char) -> *mut c_void {
    if ctx.is_null() || name.is_null() {
        return std::ptr::null_mut();
    }
    let lookup = &*(ctx as *const GlProcLookup);
    let p = (lookup.egl_get_proc)(name);
    if !p.is_null() {
        return p;
    }
    let b: &[u8] = CStr::from_ptr(name).to_bytes_with_nul();
    if let Ok(sym) = lookup.gl_lib.get::<*mut c_void>(b) {
        return *sym;
    }
    std::ptr::null_mut()
}

#[cfg(target_os = "linux")]
struct EglOffscreenGl {
    _egl_lib: Library,
    gl_lookup: Box<GlProcLookup>,
    display: *mut c_void,
    surface: *mut c_void,
    context: *mut c_void,
    fbo: u32,
    tex: u32,
    tex_w: usize,
    tex_h: usize,
    renderer: String,
    fn_make_current: unsafe extern "C" fn(*mut c_void, *mut c_void, *mut c_void, *mut c_void) -> u32,
    fn_destroy_context: unsafe extern "C" fn(*mut c_void, *mut c_void) -> u32,
    fn_destroy_surface: unsafe extern "C" fn(*mut c_void, *mut c_void) -> u32,
    fn_terminate: unsafe extern "C" fn(*mut c_void) -> u32,
    gl_gen_framebuffers: unsafe extern "C" fn(c_int, *mut u32),
    gl_bind_framebuffer: unsafe extern "C" fn(u32, u32),
    gl_delete_framebuffers: unsafe extern "C" fn(c_int, *const u32),
    gl_gen_textures: unsafe extern "C" fn(c_int, *mut u32),
    gl_bind_texture: unsafe extern "C" fn(u32, u32),
    gl_delete_textures: unsafe extern "C" fn(c_int, *const u32),
    gl_tex_param_i: unsafe extern "C" fn(u32, u32, c_int),
    gl_tex_image_2d: unsafe extern "C" fn(u32, c_int, c_int, c_int, c_int, c_int, u32, u32, *const c_void),
    gl_framebuffer_texture_2d: unsafe extern "C" fn(u32, u32, u32, u32, c_int),
    gl_check_fb_status: unsafe extern "C" fn(u32) -> u32,
    gl_pixel_store_i: unsafe extern "C" fn(u32, c_int),
    gl_read_pixels: unsafe extern "C" fn(c_int, c_int, c_int, c_int, u32, u32, *mut c_void),
    pbo_ids: [u32; 2],
    pbo_idx: usize,
    pbo_bytes: usize,
    pbo_primed: bool,
    gl_gen_buffers: Option<unsafe extern "C" fn(c_int, *mut u32)>,
    gl_bind_buffer: Option<unsafe extern "C" fn(u32, u32)>,
    gl_buffer_data: Option<unsafe extern "C" fn(u32, isize, *const c_void, u32)>,
    gl_map_buffer_range: Option<unsafe extern "C" fn(u32, isize, isize, u32) -> *mut c_void>,
    gl_unmap_buffer: Option<unsafe extern "C" fn(u32) -> u8>,
    gl_delete_buffers: Option<unsafe extern "C" fn(c_int, *const u32)>,
}

#[cfg(target_os = "linux")]
impl EglOffscreenGl {
    unsafe fn load_sym(lookup: &GlProcLookup, name: &[u8]) -> Result<*mut c_void, String> {
        let p = (lookup.egl_get_proc)(name.as_ptr() as *const c_char);
        if !p.is_null() {
            return Ok(p);
        }
        if let Ok(sym) = lookup.gl_lib.get::<*mut c_void>(name) {
            let raw: *mut c_void = *sym;
            if !raw.is_null() {
                return Ok(raw);
            }
        }
        Err(format!(
            "GL symbol missing: {}",
            String::from_utf8_lossy(name).trim_end_matches('\0')
        ))
    }

    unsafe fn try_new(init_w: usize, init_h: usize) -> Result<Self, String> {
        const EGL_PLATFORM_SURFACELESS_MESA: u32 = 0x31DD;
        const EGL_OPENGL_API: u32 = 0x30A2;
        const EGL_OPENGL_ES_API: u32 = 0x30A0;
        const EGL_SURFACE_TYPE: c_int = 0x3033;
        const EGL_PBUFFER_BIT: c_int = 0x0001;
        const EGL_RENDERABLE_TYPE: c_int = 0x3040;
        const EGL_OPENGL_BIT: c_int = 0x0008;
        const EGL_OPENGL_ES3_BIT: c_int = 0x0040;
        const EGL_RED_SIZE: c_int = 0x3024;
        const EGL_GREEN_SIZE: c_int = 0x3023;
        const EGL_BLUE_SIZE: c_int = 0x3022;
        const EGL_ALPHA_SIZE: c_int = 0x3021;
        const EGL_WIDTH: c_int = 0x3057;
        const EGL_HEIGHT: c_int = 0x3056;
        const EGL_NONE: c_int = 0x3038;
        const EGL_CONTEXT_MAJOR_VERSION: c_int = 0x3098;
        const EGL_CONTEXT_MINOR_VERSION: c_int = 0x30FB;
        const EGL_CONTEXT_OPENGL_PROFILE_MASK: c_int = 0x30FD;
        const EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT: c_int = 0x00000001;

        // NixOS driver discovery: expose /run/opengl-driver/lib/dri when unset.
        if Path::new("/run/opengl-driver/lib/dri").is_dir() {
            if std::env::var_os("LIBVA_DRIVERS_PATH").is_none() {
                std::env::set_var("LIBVA_DRIVERS_PATH", "/run/opengl-driver/lib/dri");
            }
            if std::env::var_os("LIBGL_DRIVERS_PATH").is_none() {
                std::env::set_var("LIBGL_DRIVERS_PATH", "/run/opengl-driver/lib/dri");
            }
        }
        let open_gl_lib = |soname: &str| -> Result<Library, String> {
            match Library::new(soname) {
                Ok(lib) => Ok(lib),
                Err(first_err) => {
                    let nix_path = format!("/run/opengl-driver/lib/{soname}");
                    if Path::new(&nix_path).exists() {
                        Library::new(&nix_path).map_err(|e| format!("{soname}: {first_err}; {nix_path}: {e}"))
                    } else {
                        Err(format!("{soname}: {first_err}"))
                    }
                }
            }
        };

        let egl_lib = open_gl_lib("libEGL.so.1")?;
        let fn_get_display: unsafe extern "C" fn(*mut c_void) -> *mut c_void =
            *egl_lib.get(b"eglGetDisplay\0").map_err(|e| e.to_string())?;
        let fn_initialize: unsafe extern "C" fn(*mut c_void, *mut c_int, *mut c_int) -> u32 =
            *egl_lib.get(b"eglInitialize\0").map_err(|e| e.to_string())?;
        let fn_bind_api: unsafe extern "C" fn(u32) -> u32 =
            *egl_lib.get(b"eglBindAPI\0").map_err(|e| e.to_string())?;
        let fn_choose_config: unsafe extern "C" fn(*mut c_void, *const c_int, *mut *mut c_void, c_int, *mut c_int) -> u32 =
            *egl_lib.get(b"eglChooseConfig\0").map_err(|e| e.to_string())?;
        let fn_create_pbuffer: unsafe extern "C" fn(*mut c_void, *mut c_void, *const c_int) -> *mut c_void =
            *egl_lib.get(b"eglCreatePbufferSurface\0").map_err(|e| e.to_string())?;
        let fn_create_context: unsafe extern "C" fn(*mut c_void, *mut c_void, *mut c_void, *const c_int) -> *mut c_void =
            *egl_lib.get(b"eglCreateContext\0").map_err(|e| e.to_string())?;
        let fn_make_current: unsafe extern "C" fn(*mut c_void, *mut c_void, *mut c_void, *mut c_void) -> u32 =
            *egl_lib.get(b"eglMakeCurrent\0").map_err(|e| e.to_string())?;
        let fn_get_proc: unsafe extern "C" fn(*const c_char) -> *mut c_void =
            *egl_lib.get(b"eglGetProcAddress\0").map_err(|e| e.to_string())?;
        let fn_destroy_context: unsafe extern "C" fn(*mut c_void, *mut c_void) -> u32 =
            *egl_lib.get(b"eglDestroyContext\0").map_err(|e| e.to_string())?;
        let fn_destroy_surface: unsafe extern "C" fn(*mut c_void, *mut c_void) -> u32 =
            *egl_lib.get(b"eglDestroySurface\0").map_err(|e| e.to_string())?;
        let fn_terminate: unsafe extern "C" fn(*mut c_void) -> u32 =
            *egl_lib.get(b"eglTerminate\0").map_err(|e| e.to_string())?;
        let fn_get_error: unsafe extern "C" fn() -> c_int =
            *egl_lib.get(b"eglGetError\0").map_err(|e| e.to_string())?;

        // Prefer surfaceless Mesa EGL display so we never depend on a Wayland/X11 window surface.
        let mut display: *mut c_void = std::ptr::null_mut();
        let p_plat = fn_get_proc(b"eglGetPlatformDisplayEXT\0".as_ptr() as *const c_char);
        if !p_plat.is_null() {
            let fn_plat: unsafe extern "C" fn(u32, *mut c_void, *const c_int) -> *mut c_void =
                std::mem::transmute(p_plat);
            display = fn_plat(EGL_PLATFORM_SURFACELESS_MESA, std::ptr::null_mut(), std::ptr::null());
        }
        if display.is_null() {
            display = fn_get_display(std::ptr::null_mut());
        }
        if display.is_null() {
            return Err(format!("eglGetDisplay null (err=0x{:x})", fn_get_error()));
        }
        let (mut maj, mut min) = (0, 0);
        if fn_initialize(display, &mut maj, &mut min) == 0 {
            return Err(format!("eglInitialize failed (err=0x{:x})", fn_get_error()));
        }

        // Try Desktop OpenGL 3.2 Core -> Desktop GL default -> GLES 3.0
        let mut chosen_lib: Option<Library> = None;
        let mut surface: *mut c_void = std::ptr::null_mut();
        let mut context: *mut c_void = std::ptr::null_mut();

        let attempts: &[(u32, c_int, &str, &[c_int])] = &[
            (
                EGL_OPENGL_API,
                EGL_OPENGL_BIT,
                "libGL.so.1",
                &[
                    EGL_CONTEXT_MAJOR_VERSION, 3,
                    EGL_CONTEXT_MINOR_VERSION, 2,
                    EGL_CONTEXT_OPENGL_PROFILE_MASK, EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT,
                    EGL_NONE,
                ],
            ),
            (EGL_OPENGL_API, EGL_OPENGL_BIT, "libGL.so.1", &[EGL_NONE]),
            (
                EGL_OPENGL_ES_API,
                EGL_OPENGL_ES3_BIT,
                "libGLESv2.so.2",
                &[EGL_CONTEXT_MAJOR_VERSION, 3, EGL_NONE],
            ),
        ];

        for &(api, rend_bit, gl_name, ctx_attrs) in attempts {
            if fn_bind_api(api) == 0 {
                continue;
            }
            let cfg_attrs = [
                EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
                EGL_RENDERABLE_TYPE, rend_bit,
                EGL_RED_SIZE, 8,
                EGL_GREEN_SIZE, 8,
                EGL_BLUE_SIZE, 8,
                EGL_ALPHA_SIZE, 8,
                EGL_NONE,
            ];
            let mut cfg: *mut c_void = std::ptr::null_mut();
            let mut num_cfg: c_int = 0;
            if fn_choose_config(display, cfg_attrs.as_ptr(), &mut cfg, 1, &mut num_cfg) == 0
                || num_cfg < 1
                || cfg.is_null()
            {
                continue;
            }
            let Ok(gl_lib) = open_gl_lib(gl_name) else {
                continue;
            };
            let pb_attrs = [EGL_WIDTH, 16, EGL_HEIGHT, 16, EGL_NONE];
            let surf = fn_create_pbuffer(display, cfg, pb_attrs.as_ptr());
            let ctx = fn_create_context(display, cfg, std::ptr::null_mut(), ctx_attrs.as_ptr());
            if !ctx.is_null() && fn_make_current(display, surf, surf, ctx) != 0 {
                surface = surf;
                context = ctx;
                chosen_lib = Some(gl_lib);
                break;
            }
            if !ctx.is_null() {
                fn_destroy_context(display, ctx);
            }
            if !surf.is_null() {
                fn_destroy_surface(display, surf);
            }
        }

        let Some(gl_lib) = chosen_lib else {
            fn_terminate(display);
            return Err(format!("Nenhum contexto EGL/OpenGL disponível (err=0x{:x})", fn_get_error()));
        };

        let gl_lookup = Box::new(GlProcLookup {
            egl_get_proc: fn_get_proc,
            gl_lib,
        });

        let cleanup_on_err = || {
            fn_make_current(display, std::ptr::null_mut(), std::ptr::null_mut(), std::ptr::null_mut());
            fn_destroy_context(display, context);
            if !surface.is_null() {
                fn_destroy_surface(display, surface);
            }
            fn_terminate(display);
        };

        macro_rules! load_gl {
            ($name:expr, $ty:ty) => {
                match Self::load_sym(&gl_lookup, $name) {
                    Ok(p) => std::mem::transmute::<*mut c_void, $ty>(p),
                    Err(e) => {
                        cleanup_on_err();
                        return Err(e);
                    }
                }
            };
        }

        let gl_gen_framebuffers = load_gl!(b"glGenFramebuffers\0", unsafe extern "C" fn(c_int, *mut u32));
        let gl_bind_framebuffer = load_gl!(b"glBindFramebuffer\0", unsafe extern "C" fn(u32, u32));
        let gl_delete_framebuffers = load_gl!(b"glDeleteFramebuffers\0", unsafe extern "C" fn(c_int, *const u32));
        let gl_gen_textures = load_gl!(b"glGenTextures\0", unsafe extern "C" fn(c_int, *mut u32));
        let gl_bind_texture = load_gl!(b"glBindTexture\0", unsafe extern "C" fn(u32, u32));
        let gl_delete_textures = load_gl!(b"glDeleteTextures\0", unsafe extern "C" fn(c_int, *const u32));
        let gl_tex_param_i = load_gl!(b"glTexParameteri\0", unsafe extern "C" fn(u32, u32, c_int));
        let gl_tex_image_2d = load_gl!(
            b"glTexImage2D\0",
            unsafe extern "C" fn(u32, c_int, c_int, c_int, c_int, c_int, u32, u32, *const c_void)
        );
        let gl_framebuffer_texture_2d = load_gl!(
            b"glFramebufferTexture2D\0",
            unsafe extern "C" fn(u32, u32, u32, u32, c_int)
        );
        let gl_check_fb_status = load_gl!(b"glCheckFramebufferStatus\0", unsafe extern "C" fn(u32) -> u32);
        let gl_pixel_store_i = load_gl!(b"glPixelStorei\0", unsafe extern "C" fn(u32, c_int));
        let gl_read_pixels = load_gl!(
            b"glReadPixels\0",
            unsafe extern "C" fn(c_int, c_int, c_int, c_int, u32, u32, *mut c_void)
        );
        // Reject CPU rasterizers so the player falls back cleanly to SW mode (capped 720p, shaders off).
        let renderer = match Self::load_sym(&gl_lookup, b"glGetString\0") {
            Ok(sym) => {
                let gl_get_string: unsafe extern "C" fn(u32) -> *const c_char = std::mem::transmute(sym);
                let ptr = gl_get_string(0x1F01); // GL_RENDERER
                if !ptr.is_null() {
                    std::ffi::CStr::from_ptr(ptr).to_string_lossy().into_owned()
                } else {
                    String::new()
                }
            }
            Err(_) => String::new(),
        };
        let vendor = match Self::load_sym(&gl_lookup, b"glGetString\0") {
            Ok(sym) => {
                let gl_get_string: unsafe extern "C" fn(u32) -> *const c_char = std::mem::transmute(sym);
                let ptr = gl_get_string(0x1F00); // GL_VENDOR
                if !ptr.is_null() {
                    std::ffi::CStr::from_ptr(ptr).to_string_lossy().into_owned()
                } else {
                    String::new()
                }
            }
            Err(_) => String::new(),
        };
        let rend_lower = format!("{} {}", renderer, vendor).to_ascii_lowercase();
        if ["llvmpipe", "softpipe", "swrast", "lavapipe"]
            .iter()
            .any(|s| rend_lower.contains(s))
        {
            cleanup_on_err();
            return Err(format!("Rasterizador de software detectado ({renderer}); usando fallback sw"));
        }

        let mut fbo: u32 = 0;
        let mut tex: u32 = 0;
        gl_gen_framebuffers(1, &mut fbo);
        gl_gen_textures(1, &mut tex);

        // Optional async double-buffered PBOs so glReadPixels never stalls GPU command queues.
        let gl_gen_buffers: Option<unsafe extern "C" fn(c_int, *mut u32)> =
            Self::load_sym(&gl_lookup, b"glGenBuffers\0").ok().map(|p| std::mem::transmute(p));
        let gl_bind_buffer: Option<unsafe extern "C" fn(u32, u32)> =
            Self::load_sym(&gl_lookup, b"glBindBuffer\0").ok().map(|p| std::mem::transmute(p));
        let gl_buffer_data: Option<unsafe extern "C" fn(u32, isize, *const c_void, u32)> =
            Self::load_sym(&gl_lookup, b"glBufferData\0").ok().map(|p| std::mem::transmute(p));
        let gl_map_buffer_range: Option<unsafe extern "C" fn(u32, isize, isize, u32) -> *mut c_void> =
            Self::load_sym(&gl_lookup, b"glMapBufferRange\0").ok().map(|p| std::mem::transmute(p));
        let gl_unmap_buffer: Option<unsafe extern "C" fn(u32) -> u8> =
            Self::load_sym(&gl_lookup, b"glUnmapBuffer\0").ok().map(|p| std::mem::transmute(p));
        let gl_delete_buffers: Option<unsafe extern "C" fn(c_int, *const u32)> =
            Self::load_sym(&gl_lookup, b"glDeleteBuffers\0").ok().map(|p| std::mem::transmute(p));
        let mut pbo_ids = [0u32; 2];
        if let (Some(gen), Some(_), Some(_), Some(_), Some(_), Some(_)) = (
            gl_gen_buffers,
            gl_bind_buffer,
            gl_buffer_data,
            gl_map_buffer_range,
            gl_unmap_buffer,
            gl_delete_buffers,
        ) {
            gen(2, pbo_ids.as_mut_ptr());
        }

        let mut this = Self {
            _egl_lib: egl_lib,
            gl_lookup,
            display,
            surface,
            context,
            fbo,
            tex,
            tex_w: 0,
            tex_h: 0,
            renderer,
            fn_make_current,
            fn_destroy_context,
            fn_destroy_surface,
            fn_terminate,
            gl_gen_framebuffers,
            gl_bind_framebuffer,
            gl_delete_framebuffers,
            gl_gen_textures,
            gl_bind_texture,
            gl_delete_textures,
            gl_tex_param_i,
            gl_tex_image_2d,
            gl_framebuffer_texture_2d,
            gl_check_fb_status,
            gl_pixel_store_i,
            gl_read_pixels,
            pbo_ids,
            pbo_idx: 0,
            pbo_bytes: 0,
            pbo_primed: false,
            gl_gen_buffers,
            gl_bind_buffer,
            gl_buffer_data,
            gl_map_buffer_range,
            gl_unmap_buffer,
            gl_delete_buffers,
        };
        this.ensure_fbo_size(init_w.max(16), init_h.max(16))?;
        Ok(this)
    }

    unsafe fn ensure_fbo_size(&mut self, w: usize, h: usize) -> Result<(), String> {
        if self.tex_w == w && self.tex_h == h {
            return Ok(());
        }
        const GL_TEXTURE_2D: u32 = 0x0DE1;
        const GL_RGBA: u32 = 0x1908;
        const GL_RGBA8: c_int = 0x8058;
        const GL_UNSIGNED_BYTE: u32 = 0x1401;
        const GL_LINEAR: c_int = 0x2601;
        const GL_TEXTURE_MAG_FILTER: u32 = 0x2800;
        const GL_TEXTURE_MIN_FILTER: u32 = 0x2801;
        const GL_TEXTURE_WRAP_S: u32 = 0x2802;
        const GL_TEXTURE_WRAP_T: u32 = 0x2803;
        const GL_CLAMP_TO_EDGE: c_int = 0x812F;
        const GL_FRAMEBUFFER: u32 = 0x8D40;
        const GL_COLOR_ATTACHMENT0: u32 = 0x8CE0;
        const GL_FRAMEBUFFER_COMPLETE: u32 = 0x8CD5;

        (self.gl_bind_texture)(GL_TEXTURE_2D, self.tex);
        (self.gl_tex_param_i)(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        (self.gl_tex_param_i)(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        (self.gl_tex_param_i)(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        (self.gl_tex_param_i)(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        (self.gl_tex_image_2d)(
            GL_TEXTURE_2D,
            0,
            GL_RGBA8,
            w as c_int,
            h as c_int,
            0,
            GL_RGBA,
            GL_UNSIGNED_BYTE,
            std::ptr::null(),
        );
        (self.gl_bind_framebuffer)(GL_FRAMEBUFFER, self.fbo);
        (self.gl_framebuffer_texture_2d)(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, self.tex, 0);
        let status = (self.gl_check_fb_status)(GL_FRAMEBUFFER);
        (self.gl_bind_framebuffer)(GL_FRAMEBUFFER, 0);
        if status != GL_FRAMEBUFFER_COMPLETE {
            return Err(format!("FBO incompleto (status=0x{status:x})"));
        }
        self.tex_w = w;
        self.tex_h = h;
        Ok(())
    }

    unsafe fn read_fbo_rgba(&mut self, dst: &mut [u8]) -> bool {
        const GL_FRAMEBUFFER: u32 = 0x8D40;
        const GL_PACK_ALIGNMENT: u32 = 0x0D05;
        const GL_PIXEL_PACK_BUFFER: u32 = 0x88EB;
        const GL_STREAM_READ: u32 = 0x88E1;
        const GL_MAP_READ_BIT: u32 = 0x0001;
        const GL_RGBA: u32 = 0x1908;
        const GL_UNSIGNED_BYTE: u32 = 0x1401;
        let need_bytes = dst.len();
        (self.gl_bind_framebuffer)(GL_FRAMEBUFFER, self.fbo);
        (self.gl_pixel_store_i)(GL_PACK_ALIGNMENT, 1);

        if self.pbo_ids[0] != 0 && self.pbo_ids[1] != 0 {
            if let (Some(bind_b), Some(buf_data), Some(map_r), Some(unmap_b)) = (
                self.gl_bind_buffer,
                self.gl_buffer_data,
                self.gl_map_buffer_range,
                self.gl_unmap_buffer,
            ) {
                if self.pbo_bytes != need_bytes {
                    for &id in &self.pbo_ids {
                        bind_b(GL_PIXEL_PACK_BUFFER, id);
                        buf_data(GL_PIXEL_PACK_BUFFER, need_bytes as isize, std::ptr::null(), GL_STREAM_READ);
                    }
                    self.pbo_bytes = need_bytes;
                    self.pbo_primed = false;
                }
                let write_idx = self.pbo_idx;
                let read_idx = 1 - write_idx;
                bind_b(GL_PIXEL_PACK_BUFFER, self.pbo_ids[write_idx]);
                (self.gl_read_pixels)(
                    0,
                    0,
                    self.tex_w as c_int,
                    self.tex_h as c_int,
                    GL_RGBA,
                    GL_UNSIGNED_BYTE,
                    std::ptr::null_mut(),
                );
                let mut got_frame = false;
                if self.pbo_primed {
                    bind_b(GL_PIXEL_PACK_BUFFER, self.pbo_ids[read_idx]);
                    let ptr = map_r(GL_PIXEL_PACK_BUFFER, 0, need_bytes as isize, GL_MAP_READ_BIT);
                    if !ptr.is_null() {
                        std::ptr::copy_nonoverlapping(ptr as *const u8, dst.as_mut_ptr(), need_bytes);
                        unmap_b(GL_PIXEL_PACK_BUFFER);
                        got_frame = true;
                    }
                }
                bind_b(GL_PIXEL_PACK_BUFFER, 0);
                (self.gl_bind_framebuffer)(GL_FRAMEBUFFER, 0);
                self.pbo_idx = read_idx;
                self.pbo_primed = true;
                return got_frame;
            }
        }

        (self.gl_read_pixels)(
            0,
            0,
            self.tex_w as c_int,
            self.tex_h as c_int,
            GL_RGBA,
            GL_UNSIGNED_BYTE,
            dst.as_mut_ptr() as *mut c_void,
        );
        (self.gl_bind_framebuffer)(GL_FRAMEBUFFER, 0);
        true
    }

    fn init_params_ctx(&mut self) -> *mut c_void {
        (&mut *self.gl_lookup as *mut GlProcLookup) as *mut c_void
    }
}

#[cfg(target_os = "linux")]
impl Drop for EglOffscreenGl {
    fn drop(&mut self) {
        unsafe {
            if self.pbo_ids[0] != 0 || self.pbo_ids[1] != 0 {
                if let Some(del_b) = self.gl_delete_buffers {
                    del_b(2, self.pbo_ids.as_ptr());
                }
                self.pbo_ids = [0, 0];
            }
            if self.fbo != 0 {
                (self.gl_delete_framebuffers)(1, &self.fbo);
                self.fbo = 0;
            }
            if self.tex != 0 {
                (self.gl_delete_textures)(1, &self.tex);
                self.tex = 0;
            }
            (self.fn_make_current)(
                self.display,
                std::ptr::null_mut(),
                std::ptr::null_mut(),
                std::ptr::null_mut(),
            );
            if !self.context.is_null() {
                (self.fn_destroy_context)(self.display, self.context);
                self.context = std::ptr::null_mut();
            }
            if !self.surface.is_null() {
                (self.fn_destroy_surface)(self.display, self.surface);
                self.surface = std::ptr::null_mut();
            }
            if !self.display.is_null() {
                (self.fn_terminate)(self.display);
                self.display = std::ptr::null_mut();
            }
        }
    }
}

#[cfg(target_os = "linux")]
fn find_libmpv_candidates_for(appdir: Option<&Path>, exe_dir: Option<&Path>) -> Vec<PathBuf> {
    let mut out = Vec::new();
    if let Some(base) = appdir {
        if !base.as_os_str().is_empty() {
            out.push(base.join("usr/lib/mpv/libmpv.so.2"));
            out.push(base.join("usr/lib/mpv/libmpv.so.1"));
            out.push(base.join("usr/lib/mpv/libmpv.so"));
            out.push(base.join("usr/lib/libmpv.so.2"));
            out.push(base.join("usr/lib/libmpv.so"));
        }
    }
    // Flatpak & NixOS bundled/system paths
    out.push(PathBuf::from("/app/lib/mpv/libmpv.so.2"));
    out.push(PathBuf::from("/app/lib/libmpv.so.2"));
    out.push(PathBuf::from("/run/current-system/sw/lib/libmpv.so.2"));
    out.push(PathBuf::from("/run/opengl-driver/lib/libmpv.so.2"));
    if let Some(dir) = exe_dir {
        out.push(dir.join("../lib/mpv/libmpv.so.2"));
        out.push(dir.join("../lib/mpv/libmpv.so.1"));
        out.push(dir.join("../lib/mpv/libmpv.so"));
        out.push(dir.join("../lib/libmpv.so.2"));
        out.push(dir.join("../lib/libmpv.so"));
        out.push(dir.join("libmpv.so.2"));
        out.push(dir.join("libmpv.so.1"));
        out.push(dir.join("libmpv.so"));
    }
    // System fallback paths
    out.push(PathBuf::from("libmpv.so.2"));
    out.push(PathBuf::from("libmpv.so.1"));
    out.push(PathBuf::from("libmpv.so"));
    out
}

#[cfg(target_os = "windows")]
fn find_libmpv_candidates_for(_appdir: Option<&Path>, exe_dir: Option<&Path>) -> Vec<PathBuf> {
    let mut out = Vec::new();
    if let Some(dir) = exe_dir {
        out.push(dir.join("libmpv-2.dll"));
        out.push(dir.join("mpv-2.dll"));
        out.push(dir.join("libmpv.dll"));
    }
    out.push(PathBuf::from("libmpv-2.dll"));
    out.push(PathBuf::from("mpv-2.dll"));
    out
}

#[cfg(not(any(target_os = "linux", target_os = "windows")))]
fn find_libmpv_candidates_for(_appdir: Option<&Path>, _exe_dir: Option<&Path>) -> Vec<PathBuf> {
    vec![PathBuf::from("libmpv.dylib"), PathBuf::from("libmpv.so.2")]
}

fn find_libmpv_candidates() -> Vec<PathBuf> {
    let appdir = std::env::var_os("APPDIR").filter(|s| !s.is_empty()).map(PathBuf::from);
    let exe_dir = std::env::current_exe()
        .ok()
        .and_then(|exe| exe.parent().map(Path::to_path_buf));
    find_libmpv_candidates_for(appdir.as_deref(), exe_dir.as_deref())
}

fn format_candidate_errors(attempts: &[(PathBuf, bool, String)]) -> String {
    if attempts.is_empty() {
        return "libmpv não encontrada".into();
    }
    // Surface real dlopen failures on files that EXIST on disk (especially bundled .so)
    // FIRST so missing-file system fallbacks never hide the root cause.
    let mut ordered: Vec<&(PathBuf, bool, String)> = Vec::with_capacity(attempts.len());
    for entry in attempts.iter().filter(|e| e.1) {
        ordered.push(entry);
    }
    for entry in attempts.iter().filter(|e| !e.1) {
        ordered.push(entry);
    }
    ordered
        .into_iter()
        .map(|(p, _, err)| format!("{}: {err}", p.display()))
        .collect::<Vec<_>>()
        .join(" | ")
}

fn is_mpv_conf_key_allowed(raw_key: &str, allow_scripts: bool) -> bool {
    let key = raw_key.trim().trim_start_matches('-').to_ascii_lowercase();
    if key.is_empty() {
        return false;
    }
    const ALWAYS_BLOCKED: &[&str] = &[
        "run",
        "include",
        "input-ipc-server",
        "input-ipc-client",
        "input-conf",
        "config",
        "config-dir",
        "log-file",
        "dump-stats",
        "load-auto-profiles",
        "ytdl",
        "ytdl-raw-options",
        "ytdl-format",
        "terminal",
        "input-terminal",
        "ao-pcm-file",
        "o",
        "of",
        "ovc",
        "oac",
        "ofopts",
        "ovcopts",
        "oacopts",
        // Embedded sw render context requires vo=libmpv; overriding breaks frames
        "vo",
        "gpu-api",
        "gpu-context",
    ];
    if ALWAYS_BLOCKED.contains(&key.as_str())
        || key.starts_with("ytdl-")
        || key.starts_with("input-ipc-")
    {
        return false;
    }
    let is_script_opt = key.starts_with("script")
        || key.starts_with("load-script")
        || key == "osc";
    if is_script_opt && !allow_scripts {
        return false;
    }
    true
}

fn normalize_mpv_color(raw: &str) -> Option<String> {
    let trimmed = raw.trim().trim_start_matches('#');
    if (trimmed.len() == 6 || trimmed.len() == 8)
        && trimmed.chars().all(|c| c.is_ascii_hexdigit())
    {
        Some(format!("#{}", trimmed.to_ascii_uppercase()))
    } else {
        None
    }
}

fn resolve_aspect_props(mode: &str) -> (&'static str, &'static str, &'static str) {
    match mode.trim().to_ascii_lowercase().as_str() {
        "16:9" => ("16:9", "0.0", "yes"),
        "4:3" => ("4:3", "0.0", "yes"),
        "21:9" => ("21:9", "0.0", "yes"),
        "crop" | "zoom" => ("-1", "1.0", "yes"),
        "stretch" => ("-1", "0.0", "no"),
        _ => ("-1", "0.0", "yes"),
    }
}

fn build_screenshot_path() -> Result<PathBuf, String> {
    let base = std::env::var_os("XDG_PICTURES_DIR")
        .filter(|s| !s.is_empty())
        .map(PathBuf::from)
        .or_else(|| {
            std::env::var_os("HOME")
                .or_else(|| std::env::var_os("USERPROFILE"))
                .filter(|s| !s.is_empty())
                .map(|h| PathBuf::from(h).join("Pictures"))
        })
        .unwrap_or_else(std::env::temp_dir)
        .join("ProjectNox");
    std::fs::create_dir_all(&base).map_err(|e| format!("Falha ao criar pasta de capturas: {e}"))?;
    let ts = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis())
        .unwrap_or(0);
    Ok(base.join(format!("nox-capture-{ts}.png")))
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct DetectedGpuInfo {
    pub card: String,
    pub vendor: String,
    pub driver: String,
    pub boot_vga: bool,
    pub render_node: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct GpuHwdecProfile {
    pub hwdec_list: String,
    pub driver_hint: String,
    pub is_software_fallback: bool,
    pub is_nixos: bool,
    pub detected_gpus: Vec<DetectedGpuInfo>,
    pub reason: String,
}

pub fn sanitize_diag_path(raw: &str) -> String {
    let mut out = raw.to_string();
    if let Ok(home) = std::env::var("HOME") {
        let h = home.trim_end_matches('/');
        if !h.is_empty() && out.starts_with(h) {
            out = format!("~{}", &out[h.len()..]);
        }
    }
    if let Ok(up) = std::env::var("USERPROFILE") {
        let h = up.trim_end_matches('\\');
        if !h.is_empty() && out.to_ascii_lowercase().starts_with(&h.to_ascii_lowercase()) {
            out = format!("~{}", &out[h.len()..]);
        }
    }
    out
}

pub fn select_gpu_hwdec_profile(
    gpus: &[DetectedGpuInfo],
    libva_driver: &str,
    dri_prime: &str,
    has_dri: bool,
    is_sw_gl: bool,
    is_nixos: bool,
    has_ihd_drv: bool,
    has_radeonsi_drv: bool,
    has_nvidia_dev: bool,
    force_hwdec: bool,
) -> GpuHwdecProfile {
    let libva = libva_driver.to_ascii_lowercase();
    if !has_dri || is_sw_gl {
        return GpuHwdecProfile {
            hwdec_list: "no".into(),
            driver_hint: if is_sw_gl { "software-gl".into() } else { "no-render-node".into() },
            is_software_fallback: true,
            is_nixos,
            detected_gpus: gpus.to_vec(),
            reason: "Sem /dev/dri/renderD* ou renderização em software — usando decode SW seguro.".into(),
        };
    }
    let prime_idx = dri_prime.trim().parse::<usize>().ok();
    let chosen: Option<&DetectedGpuInfo> = if let Some(idx) = prime_idx {
        gpus.get(idx)
    } else if !libva.is_empty() {
        gpus.iter().find(|g| {
            (libva.contains("ihd") && (g.vendor == "0x8086" || g.driver == "xe" || g.driver == "i915"))
                || (libva.contains("radeonsi") && (g.vendor == "0x1002" || g.driver == "amdgpu"))
                || (libva.contains("nvidia") && (g.vendor == "0x10de" || g.driver == "nvidia"))
        })
    } else {
        gpus.iter()
            .find(|g| g.boot_vga)
            .or_else(|| gpus.iter().find(|g| g.driver == "xe"))
            .or_else(|| gpus.iter().find(|g| g.driver == "nvidia"))
            .or_else(|| gpus.first())
    };
    let vendor = chosen.map(|g| g.vendor.as_str()).unwrap_or("");
    let driver = chosen.map(|g| g.driver.as_str()).unwrap_or("");
    let is_intel = libva.contains("ihd")
        || vendor == "0x8086"
        || driver == "xe"
        || driver == "i915"
        || (chosen.is_none() && libva.is_empty() && has_ihd_drv && !has_radeonsi_drv);
    if is_intel {
        let is_arc_xe = driver == "xe";
        let tag = if is_arc_xe {
            if is_nixos { "nixos-intel-arc-xe" } else { "intel-arc-xe" }
        } else if is_nixos {
            "nixos-intel-iHD"
        } else {
            "intel-iHD"
        };
        if is_nixos && !force_hwdec {
            return GpuHwdecProfile {
                hwdec_list: "no".into(),
                driver_hint: tag.into(),
                is_software_fallback: true,
                is_nixos,
                detected_gpus: gpus.to_vec(),
                reason: format!("Intel GPU ({tag}) em NixOS: decode SW seguro para evitar stall vaGetImage/libva (defina NOX_MPV_FORCE_HWDEC=1 para testar vaapi-copy)."),
            };
        }
        return GpuHwdecProfile {
            hwdec_list: "vaapi-copy,auto-copy,no".into(),
            driver_hint: tag.into(),
            is_software_fallback: false,
            is_nixos,
            detected_gpus: gpus.to_vec(),
            reason: format!("Intel GPU ({tag}) detectado; vaapi-copy com watchdog de fallback SW."),
        };
    }
    let is_nvidia = libva.contains("nvidia")
        || vendor == "0x10de"
        || driver == "nvidia"
        || (chosen.is_none() && has_nvidia_dev);
    if is_nvidia {
        return GpuHwdecProfile {
            hwdec_list: "nvdec-copy,auto-copy,no".into(),
            driver_hint: if is_nixos { "nixos-nvidia-nvdec" } else { "nvidia-nvdec" }.into(),
            is_software_fallback: false,
            is_nixos,
            detected_gpus: gpus.to_vec(),
            reason: "NVIDIA NVDEC detectado; fallback automático para software.".into(),
        };
    }
    let is_amd = libva.contains("radeonsi")
        || vendor == "0x1002"
        || driver == "amdgpu"
        || (chosen.is_none() && has_radeonsi_drv);
    if is_amd {
        return GpuHwdecProfile {
            hwdec_list: "vaapi-copy,vulkan-copy,auto-copy,no".into(),
            driver_hint: if is_nixos { "nixos-amd-radeonsi" } else { "amd-radeonsi" }.into(),
            is_software_fallback: false,
            is_nixos,
            detected_gpus: gpus.to_vec(),
            reason: "AMD VA-API (radeonsi) detectado; fallback automático para software.".into(),
        };
    }
    GpuHwdecProfile {
        hwdec_list: "vaapi-copy,nvdec-copy,auto-copy,no".into(),
        driver_hint: if is_nixos { "nixos-generic-dri" } else { "generic-dri" }.into(),
        is_software_fallback: false,
        is_nixos,
        detected_gpus: gpus.to_vec(),
        reason: "DRI genérico detectado; cadeia segura com fallback SW.".into(),
    }
}

/// Adaptive MPV quality/performance profile inspired by IINA / mpv-android / Anikku (Adendo 01 §11).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MpvQualityProfile {
    Auto,
    Eco,
    Balanced,
    High,
}

impl MpvQualityProfile {
    pub fn parse(raw: &str) -> Self {
        match raw.trim().to_ascii_lowercase().as_str() {
            "eco" | "economia" | "low" => Self::Eco,
            "balanced" | "equilibrado" | "medium" => Self::Balanced,
            "high" | "alta" | "alta_qualidade" => Self::High,
            _ => Self::Auto,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::Eco => "eco",
            Self::Balanced => "balanced",
            Self::High => "high",
        }
    }

    /// Returns safe mpv (scale, cscale, dscale, deband, demuxer_max_bytes) tuples guarded for SW fallback.
    pub fn mpv_tuning(self, is_sw_fallback: bool) -> (&'static str, &'static str, &'static str, &'static str, &'static str) {
        if is_sw_fallback {
            return ("bilinear", "bilinear", "bilinear", "no", "40MiB");
        }
        match self {
            Self::Eco => ("bilinear", "bilinear", "bilinear", "no", "32MiB"),
            Self::Balanced => ("spline36", "spline36", "mitchell", "no", "96MiB"),
            Self::High => ("ewa_lanczossharp", "spline36", "mitchell", "yes", "192MiB"),
            Self::Auto => ("spline36", "bilinear", "mitchell", "no", "80MiB"),
        }
    }
}

/// Probes runtime GPU/DRI environment (Intel Arc/iHD, AMD/radeonsi, NVIDIA, NixOS)
/// and returns a safe hwdec fallback order without hardcoding unsupported decoders.
pub fn probe_gpu_hwdec_profile() -> GpuHwdecProfile {
    #[cfg(target_os = "windows")]
    {
        return GpuHwdecProfile {
            hwdec_list: "d3d11va-copy,dxva2-copy,auto-copy,no".into(),
            driver_hint: "windows-d3d11va".into(),
            is_software_fallback: false,
            is_nixos: false,
            detected_gpus: Vec::new(),
            reason: "Windows hardware decode chain (d3d11va/dxva2 -> auto -> sw)".into(),
        };
    }
    #[cfg(target_os = "linux")]
    {
        if std::env::var_os("LIBVA_DRIVERS_PATH").is_none() {
            for candidate in [
                "/run/opengl-driver/lib/dri",
                "/usr/lib/dri",
                "/usr/lib64/dri",
                "/usr/lib/x86_64-linux-gnu/dri",
            ] {
                if Path::new(candidate).join("radeonsi_drv_video.so").exists()
                    || Path::new(candidate).join("iHD_drv_video.so").exists()
                {
                    std::env::set_var("LIBVA_DRIVERS_PATH", candidate);
                    break;
                }
            }
        }
        let libva = std::env::var("LIBVA_DRIVER_NAME").unwrap_or_default();
        let dri_prime = std::env::var("DRI_PRIME").unwrap_or_default();
        let force_hwdec = std::env::var("NOX_MPV_FORCE_HWDEC")
            .map(|v| v == "1" || v.eq_ignore_ascii_case("true"))
            .unwrap_or(false);
        let has_dri = Path::new("/dev/dri")
            .read_dir()
            .ok()
            .map(|it| it.flatten().any(|e| e.file_name().to_string_lossy().starts_with("renderD")))
            .unwrap_or(false);
        let is_sw_gl = std::env::var("LIBGL_ALWAYS_SOFTWARE")
            .map(|v| v == "1" || v.eq_ignore_ascii_case("true"))
            .unwrap_or(false)
            || std::env::var("GALLIUM_DRIVER")
                .map(|v| matches!(v.to_ascii_lowercase().as_str(), "llvmpipe" | "softpipe" | "swrast"))
                .unwrap_or(false);
        let dri_dirs: Vec<&str> = ["/run/opengl-driver/lib/dri", "/usr/lib/dri", "/usr/lib/x86_64-linux-gnu/dri"]
            .into_iter()
            .filter(|d| Path::new(d).is_dir())
            .collect();
        let has_driver = |needle: &str| {
            dri_dirs.iter().any(|d| {
                Path::new(d).join(format!("{needle}_dri_video.so")).exists()
                    || Path::new(d).join(format!("{needle}_drv_video.so")).exists()
            })
        };
        let is_nixos = Path::new("/run/opengl-driver/lib/dri").is_dir()
            || Path::new("/etc/NIXOS").exists();
        let mut gpus: Vec<DetectedGpuInfo> = Vec::new();
        if let Ok(entries) = Path::new("/sys/class/drm").read_dir() {
            let mut card_names: Vec<(String, PathBuf)> = entries
                .flatten()
                .filter_map(|ent| {
                    let name = ent.file_name().to_string_lossy().into_owned();
                    if name.starts_with("card") && !name.contains('-') {
                        Some((name, ent.path()))
                    } else {
                        None
                    }
                })
                .collect();
            card_names.sort_by(|a, b| a.0.cmp(&b.0));
            for (name, cpath) in card_names {
                let dev = cpath.join("device");
                let vendor = std::fs::read_to_string(dev.join("vendor"))
                    .map(|s| s.trim().to_ascii_lowercase())
                    .unwrap_or_default();
                let driver = std::fs::read_link(dev.join("driver"))
                    .ok()
                    .and_then(|p| p.file_name().map(|f| f.to_string_lossy().to_ascii_lowercase()))
                    .unwrap_or_default();
                let boot_vga = std::fs::read_to_string(dev.join("boot_vga"))
                    .map(|s| s.trim() == "1")
                    .unwrap_or(false);
                let render_node = std::fs::read_dir(dev.join("drm"))
                    .ok()
                    .and_then(|it| {
                        it.flatten()
                            .map(|e| e.file_name().to_string_lossy().into_owned())
                            .find(|n| n.starts_with("renderD"))
                    });
                if !vendor.is_empty() || !driver.is_empty() {
                    gpus.push(DetectedGpuInfo { card: name, vendor, driver, boot_vga, render_node });
                }
            }
        }
        return select_gpu_hwdec_profile(
            &gpus, &libva, &dri_prime, has_dri, is_sw_gl, is_nixos,
            has_driver("iHD"), has_driver("radeonsi"),
            Path::new("/dev/nvidiactl").exists(), force_hwdec,
        );
    }
    #[cfg(not(any(target_os = "linux", target_os = "windows")))]
    {
        GpuHwdecProfile {
            hwdec_list: "auto-copy,no".into(),
            driver_hint: "generic".into(),
            is_software_fallback: false,
            is_nixos: false,
            detected_gpus: Vec::new(),
            reason: "Perfil padrão com fallback SW.".into(),
        }
    }
}

pub fn should_guard_anime4k(render_api: &str, profile: &GpuHwdecProfile) -> Option<String> {
    if render_api != "opengl" {
        return Some(format!(
            "Anime4K desativado automaticamente: renderizador atual é '{render_api}' (requer OpenGL/EGL)."
        ));
    }
    if profile.is_software_fallback {
        return Some(format!(
            "Anime4K desativado automaticamente para evitar travamentos ({}).",
            profile.driver_hint
        ));
    }
    None
}

fn resolve_anime4k_shaders(mode: &str, shaders_dir: Option<&Path>) -> (Vec<PathBuf>, Option<String>) {
    let norm = mode.trim().to_ascii_uppercase();
    if norm.is_empty() || norm == "OFF" || norm == "NONE" {
        return (Vec::new(), None);
    }
    let Some(dir) = shaders_dir else {
        return (
            Vec::new(),
            Some(format!("Anime4K ({norm}) solicitado, mas diretório de shaders não configurado.")),
        );
    };
    if !dir.is_dir() {
        return (
            Vec::new(),
            Some(format!(
                "Anime4K ({norm}) solicitado, mas pasta de shaders não existe: {}",
                dir.display()
            )),
        );
    }
    let mut all_glsl: Vec<PathBuf> = walkdir::WalkDir::new(dir)
        .max_depth(3)
        .into_iter()
        .filter_map(|e| e.ok())
        .map(|e| e.into_path())
        .filter(|p| {
            p.is_file()
                && p.extension()
                    .and_then(|e| e.to_str())
                    .map(|s| s.eq_ignore_ascii_case("glsl"))
                    .unwrap_or(false)
        })
        .collect();
    all_glsl.sort();
    if all_glsl.is_empty() {
        return (
            Vec::new(),
            Some(format!(
                "Anime4K ({norm}) solicitado, mas nenhum arquivo .glsl encontrado em {}.",
                dir.display()
            )),
        );
    }

    let preferred_names: &[&str] = match norm.as_str() {
        "FAST" | "MODE_A" | "A" => &[
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Restore_CNN_M.glsl",
            "Anime4K_Upscale_CNN_x2_M.glsl",
            "Anime4K_AutoDownscalePre_x2.glsl",
            "Anime4K_AutoDownscalePre_x4.glsl",
            "Anime4K_Upscale_CNN_x2_S.glsl",
        ],
        "QUALITY" | "A+A" => &[
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Restore_CNN_VL.glsl",
            "Anime4K_Upscale_CNN_x2_VL.glsl",
            "Anime4K_AutoDownscalePre_x2.glsl",
            "Anime4K_AutoDownscalePre_x4.glsl",
            "Anime4K_Upscale_CNN_x2_M.glsl",
        ],
        "MODE_B" | "B" | "B+B" => &[
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Restore_CNN_Soft_VL.glsl",
            "Anime4K_Upscale_CNN_x2_VL.glsl",
            "Anime4K_AutoDownscalePre_x2.glsl",
            "Anime4K_AutoDownscalePre_x4.glsl",
            "Anime4K_Upscale_CNN_x2_M.glsl",
        ],
        "MODE_C" | "C" | "C+A" => &[
            "Anime4K_Clamp_Highlights.glsl",
            "Anime4K_Upscale_Denoise_CNN_x2_VL.glsl",
            "Anime4K_AutoDownscalePre_x2.glsl",
            "Anime4K_AutoDownscalePre_x4.glsl",
            "Anime4K_Upscale_CNN_x2_M.glsl",
        ],
        _ => &[],
    };

    let mut picked = Vec::new();
    for want in preferred_names {
        if let Some(found) = all_glsl.iter().find(|p| {
            p.file_name()
                .and_then(|n| n.to_str())
                .map(|s| s.eq_ignore_ascii_case(want))
                .unwrap_or(false)
        }) {
            picked.push(found.clone());
        }
    }
    if picked.is_empty() {
        picked = all_glsl;
    }
    (picked, None)
}

fn join_shader_paths(paths: &[PathBuf]) -> String {
    let sep = if cfg!(windows) { ";" } else { ":" };
    paths
        .iter()
        .map(|p| p.to_string_lossy().into_owned())
        .collect::<Vec<_>>()
        .join(sep)
}

pub fn is_libmpv_available() -> Option<PathBuf> {
    for cand in find_libmpv_candidates() {
        if cand.is_file() {
            return Some(cand);
        }
    }
    None
}

pub struct EmbeddedMpvController {
    runtime: Arc<Mutex<Option<Arc<MpvRuntime>>>>,
    frame: Arc<Mutex<FrameBuffer>>,
    frame_seq: Arc<AtomicU64>,
    playing: Arc<AtomicBool>,
    paused: Arc<AtomicBool>,
    force_render_once: Arc<AtomicBool>,
    render_wake: Arc<(Mutex<()>, std::sync::Condvar)>,
    render_api: Arc<Mutex<String>>,
    prefer_opengl: Arc<AtomicBool>,
    gpu_renderer: Arc<Mutex<String>>,
    active_shaders_count: Arc<AtomicUsize>,
    target_w: Arc<AtomicUsize>,
    target_h: Arc<AtomicUsize>,
    loaded_path: Arc<Mutex<Option<String>>>,
    last_error: Arc<Mutex<Option<String>>>,
    candidate_errors: Arc<Mutex<HashMap<String, Option<String>>>>,
    shaders_dir: Arc<Mutex<Option<PathBuf>>>,
    notes: Arc<Mutex<Vec<String>>>,
    last_screenshot_path: Arc<Mutex<Option<String>>>,
    load_started_at: Arc<Mutex<Option<std::time::Instant>>>,
    open_base_seq: Arc<AtomicU64>,
    t_loadfile_ms: Arc<AtomicU64>,
    t_first_frame_ms: Arc<AtomicU64>,
    hwdec_downgrade_count: Arc<AtomicUsize>,
    last_prefs_hash: Arc<Mutex<u64>>,
    pub backend_path: Option<String>,
}

impl EmbeddedMpvController {
    pub fn new() -> Self {
        let found = is_libmpv_available().map(|p| p.to_string_lossy().to_string());
        Self {
            runtime: Arc::new(Mutex::new(None)),
            frame: Arc::new(Mutex::new(FrameBuffer {
                seq: 0,
                width: 0,
                height: 0,
                rgba: Vec::new(),
            })),
            frame_seq: Arc::new(AtomicU64::new(0)),
            playing: Arc::new(AtomicBool::new(false)),
            paused: Arc::new(AtomicBool::new(false)),
            force_render_once: Arc::new(AtomicBool::new(false)),
            render_wake: Arc::new((Mutex::new(()), std::sync::Condvar::new())),
            render_api: Arc::new(Mutex::new("sw".into())),
            prefer_opengl: Arc::new(AtomicBool::new(false)),
            gpu_renderer: Arc::new(Mutex::new(String::new())),
            active_shaders_count: Arc::new(AtomicUsize::new(0)),
            target_w: Arc::new(AtomicUsize::new(DEFAULT_FRAME_W)),
            target_h: Arc::new(AtomicUsize::new(DEFAULT_FRAME_H)),
            loaded_path: Arc::new(Mutex::new(None)),
            last_error: Arc::new(Mutex::new(None)),
            candidate_errors: Arc::new(Mutex::new(HashMap::new())),
            shaders_dir: Arc::new(Mutex::new(None)),
            notes: Arc::new(Mutex::new(Vec::new())),
            last_screenshot_path: Arc::new(Mutex::new(None)),
            load_started_at: Arc::new(Mutex::new(None)),
            open_base_seq: Arc::new(AtomicU64::new(0)),
            t_loadfile_ms: Arc::new(AtomicU64::new(0)),
            t_first_frame_ms: Arc::new(AtomicU64::new(0)),
            hwdec_downgrade_count: Arc::new(AtomicUsize::new(0)),
            last_prefs_hash: Arc::new(Mutex::new(0)),
            backend_path: found,
        }
    }

    pub fn set_shaders_dir(&self, dir: PathBuf) {
        if let Ok(mut g) = self.shaders_dir.lock() {
            *g = Some(dir);
        }
    }

    pub fn diagnostics(&self) -> serde_json::Value {
        let initialized = self.runtime.lock().map(|g| g.is_some()).unwrap_or(false);
        let loaded = self.loaded_path.lock().ok().and_then(|g| g.clone());
        let appdir_path = std::env::var_os("APPDIR").filter(|s| !s.is_empty()).map(PathBuf::from);
        let exe_dir_path = std::env::current_exe()
            .ok()
            .and_then(|p| p.parent().map(Path::to_path_buf));
        let cands = find_libmpv_candidates_for(appdir_path.as_deref(), exe_dir_path.as_deref());

        let mut cached_errs = self
            .candidate_errors
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default();

        // If neither initialized nor previously attempted, probe candidates once so
        // diagnostics surfaces the exact dlopen error without creating an mpv handle.
        if !initialized && cached_errs.is_empty() {
            let mut probe_map = HashMap::new();
            for cand in &cands {
                let key = cand.to_string_lossy().to_string();
                match unsafe { Library::new(cand) } {
                    Ok(_lib) => {
                        probe_map.insert(key, None);
                        break;
                    }
                    Err(e) => {
                        probe_map.insert(key, Some(e.to_string()));
                    }
                }
            }
            if let Ok(mut g) = self.candidate_errors.lock() {
                *g = probe_map.clone();
            }
            cached_errs = probe_map;
        }

        let cand_entries: Vec<serde_json::Value> = cands
            .iter()
            .map(|cand| {
                let key = cand.to_string_lossy().to_string();
                let dlopen_err = if loaded.as_deref() == Some(key.as_str()) {
                    None
                } else {
                    cached_errs.get(&key).cloned().flatten()
                };
                serde_json::json!({
                    "path": sanitize_diag_path(&key),
                    "exists": cand.is_file(),
                    "dlopenError": dlopen_err.as_deref().map(sanitize_diag_path),
                })
            })
            .collect();

        let last_err = self.last_error.lock().ok().and_then(|g| g.clone());
        let notes = self.notes.lock().map(|g| g.clone()).unwrap_or_default();
        let backend_path = loaded.clone().or_else(|| self.backend_path.clone());
        let available = loaded.is_some()
            || cands.iter().any(|c| c.is_file())
            || cached_errs.values().any(|v| v.is_none());

        let render_api_now = self
            .render_api
            .lock()
            .map(|g| g.clone())
            .unwrap_or_else(|_| "sw".into());
        let gpu_renderer_now = self
            .gpu_renderer
            .lock()
            .map(|g| g.clone())
            .unwrap_or_default();
        let active_shaders = self.active_shaders_count.load(Ordering::Relaxed);
        let gpu_prof = probe_gpu_hwdec_profile();
        let hwdec_downgrades = self.hwdec_downgrade_count.load(Ordering::Relaxed);
        let safe_threads = std::thread::available_parallelism()
            .map(|n| (n.get() / 2).clamp(1, 4))
            .unwrap_or(2);
        let default_ao = if cfg!(target_os = "linux") {
            "pipewire,pulse,alsa,null"
        } else if cfg!(target_os = "windows") {
            "wasapi,null"
        } else {
            "auto"
        };

        serde_json::json!({
            "available": available,
            "initialized": initialized,
            "backendPath": backend_path.as_deref().map(sanitize_diag_path),
            "renderApi": render_api_now,
            "gpuRenderer": gpu_renderer_now,
            "activeShadersCount": active_shaders,
            "osHint": std::env::consts::OS,
            "isNixos": gpu_prof.is_nixos,
            "driverHint": gpu_prof.driver_hint,
            "hwdecOrder": gpu_prof.hwdec_list,
            "hwdecSoftwareFallback": gpu_prof.is_software_fallback,
            "hwdecDowngradeCount": hwdec_downgrades,
            "hwdecReason": gpu_prof.reason,
            "detectedGpus": gpu_prof.detected_gpus,
            "ao": default_ao,
            "vdLavcThreads": safe_threads,
            "tLoadfileMs": self.t_loadfile_ms.load(Ordering::Relaxed),
            "tFirstFrameMs": self.t_first_frame_ms.load(Ordering::Relaxed),
            "anime4kGuard": should_guard_anime4k(&render_api_now, &gpu_prof),
            "appdir": appdir_path.map(|p| sanitize_diag_path(&p.to_string_lossy())),
            "exeDir": exe_dir_path.map(|p| sanitize_diag_path(&p.to_string_lossy())),
            "candidates": cand_entries,
            "lastError": last_err.as_deref().map(sanitize_diag_path),
            "notes": notes,
        })
    }

    pub fn set_render_size(&self, w: usize, h: usize) {
        let cw = w.clamp(320, 3840) & !1;
        let ch = h.clamp(180, 2160) & !1;
        self.target_w.store(cw, Ordering::Relaxed);
        self.target_h.store(ch, Ordering::Relaxed);
    }

    pub fn snapshot_frame(&self) -> (usize, usize, Vec<u8>) {
        if let Ok(g) = self.frame.lock() {
            (g.width, g.height, g.rgba.clone())
        } else {
            (0, 0, Vec::new())
        }
    }

    pub fn snapshot_frame_since(&self, last_seq: u64) -> Option<(u64, usize, usize, Vec<u8>)> {
        let cur = self.frame_seq.load(Ordering::Acquire);
        if cur == 0 || cur == last_seq {
            return None;
        }
        let g = self.frame.lock().ok()?;
        if g.seq == last_seq || g.width == 0 || g.height == 0 || g.rgba.is_empty() {
            return None;
        }
        if self.t_first_frame_ms.load(Ordering::Relaxed) == 0 && g.seq > self.open_base_seq.load(Ordering::Acquire) {
            if let Ok(ls) = self.load_started_at.lock() {
                if let Some(st) = *ls {
                    let _ = self.t_first_frame_ms.compare_exchange(
                        0,
                        st.elapsed().as_millis() as u64,
                        Ordering::Relaxed,
                        Ordering::Relaxed,
                    );
                }
            }
        }
        Some((g.seq, g.width, g.height, g.rgba.clone()))
    }

    pub fn apply_preferences_if_changed(&self, prefs: &HashMap<String, String>) {
        use std::hash::{Hash, Hasher};
        let mut pairs: Vec<(&String, &String)> = prefs.iter().filter(|(k, _)| k.starts_with("player.")).collect();
        pairs.sort_by_key(|(k, _)| *k);
        let mut hasher = std::collections::hash_map::DefaultHasher::new();
        pairs.hash(&mut hasher);
        let h = hasher.finish();
        if let Ok(mut last) = self.last_prefs_hash.lock() {
            if *last == h && h != 0 {
                return;
            }
            *last = h;
        }
        self.apply_preferences(prefs);
    }

    pub fn current_frame_seq(&self) -> u64 {
        self.frame_seq.load(Ordering::Acquire)
    }

    pub fn ensure_initialized(&self) -> Result<(), String> {
        let mut guard = self.runtime.lock().map_err(|_| "MPV lock poisoned")?;
        if guard.is_some() {
            return Ok(());
        }
        // Guarantee C numeric locale right before creating the mpv handle (critical on pt_BR / en_CA!)
        ensure_c_numeric_locale();

        let mut attempts: Vec<(PathBuf, bool, String)> = Vec::new();
        let mut err_map: HashMap<String, Option<String>> = HashMap::new();
        let mut loaded_lib: Option<Library> = None;
        let mut loaded_name = String::new();
        for cand in find_libmpv_candidates() {
            let exists = cand.is_file();
            let key = cand.to_string_lossy().to_string();
            match unsafe { Library::new(&cand) } {
                Ok(lib) => {
                    err_map.insert(key.clone(), None);
                    loaded_name = key;
                    loaded_lib = Some(lib);
                    break;
                }
                Err(e) => {
                    let msg = e.to_string();
                    err_map.insert(key, Some(msg.clone()));
                    attempts.push((cand, exists, msg));
                }
            }
        }
        if let Ok(mut g) = self.candidate_errors.lock() {
            *g = err_map;
        }
        let lib = match loaded_lib {
            Some(l) => l,
            None => {
                let detail = format_candidate_errors(&attempts);
                let full_err = format!("libmpv indisponível ({detail})");
                if let Ok(mut g) = self.last_error.lock() {
                    *g = Some(full_err.clone());
                }
                return Err(full_err);
            }
        };

        unsafe {
            let fn_create: FnCreate = *lib.get::<FnCreate>(b"mpv_create\0").map_err(|e| e.to_string())?;
            let fn_init: FnInitialize = *lib.get::<FnInitialize>(b"mpv_initialize\0").map_err(|e| e.to_string())?;
            let fn_terminate: FnTerminateDestroy = *lib.get::<FnTerminateDestroy>(b"mpv_terminate_destroy\0").map_err(|e| e.to_string())?;
            let fn_opt: FnSetOptionString = *lib.get::<FnSetOptionString>(b"mpv_set_option_string\0").map_err(|e| e.to_string())?;
            let fn_command: FnCommand = *lib.get::<FnCommand>(b"mpv_command\0").map_err(|e| e.to_string())?;
            let fn_get_prop: FnGetProperty = *lib.get::<FnGetProperty>(b"mpv_get_property\0").map_err(|e| e.to_string())?;
            let fn_set_prop_str: FnSetPropertyString = *lib.get::<FnSetPropertyString>(b"mpv_set_property_string\0").map_err(|e| e.to_string())?;
            let fn_free: FnFree = *lib.get::<FnFree>(b"mpv_free\0").map_err(|e| e.to_string())?;
            let fn_render_create: FnRenderCreate = *lib.get::<FnRenderCreate>(b"mpv_render_context_create\0").map_err(|e| e.to_string())?;
            let fn_render_free: FnRenderFree = *lib.get::<FnRenderFree>(b"mpv_render_context_free\0").map_err(|e| e.to_string())?;
            let fn_render: FnRender = *lib.get::<FnRender>(b"mpv_render_context_render\0").map_err(|e| e.to_string())?;
            let fn_wait_event: Option<FnWaitEvent> = lib.get::<FnWaitEvent>(b"mpv_wait_event\0").ok().map(|s| *s);
            let fn_req_log: Option<FnRequestLogMessages> =
                lib.get::<FnRequestLogMessages>(b"mpv_request_log_messages\0").ok().map(|s| *s);

            let ctx = fn_create();
            if ctx.is_null() {
                let err = "mpv_create retornou nulo".to_string();
                if let Ok(mut g) = self.last_error.lock() {
                    *g = Some(err.clone());
                }
                return Err(err);
            }

            let set_opt = |k: &str, v: &str| {
                if let (Ok(ck), Ok(cv)) = (CString::new(k), CString::new(v)) {
                    fn_opt(ctx, ck.as_ptr(), cv.as_ptr());
                }
            };
            let gpu_profile = probe_gpu_hwdec_profile();
            let default_hwdec = gpu_profile.hwdec_list.as_str();
            eprintln!(
                "[NOX-MPV] gpu_driver={} hwdec_order={} sw_fallback={} ({})",
                gpu_profile.driver_hint, gpu_profile.hwdec_list, gpu_profile.is_software_fallback, gpu_profile.reason
            );
            let default_ao = if cfg!(target_os = "linux") {
                "pipewire,pulse,alsa,null"
            } else if cfg!(target_os = "windows") {
                "wasapi,null"
            } else {
                "auto"
            };
            set_opt("vo", "libmpv");
            set_opt("hwdec", default_hwdec);
            set_opt("hwdec-codecs", "h264,hevc,vp9,av1");
            if let Some(node) = gpu_profile
                .detected_gpus
                .iter()
                .find_map(|g| g.render_node.as_deref())
                .filter(|n| !n.is_empty())
            {
                let dev_path = format!("/dev/dri/{node}");
                if Path::new(&dev_path).exists() && !gpu_profile.is_software_fallback {
                    set_opt("vaapi-device", &dev_path);
                }
            }
            set_opt("vd-lavc-dr", "no");
            set_opt("ao", default_ao);
            set_opt("audio-display", "no");
            set_opt("keep-open", "yes");
            set_opt("terminal", "no");
            set_opt("msg-level", "all=warn");
            if let Some(ca_path) = find_bundled_cacert() {
                set_opt("tls-verify", "yes");
                set_opt("tls-ca-file", &ca_path.to_string_lossy());
                eprintln!("[NOX-MPV] Using bundled TLS CA file: {}", ca_path.display());
            }
            set_opt("user-agent", DEFAULT_HTTP_USER_AGENT);
            set_opt("sub-auto", "fuzzy");
            set_opt("sub-visibility", "yes");
            set_opt("sub-pos", "80");
            set_opt("slang", "pt-BR,por,pt,en,eng");
            set_opt("alang", "jpn,ja,pt-BR,por,pt,en,eng");
            set_opt("sid", "auto");
            set_opt("aid", "auto");
            set_opt("osd-level", "0");
            set_opt("ytdl", "no");
            set_opt("cache", "yes");
            set_opt("demuxer-max-bytes", "64MiB");
            set_opt("network-timeout", "20");
            set_opt("demuxer-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_delay_max=2");
            // Fast first-frame startup with reliable remote MP4/HLS probing (Win10/Win11 parity).
            set_opt("cache-pause-initial", "no");
            set_opt("cache-pause-wait", "0.25");
            set_opt("demuxer-lavf-probesize", "524288");
            set_opt("demuxer-lavf-analyzeduration", "1.0");
            // Cap decoder threads so low-core laptops never saturate the UI compositor.
            let safe_threads = std::thread::available_parallelism()
                .map(|n| (n.get() / 2).clamp(1, 4))
                .unwrap_or(2)
                .to_string();
            set_opt("vd-lavc-threads", &safe_threads);
            set_opt("sws-fast", "yes");

            let rc = fn_init(ctx);
            if rc < 0 {
                fn_terminate(ctx);
                let err = format!("mpv_initialize falhou (code {rc})");
                if let Ok(mut g) = self.last_error.lock() {
                    *g = Some(err.clone());
                }
                return Err(err);
            }
            if let Some(req_log) = fn_req_log {
                let lvl = std::env::var("NOX_MPV_LOG_LEVEL").unwrap_or_else(|_| "warn".to_string());
                if let Ok(clvl) = CString::new(lvl) {
                    let _ = req_log(ctx, clvl.as_ptr());
                }
            }

            let ctx_addr = ctx as usize;
            let loaded_name_clone = loaded_name.clone();
            let render_stop = Arc::new(AtomicBool::new(false));
            let rt_playing = Arc::new(AtomicBool::new(false));
            let stop_c = render_stop.clone();
            let rt_playing_c = rt_playing.clone();
            let playing_c = self.playing.clone();
            let paused_c = self.paused.clone();
            let force_once_c = self.force_render_once.clone();
            let wake_c = self.render_wake.clone();
            let frame_c = self.frame.clone();
            let frame_seq_c = self.frame_seq.clone();
            let load_started_c = self.load_started_at.clone();
            let open_base_seq_c = self.open_base_seq.clone();
            let t_first_frame_c = self.t_first_frame_ms.clone();
            let tw_c = self.target_w.clone();
            let th_c = self.target_h.clone();
            let prefer_gl_now = self.prefer_opengl.load(Ordering::Acquire) && !gpu_profile.is_software_fallback;
            let driver_hint_c = gpu_profile.driver_hint.clone();
            let hwdec_list_c = gpu_profile.hwdec_list.clone();
            let is_sw_fb_c = gpu_profile.is_software_fallback;
            let notes_c = self.notes.clone();
            let last_error_c = self.last_error.clone();
            let hwdec_downgrade_cnt_c = self.hwdec_downgrade_count.clone();
            let (init_tx, init_rx) = std::sync::mpsc::sync_channel::<Result<(String, String), String>>(1);

            let render_handle = std::thread::Builder::new()
                .name("nox-mpv-render".into())
                .spawn(move || {
                    let ctx_ptr = ctx_addr as *mut MpvHandle;
                    let mut cur_w = tw_c.load(Ordering::Relaxed);
                    let mut cur_h = th_c.load(Ordering::Relaxed);
                    let mut scratch = vec![0u8; cur_w * cur_h * 4];
                    let mut seq: u64 = frame_seq_c.load(Ordering::Relaxed);
                    let mut render_ctx: *mut MpvRenderContext = std::ptr::null_mut();
                    let mut slow_frame_streak: u32 = 0;
                    let mut hwdec_downgraded = gpu_profile.is_software_fallback;

                    #[cfg(target_os = "linux")]
                    let mut egl_gl: Option<EglOffscreenGl> = None;
                    let mut use_opengl = false;

                    // 1) Only create headless OpenGL/EGL FBO when Anime4K explicitly requested it
                    //    AND GPU is not software fallback. Otherwise default to zero-readback SW
                    //    so Intel Arc/NixOS/WebKitGTK EGL compositors never stall on glReadPixels.
                    #[cfg(target_os = "linux")]
                    {
                        if prefer_gl_now {
                            if let Ok(mut gl) = EglOffscreenGl::try_new(cur_w, cur_h) {
                                let api_gl = CString::new("opengl").unwrap();
                                let mut gl_init = MpvOpenGlInitParams {
                                    get_proc_address: Some(egl_get_proc_cb),
                                    get_proc_address_ctx: gl.init_params_ctx(),
                                    extra_exts: std::ptr::null(),
                                };
                                let mut params = [
                                    MpvRenderParam {
                                        param_type: MPV_RENDER_PARAM_API_TYPE,
                                        data: api_gl.as_ptr() as *mut c_void,
                                    },
                                    MpvRenderParam {
                                        param_type: MPV_RENDER_PARAM_OPENGL_INIT_PARAMS,
                                        data: (&mut gl_init as *mut MpvOpenGlInitParams) as *mut c_void,
                                    },
                                    MpvRenderParam {
                                        param_type: 0,
                                        data: std::ptr::null_mut(),
                                    },
                                ];
                                let mut rctx: *mut MpvRenderContext = std::ptr::null_mut();
                                let rrc = fn_render_create(&mut rctx, ctx_ptr, params.as_mut_ptr());
                                if rrc >= 0 && !rctx.is_null() {
                                    render_ctx = rctx;
                                    egl_gl = Some(gl);
                                    use_opengl = true;
                                } else {
                                    drop(gl);
                                }
                            }
                        }
                    }

                    // 2) Clean automatic fallback to MPV_RENDER_API_TYPE_SW if OpenGL/EGL unavailable.
                    if !use_opengl {
                        let api_sw = CString::new("sw").unwrap();
                        let mut params = [
                            MpvRenderParam {
                                param_type: MPV_RENDER_PARAM_API_TYPE,
                                data: api_sw.as_ptr() as *mut c_void,
                            },
                            MpvRenderParam {
                                param_type: 0,
                                data: std::ptr::null_mut(),
                            },
                        ];
                        let mut rctx: *mut MpvRenderContext = std::ptr::null_mut();
                        let rrc = fn_render_create(&mut rctx, ctx_ptr, params.as_mut_ptr());
                        if rrc < 0 || rctx.is_null() {
                            let _ = init_tx.send(Err(format!(
                                "mpv_render_context_create (sw) falhou (code {rrc}) — {loaded_name_clone}"
                            )));
                            return;
                        }
                        render_ctx = rctx;
                    }

                    let api_label = if use_opengl { "opengl" } else { "sw" };
                    let gpu_rend = {
                        #[cfg(target_os = "linux")]
                        {
                            if let Some(g) = egl_gl.as_ref() {
                                let pbo_tag = if g.pbo_ids[0] != 0 && g.pbo_ids[1] != 0 {
                                    "egl+pbo"
                                } else {
                                    "egl"
                                };
                                let base = if g.renderer.trim().is_empty() {
                                    driver_hint_c.as_str()
                                } else {
                                    g.renderer.trim()
                                };
                                format!("{base} ({pbo_tag})")
                            } else if is_sw_fb_c {
                                format!("sw-render (cpu, driver:{driver_hint_c})")
                            } else {
                                format!("sw-render (driver:{driver_hint_c}, hwdec:{hwdec_list_c})")
                            }
                        }
                        #[cfg(not(target_os = "linux"))]
                        {
                            if is_sw_fb_c {
                                format!("sw-render (cpu, driver:{driver_hint_c})")
                            } else {
                                format!("sw-render (driver:{driver_hint_c}, hwdec:{hwdec_list_c})")
                            }
                        }
                    };
                    let _ = init_tx.send(Ok((api_label.to_string(), gpu_rend)));
                    let sw_fmt = CString::new("rgb0").unwrap();
                    let wait_ms = if use_opengl { 12 } else { 20 };

                    while !stop_c.load(Ordering::SeqCst) {
                        // Drain libmpv events & error/warning logs so failures never vanish silently.
                        if let Some(wait_ev) = fn_wait_event {
                            for _ in 0..32 {
                                let ev_ptr = wait_ev(ctx_ptr, 0.0);
                                if ev_ptr.is_null() {
                                    break;
                                }
                                let ev = &*ev_ptr;
                                if ev.event_id == MPV_EVENT_NONE {
                                    break;
                                }
                                if ev.event_id == MPV_EVENT_LOG_MESSAGE && !ev.data.is_null() {
                                    let lm = &*(ev.data as *const MpvEventLogMessage);
                                    let lvl = if !lm.level.is_null() { CStr::from_ptr(lm.level).to_string_lossy() } else { "".into() };
                                    let txt = if !lm.text.is_null() { CStr::from_ptr(lm.text).to_string_lossy().trim().to_string() } else { String::new() };
                                    let pref = if !lm.prefix.is_null() { CStr::from_ptr(lm.prefix).to_string_lossy() } else { "".into() };
                                    if !txt.is_empty() && (lvl == "error" || lvl == "fatal") {
                                        let line = format!("[{pref}:{lvl}] {txt}");
                                        eprintln!("[NOX-MPV-LOG] {line}");
                                        let is_headless_audio_warn = pref.starts_with("ao/") && txt.to_ascii_lowercase().contains("no playback devices");
                                        if !is_headless_audio_warn {
                                            if let Ok(mut g) = last_error_c.lock() {
                                                *g = Some(line.clone());
                                            }
                                        }
                                        if let Ok(mut ng) = notes_c.lock() {
                                            if ng.len() >= 24 { ng.remove(0); }
                                            ng.push(line);
                                        }
                                    }
                                } else if ev.event_id == MPV_EVENT_END_FILE && !ev.data.is_null() {
                                    let ef = &*(ev.data as *const MpvEventEndFile);
                                    if ef.reason == MPV_END_FILE_REASON_ERROR {
                                        let msg = format!("mpv end-file error (code={})", ef.error);
                                        eprintln!("[NOX-MPV-LOG] {msg}");
                                        if let Ok(mut g) = last_error_c.lock() {
                                            *g = Some(msg.clone());
                                        }
                                        if let Ok(mut ng) = notes_c.lock() {
                                            if ng.len() >= 24 { ng.remove(0); }
                                            ng.push(msg);
                                        }
                                    }
                                }
                            }
                        }

                        // No-first-frame watchdog: if playing for >6s with zero decoded video width under hwdec,
                        // automatically fall back to pure software decode (`hwdec=no`) — critical on Win10 VMs/QXL.
                        if !hwdec_downgraded && rt_playing_c.load(Ordering::Acquire) && playing_c.load(Ordering::Acquire) {
                            let elapsed_ms = load_started_c
                                .lock()
                                .ok()
                                .and_then(|g| g.map(|t| t.elapsed().as_millis()))
                                .unwrap_or(0);
                            if elapsed_ms > 6000 && t_first_frame_c.load(Ordering::Relaxed) == 0 {
                                hwdec_downgraded = true;
                                hwdec_downgrade_cnt_c.fetch_add(1, Ordering::Relaxed);
                                let ck_hw = CString::new("hwdec").unwrap();
                                let cv_no = CString::new("no").unwrap();
                                fn_set_prop_str(ctx_ptr, ck_hw.as_ptr(), cv_no.as_ptr());
                                if let Ok(mut ng) = notes_c.lock() {
                                    if ng.len() >= 24 { ng.remove(0); }
                                    ng.push(format!("Fallback automático para hwdec=no após {elapsed_ms}ms sem primeiro frame."));
                                }
                                eprintln!("[NOX-MPV] No-first-frame watchdog triggered hwdec=no after {elapsed_ms}ms");
                            }
                        }

                        let forced = force_once_c.swap(false, Ordering::AcqRel);
                        let is_live = rt_playing_c.load(Ordering::Acquire) && playing_c.load(Ordering::Acquire);
                        let is_paused = paused_c.load(Ordering::Acquire);
                        if !forced && (!is_live || is_paused) {
                            if let Ok(lk) = wake_c.0.lock() {
                                let _ = wake_c.1.wait_timeout(lk, std::time::Duration::from_millis(200));
                            } else {
                                std::thread::sleep(std::time::Duration::from_millis(100));
                            }
                            continue;
                        }
                        if !is_live && !forced {
                            continue;
                        }
                        let mut want_w = tw_c.load(Ordering::Relaxed);
                        let mut want_h = th_c.load(Ordering::Relaxed);
                        if !use_opengl && (want_w > 1280 || want_h > 720) {
                            let scale = (1280.0 / want_w.max(1) as f64).min(720.0 / want_h.max(1) as f64);
                            want_w = ((want_w as f64 * scale).round() as usize).clamp(320, 1280) & !1;
                            want_h = ((want_h as f64 * scale).round() as usize).clamp(180, 720) & !1;
                        }
                        if want_w != cur_w || want_h != cur_h {
                            cur_w = want_w;
                            cur_h = want_h;
                            scratch.resize(cur_w * cur_h * 4, 0);
                        }

                        let mut block_time: c_int = if forced || is_paused { 0 } else { 1 };
                        let frame_t0 = std::time::Instant::now();
                        let rendered = if use_opengl {
                            #[cfg(target_os = "linux")]
                            {
                                if let Some(ref mut gl) = egl_gl {
                                    if gl.ensure_fbo_size(cur_w, cur_h).is_ok() {
                                        let mut fbo_desc = MpvOpenGlFbo {
                                            fbo: gl.fbo as c_int,
                                            w: cur_w as c_int,
                                            h: cur_h as c_int,
                                            internal_format: 0x8058,
                                        };
                                        let mut flip_y: c_int = 0;
                                        let mut params = [
                                            MpvRenderParam {
                                                param_type: MPV_RENDER_PARAM_OPENGL_FBO,
                                                data: (&mut fbo_desc as *mut MpvOpenGlFbo) as *mut c_void,
                                            },
                                            MpvRenderParam {
                                                param_type: MPV_RENDER_PARAM_FLIP_Y,
                                                data: (&mut flip_y as *mut c_int) as *mut c_void,
                                            },
                                            MpvRenderParam {
                                                param_type: MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME,
                                                data: (&mut block_time as *mut c_int) as *mut c_void,
                                            },
                                            MpvRenderParam {
                                                param_type: 0,
                                                data: std::ptr::null_mut(),
                                            },
                                        ];
                                        let rc = fn_render(render_ctx, params.as_mut_ptr());
                                        if rc == 0 {
                                            gl.read_fbo_rgba(&mut scratch)
                                        } else {
                                            false
                                        }
                                    } else {
                                        false
                                    }
                                } else {
                                    false
                                }
                            }
                            #[cfg(not(target_os = "linux"))]
                            {
                                false
                            }
                        } else {
                            let mut size = [cur_w as c_int, cur_h as c_int];
                            let mut stride: usize = cur_w * 4;
                            let mut params = [
                                MpvRenderParam {
                                    param_type: MPV_RENDER_PARAM_SW_SIZE,
                                    data: size.as_mut_ptr() as *mut c_void,
                                },
                                MpvRenderParam {
                                    param_type: MPV_RENDER_PARAM_SW_FORMAT,
                                    data: sw_fmt.as_ptr() as *mut c_void,
                                },
                                MpvRenderParam {
                                    param_type: MPV_RENDER_PARAM_SW_STRIDE,
                                    data: (&mut stride as *mut usize) as *mut c_void,
                                },
                                MpvRenderParam {
                                    param_type: MPV_RENDER_PARAM_SW_POINTER,
                                    data: scratch.as_mut_ptr() as *mut c_void,
                                },
                                MpvRenderParam {
                                    param_type: MPV_RENDER_PARAM_BLOCK_FOR_TARGET_TIME,
                                    data: (&mut block_time as *mut c_int) as *mut c_void,
                                },
                                MpvRenderParam {
                                    param_type: 0,
                                    data: std::ptr::null_mut(),
                                },
                            ];
                            let rc = fn_render(render_ctx, params.as_mut_ptr());
                            rc == 0
                        };

                        if rendered {
                            let render_ms = frame_t0.elapsed().as_millis();
                            if !is_paused && !hwdec_downgraded && render_ms > 120 {
                                slow_frame_streak = slow_frame_streak.saturating_add(1);
                                if render_ms > 1500 || slow_frame_streak >= 3 {
                                    hwdec_downgraded = true;
                                    hwdec_downgrade_cnt_c.fetch_add(1, Ordering::Relaxed);
                                    let ck_hw = CString::new("hwdec").unwrap();
                                    let cv_no = CString::new("no").unwrap();
                                    fn_set_prop_str(ctx_ptr, ck_hw.as_ptr(), cv_no.as_ptr());
                                    let ck_gl = CString::new("glsl-shaders").unwrap();
                                    let cv_empty = CString::new("").unwrap();
                                    fn_set_prop_str(ctx_ptr, ck_gl.as_ptr(), cv_empty.as_ptr());
                                    if let Ok(mut ng) = notes_c.lock() {
                                        ng.push(format!(
                                            "Fallback automático para decodificação por software após lentidão de hardware ({render_ms}ms, streak={slow_frame_streak})."
                                        ));
                                    }
                                    eprintln!("[NOX-MPV] Watchdog triggered SW fallback (render_ms={render_ms}, streak={slow_frame_streak})");
                                }
                            } else {
                                slow_frame_streak = 0;
                            }
                            seq = seq.wrapping_add(1).max(1);
                            if let Ok(mut fg) = frame_c.lock() {
                                fg.seq = seq;
                                fg.width = cur_w;
                                fg.height = cur_h;
                                // Zero-copy double-buffer handoff under lock instead of memcpy.
                                std::mem::swap(&mut fg.rgba, &mut scratch);
                            }
                            if scratch.len() != cur_w * cur_h * 4 {
                                scratch.resize(cur_w * cur_h * 4, 0);
                            }
                            frame_seq_c.store(seq, Ordering::Release);
                            if t_first_frame_c.load(Ordering::Relaxed) == 0 && seq > open_base_seq_c.load(Ordering::Acquire) {
                                if let Ok(ls) = load_started_c.lock() {
                                    if let Some(st) = *ls {
                                        let _ = t_first_frame_c.compare_exchange(
                                            0,
                                            st.elapsed().as_millis() as u64,
                                            Ordering::Relaxed,
                                            Ordering::Relaxed,
                                        );
                                    }
                                }
                            }
                        }
                        // When BLOCK_FOR_TARGET_TIME synced on a rendered frame, only yield 1ms.
                        let sleep_ms = if rendered && block_time == 1 { 1 } else { wait_ms };
                        if let Ok(lk) = wake_c.0.lock() {
                            let _ = wake_c.1.wait_timeout(lk, std::time::Duration::from_millis(sleep_ms));
                        } else {
                            std::thread::sleep(std::time::Duration::from_millis(sleep_ms));
                        }
                    }

                    // Always free mpv_render_context on the EXACT thread owning the GL context.
                    if !render_ctx.is_null() {
                        fn_render_free(render_ctx);
                    }
                    #[cfg(target_os = "linux")]
                    drop(egl_gl);
                })
                .map_err(|e| format!("Falha criando render thread mpv: {e}"))?;

            let (api_used, gpu_rend_used) = match init_rx.recv() {
                Ok(Ok(pair)) => pair,
                Ok(Err(err)) => {
                    let _ = render_handle.join();
                    fn_terminate(ctx);
                    if let Ok(mut g) = self.last_error.lock() {
                        *g = Some(err.clone());
                    }
                    return Err(err);
                }
                Err(_) => {
                    let _ = render_handle.join();
                    fn_terminate(ctx);
                    let err = "Render thread mpv encerrou inesperadamente".to_string();
                    if let Ok(mut g) = self.last_error.lock() {
                        *g = Some(err.clone());
                    }
                    return Err(err);
                }
            };

            if let Ok(mut ra) = self.render_api.lock() {
                *ra = api_used.clone();
            }
            if let Ok(mut gr) = self.gpu_renderer.lock() {
                *gr = gpu_rend_used;
            }
            if let Ok(mut g) = self.loaded_path.lock() {
                *g = Some(loaded_name.clone());
            }
            if let Ok(mut g) = self.last_error.lock() {
                *g = None;
            }
            *guard = Some(Arc::new(MpvRuntime {
                _lib: lib,
                ctx,
                fn_terminate,
                fn_command,
                fn_get_prop,
                fn_set_prop_str,
                fn_free,
                render_stop,
                render_wake: self.render_wake.clone(),
                render_thread: Mutex::new(Some(render_handle)),
                title: Mutex::new(String::new()),
                playing: rt_playing,
                render_api: api_used,
            }));
        }
        Ok(())
    }

    pub fn apply_preferences(&self, prefs: &HashMap<String, String>) {
        let configured = self.shaders_dir.lock().ok().and_then(|g| g.clone());
        self.apply_preferences_with_dir(prefs, configured.as_deref());
    }

    pub fn apply_preferences_with_dir(
        &self,
        prefs: &HashMap<String, String>,
        shaders_dir: Option<&Path>,
    ) {
        let get_str = |keys: &[&str]| -> Option<String> {
            for k in keys {
                if let Some(raw) = prefs.get(*k) {
                    return serde_json::from_str::<String>(raw)
                        .ok()
                        .or_else(|| Some(raw.trim_matches('"').to_string()));
                }
            }
            None
        };
        let get_bool = |keys: &[&str]| -> Option<bool> {
            for k in keys {
                if let Some(raw) = prefs.get(*k) {
                    if let Ok(b) = serde_json::from_str::<bool>(raw) {
                        return Some(b);
                    }
                    let low = raw.trim().trim_matches('"').to_ascii_lowercase();
                    if low == "true" || low == "yes" || low == "1" {
                        return Some(true);
                    }
                    if low == "false" || low == "no" || low == "0" {
                        return Some(false);
                    }
                }
            }
            None
        };
        let get_num = |keys: &[&str]| -> Option<f64> {
            for k in keys {
                if let Some(raw) = prefs.get(*k) {
                    if let Ok(n) = serde_json::from_str::<f64>(raw) {
                        return Some(n);
                    }
                    if let Ok(n) = raw.trim().trim_matches('"').parse::<f64>() {
                        return Some(n);
                    }
                }
            }
            None
        };

        let mut new_notes: Vec<String> = Vec::new();
        let gpu_next_req = get_bool(&["player.gpuNext", "player.gpu_next"]).unwrap_or(false);
        if gpu_next_req {
            new_notes.push(
                "gpu-next solicitado, porém o renderizador embutido usa API de software (vo=libmpv, sw); mantendo fallback seguro em software sem trocar vo/gpu-api.".into(),
            );
        }

        let pref_shaders_dir = get_str(&["player.shadersDir", "player.shaders_dir"])
            .filter(|s| !s.trim().is_empty())
            .map(PathBuf::from);
        let appdir_shaders = std::env::var_os("APPDIR")
            .filter(|s| !s.is_empty())
            .map(|a| PathBuf::from(a).join("usr/share/project-nox-desktop/resources/shaders"))
            .filter(|p| p.is_dir());
        let effective_shaders_dir = shaders_dir
            .or(pref_shaders_dir.as_deref())
            .or(appdir_shaders.as_deref());

        let render_api_now = self
            .render_api
            .lock()
            .map(|g| g.clone())
            .unwrap_or_else(|_| "sw".into());
        let gpu_profile = probe_gpu_hwdec_profile();
        let anime4k_mode = get_str(&["player.anime4k", "player.anime4k_mode"]);
        let want_anime4k_gl = anime4k_mode
            .as_deref()
            .map(|m| {
                let up = m.trim().to_ascii_uppercase();
                !up.is_empty() && up != "OFF" && up != "NONE"
            })
            .unwrap_or(false);
        self.prefer_opengl.store(want_anime4k_gl, Ordering::Release);
        let anime4k_guard_note = anime4k_mode.as_deref().and_then(|m| {
            let up = m.trim().to_ascii_uppercase();
            if up.is_empty() || up == "OFF" || up == "NONE" {
                None
            } else {
                should_guard_anime4k(&render_api_now, &gpu_profile)
            }
        });
        let (anime4k_paths, anime4k_note) = match (anime4k_mode.as_deref(), &anime4k_guard_note) {
            (Some(_), Some(guard_msg)) => (Vec::new(), Some(guard_msg.clone())),
            (Some(m), None) => resolve_anime4k_shaders(m, effective_shaders_dir),
            (None, _) => (Vec::new(), None),
        };
        if anime4k_mode.is_some() {
            self.active_shaders_count.store(anime4k_paths.len(), Ordering::Relaxed);
        }
        if let Some(n) = anime4k_note {
            new_notes.push(n);
        } else if !anime4k_paths.is_empty() {
            new_notes.push(format!(
                "Shaders Anime4K ativos via {} ({} arquivos em glsl-shaders).",
                gpu_profile.driver_hint,
                anime4k_paths.len()
            ));
        }

        let Ok(guard) = self.runtime.lock() else {
            if let Ok(mut ng) = self.notes.lock() {
                *ng = new_notes;
            }
            return;
        };
        let Some(rt) = guard.as_ref() else {
            if let Ok(mut ng) = self.notes.lock() {
                *ng = new_notes;
            }
            return;
        };
        unsafe {
            let set_str = |k: &str, v: &str| {
                if let (Ok(ck), Ok(cv)) = (CString::new(k), CString::new(v)) {
                    (rt.fn_set_prop_str)(rt.ctx, ck.as_ptr(), cv.as_ptr());
                }
            };
            let run_vf = |op: &str, filter: &str| {
                if let (Ok(c_vf), Ok(c_op), Ok(c_arg)) =
                    (CString::new("vf"), CString::new(op), CString::new(filter))
                {
                    let mut argv = [c_vf.as_ptr(), c_op.as_ptr(), c_arg.as_ptr(), std::ptr::null()];
                    (rt.fn_command)(rt.ctx, argv.as_mut_ptr());
                }
            };

            // Decoder & caching
            if let Some(hw) = get_bool(&["player.hwdec"]) {
                let hw_val = gpu_profile.hwdec_list.as_str();
                set_str("hwdec", if hw { hw_val } else { "no" });
            }
            if let Some(hr) = get_bool(&["player.smoothSeek", "player.hrSeek", "player.hr_seek"]) {
                set_str("hr-seek", if hr { "yes" } else { "no" });
            }
            if let Some(sec) = get_num(&["player.cacheSec", "player.cache_sec"]) {
                let s = format!("{}", sec.clamp(10.0, 600.0).round() as i64);
                set_str("cache-secs", &s);
                set_str("demuxer-readahead-secs", &s);
            }
            if let Some(yuv) = get_bool(&["player.yuv420p", "player.use_yuv420p"]) {
                run_vf("remove", "@nox_yuv420p");
                if yuv {
                    run_vf("add", "@nox_yuv420p:format=yuv420p");
                }
            }

            // Debanding (NONE / CPU / GPU + tuning parameters)
            if let Some(deb) = get_str(&["player.debanding"]) {
                match deb.trim().to_ascii_uppercase().as_str() {
                    "NONE" | "OFF" | "" => set_str("deband", "no"),
                    "CPU" => {
                        set_str("deband", "yes");
                        set_str("deband-iterations", "2");
                        set_str("deband-threshold", "35");
                        set_str("deband-range", "16");
                        set_str("deband-grain", "4");
                    }
                    "GPU" => {
                        set_str("deband", "yes");
                        set_str("deband-iterations", "4");
                        set_str("deband-threshold", "48");
                        set_str("deband-range", "16");
                        set_str("deband-grain", "4");
                    }
                    _ => set_str("deband", "yes"),
                }
            }
            if let Some(v) = get_num(&["player.debandIterations", "player.deband_iterations"]) {
                set_str("deband-iterations", &format!("{}", v.clamp(1.0, 16.0).round() as i64));
            }
            if let Some(v) = get_num(&["player.debandThreshold", "player.deband_threshold"]) {
                set_str("deband-threshold", &format!("{}", v.clamp(0.0, 4096.0).round() as i64));
            }
            if let Some(v) = get_num(&["player.debandRange", "player.deband_range"]) {
                set_str("deband-range", &format!("{}", v.clamp(1.0, 64.0).round() as i64));
            }
            if let Some(v) = get_num(&["player.debandGrain", "player.deband_grain"]) {
                set_str("deband-grain", &format!("{}", v.clamp(0.0, 4096.0).round() as i64));
            }

            // Anime4K GLSL shaders (only enable on GPU OpenGL/EGL; force off in SW fallback)
            if render_api_now != "opengl" {
                set_str("glsl-shaders", "");
            } else if anime4k_mode.is_some() {
                if anime4k_paths.is_empty() {
                    set_str("glsl-shaders", "");
                } else {
                    set_str("glsl-shaders", &join_shader_paths(&anime4k_paths));
                }
            }

            // Audio
            if let Some(al) = get_str(&["player.audioLang", "player.audio_lang"]) {
                if !al.trim().is_empty() {
                    set_str("alang", al.trim());
                }
            }
            if let Some(pitch) = get_bool(&["player.audioPitch", "player.audio_pitch_correction"]) {
                set_str("audio-pitch-correction", if pitch { "yes" } else { "no" });
            }
            if let Some(ch) = get_str(&["player.audioChannels", "player.audio_channels"]) {
                if ["auto-safe", "auto", "stereo", "mono", "5.1", "7.1"].contains(&ch.as_str()) {
                    set_str("audio-channels", &ch);
                }
            }
            if let Some(cap) = get_num(&["player.volumeBoostCap", "player.volume_boost_cap"]) {
                set_str("volume-max", &format!("{}", cap.clamp(100.0, 300.0).round() as i64));
            }
            if let Some(delay_ms) = get_num(&["player.audioDelay", "player.audio_delay"]) {
                let delay_s = (delay_ms / 1000.0).clamp(-60.0, 60.0);
                set_str("audio-delay", &format!("{delay_s:.3}"));
            }

            // Subtitles
            if let Some(sl) = get_str(&["player.subLang", "player.sub_lang"]) {
                if !sl.trim().is_empty() {
                    set_str("slang", sl.trim());
                }
            }
            if let Some(sys_fonts) = get_bool(&["player.subSystemFonts", "player.sub_system_fonts"]) {
                set_str("sub-font-provider", if sys_fonts { "auto" } else { "none" });
            }
            if let Some(sf) = get_str(&["player.subFont", "player.sub_font"]) {
                if !sf.trim().is_empty() {
                    set_str("sub-font", sf.trim());
                }
            }
            if let Some(fs) = get_num(&["player.subFontSize", "player.sub_font_size"]) {
                set_str("sub-font-size", &format!("{}", fs.clamp(16.0, 120.0).round() as i64));
            }
            if let Some(sc) = get_num(&["player.subScale", "player.sub_scale"]) {
                set_str("sub-scale", &format!("{:.2}", sc.clamp(0.25, 4.0)));
            }
            if let Some(bs) = get_num(&["player.subBorderSize", "player.sub_border_size"]) {
                set_str("sub-border-size", &format!("{:.2}", bs.clamp(0.0, 10.0)));
            }
            if let Some(style) = get_str(&["player.subBorderStyle", "player.sub_border_style"]) {
                let low = style.trim().to_ascii_lowercase();
                if ["outline-and-shadow", "opaque-box", "background-box"].contains(&low.as_str()) {
                    set_str("sub-border-style", &low);
                }
            }
            if let Some(so) = get_num(&["player.subShadowOffset", "player.sub_shadow_offset"]) {
                set_str("sub-shadow-offset", &format!("{}", so.clamp(0.0, 10.0).round() as i64));
            }
            if let Some(c) = get_str(&["player.subTextColor", "player.sub_text_color"])
                .and_then(|s| normalize_mpv_color(&s))
            {
                set_str("sub-color", &c);
            }
            if let Some(c) = get_str(&["player.subBorderColor", "player.sub_border_color"])
                .and_then(|s| normalize_mpv_color(&s))
            {
                set_str("sub-border-color", &c);
            }
            if let Some(c) = get_str(&["player.subBgColor", "player.sub_bg_color"])
                .and_then(|s| normalize_mpv_color(&s))
            {
                set_str("sub-back-color", &c);
            }
            if let Some(j) = get_str(&["player.subJustify", "player.sub_justify"]) {
                let low = j.trim().to_ascii_lowercase();
                if ["auto", "left", "center", "right"].contains(&low.as_str()) {
                    set_str("sub-justify", &low);
                }
            }
            if let Some(ao) = get_str(&["player.subAssOverride", "player.sub_ass_override"]) {
                let low = ao.trim().to_ascii_lowercase();
                if ["no", "yes", "scale", "force", "strip"].contains(&low.as_str()) {
                    set_str("sub-ass-override", &low);
                }
            }
            if let Some(sb) = get_bool(&["player.subBold", "player.sub_bold"]) {
                set_str("sub-bold", if sb { "yes" } else { "no" });
            }
            if let Some(si) = get_bool(&["player.subItalic", "player.sub_italic"]) {
                set_str("sub-italic", if si { "yes" } else { "no" });
            }
            if let Some(sp) = get_num(&["player.subPos", "player.sub_pos"]) {
                set_str("sub-pos", &format!("{}", sp.clamp(0.0, 100.0).round() as i64));
            }
            if let Some(sd) = get_num(&["player.subDelay", "player.sub_delay"]) {
                set_str("sub-delay", &format!("{:.2}", sd.clamp(-60.0, 60.0)));
            }
            if let Some(ssd) = get_num(&["player.subSecondaryDelay", "player.sub_secondary_delay"]) {
                set_str("secondary-sub-delay", &format!("{:.2}", ssd.clamp(-60.0, 60.0)));
            }
            if let Some(ss) = get_num(&["player.subSpeed", "player.sub_speed"]) {
                set_str("sub-speed", &format!("{:.2}", ss.clamp(0.25, 4.0)));
            }
            if let Some(sbb) = get_bool(&["player.subBlackBars", "player.sub_black_bars"]) {
                set_str("sub-use-margins", if sbb { "yes" } else { "no" });
            }

            // Playback & video color controls
            if let Some(spd) = get_num(&["player.speed"]) {
                set_str("speed", &format!("{:.2}", spd.clamp(0.25, 4.0)));
            }
            if let Some(asp) = get_str(&["player.aspect"]) {
                let (override_val, panscan_val, keep_val) = resolve_aspect_props(&asp);
                set_str("video-aspect-override", override_val);
                set_str("panscan", panscan_val);
                set_str("keepaspect", keep_val);
            }
            for (keys, prop) in [
                (&["player.brightness"][..], "brightness"),
                (&["player.contrast"][..], "contrast"),
                (&["player.saturation"][..], "saturation"),
                (&["player.gamma"][..], "gamma"),
                (&["player.hue"][..], "hue"),
            ] {
                if let Some(val) = get_num(keys) {
                    set_str(prop, &format!("{}", val.clamp(-100.0, 100.0).round() as i64));
                }
            }
            if get_bool(&["player.rememberBrightness"]).unwrap_or(false) {
                if let Some(lb) = get_num(&["player.lastBrightness"]) {
                    set_str("brightness", &format!("{}", lb.clamp(-100.0, 100.0).round() as i64));
                }
            }

            // Sanitized custom mpv.conf lines
            let allow_scripts =
                get_bool(&["player.mpvScripts", "player.mpv_scripts"]).unwrap_or(false);
            if let Some(conf) = get_str(&["player.mpvConf", "player.mpv_conf"]) {
                for line in conf.lines() {
                    let l = line.trim();
                    if l.is_empty() || l.starts_with('#') {
                        continue;
                    }
                    if let Some((k, v)) = l.split_once('=') {
                        let key = k.trim().trim_start_matches('-');
                        if !is_mpv_conf_key_allowed(key, allow_scripts) {
                            new_notes.push(format!("mpv.conf ignorou opção bloqueada: {key}"));
                            continue;
                        }
                        set_str(key, v.trim());
                    }
                }
            }
        }
        drop(guard);
        if let Ok(mut ng) = self.notes.lock() {
            *ng = new_notes;
        }
        // Re-render current frame immediately so Anime4K/deband/color changes apply even while paused.
        self.force_render_once.store(true, Ordering::Release);
        self.wake_render_loop();
    }

    fn wake_render_loop(&self) {
        let (_, cvar) = &*self.render_wake;
        cvar.notify_all();
    }

    fn stop_and_join_render_loop(&self) {
        self.playing.store(false, Ordering::SeqCst);
        self.paused.store(false, Ordering::SeqCst);
        self.wake_render_loop();
    }

    fn start_render_loop(&self) {
        self.force_render_once.store(true, Ordering::Release);
        self.wake_render_loop();
    }

    pub fn load(
        &self,
        source: &str,
        title: &str,
        start_seconds: f64,
        subtitle_paths: &[String],
        headers: &HashMap<String, String>,
    ) -> Result<EmbeddedPlayerStatus, String> {
        self.ensure_initialized()?;
        let t_start = std::time::Instant::now();
        if let Ok(mut ls) = self.load_started_at.lock() {
            *ls = Some(t_start);
        }
        self.open_base_seq.store(self.frame_seq.load(Ordering::Acquire), Ordering::Release);
        self.t_first_frame_ms.store(0, Ordering::Relaxed);
        self.t_loadfile_ms.store(0, Ordering::Relaxed);
        if let Ok(mut le) = self.last_error.lock() {
            *le = None;
        }
        {
            let mut guard = self.runtime.lock().map_err(|_| "MPV lock poisoned")?;
            let rt = guard.as_mut().unwrap();
            unsafe {
                let set_str = |k: &str, v: &str| {
                    if let (Ok(ck), Ok(cv)) = (CString::new(k), CString::new(v)) {
                        (rt.fn_set_prop_str)(rt.ctx, ck.as_ptr(), cv.as_ptr());
                    }
                };
                // Reset per-source HTTP headers so previous episode/host values never leak,
                // while preserving a browser-like default User-Agent when none is provided.
                set_str("referrer", "");
                set_str("user-agent", DEFAULT_HTTP_USER_AGENT);
                let mut extra_headers = Vec::new();
                for (k, v) in headers {
                    let kl = k.to_ascii_lowercase();
                    if kl == "referer" || kl == "referrer" {
                        set_str("referrer", v);
                    } else if kl == "user-agent" {
                        set_str("user-agent", v);
                    } else if !v.trim().is_empty() {
                        extra_headers.push(format!("{k}: {v}"));
                    }
                }
                if !extra_headers.is_empty() {
                    set_str("http-header-fields", &extra_headers.join(","));
                } else {
                    set_str("http-header-fields", "");
                }
                if start_seconds > 1.0 {
                    set_str("start", &format!("{start_seconds:.1}"));
                } else {
                    set_str("start", "0");
                }
                set_str("demuxer-lavf-o", build_demuxer_lavf_o(source));
                let c_cmd = CString::new("loadfile").unwrap();
                let c_src = CString::new(source).map_err(|_| "URL/caminho inválido")?;
                let mut argv = [c_cmd.as_ptr(), c_src.as_ptr(), std::ptr::null()];
                let rc = (rt.fn_command)(rt.ctx, argv.as_mut_ptr());
                if rc < 0 {
                    return Err(format!("mpv loadfile falhou (code {rc})"));
                }
                self.t_loadfile_ms.store(t_start.elapsed().as_millis() as u64, Ordering::Relaxed);
                for sub in subtitle_paths {
                    if !sub.trim().is_empty() {
                        if let Ok(cs) = CString::new(sub.trim()) {
                            let ca = CString::new("sub-add").unwrap();
                            let mut sargv = [ca.as_ptr(), cs.as_ptr(), std::ptr::null()];
                            (rt.fn_command)(rt.ctx, sargv.as_mut_ptr());
                        }
                    }
                }
                set_str("pause", "no");
                if let Ok(mut t) = rt.title.lock() {
                    *t = title.to_string();
                }
                rt.playing.store(true, Ordering::SeqCst);
            }
        }
        self.playing.store(true, Ordering::SeqCst);
        self.paused.store(false, Ordering::SeqCst);
        self.start_render_loop();
        self.wake_render_loop();
        Ok(self.status())
    }

    pub fn action(&self, action: &str, value: &str) -> Result<EmbeddedPlayerStatus, String> {
        let mut should_stop_loop = false;
        let mut should_wake = false;
        {
            let guard = self.runtime.lock().map_err(|_| "MPV lock poisoned")?;
            let Some(rt) = guard.as_ref() else {
                return Ok(self.status_from_none());
            };
            unsafe {
                let set_str = |k: &str, v: &str| {
                    if let (Ok(ck), Ok(cv)) = (CString::new(k), CString::new(v)) {
                        (rt.fn_set_prop_str)(rt.ctx, ck.as_ptr(), cv.as_ptr());
                    }
                };
                match action {
                "toggle_pause" => {
                    let c = CString::new("cycle").unwrap();
                    let p = CString::new("pause").unwrap();
                    let mut argv = [c.as_ptr(), p.as_ptr(), std::ptr::null()];
                    (rt.fn_command)(rt.ctx, argv.as_mut_ptr());
                    let mut pv: c_int = 0;
                    let cn = CString::new("pause").unwrap();
                    if (rt.fn_get_prop)(rt.ctx, cn.as_ptr(), MPV_FORMAT_FLAG, (&mut pv as *mut c_int) as *mut c_void) == 0 {
                        let is_paused = pv != 0;
                        self.paused.store(is_paused, Ordering::Release);
                        should_wake = !is_paused;
                    }
                }
                "pause" => {
                    let want = matches!(value.trim().to_ascii_lowercase().as_str(), "1" | "true" | "yes" | "on");
                    set_str("pause", if want { "yes" } else { "no" });
                    self.paused.store(want, Ordering::Release);
                    should_wake = !want;
                }
                "toggle_mute" => {
                    let c = CString::new("cycle").unwrap();
                    let p = CString::new("mute").unwrap();
                    let mut argv = [c.as_ptr(), p.as_ptr(), std::ptr::null()];
                    (rt.fn_command)(rt.ctx, argv.as_mut_ptr());
                }
                "seek_relative" => {
                    let c = CString::new("seek").unwrap();
                    let v = CString::new(value).unwrap_or_else(|_| CString::new("0").unwrap());
                    let m = CString::new("relative").unwrap();
                    let mut argv = [c.as_ptr(), v.as_ptr(), m.as_ptr(), std::ptr::null()];
                    (rt.fn_command)(rt.ctx, argv.as_mut_ptr());
                    self.force_render_once.store(true, Ordering::Release);
                    should_wake = true;
                }
                "seek_absolute" => {
                    let c = CString::new("seek").unwrap();
                    let v = CString::new(value).unwrap_or_else(|_| CString::new("0").unwrap());
                    let m = CString::new("absolute").unwrap();
                    let mut argv = [c.as_ptr(), v.as_ptr(), m.as_ptr(), std::ptr::null()];
                    (rt.fn_command)(rt.ctx, argv.as_mut_ptr());
                    self.force_render_once.store(true, Ordering::Release);
                    should_wake = true;
                }
                "set_speed" => set_str("speed", value),
                "set_volume" => set_str("volume", value),
                "set_aid" => set_str("aid", value),
                "set_sid" => set_str("sid", if value == "0" { "no" } else { value }),
                "set_secondary_sub" => set_str("secondary-sid", if value == "0" || value.eq_ignore_ascii_case("no") { "no" } else { value }),
                "set_quality_profile" => {
                    let profile = MpvQualityProfile::parse(value);
                    let is_sw = probe_gpu_hwdec_profile().is_software_fallback;
                    let (scale, cscale, dscale, deband, max_bytes) = profile.mpv_tuning(is_sw);
                    set_str("scale", scale);
                    set_str("cscale", cscale);
                    set_str("dscale", dscale);
                    set_str("deband", deband);
                    set_str("demuxer-max-bytes", max_bytes);
                }
                "set_hwdec" => {
                    let allowed = [
                        "auto-copy", "vaapi-copy", "vulkan-copy", "d3d11va-copy", "dxva2-copy",
                        "nvdec-copy", "no",
                    ];
                    if allowed.contains(&value) {
                        set_str("hwdec", value);
                    }
                }
                "set_audio_delay" => set_str("audio-delay", value),
                "set_pitch_correction" => set_str(
                    "audio-pitch-correction",
                    if value == "yes" || value == "true" || value == "1" { "yes" } else { "no" },
                ),
                "set_sub_delay" => set_str("sub-delay", value),
                "set_secondary_sub_delay" => set_str("secondary-sub-delay", value),
                "set_sub_speed" => {
                    if let Ok(v) = value.parse::<f64>() {
                        set_str("sub-speed", &format!("{:.2}", v.clamp(0.25, 4.0)));
                    }
                }
                "set_aspect" => {
                    let (override_val, panscan_val, keep_val) = resolve_aspect_props(value);
                    set_str("video-aspect-override", override_val);
                    set_str("panscan", panscan_val);
                    set_str("keepaspect", keep_val);
                }
                "set_brightness" | "set_contrast" | "set_saturation" | "set_gamma" | "set_hue" => {
                    let prop = &action[4..];
                    if let Ok(v) = value.parse::<f64>() {
                        set_str(prop, &format!("{}", v.clamp(-100.0, 100.0).round() as i64));
                    }
                }
                "set_chapter" => {
                    if let Ok(idx) = value.parse::<i64>() {
                        if idx >= 0 {
                            set_str("chapter", &idx.to_string());
                        }
                    }
                }
                "screenshot" => {
                    let mode = if value == "subtitles" || value == "sub" { "subtitles" } else { "video" };
                    if let Ok(path) = build_screenshot_path() {
                        let path_str = path.to_string_lossy().to_string();
                        if let (Ok(cc), Ok(cp), Ok(cm)) = (
                            CString::new("screenshot-to-file"),
                            CString::new(path_str.as_str()),
                            CString::new(mode),
                        ) {
                            let mut argv = [cc.as_ptr(), cp.as_ptr(), cm.as_ptr(), std::ptr::null()];
                            let rc = (rt.fn_command)(rt.ctx, argv.as_mut_ptr());
                            if rc >= 0 {
                                if let Ok(mut g) = self.last_screenshot_path.lock() {
                                    *g = Some(path_str);
                                }
                            }
                        }
                    }
                }
                "set_deband" => {
                    set_str("deband", if value == "yes" || value == "true" || value == "1" { "yes" } else { "no" });
                    self.force_render_once.store(true, Ordering::Release);
                    should_wake = true;
                }
                "add_sub" => {
                    if !value.trim().is_empty() {
                        let c = CString::new("sub-add").unwrap();
                        if let Ok(vp) = CString::new(value.trim()) {
                            let mode = CString::new("select").unwrap();
                            let mut argv = [c.as_ptr(), vp.as_ptr(), mode.as_ptr(), std::ptr::null()];
                            (rt.fn_command)(rt.ctx, argv.as_mut_ptr());
                        }
                    }
                }
                "set_zoom" => {
                    set_str("video-zoom", value);
                    self.force_render_once.store(true, Ordering::Release);
                    should_wake = true;
                }
                    "stop" => {
                        let c = CString::new("stop").unwrap();
                        let mut argv = [c.as_ptr(), std::ptr::null()];
                        (rt.fn_command)(rt.ctx, argv.as_mut_ptr());
                        rt.playing.store(false, Ordering::SeqCst);
                        self.playing.store(false, Ordering::SeqCst);
                        self.paused.store(false, Ordering::SeqCst);
                        should_stop_loop = true;
                    }
                    _ => {}
                }
            }
        }
        if should_stop_loop {
            self.stop_and_join_render_loop();
        } else if should_wake {
            self.wake_render_loop();
        }
        Ok(self.status())
    }

    fn status_from_none(&self) -> EmbeddedPlayerStatus {
        let loaded = self.loaded_path.lock().ok().and_then(|g| g.clone());
        let last_err = self.last_error.lock().ok().and_then(|g| g.clone());
        EmbeddedPlayerStatus {
            embedded_available: loaded.is_some() || self.backend_path.is_some(),
            backend_name: loaded
                .or_else(|| self.backend_path.clone())
                .unwrap_or_else(|| "libmpv".into()),
            frame_seq: self.frame_seq.load(Ordering::Acquire),
            error: last_err,
            ..Default::default()
        }
    }

    pub fn status(&self) -> EmbeddedPlayerStatus {
        let Ok(guard) = self.runtime.lock() else {
            return self.status_from_none();
        };
        let Some(rt) = guard.as_ref() else {
            return self.status_from_none();
        };
        unsafe {
            let get_f64 = |name: &str| -> f64 {
                let mut v: f64 = 0.0;
                let cn = CString::new(name).unwrap();
                if (rt.fn_get_prop)(rt.ctx, cn.as_ptr(), MPV_FORMAT_DOUBLE, (&mut v as *mut f64) as *mut c_void) == 0 {
                    v
                } else {
                    0.0
                }
            };
            let get_flag = |name: &str| -> bool {
                let mut v: c_int = 0;
                let cn = CString::new(name).unwrap();
                if (rt.fn_get_prop)(rt.ctx, cn.as_ptr(), MPV_FORMAT_FLAG, (&mut v as *mut c_int) as *mut c_void) == 0 {
                    v != 0
                } else {
                    false
                }
            };
            let get_i64 = |name: &str| -> i64 {
                let mut v: i64 = -1;
                let cn = CString::new(name).unwrap();
                if (rt.fn_get_prop)(rt.ctx, cn.as_ptr(), MPV_FORMAT_INT64, (&mut v as *mut i64) as *mut c_void) == 0 {
                    v
                } else {
                    -1
                }
            };
            let get_str = |name: &str| -> String {
                let mut p: *mut c_char = std::ptr::null_mut();
                let cn = CString::new(name).unwrap();
                if (rt.fn_get_prop)(rt.ctx, cn.as_ptr(), MPV_FORMAT_STRING, (&mut p as *mut *mut c_char) as *mut c_void) == 0 && !p.is_null() {
                    let s = CStr::from_ptr(p).to_string_lossy().into_owned();
                    (rt.fn_free)(p as *mut c_void);
                    s
                } else {
                    String::new()
                }
            };

            let mut audio_tracks = Vec::new();
            let mut subtitle_tracks = Vec::new();
            let tc = get_i64("track-list/count");
            if tc > 0 {
                for i in 0..tc.min(32) {
                    let t_type = get_str(&format!("track-list/{i}/type"));
                    let t_id = get_i64(&format!("track-list/{i}/id"));
                    let t_title = get_str(&format!("track-list/{i}/title"));
                    let t_lang = get_str(&format!("track-list/{i}/lang"));
                    if t_type == "audio" {
                        audio_tracks.push(TrackInfo { id: t_id, title: t_title, lang: t_lang });
                    } else if t_type == "sub" {
                        subtitle_tracks.push(TrackInfo { id: t_id, title: t_title, lang: t_lang });
                    }
                }
            }

            let mut chapters = Vec::new();
            let cc = get_i64("chapter-list/count");
            if cc > 0 {
                for i in 0..cc.min(64) {
                    let title = get_str(&format!("chapter-list/{i}/title"));
                    let time_sec = get_f64(&format!("chapter-list/{i}/time"));
                    chapters.push(ChapterInfo {
                        title: if title.is_empty() { format!("Capítulo {}", i + 1) } else { title },
                        time_sec,
                    });
                }
            }

            let hwdec = get_str("hwdec-current");
            let is_playing = rt.playing.load(Ordering::Acquire);
            let is_paused = get_flag("pause");
            let prev_paused = self.paused.swap(is_paused, Ordering::Release);
            if is_playing && prev_paused && !is_paused {
                self.wake_render_loop();
            }
            let title = rt.title.lock().map(|t| t.clone()).unwrap_or_default();
            let last_shot = self.last_screenshot_path.lock().ok().and_then(|g| g.clone());
            EmbeddedPlayerStatus {
                embedded_available: true,
                backend_name: "libmpv".into(),
                playing: is_playing,
                paused: is_paused,
                title,
                position_sec: get_f64("time-pos"),
                duration_sec: get_f64("duration"),
                volume: get_f64("volume"),
                muted: get_flag("mute"),
                speed: {
                    let s = get_f64("speed");
                    if s > 0.0 { s } else { 1.0 }
                },
                hwdec_current: if hwdec.is_empty() { "sw".into() } else { hwdec },
                gpu_renderer: self.gpu_renderer.lock().map(|g| g.clone()).unwrap_or_default(),
                width: self.target_w.load(Ordering::Relaxed),
                height: self.target_h.load(Ordering::Relaxed),
                frame_seq: self.frame_seq.load(Ordering::Acquire),
                audio_tracks,
                subtitle_tracks,
                active_audio: get_i64("aid"),
                active_sub: get_i64("sid"),
                chapters,
                active_chapter: get_i64("chapter"),
                video_codec: get_str("video-codec"),
                audio_codec: get_str("audio-codec-name"),
                fps: get_f64("estimated-vf-fps"),
                cache_duration_sec: get_f64("demuxer-cache-duration"),
                dropped_frames: get_i64("frame-drop-count").max(0),
                video_width: get_i64("video-params/w").max(0),
                video_height: get_i64("video-params/h").max(0),
                brightness: get_i64("brightness").clamp(-100, 100),
                contrast: get_i64("contrast").clamp(-100, 100),
                saturation: get_i64("saturation").clamp(-100, 100),
                gamma: get_i64("gamma").clamp(-100, 100),
                hue: get_i64("hue").clamp(-100, 100),
                audio_delay: get_f64("audio-delay"),
                sub_secondary_delay: get_f64("secondary-sub-delay"),
                active_secondary_sub: get_i64("secondary-sid"),
                last_screenshot_path: last_shot,
                error: self.last_error.lock().ok().and_then(|g| g.clone()),
                t_loadfile_ms: self.t_loadfile_ms.load(Ordering::Relaxed),
                t_first_frame_ms: self.t_first_frame_ms.load(Ordering::Relaxed),
            }
        }
    }

    pub fn shutdown(&self) {
        self.playing.store(false, Ordering::SeqCst);
        self.paused.store(false, Ordering::SeqCst);
        self.stop_and_join_render_loop();
        if let Ok(mut g) = self.runtime.lock() {
            *g = None;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[cfg(unix)]
    #[test]
    fn mpv_create_succeeds_after_non_c_locale() {
        // Reproduce the exact owner bug: non-C numeric locale before mpv initialization!
        unsafe {
            libc::setlocale(libc::LC_NUMERIC, b"en_CA.UTF-8\0".as_ptr() as *const c_char);
        }
        let ctrl = EmbeddedMpvController::new();
        if let Err(e) = ctrl.ensure_initialized() {
            // Skip cleanly only if host container lacks libmpv shared library
            if e.contains("indisponível") {
                return;
            }
            panic!("ensure_initialized failed under non-C locale: {e}");
        }
        assert!(ctrl.status().embedded_available);
        ctrl.shutdown();
    }

    #[cfg(target_os = "linux")]
    #[test]
    fn linux_candidates_prioritize_appdir_mpv_versions() {
        let appdir = Path::new("/tmp/fake-appdir");
        let exe_dir = Path::new("/tmp/fake-appdir/usr/bin");
        let cands = find_libmpv_candidates_for(Some(appdir), Some(exe_dir));
        assert_eq!(cands[0], PathBuf::from("/tmp/fake-appdir/usr/lib/mpv/libmpv.so.2"));
        assert_eq!(cands[1], PathBuf::from("/tmp/fake-appdir/usr/lib/mpv/libmpv.so.1"));
        assert_eq!(cands[2], PathBuf::from("/tmp/fake-appdir/usr/lib/mpv/libmpv.so"));
        assert_eq!(cands[3], PathBuf::from("/tmp/fake-appdir/usr/lib/libmpv.so.2"));
        assert_eq!(cands[4], PathBuf::from("/tmp/fake-appdir/usr/lib/libmpv.so"));
        assert_eq!(cands[5], PathBuf::from("/app/lib/mpv/libmpv.so.2"));
    }

    #[test]
    fn candidate_errors_surface_existing_bundled_error_first() {
        let attempts = vec![
            (
                PathBuf::from("/tmp/AppDir/usr/lib/mpv/libmpv.so.2"),
                true,
                "libjack.so.0: cannot open shared object file".to_string(),
            ),
            (
                PathBuf::from("libmpv.so"),
                false,
                "libmpv.so: cannot open shared object file".to_string(),
            ),
        ];
        let msg = format_candidate_errors(&attempts);
        assert!(msg.starts_with("/tmp/AppDir/usr/lib/mpv/libmpv.so.2: libjack.so.0"));
        assert!(msg.contains("libmpv.so: cannot open shared object file"));
    }

    #[test]
    fn mpv_conf_sanitizer_blocks_dangerous_options() {
        for bad in [
            "run",
            "--run",
            "RUN",
            "load-script",
            "load-scripts",
            "script",
            "scripts",
            "script-opts",
            "include",
            "input-ipc-server",
            "ytdl",
            "ytdl-raw-options",
            "vo",
            "gpu-api",
        ] {
            assert!(!is_mpv_conf_key_allowed(bad, false), "should block {bad}");
        }
        assert!(is_mpv_conf_key_allowed("profile", false));
        assert!(is_mpv_conf_key_allowed("scale", false));
        assert!(is_mpv_conf_key_allowed("dither-depth", false));
        assert!(is_mpv_conf_key_allowed("load-script", true));
        assert!(is_mpv_conf_key_allowed("script", true));
        assert!(!is_mpv_conf_key_allowed("run", true));
        assert!(!is_mpv_conf_key_allowed("include", true));
        assert!(!is_mpv_conf_key_allowed("input-ipc-server", true));
        assert!(!is_mpv_conf_key_allowed("vo", true));
    }

    #[test]
    fn gpu_hwdec_profile_and_anime4k_guard() {
        let p = probe_gpu_hwdec_profile();
        assert!(!p.hwdec_list.is_empty());
        assert!(!p.driver_hint.is_empty());
        let sw_prof = GpuHwdecProfile {
            hwdec_list: "no".into(),
            driver_hint: "software-gl".into(),
            is_software_fallback: true,
            is_nixos: false,
            detected_gpus: Vec::new(),
            reason: "sw".into(),
        };
        assert!(should_guard_anime4k("opengl", &sw_prof).is_some());
        assert!(should_guard_anime4k("sw", &GpuHwdecProfile {
            hwdec_list: "vaapi-copy,no".into(),
            driver_hint: "intel-iHD".into(),
            is_software_fallback: false,
            is_nixos: false,
            detected_gpus: Vec::new(),
            reason: "hw".into(),
        }).is_some());
        assert!(should_guard_anime4k("opengl", &GpuHwdecProfile {
            hwdec_list: "vaapi-copy,no".into(),
            driver_hint: "intel-iHD".into(),
            is_software_fallback: false,
            is_nixos: false,
            detected_gpus: Vec::new(),
            reason: "hw".into(),
        }).is_none());
    }

    #[test]
    fn multi_gpu_and_nixos_intel_arc_profile_selection() {
        let hybrid_amd_arc = vec![
            DetectedGpuInfo { card: "card0".into(), vendor: "0x1002".into(), driver: "amdgpu".into(), boot_vga: false, render_node: Some("renderD128".into()) },
            DetectedGpuInfo { card: "card1".into(), vendor: "0x8086".into(), driver: "xe".into(), boot_vga: true, render_node: Some("renderD129".into()) },
        ];
        let nix_arc = select_gpu_hwdec_profile(&hybrid_amd_arc, "", "", true, false, true, true, true, false, false);
        assert_eq!(nix_arc.driver_hint, "nixos-intel-arc-xe");
        assert_eq!(nix_arc.hwdec_list, "no");
        assert!(nix_arc.is_software_fallback);
        assert_eq!(nix_arc.detected_gpus.len(), 2);
        let nix_arc_forced = select_gpu_hwdec_profile(&hybrid_amd_arc, "", "", true, false, true, true, true, false, true);
        assert_eq!(nix_arc_forced.hwdec_list, "vaapi-copy,auto-copy,no");
        assert!(!nix_arc_forced.is_software_fallback);
        let arch_arc = select_gpu_hwdec_profile(&hybrid_amd_arc, "", "", true, false, false, true, true, false, false);
        assert_eq!(arch_arc.driver_hint, "intel-arc-xe");
        assert_eq!(arch_arc.hwdec_list, "vaapi-copy,auto-copy,no");
        let hybrid_nv = vec![
            DetectedGpuInfo { card: "card0".into(), vendor: "0x8086".into(), driver: "i915".into(), boot_vga: true, render_node: Some("renderD128".into()) },
            DetectedGpuInfo { card: "card1".into(), vendor: "0x10de".into(), driver: "nvidia".into(), boot_vga: false, render_node: Some("renderD129".into()) },
        ];
        let nv_prof = select_gpu_hwdec_profile(&hybrid_nv, "", "1", true, false, false, true, false, true, false);
        assert_eq!(nv_prof.driver_hint, "nvidia-nvdec");
        assert_eq!(nv_prof.hwdec_list, "nvdec-copy,auto-copy,no");
        let sw_prof = select_gpu_hwdec_profile(&hybrid_nv, "", "", false, false, false, true, false, false, true);
        assert_eq!(sw_prof.hwdec_list, "no");
        assert!(sw_prof.is_software_fallback);
    }

    #[test]
    fn anime4k_resolver_handles_off_and_glsl_files() {
        let dir = std::env::temp_dir().join(format!("nox_mpv_shaders_test_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("Anime4K_Clamp_Highlights.glsl"), "// s").unwrap();
        std::fs::write(dir.join("Anime4K_Restore_CNN_M.glsl"), "// s").unwrap();
        std::fs::write(dir.join("README.txt"), "ignore").unwrap();

        let (off, off_note) = resolve_anime4k_shaders("OFF", Some(&dir));
        assert!(off.is_empty());
        assert!(off_note.is_none());

        let (fast, fast_note) = resolve_anime4k_shaders("FAST", Some(&dir));
        assert_eq!(fast.len(), 2);
        assert!(fast_note.is_none());

        // Recursive subdirectory lookup (e.g. extracted shaders/ folder)
        let nested = dir.join("shaders");
        std::fs::create_dir_all(&nested).unwrap();
        std::fs::write(nested.join("Anime4K_Upscale_CNN_x2_M.glsl"), "// s").unwrap();
        let (fast_rec, fast_rec_note) = resolve_anime4k_shaders("MODE_A", Some(&dir));
        assert_eq!(fast_rec.len(), 3);
        assert!(fast_rec_note.is_none());

        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn diagnostics_contains_expected_fields() {
        let ctrl = EmbeddedMpvController::new();
        let d = ctrl.diagnostics();
        for k in [
            "available", "backendPath", "renderApi", "gpuRenderer", "activeShadersCount",
            "osHint", "isNixos", "driverHint", "hwdecOrder", "hwdecSoftwareFallback",
            "hwdecDowngradeCount", "detectedGpus", "ao", "vdLavcThreads", "tLoadfileMs",
            "tFirstFrameMs", "appdir", "exeDir", "candidates", "lastError",
        ] {
            assert!(d.get(k).is_some(), "missing diagnostics key {k}");
        }
        assert!(d["candidates"].is_array());
        assert!(d["detectedGpus"].is_array());
        if let Ok(home) = std::env::var("HOME") {
            let trimmed = home.trim_end_matches('/');
            if !trimmed.is_empty() {
                assert!(!d.to_string().contains(trimmed), "diagnostics leaked raw HOME path");
            }
        }
    }

    #[test]
    fn color_and_aspect_helpers_validate_and_map() {
        assert_eq!(normalize_mpv_color("#aabbcc").as_deref(), Some("#AABBCC"));
        assert_eq!(normalize_mpv_color("80ff00aa").as_deref(), Some("#80FF00AA"));
        assert_eq!(normalize_mpv_color("red"), None);
        assert_eq!(normalize_mpv_color("#12345"), None);
        assert_eq!(resolve_aspect_props("stretch"), ("-1", "0.0", "no"));
        assert_eq!(resolve_aspect_props("crop"), ("-1", "1.0", "yes"));
        assert_eq!(resolve_aspect_props("16:9"), ("16:9", "0.0", "yes"));
        assert_eq!(resolve_aspect_props("fit"), ("-1", "0.0", "yes"));
        let def = EmbeddedPlayerStatus::default();
        assert!(!def.playing);
        assert_eq!(def.active_chapter, -1);
        assert_eq!(def.active_secondary_sub, -1);
        assert!(def.chapters.is_empty());
        assert_eq!(def.brightness, 0);
    }

    #[test]
    fn quality_profile_guards_software_fallback() {
        assert_eq!(MpvQualityProfile::parse("ECO"), MpvQualityProfile::Eco);
        assert_eq!(MpvQualityProfile::parse("equilibrado"), MpvQualityProfile::Balanced);
        assert_eq!(MpvQualityProfile::parse("high"), MpvQualityProfile::High);
        assert_eq!(MpvQualityProfile::parse("unknown"), MpvQualityProfile::Auto);
        let sw = MpvQualityProfile::High.mpv_tuning(true);
        assert_eq!(sw.0, "bilinear");
        assert_eq!(sw.3, "no");
        let hw = MpvQualityProfile::High.mpv_tuning(false);
        assert_eq!(hw.0, "ewa_lanczossharp");
        assert_eq!(hw.3, "yes");
    }

    #[test]
    fn mpv_c_abi_struct_layouts_match_libmpv_headers() {
        let ptr_sz = std::mem::size_of::<*const c_void>();
        assert_eq!(
            std::mem::size_of::<MpvOpenGlInitParams>(),
            3 * ptr_sz,
            "MpvOpenGlInitParams must include extra_exts (3 pointers = 24B on x86_64)"
        );
        assert_eq!(
            std::mem::offset_of!(MpvOpenGlInitParams, get_proc_address),
            0
        );
        assert_eq!(
            std::mem::offset_of!(MpvOpenGlInitParams, get_proc_address_ctx),
            ptr_sz
        );
        assert_eq!(
            std::mem::offset_of!(MpvOpenGlInitParams, extra_exts),
            2 * ptr_sz
        );
        assert_eq!(
            std::mem::size_of::<MpvOpenGlFbo>(),
            4 * std::mem::size_of::<c_int>()
        );
        assert_eq!(
            std::mem::size_of::<MpvRenderParam>(),
            2 * std::mem::size_of::<usize>()
        );
    }

    #[test]
    fn build_demuxer_lavf_o_scopes_disguised_hls_options_to_http_only() {
        let wl = "http,https,tls,tcp,crypto,data";
        assert_eq!(wl.len(), 30, "mpv %30% length prefix must match whitelist byte length");
        let http = build_demuxer_lavf_o("http://example.com/master.m3u8");
        let https = build_demuxer_lavf_o("  HTTPS://cdn.example.com/index.txt ");
        for opts in [http, https] {
            assert!(opts.contains("protocol_whitelist=%30%http,https,tls,tcp,crypto,data"));
            assert!(opts.contains("allowed_extensions=ALL"));
            assert!(opts.contains("allowed_segment_extensions=ALL"));
            assert!(opts.contains("extension_picky=0"));
            assert!(opts.contains("http_persistent=0"));
            assert!(!opts.contains("file,"));
            assert!(opts.contains("reconnect=1"));
        }
        for local in ["/home/user/video.mp4", "file:///tmp/master.m3u8", ""] {
            assert_eq!(
                build_demuxer_lavf_o(local),
                "reconnect=1,reconnect_streamed=1,reconnect_delay_max=2"
            );
        }
    }
}
