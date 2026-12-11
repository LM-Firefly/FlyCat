# Changelog

本文件记录 FlyCat 的重要变更。更新日志按主题分组整理，与网站[更新日志](website/update/history.md)同步。

## [Unreleased][]

### 新增

- **多用户访问控制**：应用键支持 `包名#用户ID`（主用户保持裸包名），Root TUN / eBPF 下可选择双开 / 分身、工作资料与次要用户的应用并生效——root 经 `list packages --user all` 枚举全设备包实例，搜索 / 排序 / 导入导出全程使用显式键；VpnService 按用户隔离，仅列出并路由当前用户应用；跨用户应用图标叠加多用户角标，ROM 未加角标时自绘（`feat(settings)`）
- **访问控制失败可见性**：选中包的 UID 解析失败时直接拒绝生成运行配置，并经控制器 `applyErrors` 以 Toast 提示，不再静默丢弃部分 UID；非主用户上旧版裸包名自动回写 `包名#用户ID`，避免后续被按其他用户解释（`feat(settings)`）
- **连接速度排序**：连接页新增按上行 / 下行速度排序，支持升 / 降序切换（再次点击同项翻转方向），排序菜单显示 ↑/↓ 方向指示；连接卡与详情链路节点渲染策略组图标（`feat(dashboard)`）
- **分段标签页滑动切换**：流量统计 / 连接 / 特权服务改用 HorizontalPager，分段标签指示器按 pageFraction 随手势连续移动，两页数据同时供给（`feat(ui)`）

### 修复

- **代理折叠面包屑宽度**：折叠面包屑行修正宽度预算（不再重复扣减导航按钮），保留根段 / 段名两处点击目标（`fix(ui)`）
- **玻璃圆钮按压动画**：miuix rc01 移除交互源导致按压动画丢失，玻璃圆钮改用 FloatingActionButton + 常驻中性玻璃材质，并补齐禁用语义（`fix(ui)`）
- **内核目录创建**：KernelManager 创建库目录失败时抛错，不再静默继续（`fix(runtime)`）

### 性能优化

- **连接事件合批**：native join / close 事件对称合批——100ms 窗口 / 128 条一批，每批单次序列化、单次 JNI 推送（close 整批以 `\x03` 分隔、join 改 JSON 数组）；Kotlin 逐事件解析并隔离单事件失败，乱序由 native discard 与 4096 条最近关闭 LRU 兜底。批格式要求内核与 APK 配套发布（`perf(native)`）
- **设备姿态共享**：FlyTheme 每个子树只注册一份 rememberDeviceTilt 状态并经 LocalDeviceTilt 下发，边缘光复用同一状态，避免列表项重复注册传感器（`perf(ui)`）

### 变更

- **miuix rc 全链路升级**：0.9.5-beta04 → rc05；GlassTextField 迁移 TextFieldState API（InputTransformation 过滤、OutputTransformation 密文遮罩），图标迁移 miuix-icons-symbol（MiuixSymbol 静态快照），新增 GlassEntriesMenu 统一下拉 / 级联菜单并替换手写 GlassPopupHost 组装，AppDialog 迁移库 GlassDialog，顶栏新增 PureBlurTopAppBar 渐进模糊，底部弹层改原生悬浮标题带（`refactor(ui)`）
- **代理页顶栏重构**：组 PagerState 上提、标题按可见列表驱动折叠，标签 / 链路 / 搜索置于前景层；标签页与钻取模式互斥、返回键优先关闭搜索、子 pager 到横滑边界才交还主 pager，标签页保留各组滚动位置；双栏布局支持 RTL（`feat(ui)`）
- **图标画布统一**：69 个 FlyCat 图标统一 24dp 默认尺寸与 26×26 viewport、2.5 描边圆角端点；新增 EyeOff，Age 私钥输入支持显示 / 隐藏切换并同步无障碍描述（`feat(ui)`）
- **构建链升级**：Gradle 9.9.3、Kotlin 2.5.0-RC2、AGP 9.6.0-alpha07、Compose 1.13.0 / BOM 2026.11.01、ktor 3.6.2、lifecycle 2.11.1、privKit 0.25.1；Go 依赖 enfein/mieru v3.40.0 / sing-shadowsocks v0.2.14 与 Rust Cargo.lock 同步；locale 移除 KSP / lyricist；Kotlin 2.5 未使用返回值检查整改 107 处（`chore(deps)`）
- **供应链与清理**：网站 mermaid 传递依赖 dompurify 升级 3.5.1，消除两项 XSS 安全告警；CI action SHA 同步；mihomo 0001 补丁在无 PackageManager 时对 include/exclude-package 返回明确错误并更正注释适用面；删除无调用方的死代码（`chore`）

