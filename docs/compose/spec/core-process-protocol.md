---
feature: core-process-protocol
status: delivered
updated: 2026-12-26
source: feat/core-ipc-port
---

# 外置内核：core→UI 通信协议框架与内核加载

## Report

**What was built** — FlyCat now runs the mihomo core as an out-of-process child launched by
the PIE shell (`libmihomo.so`) through `libcompat.so`, with the compiled YAML and TUN fd handed
over on a `SOCK_SEQPACKET` channel (plus the protect/owner-query RPC), and all runtime queries and
control going through the mihomo REST controller over a Unix domain socket (with loopback HTTP
fallback). Kernel discovery/installation now understands schema 3/4 indexes, `shellAbi`, the
`runtime` field, the `libmihomocore-<id>.so` naming and Shell ABI v3 ELF validation. FlyCat's
existing UI/Concord paths were kept; the Rust compiler remains in-process for config compilation and
preview inspection; subscription updates, AGE key helpers and connection-close statistics were
migrated off the old Go JNI bridge.

**Verification** —
- `.\gradlew.bat :app:compileDebugKotlin` → PASS (`BUILD SUCCESSFUL`)
- WSL `cargo test --lib` (lib/native/rust) → PASS (53 passed, 0 failed)
- WSL `cargo clippy --lib -- -D warnings` → PASS
- WSL `GOOS=linux GOARCH=amd64 CGO_ENABLED=1 go test ./kernel` → PASS (`ok cfa/kernel`)
- WSL `GOOS=linux GOARCH=amd64 CGO_ENABLED=1 go build -buildmode=c-shared -tags foss,with_gvisor,cmfa ./kernel` → PASS (exports `kernel_descriptor`, `kernel_run`)
- `python scripts/native-build.py --shell --compat` → PASS (armeabi-v7a, arm64-v8a, x86, x86_64)
- NDK clang compile of `lib/native/compat/libcompat.c` and `lib/native/shell/shell.c` → PASS (`-Wall -Wextra -Werror`)
- Host smoke: host-built shell + Go c-shared adapter with `--mode test` → PASS (`configuration file /tmp/flycat-test.yaml test is successful`, exit 0)
- Host smoke: Python socketpair CHANNEL handoff into preview mode + HTTP-over-Unix-socket `GET /configs` → PASS (`RESULT: PASS`)

## [S1] Problem

FlyCat 目前把 mihomo 内核直接加载在应用进程里。`liboverride.so`（Rust JNI）通过
`dlsym` 调用 `libmihomo.so`（Go cgo 共享库）导出的业务符号，把查询、注入、TUN 启动、
日志/连接推送全部做成 JNI 调用；`KernelManager` 以 schema 3 的索引把下载的
`libmihomo-<id>.so`/`libconcord-<id>.so` 直接 `System.load` 进 UI 进程；
`NativeLibraryLoader` 负责把 XZ 载荷解压后加载进当前进程。

内核崩溃会带走整个应用进程，内核只能用 `Bridge.native*` 这一套私有 ABI 与 UI 通信，
每个查询都要单独写 Go 导出与 Rust 转发，新增内核运行时（shell ABI v3 / 多运行时）
也不可插拔。YumeBox 当前实现把内核拆成独立的子进程：PIE shell（`libmihomo.so`）
`dlopen` 内核适配器（`libmihomocore.so`，Shell ABI v3），应用通过 `libcompat.so`
fork+exec 并建立 `SOCK_SEQPACKET` 控制通道，把编译后的 YAML 和 TUN fd 交给内核，
再通过 Unix domain socket 上的 mihomo REST 控制器与内核通信；内核目录/索引是
schema 4，带 `shellAbi`、`runtime` 和插件包。

目标：把 YumeBox 这套 core→UI 通信协议框架与内核加载逻辑复刻到 FlyCat，
mihomo 内核改为外置子进程 + REST，保留 FlyCat 现有 UI、Root TUN、Concord 旁载路径
与功能入口。

## [S2] Design

### [S2.1] 原生桥接原语（libcompat + Kotlin 封装）

在 `:core` 增加 YumeBox 同构的 JNI 原语，JNI 符号名改为
`com.github.lmfirefly.flycat.core.bridge`：

