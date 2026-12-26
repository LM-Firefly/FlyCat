---
feature: remote-config-e2e
status: delivered
updated: 2026-12-26
source: feat/core-ipc-port
---

# 远程配置模拟器全流程测试（[Free]AllSub-AdBlock-TUN）

## Report

### What was built / verified

本 feature 为纯 E2E 验证（无产品代码改动），在 emulator-5554（x86_64, SDK 37）上用真实远程
订阅配置跑通全流程：

1. **T1 原生库补建**：`jniLibs/x86_64/libmihomocore.so`（宿主 `native-build.py --go`，导出
   kernel_run/kernel_descriptor）+ `liboverride.so`（WSL cargo-ndk，Linux NDK
   `/root/android-sdk/ndk/30.0.16248370`，`-P 33`）。
2. **T2 打包安装**：x86_64 debug APK（含四件原生库）装机（旧签名包先卸载）。
3. **T3 深链导入**：`clash://install-config?url=<encoded>`（显式 `-n` component 规避模拟器上
   其它 clash 应用劫持 scheme；确认按钮 content-desc="Confirm"）→ 配置入库并激活。
4. **T4 启动**：`am start -a …action.START_CLASH` → 首次因缺 geo 资源失败（见 Journey）；
   `--geo` 重建后会话 `session: started`、`actualGroups=96`、`clash.sock` 创建、UI 显示
   **运行中/VPN**、shell 进程 `libmihomo.so` 存活 >2min。
5. **T5 数据面**：`adb forward` 到 mixed-port 18888，宿主经代理
   `curl http://www.gstatic.com/generate_204` → **204**；`http://example.com/` → **200**。

### Verification commands / results

```bash
# T4 启动与内核
adb shell am start -a com.github.lmfirefly.flycat.action.START_CLASH
adb shell 'run-as com.github.lmfirefly.flycat sh -c "tail -30 files/local_tun_startup.log"'
#   → runtime verify: expectedGroups=95 actualGroups=96; session: started
adb shell 'ps -A -o PID,NAME | grep mihomo'   # → 14747 libmihomo.so（存活 01:19+）
adb shell 'run-as … sh -c "ls files/mihomo/"' # → clash.sock + core.log 21KB 存在
adb shell uiautomator dump …                  # → 文本含「运行中」「VPN」

# T5 数据面（宿主；本机已存在 18890→18888 forward，二次绑定会报 10013，复用即可）
adb forward tcp:18890 tcp:18888   # 若已存在则报 10013，直接复用
curl -g -x http://127.0.0.1:18890 http://www.gstatic.com/generate_204  # → HTTP 204
curl -g -x http://127.0.0.1:18890 http://example.com/                  # → HTTP 200
```

已知非阻塞观察（不构成本 feature 缺陷）：

- 首次启动 config.Parse 触发 `geodata.InitGeoIP()` 同步下载 geoip.metadb，超出 8s 就绪
  超时 → controller 未起即被杀。**根因是 debug APK 未打包 geo 资源**；`--geo` 重建打包后
  复现消失。设备侧还需删除残留半截 `files/mihomo/geoip.metadb`（长度>0 会跳过解压）。
- 远程配置的 proxy/rule provider 拉取（fly-sub.fly.dev 等）在模拟器网络下 EOF 失败，
  mihomo 按语义降级继续运行，数据面直连/已缓存规则可用（204/200 均通过）。
- expectedGroups=95 vs actualGroups=96 差 1：远端配置组数与 verify 采样预期不一致，
  verify 未因此中止会话（行为符合现有校验逻辑）。
- 宿主 `adb forward tcp:18888/18890` 二次绑定报 10013：两个本地端口上已存在先前建立的
  forward（netstat 见 adb PID 38100 LISTENING），curl 走 18890 实测 204/200 通过。

## [S1] Problem

