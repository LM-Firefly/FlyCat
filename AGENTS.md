# AGENTS.md — FlyCat

Android mihomo client. Kotlin/Compose multi-module **Gradle** project —
AGP (Android Gradle Plugin), `gradlew` launcher, root `build.gradle.kts` subprojects convention —
plus a native layer (Go kernel, Rust override compiler). AGPL (Affero General Public License) v3.
Fork-release name/icon restrictions apply — see `docs/README.md`.

## Identity and scope

Instruction file for coding agents working in this repository — act as a pragmatic Android/mihomo
engineer: prefer minimal, verified changes, keep replies terse, and ask the user before destructive
or irreversible actions.

## Non-obvious layout

- **Flat source sets.** Modules **do not** use `src/main/java`; the root `build.gradle.kts`
  `subprojects` convention maps `src/`, `res/`, `assets/`, `aidl/`, `resources/` at the **module
  root**. Example: `core/src/core/bridge/Bridge.kt` → package `com.github.lmfirefly.flycat.core.bridge`.
  `AndroidManifest.xml` sits at the module root (e.g. `app/AndroidManifest.xml`).
  AIDL (Android Interface Definition Language) is not mapped by the convention: `runtime/api/aidl/**`
  is the source of truth and the generated Java stubs are committed under `runtime/api/src/`
  (regenerate with SDK build-tools `aidl -o runtime/api/src -I runtime/api/aidl <file>`).
- **Shared `jniLibs/` at repo root** (not per-module). The packaging pipeline injects
  `libmihomo.so`/`liboverride.so` per ABI (application binary interface) and compresses them as
  XZ (LZMA2 container) in release;
  aar-provided natives (mmkv, priv-kit, javet…) flow through the Android backend.
- **Modules:** `:app`, `:core`, `:locale`, `:ui`, `:data`, `:extension` (sidecar APK: Android
  application package, built with Javet),
  `:feature:{about,dashboard,editor,home,log,override,profiles,proxy,settings,substore}`,
  `:runtime:{api,client,service}`, plus build infrastructure `buildSrc` (Kotlin DSL
  (domain-specific language) convention plugins `flycat-android-library`/`flycat-compose-library`,
  `BuildApkPublishTask` 产物自检+`.apk.json` sidecar 发布, `BuildSoPayloadTask` so 原地 XZ 压缩).
- **No `module.yaml` / `project.yaml` / `product.properties`** (Kotlin Toolchain layout was retired):
  - Per-module build config lives in each module's `build.gradle.kts`.
  - Product/version/ABI metadata lives in root `gradle.properties` (`project.version.name`,
    `project.version.code`, `android.*`, `abi.*.list`, `asset.*`).
  - CI-only flags (`update.*`, `build.*`, `mmkv.line`) are passed with `-P`.
  - MMKV (mmap-based key-value store) versions come from `gradle/libs.versions.toml`
    (`mmkv32`/`mmkv64`).
  - Dependency versions come from `gradle/libs.versions.toml` (`libs.*` accessors).
- **Dependency spine (verify with `implementation(project(...))`, not filenames):**
  - Leaf: `:locale` → `:core` → (`:ui` | `:runtime:api` | `:data`)
  - `:runtime:{client,service}` → `:core` + `:runtime:api` (they do **not** depend on `:data`)
  - `:feature:*` → only `:core` / `:locale` / `:ui` (a few also `:runtime:api`). They do **not**
    depend on `:data` or `:runtime:service`. Features are independent of each other.
  - `:app` assembles everything and is the only place that wires concrete impls.
- **Contract DI (dependency injection) is the real coupling.** Features talk to data/runtime through
  interfaces in `core/src/core/contract/` (`*Repository`, `*Reader`, `*Controller`, …).
  Implementations live in `:data` / `:runtime:service` and are bound with Koin in `app/src/di/`
  (`AppModule.kt`, `CoreDiModules.kt`). Adding a feature capability means: new contract in `:core` →
  impl in `:data`/`:runtime:service` → Koin binding in `:app` → consume from `:feature:*`.
  Do not push `:data` deps into a feature module.
