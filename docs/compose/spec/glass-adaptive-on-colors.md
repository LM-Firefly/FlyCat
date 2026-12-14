---
feature: glass-adaptive-on-colors
status: delivered
updated: 2027-01-01
source: Moes
---

# 玻璃面文字亮/暗 on-color 自适应

## Report

**What was built** — 玻璃面文字/图标按壁纸平均亮度整套翻转亮/暗色板，且**不必逐页改调用点**：

1. 机制层：`FlyTheme` 成对 `PairedColorSchemes`；`glassSurfaceIsDark()` / `glassOnColors()`；`AppBackgroundSpec.wallpaperLuminance` → `LocalWallpaperLuminance`；`Card`/`GlassCapsuleSurface` 提供 `LocalContentColor`；`ProfileCard` 显式接线。
2. 环境层：`ProvideGlassAdaptiveTheme` 在 `AppNavContainer` / `ProxySheetActivity` 壁纸提供域内把 `glassOnColors()` 整套交给 `MiuixTheme`，页面/底栏既有 `colorScheme.on*` 自动跟随。
3. **弹层修复（本次）**：miuix `PopupLayout`/`DialogEntry` 把 content 挂到 **MainActivity 根 Scaffold**（在导航根自适应主题与壁纸 Local **之外**），导致「外部资源 → 操作」等 `GlassMenuItem` 退回主题档黑字。`GlassPopupHost` / `AppDialog` 在调用点捕获 `LocalGlassBackdrop`/`LocalWallpaperLuminance`/`LocalPairedColorSchemes` 并在弹层 content 内写回 + `ProvideGlassAdaptiveTheme`；`GlassMenuItem` 默认 `contentColor` 改为 `glassOnColors().onSurfaceContainer`。

miuix 无现成实现（全库 `isDark` 仅看 `background.luminance()`），故在 `:ui` 自建。

**Verification** — 分支 `Moes`：

| 命令 | 结果 |
|------|------|
| `.\gradlew.bat :ui:compileDebugKotlin --rerun-tasks` | **PASS** BUILD SUCCESSFUL |
| `.\gradlew.bat :app:compileDebugKotlin` | **PASS** BUILD SUCCESSFUL |

无 JVM 单测；暗壁纸+亮主题下页面与操作菜单可读性为用户目视验收项。异步 painter 兜底路径暂不写亮度（回退主题档）为已知限制。无 `PRE-EXISTING` 失败。

## [S1] Problem

配置页 `ProfileCard` 等玻璃组件的文字固定取 `MiuixTheme.colorScheme` 的 on-* 色（跟随亮/暗**主题**）。卡面是采样壁纸的真玻璃，实际渲染明暗由壁纸决定：亮主题 + 暗壁纸 → 暗字压在暗玻璃上（截图 `Screenshot_2026-12-31-11-30-04`），对比度崩溃。仅改 `ProfileCard` 后，其他页面大量 `colorScheme.on*` 调用点仍是旧状态；环境层上线后页面正常，但 **GlassPopupMenu（外部资源「操作」菜单等）** 仍为暗字——弹层组合在根 Scaffold，不在 `ProvideGlassAdaptiveTheme` 内。

miuix `0.9.5-rc08` **没有**按玻璃渲染色切换文字亮/暗的现成实现：全库 `isDark` 均为 `background.luminance() < 0.5f`（主题背景），`GlassCardDefaults.contentColor` 也是固定 `onSurfaceContainer`。需在 FlyCat `:ui` 自建。

## [S2] Design

### S2.1 亮度估算（壁纸平均亮度）

- 策略：对当前生效的壁纸位图算**全局平均相对亮度**；无壁纸（Off/动态渐变）或玻璃未启用时回退 `isDarkTheme()`。
- 时机：组合期可得的 `Float?`（`null` = 无壁纸样本）；位图就绪后 `LaunchedEffect` 写入 `AppBackgroundSpec.wallpaperLuminance`。
- 阈值：`luminance < 0.5f` → 玻璃面判暗。
- 玻璃未启用（`LocalGlassBackdrop == null`，含无 RuntimeShader、背景关闭）时**忽略**壁纸亮度，恒用 `isDarkTheme()`——此时卡面是主题实色回退，不是壁纸玻璃。
- 采样：`ImageBitmap.averageLuminance()` 网格约 64×64（`asAndroidBitmap` + `getPixel`），避免整图 `toPixelMap`。

### S2.2 整套亮/暗 on-color 翻转