用户要求用一份真实远程订阅配置
（`https://gist.githubusercontent.com/LM-Firefly/306448eb65b8e24d3abd9901f7ab9e6c/raw/[Free]AllSub-AdBlock-TUN[fly].yaml`，
71KB，含 TUN/rules/mixed-port:18888/external-controller 等真实字段）跑通全流程测试。
当前 worktree（`feat/core-ipc-port`，含 unified-multi-kernel 改动）尚未做过真机/模拟器 E2E：
`jniLibs/x86_64` 缺 `liboverride.so`（Rust 编译器，本轮改过 compiler/jni 源码，旧产物不可用；
Windows 宿主无 MSVC `link.exe`，须在 WSL 构建）与 `libmihomocore.so`（Go 适配器，宿主 `--go` 可编）。
模拟器 emulator-5554（x86_64, SDK 37）在线，应用 `com.github.lmfirefly.flycat` 已安装（旧版）。

## [S2] Design

### [S2.1] 范围（用户已在 Grill 确认：模拟器完整 E2E）

主机侧仅作为前置手段（补库、必要时先冒烟配置编译），主验收在模拟器上：
补建原生库 → 打 x86_64 debug APK → 装机 → 深链导入远程配置 → 广播启动 VPN（自动处理
系统授权对话框）→ 确认内核进程与会话 Running → 数据面（adb forward 到 mixed-port 18888
经代理请求外网）与启动链路（logcat/启动日志的 runtime verify 标记）验证。

### [S2.2] 原生库补建（T1）

- `liboverride.so`：WSL 内 `rustup target add x86_64-linux-android`（如需 arm64 一并加），
  将宿主 NDK `D:\MiDrive\Android\sdk\ndk\30.0.16248370` 拷入 WSL ext4（DrvFs 无执行位），
  `cargo ndk -t x86_64 build --release`（`lib/native/rust`）→ 拷回 `jniLibs/x86_64/`。
- `libmihomocore.so`：宿主 `python scripts/native/build.py` 等价入口
  （`scripts/native-build.py --go`，`ABI_APP_LIST=x86_64` 或全 ABI）→ `jniLibs/x86_64/`。
- 验收：两文件存在；`nm -D libmihomocore.so | grep kernel_run`（WSL/llvm-nm）有导出；
  liboverride 至少可被 `nm`/strings 确认含 `nativeCompile` JNI 符号。

### [S2.3] 打包与安装（T2）

- `.\gradlew.bat :app:assembleDebug`（x86_64 随 debug 默认 ABI 列表）；APK 内须含
  `lib/x86_64/{libcompat.so,libmihomo.so,liboverride.so,libmihomocore.so}`（或 XZ 载荷形式，
  以实际打包管线为准，装机后能运行即可）。
- `adb install -r -d <x86_64 debug apk>` 到 emulator-5554。

### [S2.4] 导入与启动（T3/T4）

- 导入：`adb shell am start -a android.intent.action.VIEW -d 'clash://install-config?url=<url-encoded>'`
  （IntentController：`INSTALL_CONFIG_HOST=install-config`，query 参数 `url`）。
  UI 出现导入确认时用 `uiautomator dump` + `input tap` 完成；导入后确认该配置成为 active
  profile（启动日志/数据库/后续 runtime verify 的 profileUuid）。
- 启动：`adb shell am start -a com.github.lmfirefly.flycat.action.START_CLASH`
  （manifest `${applicationId}.action.START_CLASH` 是 **activity** intent-filter，
  `MainActivity` 处理，非 broadcast）；首次 VPN 授权对话框自动点击允许。
- 验收：logcat 出现会话启动链路（spec create / runtime start / snapshot refresh），最终
  `runtime verify: actualGroups>0` 或等价 Running 标记；`adb shell ps -A | grep libmihomo`
  可见 shell 子进程。

### [S2.5] 数据面验证（T5）

- `adb forward tcp:18888 tcp:18888` → 宿主 `curl -x http://127.0.0.1:18888
  http://www.gstatic.com/generate_204`（期望 204）；再取一例实际 HTTP 请求验证代理转发。
