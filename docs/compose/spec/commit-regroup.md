---
feature: commit-regroup
status: delivered
updated: 2027-01-02
source: Moes
---

# Commit 历史重组：1aede852..c6749c4f（18 → 20）

## Report

**What was built** — 多轮历史整理与文档校正，最终交付为 `Moes`（本地/远端 = `00b44737`）：

- 第一轮（S2.1–S2.7，已推送 `origin/Moes` 并作为本轮输入）：`1aede852..c6749c4f` 的 18 个已推送 commit 重组为 20 个（4 处大混题各拆 2、2 处后续修复并入、12 源保留），全中文 message、GPG 签名、author date 与 Signed-off-by 按源继承；TIP `86b3f1f0` 树与 `c6749c4f` 逐字节一致，spec docs commit `b4f116ff`。
- 第二轮（S2.8，本轮）：第一轮的 21 个 commit 进一步压成 **6 个大主题**——A 构建依赖与 CI `f9f9349d` → B UI 迁移与交互 `2c330593` → C 访问控制 `c178de88` → D 视觉体系 `04c76d3a` → E native 内核 `98656427` → F spec `53e1378d`（另有 S2.8 定稿 docs commit `7c1441ab`）。F 的树与 `b4f116ff` 逐字节一致；A/B 带 Signed-off-by、C–F 不带（按首源继承）；author date 取各组首源；6 个 commit 全部 GPG 签名（`%G?`=G）。
- 第二轮落地后，用户将 F 与 S2.8 定稿 docs commit rebase 合并为单个 `00b44737`（树不变，message 取 F subject），`regroup/6-theme` 分支删除，`Moes`（本地/远端）= `00b44737`。
- 第三轮（S2.9）：按 A–E 实际 diff 校正清洗 11 篇 feature spec 与本文件记账。

**Verification** — 第二轮：`git diff b4f116ff 53e1378d` 为空；`1aede852..53e1378d` 恰 6 条且与 S2.8 表逐行一致；`%G?` 全 G；date/SOB/中文 subject 矩阵全过。独立 review 首轮发现 1 个 CRITICAL（E message 声称组终态不存在的 recentlyClosedIds LRU——组内 G12 引入、G18 移除净零），重写该 bullet 并重放 E/F 后复审 PASS（0 critical）。不逐 commit 编译（同 S2.7 理由）。

**Verification（第三轮 S2.9）** — 10 个文件改动全部限于 `docs/compose/spec/*.md`（+60/−34）；4 个并行审计代理逐篇对照所属 A–E commit 实际 diff，修正 12 处与 diff 不符的事实（ControllerReadiness 8s→30s、ci-concord 预镜像命令 `--go --rust` 等 5 处、config-override-tab padding 引用 2 处、unified 幻影符号 ClashEngines/bundledKernelKind 3 处、yumebox `static_runtime.rs`→`runtime.rs`）；清洗 5 个失效 SHA 的 6 处裸引用（`7d0e99c4`/`a8446a90`/`b7ca976`/`59d8b14e`×2/`3ca4249f`，改为日期+subject 或去 SHA 表述），保留 `cec157f9`（已标注悬空 tag）与外部/CI run 标识；frontmatter 6 处修正（5×`source`→`Moes`、yumebox `status`→`delivered`）；复扫失效 SHA 残留 = 0、frontmatter 12/12 有效。独立 review A1–A6 全 PASS、0 critical。

## [S1] Problem

`Moes` 上 `1b4768e1..c6749c4f` 共 18 个已推送 commit 存在三类问题：

1. **3 条英文 message**（`44fac743`、`434bd8b5`、`c6749c4f`），与仓库其余中文 conventional commit 惯例不一致；`44fac743` 还漏写 miuix rc07 升级与 PreferenceValueItem 移除等实际变更。
2. **混题提交**：依赖升级、bug 修复、CI、功能、文档捆在同一批次（`f340f667` 含版本升级 + Kotlin 2.5 迁移 + Sora R8 修复 + zstd 修复 + CI + 网站依赖；`7ca15101` 含图标 + 代理顶栏 + 姿态 + 日志；`2bbc48ad`、`3d2b424f` 同样混装）。
3. **后续修复独立成提交**：`434bd8b5` 是 `e79cd051` 的直接修复，`c6749c4f` 是 `46593f04` 所增补丁的修正，割裂了特性提交的完整性。

目标：按主题重新划分变更归属（用户裁决：**只拆 4 处大混题，不做过细拆分**，目标 20 个 commit），并为重组后的每个 commit 重写与实际 diff 相符的中文 message。

## [S2] Design

### S2.1 目标与验收

- **硬约束（验收核心）**：重组后第 20 个（最后一个）新 commit 的**树与 `c6749c4f` 逐字节一致**（`git diff c6749c4f <TIP>` 为空）。除重排 `c6749c4f` 归位外，不改变任何源 commit 的相对顺序。
- 全部 20 条 message 为中文（type/scope 前缀保留仓库惯例的英文关键词），与该 commit 实际 diff 相符。
- 新 commit 保留源 commit 的 **author 姓名/邮箱与 author date**；源 message 带 `Signed-off-by` 的，衍生 commit 继承该 trailer；源不带的不添加。
- **GPG 签名保持开启**（`commit.gpgsign=true`）：用户已明确授权在重写过程中由 pinentry 弹窗、本人手动输入 PIN（AGENTS.md GPG 挂死 gotcha 的用户裁决：不使用 `--no-gpg-sign`）。实现开始前先做签名冒烟测试。
- 工作区：linked worktree `.worktrees/commit-regroup`，分支 `regroup/1b4768e1-c6749c4f`（基点 `c6749c4f`，实施时回退到 `1aede852` 重建）。主检出保持 `Moes` 不动。

### S2.2 分组总表（18 → 20）

动作标记：**保留** = cherry-pick 原样（仅校对 message；英文者重写）；**拆 2** = 该源拆为 2 个新 commit；**并入** = 并入指定组。