- `lib/native/compat/libcompat.c` → `libcompat.so`：
  - `NativeProcess.nativeStart(path, args, workdir) -> IntArray{pid, channelFd}`：
    `socketpair(AF_UNIX, SOCK_SEQPACKET)`，子进程收到 `CHANNEL=<fd>` 环境变量，
    `chdir(workdir)`，stdout/stderr 重定向到 `<workdir>/core.log`，exec 前清空继承
    fd（保留 channel 和 CLOEXEC 错误管道），exec 失败通过 CLOEXEC 管道回传 errno；
    `nativeTerminate(pid)` = SIGTERM，`nativeKill(pid)` = SIGKILL。
  - `Channel.nativeReadMessage(fd, buf, off, len, fdHolder) -> Int`：
    一次 `recvmsg` 读一个 SEQPACKET 报文，`SCM_RIGHTS` 附着 fd 写入 `fdHolder[0]`，
    无 fd 为 -1；截断（`MSG_TRUNC|MSG_CTRUNC`）抛 `IOException` 并关闭已收到的 fd。
  - `Channel.nativeWriteMessage(fd, buf, off, len, attachFd) -> Int`：
    一次 `sendmsg`，`attachFd >= 0` 时经 `SCM_RIGHTS` 附带。
  - `Channel.nativeShutdown(fd)`：`shutdown(fd, SHUT_RDWR)`。
  - `UnixSocket.nativeConnectUnixSocket(path, timeoutMs) -> Int`：
    `SOCK_STREAM` AF_UNIX 连接，`@` 前缀表示 abstract namespace，支持非阻塞
    connect + poll 超时；`nativeSetSoTimeout`/`nativeGetSoTimeout` 设置
    `SO_RCVTIMEO/SO_SNDTIMEO`。
- Kotlin 封装（`core/src/core/bridge/`）：
  - `CompatNative`：`System.loadLibrary("compat")`（`libcompat.so` 作为引导库保持未压缩）。
  - `Channel`：读/写/关闭；两段式关闭（先 shutdown，再在 read/write 锁内关闭 fd）。
  - `NativeProcess`：`start(path, args, workdir)` / `terminate()` / `kill()`。
  - `UnixSocket`：已连接 fd 的 `Closeable`，封装 fd 与 SO 超时。
  - `UnixDomainSocket`：`java.net.Socket` 子类（`super(null as SocketImpl?)`），
    `getInputStream/getOutputStream` 直接走 `Os.read/Os.write`。
  - `UnixSocketFactory`：固定路径的 `SocketFactory`，供 OkHttp 使用。
  - `com.github.lmfirefly.flycat.core.model.ControlChannel`：
    `@SerialName("ipc_first") IpcFirst`、`@SerialName("http") Http`。

### [S2.2] Shell ABI v3、PIE shell 与 mihomo 适配器

- `lib/native/abi/kernel_abi.h`：`KERNEL_ABI_VERSION = 3`；`KernelDescriptor`
  （`abi_version`, `size`, `runtime`, `version`, `capabilities`）；
  `KernelHost`（`home`, `controller_sock`, `gateway`, `dns`, `stack`, `mode`,
  `config_path`, `sdk`, `config`, `config_len`, `tun_fd`, `protect`, `resolve_owner`,
  `log`, `fatal`, `ctx`, `controller_http`, `controller_secret`）；
  能力位 `EBPF/PREVIEW/CONFIG_TEST/UID_RULES/UNIX_CONTROLLER/HTTP_CONTROLLER`；
  RPC 常量 `KERNEL_CHANNEL_RPC_HEADER=5`、`KERNEL_RPC_OP_PROTECT=0x01`、
  `KERNEL_RPC_OP_OWNER_QUERY=0x02`、`KERNEL_RPC_STATUS_FAILED=0x00`、
  `KERNEL_RPC_STATUS_OK=0x01`、`KERNEL_RPC_MAX_REPLY=4096`、
  `KERNEL_OWNER_PACKAGE_CAPACITY=256`。