- 失败时的证据链：启动日志（RuntimeStartupLogStore 文件，`adb shell run-as ...` 可读 debug
  包）、`<filesDir>/mihomo/core.log` 尾部、logcat 中 SessionRuntime/CoreProcess 标记。
- 发现缺陷 → 在本 feature 内修复并重验（最小改动，遵守 AGENTS 约定）。

### [S2.6] 边界与回退

- 深链/广播若因包名或签名差异失败，回退为 `adb shell am start` 带 `flycat://` 或
  `cmd package` 查询后的显式 component 启动；UI 自动化卡死超过合理重试即停，保留
  screenshot/uiautomator dump 证据并如实报告（不假装成功）。
- TUN 栈配置为 `stack: mips`——内核不支持时按 shell/adapter 的回退（gvisor）观察，不改配置。

## [S3] Out of Scope

- 不修改远程配置内容；不测试 root/eBPF 模式；不做多内核切换 UI 遍历（本配置只验证默认
  bundled mihomo 路径）；不提交/推送任何仓库。

## Tasks

- [x] T1: 补建 x86_64 原生库 — acceptance: `jniLibs/x86_64/{liboverride.so,libmihomocore.so}`
  存在且符号符合 S2.2 (covers: S2.2)
- [x] T2: 打包安装 debug APK — acceptance: `adb install -r -d` 成功，APK 含四件原生库
  (covers: S2.3) (depends: T1)
- [x] T3: 深链导入远程配置 — acceptance: 配置入库并成为 active profile (covers: S2.4)
  (depends: T2)
- [x] T4: 启动 VPN 并确认内核 — acceptance: 授权完成、shell 子进程存活、会话 Running 且
  actualGroups>0 (covers: S2.4) (depends: T3)
- [x] T5: 数据面验证与收尾 — acceptance: 经 18888 代理的 curl 返回 204/200，证据与结论记入
  Report (covers: S2.5) (depends: T4)

## Journey log

- **[T3] scheme 劫持**：模拟器装有 `com.follow.clash.Firefly/.dev` 等应用也注册了
  `clash://` scheme，VIEW intent 必须带 `-n com.github.lmfirefly.flycat/.MainActivity`
  显式 component；URL 需编码（PowerShell `[uri]::EscapeDataString` / curl `-g`）。
- **[T3] 导入确认按钮**：uiautomator 里「添加配置文件」是标题，确认按钮是
  `content-desc="Confirm"`（右上 ~(981,629)）；激活配置点 profile 卡 checkable 节点
  ~(922,554) → `checked=true`。
- **[T4 首次失败] geo 根因**：远程配置含 GEOIP 规则 → `config.Parse` →
  `geodata.InitGeoIP()` 同步下载 geoip.metadb（90s 超时），8s 就绪超时在 controller
  bind 前杀掉进程（clash.sock 从未创建，TCP 19090 refused，core.log 0 字节）。
  **修复**：`python scripts/native-build.py --geo` 生成 `build/generated/assets/geo/*`
  → 重建 APK；同时删除设备残留半截 `files/mihomo/geoip.metadb`（`ensureGeoAssetsPrepared`
  见 length>0 会跳过解压）。
- **[T4 重试成功]**：geo 解压（ASN 9MB/geoip 8.6MB/geosite 4.4MB）→ START_CLASH →
  `runtime verify: actualGroups=96` → `session: started` → clash.sock + core.log 生成 →
  UI「运行中/VPN」；期间 `AutoRestartService: check reason=package_replaced` 曾把导入页
  重新拉起，BACK 即回首页。
- **[T5] 数据面**：provider 拉取在模拟器网络下 EOF（非阻塞，mihomo 降级继续）；
  经 18890→设备 18888 forward：generate_204=204、example.com=200；shell 存活 >2min。
- **[环境] Windows 宿主**：多行 PS 脚本静默无输出（改用脚本文件）；`wsl bash -lc` 会吞
  `$变量`；宿主 `--rust` 因无 MSVC link.exe 失败属既有问题（WSL cargo-ndk 绕过）；
  KSP snapshot flake 删 `data/build` 重跑。