| # | 源 commit | 动作 | 新 subject |
|---|-----------|------|-----------|
| G1 | `1b4768e1` | 保留（校对） | `refactor(ui): GlassTextField 迁移 miuix TextFieldState API 并全量改造调用点` |
| G2 | `9bc8c968` | 保留（校对） | `refactor(ui): 迁移 miuix 0.9.5-rc01 并收敛顶栏渐进模糊、玻璃圆钮与弹层标题实现` |
| G3 | `e77e5b34` | 保留（校对） | `chore(deps): 升级 Go/Rust 依赖并加固内核目录创建校验` |
| G4 | `2bbc48ad` | 拆 2/前半 | `refactor(ui): 升级 miuix 0.9.5-rc02 并拆分 SegmentedTabRow、顶栏色带与渐进模糊` |
| G5 | `2bbc48ad` | 拆 2/后半 | `feat(dashboard): 连接页新增上行/下行速度排序与排序方向切换，链路显示策略组图标` |
| G6 | `7ca15101` | 拆 2/前半 | `feat(ui): 统一 FlyCat 图标画布为 24dp/26×26 并新增 EyeOff` |
| G7 | `7ca15101` | 拆 2/后半 | `feat(ui): 重构代理页顶栏与节点详情交互，共享设备姿态并稳定日志 key` |
| G8 | `f340f667` | 拆 2/前半 | `chore(deps): 升级 Kotlin/AGP/Gradle 等依赖并完成 Kotlin 2.5 适配与构建清理` |
| G9 | `f340f667` | 拆 2/后半 | `fix: 修复 Sora R8 类合并崩溃与 zstd 双块帧解码 panic` |
| G10 | `7b4a57bd` | 保留（校对） | `refactor(ui): 升级 miuix 0.9.5-rc04 迁移 symbol 图标与 entries 菜单` |
| G11 | `250f16e5` | 保留（校对） | `feat(ui): 分段标签页支持左右滑动切换并跟手指示，升级 miuix rc05，修复代理折叠面包屑` |
| G12 | `79f5710f` | 保留（校对） | `perf(native): join/close 连接事件对称合批推送` |
| G13 | `8b1cf778` | 保留（校对） | `feat(settings): 访问控制支持多用户与双开应用` |
| G14 | `2f4d22f3` | 保留（校对） | `feat(proxy): 弹层标签栏与链路条置标题带前景层，升级 miuix rc06` |
| G15 | `3d2b424f` | 拆 2/前半 | `feat(ui): 应用背景新增系统壁纸档` |
| G16 | `3d2b424f` | 拆 2/后半 | `feat(ui): 卡面与导航栏玻璃升级 IOR 折射并接入纹理组调色` |
| G17 | `44fac743` | 保留（**英文重写中文**） | `chore(deps): 升级 CI actions、Gradle 工具链与 miuix 0.9.5-rc07` |
| G18 | `46593f04` + `c6749c4f` | **并入**（`c6749c4f` 前移归位） | `feat(native): Shell ABI v3 统一产物 libmihomocore.so，四运行时同形构建`（原文 + 补充 bullet） |
| G19 | `54067a8c` | 保留（校对） | `fix(ui): 升级 miuix 0.9.5-rc08 并对齐底栏 padding 消除双层边缘` |
| G20 | `e79cd051` + `434bd8b5` | **并入**（相邻 squash） | `feat(ui): 玻璃面文字按壁纸亮度整套翻转亮/暗 on-color`（原文 + 修复 bullet） |

依赖配对原则（保证中间态可编译）：**miuix/工具链版本升级与其强制适配代码必须同 commit**（拆分只发生在功能与适配可分离时，后组依赖前组、顺序不变；保留组天然整体成对）。

### S2.3 各组文件划分（拆分组明细）

仅列 4 个拆分源；「整文件」= 该文件全部变更归该组。

**`2bbc48ad` → G4 + G5**（共享文件：`ConnectionScreen.kt`，hunk 拆）

- G4：`gradle/libs.versions.toml`（rc02 行）、`ui/.../SegmentedTabs.kt`、`ui/.../GlassTopActions.kt`（fallbackFill）、`ui/.../navigation/TopAppBar.kt`、`feature/override/.../ListScreen.kt`、`feature/proxy/.../node/NodeContent.kt`、`feature/settings/.../PrivilegedServiceScreen.kt`、`feature/dashboard/.../TrafficStatisticsContent.kt`（整文件）；`ConnectionScreen.kt` 的 TabRow 迁移相关 hunk。
- G5：`feature/dashboard/` 下 `ConnectionPollingUseCase.kt`、`ConnectionCard.kt`、`ConnectionDetailSheet.kt`、`ConnectionViewModel.kt`（整文件）；`locale/src/Connection.kt`、`FlyStrings.kt`、`FlyTxt.kt`；`ConnectionScreen.kt` 的排序与 groupIcons 相关 hunk（含 `ProxyGroupRepository` 注入）。

**`7ca15101` → G6 + G7**（零 hunk 拆，全部整文件）

- G6：`ui/src/presentation/icon/flycat/**`（含新增 `EyeOff.kt`）。
- G7：`feature/proxy/` 下 `Proxy.kt`、`ProxyGroupTabs.kt`、`ProxyShellNodeDetail.kt`；`ui/.../GlassTopActions.kt`（PillIconGap 14→4）；`ui/.../theme/Theme.kt`（rememberDeviceTilt/LocalDeviceTilt）、`ui/.../theme/BlurTheme.kt`（themeEdgeStroke 灵敏度）；`feature/log/.../LogScreen.kt`（stableLogEntryKeys）；`feature/about/.../AboutScreen.kt`；`feature/profiles/` 下 `ProfileAddSheetContent.kt`（Age Eye/EyeOff）、`ProfileLinkSettingsContent.kt`；`ui/.../KeyValueEditorScreen.kt`、`ui/.../misc/PreferenceItems.kt`；`lib/native/rust/Cargo.lock`（allocator-api2 浮动，随组说明）。

**`f340f667` → G8 + G9**（共享文件：`qodana_code_quality.yml`，按内容构造）

- G8（依赖 + 适配 + 清理）：`gradle/libs.versions.toml`、`gradle/wrapper/gradle-wrapper.properties`、`lib/native/rust/Cargo.lock`、`app/AndroidManifest.xml`、`app/build.gradle.kts`、`locale/build.gradle.kts`、`feature/substore/build.gradle.kts`、`extension/build.gradle.kts`、`website/package-lock.json`、**全部 `.kt` 文件**（numstat 核验：所有 .kt 增删对称，抽查确认为纯 `val _ =` 改写；异常者实现时单独归属）、`qodana_code_quality.yml` 的 KSP 步骤删除部分（两处 SHA 行回退为旧值）。
- G9（修复 + CI）：`app/proguard/proguard-rules.keep`（Sora event 包 -keep）、`lib/mihomo/go.mod`、`lib/mihomo/go.sum`、`lib/native/go/go.mod`、`lib/native/go/go.sum`、`.github/workflows/` 下 `ci-channel`、`codacy`、`qodana_code_quality`（取源全量 = KSP 删除 + 两处 SHA 更新的最终态）、`release`、`reusable-build-apk-only`（含 R8 mapping 暂存上传 12/1）、`reusable-build-geo`、`reusable-build-libjavet`、`reusable-build-native-abi`、`reusable-publish-release`（源实际触及 9 个 workflow；`delete.yml` 属 `44fac743`/G17，初稿误列、定稿更正——实现按源实际文件集执行，review 并集校验通过）。

