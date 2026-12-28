"""通用 Rust 内核适配器构建器（Shell ABI v3，产出 libmihomocore.so）。"""

from __future__ import annotations

import datetime
import json

from .command import execute_command
from .config import NdkTools, ProjectConfig, SystemDetector, configured_abis

ABI_TO_CLANG_TARGET = {
    "arm64-v8a": "aarch64-linux-android",
    "armeabi-v7a": "armv7a-linux-androideabi",
    "x86": "i686-linux-android",
    "x86_64": "x86_64-linux-android",
}

# 用于目标专属 cc-rs 环境变量的 Rust target triple。
ABI_TO_RUST_TARGET = {
    "arm64-v8a": "aarch64-linux-android",
    "armeabi-v7a": "armv7-linux-androideabi",
    "x86": "i686-linux-android",
    "x86_64": "x86_64-linux-android",
}

# 静态链接 C++ 运行时（对应 YumeBox android/kernel/adapters/adapter_core.py），
# 使 adapter 在 dlopen 时永远不需要 libc++_shared.so。
RUST_ADAPTER_LINK_FLAGS = (
    "-C link-arg=-Wl,-z,max-page-size=16384 "
    "-C link-arg=-Wl,-soname,libmihomocore.so "
    "-C link-arg=-Wl,--no-undefined "
    "-C link-arg=-lc++abi "
    "-C link-arg=-Wl,--exclude-libs,libc++_static.a "
    "-C link-arg=-Wl,--exclude-libs,libc++abi.a"
)

# 各 Rust runtime id 对应的内核源码检出目录，相对项目根目录。
RUNTIME_SOURCE_DIRS = {
    "concord": "lib/concord/concord",
    "clash-rs": "lib/clash-rs/clash-rs",
    "meow-rs": "lib/meow-rs/meow-rs",
}


