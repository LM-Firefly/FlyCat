---
feature: unified-multi-kernel
status: delivered
updated: 2026-12-26
source: feat/core-ipc-port
---

# 统一多内核：按 YumeBox 方案收敛 mihomo/concord/clash-rs/meow-rs

## Report

**What was built** — FlyCat now treats all four kernel runtimes (mihomo / concord /
clash-rs / meow-rs) exactly like YumeBox does: every runtime ships as a single
`libmihomocore-<id>.so` (Shell ABI v3 cdylib exporting `kernel_descriptor`/`kernel_run`)
loaded by the PIE shell `libmihomo.so` in an out-of-process child; `KernelManager` uses one
file prefix, a `runtime` metadata/index field (schema 3/4 compatible), and shellAbi-based
ELF symbol verification. The in-process Concord path is fully removed (engine, JSON-RPC
bridge, Rust JNI session, usage ledger, transport/SessionRuntime/pipeline branches, the
`kernel.kind`/`KERNEL_KIND` packaging channel and its CI jobs). The app always launches
through `CoreProcess` + CHANNEL handoff + REST controller, compiles one mihomo-dialect
YAML through the in-process Rust compiler (per-adapter sanitization happens inside each
kernel adapter), and the Rust compiler's group inspect is now always the pure-Rust parse.
Rust adapters for concord/clash-rs/meow-rs were ported into `lib/native/adapters/` with
`scripts/native/cli.py --runtime <id>` builds, `sync-kernel.sh` support for the two new
kernels, and per-runtime patch sets. `LM-Firefly/Kernel-Builder` was aligned: runtime-keyed
channels (7 official, incl. clash-rs/meow-rs), unified `libmihomocore.so` artifacts,
schemaVersion-4 index with `runtime`+`shellAbi`, a merged `build-core` workflow, and 18
unit tests.

**Verification** —
- `.\gradlew.bat :app:assembleDebug` → PASS (`BUILD SUCCESSFUL`; Kotlin+Java+AIDL+KSP+dex+package; run again after review fixes)
- WSL `cargo test --lib` (`lib/native/rust`) → PASS (53 passed, 0 failed)
- WSL `cargo clippy --lib -- -D warnings` → PASS
- WSL `cargo test` (`lib/native/adapters/kernel-abi`) → PASS (compiles)
- WSL `go test ./kernel` (linux/amd64, CGO) → PASS (`ok cfa/kernel`)
- WSL `go build -buildmode=c-shared -tags foss,with_gvisor,cmfa` → PASS (`nm -D` shows `kernel_run`, `kernel_descriptor`)
- WSL `scripts/sync-kernel.sh alpha` → PASS (clone + 3 patches + `go mod tidy`)
- `python scripts/native-build.py --shell --compat` → PASS (armeabi-v7a, arm64-v8a, x86, x86_64)
- `python scripts/native/cli.py --help` exit 0; `--runtime bogus` exit 2
- Kernel-Builder `python -m unittest discover -s tests -v` → PASS (18/18; plus validate-config “26 builds”, verify-release, verify-core smoke)
- Workflow YAML parse (`js-yaml`) after edits → PASS; residue `rg libconcord|kernel_kind|kernel.kind` in `.github/workflows` → zero hits
- **验证（复核轮）**：`.\gradlew.bat :app:compileDebugKotlin` → PASS；`:\app:assembleDebug` → PASS
  （`BUILD SUCCESSFUL`，清 `data/build` 绕过 KSP 快照抖动后重跑）
- Not run: `scripts/native-build.py --rust` on the Windows host (fails on missing MSVC `link.exe` — PRE-EXISTING host limitation per AGENTS.md; host `cargo check/test/clippy` PASS instead) and the full Android `--go` adapter build (time; host c-shared build + CI cover it)

## [S1] Problem

上一轮（core-process-protocol）把 mihomo 改成了外置子进程 + REST，但保留了折中：
Concord 仍走进程内 JSON-RPC（`ConcordRuntime`/`ConcordClashEngine`/`ConcordBridge` +
`lib/native/rust/src/jni/concord.rs`），内核安装采用双命名
（`libmihomocore-<id>.so` 与 `libconcord-<id>.so`）与 `kernelKind` 分支校验，
`LM-Firefly/Kernel-Builder` 只覆盖 mihomo/concord 且两者产物形态不同
（`libmihomo.so` vs `libconcord.so`），完全没有 clash-rs / meow-rs。