**`3d2b424f` → G15 + G16**（零 hunk 拆）

- G15（系统壁纸档）：`app/AndroidManifest.xml`、`app/.../background/AppBackgroundProvider.kt`、`core/.../AppBackgroundStyle.kt`、`feature/settings/.../WallpaperBlurSheet.kt`、`locale/src/AppSettings.kt`、`FlyStrings.kt`、`FlyTxt.kt`。
- G16（玻璃折射 + 配套修复）：`ui/.../card/Card.kt`、`ui/.../GlassCapsuleSurface.kt`、`ui/.../navigation/BottomBar.kt`、`ui/.../SegmentedTabs.kt`、`ui/.../theme/BlurTheme.kt`、`ui/.../GlassPopupHost.kt`（材质通道 + 收起修复）、`feature/dashboard/.../ConnectionScreen.kt`（搜索框分层）、`feature/proxy/.../ProxySheetContent.kt`（材质注释）、`AGENTS.md`。

**并入组**

- G18 = `46593f04` 全量 + `c6749c4f` 全量（仅 `.github/patches/mihomo/smart/0002-statistic-manager-callbacks.patch`，与 G17/G19/G20 各组文件零重叠，前移无冲突）。
- G20 = `e79cd051` 全量 + `434bd8b5` 全量（`GlassPopupHost.kt`、`dialog/AppDialog.kt`、`glass-adaptive-on-colors.md`，相邻顺序应用无冲突）。

### S2.4 交叉文件与 hunk 规则

全范围仅 2 个文件需要按变更块拆分：

| 文件 | 所属组 | 拆法 |
|------|--------|------|
| `feature/dashboard/.../ConnectionScreen.kt`（`2bbc48ad`） | G4 hunk / G5 hunk | 从 `git diff 2bbc48ad^ 2bbc48ad -- <file>` 按主题挑 hunk：TabRow 迁移 → G4；排序 + groupIcons → G5。实现时逐 hunk 归属，宁可多读原文 |
| `.github/workflows/qodana_code_quality.yml`（`f340f667`） | G8 部分 / G9 全量 | 单 hunk 内混合：G8 直接构造内容 = 源态删除 KSP 步骤、两处 SHA 回退为父值；G9 直接 `git add` 工作区源态 |

规则：

- 拆分组内**非共享文件一律整文件归属**，禁止对非共享文件做 hunk 操作。
- 分组内出现计划外的共享文件时：优先调整整文件归属保持单主题；确需 hunk 拆分的，先在 Journey log 记录再执行。
- 分组顺序即提交顺序；除 `c6749c4f` 前移并入 G18 外不重排。

### S2.5 新/改 message 全文

格式约定：首行 `type(scope): 中文描述`；正文无空行直接跟 bullet（与源 message 风格一致）；`Signed-off-by` 仅在源带时保留。

**保留组**：G1、G2、G3、G10、G11、G12、G13、G14、G19 沿用原文（已为中文且与 diff 相符，实现时逐条校对，不符处在定稿前修正）。**G17 为英文重写**；G18、G20 为原文追加 bullet；G4–G9、G15、G16 为新稿。

**G4**（源 `2bbc48ad`，带 Signed-off-by）
```
refactor(ui): 升级 miuix 0.9.5-rc02 并拆分 SegmentedTabRow、顶栏色带与渐进模糊

- miuix 0.9.5-rc01 → rc02；SegmentedTabRow 拆分为 AppSegmentedTabRow（官方 GlassSegmentedTabRow）与 ScrollableSegmentedTabRow（保留图标插槽），各调用点迁移
- GlassTopAction 新增 fallbackFill，PrivilegedService 圆钮接 backdrop
- TopAppBar 色带 overhang 改 32dp 定值，渐进模糊起始 fraction 由正文高度动态计算

Signed-off-by: LM-Firefly <firefly.lzh@gmail.com>
```

**G5**（源 `2bbc48ad`，带 Signed-off-by）
```
feat(dashboard): 连接页新增上行/下行速度排序与排序方向切换，链路显示策略组图标

- 排序：ConnectionSortMode 增加 UploadSpeed/DownloadSpeed 及 defaultAscending，支持升/降序切换（再次点击同项翻转方向），sort 菜单显示 ↑/↓ 指示
- 图标：连接卡与详情弹层的规则链节点渲染策略组图标（ConnectionScreen 注入 ProxyGroupRepository 取 groupIcons），链路改玻璃材质 + themeEdgeStroke
- locale 补 UploadSpeed/DownloadSpeed 五语言文案

Signed-off-by: LM-Firefly <firefly.lzh@gmail.com>
```

**G6**（源 `7ca15101`，带 Signed-off-by）
```
feat(ui): 统一 FlyCat 图标画布为 24dp/26×26 并新增 EyeOff

- 69 个 FlyCat 图标统一 24dp 默认尺寸、26×26 viewport；常规描边图标 2.5 stroke、圆角端点及 (1,1) 平移；Substore 保留 108 坐标系按 26/108 缩放（源坐标描边 2.0），Meta 保持纯填充，Zashboard 保留 0.5833333 比例描边
- 新增 EyeOff 图标（Age 输入的显示/隐藏切换在后续提交接入）

Signed-off-by: LM-Firefly <firefly.lzh@gmail.com>
```

**G7**（源 `7ca15101`，带 Signed-off-by）
```
feat(ui): 重构代理页顶栏与节点详情交互，共享设备姿态并稳定日志 key

- 代理页：组 PagerState 上提，NodeTabs 从 pager 内容层移到 ProxyTopBar.tabContent；ProxyTabsPageActions 统一维护当前页组名、LazyListState、回顶/定位动作与标题折叠状态
- 顶栏：按当前可见列表驱动标题折叠与渐进模糊；标签、链路路径、链路组图标与搜索置于 bottomContent 前景层；折叠面包屑与导航按钮同行，并显式预留右侧胶囊宽度
- 节点详情与交互：双栏右栏接入链路图标、标题折叠和受控搜索；标签页按需组合组页并保留各组滚动位置，只有子 pager 到达横滑边界才交还主 pager；返回键优先关闭搜索，标签页与钻取模式互斥
- GlassTopActionDefaults.PillIconGap 由 14dp 调整为 4dp
- 设备姿态：FlyTheme 每个子树通过 rememberDeviceTilt 创建共享 State，经 LocalDeviceTilt 下发；themeEdgeStroke 复用该状态并按主/次光源 0.15/0.12 灵敏度更新，避免列表项重复注册传感器
- 日志：stableLogEntryKeys 以时间、级别、消息和从旧到新的重复序号生成稳定唯一 key；长度前缀消除字段分隔歧义，新增日志不会改变已有条目 key
- 弹层与对话框选项行（AboutScreen 更新包选项、ProfileLinkSettings 行、RuleEditorDialog 下拉与值项行）统一按主题卡片圆角裁剪；PreferenceValueItem 增加 modifier 参数透传给 BasicComponent
- Age 私钥输入在 Eye/EyeOff 显示隐藏间切换并同步无障碍描述；AboutScreen 注释译为中文，并校正标签页按需组合、前台强刷冷却/超时、姿态灵敏度、数值向零截断及双栏边界行为等过时注释
- Cargo.lock 浮动更新（allocator-api2 0.2.21 → 0.2.22）

Signed-off-by: LM-Firefly <firefly.lzh@gmail.com>
```

