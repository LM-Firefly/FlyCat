---
feature: fix-log-index-oob
status: delivered
updated: 2026-12-30
source: Moes
---

# 修复日志页 Lazy 列表 IndexOutOfBounds 启动后 crash

## Report

**What was built** — `LogDetailScreen` / `AppLogScreen` 的 Lazy `items` 在同一组合帧内固定列表快照，key/content 用 `getOrElse`/`getOrNull`，消除 FileObserver 增量刷新与旧 count 调度之间的越界竞态。

**Verification** —
- `:feature:log:compileDebugKotlin` → BUILD SUCCESSFUL
- `:app:assembleRelease -Pbuild.allAbis=true -Pabi.app.list=x86_64 -Pmmkv.line=64` → BUILD SUCCESSFUL
- 模拟器装 `FlyCat-x86_64-release-202612300109-a8446a.apk`：设置 → 日志 → App 日志 → 打开 `20261228_094434.log` 详情并滑动 5 次；crash buffer 空、进程 PID 13431 存活
- 独立 reviewer：**PASS**（T1/T2 满足；T3 证据在 review 后补测）

## [S1] Problem

可写 .so 修复合入后（2026-12-30「fix(core): 解压 .so 去写位，修复 Android 15+ 可写路径 dlopen 启动 crash」），CI 包能启动且 `Loaded compiler native library` 正常；真机随后仍 crash：

```
java.lang.IndexOutOfBoundsException: Element index 19 must be in range [0..18].
  at ... LogScreen (R8 映射 j02.invoke:228 → LogDetailScreen$lambda$20 line 408)
```

CI R8 mapping（`FlyCat-pre-extension-r8-mapping`，`pg_map_id` 与 crash `r8-map-id` 一致）反混淆：

- `j02` = `GitHubUpdateManager$$ExternalSyntheticLambda4`（类合并壳）
- `j02.invoke:228` → `LogScreenKt.LogDetailScreen$lambda$20$0$0$0(List, int):408`

即 [LogScreen.kt:408](feature/log/src/presentation/screen/LogScreen.kt)：

```kotlin
items(logEntries.size, key = { index -> logEntryKeys[index] }) { index ->
    LogEntryCard(entry = logEntries[index], ...)
}
```

**根因**：`items(count)` 用组合时的 `logEntries.size`，key/content lambda 却读当前 `mutableStateOf` 列表。FileObserver 增量刷新（`readLogContentIncremental`）使列表在 Lazy 布局仍按旧 count 调度 index=19 时收缩为 19 元（0..18）→ `logEntryKeys[19]` / `logEntries[19]` 越界。

`AppLogScreen` 的 `appFiles`/`crashFiles` 同模式（272/282 行），目录刷新时同样有风险。

## [S2] Design

### [S2.1 同一快照 + getOrNull]

- `LogDetailScreen`：进入 `else` 分支时把 `logEntries`/`logEntryKeys` 固定为局部 `val` 快照；`items` 的 count/key/content 只读该快照。
- key 用 `keys.getOrElse(index) { "missing_$index" }`，content 用 `entries.getOrNull(index) ?: return@items`，杜绝 OOB。
- `AppLogScreen` 对 `appFiles`/`crashFiles` 同样先取局部快照再 `items`；`onClick` 捕获局部 `fileInfo`（原先再读 `appFiles[index]` 也有竞态）。

### [S2.2 不改数据层]

- 不改 `readLogContentIncremental` / FileObserver 语义；仅 UI 取元素防竞态。

## [S3] Out of Scope

- 不修 core controller 连不上 19090（启动链路另一问题，日志中 `LOCAL_TUN runtime failed`）。
- 不改可写 .so 修复（已交付）。

## Tasks

- [x] T1: `LogDetailScreen` 快照 + getOrNull — acceptance: 列表收缩时不再抛 IndexOutOfBounds (covers: S2.1)
- [x] T2: `AppLogScreen` 同模式加固 — acceptance: 文件列表刷新时 key/content 不越界 (covers: S2.1)
- [x] T3: 编译 + 模拟器打开日志详情页验证 — acceptance: `:feature:log:compileDebugKotlin` 通过；模拟器浏览日志无该 crash (covers: S2.1, S2.2)

## Journey log

- 反混淆依赖 CI artifact `FlyCat-pre-extension-r8-mapping`（本地 build mapping 与 CI 不是同一 r8-map-id）。
- R8 类合并严重（一个 obf 类混入 camera/log/update 多源方法），必须按 **行号 228** 对 method mapping，不能只看类名。
- Reviewer 在模拟器补测前开审，曾标 T3 证据缺口；补测路径：设置→日志→App 日志→详情滑动，crash buffer 空。