- `FlyTheme` 同时生成 light/dark 两套 `colorSchemeFromSeed`，经 `LocalPairedColorSchemes` 提供。
- `glassOnColors(): Colors`：玻璃判暗 → dark 方案；判亮 → light 方案。保留 seed/动态色相，只翻转亮暗档。
- 消费路径：
  - **显式**：`ProfileCard` / `GlassMenuItem` 默认 `contentColor` 用 `glassOnColors()` 族。
  - **环境**：`ProvideGlassAdaptiveTheme` = `MiuixTheme(colors = glassOnColors())`，包住导航宿主页面/底栏。

### S2.3 提供域与接入点

- `AppBackgroundSpec` 增加 `wallpaperLuminance: State<Float?>`（样式/URI 变更时换新 state，避免残留）。
- `LocalWallpaperLuminance` 由 `AppNavContainer` 与 `ProxySheetActivity` 与 `LocalAppBackground`/`LocalGlassBackdrop` 同域提供。
- **`ProvideGlassAdaptiveTheme` 包在上述 CompositionLocalProvider 内**（`AppNavContainer` 的 Scaffold 域、`ProxySheetActivity` 弹窗域）。
- `Card` / `GlassCapsuleSurface` 在 content 外包一层 `CompositionLocalProvider(LocalContentColor provides glassOnColors().onSurface)`。

### S2.4 弹层/对话框作用域修复

- **根因**：`MainActivity` 的根 `Scaffold` 在 `AppNavContainer`（壁纸 Local + `ProvideGlassAdaptiveTheme`）**之外**；miuix `PopupLayout` 默认 `renderInRootScaffold=true`，content 在根 `PopupEntry` 组合 → 读不到壁纸亮度/成对色板，`glassSurfaceIsDark()` 退回 `isDarkTheme()`，亮主题+暗壁纸时菜单为黑字。
- **契约**：`GlassPopupHost` / `AppDialog` 在**调用点**（页面域内）读取 `LocalGlassBackdrop`、`LocalWallpaperLuminance`、`LocalPairedColorSchemes`，在存入 `PopupLayout`/`GlassDialog` 的 content 内 `CompositionLocalProvider` 写回，并再包 `ProvideGlassAdaptiveTheme`。
- `GlassMenuItem.contentColor` 默认改为 `glassOnColors().onSurfaceContainer`（不依赖宿主 `MiuixTheme` 是否已被环境层覆盖）。

### S2.5 非目标边界

- 不做按卡片位置的像素级背底采样（异步读回/抖动成本高）。
- 不普查并手改每个 feature 的 `colorScheme.on*` 调用点（由环境主题层统一覆盖）。
- 不改 miuix 上游；不把 `MainActivity` 根 Scaffold 整体上移提供域（弹层 capture-reprovide 已覆盖菜单/对话框）。

## [S3] Out of Scope

- miuix 上游改动。
- 真机目视验收自动化。
- 壁纸异步 painter 兜底路径的亮度采样（缓存未命中时回退主题档）。

## Tasks

- [x] T1: 壁纸平均亮度 + `AppBackgroundSpec.wallpaperLuminance` — acceptance: 壁纸/系统壁纸开启时 spec 带非 null 亮度，Off/渐变为 null (covers: S2.1)
- [x] T2: `LocalPairedColorSchemes` + `glassOnColors`/`glassSurfaceIsDark` — acceptance: 判暗取 dark on-*，判亮/无玻璃取对应回退 (covers: S2.2, S2.3)
- [x] T3: `Card`/`GlassCapsuleSurface` 提供 `LocalContentColor`；`ProfileCard` 改用 `glassOnColors` — acceptance: 暗壁纸+亮主题下卡片正文为亮色 on-* (covers: S2.3)
- [x] T4: 编译验证 `:ui` + `:app` — acceptance: BUILD SUCCESSFUL
- [x] T5: `ProvideGlassAdaptiveTheme` 挂到 `AppNavContainer`/`ProxySheetActivity` — acceptance: 非配置页既有 `colorScheme.on*` 无需改调用点即随玻璃翻转 (covers: S2.2, S2.3)
- [x] T6: `GlassPopupHost`/`AppDialog` 弹层写回 Local + 自适应主题；`GlassMenuItem` 用 `glassOnColors` — acceptance: 外部资源「操作」菜单在暗壁纸+亮主题下为亮色字 (covers: S2.4)

## Journey log

- 审查子代理（general-1）在读 diff 阶段挂起超时并被取消；后续完成主审 PASS（I1 异步路径无亮度、I2 主线程采样为已知限制）。
- 首轮只改 `ProfileCard` → 其他页面仍是主题固定色；第二轮导航宿主加 `ProvideGlassAdaptiveTheme`。
- 第三轮：页面已随变但 GlassPopupMenu 仍暗字——根因是根 `Scaffold` 在自适应主题之外，弹层 content 不在提供域；改为调用点 capture-reprovide（S2.4）。