**G8**（源 `f340f667`，带 Signed-off-by）
```
chore(deps): 升级 Kotlin/AGP/Gradle 等依赖并完成 Kotlin 2.5 适配与构建清理

- 版本目录升级 kotlin 2.4.21 → 2.5.0、AGP 9.6.0-alpha04 → 9.6.0-alpha09、JetBrains Compose 1.13.0、Compose BOM 2026.09.00 → 2026.12.00、decompose 3.7.0、ksp 2.3.15、ktor 3.6.2、lifecycle 2.11.1、privKit 0.25.1、biometric 1.4.0、camera 1.7.0、javetNodeAndroid 6.0.4、spotless 8.12.0；Gradle wrapper 9.9.1 → 9.9.3；lib/native/rust 依赖锁同步升级
- Kotlin 2.5 默认启用未使用返回值检查，107 处 runCatching/invoke 调用改写为 `val _ = ...`；AndroidManifest 移除无匹配目标的 READ_PHONE_STATE `tools:node="remove"` 声明
- locale 移除 KSP 插件与 lyricist.processor 依赖（Qodana workflow 同步删除 KSP 生成步骤），app 移除已无使用方的 ksp 插件声明，feature:substore 补充 kotlinx-serialization-json 显式依赖以消除 K2 classpath 告警；extension 构建脚本 mmkv64Abis 强转改安全转换并补空值报错
- 网站 mermaid 传递依赖 dompurify 3.4.17 → 3.5.1，消除 GHSA-hrxw-jjj6-2g2j（高）与 GHSA-qm7q-q8h9-jg8q（中）

Signed-off-by: LM-Firefly <firefly.lzh@gmail.com>
```

**G9**（源 `f340f667`，带 Signed-off-by）
```
fix: 修复 Sora R8 类合并崩溃与 zstd 双块帧解码 panic

- Sora Editor 事件类兼作 EventManager receivers 表的 Class 键（dispatchEvent 按 getClass() 查表），R8 9.6 类合并把 LayoutStateChangeEvent 与 DragSelectStopEvent 别名为同一 $r8$classId，CodeEditor 构造期抛出无消息 ClassCastException；对 io.github.rosemoe.sora.event.** 整包 -keep,allowobfuscation 钉住事件类
- klauspost/compress 1.19.2 → 1.20.2 修复 zstd 双块帧解码 panic，mihomo 内核与 native 的 go.mod/go.sum 同步升级
- CI 更新 action SHA（action-gh-release v3.0.5、qodana-action v2026.3.2、setup-kotlin、setup-gradle v6.5.0、upload-sarif 等），并按 MMKV 产物线暂存上传各自 R8 mapping.txt 供崩溃栈去混淆（资产名避开 native-/apk-raw- 前缀以免清理删除，不随 release 发布）

Signed-off-by: LM-Firefly <firefly.lzh@gmail.com>
```

**G15**（源 `3d2b424f` 无 Signed-off-by，不添加——初稿误带，T4 校验捕获后已修正）
```
feat(ui): 应用背景新增系统壁纸档

- 系统壁纸档：wallpaperId 进程级缓存＋回前台比对重读，长边封顶 2560（同 coverFitSize），非位图 rasterize 兜底，读取失败回退 OS3 动态渐变
- 权限门槛「所有文件访问」或旧式外部存储＋图片读取（API 37 实测），首次选择跳系统授权页、拒绝则提示；manifest 补 READ_EXTERNAL_STORAGE/READ_MEDIA_IMAGES，文案五语种
- 自定义壁纸 URI 失效/不可读时与首页一致回退内置壁纸（resolveWallpaperModel IO 解析、首帧按原值兜底）；「壁纸图片」更名「自定义图片」
```

**G16**（源 `3d2b424f` 无 Signed-off-by，不添加）
```
feat(ui): 卡面与导航栏玻璃升级 IOR 折射并接入纹理组调色

- 卡面玻璃由 glassPanel 叠色改为 glass 折射渲染（IOR 弯折＋内缘 rim 光）；新增 themeGlassStyle 把纹理组饱和度/亮度/对比度接入折射调色（对比度映射亮度曲线），固色罩 tintStrength 归零、colorMix 留 0.06 微量混色透出壁纸；分段页/玻璃圆钮同启 shading＋themeGlassStyle
- 边缘折射/反光加硬（折射带 60/位移 96/IOR 3.5、反光 1.2/1.0）；themeGlassMaterial 暗色档令牌按 DARK_GLASS_TOKEN_SCALE(0.28) 衰减 alpha，避免 PlusDarker 大强度层压死折射面
- 导航栏自绘折射胶囊：库 GlassNavigationBar 内 shading 写死 false、折射调色不可达，改为同配方 glass 垫底＋库胶囊 surfaceContainer 透明化（保留指示器/图标/描边/阴影），显隐镜像 GlassMotion 过渡；模糊钉死 16dp 不随「卡片效果」联动（压滚动文字保可读），玻璃高度按胶囊实测对齐、修描边/阴影漏边
- 弹层收起卸载对齐动画落定：镜像 transformBounds/transformCenter 收起弹簧替代 1200ms 固定延时，修掉收起动画结束后 PopupLayout 触控屏障仍吞点击的空窗
- 连接页搜索框与 TabRow 同层入顶栏 bottomContent（渐进模糊上层、折叠不缩），列表不再滑进两者之间；折叠下限补 bottomContent 实测高，列表顶不钻玻璃带
- 弹层材质通道保留 glassCardMaterial（混色令牌＋采样半径）；AGENTS.md 补 miuix 本地检出
```

**G17**（源 `44fac743` 为英文，整体重写；源无 Signed-off-by，不添加）
```
chore(deps): 升级 CI actions、Gradle 工具链与 miuix 0.9.5-rc07

- 钉定 GitHub Actions 新版 SHA：setup-gradle v6.5.0、action-gh-release、codeql upload-sarif、delete-workflow-runs 等
- AGP 9.6.0-alpha09 → 9.6.0-rc01、Gradle wrapper 9.9.4、javetNodeAndroid 6.0.5、xz 1.13
- miuix 0.9.5-rc06 → rc07；删除 PreferenceValueItem 包装组件，调用点改用官方 BasicComponent（AppSettingsScreen、KeyValueEditorScreen）；AppActionBottomSheet 的 rc06 header 槽特化写法保留并更新注释
- 交付 miuix-rc07-audit 审计 spec
```

