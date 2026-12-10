//! YumeBox Shell ABI v3 的 meow-rs 适配器。

use std::ffi::{c_char, CStr};
use std::sync::Arc;

use kernel_abi::{
    allow_imported_profile_paths, close_fd, config_passthrough_requested, descriptor,
    is_privileged_listen_addr, run_entrypoint, split_addresses, split_gateway, Host, KernelHost,
    CAP_CONFIG_PASSTHROUGH, CAP_CONFIG_TEST, CAP_HTTP_CONTROLLER, CAP_PREVIEW, CAP_UID_RULES,
    CAP_UNIX_CONTROLLER,
};

const RUNTIME: &CStr = unsafe { CStr::from_bytes_with_nul_unchecked(b"meow-rs\0") };
const VERSION: &CStr = unsafe {
    CStr::from_bytes_with_nul_unchecked(concat!(env!("CARGO_PKG_VERSION"), "\0").as_bytes())
};
const TUN_MTU: u16 = 1500;

static DESCRIPTOR: kernel_abi::KernelDescriptor = descriptor(
    RUNTIME,
    VERSION,
    CAP_PREVIEW
        | CAP_CONFIG_TEST
        | CAP_UID_RULES
        | CAP_UNIX_CONTROLLER
        | CAP_HTTP_CONTROLLER
        | CAP_CONFIG_PASSTHROUGH,
);

#[no_mangle]
pub extern "C" fn kernel_descriptor() -> *const kernel_abi::KernelDescriptor {
    &DESCRIPTOR
}

#[derive(Clone, Copy)]
struct HostPtr(*const KernelHost);

// SAFETY: 被指向的对象是传给 kernel_run 的 host 结构体，在该调用期间
// 内核发起的每个回调过程中都保持存活。
unsafe impl Send for HostPtr {}
unsafe impl Sync for HostPtr {}

impl HostPtr {
    fn get(&self) -> &KernelHost {
        // SAFETY: 被指向的对象是传给 kernel_run 的 host 结构体，且本次运行
        // 安装的钩子会在 kernel_run 返回前清除。
        unsafe { &*self.0 }
    }
}

struct TunFdGuard {
    fd: i32,
}

impl TunFdGuard {
    fn disarm(&mut self) {
        self.fd = -1;
    }
}

impl Drop for TunFdGuard {
    fn drop(&mut self) {
        if self.fd >= 0 {
            close_fd(self.fd);
            self.fd = -1;
        }
    }
}

struct EmbeddedCleanup {
    clear_protector: bool,
}

impl Drop for EmbeddedCleanup {
    fn drop(&mut self) {
        meow_common::set_inherited_tun_fd(-1);
        meow_common::clear_host_resolver();
        #[cfg(any(target_os = "android", target_env = "ohos"))]
        if self.clear_protector {
            meow_common::clear_socket_protector();
        }
        let _ = self.clear_protector;
    }
}

fn yaml_string(value: &str) -> serde_yaml::Value {
    serde_yaml::Value::String(value.to_owned())
}

/// 从透传配置中剔除对宿主不安全的键：
/// - mihomo 方言 `routing-mark`：meow-rs 会把它当作 SO_MARK 打在出站 socket 上，
///   覆盖 Android `VpnService.protect()` 设置的 0x10000 标记，导致路由拨号绕回 TUN。
/// - mihomo 方言 `external-ui`/`external-ui-url`：绝对路径 `/ui/...` 会在构建期
///   触发 meow-rs 的 provider 目录包含性检查失败。
/// - 加密 DNS（DoH/DoT/DoQ）服务器：它们的 socket 创建于 SocketProtector
///   钩子（boring/C 层）之下，在 VpnService 下会绕回 TUN 并超时。
fn strip_host_unsafe_keys(text: &str) -> Result<String, String> {
    let mut document: serde_yaml::Value =
        serde_yaml::from_str(text).map_err(|error| format!("parse config: {error}"))?;
    let Some(mapping) = document.as_mapping_mut() else {
        return Err("config root must be a mapping".into());
    };
    let mut modified = mapping.remove(&yaml_string("routing-mark")).is_some();
    modified |= mapping.remove(&yaml_string("external-ui")).is_some();
    modified |= mapping.remove(&yaml_string("external-ui-url")).is_some();
    modified |= sanitize_dns_deep(mapping);
    if !modified {
        return Ok(text.to_owned());
    }
    serde_yaml::to_string(&document).map_err(|error| format!("serialize config: {error}"))
}

