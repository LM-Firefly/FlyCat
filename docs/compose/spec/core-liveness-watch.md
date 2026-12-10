---
feature: core-liveness-watch
status: delivered
updated: 2026-12-28
source: Moes
---

# Core 存活监听：启动后死亡传播到 UI

## Report

**症状**（用户报）：轻触启动后 UI 显示 连接中→运行中 但 core 未活、VPN 图标瞬逝、
代理组为空、web dashboard 失联。**根因三层**，全部修复：

1. **core 启动即死**：Go runtime `crypto/rand` 在 16KiB 页内核上以
   `bad address` fatal（vDSO vgetrandom 页 straddle 用 4KiB 掩码误判，go.dev:66821）。
   修复：Go toolchain overlay 补丁（`.github/patches/go/0001-*` + `scripts/native/go_core.py`
   `go build -overlay` 交付）：状态间距 192→256 + vDSO 失败回退内核 getrandom(2)。
2. **core 死后无人收敛**：启动就绪窗口外无存活轮询，快照永久 Running。
   修复：`SessionRuntime.armLivenessWatch`（LocalTun 500ms / RootTun 2s 节流）→
   `convergeCoreDeath` → teardown + Failed 快照（lastError = "core process exited
   unexpectedly: \<core.log 尾\>"）→ `host.onStopped`。
3. **两个衍生「假连接中」**（T1 E2E 发现）：
   a. 进程死亡残留持久化 Starting → `StatusProvider.clearStaleStarting()` +
      60s grace 信任窗；
   b. `onStopped` 不销毁 TunService → 残留服务吞掉后续启动请求（onCreate 启动序列被
      跳过、reload 失败只记日志）→ `onStopped → stopSelf(lastStartId)`（YumeBox
      teardown 语义）+ `onStartCommand(startId)` 启动兜底（非 Running/Starting 且无
      在途 startJob 时补发 `launchSessionStart`）。

**验证**（emulator-5554 x86_64）：启动 → `session: started` + core 存活 + 运行中/VPN；
`kill -9` core 后 ≤2s 提示框含 "core process exited unexpectedly: \<tail\>"、首页回
轻触启动、ServiceRecord=0 + destroy 落盘（修复前：残留服务 + 假连接中卡死）；再次
点按走全新 onCreate 管线干净重启（新 core PID、95 组校验、代理组节点+延迟、
`/version` 200）；正常停止回归通过（core 退出、服务销毁、无幻象）。cargo test/clippy
（WSL）、assembleDebug 绿。证据存 `tmp/evidence/t1fix_*`（gitignored）。

**边界**：RootTun 监听无 root 环境，以代码评审覆盖（RootTun watch 按 2s tick 轮询
`rootLivenessProbe`，其结果缓存 400ms；readiness 路径另按 300ms 间隔节流 `trackedAlive`）；
onStartCommand 兜底为竞态窗口保险（E2E 不可确定性触发），主修复是 teardown 销毁服务。

## [S1] Problem

真机与模拟器复现同一症状：点「轻触启动」→ 首页显示 连接中→运行中、系统 VPN 图标
短暂出现后消失，但 core 实际已死——「代理」页策略组为空、web dashboard 连不上，
首页却仍显示「运行中/VPN」。

链路诊断（emulator-5554 复现，1:1）：
1. core 进程启动后数秒死于 `crypto/rand: failed to read random data: bad address`
   （go.dev/issue66821，DoH/TLS 探测期 SIGABRT）——**上游既有 flake**，昨日
   早前的远程配置 E2E（pre-port 构建）同签名已记录；真机同样必现（用户确认）。
   本 feature 不修 flake（见 S3），只修它暴露出来的链路问题。
2. VPN 图标消失 = core 进程持有 TUN fd，进程死亡 → fd 关闭 → TUN 接口塌掉 →
   系统撤销 VPN 网络（自动行为，非 app 缺陷）。
3. **真断点：启动完成后无人监听 core 存活**。FlyCat 仅在启动就绪窗口内检查
   `CoreProcess.isLocalCoreAlive()`（`SessionRuntime` 就绪路径，ControllerReadiness 30s 预算内）；
   `session: started` 之后没有轮询 → 快照永久停留在 Running → 首页假运行、
   代理组查询失败静默为空、看板失联。YumeBox 对应物为
   `RuntimeCoordinator.watchVpnCore`（500ms 轮询 + `coreLogTail` 报错 + teardown）
   与 `verifyOperation`，FlyCat 未移植。所需原语均已存在：
   `CoreProcess.isLocalCoreAlive()`、`CoreProcess.coreLogTail()`、`RootDaemonProbe`。

## [S2] Design

### [S2.1 存活监听（镜像 YumeBox RuntimeCoordinator）

- **VPN 监听**（镜像 `watchVpnCore`，YumeBox CORE_WATCH_INTERVAL_MS=500）：
  会话进入 Running（owner=VpnService）时启动协程，每 500ms 调
  `CoreProcess.isLocalCoreAlive()`；仍活 → 继续；已死 → 构造
  `"core process exited unexpectedly" + (": " + coreLogTail)` 经 fail 路径收敛。