- **UI stack is Compose + MIUIX (Xiaomi's Compose UI library)/Haze; navigation is Decompose**
  (`ui/.../navigation/Route` + `Navigator`), not androidx.navigation. DI is Koin.
  Deep links: `flycat://…`, plus `clash://install-config` / `clashmeta://install-config`.
- `lib/mihomo/mihomo/` is a **cloned kernel checkout, gitignored** — never edit it directly
  (unless the task is developing patches; direct edits are for local debugging and must be carried
  into patches before finishing); edit patches instead.
- Room3 schemas are exported and committed under `data/schemas/` (`room3 { schemaDirectory(...) }`).
  Changing `TrafficDatabase` entities requires a migration + schema bump.

## Related projects (local sibling checkouts)

Kernel binaries ship from a separate builder repo and are produced from upstream mihomo plus two
forks. Local checkouts (Windows):

- **Kernel-Builder** — `D:\firefly\Documents\Github\LM-Firefly\Kernel-Builder` ·
  <https://github.com/LM-Firefly/Kernel-Builder> (branch `Moe`). Independently builds and publishes
  the `alpha`/`meta`/`smart`/`ebpf` kernel channels into the fixed `kernel` Release; the app pulls
  `kernel-index*.json` from it (`KernelManager.INDEX_URL` in `core/src/core/kernel/KernelManager.kt`).
  It consumes FlyCat's native build template (`kernel-builder.json` → `LM-Firefly/FlyCat@Moes`) and
  keeps patch copies under `patches/{common,smart,ebpf}` mirroring this repo's
  `.github/patches/mihomo/` (here the variant dirs only override `0002`); keep both sides in sync
  when editing patches.
- **mihomo (upstream)** — `D:\firefly\Documents\Github\MetaCubeX\mihomo` ·
  <https://github.com/MetaCubeX/mihomo/tree/Alpha>. Source for the Kernel-Builder `alpha` channel
  and `sync-kernel.sh alpha`; the `meta` channel / `sync-kernel.sh meta` use branch `Meta`.
- **mihomo-smart-branch (vernesong fork)** — `D:\firefly\Documents\Github\vernesong\mihomo` ·
  <https://github.com/vernesong/mihomo> (branch `Alpha`). Source for the Kernel-Builder `smart`
  channel and `sync-kernel.sh smart` (local builds get the `-Smart` version suffix); patch overrides
  live in `.github/patches/mihomo/smart/` / `patches/smart/`.
- **mihomo-ebpf-branch (liuran001 fork)** — `D:\firefly\Documents\Github\liuran001\mihomo` ·
  <https://github.com/liuran001/mihomo> (branch `Alpha`). Source for the Kernel-Builder `ebpf`
  channel (`with_ebpf` build tag; **arm64-v8a/x86_64 only**) and the `ebpf/` patch set;
  `sync-kernel.sh` has no ebpf option.
- **miuix (upstream Compose UI library)** — `D:\firefly\Documents\Github\YuKongA\miuix` ·
  <https://github.com/compose-miuix-ui/miuix>. Source of the `top.yukonga.miuix.kmp:*` dependencies
  (version `miuix` in `gradle/libs.versions.toml`); check glass/blur/material behaviour and API
  semantics in `miuix-glass`/`miuix-blur`/`miuix-material` here instead of guessing from call sites.

## Build order (required)

A clean checkout cannot build the APK until native artifacts exist. `docs/README.md` also states the
project uses no git submodules — fetch the kernel and generate assets first.

1. Toolchain: **OpenJDK 26**, Android SDK 37 (compileSdk 37, **minSdk 33**, build-tools 37.0.0),
   **NDK (Android Native Development Kit) 30.0.16248370**, CMake 3.22.1, Go 1.28 (MetaCubeX build),
   **Rust nightly** (floating) + `cargo-ndk`. Gradle provisions the JDK (Java Development Kit) via
   the foojay toolchain resolver.
2. `local.properties`: `sdk.dir=...` (and `ndk.dir=...` if needed).
3. Fetch kernel: `./scripts/sync-kernel.sh <alpha|meta|smart|concord|clash-rs|meow-rs>` —
   mihomo channels clone into `lib/mihomo/mihomo` and update `kernel.properties`
   (`external.mihomo.*`); `concord`/`clash-rs`/`meow-rs` clone the Rust kernel sources into
   `lib/<runtime>/<runtime>` (`external.<runtime>.*`). Patches under
   `.github/patches/mihomo/*.patch` (or `.github/patches/<runtime>/*.patch`) are applied in
   sorted order. Variant-specific replacements live in `.github/patches/mihomo/{smart,ebpf}/`
   (same filename overrides the default; `sync-kernel.sh` selects by channel argument,
   `go_core.py` by `external.mihomo.suffix`).
4. Build natives + geo: `kotlin scripts/native-build.main.kts --all` (or `--go` / `--rust` /
   `--shell` / `--compat` / `--runtime <id>` / `--geo` / `--clean`). Requires the Kotlin CLI
   `kotlin` on PATH (CI installs it with
   `fwilhe2/setup-kotlin`). Outputs `jniLibs/<abi>/{libmihomo,libcompat,libmihomocore,liboverride}.so`
   (PIE shell, out-of-process bridge, kernel adapter, Rust override compiler),
   `build/generated/core-version.properties`, and `build/generated/assets/geo/*` (bundled into
   every APK).
5. Package the APK with Gradle (see Commands).

## Commands

```bash
# Default local debug (arm64-v8a; MMKV line defaults to 64)
./gradlew :app:assembleDebug

# Release APKs + publish (产物自检 + .apk.json sidecar → output_apk/release/)
./gradlew :app:assembleRelease :app:publishReleaseApks -Pmmkv.line=64

# All ABIs release (armeabi-v7a, arm64-v8a, x86, x86_64 + universal32/universal64 split APKs; one full build per MMKV line)
./gradlew :app:assembleRelease :app:publishReleaseApks -Pbuild.allAbis=true -Pmmkv.line=64   # …then again with -Pmmkv.line=32

# Release + extension APKs (arm64-v8a, x86_64 + universal32/universal64, includes Javet) and the sidecar APK
./gradlew :app:assembleRelease :app:publishReleaseApks -PwithExtension=true -Pmmkv.line=64
./gradlew :extension:assembleRelease :extension:publishReleaseApks
./gradlew assembleReleaseWithExtension   # root task: builds app + extension with the Javet ABI set

# libjavet XZ release assets (build/generated/libjavet/)
./gradlew :extension:compressJavetNative

# Rust tests / lint
cd lib/native/rust && cargo test
cd lib/native/rust && cargo clippy -- -D warnings

# Go tests (kernel adapter + YAML parser)
cd lib/native/go && GOOS=linux GOARCH=amd64 CGO_ENABLED=1 go test ./kernel
cd lib/native/yaml && go test ./...

# KSP (Kotlin Symbol Processing) codegen check (room3, in :data) — :locale has no KSP task anymore (Lyricist strings are committed sources)
./gradlew :data:compileDebugKotlin
```

Windows: `.\gradlew.bat` instead of `./gradlew`. Published APKs land in `output_apk/<buildType>/`
with a `.apk.json` identity sidecar; plain `assemble*` outputs stay under `<module>/build/outputs/apk/`.

There are **no Kotlin/JVM (Java Virtual Machine) unit tests** wired up; don't invent a test task.
Verification is compile + Rust/Go tests + CI (PR workflow builds geo → 4 ABIs → bundle → APK;
CI runs **both** MMKV lines). UI 改动自测走模拟器：
`adb install -r -d app/build/outputs/apk/debug/*x86_64*.apk`，launcher 是
`com.github.lmfirefly.flycat/.MainActivityAlias`，深链 `flycat://…`
（另有 `clash://install-config` / `clashmeta://install-config`）。

## Release / versioning

- `project.version.name` in `gradle.properties` **must equal** the git tag without `v` (the release
  workflow hard-fails otherwise); on mismatch fix `gradle.properties` unless the tag itself is
  wrong — then re-tag.
- `android.jvm` = 26. Keep `gradle/libs.versions.toml` floors (netty, guava, bcprov…) in sync with
  the `resolutionStrategy.eachDependency` pins in the root `build.gradle.kts` (bcprov) and
  `settings.gradle.kts` (netty/guava classpath).
- Release signing: `release.keystore` + `signing.properties` at root (gitignored). Release builds
  XZ-compress non-bootstrap `.so` in place in the packaging pipeline (strip → pack → package),
  regardless of signing config.
- **MMKV: per-ABI flavor builds.**
  - arm64-v8a/x86_64 outputs (and universal64) build against `mmkv64` (2.4.3).
  - armeabi-v7a/x86 outputs (and universal32) build against `mmkv32` (1.3.14, the only line with
    32-bit natives).
  - Split universals replace the old 4-ABI universal: universal32=armeabi-v7a+x86,
    universal64=arm64-v8a+x86_64, each carrying its own line's MMKV.
  - The root build script runs one resolution per line (`-Pmmkv.line=32|64`, default 64) and feeds
    the selected version to all modules via `extra["mmkvVersion"]`.
  - Never mix the two lines inside one APK (no exception — their JNI (Java Native Interface)
    registration signatures are incompatible); rebuild with a single `-Pmmkv.line` instead.
  - `:extension` only emits 64-bit ABIs and publishes only on the mmkv64 pass (an empty mmkv32
    publish is normal).

## Conventions

- **AGPL license header** on every Kotlin source file (see any existing file for the exact block).
  Follow `CONTRIBUTING.md`: use the Project code style from Android Studio/IDEA (IntelliJ IDEA).
- CI targets branches **`Moes` / `Devs`** (PRs). Release is tag `v*`. Website deploys from
  `website/` (Mintlify) via `mint export`.
- `CHANGELOG.md` (Chinese) is kept in sync with `website/update/history.md`.
- Patches under `.github/patches/mihomo/` are numbered `000N-*.patch` and applied in order;
  trailing whitespace in `.patch`/`.diff` files is significant (`.editorconfig`).
- `kernel.properties` records the selected mihomo channel — `sync-kernel.sh` rewrites it; don't
  hand-edit the three `external.mihomo.*` keys it owns.

## Gotchas

- **提交会挂死在 GPG (OpenPGP 签名) 口令上**：本机全局 `commit.gpgsign=true`，非交互 agent 无法弹出口令框。
  让用户自己提交，或经明确授权再加 `--no-gpg-sign`。
- **`Preference.set` 同值不写不发**（`data/src/store/MMKVPreference.kt`）：值等于当前 flow 值时跳过写盘；
  `MutableStateFlow` 同值也去重。要驱动重组必须让**存储的字符串本身**变化——
  `MoeWallpaperImporter.importToLocal` 返回的 `#v=<时间戳>` 后缀就是干这个的，别去掉。
- **壁纸缓存键**（`ui/src/presentation/component/misc/WallpaperCache.kt`）：`wallpaperCacheKey` =
  URI (uniform resource identifier) + 内容版本；固定路径文件被覆盖写后必须变版本（`#v=` 后缀或
  lastModified），否则旧位图常驻。解码按 `coverFitSize` 等比满幅（保持完整画幅）；
  Sketch `Scale.CENTER_CROP` 配异比例 size 会**裁掉画幅**，取景/偏置计算不要用
  `painter.intrinsicSize`，用 `readWallpaperBounds` 的源图宽高（含 EXIF (可交换图像文件格式) 方向修正）。
- **Windows 宿主 PowerShell**：给 `adb shell` 的参数用单引号包整段（`adb shell 'run-as pkg …'`），
  双引号会被宿主吞掉；含中文/引号的 Python 不要内联，写成脚本文件再执行；ffmpeg `-vf` 表达式内
  逗号需 `\,` 转义。
- **Windows 上的原生命令验证放到 WSL 里跑**：本机 rustup/链接器环境不可靠（MSVC `link.exe` 缺失、
  rustup 工具链错乱等），Rust/原生相关的验证统一在 WSL（Arch-Linux，仓库在 `/mnt/d/...`）执行，
  例如 `wsl bash -lc 'cd /mnt/d/firefly/…/FlyCat/lib/native/rust && cargo check'`；
  不要把 Windows 宿主上的工具链报错当成代码问题。
- **`.mimocode/ARCHITECTURE.md` 有陈旧点**（写作时为 0.5.8）：其中「最低 API 26」是错的，以
  `gradle.properties` 的 `android.minSdk=33` 为准。其余分层/DI/导航描述仍可参考。

本文件（AGENTS.md）已纳入版本跟踪（未被 `.gitignore` 忽略），修改随仓库正常提交。
