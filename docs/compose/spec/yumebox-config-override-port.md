---
feature: yumebox-config-override-port
status: in-progress
updated: 2026-12-27
source: Moes
---

# YumeBox 配置/覆写全量移植（含 libc++_shared 打包移除）

## Report
[Not finalized yet]

## [S1] Problem

YumeBox 于 2026-12-26 落地 11 个 android 提交的配置/覆写重构
（`8e5643eb`…`22c5808f`）：真 passthrough、编译与运行时绑定拆分、Go YAML 解析器
（内核同款 `go.yaml.in/yaml/v3`）、RawConfig 类型保真、覆写链单索引、liboverride
单 .so 构建。FlyCat 与之平行演化，当前存在系统性偏差：解析用 noyalib/serde + Kotlin
snakeyaml（与内核类型语义不一致，且残留行式 short-id 扫描器）；`disableAllOverride`
只跳过 runtime patch、仍重新序列化（非字节级 passthrough），且
GlobalUaOverride/preview/系统端口拼接不受门控；编译器仍含 `patch/static_runtime.rs`；
覆写过滤逻辑在管线/仓库间重复。另：`libc++_shared.so` 是旁载 `libconcord.so`
时代（`59d8b14e`）的遗物，实证已无任何消费方（见 S2.6）。

参照基准：`D:\firefly\Documents\Github\YumeYucca\YumeBox` Moe @ `c6f307b6`
（终态契约已逐项提取，实现时以该仓文件为准）。

## [S2] Design

### [S2.1 范围与总原则

- **全量移植**上述 11 提交的 android 主题（含 `fc6e0e19` 架构拆分）；YumeBox 的
  desktop/OpenWrt/website/docs 提交不涉及。
- 适配差异：YumeBox 路径带 `android/` 前缀，FlyCat 仓库根即 android 工程；JNI 前缀
  `Java_com_github_yumeyucca_yumebox_*` → `Java_com_github_lmfirefly_flycat_*`
  （override.map、jni 函数名、Kotlin nativeConvert 按 FlyCat 包名 `com.github.lmfirefly.flycat` 重写）。
- **已决偏差（2 项）**：
  1. **GlobalUaOverride 保留**，但实现改走 YumeBox 覆写管线：spec 构建时在
     `resolveChain` 之后追加内部 materialize spec（沿用 `__global_ua_override__.yaml`
     文件机制），与用户链同入 Rust `apply_overrides`，编译器不做特判。
     保住 customUserAgent → 内核 provider 刷新 UA 一致性。
  2. **eBPF 忠实删除**：删 `EbpfBridge.materialize` 注入与 `ebpfBypassCn` 偏好，
     同时新增内置覆写 `ebpf_listener`（ebpf-in listener 模板）供 eBPF 模式一键启用；
     缺 listener 时 `validateRootMode` 报错并指向该内置。
- **对 FlyCat N/A**：`a2d9c497` 的 kernel 侧 host-dlopen 删除（FlyCat shell 从未引入
  `--host-library`）；其 app 侧 `nativePrepareHost`/`launchBytes` 语义照常移植。
- 任务顺序按依赖分层（T2→T3→T4；T1/T5 独立可并行）。

### [S2.2 Go YAML 解析器与 liboverride 单 .so 构建

对应 `8ecd78fd` + `a3b14df8` + `9b6f31e5` + `22c5808f`。

- **新 Go 模块** `lib/native/yaml/`（独立 go.mod，依赖 `go.yaml.in/yaml/v3` 与
  kernel 同版本）：
  - `profileyaml.go`：`Convert(input, mode)` 分发 `marshal`/`profile`/`override`/`parse`；
    alias 展开 + RawConfig schema 投影（override 模式 `override=true`）→ `json.Marshal`；
    cgo 导出 `profileyaml_convert`（`cmd/yaml/main_android.go`）。
  - `schema.go` + `schema_generated.go`（`internal/genschema` 从 RawConfig 生成标量
    目的地表；保 `00123` provider key、bool、嵌套字符串列表、provider path、typed ports）。
  - `cmd/yaml/main.go` CLI（host 测试用）。