### 文档

- **关联项目指引**：AGENTS.md 新增 Kernel-Builder 与三个 mihomo 分支（MetaCubeX / vernesong / liuran001）本地检查目录、channel 对应与补丁同步关系，并更正「AGENTS.md 被 gitignore 忽略」的过时说明（`docs`）
- **访问控制说明**：应用指南与双语 README 更新多用户访问控制——`包名#用户ID` 选择键、Root TUN / eBPF 跨用户生效与 VpnService 仅当前用户限制（`docs`）

## [0.6.1][] - 2026-11-25

### 新增

- **主题化模糊玻璃体系**：新增 BlurThemeSettings（纹理 / 前景 / 渐进三组）与 blurTheme 偏好，JSON 整体持久化并经 LocalBlurTheme 全局分发；新增 ColorBlendToken 混色令牌表（Info / Colored / Pured / Overlay 明暗档）与 themeGlassMaterial / themeEdgeStroke / themePopupVisuals 主题驱动玻璃材质、描边与弹层视觉，替换各处硬编码（`feat(ui)`）
- **模糊效果设置**：应用背景 / 卡片效果 / Logo 及 App 名称效果改为底部弹窗（WallpaperBlurSheet / CardEffectsSheet / LogoEffectsSheet）；应用背景拆分 OS2 / OS3 两套动态渐变（旧值自动迁移）并支持渐进模糊方向 / 混色 / 梯度起讫 / 曲率调节；卡片效果新增全局圆角滑杆（8–36dp，默认 18）与混色模式、边缘描边、模糊半径、噪点、亮度 / 对比度 / 饱和度调节（`feat(settings)`）
- **玻璃组件扩展**：新增 GlassCheckbox / GlassSwitch 并全局替换 miuix 开关复选框；新增 ForegroundBlurIdentity 前景模糊（logo + 应用名），FlyCatLogo 迁至 ui 模块并在关于页接入（`feat(ui)`）
- **通知内容四行自定义**：通知栏内容扩展至四行独立配置（第三 / 四行来源与自定义文本），正文按行渲染、空白行跳过，设置页支持多行实时预览（`feat(notification)`）
- **Android 16 实时通知**：服务常驻通知支持提升为实时通知（promoted ongoing / Live Update），置顶显示于通知栏并在状态栏 chip 展示实时速率；与 HyperOS 超级岛互斥展示，岛不接管的路径（非岛设备/root 模式）自动启用，含设置开关与备份支持（`feat(settings)`）
- **统计层省电设计**：common / smart / ebpf 三通道 0002 补丁收敛对齐，空闲期 tick 完全停摆、有流量即刻唤醒，updateMemory 1 秒限频按需采样；ebpf 通道重定基至 liuran001 574c6db4a 适配 per-source 流量计数，消费端契约不变（`feat(patches)`）

### 修复

- **全屏子树触控截胡**：对话框宿主 Scaffold 由兄弟节点改为父容器包裹内容，修复根 Surface 指针跟踪节点截胡全屏子树触控（`fix(ui)`）
- **玻璃视觉修复**：底栏玻璃叠采样壁纸层并改平涂染色，修复无内容区域完全透明（#220）；ProxySheetActivity 壁纸衬层改 alpha(0) 仅录制不上屏，消除双重背景与磨砂带（`fix(ui)`）
- **顶栏玻璃折叠期错位**：渐进色带模糊节点保持固定高度、可视区裁剪随栏收窄，折叠期壁纸副本不错位、色带下缘不再遮挡正文；短列表 overscroll 以折叠度兜底渐显，修复色带全透与首项重叠（`fix(ui)`）
- **壁纸首帧垫色淡入**：新增 WallpaperDecodeCache 单槽解码缓存 + 启动预热 + EXIF 修正，首帧同步出图消除垫色淡入；AppBackgroundProvider 渐进模糊统一覆盖三类背景，壁纸按裁剪取景偏置显示（`fix(ui)`）
- **编辑器背景透出**：编辑器主背景与行号栏背景置透明并随 TextMate 主题重申，透出全局壁纸 / 渐变 / 纯色背景（`fix(ui)`）
- **回顶残留与排版**：TopAppBar 标题改两档缩放（titleCollapsed）修复回顶归零，ScreenLazyColumn 回顶清零 contentOffset / overscrollOffset 残留负值；首页一言按缩放比例反向测量重排，消除缩小后右侧留白（`fix(ui)`）
- **订阅更新卡死**：ProvidersController 订阅更新加 60s 超时与 UpdateTimeout 多语言提示，ViewModel 更新状态改 try/finally 保证复位（`fix(proxy)`）
- **异常处理规范**：CancellationException 不再被吞掉（ClashGateway / HttpClashManager / NetworkSettingsViewModel），Sub-Store 启动超时改抛 TimeoutException，WebDAV 校验 scheme 并警告明文 HTTP（`fix(runtime)`）