YumeBox 的实际方案是**四运行时完全同构**（`android/kernel/channels.json`：
alpha/meta/smart/ebpf=runtime `mihomo`，另有 `concord`/`clash-rs`/`meow-rs`）：

- 所有运行时统一产出 `libmihomocore.so`（cdylib，导出 Shell ABI v3 的
  `kernel_descriptor`/`kernel_run`），由同一 PIE shell `libmihomo.so`
  以 `--core-library` 在子进程 dlopen；Concord 不再有进程内会话。
- `KernelManager` 单一安装前缀 `libmihomocore-<id>.so`，元数据/索引以
  `runtime` 字段（mihomo|concord|clash-rs|meow-rs）标识运行时，
  校验只看 ELF + shellAbi 符号（v3: `kernel_run`+`kernel_descriptor`）。
- 启动/控制/预览只有一条路径（CoreProcess + CHANNEL 握手 + REST 控制器），
  运行时差异全部下沉到各自 adapter 的 `prepare_yaml`/`prepare_config` 清洗。
- 构建侧（`YumeYucca/Kernel-Builder` thin runner + YumeBox 内置 builder）
  按 `runtime` 选 Go/Rust 工具链与 adapter，产物统一打包为
  `kernel-<id>.so.xz` + schemaVersion 4 索引（每 kernel 带 `runtime`）。

目标：FlyCat 迁移复刻该方案——**选项 1（用户已确认）**：完全统一格式，
clash-rs/meow-rs 一并纳入，移除 in-process Concord，`LM-Firefly/Kernel-Builder`
同步升级到同样产物格式；旧 `libconcord-*` 安装不再识别（不做迁移）。

## [S2] Design

### [S2.1] 统一内核标识与安装（app 侧）

- 运行时集合固定为 `mihomo | concord | clash-rs | meow-rs`
  （`KernelManager.SUPPORTED_KERNEL_RUNTIMES`）。
- 文件命名：所有已下载内核一律 `libmihomocore-<id>.so`，内置回退
  `libmihomocore.so`；删除 `libconcord-*` 前缀、`coreLibraryName(kind)`、
  `libraryFile` 的 kind 分支。`removeKernel` 仍清理两种旧前缀（一次性清理存量）。
- 元数据 `InstalledKernel` 写入 `runtime` 字段；读取时 `runtime` → 旧 `kind`
  → 默认 `mihomo`（旧 mihomo 安装可继续识别；旧 concord 安装因文件前缀不符
  自然失装）。
- `Kernel`（索引项）沿用 `resolvedKind = runtime.ifBlank { kernelKind }` 兼容
  schema 3/4；校验 `runtime ∈ SUPPORTED_KERNEL_RUNTIMES`。
- 完整性校验按 shellAbi 统一：`>= 3` 必须含 `kernel_descriptor`+`kernel_run`，
  `== 2` 必须含 `MihomoMain`；**删除 `concord_start`/`concord_open_callback`/
  `concord_send` 分支**（concord 今后以 Rust adapter 形态导出 v3 符号）。
  ELF 类/机器校验继续按设备 ABI（4 ABI 构建）。
- 公开 API 签名保持（`fetchIndex/install/activate/removeKernel/installedKind/
  activeKernelKind/activeKernelRuntime/activeKernelShellAbi/...`），FlyCat 特有
  能力（多 ABI 索引 URL、1 小时索引缓存、kernel-plugin 安装）保留。
- `CoreArtifacts.library(context)`：有活动已下载内核（任意 runtime）即返回之，
  否则内置 `libmihomocore.so`；删除 `installedKind == KIND_MIHOMO` 条件与
  Concord 不进 shell 的注释逻辑。

### [S2.2] 移除 in-process Concord，收敛单一引擎

- 删除：`core/src/core/concord/{ConcordRuntime,ConcordClashEngine}.kt`、
  `core/src/core/bridge/ConcordBridge.kt`（含 `TunInterface` 若仅此使用）、
  `lib/native/rust/src/jni/concord.rs` 及 `liboverride` 内 concord 会话代码。