/// 指定 scheme 下的加密 DNS 条目；纯 IP 与 `system` 服务器保留。
const ENCRYPTED_DNS_SCHEMES: [&str; 4] = ["tls://", "https://", "h3://", "quic://"];

fn is_encrypted_dns_entry(value: &serde_yaml::Value) -> bool {
    value
        .as_str()
        .map(|text| {
            let trimmed = text.trim();
            ENCRYPTED_DNS_SCHEMES.iter().any(|scheme| trimmed.starts_with(scheme))
        })
        .unwrap_or(false)
}

/// `system` / `dhcp://system` 上游通过平台解析器解析，在 VpnService 下
/// 平台解析器就是 TUN DNS——查询会绕回本核心自身并以 fake-IP 返回，
/// 因此在 Android 上它们永远无法给出真实应答。
fn is_system_dns_entry(value: &serde_yaml::Value) -> bool {
    value
        .as_str()
        .map(|text| {
            let trimmed = text.trim();
            trimmed.eq_ignore_ascii_case("system")
                || trimmed
                    .strip_prefix("dhcp://")
                    .is_some_and(|rest| rest.eq_ignore_ascii_case("system"))
        })
        .unwrap_or(false)
}

fn strip_encrypted_dns(mapping: &mut serde_yaml::Mapping) -> bool {
    let mut modified = false;
    for key in [
        "default-nameserver",
        "nameserver",
        "fallback",
        "proxy-server-nameserver",
    ] {
        let emptied = {
            let Some(value) = mapping.get_mut(&yaml_string(key)) else {
                continue;
            };
            let Some(sequence) = value.as_sequence_mut() else {
                continue;
            };
            let before = sequence.len();
            sequence.retain(|entry| !is_encrypted_dns_entry(entry) && !is_system_dns_entry(entry));
            if sequence.len() != before {
                modified = true;
            }
            sequence.is_empty()
        };
        if emptied {
            mapping.remove(&yaml_string(key));
            modified = true;
        }
    }
    let policy_emptied = match mapping
        .get_mut(&yaml_string("nameserver-policy"))
        .and_then(|value| value.as_mapping_mut())
    {
        None => false,
        Some(policy) => {
            let names: Vec<serde_yaml::Value> = policy.keys().cloned().collect();
            for name in names {
                let Some(entry) = policy.get_mut(&name) else {
                    continue;
                };
                match entry {
                    serde_yaml::Value::String(_)
                        if is_encrypted_dns_entry(entry) || is_system_dns_entry(entry) =>
                    {
                        policy.remove(&name);
                        modified = true;
                    }
                    serde_yaml::Value::Sequence(sequence) => {
                        let before = sequence.len();
                        sequence.retain(|item| {
                            !is_encrypted_dns_entry(item) && !is_system_dns_entry(item)
                        });
                        if sequence.len() != before {
                            modified = true;
                        }
                        if sequence.is_empty() {
                            policy.remove(&name);
                            modified = true;
                        }
                    }
                    _ => {}
                }
            }
            policy.is_empty()
        }
    };
    if policy_emptied {
        mapping.remove(&yaml_string("nameserver-policy"));
        modified = true;
    }
    modified
}