- `lib/native/shell/shell.c` → 可执行文件 `libmihomo.so`（PIE shell）：
  - 命令行：`--core-library <path>`（必填，从 argv 中移除）；v3 参数
    `--home`, `--controller`, `--controller-http`, `--controller-secret`,
    `--gateway`, `--dns`, `--stack`, `--mode`（`vpn` 默认 / `preview` / `tun` /
    `ebpf` / `test`）, `--config`, `--sdk`, `--test`。
  - `dlopen(core_library)` 后优先解析 `kernel_descriptor` + `kernel_run`，校验
    `abi_version == 3` 与 `descriptor->size >= sizeof(KernelDescriptor)`；否则回退
    legacy shellAbi 2：解析 `MihomoMain`，原样转发参数与 `CHANNEL`（并剥离
    `--controller-http`/`--controller-secret`）。
  - v3 能力校验：`supports_unix = CAP_UNIX_CONTROLLER || !CAP_HTTP_CONTROLLER`，
    `supports_http = CAP_HTTP_CONTROLLER`；双通道时保留 unix IPC 并额外开 HTTP。
    缺能力且无回退时报 `kernel: <runtime>: ...` 并返回 127。
  - 启动配置来源：`vpn` 从 `CHANNEL` SEQPACKET 逐报文累积配置，直到收到带
    `SCM_RIGHTS` fd 的报文（该报文内容不计入配置）；`preview` 读到 EOF；
    `tun`/`ebpf`/`test` 从 `--config <path>` 读文件。空配置报错。
  - VPN RPC：shell 建立 `rpc_reader_main` 线程；请求帧 `[4B request id BE][1B op]`，
    回复帧 `[4B request id BE][1B status]`，owner 查询成功回复
    `[4B id][1B status][4B uid BE][package NUL 结尾]`；`protect` 请求经
    `SCM_RIGHTS` 附带 socket fd；`owner query` 负载：
    `[4B id][1B op][1B protocol][1B srcLen][srcIp][2B srcPort BE][1B dstLen][dstIp][2B dstPort BE]`；
    RPC 超时 30 秒。
- mihomo 适配器（Go，`lib/native/go/kernel/`，包路径 `cfa/kernel`，由 `kernel.properties` 的
  `golang.packageName` 指定）：
  - `kernel_descriptor()` 声明 runtime `"mihomo"`、version `constant.Version`、
    capabilities=`PREVIEW|CONFIG_TEST|UID_RULES|UNIX_CONTROLLER|HTTP_CONTROLLER`
    （`with_ebpf` 构建时额外 `EBPF`）。
  - `kernel_run(host, argc, argv)`：读取 `KernelHost`，`constant.SetHomeDir`，
    `--test` 只解析配置；`vpn` 模式用回调完成 socket `protect` 与 owner 查询
    （API 29+ 走 host RPC，否则 `/proc/net`）；读取 YAML，清空 profile 自带的所有
    controller 监听（TCP/TLS/pipe/unix），按 `host.controller_sock` 设置
    `external-controller-unix`，按 `host.controller_http`/`controller_secret` 设置
    `external-controller`/`secret`；VPN 模式用预打开的 `tun_fd` 覆盖 `tun` 配置
    （gVisor 回退、固定 1500 MTU、`auto-route=false`）；`preview` 模式关闭 tun、
    DNS 监听和 tun listeners；安装钩子后 `hub.ApplyConfig(cfg)`，信号
    SIGINT/SIGTERM 时 `executor.Shutdown()`。
  - 构建产物名固定 `libmihomocore.so`，构造函数读取的配置由 shell 通过
    `KernelHost` 交付。

### [S2.3] CHANNEL 启动握手与 launcher RPC

- 应用侧 `Channel` 以 32 KiB 分片写入编译后的 YAML，最后发送 1 字节 `END`（`0x01`）
  并在该报文上附带 TUN fd（`attachFd`）；握手超时 5 秒。
- `channelFd` 在握手结束后继续复用为双向 RPC：应用侧 `startOwnerQueryLoop` 读取请求，
  - `OP_PROTECT(0x01)`：要求报文恰好 5 字节且带 fd，交给 `VpnService.protect(fd)`，
    并始终关闭该 fd，回复状态 `OK/FAILED`；
  - `OP_OWNER_QUERY(0x02)`：解析源/目的地址，交给 4 线程 / 队列 64 的
    `SocketOwnerResolver`，成功回复 `[id][OK][uid][package]`，失败仅回复
    `[id][FAILED]`；未知 op 或畸形报文回复 `FAILED`。
