//! Thin native host for a side-loaded Concord kernel.
//!
//! Concord's Android library (`libconcord.so`) exports a C ABI, not mihomo's:
//! `concord_start`, `concord_set_platform_host`, `concord_open_callback`,
//! `concord_send`, `concord_close` and `concord_adopt_fd`. The host owns the
//! JNI glue: it forwards session messages to Kotlin, which speaks the JSON-RPC
//! protocol, and answers the platform callbacks (socket protect, uid/package
//! lookup) from the `TunInterface` the runtime already passes in.

use std::collections::HashMap;
use std::ffi::{c_char, c_int, c_void, CStr, CString};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{LazyLock, Mutex, OnceLock};

use jni::objects::{JObject, JString};
use jni::sys::{jboolean, jint, jlong};
use jni::EnvUnowned;

use super::{
    CallbackDispatchMessage, RTLD_NOLOAD, RTLD_NOW, cache_java_vm, callback_sender, dlopen, dlsym,
    rust_mark_socket_direct, rust_query_socket_owner_direct, to_global_callback_ptr,
};

type ThreadStart = unsafe extern "C" fn(*mut c_void);
type Deliver = unsafe extern "C" fn(*mut c_void, *const u8, usize) -> bool;
type Release = unsafe extern "C" fn(*mut c_void);

type StartFn = unsafe extern "C" fn(Option<ThreadStart>, *mut c_void) -> c_int;
type SetPlatformHostFn = unsafe extern "C" fn(*const PlatformHost) -> c_int;
type OpenCallbackFn = unsafe extern "C" fn(Deliver, *mut c_void, Option<Release>) -> u64;
type SendFn = unsafe extern "C" fn(u64, *const u8, usize) -> c_int;
type CloseFn = unsafe extern "C" fn(u64);
type AdoptFdFn = unsafe extern "C" fn(c_int) -> u64;

/// Mirrors `ConcordPlatformHost` in `bins/android/src/abi.rs`.
#[repr(C)]
struct PlatformHost {
    context: *mut c_void,
    protect: unsafe extern "C" fn(*mut c_void, c_int) -> bool,
    resolve_uid: unsafe extern "C" fn(*mut c_void, c_int, *const c_char, *const c_char) -> c_int,
    resolve_package: unsafe extern "C" fn(*mut c_void, c_int, *mut u8, usize) -> usize,
    release: Option<unsafe extern "C" fn(*mut c_void)>,
}

// SAFETY: the struct only holds function pointers and a null context; every
// callback is safe to call from any thread.
unsafe impl Send for PlatformHost {}
unsafe impl Sync for PlatformHost {}

struct Symbols {
    start: StartFn,
    set_platform_host: SetPlatformHostFn,
    open_callback: OpenCallbackFn,
    send: SendFn,
    close: CloseFn,
    adopt_fd: AdoptFdFn,
}

static SYMBOLS: OnceLock<Result<Symbols, String>> = OnceLock::new();
static CONCORD_ACTIVE: AtomicBool = AtomicBool::new(false);
static SESSION: AtomicU64 = AtomicU64::new(0);
static MESSAGE_CALLBACK: AtomicUsize = AtomicUsize::new(0);
static TUN_INTERFACE: AtomicUsize = AtomicUsize::new(0);
static PACKAGES: LazyLock<Mutex<HashMap<i32, String>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));

const PLATFORM_HOST: PlatformHost = PlatformHost {
    context: std::ptr::null_mut(),
    protect,
    resolve_uid,
    resolve_package,
    release: None,
};

fn load_symbols(library_path: &str) -> Result<Symbols, String> {
    let library = CString::new(library_path).map_err(|_| "invalid lib name".to_string())?;
    let start = CString::new("concord_start").map_err(|_| "invalid symbol name".to_string())?;
    let set_platform_host =
        CString::new("concord_set_platform_host").map_err(|_| "invalid symbol name".to_string())?;
    let open_callback =
        CString::new("concord_open_callback").map_err(|_| "invalid symbol name".to_string())?;
    let send = CString::new("concord_send").map_err(|_| "invalid symbol name".to_string())?;
    let close = CString::new("concord_close").map_err(|_| "invalid symbol name".to_string())?;
    let adopt_fd = CString::new("concord_adopt_fd").map_err(|_| "invalid symbol name".to_string())?;

    // SAFETY: dlopen with RTLD_NOLOAD only reports whether the side-loaded
    // library is already mapped; the fallback loads it by soname.
    let mut handle = unsafe { dlopen(library.as_ptr(), RTLD_NOW | RTLD_NOLOAD) };
    if handle.is_null() {
        handle = unsafe { dlopen(library.as_ptr(), RTLD_NOW) };
    }
    if handle.is_null() {
        return Err("open libconcord.so failed".to_string());
    }

    macro_rules! resolve {
        ($name:expr, $ty:ty, $label:literal) => {{
            // SAFETY: the symbol is null-checked before the cast.
            let pointer = unsafe { dlsym(handle, $name.as_ptr()) };
            if pointer.is_null() {
                return Err(concat!("resolve ", $label, " failed").to_string());
            }
            // SAFETY: the C ABI signature matches the exported Concord function.
            unsafe { std::mem::transmute::<*mut c_void, $ty>(pointer) }
        }};
    }

    Ok(Symbols {
        start: resolve!(start, StartFn, "concord_start"),
        set_platform_host: resolve!(
            set_platform_host,
            SetPlatformHostFn,
            "concord_set_platform_host"
        ),
        open_callback: resolve!(open_callback, OpenCallbackFn, "concord_open_callback"),
        send: resolve!(send, SendFn, "concord_send"),
        close: resolve!(close, CloseFn, "concord_close"),
        adopt_fd: resolve!(adopt_fd, AdoptFdFn, "concord_adopt_fd"),
    })
}