/// 剥离加密/系统 DNS，并在两个层级上把纯文本上游强制改为 DoT。
fn sanitize_dns_deep(mapping: &mut serde_yaml::Mapping) -> bool {
    let mut modified = strip_encrypted_dns(mapping);
    modified |= force_dot_nameservers(mapping);
    if let Some(serde_yaml::Value::Mapping(dns)) = mapping.get_mut(&yaml_string("dns")) {
        modified |= strip_encrypted_dns(dns);
        modified |= force_dot_nameservers(dns);
    }
    modified
}

/// 把纯文本 DNS 服务器条目改写为 DNS-over-TLS（`tls://host:853`）。
///
/// 两条设备侧约束迫使我们这么做：（1）模拟器（以及许多 captive 网络）
/// 会拦截**发往任意目的地的 53 端口**并改写到平台解析器——在 VpnService 下
/// 那就是本核心自己的 TUN DNS，纯文本上游会绕回并以 fake-IP 应答；（2）
/// meow 的 DoT 路径通过 `factory().connect_tcp` 执行 TLS 握手，
/// 即同一个受 `VpnService.protect` 保护的 socket，因此 853 端口会真正
/// 离开设备。保持原样的条目（`system`、已带 scheme 的地址、未知形态）
/// 返回 `None`。
fn to_dot_dns_entry(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("system") {
        return None;
    }
    let without_scheme = trimmed
        .strip_prefix("udp://")
        .or_else(|| trimmed.strip_prefix("tcp://"))
        .unwrap_or(trimmed);
    if without_scheme.contains("://") {
        return None;
    }
    let (body, fragment) = match without_scheme.split_once('#') {
        Some((body, tag)) => (body, format!("#{tag}")),
        None => (without_scheme, String::new()),
    };
    let ip = match body.parse::<std::net::IpAddr>() {
        Ok(ip) => ip,
        Err(_) => body.parse::<std::net::SocketAddr>().ok()?.ip(),
    };
    let host = if ip.is_ipv6() {
        format!("[{ip}]")
    } else {
        ip.to_string()
    };
    Some(format!("tls://{host}:853{fragment}"))
}

fn force_dot_nameservers(mapping: &mut serde_yaml::Mapping) -> bool {
    let mut modified = false;
    for key in [
        "default-nameserver",
        "nameserver",
        "fallback",
        "proxy-server-nameserver",
    ] {
        if let Some(serde_yaml::Value::Sequence(sequence)) = mapping.get_mut(&yaml_string(key)) {
            for entry in sequence {
                if let Some(dot) = entry.as_str().and_then(to_dot_dns_entry) {
                    *entry = yaml_string(&dot);
                    modified = true;
                }
            }
        }
    }
    if let Some(serde_yaml::Value::Mapping(policy)) =
        mapping.get_mut(&yaml_string("nameserver-policy"))
    {
        let names: Vec<serde_yaml::Value> = policy.keys().cloned().collect();
        for name in names {
            match policy.get_mut(&name) {
                Some(serde_yaml::Value::String(single)) => {
                    if let Some(dot) = to_dot_dns_entry(single) {
                        *single = dot;
                        modified = true;
                    }
                }
                Some(serde_yaml::Value::Sequence(sequence)) => {
                    for entry in sequence {
                        if let Some(dot) = entry.as_str().and_then(to_dot_dns_entry) {
                            *entry = yaml_string(&dot);
                            modified = true;
                        }
                    }
                }
                _ => {}
            }
        }
    }
    modified
}