**G18**（= `46593f04` 原文全文 + 新增末条 bullet；源无 Signed-off-by，不添加）
```
feat(native): Shell ABI v3 统一产物 libmihomocore.so，四运行时同形构建
（保留原文全部六条 bullet：外置内核 Shell ABI v3、四运行时同形、配置/覆写移植、运行时配套、构建与 CI、文档）
- smart 变体 0002-statistic-manager-callbacks 补丁在上游/Alpha 合并采纳 atomic.Uint64 内存字段后重新生成：剔除上游已自带的 memory atomic 与 BuildWebsocketHandshakeState 相关 hunk，index 头改短 SHA
```
（实现时以 `git log -1 --format=%B 46593f04` 为基底追加末条，保持原文逐字不动。）

**G20**（= `e79cd051` 原文全文 + 新增末条 bullet；源无 Signed-off-by，不添加）
```
feat(ui): 玻璃面文字按壁纸亮度整套翻转亮/暗 on-color
（保留原文全部 bullet：FlyTheme PairedColorSchemes、wallpaperLuminance 写入与 LocalWallpaperLuminance、glassSurfaceIsDark/glassOnColors 取对侧、Card/GlassCapsuleSurface 提供 LocalContentColor 与 ProfileCard 改造）
- 弹层与对话框内容内重新提供玻璃自适应主题：GlassPopupHost/AppDialog 经 ProvideGlassAdaptiveTheme 重新提供 LocalWallpaperLuminance、LocalPairedColorSchemes、LocalGlassBackdrop 与 glassOnColors，修复 popup/dialog 组合上下文丢失自适应 on-color 的问题（原独立修复提交并入）
```
（实现时以 `git log -1 --format=%B e79cd051` 为基底追加末条。）

### S2.6 实施机制

1. **冒烟**（T1）：在分支尖端 `git commit --allow-empty`，确认 pinentry 弹出、用户输 PIN、`%G?` 为 `G`/`B`；随后 `git reset --hard` 回 `c6749c4f` 再到基点 `1aede852`。冒烟同时 cherry-pick 一个保留组验证 cherry-pick 也触发签名。
2. **重建**：从 `1aede852` 起按 G1..G20 顺序，用 `git cherry-pick` 驱动：
   - 保留组：`git cherry-pick <src>`（已带原 message，校对无改动则不再 amend；G17 与校对有改动者 `--amend -F`）。
   - 拆分组：`git cherry-pick -n <src>` 一次铺开 → 按 S2.3 归属暂存前组（共享文件按 S2.4 构造中间内容）→ `git commit --date=<src author date> -F msg` → 后组用整文件 `git add` 收尾（工作区已是源态）再 commit。
   - 并入组：`git cherry-pick -n <src1> <src2>` 后单次 commit（G18 的 `c6749c4f` 与 G20 的 `434bd8b5` 已核验可干净叠加）。
3. **GPG**：不使用 `--no-gpg-sign`；`commit.gpgsign=true` 全程生效。每个新 commit 都可能触发 pinentry（agent 缓存期内通常只弹一次）；实施命令使用长超时，PIN 由用户手动输入。
4. **message 文件与驱动产物**放在主仓 `.git/regroup/`（永不被跟踪）；**禁止 `git add -A`**（工作区存在 spec 文件等未跟踪内容），一律显式路径 `git add` / `git checkout <src> -- <paths>` / `git restore --staged`。
5. **author date**：`git commit --date="$(git log -1 --format=%aI <src>)"`；author 身份沿用配置的 `LM-Firefly <firefly.lzh@gmail.com>`（与源一致）。
6. 分阶段执行（按 G 组分 2~3 批 bash 调用），每批结束核对 `git log` 与工作区状态，避免单次超时中断长链。

### S2.7 验证

设 `TIP` = 第 20 个新 commit（spec 定稿提交之前的分支尖端）：

1. `git diff c6749c4f <TIP>` → 输出为空（**树逐字节一致，硬验收**）。
2. `git log --oneline 1aede852..<TIP>` → 恰 20 行，顺序与 S2.2 一致。
3. `git log --format='%G? %h %an %ad %s' --date=short 1aede852..<TIP>` → `%G?` 全为 `G`/`B`（签名有效）；author 与日期可与源逐组对照。
4. message 抽查：20 条全中文、type/scope 惯例、`Signed-off-by` 继承规则正确；正文与 diff 不符处为 critical。
5. 独立 review 子代理按 S2.2/S2.3/S2.5 全量核对分组归属、message 与 diff、树一致性证据（不重复已过的重命令）。

不做的验证及理由：不逐个编译中间 commit——worktree 无原生产物（jniLibs 由打包管线注入），且最终树与已知可构建的 `c6749c4f` 逐字节一致已等价于最终态可构建；中间态可编译性由 S2.2 依赖配对原则保证。

## [S3] Out of Scope

- 不改动任何受版本控制的文件内容（树一致性硬约束）；不新增、删除、移动源 commit 之外的变更。
- 除 `c6749c4f` 前移并入 G18 外，不做任何跨位重排、不做跨组内容 transplant；不做过细拆分（用户裁决：目标 20 个，只拆 4 处大混题）。
- 不执行 force-push、不合并、不开 PR——均留到 Finish 阶段经用户确认（该范围已推送 `origin/Moes`，任何落地都涉及改写已发布历史）。
- 不使用 `--no-gpg-sign`（用户已裁决走 pinentry 手动输 PIN）。
- 不逐 commit 编译/跑测试（理由见 S2.7）。
- 不重写源 message 中已被核对为准确的保留组正文（仅校对修正）。

### S2.8 二次合并：21 → 6 个大主题（amendment，2027-01-02）

用户裁决：将第一轮交付的 `b1d35d9a..b4f116ff`（20 重组 + 1 spec = 21 个 commit，当时已在 `origin/Moes`，后被第二轮替换）进一步**压成 4~6 个大主题**。树硬约束不变：第 6 个（F 组）commit 的树与 `b4f116ff` 逐字节一致；spec 修订本身作为第 7 个 docs commit 落在 F 之上（与第一轮相同的 docs-on-top 模式，不计入 6 个主题）。

**分组与顺序**（源 = 第一轮 20 个 commit 的短 SHA；组内按源顺序 cherry-pick，无任何源被拆分）：

