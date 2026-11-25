---
feature: miuix-rc07-audit
status: delivered
updated: 2026-12-30
source: feat/miuix-rc07-audit
---

# miuix 0.9.5-rc07 升级与自实现组件官方等效审查

## Report

**What was built** — 将 miuix 从 `0.9.5-rc06` 钉到 Maven Central 的 `0.9.5-rc07`（仅 `gradle/libs.versions.toml` 一行，六条 `top.yukonga.miuix.kmp:*` 均 `version.ref = "miuix"`）；完成 `:ui` 自实现组件 vs 官方 miuix 的 A/B/C/D 审计表（含行数/调用点数）；A 类仅 `PreferenceValueItem`（`BasicComponent` 纯透传）已删除包装并将 3 处调用点改为官方 `BasicComponent`，其余 B/C/D 按玻璃配方/产品差异保留。

**Verification** — 在 worktree `.worktrees/miuix-rc07-audit` 根目录执行：

| 命令 | 结果 |
|------|------|
| `.\gradlew.bat :ui:compileDebugKotlin`（版本 bump 后） | **PASS** BUILD SUCCESSFUL |
| `.\gradlew.bat :ui:compileDebugKotlin :feature:settings:compileDebugKotlin --rerun-tasks` | **PASS** 50 tasks executed, BUILD SUCCESSFUL |
| `.\gradlew.bat :app:compileDebugKotlin`（含全部 feature） | **PASS** BUILD SUCCESSFUL |
| `rg -w PreferenceValueItem`（worktree `*.kt`） | **PASS** 无匹配（exit 1） |
| `Select-String libs.versions.toml '^miuix = '` | **PASS** `miuix = "0.9.5-rc07"` |

无 JVM 单测可跑（仓库未接）；未跑 APK/模拟器目视（S2.4 边界外，记为可选后续）。无 `PRE-EXISTING` 失败项。

## [S1] Problem

- FlyCat 钉在 `miuix = "0.9.5-rc06"`（`gradle/libs.versions.toml`），Maven Central 已发布 `0.9.5-rc07`（`miuix-glass-android` metadata `release=0.9.5-rc07`）。
- `:ui` 内存在大量 `Glass*` / Preference / Dialog / Tabs 等自实现组件；其中一部分是官方 API 的**壁纸玻璃适配层**，另一部分可能是与官方重复的实现。需要一次对照审查，只把「高置信等效」项迁到官方实现，避免无谓 diff 与视觉回归。

## [S2] Design

### S2.1 版本钉扎（①）

- 仅改 `gradle/libs.versions.toml`：`miuix = "0.9.5-rc06"` → `"0.9.5-rc07"`。
- 解析渠道：现有 `mavenCentral()`（及 `mavenLocal()` 在前但不依赖本地发布）。**不**使用本地 miuix 检出的 rc07 之后提交，**不**改 `settings.gradle.kts` 仓库或 includeBuild。
- 本地检出 `D:\firefly\Documents\Github\YuKongA\miuix`（当前 `v0.9.5-rc07-27-g41c85734`）仅作 API 对照与行为查阅，不进入构建图。
- rc06→rc07 对 FlyCat 的已知 API 面：
  - `GlassShape`：主构造变 `internal`，但公开次构造 `(CornerSize×4, extension)` 与工厂 `GlassShape(cornerRadius, extension)` 仍在；`smoothing` 形参改名为 `extension`。FlyCat 现有调用（`GlassShape(cornerRadius)`、四角 CornerSize、`GlassDefaults.CornerRadius`）**不使用**被改名的命名参数，预期源码兼容。
  - 新增 `GlassActionBar`、`GlassPressGuard`、Boolean `Checkbox` 重载、`GlassDropdownPreference` 重载等；属增量。
  - 玻璃着色/`GlassShape` 几何（squircle）内部实现有较大 diff，可能有**视觉**差异而非编译错误——升级后需目视回归关键页。

### S2.2 审查范围与分类（②）

审查对象：`:ui/src/presentation/component/**` 中对等官方能力的自实现组件（含 `input/`、`dialog/`、`navigation/`、`card/`、`misc/`、`layout/` 中的组合组件），以及 feature 层若存在平行实现（预期无，feature 只消费 `:ui`）。

**分类（写入审计表，每行必须归入其一）：**

| 类 | 定义 | 动作 |
|----|------|------|
| A. 官方等效且行为对齐 | 官方 API 可直接替换，无 FlyCat 独有行为（壁纸采样、edge stroke 主题化、typed options、pager 跟手等） | **迁移**（高置信替换） |
| B. 薄适配层 | 包装官方 API 并叠加 FlyCat 玻璃配方（`glassCardSurface` / `themeEdgeStroke` / `glassSurfaceBackdrop`） | **保留**；文档标注「官方 X + 本地配方」 |
| C. 官方部分覆盖 | 官方有相近组件但缺关键能力（例：`SegmentedTabs` 的 pager 跟手指示器，官方 `GlassSegmentedTabRow` 仅索引弹簧） | **保留**差异部分；若静态路径已用官方则只记录 |
| D. 无官方等效 | 领域组件（图表、壁纸、FlyCat logo、业务卡片） | **保留** |