fn prepare_yaml(
    host: &Host<'_>,
    mode: &str,
    controller_sock: Option<&str>,
    controller_http: Option<&str>,
    controller_secret: Option<&str>,
    text: &str,
) -> Result<String, String> {
    let mut document: serde_yaml::Value =
        serde_yaml::from_str(text).map_err(|error| format!("parse config: {error}"))?;
    let Some(mapping) = document.as_mapping_mut() else {
        return Err("config root must be a mapping".into());
    };

    // `routing-mark` 是 mihomo 方言；meow-rs 会把它当作 SO_MARK 打在出站 socket 上，
    // 覆盖 Android 的 VpnService.protect() 标记。`external-ui` 路径同样是 mihomo 方言：
    // profile 中的绝对路径 `/ui/...` 会触发 meow-rs 的 provider 目录包含性检查失败。
    for key in [
        "external-controller",
        "external-controller-tls",
        "external-controller-unix",
        "external-controller-pipe",
        "external-ui",
        "external-ui-url",
        "routing-mark",
    ] {
        mapping.remove(&yaml_string(key));
    }
    sanitize_dns_deep(mapping);
    if let Some(socket) = controller_sock.filter(|value| !value.is_empty()) {
        mapping.insert(yaml_string("external-controller-unix"), yaml_string(socket));
    }
    if let Some(addr) = controller_http.filter(|value| !value.is_empty()) {
        mapping.insert(yaml_string("external-controller"), yaml_string(addr));
        if let Some(secret) = controller_secret.filter(|value| !value.is_empty()) {
            mapping.insert(yaml_string("secret"), yaml_string(secret));
        }
    }
    mapping.insert(yaml_string("log-level"), yaml_string("error"));

    let listeners_key = yaml_string("listeners");
    if mode == "vpn" {
        let has_named_tun = mapping
            .get(&listeners_key)
            .and_then(|value| value.as_sequence())
            .is_some_and(|listeners| {
                listeners.iter().any(|listener| {
                    listener
                        .get(&yaml_string("type"))
                        .and_then(|value| value.as_str())
                        .is_some_and(|kind| kind.eq_ignore_ascii_case("tun"))
                })
            });
        if has_named_tun {
            return Err("listeners: `type: tun` cannot be combined with the embedded TUN descriptor".into());
        }

        if host.tun_fd() < 0 {
            return Err("vpn mode requires a TUN descriptor".into());
        }
        let (v4, v6) = split_gateway(&host.gateway())?;
        let inet4_address = v4
            .first()
            .cloned()
            .ok_or_else(|| "vpn mode requires an IPv4 gateway prefix".to_string())?;
        let dns_addrs = split_addresses(&host.dns())?;
        if dns_addrs.is_empty() {
            return Err("vpn mode requires at least one DNS hijack target".into());
        }

        if let Some(serde_yaml::Value::Mapping(dns)) = mapping.get_mut(&yaml_string("dns")) {
            if dns
                .get(&yaml_string("listen"))
                .and_then(|value| value.as_str())
                .is_some_and(is_privileged_listen_addr)
            {
                dns.remove(&yaml_string("listen"));
            }
        }

        let mut tun = serde_yaml::Mapping::new();
        tun.insert(yaml_string("enable"), serde_yaml::Value::Bool(true));
        tun.insert(yaml_string("mtu"), serde_yaml::Value::from(TUN_MTU));
        tun.insert(yaml_string("auto-route"), serde_yaml::Value::Bool(false));
        tun.insert(yaml_string("inet4-address"), yaml_string(&inet4_address));
        if let Some(inet6) = v6.first() {
            tun.insert(yaml_string("inet6-address"), yaml_string(inet6));
        }
        tun.insert(
            yaml_string("dns-hijack"),
            serde_yaml::Value::Sequence(vec![yaml_string("0.0.0.0:53")]),
        );
        // meow-rs 中的 SystemStack 仅限 Linux（`cfg!(target_os = "linux")` 排除了 Android）。
        tun.insert(yaml_string("stack"), yaml_string("lwip"));
        mapping.insert(yaml_string("tun"), serde_yaml::Value::Mapping(tun));
    } else {
        if let Some(serde_yaml::Value::Sequence(listeners)) = mapping.get_mut(&listeners_key) {
            listeners.retain(|listener| {
                !listener
                    .get(&yaml_string("type"))
                    .and_then(|value| value.as_str())
                    .is_some_and(|kind| kind.eq_ignore_ascii_case("tun"))
            });
        }
        if let Some(serde_yaml::Value::Mapping(dns)) = mapping.get_mut(&yaml_string("dns")) {
            dns.remove(&yaml_string("listen"));
        }
        let mut tun = serde_yaml::Mapping::new();
        tun.insert(yaml_string("enable"), serde_yaml::Value::Bool(false));
        mapping.insert(yaml_string("tun"), serde_yaml::Value::Mapping(tun));
    }

    serde_yaml::to_string(&document).map_err(|error| format!("serialize config: {error}"))
}