- **收敛语义**（镜像 YumeBox `failIfVpnCoreDead`→`fail` 的实际行为）：在
  owner/phase 仍为 VpnService/Running 的前提下（防与主动 stop/reload 竞态，
  镜像 YumeBox 的锁内复查；若处于 reload 窗口或复查已活 → 重启监听）：
  先走既有 teardown（transport.stop → VpnService 停止，系统 VPN 图标随之正常移除；
  YumeBox 语义为等子进程消失+TunService 销毁后才返回），
  **phase=Failed + lastError=reason**（"core process exited unexpectedly: <tail>"）；
  teardown 成功 → owner=None，失败 → owner 保持 VpnService（"声称已关但 core 仍占
  tun 比失败更糟"——YumeBox teardownQuietly 注释语义）。快照经既有
  `publishSnapshot` 发布，首页回到「轻触启动」，lastError 走现有 UI 暴露面
  （若首页无错误展示位，则以 toast/现有错误通道呈现——实现时按现有机制就近选）。
- **Root 监听**：owner=RootTun && Running 时轮询 `CoreProcess.rootLivenessProbe()`
  （RootDaemonProbe，stack 已有），死亡同样收敛（Root 的 teardown 走既有
  RootTun 停止路径）。镜像 YumeBox `verifyOperation` 的 Root 分支。
- **作业生命周期**：start 成功后 launch、stop/失败路径 cancel（与
  ControllerReadiness 的启动窗口不重叠：就绪前由就绪检查负责，就绪后由本监听负责）。
- **verifyOperation 等价物**：YumeBox 在操作前也做存活复查；FlyCat 侧对应
  ——仅当现有代码存在同类前置点时接入（如 reload 前），没有则不强行新增，
  500ms 轮询已覆盖。

### [S2.2 不做什么（边界）

- 不改 core 启动/编译/配置链路；不改 ControllerReadiness 启动窗口。
- 不做早死自动重启（用户已选范围 A）。
- 不修 crypto/rand flake（上游 Go issue；真机必现已记录为后续高优先级项）。

## [S3] Out of Scope

- ~~crypto/rand / go.dev:66821 的根因与缓解~~ **已随本 goal 根因修复**（见 Journey
  2026-12-27 根因定位）：内核 vDSO vgetrandom 页 straddle 检查用 4KiB 页掩码对 16KiB
  页内核做判断，Go runtime 无回退直接 fatal——已以 Go toolchain overlay 补丁修复
  （`.github/patches/go/` + `scripts/native/go_core.py`），见 Journey；
- YumeBox RuntimeCoordinator 的其它编排（reload 状态机、policy observer 已在
  yumebox-config-override-port T4 移植）；
- UI 视觉重设计（复用现有 lastError/toast 展示面）。

## Tasks

- [x] T1: VPN 存活监听 — acceptance: 模拟器复现「启动后杀 core」（或等其自然死亡），
  500ms 内快照收敛为非 Running，首页显示轻触启动且 lastError 含
  "core process exited unexpectedly" 与 core.log 尾部 (covers: S2.1)
  — 已验收：`run-as kill -9` core 后 ≤2s（含 teardown）提示框报
  "core process exited unexpectedly: \<core.log 尾\>"、首页回轻触启动、服务销毁
  （ServiceRecord=0）。证据 `tmp/evidence/t1fix_kill_converged.png` 等。
- [x] T2: Root 存活监听 — acceptance: RootTun 模式下同样收敛（无 root 环境时以
  单测/代码评审覆盖，记边界）(covers: S2.1) (depends: T1)
  — 边界记录：模拟器无 root，RootTun 按 2s tick 轮询 `rootLivenessProbe.isAlive()`
  （结果缓存 400ms）+ `convergeCoreDeath` 收敛路径以代码评审覆盖（与 LocalTun 共享
  armLivenessWatch）。
- [x] T3: 验证与评审 — acceptance: cargo test/clippy、assembleDebug、模拟器 E2E
  T1 验收通过；评审 APPROVE (covers: S2.1) (depends: T1, T2)
  — cargo test 6 passed / clippy `-D warnings` 绿（WSL）；assembleDebug 绿；
  模拟器 E2E 全链（启动→杀 core 收敛→服务销毁→再点干净重启→代理组/API→正常停止）
  通过；feature diff 评审 APPROVE。

## Journey log
- **crypto/rand 真机必现**：用户真机与模拟器同症状；go.dev/issue66821 在
  DoH/TLS 探测期 SIGABRT。本 feature 只修状态传播；flake 缓解单独立项（优先级高）。
- **上一 feature（yumebox-config-override-port）T7 的 CI run 52100016413 曾被
  cancel，已 rerun，与本 feature 并行观察。**
