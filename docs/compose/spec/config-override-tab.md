---
feature: config-override-tab
status: delivered
updated: 2026-12-28
source: Moes
---

# 配置页双 tab 内嵌覆写（对齐 YumeBox）

## Report

**What was built** — 「配置」页（底部 tab 2）改为 app 层双 tab 容器 `ConfigTabPager`：`rememberSaveable` 持有「配置 | 覆写配置」选择，经 `tabRow` slot 下传到两个页面，渲染在各自 `GlassScaffold` content 首行、TopBar（标题行）下方（amendment：不在状态栏/TopBar 之上），内容区 top padding 让位给 tab 行。tab 0 渲染原 `ProfilesPager`，tab 1 内嵌覆写列表（`OverrideListContent`）。`OverrideListScreen` 的 `onNavigateBack` 可空（null 隐藏返回键），与 `Route.Override` 整页共用同一实现（整页不传 tabRow，行为与原页一致）。设置页移除「覆写」入口与 `GitMerge` import；`Route.Override` 路由保留兼容。feature/profiles 与 feature/override 无新增相互依赖，聚合只发生在 app 层。

**Verification** —
- `.\gradlew.bat :app:assembleDebug` → PASS（BUILD SUCCESSFUL；amendment 后 `compileDebugKotlin` 3 tasks executed 通过）。
- 模拟器 E2E（emulator-5554，安装新 debug APK）：① tab 行位置（amendment 核心）——dump bounds：TopBar 标题「配置」y=[228,367]，tab 行「配置|覆写配置」y=[404,475]，内容 y≥704（amendment 前 tab 在 y=49）；覆写 tab 同样布局（标题 y=[228,367] → tab y=404 → 分类 y=563）；② 覆写内嵌列表/分类/创建导入动作、无返回键（fresh dump）；③ 卡片动作菜单弹出（编辑/应用/导出，截图）；④ 「编辑配置」打开 JS 编辑器（截图）；⑤ tab 选择跨编辑器返回与底部导航往返保持（fresh dump）；⑥ 设置页无「覆写」入口（上轮 dump，本轮未动设置）。
- 独立 review（amendment 复审 subagent）：T6/T7 acceptance 全部 met（file:line 证据），padding 数学无双重 TopBar 空隙、null 路径与 amendment 前结构等价，无 critical；仅 import 排序 nit（已修）。

## [S1] Problem

覆写目前是独立页面，从「设置 → 覆写」（`SettingPager` 的 `ArrowPreference` → `openSecondary(Route.Override)`）进入，与「配置」页（底部 tab 2，`MainScreen` 的 `2 -> ProfilesPager(mainInnerPadding)`）分离。YumeBox 的做法是把覆写并入配置页：配置页用 `ScrollingTabPager` 双 tab（`SectionSubscription` | `Override.Title`）把覆写列表作为第二个 tab 内嵌展示，设置里没有独立覆写入口。用户要求参照 YumeBox 把配置覆写相关功能项合并到 FlyCat 的「配置」页面。

## [S2] Design

### [S2.1] 配置页双 tab 聚合（app 层）

- 合并点：`app/src/presentation/screen/MainScreen.kt` 的 `2 -> ProfilesPager(mainInnerPadding)` 改为 app 层双 tab 容器（新文件或 MainScreen 内部 composable，建议独立文件如 `app/src/presentation/screen/ConfigTabPager.kt`）：
  - tab 行：「配置 | 覆写配置」（`FlyTxt.ProfilesPage.Title` / `FlyTxt.Override.Title`），复用现有 `AppSegmentedTabRow`（`feature/override/ListScreen.kt` 已在使用该组件；样式与配置页现有分段控件一致）。
  - tab 选择状态 `rememberSaveable { mutableIntStateOf(0) }`：切出底部 tab 再回来保持选择；默认落在「配置」。
  - tab 0 渲染现有 `ProfilesPager(mainInnerPadding)`（行为不变）。
  - tab 1 渲染覆写内容（S2.2 的嵌入模式）。
  - 页级切换：两个 tab 各自保留现有页壳（TopBar、滚动状态、GlassScaffold），用 `Crossfade` 或直接分支渲染切换；不引入 YumeBox 的横向 `ScrollingTabPager` 滑动分页（FlyCat 无该组件，segmented tab 更贴现有风格）。
- 模块边界（AGENTS.md）：`feature/profiles` 与 `feature/override` 互不依赖；聚合只发生在 app 层。覆写 ViewModel 由 app 层 `koinInject<OverrideConfigViewModel>()` 获取（`app/src/presentation/navigation/OverrideNavigation.kt` 已有同款先例）。
- **[amendment 2026-12-28] tab 行位置**：tab 行不得位于页面 TopBar（标题「配置」/「覆写配置」）之上；改为经 `tabRow: (@Composable () -> Unit)? = null` slot 下传到两个页面，渲染在 `GlassScaffold` content 首行（`padding(top = innerPadding.calculateTopPadding())` 紧贴 TopBar 下方），内容区 top padding 让位给 tab 行（内容 `PaddingValues(top = 小间距, …)`）。`ConfigTabPager` 只持有 `rememberSaveable` 状态并构造 slot；`Route.Override` 整页（`OverrideScreen`）不传 tabRow（null，行为与原整页一致）。理由：首版把 tab 行放在 ConfigTabPager 的 Column 顶部，视觉上位于状态栏下、TopBar/标题之上，与 YumeBox（tab 在 TopBar 下方）及用户预期不符。