fn symbols() -> Option<&'static Symbols> {
    SYMBOLS.get().and_then(|symbols| symbols.as_ref().ok())
}

/// Whether the process runs a Concord kernel instead of mihomo.
pub(super) fn is_active() -> bool {
    CONCORD_ACTIVE.load(Ordering::Acquire)
}

/// Hands one JSON-RPC message from the Concord session to Kotlin.
pub(super) fn dispatch_message(env: &mut jni::Env<'_>, payload: &str) {
    let callback = MESSAGE_CALLBACK.load(Ordering::Acquire);
    let _ = super::dispatch_string_received(env, callback as *mut c_void, payload);
}

unsafe extern "C" fn deliver(_context: *mut c_void, data: *const u8, len: usize) -> bool {
    if data.is_null() {
        return true;
    }
    // SAFETY: the core hands over `len` readable bytes valid for this call.
    let payload = String::from_utf8_lossy(unsafe { std::slice::from_raw_parts(data, len) }).into_owned();
    match callback_sender() {
        // Blocking send: losing a message would desynchronise the JSON-RPC
        // session, so back-pressure is preferable to a silent drop.
        Some(sender) => sender
            .send(CallbackDispatchMessage::ConcordMessage { payload })
            .is_ok(),
        None => false,
    }
}

unsafe extern "C" fn protect(_context: *mut c_void, fd: c_int) -> bool {
    let tun = TUN_INTERFACE.load(Ordering::Acquire);
    if tun == 0 {
        return false;
    }
    rust_mark_socket_direct(tun as *mut c_void, fd);
    true
}

unsafe extern "C" fn resolve_uid(
    _context: *mut c_void,
    protocol: c_int,
    source: *const c_char,
    target: *const c_char,
) -> c_int {
    let tun = TUN_INTERFACE.load(Ordering::Acquire);
    if tun == 0 {
        return -1;
    }
    let raw = rust_query_socket_owner_direct(tun as *mut c_void, protocol, source, target);
    if raw.is_null() {
        return -1;
    }
    // SAFETY: the pointer is a NUL-terminated string allocated by strdup.
    let owner = unsafe { CStr::from_ptr(raw) }.to_string_lossy().into_owned();
    // SAFETY: strdup allocated it with malloc, so libc frees it.
    unsafe { super::free(raw.cast()) };

    let mut fields = owner.splitn(2, '\t');
    let uid = fields.next().and_then(|value| value.parse::<i32>().ok()).unwrap_or(-1);
    let package = fields.next().unwrap_or("");
    if uid >= 0 && !package.is_empty() && let Ok(mut packages) = PACKAGES.lock() {
        packages.insert(uid, package.to_string());
    }
    uid
}