| # | 主题 | 成员（源顺序） | 首源 date | SOB | 新 subject |
|---|------|----------------|-----------|-----|-----------|
| A | 构建依赖与 CI | G3 `1cc6869b`、G8 `87c7ec67`、G9 `1711d5bf` | 2026-11-26 | 有 | `chore(deps): 升级 Kotlin/AGP/Go/Rust 依赖，完成 Kotlin 2.5 适配并修复 Sora R8 与 zstd panic` |
| B | UI 迁移与交互 | G1 `b1d35d9a`、G2 `503d8d0a`、G4 `65b8b546`、G5 `43199e97`、G6 `8328771c`、G7 `7c76ed7e`、G10 `1821beaf`、G11 `fcec98fe`、G14 `b106fb10`、G17 `ea0de710`、G19 `ffe20afa` | 2026-11-25 | 有 | `feat(ui): 迁移 miuix beta04→rc08 全链，统一图标画布并重构代理顶栏与连接页交互` |
| C | 访问控制 | G13 `1b7c7803` | 2026-12-11 | 无 | = G13 原文 verbatim（`feat(settings): 访问控制支持多用户与双开应用`） |
| D | 视觉体系 | G15 `ff8ad406`、G16 `dbeb4e99`、G20 `86b3f1f0` | 2026-12-14 | 无 | `feat(ui): 应用背景系统壁纸档、卡面导航栏 IOR 玻璃与亮度自适应 on-color` |
| E | native 内核 | G12 `a8e57d66`、G18 `89a1a9e1` | 2026-12-10 | 无 | `feat(native): join/close 连接事件对称合批推送与 Shell ABI v3 统一产物 libmihomocore.so` |
| F | spec docs | G21 `b4f116ff` | 2027-01-02 | 无 | = G21 原文 verbatim |

> **现状（S2.9）**：表中 F 在实施时落地为 `53e1378d`，连同 S2.8 定稿 docs commit `7c1441ab`，已被用户 rebase 合并为单个 `00b44737`（`git diff 7c1441ab 00b44737` 为空，树不变，message 取 F subject）；A–E 未变，`regroup/6-theme` 分支已删。

顺序 A→B→C→D→E→F 的依据：

- **B 内保持源顺序**且并入 G5（连接排序）：`ConnectionScreen.kt` 的六个源（G4/G5/G10/G11/G16/G18/G19 中属 B 的 G4/G5/G10/G11/G19）全部在 B 内按源顺序落地，消除第一担心的双向 hunk 逆序冲突。
- **A 最先**：Kotlin 2.5 适配（G8 的 `val _ =`）先于后续 UI 源落地，叙事与依赖合理。
- **D 在 E 前**：G18（242 文件巨型提交）的父状态缺得最少（只多出 G19/G20 两个后置源），冲突面最小。
- miuix 版本链 beta04→rc01→rc02→rc04→rc05→rc06→rc07→rc08 全部在 B 内按序，链完整。

**冲突模型**：逐源 `git cherry-pick -n`（3-way 合并）。跨组但**不同行**的改动自动融合；「本组尚未包含的后置源内容」表现为 our 侧相对 base 的删除而被保留、待其所属组稍后补回；「已提前落地的前置组内容」表现为 our 侧新增而被保留。预计同线冲突点：`gradle/libs.versions.toml`（G8 版本行 vs 各 rc 行，多数可自动合并）、`ConnectionScreen.kt`/`BottomBar.kt`（G16/G18/G19 交叉）、`AGENTS.md`/`VpnTunTransport.kt`（G13/G16/G18 交叉）——逐个人工取并集，**以终态树恒等为唯一裁决**：`git diff b4f116ff <F-tip>` 必须为空，任何误合并都会在此暴露。

**message 全文**（落盘 `.git/regroup/msgs2/`；C/F 从源 `%B` 原样复制）：

**A**
```
chore(deps): 升级 Kotlin/AGP/Go/Rust 依赖，完成 Kotlin 2.5 适配并修复 Sora R8 与 zstd panic

- Go/Rust：mieru v3.40.0、sing-shadowsocks v0.2.14、Cargo.lock 浮动；KernelManager 内核目录 mkdirs 失败改抛异常
- 版本目录：kotlin 2.4.21 → 2.5.0、AGP alpha04 → alpha09、Compose BOM 2026.12.00、decompose/ksp/ktor/lifecycle/privKit/biometric/camera/javet/spotless 等；Gradle wrapper 9.9.3；lib/native/rust 依赖锁同步
- Kotlin 2.5 未使用返回值检查：107 处 runCatching/invoke 改写 `val _ = ...`；manifest 移除无匹配目标的 READ_PHONE_STATE `tools:node="remove"`
- 构建清理：locale 移除 KSP/lyricist.processor（Qodana workflow 同步删 KSP 步骤）、app 移除 ksp 插件声明、feature:substore 补 kotlinx-serialization-json、extension mmkv64Abis 安全转换
- 网站 mermaid dompurify 3.4.17 → 3.5.1，消除 GHSA-hrxw-jjj6-2g2j（高）与 GHSA-qm7q-q8h9-jg8q（中）
- fix：Sora Editor 事件类 R8 类合并致 CodeEditor 崩溃，io.github.rosemoe.sora.event.** 整包 -keep,allowobfuscation
- fix：klauspost/compress 1.20.2 修复 zstd 双块帧解码 panic（mihomo/native go.mod 同步）
- CI：action SHA 更新（action-gh-release v3.0.5、qodana v2026.3.2、setup-kotlin 等），MMKV 产物线暂存 R8 mapping.txt

Signed-off-by: LM-Firefly <firefly.lzh@gmail.com>
```

**B**
```
feat(ui): 迁移 miuix beta04→rc08 全链，统一图标画布并重构代理顶栏与连接页交互

- miuix 迁移链：beta03→beta04（GlassTextField 迁 TextFieldState API 全量改造）→ rc01（顶栏渐进模糊、玻璃圆钮与弹层标题收敛）→ rc02（SegmentedTabRow 拆分、TopAppBar 色带与渐进模糊）→ rc04（symbol 图标与 entries 菜单）→ rc05（公共 API 渐进模糊底栏）→ rc06（rememberLayerBackdrop 适配）→ rc07（删 PreferenceValueItem 改 BasicComponent）→ rc08（底栏 padding 对齐）；随 rc07 带入 AGP rc01、Gradle 9.9.4、javet 6.0.5、xz 1.13 与 setup-gradle 等 action SHA 钉定，交付 miuix-rc07-audit spec
- 图标：69 个 FlyCat 图标统一 24dp/26×26 画布与 2.5 描边，新增 EyeOff
- 连接页：上/下行速度排序与方向切换、策略组图标渲染；分段标签页 HorizontalPager 左右滑动跟手指示
- 代理页：顶栏与双栏重构（PagerState 上提、tabContent、ProxyTabsPageActions）、弹层标题带组名标签栏与链路条、折叠面包屑修复
- 组件与杂项：设备姿态共享（rememberDeviceTilt/LocalDeviceTilt）、日志 stableLogEntryKeys、选项行圆角裁剪、Age Eye/EyeOff 切换、GlassTopAction fallbackFill/PillIconGap
- Cargo.lock 浮动（allocator-api2 0.2.22）

Signed-off-by: LM-Firefly <firefly.lzh@gmail.com>
```