### 变更

- **miuix 0.9.5 对齐**：升级 miuix 0.9.5-beta01 → 0.9.5-beta03，引入 miuix-glass / miuix-glass-icons / miuix-material 官方制品并删除 vendored 玻璃 / material / agsl / icon 全部上游源码；边缘光改用 miuix edgeStroke，图标迁移 miuix-glass-icons，Card / 弹层 / 顶栏适配新 API（`refactor(ui)`）
- **玻璃管线收敛**：AppDialog / AppActionBottomSheet 改采样页面壁纸层并复用 AppBottomSheetDefaults 材质描边，GlassCapsuleSurface 锚点胶囊统一采样 LocalGlassBackdrop；删除 AnimatedFab / ConfirmDialog / MessageHost / ConfigInput / NullableSelector / SearchPager / LoadingAnimation 等未使用组件（`refactor(ui)`）
- **交互与文案细节**：GlassTopAction 新增统一禁用语义（去点击 + 图标降对比度），GlassTextField 焦点态改主题色描边，编辑器撤销 / 重做补多语言文案，浮动头部超长标题跑马灯滚动（`fix(ui)`）
- **构建链升级**：Gradle wrapper、jetbrainsCompose 1.13.0-rc01、bcprov / decompose / privKit、sing-tun v0.4.29、golang.org/x 系列、Rust 依赖、vitepress v2.0.0-alpha.21；BuildSoPayloadTask 增加 XZ 幂等保护防增量构建二次压缩（`chore(deps)`）
- **CI 供应链加固**：workflows 全部 action 改 commit SHA 钉定；通知小图标新增爪印镂空负形，HyperIsland 区分 appIcon / smallIcon 槽位，Quick Settings 磁贴改白色图标（`chore`）

### 文档

- **通知引导**：双语 README 与应用指南补充 HyperOS 超级岛阻断 XMSF 联网对小米推送通知的影响，以及关闭超级岛或改用 Android 16 实时通知的建议（`docs`）
- **界面设置说明**：应用指南更新应用背景（OS2 / OS3 动态渐变与壁纸参数）、卡片效果（全局圆角等）与 Logo 及 App 名称效果说明（`docs`）

## [0.6.0][] - 2026-11-07

### 新增

- **液态玻璃视觉体系**：全局 UI 迁移至基于 RuntimeShader 的 miuix 液态玻璃材质（玻璃着色器与样式参数体系，对话框 / 底部弹层 / 弹窗 / 导航栏 / 顶栏 / 标签栏 / 下拉与级联菜单玻璃化）；无 RuntimeShader 设备自动回退实色 + 发丝级边缘光；顶栏委托 GlassTopAppBar（渐进色带随滚动渐显、折叠大标题、pinned 钉住），底栏改 GlassNavigationBar（指针跟随胶囊指示器），移除 haze 依赖，玻璃采样统一走兄弟录制层规避 HyperOS hwui 自采样崩溃（`feat(ui)`）
- **壁纸背景特效**：新增「应用背景」设置（关闭 / 动态渐变 / 壁纸图片，含壁纸来源与模糊强度），首页、对话框与输入框组件同步玻璃化；新增 About 页 Hero 布局与 FlyCat 矢量图标、亮色图标资源（`feat(ui)`）
- **代理页标签页模式**：ProxyGroupTabs + HorizontalPager，与钉取式互斥；通知栏节点面板并入 AppActionBottomSheet 弹层宿主，显示设置经 ProxyDisplaySettingsStore 跨界面双向同步（`feat(proxy)`）
- **通知内容设置页**：通知两行内容自定义与预览（`feat(settings)`）
- **访问控制级联菜单与导入策略**：访问控制新增级联操作菜单，包名导入支持合并 / 覆盖两种策略（`feat(settings)`）

### 修复