- `Clash` 门面：`ClashEngines.current` 固定为 `MihomoClashEngine`（REST +
  Rust 编译），删除引擎分发；`MihomoClashEngine` 保持上一轮的 REST 后端。
- 删除 Concord 专属用量台账：`Clash.takeUsage/ackUsage/stopUsage` 及
  `AppTrafficStatisticsCollector` 的 ledger 方法、`CoreDiModules` 的
  `usageLedgerEnabled` 接线（消费方本来就按「无台账」处理）。
- `Bridge`：删除 `isConcord` 标志与 Concord 相关 JNI 声明；保留编译器/age
  本地函数。`lib/native/rust` 中 `compiler/mod.rs` 对 concord 字样的引用
  仅做去依赖清理，不动编译器行为。
- 编译流水线：`CompiledConfigPipeline` 恒定走 Rust 编译产出 YAML
  （删除 `compileAndLoadConfigSummary` JSON-RPC 分支）；四运行时共用同一份
  mihomo 方言 YAML，由各 adapter 在启动时清洗（YumeBox 同构）。

### [S2.3] 运行时接入去分支

- `VpnTunTransport`：恒定 `CoreProcess.startVpn(...)`；`openTunnel` 去掉
  `concord` 参数（系统代理端口注入走既有 mihomo 路径）；删除
  `Clash.startTun/startHttp` 调用。
- `RootTunTransport`：删除 `ConcordRuntime.isActive()` 分支与
  `Clash.startRootTun` 路径；`/proc` exe 匹配只保留 `libmihomo.so`
  （外置 shell 名）。
- `SessionRuntime`：删除全部 `ConcordRuntime.isActive()` 分支（编译路径、
  日志尾读取、就绪探测统一走 CoreProcess/REST）。
- `CoreProcess` 协议不变（CHANNEL 握手、owner RPC、controller plan 按
  `activeKernelShellAbi`），四运行时共用。
- 重载语义对齐 YumeBox `VpnSession.reload`：配置重载 = 先编译（编译拒绝时旧内核
  不受影响、状态不动），再 `transport.start` 重启外置内核；新内核启动或就绪失败时
  回滚重启上一份配置，回滚也失败才进入失败态。取消（停止请求/新重载取代）不触发回滚。
  进程内无热重载（cmfa 构建打开了 `route.SetEmbedMode(true)`，REST 的 `PUT`/`PATCH
  /configs` 在 Android 上被禁用，与 YumeBox 一致）。
- 接管后的 root 守护进程（`adoptRunningRoot`，内存里没有上一份 spec/config）收到
  重载时直接重启拉起，而非报「runtime not started」。
- 就绪等待的存活判据：VPN 子进程走进程存活检查；root 守护进程经 `RootDaemonProbe`
  探测并按其 300ms 间隔节流（对齐 YumeBox `RootRuntime`）。

### [S2.4] Rust 内核适配器移植（Shell ABI v3）

- 移植 YumeBox `android/kernel/adapters/*` 到 FlyCat
  `lib/native/adapters/{kernel-abi,concord,clash-rs,meow-rs}`：
  - `[lib] name = "mihomocore"`, `crate-type = ["cdylib"]`（产物统一
    `libmihomocore.so`）。
  - path 依赖改指 FlyCat 源码布局：
    concord → `../../../concord/concord/...`（`lib/concord/concord`）；
    clash-rs → `../../../clash-rs/clash-rs/...`；meow-rs →
    `../../../meow-rs/meow-rs/...`；`[patch.crates-io]` vendor 路径同步换算。
  - `kernel-abi` 与 `lib/native/abi/kernel_abi.h` 布局一致（v3）。
- 源码获取：`scripts/sync-kernel.sh` 增加 `clash-rs`、`meow-rs` 选项
  （repo/ref 取自 YumeBox channels.json：oxi-proxy/clash-rs@master、
  meow-rs/meow-rs@main），落 `lib/clash-rs/clash-rs`、`lib/meow-rs/meow-rs`
  （concord 已有）；模板补丁放 `.github/patches/{concord,clash-rs,meow-rs}/`，
  由 sync-kernel.sh 应用（移植 YumeBox `kernel/patches/{concord,clash-rs,meow-rs}`
  的补丁集）。