**C** = `git log -1 --format=%B 1b7c7803` 原样；**F** = `git log -1 --format=%B b4f116ff` 原样。

**D**
```
feat(ui): 应用背景系统壁纸档、卡面导航栏 IOR 玻璃与亮度自适应 on-color

- 系统壁纸档：wallpaperId 进程级缓存与回前台重读、长边 2560 封顶、权限门槛与授权流程、URI 失效回退内置壁纸，「壁纸图片」更名「自定义图片」，manifest 补存储权限、文案五语种
- 卡面/分段页/玻璃圆钮改 glass 折射渲染（IOR 弯折＋内缘 rim 光），themeGlassStyle 接入纹理组调色；边缘折射/反光加硬与暗色档令牌衰减
- 导航栏自绘折射胶囊（glass 垫底＋库胶囊透明化、模糊钉死 16dp）；弹层收起弹簧对齐修复触控屏障空窗；连接页搜索框与 TabRow 同层入顶栏 bottomContent
- 玻璃面文字按壁纸亮度整套翻转亮/暗 on-color（PairedColorSchemes/LocalWallpaperLuminance/glassOnColors），弹层与对话框内容内重新提供玻璃自适应主题
```

**E**
```
feat(native): join/close 连接事件对称合批推送与 Shell ABI v3 统一产物 libmihomocore.so

- 合批：close 与 join 对称 100ms/128 条合批、每批单次序列化 JNI 推送，Kotlin 逐事件解析并隔离单事件失败，乱序由 native discard 兜底；批格式要求内核与 APK 配套发布；配套移除 buildUnattributedRecord 死函数（round-1 曾引入的 recentlyClosedIds LRU 在组内被后续提交移除，不计入本组终态）
- Shell ABI v3：PIE shell libmihomo.so + libcompat 进程桥 + Go 适配器产出 libmihomocore.so，CoreProcess/CoreController REST 控制与日志流，KernelManager schema 3/4
- 四运行时同形：kernel-abi 与 concord/clash-rs/meow-rs 适配器、统一 Rust 编译流水线，删除进程内 Concord 全路径
- 配置/覆写移植：Go YAML 并入 liboverride、真 passthrough、覆写链单索引、内置 ebpf_listener；运行时配套（liveness watch、ControlChannel、统计 REST 化与 Room usage 迁移）
- 构建与 CI：原生构建脚本重构、补丁按运行时分层、Go overlay 修复 vgetrandom、CI 校验四 .so；smart 变体 0002 补丁按上游 atomic.Uint64 状态重新生成
- 文档：9 篇 compose spec 交付与清理，AGENTS.md/双语 README 同步
```

**验证（第二轮）**：`git diff b4f116ff <F-tip>` 为空；`1aede852..F-tip` 恰 6 条且主题/顺序与上表一致；`%G?` 全 G；A/B 有 SOB、C–F 无；date = 各组首源；subject 全中文；独立 review 复核。不逐 commit 编译（同 S2.7 理由）。后续：F（`53e1378d`）与定稿 docs commit（`7c1441ab`）已被用户合并为 `00b44737`，本节 F-tip 验证对应合并前状态（合并前后树一致）。

**工作区**：第一轮 worktree 已被用户清理，本轮在主检出以临时分支 `squash/themes`（基点 `1aede852`）重建；`Moes` 分支引用在重建期间保持 `b4f116ff` 不动，完成后另行 force-push（Finish 阶段确认）。GPG 沿用会话内已授权的 pinentry 手动输 PIN。

### S2.9 第三轮：spec 文档校正清洗（amendment，2027-01-02）

背景：用户将 F（`53e1378d`，round-1 spec verbatim）与 S2.8 定稿 docs commit（`7c1441ab`）rebase 合并为单个 `00b44737`（树不变，message 取 F 的 subject）；`Moes`（本地/远端）现为 `00b44737`，`regroup/6-theme` 分支已删除。历次历史改写使部分 spec 残留失效引用。工作区：主检出临时分支 `spec-clean`（基点 `00b44737`）。

范围（用户裁决：11 篇 + commit-regroup 记账都修）：

1. **11 篇 feature spec**（A–E 所携带：miuix-rc07-audit、miuix-rc08-nav-edge、glass-adaptive-on-colors、ci-concord-channel、config-override-tab、control-channel、core-liveness-watch、fix-log-index-oob、fix-writable-so-load、unified-multi-kernel、yumebox-config-override-port）：
   - 逐篇对照所属 commit（`2c330593`/`04c76d3a`/`98656427`）的**实际 diff** 审计事实性描述，修正不符处；
   - 清洗不可达 SHA 裸引用：`7d0e99c4`（ci-concord）、`a8446a90`（fix-log-index-oob）、`b7ca976`（fix-writable-so-load）改为不依赖悬空 SHA 的表述；`cec157f9` 已有「悬空 tag」标注，保留；外部仓库（YumeBox、miuix 上游）与前置历史（`1aede852` 之前）的 SHA 不属失效，不动；
   - frontmatter 修正：`yumebox-config-override-port` 的 `status: in-progress → delivered`；失效 `source:` 分支（`feat/miuix-rc07-audit`、`feat/miuix-rc08-nav-edge`、`ci/concord-channel`、`fix/log-index-oob`、`fix/writable-so-load`，本地/远端均已不存在）→ `Moes`。