- 关闭流程：先 `shutdown` 唤醒阻塞的 `recvmsg/sendmsg`，再在锁内关闭 fd；
  内核先 SIGTERM（等待 2 秒）再 SIGKILL（再等 0.5 秒），只有确认 pid 消失才报告停止成功。

### [S2.4] 控制器传输与 REST 协议

- 本地控制器端点由 `CoreEndpoint` 描述：`sock`（Unix socket 路径，默认
  `<runtimeHome>/clash.sock`）、`secret`（取编译后 YAML 顶层 `secret:`）、可选
  `httpAddress`（取顶层 `external-controller:`，仅 shellAbi ≥ 3 时启用）、
  `activeHttp`、`fileProviders`。
- `prepareControllerPlan` 决定启动参数：
  - `sockPath = if (channel == Http && httpAddress != null) null else sockFile`
  - `--controller <sock>`（有 sock 时）
  - `--controller-http <httpAddress> --controller-secret <secret>`（有 HTTP 地址时）
- 默认 `ControlChannel.IpcFirst`：先走 Unix socket；若 socket 文件不存在而 HTTP 地址
  存在，则 `probeWithFallback` 切到 loopback HTTP（bearer token）。
- `CoreController`（`:core` 的 `core/src/core/controller/`）用 Ktor OkHttp 客户端，
  本地通过 `UnixSocketFactory` 直接说 HTTP/1.1：
  - 超时：连接 5 秒、请求 10 秒；本地组查询 1 秒上限；
    响应体 16 MiB、单行 8 MiB 上限。
  - 认证：`Authorization: Bearer <secret>`（secret 非空时）。
  - REST 映射：
    - `GET /configs` → `TunnelState.mode`
    - `PATCH /configs` → 修改 mode
    - `GET /traffic`（取首行后断开）→ 打包的当前/累计流量
    - `GET /connections` → `ConnectionSnapshot`
    - `GET /proxies`、`GET /group`、`GET /providers/proxies` →
      节点/代理组（GLOBAL.all 决定顺序，provider 节点做底、`/proxies` 覆盖；
      保留 FlyCat 的 `fixed` 字段与 `Smart` 类型）
    - `PUT /proxies/{group}` `{"name":...}` → 选择节点（Selector 与 URLTest/Fallback
      的固定用同一端点）
    - `GET /group/{group}/delay`、`GET /proxies/{name}/delay`
    - `GET /providers/{proxies|rules}`、`PUT /providers/{proxies|rules}/{name}`
    - `GET /rules`、`PATCH /rules/disable` `{"<index>": bool}`
    - `DELETE /connections/{id}`、`DELETE /connections`
    - `GET /logs?level=debug` → 逐行 JSON `{type,payload}` 转 `LogMessage`
  - `CoreControllerLogStream`：同一时间只保留一个日志订阅；流断后 1.5 秒重试；
    单行 1 MiB 上限；observer 可收到 `onConnected/onError/newItem`。
  - provider 节点快照/列表带 5 秒/10 秒缓存与 generation，避免在 UI 路径上
    反复打满控制器；`endpointKey` 区分本地 IPC、本地 HTTP 与远端后端。
- `MihomoClashEngine` 统一变成 REST 后端（编译/预览组仍走进程内 Rust
  `liboverride`），`ConcordClashEngine` 保持现有 JSON-RPC 不变。

### [S2.5] 核心进程生命周期（VPN / Root）