**高置信迁移门槛（全部满足才改代码）：**

1. 官方签名能覆盖现有公开调用参数（或调用点改动 ≤ 每处少量参数映射）；
2. 不引入 FlyCat 玻璃配方的视觉回退（若替换会丢 `glassCardSurface`/edge stroke，则归 B 不迁）；
3. 调用点数量可控（优先：无调用点、或仅 `:ui` 内部少量调用；feature 大面积调用的先评估 API 兼容再迁）；
4. 迁移后 `:ui` 及消费 feature 模块编译通过。

**预期对照关系（审计时逐条证实/推翻，非预先决定）：**

| FlyCat | 官方候选 | 预期类 |
|--------|----------|--------|
| `GlassTextField` | `miuix-glass` `GlassTextField`（已包装） | B |
| `GlassDropdownPreference` | 官方 `GlassDropdownPreference`（已包装，typed options） | B |
| `GlassSwitch` / `GlassCheckbox` | `basic.Switch`/`Checkbox` + `Modifier.glass` 或官方 glass 控件 | 待判：若仅换皮且丢配方→B；若可完整映射→A |
| `GlassTextButton` | `GlassDialogButton` / `TextButton`+glass | 多半 B（primary/danger/danger 语义 + 玻璃胶囊） |
| `PreferenceSwitchItem` 等 | `miuix-preference` `SwitchPreference`/`ArrowPreference`/… | 待判：已用 `BasicComponent`/`ArrowPreference`，可能已半官方 |
| `SegmentedTabs` | `GlassSegmentedTabRow`（静态路径已用） | C（pager 跟手为独有） |
| `SearchInputToolbar` | `GlassSearchOverlay` / `InputField` | 待判 |
| `AppDialog` 家族 | `GlassDialog`/`GlassDialogButton`（已用 `GlassDialog`） | B 或薄封装 |
| `GlassPopupHost` | `GlassPopup`/`GlassSecondaryPopup`/`GlassIconDropdownMenu` | 待判 |
| `GlassTopActions` | `GlassTopAppBar` actions / `GlassFloatingToolbar` / 新 `GlassActionBar` | 待判 |
| `TopAppBar`/`BottomBar` | `GlassTopAppBar`/`GlassNavigationBar`（已用） | B（业务插槽） |
| `Card`/`glassCardSurface` | `GlassCard`/`glassSurface` | B（全局壁纸层采样是架构核心） |
| `GlassScaffold` | `basic.Scaffold` + backdrop 提供 | B（`rememberLayerBackdrop` 装配） |
| `GlassProgressBar` | `basic.ProgressIndicator` + glass | 待判 |
| `GlassCapsuleSurface` | `glassPanel`/`GlassSurface`（已部分用） | 待判 |

#### S2.2.1 审计表（T2 落定）

证据基准：miuix 本地检出 tag `v0.9.5-rc07`；行数 = 当前 worktree 文件物理行；调用点数 = ripgrep `-w` 在 `ui`+`feature`+`app` 的总命中（含定义与 import，迁移前数据对 `PreferenceValueItem` 取自 `git grep HEAD`）。