- 构建：`scripts/native/` 用通用 `AdapterBuilder`（cargo-ndk，BINDGEN/
  boring 环境沿用现 ConcordBuilder）替换 `ConcordBuilder`；
  `cli.py` 增加 `--runtime concord|clash-rs|meow-rs`（构建并 stage
  `jniLibs/<abi>/libmihomocore.so`）；`--go` 仍为 mihomo 适配器
  （产出同名 `libmihomocore.so`）。`scripts/native-build.main.kts` 透传。

### [S2.5] Kernel-Builder 对齐（`D:\firefly\Documents\Github\LM-Firefly\Kernel-Builder`）

- `kernel-builder.json`：每通道新增 `runtime`（缺省 `mihomo`），删除
  `kernelKind`；新增 `clash-rs`、`meow-rs` 通道（repository/ref/buildTags
  对齐 YumeBox channels.json；ABI 沿用 FlyCat 的 4 ABI 矩阵，eBPF 仍限
  arm64/x86_64）；顶层 `patches` 仅作用于 mihomo 通道，新增
  `patches/{concord,clash-rs,meow-rs}` 目录（移植 YumeBox 对应补丁）。
- builder 脚本：
  - `channel_kind` → `channel_runtime`；**所有通道统一产出/校验
    `libmihomocore.so`**；`verify-core` 按 shellAbi（读 config）要求
    `kernel_run`+`kernel_descriptor`，并校验 `source.json.runtime` 与通道一致。
  - `source.json` 增加 `runtime`；发布索引升 `schemaVersion: 4`，每 kernel
    带 `runtime`（不再发 `kernelKind`），`shellAbi` 继续来自 config；
    保留 FlyCat 现有多 ABI 资产名（`kernel-<id>-<abi>.so.xz`）与
    kernel-plugin 自定义发布。
  - `apply-patches` 目标改为 `.github/patches/<runtime>`（mihomo 通道保持
    现行为）。
- workflow `build-kernels.yml`：合并 `build-mihomo`/`build-concord` 为按
  runtime 的统一 `build-core` 矩阵（`matrix.channel.runtime` 选 Go 或 Rust
  工具链；Rust 走 cargo-ndk + 模板 `scripts/native --runtime <id>`；
  mihomo 走 `--go`），`verify-core`/`package-release` 按 runtime 传参。
- `tests/test_kernel_builder.py` 覆盖 runtime 字段、统一产物名与 schema 4 索引。

### [S2.6] 打包与构建配置（app 侧）

- `app/build.gradle.kts`：删除 Concord 通道特例（`kernelLibraryName` 分支、
  Concord 版本戳强校验、`KERNEL_KIND` buildConfigField）；内置内核恒为
  mihomo `libmihomocore.so`。`BuildConfigHolder.bundledKernelKind` 保留默认
  `"mihomo"`（`App.kt` 不再注入通道值）。
- `BuildSoPayloadTask`：BOOTSTRAP 仍为 `libcompat.so`+`libmihomo.so`（原始
  ELF）；压缩载荷只含 `libmihomocore.so` 等；删除一切 `libconcord` 引用。
- CI（`.github/workflows/reusable-*`）与产物自检同步去掉 libconcord、
  按 runtime 语义核对 `libmihomocore.so`。
- `feature/settings` 的内核列表 UI：仅在编译/语义需要处适配
  （`bundledKernelKind == KIND_CONCORD` 分支删除）；不重做界面。

## [S3] Out of Scope

- 只读预览进程 `PreviewCoreProcess`/`libpreview.so`：FlyCat 空闲预览分组继续
  走进程内 Rust 编译器（对 YAML 方言运行时无关），shell 的 `preview` 模式
  能力保留但不接线。
- 旧 `libconcord-<id>.so` 存量安装的迁移：不再识别为可激活内核，用户重新
  下载即可；`removeKernel`/新前缀扫描自然清理。