- `CoreProcess` 负责：
  - `startVpn(config, stack, controlChannel, openTunnel)`：在生命周期锁内先 reap
    旧 core，再创建 TUN fd，准备 `<runtimeHome>`（清理旧 `clash.sock`、`core.log`、
    修复 selector `cache.db` 属主），生成 controller 计划，经
    `NativeProcess.start` 启动 `<nativeLibraryDir>/libmihomo.so`（失败时回退到
    `files/bin/mihomo` 的可执行副本），完成 CHANNEL 握手，启动 owner RPC 循环。
  - `startRoot(mode, config, controlChannel)`：通过 `su` 启动同一个 PIE shell，
    以 FIFO `<runtimeHome>/run.pipe` 投递配置；记录 `RootDaemonState`
    （pid、secret、mode、startTimeTicks、launchedAt、controllerHttp、fileProviders）。
  - `stop()` / `stopRoot()` / `reapBeforeLaunch()`：确认进程确实退出后才返回；
    `stop()` 在 SIGKILL 后进程仍存活时抛出 `VPN core <pid> is still running`。
    `reconnectRoot()` 由 `RootTunRootService.onCreate` 调用：若持久化的 root 守护进程
    仍存活，则恢复 `CoreProcess.current`（优先 Unix socket，`probeWithFallback` 再切 HTTP），
    并通过 `SessionRuntime.adoptRunningRoot` 让查询可用。
  - 日志：`core.log` 尾行、完整诊断日志、`CoreProcess.coreLogTail(context)`。
  - 控制器单例：`CoreProcess.controller(context): CoreApi`，通过
    `MihomoClashEngine` 供 UI / 服务进程查询。
- `RootDaemonState`（MMKV `root_tun_state`）与 `RootDaemonProbe`：通过 libsu
  persistent shell 检查 `/proc/<pid>/exe` 与启动时间，防止 pid 复用；支持应用重启后
  `reconnectRoot` 重新接管正在运行的 root 守护进程。
- `RootDaemonProbe` 的 `EXECUTABLE_NAMES = { "libmihomo.so", "mihomo" }`。

### [S2.6] 内核加载与目录（CoreArtifacts + KernelManager）

- `CoreArtifacts`：
  - `SHELL_NAME = "libmihomo.so"`、`LIBRARY_NAME = "libmihomocore.so"`、
    `LIBRARY_OPTION = "--core-library"`。
  - `shell(context) = <nativeLibraryDir>/libmihomo.so`。
  - `library(context)`：优先已下载活动内核（`KernelManager.installed(context)`），
    否则内置 mihomo 核（先查 `NativeLibraryLoader.coreLibraryFile` 解压副本，再查
    `nativeLibraryDir/libmihomocore.so`）；都不可得时报
    `Bundled Alpha mihomo core is unavailable`。
  - `arguments(context, coreArgs) = ["--core-library", library(context).absolutePath, *coreArgs]`。
  - `activeKernelShellAbi(context)` 转发到 `KernelManager`。
- `KernelManager` 升级为 shell ABI 兼容版本（保持 `object` 以兼容 FlyCat UI 调用）：
  - 索引兼容 `schemaVersion` 3..4；读取 `shellAbi`（2..3）、`runtime`（schema 4）
    或旧 `kernelKind`（schema 3），默认 `mihomo`；支持 `mihomo`（外置 shell ABI v3）
    与 `concord`（FlyCat 现有进程内 JSON-RPC）；其他 runtime 在安装校验时拒绝。
  - 内核文件名：mihomo 为 `libmihomocore-<id>.so`（活动内核库）与内置
    `libmihomocore.so`；Concord 保持 `libconcord-<id>.so` 与内置 `libconcord.so`。
    shell 固定为 `libmihomo.so`。
  - 已安装元数据记录 `id/name/version/commit/capabilities/kind/shellAbi`；
    旧元数据/旧命名文件不被当作活动 mihomo 内核。
  - 完整性校验：ELF 头/架构/字节序匹配设备 ABI；shellAbi ≥ 3 的 mihomo 核必须包含
    `kernel_descriptor` 与 `kernel_run`；Concord 仍要求
    `concord_start`/`concord_open_callback`/`concord_send`。
  - 保留 FlyCat 的插件安装（`installPlugin`/`installPluginUrl`，`kernel-plugin-v1`、
    认证 workflow、单 kernel 限制）、多 ABI 索引 URL、缓存 TTL 1 小时、
    128 MiB 大小上限、SHA-256 校验与原子替换。
  - 公开 API（供 UI 调用）保持：`fetchIndex`、`install`、`installPlugin`、
    `installPluginUrl`、`activate`、`removeKernel`、`installedKernelIds`、
    `installedName`、`installedKind`、`installedCommit`、`isInstalled`、`installed`、
    `activeKernelId`、`activeKernelKind`、`activeKernelRuntime`、
    `isEbpfKernelActive`、`BUNDLED_CORE_ID`、`KIND_MIHOMO`、`KIND_CONCORD`。
    新增 `activeKernelShellAbi`、`installedShellAbi`。
