//! 供 Rust 内核适配器共享的最小 Shell ABI v3 绑定。
//! 布局必须与 `kernel/abi/kernel_abi.h` 保持同步。

use std::ffi::{c_char, c_void, CStr, CString};
use std::net::{IpAddr, SocketAddr};
use std::path::{Component, Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

pub const ABI_VERSION: u32 = 3;

pub const CAP_EBPF: u32 = 1 << 0;
pub const CAP_PREVIEW: u32 = 1 << 1;
pub const CAP_CONFIG_TEST: u32 = 1 << 2;
pub const CAP_UID_RULES: u32 = 1 << 3;
pub const CAP_UNIX_CONTROLLER: u32 = 1 << 4;
pub const CAP_HTTP_CONTROLLER: u32 = 1 << 5;
pub const CAP_CONFIG_PASSTHROUGH: u32 = 1 << 6;

/// # Safety
/// 在调用期间，shell 必须提供 `argc` 个有效的 C 参数字符串。
pub unsafe fn config_passthrough_requested(argc: i32, argv: *mut *mut c_char) -> bool {
    (1..argc).any(|index| {
        unsafe { CStr::from_ptr(*argv.add(index as usize)) }.to_bytes() == b"--config-passthrough"
    })
}

pub const OWNER_PACKAGE_CAPACITY: usize = 256;

#[repr(C)]
pub struct KernelDescriptor {
    pub abi_version: u32,
    pub size: u32,
    pub runtime: *const c_char,
    pub version: *const c_char,
    pub capabilities: u32,
}

// SAFETY: `runtime` 与 `version` 指向不可变的 `'static` C 字符串，且
// 描述符仅在构造后被读取。
unsafe impl Sync for KernelDescriptor {}

pub type ProtectFn = unsafe extern "C" fn(ctx: *mut c_void, fd: i32) -> bool;
pub type ResolveOwnerFn = unsafe extern "C" fn(
    ctx: *mut c_void,
    protocol: i32,
    src_ip: *const u8,
    src_len: usize,
    src_port: u16,
    dst_ip: *const u8,
    dst_len: usize,
    dst_port: u16,
    package: *mut c_char,
    package_capacity: usize,
) -> i32;
pub type LogFn = unsafe extern "C" fn(ctx: *mut c_void, level: i32, message: *const c_char);
pub type FatalFn = unsafe extern "C" fn(ctx: *mut c_void, message: *const c_char);

#[repr(C)]
pub struct KernelHost {
    pub size: u32,
    pub home: *const c_char,
    pub controller_sock: *const c_char,
    pub gateway: *const c_char,
    pub dns: *const c_char,
    pub stack: *const c_char,
    pub mode: *const c_char,
    pub config_path: *const c_char,
    pub sdk: i32,
    pub config: *const u8,
    pub config_len: usize,
    pub tun_fd: i32,
    pub protect: Option<ProtectFn>,
    pub resolve_owner: Option<ResolveOwnerFn>,
    pub log: Option<LogFn>,
    pub fatal: Option<FatalFn>,
    pub ctx: *mut c_void,
    pub controller_http: *const c_char,
    pub controller_secret: *const c_char,
}

const BASE_HOST_SIZE: usize = std::mem::offset_of!(KernelHost, controller_http);

pub struct Host<'a>(pub &'a KernelHost);

fn cstr(ptr: *const c_char) -> Option<String> {
    if ptr.is_null() {
        return None;
    }
    // SAFETY: shell 在整个运行期间保持 KernelHost 中的每个字符串有效。
    Some(unsafe { CStr::from_ptr(ptr) }.to_string_lossy().into_owned())
}

impl<'a> Host<'a> {
    pub fn home(&self) -> String {
        cstr(self.0.home).unwrap_or_default()
    }

    pub fn controller_sock(&self) -> Option<String> {
        cstr(self.0.controller_sock).filter(|value| !value.is_empty())
    }

    pub fn controller_http(&self) -> Option<String> {
        if (self.0.size as usize) < std::mem::size_of::<KernelHost>() {
            return None;
        }
        cstr(self.0.controller_http).filter(|value| !value.is_empty())
    }