| 组件 | 路径 | 行数 | 调用点数 | 官方候选 | 类 | 结论 | 证据摘要 |
|------|------|------|----------|----------|----|------|----------|
| `PreferenceValueItem` | `ui/.../misc/PreferenceItems.kt` | 17（已删） | 6 行 / 3 文件（base：2 import + def + 3 调用） | `basic.BasicComponent` | **A** | **已迁移** | 纯透传无玻璃配方；3 调用点改 `BasicComponent`，包装删除 |
| `PreferenceArrowItem` | 同上 | 含于 PreferenceItems 87 | 27 refs / 6 文件 | `preference.ArrowPreference` | B | 保留 | 已直接调用官方，仅默认参数糖 |
| `PreferenceSwitchItem` | 同上 | 含于 PreferenceItems 87 | 47 refs / 11 文件 | `preference.SwitchPreference` | B | 保留 | `BasicComponent`+`GlassSwitch`；官方固定自带 `Switch` |
| `PreferenceEnumItem` | 同上 | 含于 PreferenceItems 87 | 22 refs / 7 文件 | 官方无 typed enum 行 | B | 保留 | 委托 `EnumSelector`→`GlassDropdownPreference` |
| `EnumSelector` | `input/EnumSelector.kt` | 41 | 7 refs / 4 文件 | 同上 | B | 保留 | typed options 糖 |
| `GlassTextField` | `input/GlassTextField.kt` | 99 | 62 refs / 19 文件 | `glass.GlassTextField` | B | 保留 | 已包装官方+`glassCardSurface`+edge stroke+密码掩码 |
| `GlassDropdownPreference` | `GlassDropdownPreference.kt` | 67 | 40 refs / 14 文件 | `glass.GlassDropdownPreference` | B | 保留 | 已包装+typed `GlassDropdownOption<T>` |
| `GlassSwitch` | `input/GlassSwitch.kt` | 77 | 11 refs / 6 文件 | `basic.Switch` | B | 保留 | 透明底+壁纸玻璃胶囊 |
| `GlassCheckbox` | `input/GlassCheckbox.kt` | 77 | 12 refs / 6 文件 | `basic.Checkbox` | B | 保留 | 同上 |
| `GlassTextButton` | `GlassTextButton.kt` | 63 | 58 refs / 18 文件 | `glass.GlassDialogButton` / `basic.TextButton` | B | 保留 | 16dp 玻璃胶囊；官方 DialogButton 50dp 实心无 blur，不等价 |
| `DialogButtonRow` | `dialog/DialogButtonRow.kt` | 53 | 13 refs / 8 文件 | 官方无现成双钮行 | B | 保留 | `GlassTextButton`×2+`FlyTxt` 默认 |
| `AppDialog` | `dialog/AppDialog.kt` | 79 | 31 refs / 17 文件 | `glass.GlassDialog` | B | 保留 | 已委托官方并接线 `LocalGlassBackdrop` |
| `AppConfirmDialog` | `dialog/AppConfirmDialog.kt` | 43 | 15 refs / 5 文件 | AppDialog 家族 | B | 保留 | 业务确认文案糖 |
| `AppActionBottomSheet` | `dialog/AppActionBottomSheet.kt` | 341 | 34 refs / 18 文件 | `glass.GlassBottomSheet` 等 | B | 保留 | 弹层+玻璃边缘/槽位特化 |
| `EditBottomSheet` / `ToastDialogHost` | `dialog/*` | 62 / 85 | 0* / 3 refs | 官方 sheet/toast 不同形态 | B | 保留 | *EditBottomSheet 以其他入口组合；官方无等价产品形态 |
| `GlassProgressBar` | `GlassProgressBar.kt` | 62 | 5 refs / 3 文件 | `basic.LinearProgressIndicator` | B | 保留 | 自绘玻璃轨道；官方无壁纸采样 |
| `GlassSlider` / `GlassSliderPreference` | `GlassSliderPreference.kt` | 115 | 20+5 refs / 4 文件 | `basic.Slider` / `preference.SliderPreference` | B | 保留 | 透明 Slider 置于玻璃轨道 |
| `GlassScaffold` | `GlassScaffold.kt` | 71 | 74 refs / 38 文件 | `basic.Scaffold` | B | 保留 | `CompositeBackdrop` 架构核心 |
| `SearchInputToolbar` | `SearchInputToolbar.kt` | 117 | 9 refs / 5 文件 | `glass.GlassSearchOverlay` / `InputField` | B | 保留 | 已用 `InputField`；IME/焦点为产品交互 |
| `AppSegmentedTabRow` | `SegmentedTabs.kt` | 260（整文件） | 12 refs / 6 文件 | `glass.GlassSegmentedTabRow` | C | 保留包装 | 无 `pageFraction` 时直接调官方+主题色 |
| `ContinuousSegmentedTabRow` | 同上 | 含于 260 | 经 `pageFraction` 路径 | 官方仅索引弹簧 | C | 保留 | pager 跟手注释明文独有 |
| `ScrollableSegmentedTabRow` | 同上 | 含于 260 | 4 refs / 2 文件 | `glass.GlassScrollableTabRow` | C | 保留 | 官方无图标插槽 |
| `stickySegmentedTabs` | 同上 | 含于 260 | 3 refs / 2 文件 | 官方无 LazyList sticky | C | 保留 | 粘性头糖 |
| `GlassPopupHost` | `GlassPopupHost.kt` | 236 | 10 refs / 6 文件 | `GlassPopup*` / `GlassIconDropdownMenu` | C | 保留 | 官方基元+级联子页；FAB 锚点/anchorAlpha 差异有注释 |
| `GlassEntriesMenu` | `GlassEntriesMenu.kt` | 114 | 17 refs / 8 文件 | `GlassIconDropdownMenu` | C | 保留 | 同上（entries 数据模型宿主） |
| `GlassTopActions` | `GlassTopActions.kt` | 226 | Pill 14 + Icon 32 refs | `GlassFloatingToolbar` / `GlassActionBar` | C | 保留 | 顶栏 chrome+`suppressTransformSurface` |
| `TopAppBar` | `navigation/TopAppBar.kt` | 323 | TopBar 64 refs / 30 文件 | `GlassTopAppBar` | B | 保留 | 已包装官方，业务插槽 |
| `BottomBar` | `navigation/BottomBar.kt` | 256 | 9 refs / 3 文件 | `GlassNavigationBar` | B | 保留 | 已包装官方 |
| `Card` / `glassCardSurface` | `card/Card.kt` | 105 | glassCardSurface 42 refs / 20 文件 | `glass.GlassCard` / `glassSurface` | B | 保留 | 全局壁纸采样架构核心 |
| `ProfileCard` / `SectionCard` / `RoutingSwitchCard` | `card/*` | 293 / 29 / 151 | 业务引用 | 无 | D | 保留 | 业务卡片 |
| `GlassCapsuleSurface` | `GlassCapsuleSurface.kt` | 73 | 16 refs / 5 文件 | `glassPanel` 等组合 | B | 保留 | 弹层/胶囊表面助手 |
| `SectionSummary` | `SectionSummary.kt` | 39 | 5 refs / 2 文件 | `basic.SmallTitle` 糖 | B | 保留 | 标题摘要行薄封装 |
| `LoadingDotsWave` / `EmptyResourceIllustration` | `state/*` | 76 / 230 | 6 refs / 3 文件 · 插画自用 | 官方进度/空态不等价 | D | 保留 | 自定义动效/插画 |