#[cfg(any(target_os = "android", target_env = "ohos"))]
fn install_socket_protector(host: &Host<'_>) -> bool {
    if host.0.protect.is_none() {
        return false;
    }
    struct HostProtector(HostPtr);
    impl meow_common::SocketProtector for HostProtector {
        fn protect(&self, fd: i32) -> std::io::Result<()> {
            if Host(self.0.get()).protect(fd) {
                Ok(())
            } else {
                Err(std::io::Error::new(
                    std::io::ErrorKind::PermissionDenied,
                    "VpnService rejected socket",
                ))
            }
        }
    }
    meow_common::set_socket_protector(Arc::new(HostProtector(HostPtr(host.0 as *const KernelHost))));
    true
}

#[cfg(not(any(target_os = "android", target_env = "ohos")))]
fn install_socket_protector(_host: &Host<'_>) -> bool {
    false
}

fn run(host: &Host<'_>, passthrough: bool) -> Result<(), String> {
    let mut fd_guard = TunFdGuard { fd: host.tun_fd() };

    let mode = host.mode();
    if mode != "vpn" && mode != "preview" && mode != "test" {
        return Err(format!(
            "mode {mode} is not supported: meow-rs only supports inherited TUN descriptors (vpn mode), preview and test"
        ));
    }
    let home = host.home();
    if home.is_empty() {
        return Err("missing home directory".into());
    }
    allow_imported_profile_paths(std::path::Path::new(&home))?;
    let config = host.config();
    if config.is_empty() {
        return Err("empty config".into());
    }
    let controller_sock = host.controller_sock();
    let controller_http = host.controller_http();
    let controller_secret = host.controller_secret();
    if mode != "test" && controller_sock.is_none() && controller_http.is_none() {
        return Err(format!("{mode} mode requires a controller socket or HTTP address"));
    }

    let has_protect = install_socket_protector(host);
    let _cleanup = EmbeddedCleanup {
        clear_protector: has_protect,
    };

    // 透传模式保留 profile 自身的字节，只剔除与宿主不兼容的键；preview 仍需要隔离，
    // 而 test 模式直接校验调用方传入的文件。
    let owned_config = if mode == "test" {
        None
    } else {
        let text =
            String::from_utf8(config.clone()).map_err(|_| "config is not UTF-8".to_string())?;
        if passthrough && mode == "vpn" {
            Some(strip_host_unsafe_keys(&text)?)
        } else {
            Some(prepare_yaml(
                host,
                &mode,
                controller_sock.as_deref(),
                controller_http.as_deref(),
                controller_secret.as_deref(),
                &text,
            )?)
        }
    };
    let payload = owned_config.as_deref().map(str::as_bytes).unwrap_or(&config);

    if mode == "vpn" {
        let fd = host.tun_fd();
        meow_common::set_inherited_tun_fd(fd);
        fd_guard.disarm();
    }

    // 未缓存的 provider 拉取默认会无限期等待，在 VpnService 下会耗尽应用的
    // controller 就绪预算；落后的拉取项在后台完成。
    meow_config::set_provider_fetch_deadline(Some(std::time::Duration::from_secs(4)));

    if mode == "vpn" {
        // embed 入口自带的引导 DNS 是纯 UDP/53；模拟器（以及许多网络）
        // 会拦截发往任意目的地的 53 端口，并通过 TUN DNS 用本核心自己的
        // fake-IP 应答。改为安装一个 DoT 引导——TLS 握手走 853 端口上受保护的
        // `factory().connect_tcp` socket——并让 embed 跳过它自己的 UDP 引导。
        let bootstrap = Arc::new(meow_dns::Resolver::from_clients(
            vec![
                Arc::new(meow_dns::DnsClient::dot(
                    std::net::SocketAddr::from(([223, 5, 5, 5], 853)),
                    "dns.alidns.com",
                )),
                Arc::new(meow_dns::DnsClient::dot(
                    std::net::SocketAddr::from(([119, 29, 29, 29], 853)),
                    "dns.pub",
                )),
            ],
            false,
        ));
        meow_common::set_host_resolver(Arc::new(meow_dns::ResolverHostHook::new(bootstrap)));
    }

    meow_embed::embed_run(&home, &mode, payload, false)
}

