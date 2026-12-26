---
feature: control-channel
status: delivered
updated: 2026-12-26
source: feat/core-ipc-port
---

# 控制通道可选 IPC/HTTP（复刻 YumeBox）

## Report

**What was built** — 网络设置 → 内核管理新增「控制通道」下拉（IPC 优先 / HTTP，默认
IPC 优先，YumeBox 同款位置与回退语义文案）。偏好经 `NetworkSettingsReader.controlChannel`
→ `NetworkSettingsStore.enumFlow`（MMKV `network_settings`，存 `enum.name`）持久化，
`ServiceStore.controlChannel` 跨进程同键读取；`VpnTunTransport`/`RootTunTransport` 启动
时改传该偏好（不再硬编码 `IpcFirst`），`CoreProcess` 通道参数下发与运行期回退逻辑不动。
变更走 `setAndRestartIfNeeded`（300ms 防抖，运行中重启会话）。备份按逐字段清单纳入
（`NetworkSettingsBackup` 字段 + 导出/刷新/应用三处，旧备份缺键按默认解码）。五语言
文案齐全，区摘要补充回退说明。

**Verification** —

- `gradlew :core :data :runtime:service :locale :feature:settings compileDebugKotlin`
  → EXIT 0（评审修复前后各一次）
- `gradlew :app:assembleDebug` → EXIT 0（19:16 最终构建）
- 模拟器 E2E（emulator-5554）：默认 IPC 优先 → `clash.sock` 存在、会话
  `actualGroups=96`；UI 行显示 IPC 优先；切 HTTP → 防抖重启（destroy → 新 transport
  start → 新 shell）、`clash.sock` 消失、行显示 HTTP、外部资源页经 REST 正常加载
  SUB1–4；切回 IPC 优先 → 行显示 IPC 优先、`clash.sock` 重建（防抖重启 start 腿
  未拉起属既有 flake，见 Journey log，手动 START_CLASH 恢复）。

- 评审：初审 REQUEST_CHANGES（备份清单遗漏 CRITICAL）→ 补齐三处清单后复审 APPROVE。

## [S1] Problem

YumeBox 在 网络设置 → 内核 区提供「控制通道」下拉（IPC 优先 ✓ / HTTP），并把回退语义写进
区摘要（"IPC 优先在不支持时自动回退 HTTP"）。FlyCat 侧 core-process-protocol 已具备完整的
双通道能力——`ControlChannel` 枚举（`IpcFirst`/`Http`）、`prepareControllerPlan`（Http 且配置
含 `external-controller` 时不下发 unix sock 参数）、`probeWithFallback`（sock 缺失时运行期
回退 HTTP）——但所有启动点硬编码 `ControlChannel.IpcFirst`，用户无法选择，网络设置里也没有
该行。需要复刻 YumeBox 的可选实现。

## [S2] Design

### [S2.1 UI：网络设置 → 内核管理区新增「控制通道」行

- 位置：`NetworkKernelSection`（`feature/settings/.../NetworkSettingsScreen.kt`）中
  「当前内核」`GlassDropdownPreference` 之后、「检查更新」之前，与 YumeBox 截图顺序一致。
- 控件：`GlassDropdownPreference`（与当前内核同款），options =
  [`IPC 优先` → `ControlChannel.IpcFirst`, `HTTP` → `ControlChannel.Http`]，默认 `IpcFirst`。
- 区摘要 `Kernel.SectionSummary` 改写为提及控制通道与回退（对齐 YumeBox 文案）：
  zh-Hans「切换当前运行内核与控制通道（IPC 优先在不支持时自动回退 HTTP），或获取并下载远程内核」，
  其余语言同步语义。

### [S2.2 偏好契约与持久化

- `NetworkSettingsReader`（`core/.../SettingsContracts.kt`）新增
  `val controlChannel: Preference<ControlChannel>`。
- 唯一实现 `NetworkSettingsStore`：`override val controlChannel by enumFlow(ControlChannel.IpcFirst)`
  —— `enumFlow` 存 `value.name`（`"IpcFirst"`/`"Http"`），MMKV id `network_settings`
  （多进程）。**备份为逐字段清单**（非整库自动）：`NetworkSettingsBackup` 新增
  `controlChannel` 字段（默认 `IpcFirst`，旧备份文件缺键时按默认解码），
  `BackupRepository` 的导出构造、`refreshAfterRawStoreClear` 刷新清单、
  `applyNetworkSettings` 应用三处同步纳入。新键缺省即默认值，无需数据迁移。
- `ServiceStore`（runtime:service，直接读同一 MMKV）新增
  `val controlChannel: ControlChannel get() = readEnum("controlChannel", ControlChannel.IpcFirst)`
  —— `readEnum` 以 `enumValueOf` 解析 `.name`，与 `enumFlow` 写入格式一致；键名 =
  属性名 `controlChannel`。

### [S2.3 运行时灌入：传输层不再硬编码

- `VpnTunTransport.start`：`controlChannel = ControlChannel.IpcFirst` →
  `controlChannel = store.controlChannel`（已持有 `ServiceStore`）。