- **Rust FFI**：`engine/yaml/bridge.rs`（Android：dlopen `profile_yaml_convert` +
  libc `free`；host：spawn `PROFILE_YAML_TOOL` stdin/stdout）；`engine/yaml.rs` 四模式
  分发（`yaml_to_json`=profile、`parse_yaml_override`=override、`parse`=parse、
  `stringify`=marshal）替换现有 noyalib 快路径；**删除**行式
  `add_yaml_tags_to_proxies_short_id`（对应 YumeBox 删 `short_id.rs`）。
- **Kotlin `YamlCodec`**（core/src/core/util）改为 nativeConvert（经已加载的
  liboverride）：`encode/decode/decodeProfile/fromJson/dumpMap/loadMap/loadValue/validate`；
  **移除 snakeyaml-engine 依赖**（core/build.gradle.kts、libs.versions.toml）；
  **删除** `ControllerConfig.kt` 行式 `external-controller` 抓取，改为
  `RuntimeProfile.Fields`（`YamlCodec.decodeProfile`）供 `CoreProcess.prepareControllerPlan`。
- **构建**（`scripts/native/rust_builder.py` + `build.rs` + `override.map`）：
  cargo-ndk `rustc --crate-type staticlib` → `liboverride.a`；
  `go build -buildmode=c-shared -ldflags "-extldflags=<whole-archive + version-script + -z nodelete …>"`
  `./cmd/yaml` → `jniLibs/<abi>/liboverride.so`（Go 运行时 + profileyaml + Rust 编译器一体）；
  `override.map` 导出 JNI 符号 + `override_compile_raw`/`override_free_string`（FlyCat 前缀）；
  非 Android target 的 `build.rs` 构建 `PROFILE_YAML_TOOL`；不再产出独立 YAML .so；
  `cli.py` 帮助与 clean 列表同步。
- Cargo 侧 `Cargo.toml`：crate 改 `staticlib`+`rlib`（Android 链接由 Go 完成）。

### [S2.3 编译与运行时绑定拆分

对应 `fc6e0e19` + `a2d9c497`（app 侧）。

- **CompileRequest 收敛**（core-model `CompiledConfig.kt` + Rust `model/request.rs`）：
  `schemaVersion, profileUuid, profilePath, overrides, outputPath, ageSecretKey?, passthrough`
  —— 删除 `profileDir`/`runMode`/`skipRuntimePatches`/`preview`。
- **Rust 编译器**（`compiler.rs`）终态流程：`validate_request_schema` → passthrough
  分支（S2.4）/ 读源（YAML 路径拒 age 加密）→ `yaml_to_json` → `load_overrides` →
  `apply_overrides` → `validate_root_config` → `normalize::encode_root` → fingerprint →
  可选原子写。**删除 `compiler/patch/runtime.rs`**（static/preview runtime patch 全套）
  与 `schema/defaults.rs`；`patch.rs` 仅剩 document/keys/values + `apply_override_document`。
- **host 层**：新 `host.rs` `prepare(yaml, profile_dir, preview) -> Result<String>`：
  解析 → `bind_providers`（URL-hash 路径 `<profile_dir>/providers/…`）→
  `validate_provider_paths`（越界拒绝）→ preview 时 `isolate_preview`（端口清零、
  控制器置空、剥 `external-ui/unix/ipc/pipe`、`listeners=[]`、tun off）→ encode。
  JNI `Compiler.nativePrepareHost(yaml, profileDir, preview): ByteArray`。
- **launchBytes**（`RuntimeSpec`/`RuntimeProfile`）：`preview || (!passthrough && hasProviders)`
  → `nativePrepareHost`，否则原始 UTF-8 字节（含 passthrough 源字节）；
  `launchVpn`/`launchRoot`/Preview 消费。
- **删除组件**：`TunOverride.kt`（tun/dns 几何注入）、`EbpfBridge.materialize` 与
  `ebpfBypassCn` 偏好（S2.1 偏差 2）、`GlobalUaOverride` 的旁路注入改为 S2.1 偏差 1
  的管线追加点。