#[no_mangle]
pub extern "C" fn kernel_run(host: *const KernelHost, argc: i32, argv: *mut *mut c_char) -> i32 {
    let passthrough = unsafe { config_passthrough_requested(argc, argv) };
    run_entrypoint("meow-rs", host, |host| run(host, passthrough))
}

#[cfg(test)]
mod tests {
    use super::strip_host_unsafe_keys;

    #[test]
    fn passthrough_strips_host_unsafe_keys_and_keeps_others() {
        let text = "mixed-port: 7890\nrouting-mark: 16666\nmode: rule\nexternal-ui: /ui/zashboard/\nexternal-ui-url: https://example.com/ui.zip\n";
        let stripped = strip_host_unsafe_keys(text).unwrap();
        assert!(!stripped.contains("routing-mark"));
        assert!(!stripped.contains("external-ui"));
        assert!(!stripped.contains("external-ui-url"));
        assert!(stripped.contains("mixed-port: 7890"));
        assert!(stripped.contains("mode: rule"));
    }

    #[test]
    fn passthrough_strips_encrypted_dns_but_keeps_plain_servers() {
        let text = "default-nameserver: [223.5.5.5, tls://1.12.12.12:853]\nnameserver: [\"https://dns.google/dns-query\", 119.29.29.29]\n";
        let stripped = strip_host_unsafe_keys(text).unwrap();
        assert!(!stripped.contains("1.12.12.12"));
        assert!(!stripped.contains("dns.google"));
        assert!(stripped.contains("tls://223.5.5.5:853"));
        assert!(stripped.contains("tls://119.29.29.29:853"));
    }

    #[test]
    fn passthrough_strips_encrypted_dns_under_nested_dns_mapping() {
        let text = "dns:\n  enable: true\n  nameserver: [\"https://dns.google/dns-query\", 119.29.29.29]\n  fallback: [\"https://cloudflare-dns.com/dns-query\"]\n";
        let stripped = strip_host_unsafe_keys(text).unwrap();
        assert!(!stripped.contains("https://"));
        assert!(stripped.contains("119.29.29.29"));
        assert!(!stripped.contains("fallback"));
    }

    #[test]
    fn plain_nameservers_are_forced_onto_dot() {
        use super::to_dot_dns_entry;
        assert_eq!(
            to_dot_dns_entry("223.5.5.5").as_deref(),
            Some("tls://223.5.5.5:853")
        );
        assert_eq!(
            to_dot_dns_entry("udp://119.29.29.29").as_deref(),
            Some("tls://119.29.29.29:853")
        );
        assert_eq!(
            to_dot_dns_entry("tcp://8.8.8.8:53#tag").as_deref(),
            Some("tls://8.8.8.8:853#tag")
        );
        assert_eq!(to_dot_dns_entry("system"), None);
        assert_eq!(to_dot_dns_entry("dhcp://system"), None);
        assert_eq!(to_dot_dns_entry("tls://1.1.1.1:853"), None);
    }

    #[test]
    fn passthrough_without_unsafe_keys_is_returned_verbatim() {
        let text = "# keep\nmixed-port: 7890\n";
        assert_eq!(strip_host_unsafe_keys(text).unwrap(), text);
    }
}
