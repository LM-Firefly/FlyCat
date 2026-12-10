---
feature: ci-concord-channel
status: delivered
updated: 2026-12-30
source: Moes
---

# CI Concord 通道（内置 concord 内核的完整编译分支）

## Report

**What was built** — `ci-channel.yml` 新增 `concord` 完整通道（11 个作业：geo、4×native ABI、
bundle、APK±extension、prepare-publish±extension、publish-release），发布到 `Concord`
标签（prerelease、`FlyCat-concord*` 资产前缀，`delete_existing_release` 清理悬空旧 tag）；
`reusable-build-native-abi.yml` 构建步骤按 `kernel_channel` 分支——mihomo 通道走
`--go --rust --shell --compat`（原命令为 `--go --rust`），concord/clash-rs/meow-rs 通道改走
`--runtime <id> --rust --shell --compat`（AdapterBuilder 产出同形 `libmihomocore.so`）。

**Verification** — `npx js-yaml` 解析两个 workflow → PASS；js-yaml 作业图检查 → PASS
（jobs=36、concord jobs=11、needs 无缺失无环）；`rg` 命名契约逐字段核对 → PASS；
独立 reviewer 审查 diff → APPROVE（spec compliance MET，无 critical/major，
3 minor 均为既有或无害项）。

## [S1] Problem

`UpdateSource.Concord`（更新标签 `Concord`、资产前缀 `flycat-concord` /
`flycat-concord-extension`）已在应用侧就绪，但 CI 没有任何 workflow 向 `Concord`
标签发布产物：旧的 concord 通道（`cec157f9`，现仅存在于悬空 tag `Concord`）在统一
多内核重构中废弃。用户在更新源选择 Concord 后拿不到更新。

同时现有 `ci-channel.yml` 只有 `pre`（alpha 内核）与 `smart`（smart 内核）两条
通道，缺少与二者对称、内置 concord 运行时的完整编译分支。

## [S2] Design

### [S2.1] 通道形态：完整链路 + 内置 concord 内核

在 `ci-channel.yml` 新增 `concord` 通道，镜像 `smart` 的完整作业图：

1. `build-geo-concord` → `reusable-build-geo.yml`（channel: concord）
2. `build-native-abi-concord-{armeabi-v7a,arm64-v8a,x86,x86_64}` →
   `reusable-build-native-abi.yml`（channel: concord, kernel_channel: concord）
3. `bundle-native-concord`（needs 上述 5 个作业）
4. `build-apk-concord-app` / `build-apk-concord-app-with-extension`
5. `prepare-publish-concord-app` / `prepare-publish-concord-app-with-extension`
6. `publish-release-concord` → `reusable-publish-release.yml`

命名契约（与 smart 对称，服务 `GitHubUpdateManager.releasePrefixesFor(Concord)`）：

| 字段 | 值 |
|---|---|
| channel | `concord` |
| artifact_prefix | `FlyCat-concord` / `FlyCat-concord-extension` |
| release_tag / release_name | `Concord` |
| meta_asset_name | `FlyCat-concord-meta.json` / `FlyCat-concord-extension-meta.json` |
| raw_apk_artifact_name | `apk-raw-concord-app` / `apk-raw-concord-app-with-extension` |
| publish_artifact_name | `publish-concord-app` / `publish-concord-app-with-extension` |
| prerelease | `true` |
| cleanup_assets / delete_existing_release | `true` / `true` |

`delete_existing_release: true` 会清掉悬空旧 tag `Concord`（指向 `cec157f9`）后按
当前 `github.sha` 重建，无需手工删 tag。

触发条件与 pre/smart 完全一致（push `Moes`/`Devs`、周调度、workflow_dispatch），
不新增独立触发器。

### [S2.2] `reusable-build-native-abi.yml`：按 kernel_channel 选择构建目标

现有构建步骤写死 `kotlin scripts/native-build.main.kts --go --rust`；mihomo 路径
（`--go` 产出 mihomo 适配器 `libmihomocore.so`）为 `--go --rust --shell --compat`。
concord 通道需要的是
`--runtime concord`（`AdapterBuilder` 产出同名 `libmihomocore.so`，Shell ABI v3）。

改动：构建步骤按 `inputs.kernel_channel` 分支——