2. **commit-regroup.md 自身记账**：把对**当前状态**的断言改为反映 `00b44737` 现状——Report「最终交付分支 `regroup/6-theme`」与顶层 docs commit 记述、S2.8 的 F 行与 Verification 中 `53e1378d`/`7c1441ab` 的现状含义、「已在 `origin/Moes`」类时态（改为过去时或加现状注记，历史事实不删）；frontmatter `source: regroup/6-theme`（已删）→ `Moes`；Journey log 记录本轮。
3. AGENTS.md / CHANGELOG / README / website/* 等非 spec 文档不在范围；各篇功能描述因全程树恒等仍与代码一致，仅修审计发现的不符处。

**验收**：11 篇中无失效 SHA 裸引用（cec157f9 标注与外部/前置 SHA 除外）；frontmatter 全部有效；commit-regroup.md 无与当前 `Moes` 现状矛盾的断言；全部改动经独立 review PASS。

## Tasks

- [x] T1: GPG 签名冒烟测试 — acceptance: 空提交与一次 cherry-pick 均成功签名（`%G?`=G/B），pinentry 由用户手动输入 PIN 完成，随后分支回到基点 `1aede852` (covers: S2.6.1)
- [x] T2: message 全文落盘（20 组，S2.5 + 保留组校对稿） — acceptance: `.git/regroup/msgs/` 下 20 个文件，保留组已逐条对照 diff 校对 (covers: S2.5)
- [x] T3: 按 S2.2/S2.3/S2.4 重建 20 个 commit — acceptance: `git diff c6749c4f <TIP>` 为空，`git log 1aede852..<TIP>` 恰 20 条且顺序一致 (covers: S2.2, S2.3, S2.4)
- [x] T4: 验证命令全过并记录 — acceptance: S2.7 条目 1–4 的输出全部记录，签名/日期/SOB 继承全部符合 (covers: S2.7)
- [x] T5: 独立 review — acceptance: 子代理给出 spec 合规 / 正确性 / 代码库一致性三结论且 critical 为 0 (covers: S2.7.5)
- [x] T6: spec 定稿提交 — acceptance: `status: delivered`、Report 填充、任务勾选，以独立 docs commit 落在分支（位于 TIP 之上，不计入 20 条） (covers: Report)
- [x] T7: 第二轮准备：临时分支与 GPG 冒烟 — acceptance: 主检出建 `squash/themes`（基点 `1aede852`），空提交签名冒烟通过后回退；amended spec 备份至 `.git/regroup/` (covers: S2.8)
- [x] T8: 按 S2.8 分组重建 6 个主题 commit — acceptance: A→F 依序落地，组内源顺序与表一致，冲突逐个取并集 (covers: S2.8)
- [x] T9: 第二轮验证 — acceptance: `git diff b4f116ff <F-tip>` 为空；6 条 subject/date/SOB/GPG/中文全过 (covers: S2.8 验证)
- [x] T10: 第二轮独立 review — acceptance: 三结论 PASS 且 critical 为 0 (covers: S2.8 验证)
- [x] T11: spec 二次定稿 — acceptance: `status: delivered`、Report 覆盖两轮、T7–T10 勾选，amended spec 作为 F 之上的 docs commit 落地 (covers: Report)
- [x] T12: 11 篇 feature spec 审计与清洗 — acceptance: 逐篇对照所属 A–E commit diff 审计完成；失效 SHA 裸引用清零（保留项除外）；frontmatter 全部有效 (covers: S2.9.1)
- [x] T13: commit-regroup.md 记账修正 — acceptance: 当前态断言与 `Moes`=`00b44737` 现状一致，历史事实保留为过去时，`source` 更新，Journey log 记录 (covers: S2.9.2)
- [x] T14: 验证与独立 review — acceptance: 复扫无失效 SHA、frontmatter 校验通过；review 三结论 PASS 且 critical 为 0 (covers: S2.9 验收)
- [x] T15: 第三轮定稿提交 — acceptance: `status: delivered`、Report 更新、T12–T14 勾选，以 docs commit 落在 `spec-clean` 分支 (covers: Report)

依赖：T1 → T2 → T3 → T4 → T5 → T6；T7 → T8 → T9 → T10 → T11。

## Journey log
- 第二轮分组设计关键决策：G5（连接排序）并入 B 组使 `ConnectionScreen.kt` 的全部源（G4/G5/G10/G11/G19）在组内按源顺序落地，消除了最大冲突源；G17 整体归 B 保住 miuix rc04→rc08 版本链完整。
- 第二轮冲突三例（均以终态树恒等裁决）：`WallpaperBlurSheet.kt` 同行 `val _ =` 取并集；`BottomBar.kt` 取 `ffe20afa` 整文件把 G16+G19 内容提前拉入 B；`AGENTS.md` 取 `dbeb4e99` 整文件把 G12 文档段提前拉入 D，随后 G12 重放冲突时取 ours 保留超集。
- 教训：PowerShell `Set-Content`（管道行拼接）曾把 `BottomBar.kt` 压成单行并进入 G19 中间提交，用 `cmd /c git show > file` 字节级重定向修复并 `--amend` 后才合并 B；文件内容落盘禁用 Set-Content，用字节级重定向或 Python。
- 教训：squash 组的 message 只能描述**组终态**——review 发现 E 照搬 round-1 G12 的 `recentlyClosedIds LRU` 声明，但该机制在组内被 G18 移除（净零）；重写 bullet（改为 native discard + 显式括注）并重放 E/F（`98656427`/`53e1378d`）后复审 PASS。
- 流程：`git cherry-pick --continue` 不能与 `--no-commit` 连用；多源 `-n` 序列遇冲突改用 `--quit` + 中间提交 + 组末 `reset --soft` 收口。review 子代理首次因 APIError 中断（23 轮），`send` 续跑成功。

- T4 校验捕获 message 草稿错误：源 `3d2b424f` 实际不带 `Signed-off-by`，但 G15/G16 草稿凭印象误加了 trailer；修正 message 文件后重做 G15–G20（重置到 G14 重新 cherry-pick）。教训：trailer/日期等元数据必须以源 `git log -B` 实测为准，不能凭对原文的印象起草。
- Spec 勘误（定稿更正）：S2.3 G9 初稿误列 `.github/workflows/delete.yml`（该文件属 `44fac743`/G17，`f340f667` 不触及）；实现按源实际文件集执行，review 并集校验（union==src）通过，仅 spec 文本有误。
- 已知非关键副作用：G8 的 `qodana_code_quality.yml` 中间态保留 `# v2026.3.2` 注释但 SHA 仍为旧值（按「只回退 SHA hex」构造），仅存在于未发布的中间 commit，终态树与源逐字节一致；review 判定非关键。
- 结构性预期：`c6749c4f` 前移并入 G18 后，G19 的边界树与 `54067a8c` 相差恰好一个 smart 补丁文件（blob 等于 `c6749c4f` 版本），属并入方案的固有结果，非缺陷。

- 第三轮（S2.9）背景：用户将 F（`53e1378d`）与 S2.8 定稿 docs commit（`7c1441ab`）rebase 合并为 `00b44737` 并删除 `regroup/6-theme`；本文件与 11 篇 feature spec 随历史多轮改写残留失效引用，按 A–E 实际 diff 做校正清洗（详见 S2.9）。
- 第三轮执行结果：并行审计共修正 12 处事实、6 处失效 SHA 引用、6 处 frontmatter；squash 组文档的「预状态」声称必须对照组 diff 的 `-` 侧复核（与第二轮 recentlyClosedIds 同类教训：中途写的 spec 描述的是组内中间态，组终态可能已无该符号/命令）。review A1–A6 全 PASS。