    pub fn controller_secret(&self) -> Option<String> {
        if (self.0.size as usize) < std::mem::size_of::<KernelHost>() {
            return None;
        }
        cstr(self.0.controller_secret).filter(|value| !value.is_empty())
    }

    pub fn gateway(&self) -> String {
        cstr(self.0.gateway).unwrap_or_default()
    }

    pub fn dns(&self) -> String {
        cstr(self.0.dns).unwrap_or_default()
    }

    pub fn stack(&self) -> String {
        cstr(self.0.stack).unwrap_or_else(|| "gvisor".into())
    }

    pub fn mode(&self) -> String {
        cstr(self.0.mode).unwrap_or_else(|| "vpn".into())
    }

    pub fn config_path(&self) -> Option<String> {
        cstr(self.0.config_path).filter(|value| !value.is_empty())
    }

    pub fn sdk(&self) -> i32 {
        self.0.sdk
    }

    pub fn tun_fd(&self) -> i32 {
        self.0.tun_fd
    }

    pub fn config(&self) -> Vec<u8> {
        if self.0.config.is_null() || self.0.config_len == 0 {
            return Vec::new();
        }
        // SAFETY: shell 在整个调用期间拥有 config/config_len 的所有权。
        unsafe { std::slice::from_raw_parts(self.0.config, self.0.config_len) }.to_vec()
    }

    pub fn log(&self, level: i32, message: &str) {
        if let Some(callback) = self.0.log {
            if let Ok(message) = CString::new(message) {
                // SAFETY: 回调与 message 在本次调用期间有效。
                unsafe { callback(self.0.ctx, level, message.as_ptr()) };
            }
        }
    }

    pub fn fatal(&self, message: &str) {
        if let Some(callback) = self.0.fatal {
            if let Ok(message) = CString::new(message) {
                // SAFETY: 回调与 message 在本次调用期间有效。
                unsafe { callback(self.0.ctx, message.as_ptr()) };
            }
        }
    }

    pub fn protect(&self, fd: i32) -> bool {
        match self.0.protect {
            // SAFETY: 宿主回调契约允许任意适配器线程调用。
            Some(callback) => unsafe { callback(self.0.ctx, fd) },
            None => true,
        }
    }

    pub fn resolve_owner(
        &self,
        protocol: i32,
        source: SocketAddr,
        target: SocketAddr,
    ) -> Option<(i32, String)> {
        let callback = self.0.resolve_owner?;
        let (src_ip, src_port) = match source.ip() {
            std::net::IpAddr::V4(ip) => (ip.octets().to_vec(), source.port()),
            std::net::IpAddr::V6(ip) => (ip.octets().to_vec(), source.port()),
        };
        let (dst_ip, dst_port) = match target.ip() {
            std::net::IpAddr::V4(ip) => (ip.octets().to_vec(), target.port()),
            std::net::IpAddr::V6(ip) => (ip.octets().to_vec(), target.port()),
        };
        let mut package = [0u8; OWNER_PACKAGE_CAPACITY];
        // SAFETY: 地址缓冲区与 package 缓冲区在调用期间存活。
        let uid = unsafe {
            callback(
                self.0.ctx,
                protocol,
                src_ip.as_ptr(),
                src_ip.len(),
                src_port,
                dst_ip.as_ptr(),
                dst_ip.len(),
                dst_port,
                package.as_mut_ptr().cast(),
                package.len(),
            )
        };
        if uid < 0 {
            return None;
        }
        let length = package.iter().position(|byte| *byte == 0).unwrap_or(package.len());
        let name = String::from_utf8_lossy(&package[..length]).into_owned();
        Some((uid, name))
    }
}

/// 为描述符字段在整个进程生命周期内保持一个 C 字符串存活。
pub fn leak_cstr(value: impl Into<String>) -> &'static CStr {
    let value = value.into();
    let cleaned: String = value.chars().filter(|ch| *ch != '\0').collect();
    let owned = CString::new(cleaned).unwrap_or_else(|_| CString::new("unknown").unwrap());
    Box::leak(owned.into_boxed_c_str())
}

/// 插入带静态字符串的描述符；返回适配器存储的结构体。
pub const fn descriptor(runtime: &'static CStr, version: &'static CStr, capabilities: u32) -> KernelDescriptor {
    KernelDescriptor {
        abi_version: ABI_VERSION,
        size: std::mem::size_of::<KernelDescriptor>() as u32,
        runtime: runtime.as_ptr(),
        version: version.as_ptr(),
        capabilities,
    }
}