- `RootTunTransport`：新增 `private val store: ServiceStore = ServiceStore()`，
  Tun/eBPF 两个 `startRoot` 调用同样改传 `store.controlChannel`。
- `CoreProcess` / `prepareControllerPlan` / `probeWithFallback` **不改**——两种取值的
  行为已实现：
  - `IpcFirst`：同时下发 `--controller <sock>`（若配置有 HTTP 控制器则两者并存），
    客户端优先 IPC，sock 缺失时 `probeWithFallback` 回退 HTTP；
  - `Http`：配置含 `external-controller` 时只下发 `--controller-http`（不建 sock），
    客户端直连 HTTP；配置无 HTTP 控制器时保留 sock（预览/无控制器配置不致失联）。
- 启动点清单已核实：`startVpn` 仅 `VpnTunTransport` 调用，`startRoot` 仅
  `RootTunTransport` 调用，无第三处硬编码。

### [S2.4 变更语义：运行中防抖重启，未运行下次启动生效

- UI 写入走 `NetworkSettingsController.setAndRestartIfNeeded(preference, value)`
  （与 `tunStack` 同款）：值变化 → 写盘 → 300ms 防抖 → 若会话在跑则
  `restartConfiguredService()`；未运行则仅写盘，下次启动读取新值。
- 不做「仅下次启动生效」的免重启路径：与同类传输层设置（TUN 协议栈）行为一致。

### [S2.5 文案（5 语言）

`FlyStrings_NetworkSettings_Kernel` 新增三键 + `SectionSummary` 改写，覆盖
zh-Hans / zh-Hant / en / ja / ru 五份字面量（`locale/src/NetworkSettings.kt`），
`FlyStrings.kt` data class 与 `FlyTxt.kt` 访问器手写同步（locale 为 committed sources，
无代码生成）：

| 键 | zh-Hans | en |
|---|---|---|
| `ControlChannelTitle` | 控制通道 | Control Channel |
| `ControlChannelIpcFirst` | IPC 优先 | IPC First |
| `ControlChannelHttp` | HTTP | HTTP |

## [S3] Out of Scope

- 不改 `CoreProcess` 的通道参数下发与运行期回退逻辑（已有且经 E2E 验证）；
- 不做 remote controller（外部核心）路径的通道选择——`HttpClashManager` 走 TCP 属另一轴；
- 不做按运行模式（Vpn/Tun/eBPF）各自独立的通道偏好——单一全局偏好；
- 不涉及 Kernel-Builder 仓库（其 CI 调试为本会话后续独立 feature）；
- 不改 `ControlChannel` 枚举本身或其序列化名。

## Tasks

- [x] T1: 契约与存储 — acceptance: `NetworkSettingsReader.controlChannel` + `NetworkSettingsStore.enumFlow` + `ServiceStore.controlChannel` 就位，`:core` `:data` `:runtime:service` 编译通过 (covers: S2.2)
- [x] T2: 传输层灌入 — acceptance: `VpnTunTransport`/`RootTunTransport` 全部改传 `store.controlChannel`，源码中 transport 层无残留 `ControlChannel.IpcFirst` 硬编码，编译通过 (covers: S2.3) (depends: T1)
- [x] T3: 五语言文案 — acceptance: 三个新键 + SectionSummary 改写在 5 份字面量齐全，`FlyStrings.kt`/`FlyTxt.kt` 同步，`:locale` 编译通过 (covers: S2.5)
- [x] T4: 设置页 UI 行 — acceptance: 网络设置→内核管理出现「控制通道」下拉（IPC 优先/HTTP），切换写入偏好且运行中触发防抖重启 (covers: S2.1, S2.4) (depends: T1, T3)
- [x] T5: 模拟器 E2E — acceptance: 默认 IPC 优先启动后 `files/mihomo/clash.sock` 存在；切到 HTTP 后会话重启、`clash.sock` 不再创建、UI 运行中且外部资源页可加载（HTTP 控制器工作） (covers: S2.3, S2.4) (depends: T2, T4)

## Journey log

- **[T5] 重启编排 flake（非本特性回归）**：IPC→HTTP 切换时防抖重启完整走完（destroy →
  新 transport start → 新 shell）；HTTP→IPC 切换时偏好写入成功，但重启的 start 腿未拉起
  （启动日志尾部 `skipped, already running → destroy` 后无新 start，进程已亡），
  手动 `START_CLASH` 后 `clash.sock` 重建、会话正常。同一 `skipped → destroy` 模式在本
  特性代码进入前（18:27 `package_replaced` 后）已出现过，判定为既有重启编排竞态，
  记录待查，不阻塞本 feature 验收。
- **[T5] 验证证据**：默认/恢复后 `clash.sock` 存在；HTTP 下 sock 消失且外部资源页
  （走 REST `/providers/*`）正常加载 SUB1–4；UI 行三态（IPC 优先/HTTP 往返）与 MMKV
  持久化一致。