- 用量台账的 REST 替代实现（台账随 in-process Concord 一并删除）。
- YumeBox Kernel-Builder 的下载统计/Telegram 增强（LM 侧保留现有 notify）。
- kernel-store 界面重设计、hybrid age 密钥、MRS 文本预览（沿用上一轮 S3）。
- 本仓库不提交推送（GPG），`LM-Firefly/Kernel-Builder` 的改动仅落在其
  工作区，由用户决定提交。

## Tasks

- [x] T1: KernelManager 统一 runtime/命名/校验 — acceptance: 单前缀
  `libmihomocore-*`、metadata `runtime`、四运行时校验通过、concord 符号分支
  删除，`:core` 编译通过 (covers: S2.1)
- [x] T2: 移除 in-process Concord 引擎与台账 — acceptance: 删除
  ConcordRuntime/ConcordClashEngine/ConcordBridge/concord.rs 及引用，
  `Clash` 单引擎，Rust `cargo test`+`clippy` 通过 (covers: S2.2)
- [x] T3: transports/SessionRuntime/CompiledConfigPipeline 去 Concord 分支 —
  acceptance: 全部启动路径仅 CoreProcess，`:runtime:service` 编译通过
  (covers: S2.3, S2.2) (depends: T2)
- [x] T4: 打包与构建配置简化（KERNEL_KIND/libconcord 特例）— acceptance:
  gradle 配置无 libconcord/KIND_CONCORD 依赖，`:app` 配置与编译通过
  (covers: S2.6) (depends: T2)
- [x] T5: 移植 Rust 适配器与构建脚本（kernel-abi + 3 adapters、
  sync-kernel.sh、`--runtime` 构建）— acceptance: 适配器源码就位、路径依赖
  指向 `lib/<rt>`、`scripts/native/cli.py --runtime <rt>` 能启动 cargo-ndk
  构建流程（本地至少通过参数/路径自检） (covers: S2.4)
- [x] T6: Kernel-Builder 对齐（runtime 通道、统一产物、schema 4、workflow、
  补丁、测试）— acceptance: `python -m unittest discover -s tests` 通过，
  validate-config/verify-core/package-release 按 runtime 工作
  (covers: S2.5) (depends: T5)
- [x] T7: 残留审计（UI/CI/文档/`libconcord` 字样）— acceptance:
  `rg libconcord|ConcordRuntime|ConcordClashEngine|ConcordBridge|kernelKind`
  在 app 源码无残留（Kernel-Builder 兼容读除外），编译通过
  (covers: S2.1–S2.6) (depends: T2, T3, T4)
- [x] T8: 全量验证与独立审查 — acceptance: Gradle 编译、Rust test/clippy、
  Go test、builder unittest、脚本自检结果记入 Report (covers: S2.1–S2.6)
  (depends: T1–T7)
- [x] T9: 复核实现差异并按最佳实践落地 — acceptance: 重载失败可回滚、root 就绪
  存活探测、系统代理端口注入位置、内核缓存失效、构建脚本死配置均有结论与落实
  (covers: S2.3, S2.6) (depends: T8)

## Journey log
- 2026-12-26：调研确认 YumeBox 四运行时（mihomo/concord/clash-rs/meow-rs）全部走
  同一 Shell ABI v3 外置路径（`libmihomocore.so` + PIE shell），无进程内 Concord；
  `YumeYucca/Kernel-Builder` 是薄 runner，真正构建逻辑在 YumeBox 仓库内。用户选择
  选项 1（完全统一格式，不做旧 `libconcord-*` 双格式兼容）。
- 2026-12-26：Rust 编译器的组预览原按 `concord_active()` 分叉——concord 走纯 Rust
  解析、mihomo 走 `dlopen("libmihomo.so")` 的 inspect 符号。外置化后进程内根本不存在
  mihomo inspect 符号，该 dlopen 路径不可达；统一为恒定纯 Rust 解析（顺带消除
  mihomo 空闲预览依赖失效 dlopen 的隐患）。