- **Root TUN/eBPF 规则页空白**：规则查询改经 root 守护进程（BIDL 补 `queryRulesJson` / `setRuleDisabled`），不再依赖应用进程内的空内核；搜索框改常驻内联可编辑，移除点击弹出的整页搜索（`fix(dashboard)`）
- **连接页增量轮询**：新增按 id 查询连接（Go `QueryConnectionsByIDs` + Rust JNI 绑定），增量轮询仅水合新连接，旧内核自动回退全量快照（`fix(dashboard)`）
- **Tun 出站回环**：Tun 模式内置 tun 强制 `auto-detect-interface`，防止核心出站流量回环进 tun（`fix(tun)`）
- **崩溃落盘**：tombstone / ANR trace 逐一抽取可读字符串行，按 reason 分前缀命名（`fix(runtime)`）

### 性能优化

- **Root 链路 JSON 透传**：connections / overview / rules / providers 原样透传原生 JSON，省去服务端「解码成对象再重编码」的三重往返；代理组加载与日志改分隔符化传输，消除逐行 JSON 编解码；RuntimeProxyGroupResolver 移除一次刷新内重复的组名查询（`perf(runtime)`）

### 变更

- **最低系统要求提升**：minSdk 26 → 33（Android 8.0 → Android 13），液态玻璃依赖 RuntimeShader / RenderEffect 能力（`build`）
- **更新体系**：前台每小时自动检查 GitHub Release + 全局「发现新版本」弹窗 + 会话级「稍后」抑制（`feat(about)`）
- **备份 Merge 策略**：写前快照、目录只补缺失、列表本机优先归并、回滚 zip 尽力回滚；访问控制 UID 解析按模式裁剪，通知取消路径改 NonCancellable 释放 XMSF 防火墙 bypass（`fix(backup)`）
- **构建链升级**：Gradle 9.8.2、AGP 9.6.0-alpha02、Go 1.27、privKit 0.17.9、versionCatalogUpdate 1.1.2、Codacy 工作流 SARIF 上传 action v4.39.1；开源许可页同名库改分组展开（`chore(deps)`）
- **注释规范化**：校验新增注释与实现的一致性，英文注释统一译为中文（`chore`）

## [0.5.9][] - 2026-10-25

### 新增

- **日志中心双入口**：拆分 mihomo 日志 / App 日志入口，新增 mihomo 实时日志预览（级别筛选、搜索、导出，可见时才订阅，模式感知 local/root/remote）；App 日志分区展示应用日志与崩溃日志，右上角快切日志级别；Go 端取消内核日志级别过滤，改客户端实时筛选（`feat(log)`）
- **特权服务**：接入 priv-kit 特权服务，Root/无线ADB/静态端口/手动/Shizuku 四通道启动 Privileged Server，XMSF 防火墙绕过改走 priv-kit；新增设置页（状态卡+四 Tab+配对弹窗+启动日志，通知栏内嵌输码配对），Shizuku 降级为外部启动通道（`feat(privilege)`）
- **策略组图标与国旗拼接显示**：策略组图标与节点国旗在面包屑、代理链路、节点卡片全局拼接展示（`feat(proxy)`）
- **自定义内核导入**：导入改底部面板，内核链接/本地插件文件双模式，支持本地插件文件安装激活（`feat(settings)`）
- **MIUI/HyperOS 开机自启适配**：小米设备开启「自动启动」时若私有自启动权限（AppOps 10008）未授予，弹 toast 并跳转系统自启动管理页（`feat(settings)`）

### 修复

- **策略组图标不显示**：0.5.8 布局统一误删了策略组卡片的图标渲染调用；恢复单栏/双栏卡片图标（Close #208），渲染守卫改为仅加载成功才显示（原 `result != null` 对失败态也为真），并为图片请求设显式尺寸——避免「仅成功才绘制」与「尺寸依赖绘制」互相死锁导致图标永不加载；失败/加载中整块折叠不留空白（`fix(proxy)`）
- **国旗图标比例**：改用 Noto Emoji region-flags 真实比例矩形图标（`fix(ui)`）
- **连接页/流量统计页表头**：表头固定出列表，随 TopBar 折叠收缩（`fix(dashboard)`）
- **eBPF 统计回调补丁**：重定基至 liuran001 02581ff38，适配内核统计层休眠唤醒机制（trafficWake），OnJoin/OnLeave/OnTrafficUpdate 消费端契约不变（`fix(patches)`）
- **Javet 库解析**：按候选名兜底解析落盘库，XZ 解压改按魔数判断，扩展包缺库时回退主 APK（`fix(build)`）

