---
feature: glass-adaptive-on-colors
status: delivered
updated: 2026-12-31
source: feat/glass-adaptive-on-colors
---

# 玻璃面文字亮/暗 on-color 自适应

## Report

**What was built** — 玻璃卡面文字按壁纸平均亮度整套翻转亮/暗 on-color：`FlyTheme` 提供成对 `PairedColorSchemes`；`glassSurfaceIsDark()` 在有壁纸玻璃采样时用 `LocalWallpaperLuminance`（网格采样平均亮度，由 `AppBackgroundSpec.wallpaperLuminance` 在位图就绪后写入），否则回退 `isDarkTheme()`；`glassOnColors()` 取对侧色板。`Card`/`GlassCapsuleSurface` 向 content 提供 `LocalContentColor`；`ProfileCard` 正文/元信息/分隔线/按钮图标改用 `glassOnColors()`。miuix 无现成实现（全库 `isDark` 仅看 `background.luminance()`），故在 `:ui` 自建。

**Verification** — 主检出分支 `feat/glass-adaptive-on-colors`（base `Moes` @ `6595e7a8`）：

| 命令 | 结果 |
|------|------|
| `.\gradlew.bat :ui:compileDebugKotlin :app:compileDebugKotlin` | **PASS** BUILD SUCCESSFUL |
| `.\gradlew.bat :feature:profiles:compileDebugKotlin` | **PASS** BUILD SUCCESSFUL |
| 自审 diff（spec S2.1–S2.4 / S3 对照） | **PASS** 无 critical；审查子代理超时取消，以主会话逐文件审查代替 |

无 JVM 单测；暗壁纸+亮主题下配置卡可读性为用户目视验收项（S2.3）。异步 painter 兜底路径暂不写亮度（回退主题档）记为已知限制。无 `PRE-EXISTING` 失败。

## [S1] Problem

配置页 `ProfileCard` 等玻璃组件的文字固定取 `MiuixTheme.colorScheme` 的 on-* 色（跟随亮/暗**主题**）。卡面是采样壁纸的真玻璃，实际渲染明暗由壁纸决定：亮主题 + 暗壁纸 → 暗字压在暗玻璃上（截图 `Screenshot_2026-12-31-11-30-04`），对比度崩溃。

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
- 消费方（`ProfileCard` 等）改用 `glassOnColors().onSurface` / `.onSurfaceVariantSummary` / `.onTertiaryContainer` / `.outline` 等，不再直接绑当前 `MiuixTheme.colorScheme` 的 on-*。

### S2.3 提供域与接入点

- `AppBackgroundSpec` 增加 `wallpaperLuminance: State<Float?>`（样式/URI 变更时换新 state，避免残留）。
- `LocalWallpaperLuminance` 由 `AppNavContainer` 与 `ProxySheetActivity` 与 `LocalAppBackground`/`LocalGlassBackdrop` 同域提供。
- `Card` / `GlassCapsuleSurface` 在 content 外包一层 `CompositionLocalProvider(LocalContentColor provides glassOnColors().onSurface)`。
- `ProfileCard` 显式文字/图标色全部改为 `glassOnColors()` 族；`更新` 按钮仍用 `primary`（S2.4）。

### S2.4 非目标边界

- 不做按卡片位置的像素级背底采样（异步读回/抖动成本高）。
- 不改 `primary`/品牌色按钮底（`更新` 仍用 `primary`）。
- 不普查全部玻璃组件；机制可复用，本次接线 `ProfileCard` + 公共 `Card`/`GlassCapsuleSurface` 提供域。

## [S3] Out of Scope

- miuix 上游改动。
- 底栏/弹层/顶栏等其他玻璃 chrome 的全面换色（后续可复用本机制单独接）。
- 真机目视验收自动化。
- 壁纸异步 painter 兜底路径的亮度采样（缓存未命中时回退主题档）。

## Tasks

- [x] T1: 壁纸平均亮度 + `AppBackgroundSpec.wallpaperLuminance` — acceptance: 壁纸/系统壁纸开启时 spec 带非 null 亮度，Off/渐变为 null (covers: S2.1)
- [x] T2: `LocalPairedColorSchemes` + `glassOnColors`/`glassSurfaceIsDark` — acceptance: 判暗取 dark on-*，判亮/无玻璃取对应回退 (covers: S2.2, S2.3)
- [x] T3: `Card`/`GlassCapsuleSurface` 提供 `LocalContentColor`；`ProfileCard` 改用 `glassOnColors` — acceptance: 暗壁纸+亮主题下卡片正文为亮色 on-* (covers: S2.3)
- [x] T4: 编译验证 `:ui` + `:app` — acceptance: BUILD SUCCESSFUL

## Journey log

- 审查子代理（general-1）在读 diff 阶段挂起超时并被取消；改为对 staged diff 按 S2/S3 逐文件主审，结论无 critical。若后续需要独立二审可在分支上重跑。