- `ControllerConfig`：从编译后 YAML 只读顶层 `external-controller:` 与 `secret:`
  （避免解析含 emoji 的整份配置）。

### [S2.7] FlyCat 运行时接入

- 编译：
  - `Compiler`（`core/src/core/bridge/Compiler.kt`）通过 `liboverride` 的
    `nativeCompile`/`nativeCompileRaw` 编译。
  - `CompiledConfigPipeline` 对 mihomo 只做编译、返回 `finalYaml`（不写磁盘，
    age 加密配置走 raw 模式再转 YAML）；对 Concord 保留现有
    `compileAndLoadConfigSummary`（JSON-RPC `config.apply`）。
- 启动：
  - `SessionRuntime` 把编译结果交给 `RuntimeTransport.start(spec, config)`。
  - `VpnTunTransport`（mihomo）：建立 VpnService TUN，调用
    `CoreProcess.startVpn(config, stack, ControlChannel.IpcFirst, openTunnel)`；
    系统 HTTP 代理端口从编译后 YAML 的 `mixed-port`/`port` 读取（若配置未声明且系统代理开启，
    则在启动前选择一个空闲回环端口注入顶层 `mixed-port`，保持原「随机 HTTP 监听」行为）；
    `stop()` 停止子进程。
  - `RootTunTransport`（mihomo）：调用
    `CoreProcess.startRoot(if (runMode == Ebpf) "ebpf" else "tun", config, ControlChannel.IpcFirst)`；
    `stop()` 停止 root 守护进程。
  - Concord 两个 transport 保持原路径（`Clash.startTun` / `Clash.startRootTun`）。
- 查询/控制：`MihomoClashEngine` 全部运行时方法走 `CoreController`；
  编译、预览组、预览 TUN 排除地址继续走 Rust。
  `queryConnectionsOverview` 由 `/connections` 映射；`drainClosedConnections`
  按连接 id 差集计算；日志通过 `CoreController` 日志流注入现有
  `ReceiveChannel<LogMessage>`；`takeUsage/ackUsage/stopUsage` 对 mihomo 返回空实现
  （与当前 `MihomoClashEngine` 默认实现一致）。
- 兼容性调整：
  - `NativeLibraryLoader` 不再把 mihomo 内核加载进应用进程；它负责解压载荷、
    加载 `liboverride.so`、暴露 `coreLibraryFile(context, name)`。
  - `Bridge` 只承担编译器/age 本地函数与 Concord 标志，不再 `dlopen` 业务符号。
  - 订阅更新：把 Go `config.FetchAndValid` 的职责移到 Kotlin
    （HTTP 拉取、YAML 合法性校验、`profile-title`/`subscription-userinfo`/
    `profile-update-interval`/`content-disposition` 解析、写入 staging、`FetchStatus` 上报），
    并保留 `ProfileProcessor` 现有 staging/原子替换/回滚逻辑。默认 User-Agent 为
    `ClashMetaForAndroid/<versionName>`；provider 文件不再预取，由 mihomo 在启动时按配置
    路径自动下载缺失文件。
  - `TrafficStatsPoller` 不再依赖进程内 push，也不再用 `TrafficPushHub.isActive`
    抑制轮询（否则轮询自己会刷新活跃时间导致自我节流）：每个节拍都经 REST 查询流量；
    连接快照按首次观测基线计算 `uploadDelta`/`downloadDelta` 产出关闭连接事件。
    `ProxyGroupManager` 的版本门控移除，`ConnectionPollingUseCase` 的增量查询改为全量 REST 快照。
  - `ConcordRuntime`、`ConcordClashEngine` 保持原路径；Concord 用量台账不变。

### [S2.8] 构建与打包