- **Root Tun managed tun**：`TunConfig`（mihomo 风格键：enable/device/mtu/stack/
  inet4-address/…/route-exclude-address）序列化 JSON → `CoreProcess.startRoot` argv
  `--managed-tun <json>`，仅 `mode==Tun && !passthrough && managedTun`；shell/adapter
  消费。VPN 通道维持现有 `--stack/--gateway/--dns/--mode` argv。
- **eBPF 终态**：新增内置覆写 `ebpf_listener`（ebpf-in cgroup listener 模板，
  `BuiltInOverrideCatalog` 注册）；`validateRootMode` 要求 profile/覆写提供
  `"ebpf" in listeners` 且禁 TUN（镜像 YumeBox `RootRuntime.validateRootMode`）；
  `BuiltInOverrideCatalog.isRetired` 使已删除内置 id 被过滤而非报错。
- **age 路径**：age+overrides 走已有 `nativeCompileRaw` → `YamlCodec.fromJson`
  （镜像 YumeBox pipeline 分支：passthrough/明文 → `nativeCompile`）。

### [S2.4 真 passthrough

对应 `8e5643eb` + `9453137b`。

- **设置流**：`passthrough = disableAllOverride`；为真时 `overrideSpecs = emptyList()`
  （`SessionRuntimeSpecFactory` 三处：VPN/Root Tun/eBPF——eBPF 不再强制 `skipRuntimePatches=false`，该字段已删）。
- **Rust**：`compile_request_unlocked` passthrough 分支 = 拒 `write_output`
  （"only available in memory"）、`load_source_yaml`（age 走 `decrypt_age_source`）、
  直接返回源字节 + fingerprint、空 warnings；YAML 常规路径拒 age 加密；
  `compile_raw_request` 拒 passthrough（"passthrough is not a JSON conversion"）。
- **内核旗标**：`kernel_abi.h` `KERNEL_CAP_CONFIG_PASSTHROUGH (1<<6)` +
  `KERNEL_CONFIG_PASSTHROUGH_FLAG "--config-passthrough"`；kernel-abi crate
  `CAP_CONFIG_PASSTHROUGH` + `config_passthrough_requested(argc, argv)`；
  `shell.c` 解析入 `ShellArgs.config_passthrough`、策略错误（缺 cap；
  `managed_tun && passthrough` 拒；`passthrough && mode==preview` 拒）、legacy argv 剥离该 flag。
- **四 adapter**（mihomo：`lib/native/go/kernel/`；concord/clash-rs/meow-rs：`lib/native/adapters/<runtime>`）：
  `kernel_run` 读取 flag 并镜像 YumeBox 终态跳过行为——mihomo 仅在
  `configPassthrough && mode!=preview` 时注入 launcher 私有 `ExternalControllerUnix`
  （否则按现有逻辑清 profile 控制器；managed-TUN 继承描述符要求 `!passthrough`）；
  concord 跳过 provider rehoming/secret 提取、`ApplySetup::default()`；
  clash-rs 跳过 controller_http/secret/geo 注入（`passthrough && !preview`）；
  meow-rs `owned_config = None`（`mode=="test" || (passthrough && mode=="vpn")`）。
  实现时逐文件对照 YumeBox `android/kernel/adapters/*` 与 mihomo run.go/config.go
  等价物落到 FlyCat 对应层（go kernel entry 优先，mihomo 核心行为经
  `.github/patches/mihomo/` 补丁）。
- **运行态观察与持久化**：`RuntimeCoordinator.observeOverridePolicy`（收集
  `disableAllOverride.state`，与运行态报告的 passthrough——VPN `session.isPassthrough` /
  Root `rootDaemonState.load()?.passthrough`——不一致则 `reloadOperation`）；
  `RootDaemonState.Record` 增 `passthrough/profileUuid/configDigest`（MMKV
  `root_daemon_*` 键；`configDigest = SHA-256 hex` over launch bytes，`launchRoot` 计算）；
  订阅预取与 geo warmup 在 passthrough 下跳过；reconnect `requirePassthrough`、
  keep-serving/teardown 门控、preview 复用 digest 校验镜像 YumeBox `RuntimeCoordinator`
  对应点（FlyCat 若无同名类，落在其等价编排器——SessionRuntime/ProxyFacade 生命周期处，
  实现时按行为定位）。