### 性能优化

- **延迟测试刷新**：延迟结果改 per-node 流发布，测速结果只更新受影响徽标不再整列表替换（消除 NodeCard 重组卡顿）；查询与发布移入同一锁内原子化，消除慢查询旧快照覆盖测速结果；批量测速期改 700ms 渐进刷新+收尾对账（`perf(proxy)`）
- **高频载荷序列化**：Go↔Kotlin 与 root binder 的高频小对象（日志行、连接关闭事件、代理组、单点延迟）改分隔符/裸 int 编码，免去数百 KB JSON 双侧重序列化（保留 JSON 兜底，旧原生优雅降级）；root 模式日志改按需订阅（预览打开才持有逐行订阅）；测速热路径去冗余，700ms 周期刷新改内存增量重算（`perf(runtime)`）

### 变更

- **本地化实现重构**：移除 `ren.shiror.fyl.fytxt` 代码生成插件，多语言改为直接提交的 Kotlin + Lyricist（KSP）实现，翻译源迁移至 `locale/src`（`refactor(locale)`）
- **打包管线**：MMKV 按 ABI 分线（arm64-v8a/x86_64 对 mmkv64 2.4.3、armeabi-v7a/x86 对 mmkv32 1.3.14），universal 拆分 universal32/universal64 双分支、4 ABI 总包弃用；发布前产物自检（zip CRC/必备原生库/aapt2 badging/zipalign/apksigner）并写 `.apk.json` 身份 sidecar；更新匹配按位宽过滤合包（`build`）
- **so 原地压缩打包**：非引导 so strip 后原地 XZ 压缩，删除 :pack 模块与 Rust 载荷提取器，运行时按 XZ 魔数解载并注入 classloader 搜索路径（`feat(privilege)`）
- **APK 命名**：删除 geo 段（builtin/Extension→Extension），CI 改按完整连字符段严格提取 abi/build_id（`fix(build)`）
- **内核与依赖**：mihomo 与 native go 模块同步更新；Cargo.lock 依赖更新（boa、serde_json、syn 等）；CI 升级 checkout@v7 与 NDK 30.0.16248370（`chore`）

## [0.5.8][] - 2026-10-09

### 新增

- **顶栏节点搜索**：顶栏放大镜唤出搜索框，输入即筛、滚动自动收起；配套与 Eye/Speed 同规格线条图标（`feat(proxy)`）

### 修复

- **切节点假死**：长时间/高网速后点击无响应且无提示——`release_object` 改非阻塞入队、关连接移到后台 goroutine、OnLeave 跨 JNI 前合并限流；`withAbandonableTimeout` 使阻塞 JNI 超时真正生效（`withTimeoutOrNull` 打不断原生调用），超时后重建 gateway 重试，仍阻塞则提示「切换超时」；刷新查询锁改外层释放，消除 `query already in flight` 永久跳过（`fix(proxy)`）
- **emoji 混排对齐**：面包屑、代理链路、节点卡片 emoji 与正文墨迹中心共线，修正下沿越界与上下超出不对称；面包屑按压反馈补全（按下 snap、松手弹簧回弹，短按也可见）（`fix(proxy)`）
- **双栏标题滚顶**：双栏左栏「代理」滚回策略组列表顶、右栏组名标题可点滚回节点列表顶（`fix(proxy)`）
- **自定义路由**：手动 YAML 编辑优先于预设改动，区域与条目文案本地化（`fix(custom-routing)`）
- **国旗空占位**：无国家码时不再渲染名称前的空白圆（`fix(proxy)`）

### 变更

- **显示模式统一**：移除简洁显示模式，仅保留详细布局；`ProxyDisplayMode.normalized()` 将旧 SIMPLE 枚举折叠至 DETAILED，旧偏好与备份自动归一化（`fix(proxy)`）
- **构建依赖精简**：移除 gropify 插件及其 Jackson 3 传递依赖，根治相关 Dependabot 告警；升级 mipstack、sing-tun 并同步 eBPF patch（`fix(proxy)`）
- **配置导入**：`ProfileImportType` 枚举替代导入类型常量，清理冗余文件（`refactor(profiles)`）

## [0.5.7][] - 2026-09-27

### 新增