- 新增 CMake 工程：
  - `lib/native/compat/CMakeLists.txt` 构建 `libcompat.so`（`-O2
    -fvisibility=hidden -Wl,--gc-sections -Wl,--exclude-libs,ALL
    -Wl,-soname,libcompat.so`）。
  - `lib/native/shell/CMakeLists.txt` 构建 PIE 可执行文件 `libmihomo.so`
    （`-O3 -fPIE -fvisibility=hidden -Wall -Wextra -Werror`，
    `-pie -Wl,--gc-sections -Wl,--build-id=none -Wl,-z,relro -Wl,-z,now`，
    链接 `dl` 与 `Threads`）。
- 原生构建脚本（`scripts/native/*` 与 `scripts/native-build.main.kts`）：
  - `--compat` 构建 `jniLibs/<abi>/libcompat.so`；
  - `--shell` 构建 `jniLibs/<abi>/libmihomo.so`；
  - `--go`/`--core` 构建 Go 适配器 `jniLibs/<abi>/libmihomocore.so`（package
    `cfa/kernel`）。
- 打包：
  - `BuildSoPayloadTask.BOOTSTRAP_LIBRARIES` 增加 `libcompat.so`、`libmihomo.so`
    （必须保持可执行/可加载的原始 ELF）；`libmihomocore.so` 可继续走 XZ 压缩、运行时解压。
  - `app/build.gradle.kts` 的产物自检模式加入 `libcompat.so`、shell 与对应内核库。
  - CI 原生构建产物/校验步骤同步更新。
- 运行时目录：`<filesDir>/mihomo` 作为 `--home`，`clash.sock`、`core.log`、
  `run.pipe` 均位于其下。

## [S3] Out of Scope

- 不移植 YumeBox 的桌面端、界面与 GL 玻璃实现。
- 不移植 YumeBox 的 Rust/Go 内核适配器（`clash-rs`、`meow-rs`、`concord` shell ABI 适配器）；
  FlyCat 的 Concord 继续走现有进程内 JSON-RPC 会话，不做 shell 化。
- 不修改独立的 `LM-Firefly/Kernel-Builder` 仓库；其发布 schema 4 / Shell ABI v3 适配器内核
  属于发布侧工作。应用侧兼容并校验 schema 3/4 索引。
- 不移植 YumeBox 的 `PreviewCoreProcess` / `libpreview.so`：FlyCat 的预览分组由进程内 Rust
  编译器（`compileAndInspectGroups`）完成，不启动只读预览内核进程。shell/ABI 本体仍支持
  `preview` 模式，供未来复用。
- 不新增控制通道（IPC/HTTP）设置界面项；默认 `IpcFirst`，不支持 IPC 时自动回退 HTTP。
- 不移植 hybrid age key 生成（Rust 解密器也明确不支持 hybrid）。
- 不保留 `convertMrsToText`（MRS 文件预览会提示转换失败）。
- 不重写 FlyCat 的 Root TUN AIDL 服务结构；root 模式的内核启动放在现有 root 服务进程内完成。

## Tasks
- [x] T1: 新增 libcompat.so 与 Kotlin 原生桥接原语（CompatNative/Channel/NativeProcess/UnixSocket/UnixDomainSocket/UnixSocketFactory/ControlChannel） — acceptance: `:core` 编译通过，C 源能针对 Android ABI 编译出 libcompat.so (covers: S2.1)
- [x] T2: Rust/Compiler JNI 与 Bridge 调整 — acceptance: `Compiler.nativeCompile`/`nativeCompileRaw` 可用，key 辅助函数不再依赖 Go，Rust `cargo test` 通过 (covers: S2.1, S2.7)
- [x] T3: 实现 REST 传输层 CoreController/日志流/模型映射 — acceptance: 覆盖 S2.4 全部 REST 映射，`:core` 编译通过 (covers: S2.4)
- [x] T4: 新增 Shell ABI v3 的 PIE shell 与 mihomo Go 适配器 — acceptance: shell.c 与 adapter 能构建出 libmihomo.so/libmihomocore.so，CHANNEL 握手与 RPC 常量一致 (covers: S2.2, S2.3)
- [x] T5: 实现 CoreProcess/CoreArtifacts/ControllerConfig/RootDaemonState/RootDaemonProbe — acceptance: VPN/root 启停、配置与 TUN fd 交接、controller 计划与日志读取符合 S2.3/S2.5 (covers: S2.3, S2.5, S2.6)
- [x] T6: 升级 KernelManager 到 schema 3/4、Shell ABI v3 校验与新命名，并保持现有 UI API — acceptance: 现有调用点编译通过，新命名/校验/插件安装可用 (covers: S2.6)
- [x] T7: 把 MihomoClashEngine 重写为 REST 后端并保留 Clash 门面/Concord 引擎 — acceptance: ClashEngine 全部运行时方法映射到 CoreController 或 Rust 编译，`:core` 编译通过 (covers: S2.4, S2.7)
- [x] T8: 接入运行时：编译流水线、SessionRuntime、VPN/Root transport、订阅更新、流量/分组轮询兼容 — acceptance: `:runtime:service`/`:runtime:client`/`:app` 编译通过，mihomo 通过外置进程启动并可由 REST 查询 (covers: S2.7)
- [x] T9: 更新原生构建脚本、打包引导库与 CI 校验 — acceptance: 构建脚本产出 libcompat.so/libmihomo.so/libmihomocore.so，打包配置将它们纳入 (covers: S2.8)
- [x] T10: 全量验证与审查 — acceptance: Gradle 编译、Rust 测试、C/Go 原生构建结果记录在 Report (covers: S2.1–S2.8)