### [S2.5 覆写链单索引与 retired 过滤

对应 `cbd787de` + `c4ba0084`。

- `ProfileBinding.executableIds(overrideIds, disabledOverrideIds)`：
  enabled − (`preset-*` legacy) − (`__runtime__` internal) − `BuiltInOverrideCatalog.isRetired`
  → distinct；执行点（pipeline、resolver）共用。
- `OverrideResolver.resolveChain(profileId) = executableIds → configStore.resolveSpecs(ids)`；
  `resolveSpecs`：builtin → `materializeBuiltInFile`，否则 metadata index →
  `findOverrideFile(configsDir, id, preferred?)`（先首选扩展名再全扩展名扫描，新 `OverrideFiles.kt`）。
- `MetadataIndex.withSanitizedBindings` 持久化过滤（legacy/retired/missing id +
  disabledOverrideIds 同步），两个 metadata 写点共用。
- pipeline 委托上述函数，删除自身的重复过滤/查找实现。
- GlobalUa 追加点（S2.1 偏差 1）位于 executableIds 解析**之后**，不经 id 过滤。

### [S2.6 libc++_shared.so 打包移除

**证据**（2026-12-27 实测）：
- APK 打包集 DT_NEEDED 无依赖：libmihomo/libcompat（C）+ libmihomocore(Go)+
  liboverride(Rust) 仅需 libc/libm/libdl/liblog；
- 内核商店四核实测无依赖：concord arm64+armeabi、meow arm64、clash arm64 的
  `libmihomocore.so` DT_NEEDED 均无 `libc++_shared.so`（boringssl 静态链入）；
- 无 `System.loadLibrary("c++_shared")`；YumeBox 从未打包过它；
- 系 `59d8b14e`（旁载 `libconcord.so`）时代遗物。

**移除点**：
1. `scripts/native/rust_builder.py`：删 `copy_cpp_runtime` 及 `ABI_TO_NDK_LIB_DIR`
   （S2.2 构建改造时该文件本就重写）；
2. `scripts/native/cli.py` clean 列表删 `libc++_shared.so`；
3. `.github/workflows/reusable-build-native-abi.yml`：verify `test -f` 与 upload
   条目删除；
4. `buildSrc/.../BuildSoPayloadTask.kt`：`BOOTSTRAP_LIBRARIES` 删条目与过时注释。

### [S2.7 验证边界

- Rust：`cargo test` + `cargo clippy -- -D warnings`（lib/native/rust）。
- Go：`go test ./...`（lib/native/yaml，含 profileyaml/schema 测试移植）。
- Python：`py_compile` 全部改动脚本 + `native-build.py --help` 冒烟。
- Kotlin：全模块 `assembleDebug`（KSP 经 `:data:compileDebugKotlin`）。
- 模拟器 E2E（emulator-5554，沿用既有远程配置）：
  1. 普通编译 + 覆写链生效（配置预览可见覆写结果）；
  2. 禁用所有覆写 → 源字节级 passthrough（启动成功、切换偏好触发重载、
     `RootDaemonState`/运行态报告一致）；
  3. preview 隔离（禁用覆写下预览可用）；
  4. customUserAgent → provider 刷新 UA（GlobalUa 管线追加点生效）；
  5. eBPF 模式：缺 listener 校验报错 → 启用内置 `ebpf_listener` 后通过（root 环境
     不可用时以编译期/单测覆盖，E2E 记 PRE-EXISTING 边界）。
- CI：push 后 FlyCat `CI Channel` 全绿（含 libc++ verify 行删除后的 4 ABI 构建）。

## [S3] Out of Scope