- 2026-12-26：独立审查结论 T1–T7 全部达成；处置其发现：
  - major「重载=重启内核」：核对 YumeBox `VpnSession.reload` 同样 `transport.start`
    重启（编译拒绝保旧核、启动失败回滚上一份）。FlyCat 采用重启语义并写入 S2.3；
    「启动失败回滚上一份配置」与 REST 热重载列为未实现偏差（YumeBox 有回滚）。
  - 已修 minor：readiness 对 VPN 子进程崩溃改为主动探测（root 路径保持原判据）；
    `removeKernel` 缓存失效改为精确文件名匹配；Kernel-Builder workflow 删除无人读取的
    `EXTERNAL_{CONCORD,CLASH_RS,MEOW_RS}_BRANCH`。
  - 保留：`ensureSystemProxyPort` 头部插入（serde_yaml 不产生 `%YAML` 头，理论问题）、
    meow-rs Cargo `resolver` 保持上游原样（改 feature 解析风险大于收益）。
- 2026-12-26：环境备忘——`:data:kspDebugKotlin` 报
  “Number of loaded files in snapshots differs” 时清 `data/build` 即恢复（transform
  快照抖动，非代码问题）；本会话 PowerShell 多行脚本多次静默零输出，关键删除/批处理
  改用 Edit 工具或落盘 Python 脚本执行（呼应 AGENTS.md Windows gotcha）。
- 2026-12-26：两个 Kernel-Builder 仓库分工确认：`YumeYucca/Kernel-Builder` 仅
  `.env`+workflow（模板指向 YumeBox）；`LM-Firefly/Kernel-Builder` 为 FlyCat 独立
  builder，本次已按同一产物/格式升级（shellAbi 1→3、schemaVersion 4）。
- 2026-12-26：按用户要求复核审查后的实现差异，逐项定论并落地：
  - **重载回滚（原列为偏差，本轮实现）**：复核 YumeBox `VpnSession.reload` 确认其
    「编译被拒保旧核、启动失败重启上一份配置」是目标语义，而 FlyCat 原实现失败后
    无回滚、编译失败还会把状态留在 Starting。改为：编译先于状态切换；`transport
    .start` 后即记录 `(currentSpec, activeConfig)` 配对；启动/就绪失败在
    `NonCancellable` 内重启上一份配置，回滚也失败才 `rollback`；`CancellationException`
    不回滚（会话正在被拆掉）。`activeConfig` 随 `stopInternal`/`rollback` 清空。
  - **热重载不可行已确认**：cmfa 构建 `hub/route/patch_android.go` 的 `init()` 调
    `SetEmbedMode(true)`，REST `PUT/PATCH /configs` 被禁用，因此重启内核是唯一路径，
    与 YumeBox 一致（不是可优化的实现）。唯一例外：`PATCH /configs` 的
    `patchTunnelMode` 仍可用，但它只改 mode，不足以换配置。
  - **root 就绪存活探测（新修）**：`SessionRuntime.awaitProxyGroupsReady` 现按
    `spec.runMode` 分流 —— VPN 走 `CoreProcess.isLocalCoreAlive()`，root/eBPF 走
    `CoreProcess.rootLivenessProbe().trackedAlive()` 并按 300ms 节流（libsu 起 shell
    较贵）。此前 root 模式仅有经历时间判据，核心崩了要等满 8s 超时。
  - **接管后重载（新修）**：`adoptRunningRoot` 后 `currentSpec == null`，
    `reloadInternal` 会 `error("runtime not started")`；改为检测该状态后走
    `stopInternal` + `startInternal` 重启拉起。
  - **系统代理端口注入（加固）**：`ensureSystemProxyPort` 不再把 `mixed-port:` 插到
    文件第 0 行，而是插在首个映射键前，跳过 `#` 注释、`%YAML`/`%TAG` 指令与 `---`/
    `...` 文档标记。
  - **内核缓存失效（已修，本轮复核确认）**：`removeKernel` 按精确文件名失效，
    避免 `"alpha" ⊂ "smart-alpha"` 这类子串误伤。
  - **构建脚本死配置（已删）**：Kernel-Builder workflow 里无人读取的
    `EXTERNAL_{CONCORD,CLASH_RS,MEOW_RS}_BRANCH` 已删；`EXTERNAL_MIHOMO_*` 保留
    （模板 `scripts/native/config.py` 按 `key.replace('.', '_').upper()` 读取）。
  - **未采纳**：meow-rs 的 Cargo 补 `resolver = "3"` —— 与上游 YumeBox 逐行比对，
    差异仅限路径改写，上游本无 resolver，改它属于偏离上游的固有行为，保持原样。