## Journey log
- 2026-12-26：确认范围用户选择「完整复刻」。发现 FlyCat 的 `ClashEngine` 是同步接口且被 UI/服务大量直接调用，因此保留接口、仅把 mihomo 实现换成 REST 后端，以最小化调用点改动；YumeBox 的 `CoreController`/`CoreProcess`/shell/ABI/KernelManager 迁入 `:core`，不新增 Gradle 模块。
- 2026-12-26：FlyCat 的订阅更新、AGE 密钥生成、MRS 预览与连接推送目前依赖 Go JNI；REST 化后按 S2.7/S3 分别迁到 Kotlin/Rust 或不支持。`drainClosedConnections` 用连接快照差集保持按应用流量统计。
- 2026-12-26：独立审查发现并修复：
  - `KernelManager.containsAllMarkers` 的 KMP 回退实现会在匹配 1 个字符后清零，导致所有内核安装/校验失败；改为带 `(maxNeedle-1)` 跨块重叠的流式 `contains`，并补充 ELF 小端校验。
  - `TrafficStatsPoller` 删除了原生 push 回调，却保留 `TrafficPushHub.isActive` 门控，导致轮询自己刷新活跃时间并把自己节流到约 6–13 秒；删除该门控，每个节拍均轮询。
  - `CoreProcess.stop()` 现在在 SIGKILL 后仍存活时抛异常；`CoreProcess.stopActive` 汇聚错误后抛出。
  - `RootTunRootService.onCreate` 调用 `CoreProcess.reconnectRoot` 并在存活时用 `SessionRuntime.adoptRunningRoot` 恢复会话；`reconnectRoot` 以 IPC 优先。
  - 删除未接入的 `PreviewCoreProcess` 与 `libpreview.so` 构建/打包项，S3 明确 FlyCat 预览分组走 Rust 编译器；`libpreview` 不进入构件。
  - `SubscriptionFetcher` 增加 YAML 校验、默认 UA 改为 `ClashMetaForAndroid/<versionName>`、`expire=0` 保留；provider 文件由内核启动时自动拉取，不做预取。
  - `MihomoClashEngine.queryGroupsBatch` 改为经 `CoreApi.queryProxyGroups(names, sort)` 保留排序参数。
  - Python 原生构建脚本恢复按 `external.mihomo.suffix` 选择 `smart`/`ebpf`/`meta` 补丁覆盖。
  - `libcompat.c` 在 `recvmsg` 返回 0/错误或截断时关闭附带的 `SCM_RIGHTS` fd，避免泄漏。
- 2026-12-26：第二轮复审确认上述 9 项修复均已在代码中落实、无剩余关键缺陷；随后补修非关键项：订阅响应空白校验、`portFromConfig` 仅匹配顶层 `port:`、`VpnTunTransport.stop()`/`SessionRuntime.stopInternal` 透传停止失败、清理 `jniLibs` 中残留的 `libpreview.so`。
