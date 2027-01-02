---
feature: fix-writable-so-load
status: delivered
updated: 2026-12-29
source: Moes
---

# 修复可写 .so 路径 dlopen 启动 crash

## Report

**What was built** — 发布版 XZ 解压到 `files/nativelibs/` 后的 `.so` 在 `System.load` 前统一去写位（`hardenReadOnly`）；`CoreProcess.extractBin` 的 shell 副本同样非可写且保持可执行。启动不再抛 `Attempt to load writable file`。

**Verification** —
- 复现（修复前 CI APK）：`UnsatisfiedLinkError: Attempt to load writable file: .../liboverride.so` at `System.load` / `Compiler.<clinit>`，进程即死。
- `.\gradlew.bat :app:assembleRelease -Pbuild.allAbis=true -Pabi.app.list=x86_64 -Pmmkv.line=64` → BUILD SUCCESSFUL（worktree，7m24s）。
- 安装 `FlyCat-x86_64-release-202612292333-b7ca97.apk` 至 emulator-5554：进程存活、crash buffer 空、`Loaded compiler native library`、`MainActivityAlias` 前台、首页截图正常。
- 独立 reviewer：PASS（T1–T3 全满足，无 critical）。

## [S1] Problem

最新 CI pre-extension APK（`FlyCat-pre-extension-x86_64-202612291840-b7ca97.apk`，对应 2026-12-28「feat(native): Shell ABI v3 统一产物 libmihomocore.so，四运行时同形构建」）真机与模拟器安装后启动即 crash：

```
java.lang.UnsatisfiedLinkError: Attempt to load writable file:
  /data/user/0/com.github.lmfirefly.flycat/files/nativelibs/20261229-1798557129182/liboverride.so
  at java.lang.System.load
  at Compiler.<clinit> / Bridge.preload
```

发布链路 `BuildSoPayloadTask` 把非引导 `.so` 原地 XZ 压缩进 APK；`NativeLibraryLoader.ensureExtractedAll` 解压到应用私有 `files/nativelibs/<installId>/` 后用 `System.load(绝对路径)` 加载。Android 15+ / targetSdk 35+（本机 API 37）拒绝从**可写**文件 dlopen——`FileOutputStream` 落盘默认带写权限，故必现。同目录的 `libmmkv.so` 经 classloader `loadLibrary` 路径未触发同路径检查，但 `System.load` 绝对路径必炸。

仓库内已有正确范式：`KernelManager.replace`、`NativeLibraryManager` 解压后 `setWritable(false, false)`；`NativeLibraryLoader` 漏了。

## [S2] Design

### [S2.1 解压后硬化权限]

- `NativeLibraryLoader.ensureExtractedAll`：对 `libDir` 下每个 `.so`（新解压与已存在残留一并）在返回前执行：
  - `setReadable(true, false)`
  - `setWritable(false, false)`（去 owner 写位，满足 ART 可写检查）
- 不在 `loadCompilerLibrary` 单点补救：`coreLibraryFile` / 注入 classloader 的 MMKV/Javet 副本同样必须非可写。
- `CoreProcess.extractBin` 复制的 PIE shell 副本同样 `setWritable(false, false)`（exec 路径与 `KernelManager` 对齐；已有 readable/executable 保留）。

### [S2.2 不改压缩与加载架构]

- 保持 XZ 就地压缩 + 私有目录解压 + 绝对路径 `System.load`；仅补权限位。
- debug（未 XZ）仍走 `System.loadLibrary("override")` / `nativeLibraryDir`，行为不变。

## [S3] Out of Scope

- 不改 `BuildSoPayloadTask` 压缩策略、不改为从 APK 直载。
- 不修 MMKV 等第三方库自身加载路径（硬化后一并受益）。
- 不处理与本 crash 无关的启动后续问题（若复现再开 feature）。

## Tasks

- [x] T1: `NativeLibraryLoader.ensureExtractedAll` 解压后硬化全部 `.so` 权限 — acceptance: 释放写位，`System.load` 不再抛 `Attempt to load writable file` (covers: S2.1)
- [x] T2: `CoreProcess.extractBin` 复制 shell 后去写位 — acceptance: shell 副本非可写且仍可 exec (covers: S2.1)
- [x] T3: 模拟器装修复包启动不 crash、Bridge preload 成功 — acceptance: 进程存活 + logcat 无该 UnsatisfiedLinkError (covers: S2.1, S2.2)

## Journey log

- 根因一次命中：crash 栈直指 `System.load` + 可写路径；仓库内 `KernelManager`/`NativeLibraryManager` 已有 `setWritable(false,false)` 范式，仅 `NativeLibraryLoader` 漏硬化。
- 模拟器 production build 无 root、release 包不可 `run-as`，权限位无法直接 `ls` 验证；以「修复前后 crash buffer + 进程存活 + 首页截图」作为 T3 证据。