pub fn parse_endpoint(value: &str) -> Option<SocketAddr> {
    value.parse::<SocketAddr>().ok()
}

/// 将启动器网关字符串（`"172.19.0.1/30,fdfe:dcba:9876::1/126"`）拆分为 IPv4 与
/// IPv6 CIDR 条目，并校验每个前缀。
pub fn split_gateway(value: &str) -> Result<(Vec<String>, Vec<String>), String> {
    let mut v4 = Vec::new();
    let mut v6 = Vec::new();
    for entry in value.split(',') {
        let entry = entry.trim();
        if entry.is_empty() {
            continue;
        }
        let (address, prefix) = entry
            .split_once('/')
            .ok_or_else(|| format!("gateway entry '{entry}' is missing a prefix length"))?;
        let ip: IpAddr = address
            .parse()
            .map_err(|_| format!("gateway entry '{entry}' is not an IP address"))?;
        let prefix: u8 = prefix
            .parse()
            .map_err(|_| format!("gateway entry '{entry}' has an invalid prefix"))?;
        let bits = if ip.is_ipv4() { 32 } else { 128 };
        if prefix > bits {
            return Err(format!("gateway entry '{entry}' has a prefix longer than {bits}"));
        }
        let normalized = format!("{}/{}", ip, prefix);
        if ip.is_ipv4() {
            v4.push(normalized);
        } else {
            v6.push(normalized);
        }
    }
    Ok((v4, v6))
}

/// 将启动器 DNS 字符串（`"172.19.0.2,fdfe:dcba:9876::2"`）拆分为 IP 地址。
pub fn split_addresses(value: &str) -> Result<Vec<IpAddr>, String> {
    let mut addresses = Vec::new();
    for entry in value.split(',') {
        let entry = entry.trim();
        if entry.is_empty() {
            continue;
        }
        let ip: IpAddr = entry
            .parse()
            .map_err(|_| format!("dns entry '{entry}' is not an IP address"))?;
        addresses.push(ip);
    }
    Ok(addresses)
}

/// 将启动器 DNS 条目格式化为 DNS 劫持目标（`"host:53"`）。启动器的
/// `0.0.0.0` / `::` 条目表示“劫持每个目标”，各内核用端口 53 上的
/// 未指定地址来书写。
pub fn dns_hijack_targets(value: &str) -> Result<Vec<String>, String> {
    Ok(split_addresses(value)?
        .into_iter()
        .map(|ip| SocketAddr::new(ip, 53).to_string())
        .collect())
}

/// 在不触及文件系统的情况下按词法规范化路径，解析 `.` 与 `..`。
pub fn normalize_lexical(path: &Path) -> PathBuf {
    let mut parts: Vec<Component<'_>> = Vec::new();
    for comp in path.components() {
        match comp {
            Component::CurDir => {}
            Component::ParentDir => {
                if matches!(parts.last(), Some(Component::Normal(_))) {
                    parts.pop();
                } else if !matches!(parts.last(), Some(Component::RootDir | Component::Prefix(_))) {
                    parts.push(comp);
                }
            }
            _ => parts.push(comp),
        }
    }
    let mut out = PathBuf::new();
    for comp in parts {
        out.push(comp.as_os_str());
    }
    out
}

/// 将不可信的 provider 名称净化为一个安全的路径段。
pub fn sanitize_provider_name(name: &str) -> String {
    let mut out = String::with_capacity(name.len());
    for ch in name.chars() {
        if ch.is_ascii_alphanumeric() || ch == '-' || ch == '_' || ch == '.' {
            out.push(ch);
        } else {
            out.push('_');
        }
    }
    if out.is_empty() || out == "." || out == ".." {
        "provider".to_string()
    } else {
        out
    }
}

/// 返回不可信配置文件中的 provider `path` 是否逃离 `home`（绝对路径
/// 或 `..` 组件）。逃逸的 provider 会被复制到 `providers/<kind>/` 下。
pub fn provider_path_escapes(home: &Path, raw: &str) -> bool {
    let raw_path = Path::new(raw.trim());
    raw_path.is_absolute()
        || raw_path
            .components()
            .any(|component| matches!(component, Component::ParentDir))
        || !normalize_lexical(&home.join(raw_path)).starts_with(normalize_lexical(home))
}