- YumeBox desktop/OpenWrt/analytics/website/docs 提交；
- Kernel-Builder 侧改动（模板即 FlyCat，KB 自动跟随；KB CI 另行观察）；
- 旧格式内核 release 资产兼容；
- 删除 GlobalUa 功能本身（改为管线实现，见 S2.1 偏差 1）；
- `snakeyaml` 之外的 UI 层改动；非 android 的 YumeBox 平台代码。

## Tasks

- [x] T1: 移除 libc++_shared 打包 — acceptance: 四处引用删除，py_compile +
  `assembleDebug` 通过，grep 仓库无 `libc++_shared` 残留 (covers: S2.6)
- [x] T2: Go YAML 模块与单 .so 构建 — acceptance: `lib/native/yaml` go test 通过；
  `cargo test`/`clippy` 通过；`native-build.py --rust` 产出单一
  `jniLibs/<abi>/liboverride.so`（含 profileyaml，无独立 YAML .so）；Kotlin YamlCodec
  native 化后 snakeyaml 依赖移除、全模块编译通过 (covers: S2.2) (depends: T1)
- [x] T3: 编译/运行时拆分与 host prepare — acceptance: CompileRequest 字段收敛；
  `patch/runtime.rs` 删除且 `cargo test` 通过；`nativePrepareHost` JNI 可用
  （preview 隔离单测/E2E）；TunOverride/EbpfBridge.materialize/ebpfBypassCn 删除，
  managed-tun argv 落地；GlobalUa 走管线追加点（E2E 生效）；内置 `ebpf_listener`
  注册 (covers: S2.3, S2.1) (depends: T2)
- [x] T4: 真 passthrough — acceptance: passthrough 编译返回源字节（单测：禁用覆写
  输出与源文件逐字节一致）；`--config-passthrough` 经 shell/四 adapter 贯通
  （grep 各 adapter 读取点 + E2E 切换重载）；RootDaemonState 摘要与观察者生效 (covers: S2.4) (depends: T3)
- [x] T5: 覆写链单索引与 retired 过滤 — acceptance: executableIds/resolveChain/
  findOverrideFile 落地且 pipeline 去重；retired id 过滤单测通过 (covers: S2.5)
- [x] T6: 全量本地验证 — acceptance: S2.7 的 Rust/Go/Python/Gradle 全绿 +
  模拟器 E2E 1–4 通过（5 视 root 环境记边界）(covers: S2.7) (depends: T2, T3, T4, T5)
- [ ] T7: CI 全绿 — acceptance: push 后 FlyCat CI Channel 全部 job success (covers: S2.7) (depends: T6)

## Journey log

- **crypto/rand flake 加剧（PRE-EXISTING）**：`crypto/rand: failed to read random data:
  bad address`（go.dev/issue66821，mihomo DoH/TLS 探测期 SIGABRT）今日命中率极高，实例
  多在 controller bind 前死亡；与早前远程配置 E2E 记录同签名、同为上游问题。
  一度存活 6min 的实例证明功能面正常。阻塞项仅剩长稳数据面复测（不在本 spec E2E 清单）。
- **jniLibs 陈旧产物陷阱**：`assembleDebug` 直接打包磁盘 jniLibs/<abi>/*.so，原生代码
  改动后必须按 ABI 先重建（本次 x86_64 liboverride 停在 T2 前 → UnsatisfiedLinkError
  nativeConvert 崩溃循环）；XZ 载荷缓存 files/nativelibs 需清一次。
- **KSP snapshot flake 复现**：`:data:kspDebugKotlin` "Number of loaded files in snapshots
  differs" → 删 data/build 重跑（AGENTS 已记录）。
- **UI 合成点击偶发不生效**：禁用所有覆写开关对 input tap/motionevent 间歇无响应
  （节点 enabled/clickable 正常），多次点击后生效；自动化翻转需重试。
- **contract/runtime 双胞胎类**：`RuntimeSnapshot` 在 api.contract 与 service.session 各有
  一份（含 RuntimeOwner），同包+同名导入导致解析随参数列表漂移；T4 把 passthrough 加错
  到 service 侧引发 12 个类型错误——补 contract 字段即修复。已记：新字段应加在被 import
  使用的那一份上。