**A 类汇总：仅 `PreferenceValueItem`。** 其余高玻璃依赖项按门槛 2 全部归 B/C；无「官方可直接替换且不丢配方」的第二例。

### S2.3 交付物

1. **审计表**：嵌入本 spec `Report` 落定前的 Design 附录或 `Report` 正文——列：组件路径、行数、调用点数、官方候选、分类 A/B/C/D、结论（迁移/保留）、证据（签名对照一句话）。
2. **版本 bump diff**：仅 `libs.versions.toml`（及若 rc07 迫使的最小源码修复）。
3. **A 类迁移 diff**：逐组件小步替换 + 编译验证。
4. **验证记录**：见 Tasks acceptance。

### S2.4 验证边界

- 无 JVM 单测可跑（仓库未接）；验证 = 编译 + 针对性代码审阅。
- 命令（在 worktree 根执行）：
  - `.\gradlew.bat :ui:compileDebugKotlin`（核心）
  - 若动到 feature 调用点：对受影响模块 `:feature:<name>:compileDebugKotlin`
  - 版本 bump 后至少 `:ui:compileDebugKotlin` 通过
- 完整 APK / 模拟器目视不作为本任务硬门槛（记为可选后续）；若编译失败或 API 破坏则必须修到通过。

## [S3] Out of Scope

- 不把本地 miuix 检出 rc07 之后 27 个提交接入构建。
- 不做全量组件重写或视觉改版；C/D 类只记录。
- 不改 `website/`、`CHANGELOG.md`（除非用户另要求发版说明）。
- 不开 PR / 不合并 / 不 push（Finish 阶段另行确认）。
- 不修复与本次无关的既有编译问题（若遇 `PRE-EXISTING` 单独标记）。

## Tasks

- [x] T1: 钉扎 miuix 0.9.5-rc07 — acceptance: `gradle/libs.versions.toml` 中 `miuix = "0.9.5-rc07"`，依赖可解析，`:ui:compileDebugKotlin` PASS（covers: S2.1）
- [x] T2: 产出组件审计表 — acceptance: 覆盖 `:ui` 玻璃/Preference/Dialog/Tabs/导航等对等组件，每行有 A/B/C/D 与迁移结论，写入本 spec（covers: S2.2）
- [x] T3: 执行 A 类高置信迁移 — acceptance: `PreferenceValueItem`→`BasicComponent`（3 调用点），包装删除，编译通过（depends: T2）（covers: S2.2, S2.3）
- [x] T4: 回归编译与整理验证记录 — acceptance: 见 Report Verification（depends: T1, T3）（covers: S2.4）

## Journey log

- 本地 miuix 检出已超 `v0.9.5-rc07` 27 个提交；按用户选择只钉 Maven rc07，检出仅作 API 对照。rc06→rc07 的 `GlassShape.smoothing→extension` 更名未触及 FlyCat 现有命名参数调用。
- 玻璃壁纸采样（`glassCardSurface` / `LocalGlassBackdrop` / `CompositeBackdrop`）使绝大多数 `Glass*` 包装无法在不丢视觉配方的前提下迁官方——审计表 B 类占绝对多数是架构结果，不是审查遗漏。