fn fnv1a_32_hex(input: &str) -> String {
    let mut hash: u64 = 0xcbf2_9ce4_8422_2325;
    for byte in input.as_bytes() {
        hash ^= *byte as u64;
        hash = hash.wrapping_mul(0x0100_0000_01b3);
    }
    format!("{:08x}", (hash ^ (hash >> 32)) as u32)
}

/// 为发生逃逸的 provider 构建安全的 home 相对 provider 路径。
pub fn safe_provider_relative(kind: &str, name: &str, raw: &str) -> String {
    let raw_path = Path::new(raw.trim());
    let ext = raw_path
        .extension()
        .and_then(|value| value.to_str())
        .filter(|value| !value.is_empty() && value.chars().all(|ch| ch.is_ascii_alphanumeric()))
        .unwrap_or("yaml");
    let sanitized = sanitize_provider_name(name);
    if sanitized == name {
        format!("providers/{kind}/{sanitized}.{ext}")
    } else {
        format!(
            "providers/{kind}/{sanitized}-{}.{ext}",
            fnv1a_32_hex(name)
        )
    }
}

/// 让应用导入的配置文件目录（运行时 home 的同级 `imported` 目录）通过
/// 各内核的 SAFE_PATHS 策略。已编译配置将 provider 路径保存在
/// `<files>/imported/<uuid>/providers/` 下，相对 home 表示为 `../imported/...`。
pub fn allow_imported_profile_paths(home: &Path) -> Result<(), String> {
    let Some(parent) = home.parent() else {
        return Ok(());
    };
    if parent.as_os_str().is_empty() {
        return Ok(());
    }
    let imported = normalize_lexical(&parent.join("imported"));
    if !imported.is_absolute() {
        return Ok(());
    }
    let mut roots: Vec<PathBuf> = std::env::var_os("SAFE_PATHS")
        .map(|value| std::env::split_paths(&value).collect())
        .unwrap_or_default();
    if roots.iter().any(|root| root == &imported) {
        return Ok(());
    }
    roots.push(imported);
    let joined = std::env::join_paths(roots).map_err(|error| format!("SAFE_PATHS: {error}"))?;
    std::env::set_var("SAFE_PATHS", joined);
    Ok(())
}

/// 在 Unix 上关闭原始描述符；供适配器在启动失败、描述符尚未被接管之前
/// 遵守 ABI 的 tun_fd 所有权约定。
#[cfg(unix)]
pub fn close_fd(fd: i32) {
    if fd >= 0 {
        use std::os::fd::FromRawFd;
        // SAFETY: ABI 将一个有所有权的描述符转移给适配器。
        drop(unsafe { std::os::fd::OwnedFd::from_raw_fd(fd) });
    }
}

/// 在非 Unix 宿主上关闭原始描述符（从不接收 TUN fd）。
#[cfg(not(unix))]
pub fn close_fd(fd: i32) {
    let _ = fd;
}

static STOP_REQUESTED: AtomicBool = AtomicBool::new(false);

#[cfg(unix)]
extern "C" fn handle_stop(_signal: i32) {
    STOP_REQUESTED.store(true, Ordering::SeqCst);
}

/// 安装会锁存 [`stop_requested`] 的 SIGTERM/SIGINT 处理器。信号安全且
/// 幂等；由所有非 mihomo 适配器共享，使优雅停止行为一致。
pub fn install_stop_signals() {
    #[cfg(unix)]
    unsafe {
        libc_signal(15, handle_stop as *const () as usize);
        libc_signal(2, handle_stop as *const () as usize);
    }
}

#[cfg(unix)]
unsafe fn libc_signal(sig: i32, handler: usize) {
    unsafe extern "C" {
        fn signal(sig: i32, func: usize) -> usize;
    }
    unsafe {
        signal(sig, handler);
    }
}

/// 在一次运行开始前清除锁存标志。
pub fn reset_stop() {
    STOP_REQUESTED.store(false, Ordering::SeqCst);
}

pub fn stop_requested() -> bool {
    STOP_REQUESTED.load(Ordering::SeqCst)
}

