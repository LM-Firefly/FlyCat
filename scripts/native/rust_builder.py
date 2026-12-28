"""Rust Android 共享库构建器：将 staticlib 归档链接进 Go c-shared 的 liboverride.so。"""

from __future__ import annotations

import shutil

from .command import command_failure, execute_command
from .config import NdkTools, ProjectConfig, configured_abis

# ABI → (cargo/rustc 目标三元组, Go GOARCH)。对每个 ABI（而不仅是 arm64），
# Rust 静态归档与 Go c-shared 链接必须在架构上一致。
ABI_TO_RUST_TARGET = {
    "arm64-v8a": ("aarch64-linux-android", "arm64"),
    "armeabi-v7a": ("armv7-linux-androideabi", "arm"),
    "x86": ("i686-linux-android", "386"),
    "x86_64": ("x86_64-linux-android", "amd64"),
}


class RustBuilder:
    """构建 liboverride.so：cargo-ndk staticlib + Go YAML 解析器 c-shared 链接。"""

    def __init__(self, config: ProjectConfig, ndk_tools: NdkTools):
        self.config = config
        self.root = config.project_root
        self.ndk_tools = ndk_tools
        self.source_dir = self.root / "lib/native/rust"
        self.yaml_dir = self.root / "lib/native/yaml"
        self.output_dir = self.root / "build/native/rust"

    def build_all(self) -> None:
        cargo_file = self.source_dir / "Cargo.toml"
        if not cargo_file.is_file():
            raise RuntimeError(f"[Rust] Source directory not ready: missing {cargo_file}")
        go_mod = self.yaml_dir / "go.mod"
        if not go_mod.is_file():
            raise RuntimeError(f"[Rust] Go YAML module not ready: missing {go_mod}")
        abis = configured_abis(self.config)
        print(f"[Rust] Building liboverride.so from {self.source_dir}")
        print(f"[Rust] NDK: {self.ndk_tools.ndk_dir}")
        print(f"[Rust] Building for ABIs: {', '.join(abis)}")
        for abi in abis:
            self.build_for_abi(abi)

    def build_for_abi(self, abi: str) -> None:
        target = ABI_TO_RUST_TARGET.get(abi)
        if not target:
            raise RuntimeError(f"[Rust] Unsupported ABI: {abi}")
        rust_triple, goarch = target
        ndk_dir = str(self.ndk_tools.ndk_dir)
        print(f"[building] Building for {abi} (Rust staticlib)...")
        # 与 .github/workflows/reusable-build-native-abi.yml 的 Setup Rust (nightly) 保持一致。
        result = execute_command(
            [
                "cargo", "ndk", "-t", abi, "rustc", "--release", "--lib",
                "--crate-type", "staticlib", "--target-dir", str(self.source_dir / "target"),
            ],
            working_dir=self.source_dir,
            environment={
                "RUSTUP_TOOLCHAIN": "nightly",
                "RUSTFLAGS": "-Cpanic=unwind",
                "ANDROID_NDK_HOME": ndk_dir,
                "ANDROID_NDK_ROOT": ndk_dir,
                "NDK_HOME": ndk_dir,
            },
            stdout_prefix=f"[building][{abi}]",
            stderr_prefix=f"[building][{abi}]",
            stderr_is_error=False,
        )
        if not result.success:
            raise RuntimeError(f"[building] Failed to build {abi} (Rust): {command_failure(result)}")

        # Android 支持 Go c-shared 但不支持 c-archive。让 Go 完成最终链接，
        # 并保留 Rust 的 JNI 入口点（Go 代码中没有调用它们的地方）。
        archive = self.source_dir / "target" / rust_triple / "release" / "liboverride.a"
        if not archive.is_file():
            raise RuntimeError(f"[Rust] Static archive not found: {archive}")
        exports = self.source_dir / "override.map"
        link_flags = (
            "-Wl,-soname,liboverride.so,-z,nodelete,-z,defs,--gc-sections "
            f'-Wl,--whole-archive "{archive.as_posix()}" -Wl,--no-whole-archive '
            f'"-Wl,--version-script={exports.as_posix()}" -lm -llog -ldl'
        )
        source_lib = self.output_dir / abi / "liboverride.so"
        source_lib.parent.mkdir(parents=True, exist_ok=True)
        # Go 的构建缓存不会跟踪外部 Rust 归档的变更。
        source_lib.unlink(missing_ok=True)
        print(f"[building] Linking liboverride.so for {abi} (Go c-shared)...")
        result = execute_command(
            [
                "go", "build", "-trimpath", "-mod=readonly", "-buildmode=c-shared",
                "-ldflags", f"-s -w '-extldflags={link_flags}'",
                "-o", str(source_lib), "./cmd/yaml",
            ],
            working_dir=self.yaml_dir,
            environment={
                "CGO_ENABLED": "1",
                "GOOS": "android",
                "GOARCH": goarch,
                "CC": str(self.ndk_tools.get_clang_path(abi)),
                "GOCACHE": str(self.root / "build/go-cache"),
                "ANDROID_NDK_HOME": ndk_dir,
            },
            stderr_is_error=False,
        )
        if not result.success:
            raise RuntimeError(f"[Rust] Failed to link liboverride.so: {command_failure(result)}")
        destination = self.root / "jniLibs" / abi / "liboverride.so"
        destination.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source_lib, destination)
        # 早期单库 YAML 构建留下的陈旧产物不得随包发布。
        destination.with_name("libprofileyaml.so").unlink(missing_ok=True)
        print(f"[Rust] Copied to {destination}")