- **超级岛通知**：HyperOS 超级岛通知（当前节点、实时流量、订阅用量）与 Shizuku 授权支持；XMSF bypass 改会话式持有引用计数，修复首帧展开与遥控器接管竞态（`feat(notification)`）
- **代理页面包屑导航**：大标题改面包屑（代理 > 组名），点击回组/滚回顶部；列表行错位揭示动画（`feat(proxy)`）
- **节点延迟测试**：下拉刷新触发延迟测试并显示逐节点进度，逐节点完成即上报（`feat(proxy)`）
- **配置自动更新间隔**：创建配置可指定自动更新间隔（最小 30 分钟）（`feat(profiles)`）
- **Wi-Fi 自动化**：支持按 SSID 自动切换配置文件（`feat(wifi)`）
- **Mips TUN 协议栈**：`TunStack` 新增 Mips 条目（`fix(tun)`）

### 修复

- **代理页假死**：长时间后台返回假死、配置文件切换后节点数据过期——查询加超时防死锁、前台恢复强刷、事件前重置连接（`fix(proxy)`）
- **预览态切节点**：内核未运行时切节点明确提示并拦截，不再静默失败（`fix(proxy)`）
- **节点选择跳回**：强制选中前对未测速节点先测活，刷新加宽限延迟，防止高亮跳回自动节点（`fix(ui)`）
- **应用图标丢失**：新增进程级应用图标缓存，修复列表滚动时图标概率丢失（`fix(ui)`）
- **节点搜索栏**：搜索栏移出滚动列表固定显示，修复定位偏移（`fix(proxy)`）
- **弹窗关闭动画**：外部点击关闭改走动画结束收尾，不再直接中断关闭动画（`fix(proxy)`）
- **本地配置崩溃**：修复添加本地配置文件时崩溃 #185（`feat(profiles)`）
- **进程崩溃**：`PayloadInstaller` 改用 PathClassLoader，修复主题/字体/overlay 变更触发 `updateApplicationInfo` 导致的崩溃（`fix(runtime)`）
- **前台服务竞态**：`startForeground` 前移至文件 IO 之前，仅最新请求收尾（`fix(runtime)`）
- **eBPF/Root TUN**：eBPF 可用性检查与 Root TUN 启动逻辑改进，恢复时使用实际运行模式（`fix(tun)`）
- **覆写空链路**：空绑定链路改为通知 runtime 清除覆写而非报错（`fix(override)`）
- **遥控器接管**：服务在 onCreate 探测到遥控器接管时拒绝启动并 stopSelf（`refactor(runtime)`）

### 性能优化

- **JNI 锁**：重量级 JNI 查询移出互斥锁，防止后台返回前台时死锁（`refactor(runtime)`）
- **代理刷新**：配置编译单飞互斥与空结果负缓存防并发编译堆积；排序移出主线程；慢速刷新移出操作锁（`fix(proxy)`）
- **功耗**：灭屏完全挂起 UI 轮询、App 后台停止分组同步、自动更新检查仅前台执行、外部 IP 查询缓存（`refactor(runtime)`）
- **GC/事件**：Go 运行时 `GOGC=100` + `GOMEMLIMIT 512MiB`；连接事件瘦身为身份字段并携带增量；会话切换清理陈旧流量（`refactor(runtime)`）
- **运行时自愈**：新增 `RuntimeRecoveryWorker` 周期自愈；恢复失败降级 WorkManager 一次性重试（`fix(runtime)`）

### 变更

- **权限精简**：移除 `PROCESS_OUTGOING_CALLS` 权限与外呼广播监听，暗码仅保留 SECRET_CODE 路径（`fix(runtime)`）
- **遥控器架构**：新增 `RemoteSwitch` 统一外部控制器探测/挂起/回退生命周期，连续 3 次探测失败才回退本地运行时（`refactor(runtime)`）
- **构建/文档**：CI 工作流与 Gradle 依赖升级、Rust YAML 库重构、README 重写、国旗 URL 归一化（`chore`）

[Unreleased]: https://github.com/LM-Firefly/FlyCat/compare/v0.6.1...HEAD
[0.6.1]: https://github.com/LM-Firefly/FlyCat/releases/tag/v0.6.1
[0.6.0]: https://github.com/LM-Firefly/FlyCat/releases/tag/v0.6.0
[0.5.9]: https://github.com/LM-Firefly/FlyCat/releases/tag/v0.5.9
[0.5.8]: https://github.com/LM-Firefly/FlyCat/releases/tag/v0.5.8
[0.5.7]: https://github.com/LM-Firefly/FlyCat/releases/tag/v0.5.7