- **crypto/rand 根因定位并修复（2026-12-27）**：插桩 core（fork 工具链 +
  `-overlay` 注入 `runtime/vgetrandom_linux.go` 探针）复现——`vgetrandom1 ret=-14`
  (EFAULT)，state=状态池 slot 42（首块 +8064=192×42）。算术定位：4KiB 页检查
  3968+144=4112>4096 判跨界拒收，16KiB 检查 8208≤16384 通过；内核 vDSO
  `getrandom.c` 的页 straddle 检查是唯一 `-EFAULT` 返回点，`PAGE_SIZE` 编译为
  4KiB 而运行时页大小为 16KiB——每 64 槽恰有 1 个中毒槽，TLS/健康检查高并发下
  必然被某 M 抽中；Go `internal/syscall/unix.GetRandom` 无回退 →
  crypto/rand fatal（#66821）。**修复**：`.github/patches/go/0001-*.patch` —
  状态间距 192→256（永不过 4KiB 边界）+ vDSO ret<0 时回退内核 getrandom(2)；
  `scripts/native/go_core.py` 以 `go build -overlay` 交付（GOROOT 不动，
  工具链漂移则补丁应用失败即报错）。**验证**：spacing=256/num=64、8 分钟
  浸泡零 fatal、`/version` 200、代理组有选中与延迟值。顺带：本机 kernel checkout
  陈旧（`http v0.2.1` pin vs `CloseHttp2Connections`）导致新构建失败，
  `sync-kernel.sh alpha` 刷新 + `go mod tidy` 对齐（与 CI 新鲜 checkout 一致）。
- **收敛链暴露的两个「假连接中」缺陷并修复（2026-12-27/28，T1 E2E 期间发现）**：
  1. **StatusProvider 残留 Starting**：进程被杀/崩溃后持久化阶段停留在 Starting，
     UI `resolveControlState` 把 Starting 映射为「连接中」且点按被吞。修复：ContentProvider
     `onCreate` 增加 `clearStaleStarting()`（进程级一次性）+ `reconcilePersistedRuntimeState`
     的 Starting 只在 `isStartingWithinGrace()`（60s）内信任，否则按服务存活复查收敛。
  2. **残留 TunService 吞掉新启动请求**：`onStopped`（core 死亡收敛/主动停止）原本只
     `markRuntimeIdle + sendClashStopped`，不销毁服务（对照 `reportFailure` 有
     `stopSelf`）——服务残留后下一次启动请求只达 `onStartCommand`，onCreate 启动序列被
     跳过；叠加 `setActiveProfile` 广播触发的 `scheduleReload` 在未启动会话上报
     "runtime not started" 且失败只记日志，持久化 Starting 永不翻转 → 「连接中」假死。
     修复（S2.1 teardown 终点 = TunService 销毁的 YumeBox 语义）：`onStopped` →
     `service.stopSelf(lastStartId)`（startId 感知，不误杀带更新启动请求的服务）；
     `onStartCommand(startId)` 增加兜底——会话非 Running/Starting 且无在途 startJob 时
     补发 `launchSessionStart()`（不以 reloadJob 为门槛，`runtime.start` 内部锁与在途
     reload 串行化），保证每次启动请求必达终态。
- **机制补全与 YumeBox 对比（2026-12-28）**：
  1. **触发机制实锤**：`zcat /proc/config.gz` = `CONFIG_PAGE_SHIFT=12`（vDSO straddle
     检查按 4KiB）而 `/proc/cmdline` 带 `page_shift=14`（运行时 16KiB 页，AT_PAGESZ=16384）
     ——检查页大小与运行页大小不一致才是暴露面。Go `vgetrandomGetState` 只避开
     `physPageSize`（16KiB）跨界，192B 间距（144B state 对齐 64B cache line）仍会跨 4KiB：
     85 槽池中毒槽 k≡21,42 (mod 64)，LIFO 出栈 → **第 43 个并发 rand M 命中 slot 42**
     （+8064，插桩探针 `vgetrandom1 ret=-14` 吻合）。峰值 ≥43 个 rand-using M（DNS
     `miekg/dns.id()` + TLS + cgo protect 风暴）即触发；编译一致的真 4K/16K 内核数学上
     不暴露。
  2. **YumeBox 对比结论**：并非免疫。其内置 `kernel-alpha.so` 实测 buildinfo=**go1.27.5**
     （与本地 1.27.3 的 `vgetrandom_linux.go`/`sysrand`/`getrandom_linux.go` 逐字节相同，
     上游 master/1.28rc1 仍未修），无任何 vgetrandom 补丁（CI 仅 GOROOT 打
     `disable_pidfd_on_android.patch`），mihomo 1.19.3x/`foss,with_gvisor,cmfa` 只影响
     触发速度。差异是**触发概率**：轻负载会话不把 LIFO 栈耗到 43 深；FlyCat 95 组配置
     （E2E expectedGroups=95）启动数秒即 DNS/健康检查风暴。多核心兼容/内核UI进程隔离
     与本 bug 无关（崩溃在 Go runtime 内；隔离只是让 core 死亡可见）。arm64 亦非免疫
     （64B cache line → 间距 192；仅假想 128B cache line SoC 得间距 256 而意外免疫）。
     启示：Kernel-Builder 内核渠道（同样嵌 Go runtime）亦应带此工具链补丁，暂列范围外。