### [S2.2] OverrideListScreen 嵌入模式

- `feature/override/src/presentation/screen/ListScreen.kt` 的 `fun OverrideListScreen(onNavigateBack: () -> Unit, onOpenCodeEditor: ...)` 改为 `onNavigateBack: (() -> Unit)? = null`：
  - `null`（配置页嵌入）：不渲染 `NavigationBackIcon`，TopBar 标题与 actions（新建 `BadgePlus`、网络导入 `Download`）、`ScreenLazyColumn` 列表、卡片/菜单/新建与导入弹层、`OverrideApplyToProfilesSheet`、打开 `Route.OverrideConfigPreview` 编辑器全部复用现有实现，行为不变。
  - 非 null（`Route.Override` 整页）：与现状完全一致。
- `app/OverrideNavigation.kt` 的 `OverrideScreen` 继续传 `onNavigateBack = { navigator.pop() }`；`Route.Override` 路由保留（设置入口移除后作为兼容/内部跳转目标，不删页面代码）。

### [S2.3] 设置页入口移除

- `feature/settings/src/presentation/screen/SettingPager.kt` 删除「覆写」`ArrowPreference`（`FlyTxt.Settings.UiSettings.Override` → `openSecondary(Route.Override)`）及其 import（若无他处使用）。
- locale 字符串 `FlyTxt.Settings.UiSettings.Override*` 保留不删（避免五语言文件无谓 diff；后续清理另开任务）。

### [S2.4] 交互与数据契约

- 覆写 CRUD、应用到配置（`OverrideApplyToProfilesSheet`）、编辑器预览保存链路完全复用 `OverrideConfigViewModel` / `OverrideCrudUseCase` / `OverrideEditorStore`，无数据模型改动。
- 新建覆写的入口本就位于覆写 tab 内，无需 YumeBox 的「添加配置后跳到覆写 tab」联动。
- 不实现 YumeBox 的 per-profile 覆写（`Route.ProfileOverride`、`ProfileOverrideDraft/Selection`、profile 菜单 `OverrideSettings`）。

## [S3] Out of Scope

- per-profile 覆写页与草稿/选择模型（YumeBox `ProfileOverride*` 系列）。
- 删除 `Route.Override` / `OverrideScreen` / 覆写整页能力。
- 覆写数据层（store/repository/contract）与编辑器功能改动。
- YumeBox `ScrollingTabPager` 横向滑动分页组件移植。
- 设置页 locale 文案清理。

## Tasks

- [x] T1: OverrideListScreen 嵌入模式 — acceptance: `onNavigateBack` 可空；`Route.Override` 整页行为与现状一致；嵌入态无返回键，新建/导入/编辑/应用到配置可用 (covers: S2.2)
- [x] T2: 配置页双 tab 聚合 — acceptance: 配置 tab 顶部出现「配置 | 覆写配置」切换；两 tab 内容、TopBar、滚动正常；覆写完整链路在配置页内可用；feature/profiles 与 feature/override 无新增相互依赖 (covers: S2.1) (depends: T1)
- [x] T3: 设置页移除覆写入口 — acceptance: 设置列表不再出现「覆写」项；`Route.Override` 仍可编译与路由 (covers: S2.3)
- [x] T4: 编译与模拟器 E2E — acceptance: `.\gradlew.bat :app:assembleDebug` 通过；模拟器走查：配置页双 tab 切换、覆写 CRUD/导入/编辑器、设置无旧入口、配置 tab 默认选中 (depends: T2, T3)
- [x] T5: 独立审查并固化 Report — acceptance: reviewer 通过 spec compliance/correctness/codebase consistency 三结论；Report 填入命令与结果 (depends: T4)
- [x] T6: tab 行移至 TopBar 下方（amendment） — acceptance: 配置/覆写两 tab 的 TabRow 渲染在各自 TopBar（标题行）之下、内容之上；`Route.Override` 整页无 tab 行；`.\gradlew.bat :app:assembleDebug` 通过 (covers: S2.1 amendment) (depends: T5)
- [x] T7: amendment 模拟器 E2E 与复审 — acceptance: fresh dump/截图确认 tab 行位于标题下方且切换/保持/编辑器链路不回归；reviewer 复审 amendment 影响面 (depends: T6)

## Journey log

- 2026-12-28：模拟器 E2E 工具备忘（transferable）：本环境下 `adb exec-out screencap` 间歇性返回旧帧（页面已切到配置页/覆写 tab 时截图仍是首页），且 `uiautomator dump` 偶发 `null root node` 失败——失败时会读到上一次残留的 `/sdcard/ui.xml`。可靠做法：dump 前先 `rm /sdcard/ui.xml`，以新 dump 的 mtime/内容为准；截图与 dump 冲突时以 dump 为准，弹层（Compose Popup 菜单）uiautomator 抓不到则补截图。E2E 证据链：双 tab/覆写内嵌/设置入口移除/tab 保持用 dump，卡片菜单与编辑器用截图。