unsafe extern "C" fn resolve_package(
    _context: *mut c_void,
    uid: c_int,
    buffer: *mut u8,
    capacity: usize,
) -> usize {
    let package = PACKAGES
        .lock()
        .ok()
        .and_then(|packages| packages.get(&uid).cloned())
        .unwrap_or_default();
    let bytes = package.as_bytes();
    if bytes.len() <= capacity && !buffer.is_null() {
        // SAFETY: the core provides a buffer of `capacity` writable bytes.
        unsafe { std::ptr::copy_nonoverlapping(bytes.as_ptr(), buffer, bytes.len()) };
    }
    bytes.len()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_github_lmfirefly_flycat_core_bridge_Bridge_nativeSetKernelKind<'local>(
    _env: EnvUnowned<'local>,
    _bridge: JObject<'local>,
    concord: jboolean,
) {
    CONCORD_ACTIVE.store(concord, Ordering::Release);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_github_lmfirefly_flycat_core_bridge_ConcordBridge_nativeAvailable<'local>(
    mut env: EnvUnowned<'local>,
    _bridge: JObject<'local>,
    library_path: JString<'local>,
) -> jboolean {
    env.with_env(|env| {
        let path = match library_path.try_to_string(env) {
            Ok(path) => path,
            Err(_) => {
                env.exception_clear();
                return Ok::<_, jni::errors::Error>(false);
            }
        };
        let Ok(path) = CString::new(path) else { return Ok(false) };
        // SAFETY: RTLD_NOLOAD only probes whether the library is mapped.
        let handle = unsafe { dlopen(path.as_ptr(), RTLD_NOW | RTLD_NOLOAD) };
        Ok(!handle.is_null())
    })
    .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_github_lmfirefly_flycat_core_bridge_ConcordBridge_nativeStart<'local>(
    mut env: EnvUnowned<'local>,
    _bridge: JObject<'local>,
    library_path: JString<'local>,
    callback: JObject<'local>,
) -> jboolean {
    env.with_env(|env| {
        cache_java_vm(env);
        let path = match library_path.try_to_string(env) {
            Ok(path) => path,
            Err(_) => {
                env.exception_clear();
                return Ok::<_, jni::errors::Error>(false);
            }
        };
        let symbols = match SYMBOLS.get_or_init(|| load_symbols(&path)) {
            Ok(symbols) => symbols,
            Err(_) => return Ok::<_, jni::errors::Error>(false),
        };
        CONCORD_ACTIVE.store(true, Ordering::Release);
        let Some(callback_ptr) = to_global_callback_ptr(env, callback) else {
            return Ok(false);
        };
        MESSAGE_CALLBACK.store(callback_ptr as usize, Ordering::Release);

        // SAFETY: the callbacks are safe to call from any Concord thread; the
        // context is unused.
        let started = unsafe { (symbols.start)(None, std::ptr::null_mut()) };
        if started != 0 {
            return Ok(false);
        }
        // SAFETY: `deliver` matches Concord's Deliver signature.
        let session = unsafe { (symbols.open_callback)(deliver, std::ptr::null_mut(), None) };
        if session == 0 {
            return Ok(false);
        }
        SESSION.store(session, Ordering::Release);
        Ok(true)
    })
    .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_github_lmfirefly_flycat_core_bridge_ConcordBridge_nativeSend<'local>(
    mut env: EnvUnowned<'local>,
    _bridge: JObject<'local>,
    message: JString<'local>,
) -> jboolean {
    env.with_env(|env| {
        let session = SESSION.load(Ordering::Acquire);
        if session == 0 {
            return Ok::<_, jni::errors::Error>(false);
        }
        let Some(symbols) = symbols() else { return Ok(false) };
        let text = match message.try_to_string(env) {
            Ok(text) => text,
            Err(_) => {
                env.exception_clear();
                return Ok(false);
            }
        };
        // SAFETY: `text` owns `text.len()` readable bytes.
        Ok(unsafe { (symbols.send)(session, text.as_ptr(), text.len()) } != 0)
    })
    .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_github_lmfirefly_flycat_core_bridge_ConcordBridge_nativeAdoptFd<'local>(
    _env: EnvUnowned<'local>,
    _bridge: JObject<'local>,
    fd: jint,
) -> jlong {
    let Some(symbols) = symbols() else { return 0 };
    // SAFETY: ownership of `fd` moves to the core on success.
    let handle = unsafe { (symbols.adopt_fd)(fd) };
    handle as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_github_lmfirefly_flycat_core_bridge_ConcordBridge_nativeSetPlatformHost<'local>(
    mut env: EnvUnowned<'local>,
    _bridge: JObject<'local>,
    tun: JObject<'local>,
) -> jboolean {
    env.with_env(|env| {
        let Some(symbols) = symbols() else {
            return Ok::<_, jni::errors::Error>(false);
        };
        let Some(pointer) = to_global_callback_ptr(env, tun) else {
            return Ok(false);
        };
        TUN_INTERFACE.store(pointer as usize, Ordering::Release);
        // SAFETY: the host struct outlives the core and its callbacks are thread-safe.
        Ok(unsafe { (symbols.set_platform_host)(&PLATFORM_HOST) } == 0)
    })
    .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_github_lmfirefly_flycat_core_bridge_ConcordBridge_nativeClearPlatformHost<'local>(
    _env: EnvUnowned<'local>,
    _bridge: JObject<'local>,
) {
    TUN_INTERFACE.store(0, Ordering::Release);
    if let Some(symbols) = symbols() {
        // SAFETY: a null host clears the registered one.
        let _ = unsafe { (symbols.set_platform_host)(std::ptr::null()) };
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_github_lmfirefly_flycat_core_bridge_ConcordBridge_nativeStop<'local>(
    _env: EnvUnowned<'local>,
    _bridge: JObject<'local>,
) {
    let session = SESSION.swap(0, Ordering::AcqRel);
    if session == 0 {
        return;
    }
    if let Some(symbols) = symbols() {
        // SAFETY: closing a session twice is harmless.
        unsafe { (symbols.close)(session) };
    }
}