- `alpha` / `meta` / `smart` / 空值 → 保持 `--go --rust --shell --compat`
- `concord` / `clash-rs` / `meow-rs` → `--runtime <kernel_channel> --rust --shell --compat`
  （跳过 `--go`：Rust 运行时通道不同步 `lib/mihomo/mihomo`，`--go` 会因缺失检出失败）

其余步骤（sync-kernel、cargo test/clippy、verify、upload）不变：
`sync-kernel.sh concord` 已支持（克隆 `lib/concord/concord` + 应用
`.github/patches/concord/`），verify 的四个 `test -f` 对 concord 同样成立
（shell/compat/override 与运行时无关；`libmihomocore.so` 由 AdapterBuilder 暂存）。

`Setup Go` 步骤保留：`--rust`（liboverride）内嵌 profile-yaml 仍需 Go 工具链。

**boring-sys ErrLib 修复步骤**（CI run `52737345563` 修订）：concord 通道首次运行时
armeabi-v7a/x86/x86_64 三个 ABI 在 `boring-sys 5.7.2` 报 `E0432: unresolved import
_bindgen_ty_1`（arm64 恰好 N=1 侥幸通过）。根因：boring-sys build 脚本找
`ERR_LIB_SSL:`（无空格）失败即回退 `_bindgen_ty_1`，而 bindgen 实际写出
`ERR_LIB_SSL : _bindgen_ty_N`（N 随 ABI 变）。修复：Sync kernel 后新增条件步骤
（`kernel_channel == concord || meow-rs`，对齐 Kernel-Builder）——在**适配器目录**
`cargo fetch`（对齐构建解析的 lock 版本 5.7.2）后跑 `scripts/boring_sys_fix.py`
（幂等 patch registry 源码）。clash-rs 不含此条件：其依赖树无 boring-sys，跑脚本会因
找不到源而失败。

### [S2.3] 不改动的部分

- `pull-request.yml`、`release.yml`、`Preview.yml` 不加 concord（PR 与 stable 仍走 alpha）。
- 不新增/不复活 `reusable-build-native-concord.yml`（旧 `libconcord.so` 旁载方案已废）。
- 应用侧零改动：`UpdateSource.Concord`、前缀匹配、设置项均已存在。
- Telegram notify 保持注释状态（与 pre/smart 一致）。
- geo 作业不涉及内核，仅 channel 标签不同，照抄 smart。

## [S3] Out of Scope

- clash-rs / meow-rs 通道（本次只做 concord；S2.2 的分支逻辑天然支持后续扩展）。
- Kernel-Builder 侧改动（concord 内核商店发布已由该仓库覆盖）。
- 应用内核商店 / `KernelManager` 行为。
- `update.source` 等 Gradle 属性语义清理（`-Pupdate.channel/tag/metaAssetName`
  当前无 Gradle 消费方，属既有事实，不顺手改）。

## Tasks

- [x] T1: `reusable-build-native-abi.yml` 构建步骤按 `kernel_channel` 分支选择
      `--go` 或 `--runtime <id>` — acceptance: 语法合法；alpha 路径为
      `--go --rust --shell --compat`（原 `--go --rust` 补 `--shell --compat`）；
      concord 路径为 `--runtime concord --rust --shell --compat`（covers: S2.2）
- [x] T2: `ci-channel.yml` 新增 concord 全链路 11 个作业（geo、4×native、bundle、
      2×APK、2×prepare-publish、publish-release）— acceptance: 作业图与 smart 对称，
      命名契约符合 S2.1 表格，needs 依赖无环（covers: S2.1）
- [x] T3: 验证 — acceptance: 两个 workflow YAML 解析通过；`rg` 校验命名契约各字段
      无拼写偏差（depends: T1, T2）

## Journey log

- 2026-12-30：CI run `52737345563`（Moes 分支）concord 通道 4 个 native 作业
  3 个失败（E0432 `_bindgen_ty_1`，arm64 侥幸过）。`scripts/boring_sys_fix.py` 本组
  早轮已写但零调用——修复 = `reusable-build-native-abi.yml` 补调用步骤；修法与时机
  （适配器目录 fetch）照抄 Kernel-Builder 已验证方案（run `51960262036` 全绿）。
  教训：旧提交 `cec157f9` 的 concord 通道经验（boring-sys fix、fetch 目录对齐）
  在统一重构后仍然有效，接通道时要一并找回。