/// 阻塞直到停止信号被锁存。
pub fn wait_for_stop() {
    while !stop_requested() {
        std::thread::sleep(Duration::from_millis(50));
    }
}

/// 返回 `addr`（例如 `"0.0.0.0:53"`、`"[::]:53"` 或 `":53"`）是否绑定了
/// 特权端口（`1..=1023`）——非特权 Android 进程无法绑定此类端口。
pub fn is_privileged_listen_addr(addr: &str) -> bool {
    let trimmed = addr.trim();
    if trimmed.is_empty() {
        return false;
    }
    let port_str = if let Ok(sock) = trimmed.parse::<SocketAddr>() {
        return (1..=1023).contains(&sock.port());
    } else if let Some(rest) = trimmed.strip_prefix('[') {
        rest.split_once("]:").map(|(_, port)| port)
    } else {
        trimmed.rsplit_once(':').map(|(_, port)| port)
    };
    port_str
        .and_then(|value| value.trim().parse::<u16>().ok())
        .is_some_and(|port| (1..=1023).contains(&port))
}

/// 报告 ABI 校验失败并返回约定的错误码。
pub fn check_host(host: &Host<'_>) -> Result<(), i32> {
    if (host.0.size as usize) < BASE_HOST_SIZE {
        host.fatal("host ABI buffer is smaller than expected");
        return Err(127);
    }
    Ok(())
}

/// 共享的 `kernel_run` 入口包装：校验 `host`、跨 FFI 边界捕获 panic，
/// 并通过 `host.fatal` 报告错误。
pub fn run_entrypoint<F>(runtime: &str, host: *const KernelHost, f: F) -> i32
where
    F: FnOnce(&Host<'_>) -> Result<(), String> + std::panic::UnwindSafe,
{
    if host.is_null() {
        eprintln!("kernel: {runtime}: missing host ABI");
        return 127;
    }
    // SAFETY: shell 在整个 `kernel_run` 调用期间保持 `host` 有效。
    let host = unsafe { Host(&*host) };
    if let Err(code) = check_host(&host) {
        return code;
    }
    let outcome = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| f(&host)));
    match outcome {
        Ok(Ok(())) => 0,
        Ok(Err(message)) => {
            host.fatal(&message);
            1
        }
        Err(payload) => {
            let reason = if let Some(text) = payload.downcast_ref::<&str>() {
                (*text).to_string()
            } else if let Some(text) = payload.downcast_ref::<String>() {
                text.clone()
            } else {
                "unexpected panic".to_string()
            };
            host.fatal(&format!("panic: {reason}"));
            1
        }
    }
}

#[cfg(test)]
mod tests {
    use super::{is_privileged_listen_addr, safe_provider_relative, BASE_HOST_SIZE, KernelHost};

    #[test]
    fn kernel_host_extended_fields_trail_base_layout() {
        assert!(std::mem::offset_of!(KernelHost, controller_http) > std::mem::offset_of!(KernelHost, ctx));
        assert!(BASE_HOST_SIZE < std::mem::size_of::<KernelHost>());
    }

    #[test]
    fn safe_provider_relative_avoids_cjk_collisions() {
        let first = safe_provider_relative("proxy", "代理一", "../imported/a.yaml");
        let second = safe_provider_relative("proxy", "代理二", "../imported/b.yaml");
        assert_ne!(first, second);
        assert!(first.starts_with("providers/proxy/"));
        assert!(first.ends_with(".yaml"));

        let ascii = safe_provider_relative("rule", "my_rules-1", "../imported/c.mrs");
        assert_eq!(ascii, "providers/rule/my_rules-1.mrs");
    }

    #[test]
    fn privileged_listen_addr_detects_ports_below_1024() {
        assert!(is_privileged_listen_addr("0.0.0.0:53"));
        assert!(is_privileged_listen_addr("[::]:53"));
        assert!(is_privileged_listen_addr(":53"));
        assert!(is_privileged_listen_addr("127.0.0.1:1023"));
        assert!(!is_privileged_listen_addr("127.0.0.1:1053"));
        assert!(!is_privileged_listen_addr("0.0.0.0:1024"));
        assert!(!is_privileged_listen_addr("0.0.0.0:0"));
        assert!(!is_privileged_listen_addr(""));
    }
}