class AdapterBuilder:
    """Builds one Rust runtime adapter (cdylib `mihomocore`) and stages libmihomocore.so."""

    OUTPUT_LIBRARY_NAME = "libmihomocore.so"

    def __init__(self, config: ProjectConfig, ndk_tools: NdkTools, runtime: str):
        if runtime not in RUNTIME_SOURCE_DIRS:
            raise ValueError(
                f"Unsupported Rust runtime: {runtime}; expected one of {', '.join(sorted(RUNTIME_SOURCE_DIRS))}"
            )
        self.config = config
        self.root = config.project_root
        self.ndk = ndk_tools
        self.runtime = runtime
        self.adapter_dir = self.root / "lib" / "native" / "adapters" / runtime
        self.source_dir = self.root / config.get_string(
            f"external.{runtime}.dir", RUNTIME_SOURCE_DIRS[runtime]
        )
        self.output_dir = self.root / "build" / "native" / "adapters" / runtime
        self.jni_root = self.root / "jniLibs"
        self.stamp_file = self.root / "build/generated/core-version.properties"

    def build_all(self) -> None:
        if not self.adapter_dir.is_dir():
            raise RuntimeError(f"[{self.runtime}] Adapter directory not found: {self.adapter_dir}")
        if not self.source_dir.is_dir():
            raise RuntimeError(
                f"[{self.runtime}] Source directory not found: {self.source_dir}; "
                f"run scripts/sync-kernel.sh {self.runtime} first"
            )
        self.apply_kernel_patches()
        abis = configured_abis(self.config)
        min_sdk = self.ndk.get_min_android_api()
        commit = self._resolve_commit()
        self._write_core_version_stamp(commit, abis)
        print(f"[{self.runtime}] Building adapter {self.adapter_dir} ({self.OUTPUT_LIBRARY_NAME})")
        print(f"[{self.runtime}] Kernel source: {self.source_dir}")
        print(f"[{self.runtime}] Building for ABIs: {', '.join(abis)} (minSdk={min_sdk})")
        for abi in abis:
            self._build_for_abi(abi, min_sdk)

    def apply_kernel_patches(self) -> None:
        """Apply .github/patches/<runtime> to the kernel checkout (idempotent, like GoCore)."""
        patch_dir = self.root / ".github" / "patches" / self.runtime
        if not patch_dir.is_dir() or not (self.source_dir / ".git").exists():
            return
        patches = sorted(patch_dir.glob("*.patch"))
        if not patches:
            return
        print(f"[{self.runtime}] Applying {len(patches)} kernel patch(es)")
        for patch in patches:
            already_applied = execute_command(
                ["git", "apply", "--reverse", "--check", "--ignore-whitespace", str(patch)],
                working_dir=self.source_dir,
                print_stdout=False,
                print_stderr=False,
                stderr_is_error=False,
            ).success
            if already_applied:
                print(f"[{self.runtime}]   already applied: {patch.name}")
                continue
            result = execute_command(
                ["git", "apply", "--ignore-whitespace", str(patch)],
                working_dir=self.source_dir,
                stdout_prefix="[patch]",
                stderr_prefix="[patch]",
                stderr_is_error=False,
            )
            if not result.success:
                raise RuntimeError(
                    f"Failed to apply kernel patch {patch.name}: {result.error or result.output}"
                )
            print(f"[{self.runtime}]   applied: {patch.name}")

    def _resolve_commit(self) -> str:
        result = execute_command(
            ["git", "-C", str(self.source_dir), "rev-parse", "--short=8", "HEAD"],
            print_stdout=False,
            print_stderr=False,
            stderr_is_error=False,
        )
        if not result.success:
            return "00000000"
        return result.output.strip() or "00000000"

    def _write_core_version_stamp(self, commit: str, abis: list[str]) -> None:
        stamp_time = datetime.datetime.now(datetime.timezone.utc).strftime("%Y%m%d%H%M")
        text = (
            f"# Generated by scripts/native-build.main.kts (--runtime {self.runtime}) - do not edit.\n"
            f"core.branch={self.runtime}\n"
            f"core.commit={commit}\n"
            f"core.displayVersion={self.runtime}-{commit}\n"
            f"core.gitVersion={self.runtime}_{commit}_{stamp_time}\n"
            f"core.buildTime={stamp_time}\n"
        )
        self.stamp_file.parent.mkdir(parents=True, exist_ok=True)
        self.stamp_file.write_text(text, encoding="utf-8")
        for abi in abis:
            abi_stamp = self.jni_root / abi / "core-version.properties"
            abi_stamp.parent.mkdir(parents=True, exist_ok=True)
            abi_stamp.write_text(text, encoding="utf-8")
        print(f"[{self.runtime}] Wrote {self.stamp_file}")

    def _build_for_abi(self, abi: str, min_sdk: int) -> None:
        clang_target = ABI_TO_CLANG_TARGET.get(abi)
        if not clang_target:
            raise RuntimeError(f"[{self.runtime}] Unsupported ABI: {abi}")
        rust_target = ABI_TO_RUST_TARGET[abi].replace("-", "_").replace(".", "_")
        toolchain = self.ndk.ndk_dir / "toolchains" / "llvm" / "prebuilt" / SystemDetector.host_tag()
        print(f"[building] Building for {abi} ({self.runtime} adapter)...")
        # NDK 的 cdefs.h 拒绝无 API 级别的 target triple，bindgen 需显式版本化。
        # cargo-ndk 也会导出目标专属 BINDGEN_EXTRA_CLANG_ARGS_* 且优先于无后缀键，
        # 因此用 cargo 配置文件的 force 覆盖（[env] 的 force=true 才能压过父进程环境）。
        bindgen_args = (
            f"--target={clang_target}{min_sdk} --sysroot={toolchain}/sysroot "
            f"-D__ANDROID_API__={min_sdk} -D__ANDROID_MIN_SDK_VERSION__={min_sdk}"
        )
        cargo_config = self.output_dir / f"cargo-config-{abi}.toml"
        cargo_config.parent.mkdir(parents=True, exist_ok=True)
        cargo_config.write_text(
            "[env]\n"
            f"BINDGEN_EXTRA_CLANG_ARGS_{rust_target} = {{ value = {json.dumps(bindgen_args)}, force = true }}\n",
            encoding="utf-8",
        )
        environment = {
            "ANDROID_NDK_HOME": str(self.ndk.ndk_dir),
            "CMAKE_GENERATOR": "Ninja",
            "BORING_BSSL_RUST_CPPLIB": "c++_static",
            f"CXXSTDLIB_{rust_target}": "c++_static",
            "RUSTFLAGS": RUST_ADAPTER_LINK_FLAGS,
        }
        libclang_dir = self.ndk.get_libclang_dir()
        if libclang_dir is not None:
            environment["LIBCLANG_PATH"] = str(libclang_dir)
        result = execute_command(
            [
                "cargo", "ndk",
                "-t", abi,
                "-P", str(min_sdk),
                "-o", str(self.output_dir),
                "--config", str(cargo_config),
                "build", "--release",
            ],
            working_dir=self.adapter_dir,
            environment=environment,
            stdout_prefix=f"[building][{abi}]",
            stderr_prefix=f"[building][{abi}]",
            stderr_is_error=False,
        )
        if not result.success:
            reason = (result.error or result.output).strip()
            raise RuntimeError(f"[building] Failed to build {abi} ({self.runtime} adapter): {reason}")
        # [lib] name = "mihomocore" -> cargo-ndk 按 ABI 暂存 libmihomocore.so。
        source_lib = self.output_dir / abi / self.OUTPUT_LIBRARY_NAME
        if not source_lib.is_file():
            raise RuntimeError(f"[building] Output library not found: {source_lib}")
        destination = self.jni_root / abi / self.OUTPUT_LIBRARY_NAME
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(source_lib.read_bytes())
        print(f"[{self.runtime}] Copied to {destination}")
