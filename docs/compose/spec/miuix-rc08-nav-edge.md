---
feature: miuix-rc08-nav-edge
status: delivered
updated: 2026-12-31
source: feat/miuix-rc08-nav-edge
---

# miuix 0.9.5-rc08 升级与底栏双层边缘修复

## Report

**What was built** — miuix 钉到 `0.9.5-rc08`；底栏 `bottomBarBottomPadPx` 从 rc06 固定 `max(24.dp, inset)` 改为与库 rc07+ 等价的圆角推导 min gap（0.38×圆角，钳制 12..28dp，未知回退 21dp）+ inset，使自绘玻璃胶囊与 `GlassNavigationBar` `glassPanel` 同高，消除双层边缘；rc08 将 `Sort1` 改名 `Sort`，同步 `MiuixSymbol.kt` 与 `ConnectionScreen.kt`。

**Verification** — 在 worktree `.worktrees/miuix-rc08-nav-edge` 根目录：

| 命令 | 结果 |
|------|------|
| `.\gradlew.bat :ui:compileDebugKotlin`（rc08 + Sort 改名后） | **PASS** BUILD SUCCESSFUL |
| `.\gradlew.bat :app:compileDebugKotlin`（含全部 feature） | **PASS** BUILD SUCCESSFUL |
| `rg -w Sort1`（worktree `*.kt`） | **PASS** 无匹配（exit 1） |
| `Select-String libs.versions.toml '^miuix = '` | **PASS** `miuix = "0.9.5-rc08"` |
| 审查子代理：公式与 `NavigationBarInsets.kt` 逐行对照 | **PASS** 无 critical |

无 JVM 单测；底栏双层边缘目视为用户验收项（S2.3）。无 `PRE-EXISTING` 失败。

## [S1] Problem

1. 需将 miuix 从 `0.9.5-rc07` 升到 `0.9.5-rc08`（Maven Central 已发布 `release=0.9.5-rc08`）。
2. 升到 rc07 后底部浮动导航栏出现**双层边缘**：自绘玻璃胶囊外缘与 `GlassNavigationBar` 的 `stroke`/阴影层未对齐，目视呈两圈描边。截图：设置页底栏（`0.6.1.moes.3ca4249f`）。

## [S2] Design

### S2.1 版本钉扎 rc08

- 仅改 `gradle/libs.versions.toml`：`miuix = "0.9.5-rc07"` → `"0.9.5-rc08"`。
- 解析：现有 `mavenCentral()`；不接入本地 miuix 检出（当前 `v0.9.5-rc08-1-gbeb68883` 仅作对照）。
- rc07→rc08 含玻璃混合/squircle/导航徽章等修复；预期源码兼容，编译验证为准。

### S2.2 底栏双层边缘根因与修复契约

**架构（BottomBar `FloatingBottomBarContent`）：**

1. 底层：自绘 `Modifier.glass(...)` 胶囊（`themeGlassStyle` 折射+边缘光），高度 = `capsuleHeightPx`。
2. 上层：`GlassNavigationBar(..., shape = barShape, stroke = themeEdgeStroke(dark))`，其 `glassPanel` 含库底 padding，高度含 inset。

`capsuleHeightPx = barHeight - bottomBarBottomPadPx`。若 `bottomBarBottomPadPx` ≠ 库实际底 padding，则玻璃比库面板矮一圈 → 库 `stroke`/阴影在玻璃外漏出独立圆环 = **双层边缘**。

**根因（已证实）：**

| | 底 padding 公式 |
|--|--|
| miuix rc06 | `max(24.dp, inset)`（`NavigationBarMinimumBottomPadding`） |
| miuix rc07+ | `max(floatingNavigationBarMinimumBottomPadding(getRoundedCorner()), inset)`，其中 min gap = 圆角×`0.38` 钳制 `[12.dp, 28.dp]`，圆角未知回退 `21.dp`（见 `NavigationBarInsets.kt`） |
| FlyCat `BottomBar.kt:211` | 仍为 `max(24.dp, inset)` — **未随 rc07 更新** |

**修复：**

- 在 `BottomBar.kt` 将 `bottomBarBottomPadPx` 改为与库 rc07+ 等价：
  - `minGap = if (getRoundedCorner() <= 0.dp) 21.dp else (getRoundedCorner() * 0.38f).coerceIn(12.dp, 28.dp)`
  - `bottomBarBottomPadPx = max(minGap.roundToPx(), navBars∪cutout∪captionBar bottom)`
- 常数与公式与 `top.yukonga.miuix.kmp.internal.NavigationBarInsets.kt` 对齐；库侧函数为 `internal`，FlyCat 复刻并注释出处。
- 导入公开 API `top.yukonga.miuix.kmp.utils.getRoundedCorner`。
- **不**改 `stroke = themeEdgeStroke`、玻璃样式或 `GlassNavigationBar` 调用参数（设计意图是库只留描边/阴影/指示器，玻璃高度对齐后应为单圈）。

### S2.3 验证边界

- `.\gradlew.bat :ui:compileDebugKotlin`（+ 若需要 `:app:compileDebugKotlin`）。
- 无 JVM 单测；目视双层边缘需模拟器/真机——**本任务以编译 + 公式对齐代码审阅为门槛**，目视记为用户验收项。
- rc08 玻璃内部 diff 大，若编译破坏再最小修复。

## [S3] Out of Scope

- 不把本地 miuix HEAD 接入构建。
- 不改 `themeGlassStyle` edge/reflect、不改 `stroke` 策略（除非对齐后仍双层——那是后续目视迭代）。
- 不开 PR / 不 merge（Finish 另行确认）。

## Tasks

- [x] T1: 钉扎 miuix 0.9.5-rc08 — acceptance: `libs.versions.toml` 为 `0.9.5-rc08`，`:ui:compileDebugKotlin` PASS（covers: S2.1）；附带 `Sort1`→`Sort` 图标改名适配（rc08 Normalize MiuixIcons.Symbol names）
- [x] T2: 对齐底栏 bottom padding 公式 — acceptance: `BottomBar.kt` 使用圆角推导 min gap（0.38/12/28/21）+ inset，与 `NavigationBarInsets.kt` 一致；编译 PASS（covers: S2.2）
- [x] T3: 回归编译 — acceptance: `:ui` 与 `:app:compileDebugKotlin` PASS（depends: T1, T2）（covers: S2.3）；目视双层边缘为用户验收项

## Journey log

- 双层边缘不是 stroke 双画，而是 **高度错位**：库 rc07 改底 padding 后，FlyCat 剥 inset 的公式仍按 rc06 的 24.dp，玻璃胶囊比库 `glassPanel` 矮，描边/阴影在玻璃外独立成环。
- rc08 将 `MiuixIcons.Symbol.Sort1` 改名为 `Sort`（commit 45e8c6bc Normalize names）；`MiuixSymbol.kt` 与 `ConnectionScreen.kt` 两处引用需同步。
