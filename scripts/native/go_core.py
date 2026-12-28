"""Mihomo Go 共享内核构建器。"""

from __future__ import annotations

import json
import shutil
from pathlib import Path

from .command import command_failure, execute_command
from .config import NdkTools, ProjectConfig, configured_abis
from .version import CoreVersionStamp, resolve_core_version_stamp, write_core_version_stamp


class GoCoreBuilder:
    ABI_TO_GO_ARCH = {
        "armeabi-v7a": "arm",
        "arm64-v8a": "arm64",
        "x86": "386",
        "x86_64": "amd64",
    }
    OUTPUT_LIBRARY_NAME = "libmihomocore.so"
    ANDROID_PACKED_RELOCATIONS_LDFLAG = "-extldflags=-Wl,--pack-dyn-relocs=android"

    def __init__(self, config: ProjectConfig, ndk_tools: NdkTools):
        self.config = config
        self.ndk_tools = ndk_tools
        self.root = config.project_root
        self.source_dir = self.root / "lib/native/go"
        self.output_dir = self.root / "build/native/go-core"
        self.app_jni_root = self.root / "jniLibs"
        self.mihomo_dir = self.root / "lib/mihomo/mihomo"
        self.kernel_patch_dir = self.root / ".github/patches/mihomo"
        self.toolchain_patch_dir = self.root / ".github/patches/go"
        self.toolchain_overlay: Path | None = None
        self.build_tags = config.get_csv("golang.buildTags", "cmfa")
        self.build_flags = config.get_csv("golang.buildFlags", "-trimpath")
        self.package_name = config.get_string("golang.packageName", "cfa/kernel")
        self.core_version_stamp: CoreVersionStamp | None = None

    def build_all(self) -> None:
        if not self.source_dir.exists():
            raise RuntimeError(f"[GoCore] Source directory not found: {self.source_dir}")
        self.apply_kernel_patches()
        self.toolchain_overlay = self.prepare_toolchain_overlay()
        self.core_version_stamp = resolve_core_version_stamp(self.config, self.root)
        abis = configured_abis(self.config)
        write_core_version_stamp(self.core_version_stamp, abis, self.root)
        print(f"[GoCore] Building kernel adapter ({self.OUTPUT_LIBRARY_NAME}) for ABIs: {', '.join(abis)}")
        for abi in abis:
            self.build_for_abi(abi)

    def apply_kernel_patches(self) -> None:
        if not self.kernel_patch_dir.is_dir() or not (self.mihomo_dir / ".git").exists():
            return
        patches = sorted(self.kernel_patch_dir.glob("*.patch"))
        if not patches:
            return
        suffix = self.config.get_string("external.mihomo.suffix", "").strip().lower()
        variant = (
            "ebpf" if "ebpf" in suffix
            else "smart" if "smart" in suffix
            else "meta" if "meta" in suffix
            else ""
        )
        variant_dir = self.kernel_patch_dir / variant if variant else None
        print(
            f"[GoCore] Applying {len(patches)} mihomo kernel patch(es)"
            + (f" (variant={variant})" if variant else "")
        )
        for patch in patches:
            effective = patch
            if variant_dir is not None and variant_dir.is_dir():
                override = variant_dir / patch.name
                if override.is_file():
                    effective = override
            already_applied = execute_command(
                ["git", "apply", "--reverse", "--check", "--ignore-whitespace", str(effective)],
                working_dir=self.mihomo_dir,
                print_stdout=False,
                print_stderr=False,
                stderr_is_error=False,
            ).success
            if already_applied:
                print(f"[GoCore]   already applied: {effective.name}")
                continue
            result = execute_command(
                ["git", "apply", "--ignore-whitespace", str(effective)],
                working_dir=self.mihomo_dir,
                stdout_prefix="[patch]",
                stderr_prefix="[patch]",
                stderr_is_error=False,
            )
            if not result.success:
                raise RuntimeError(f"Failed to apply kernel patch {effective.name}: {command_failure(result)}")
            print(f"[GoCore]   applied: {effective.name}")

    def prepare_toolchain_overlay(self) -> Path | None:
        """Patch the Go toolchain runtime via a build overlay.

        .github/patches/go holds toolchain patches (vDSO vgetrandom 4KiB-straddle
        workaround and fallback) that must apply to every kernel build. Each patch is
        applied to a copy of the toolchain source under build/generated/go-overlay
        and wired in with `go build -overlay`, so GOROOT itself stays untouched and a
        drifted toolchain fails loudly instead of silently skipping the fix.
        """
        if not self.toolchain_patch_dir.is_dir():
            return None
        patches = sorted(self.toolchain_patch_dir.glob("*.patch"))
        if not patches:
            return None
        env_result = execute_command(
            ["go", "env", "GOROOT"],
            print_stdout=False,
            print_stderr=False,
        )
        if not env_result.success or not env_result.output.strip():
            raise RuntimeError(f"[GoCore] Failed to resolve GOROOT: {command_failure(env_result)}")
        goroot = Path(env_result.output.strip().splitlines()[-1].strip())
        overlay_dir = self.root / "build/generated/go-overlay"
        if overlay_dir.exists():
            shutil.rmtree(overlay_dir)
        targets: list[Path] = []
        for patch in patches:
            for line in patch.read_text(encoding="utf-8").splitlines():
                if line.startswith("--- a/"):
                    rel = Path(line[len("--- a/"):].strip())
                    if rel not in targets:
                        targets.append(rel)
        if not targets:
            raise RuntimeError(f"[GoCore] No toolchain files found in {patches}")
        for rel in targets:
            source = goroot / rel
            if not source.is_file():
                raise RuntimeError(f"[GoCore] Toolchain file not found: {source}")
            destination = overlay_dir / rel
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(source, destination)
        # git apply 会静默 "Skips" 位于其 CWD 之外（仍在工作树内）的补丁路径并以 0 退出
        # （overlay 深埋在 build/generated/ 下，于是修复被无声丢弃且无任何报错）：
        # 改从仓库根目录用 --directory 应用，然后断言每个补丁确实改动了其目标文件。
        overlay_rel = overlay_dir.relative_to(self.root).as_posix()
        for patch in patches:
            patch_text = patch.read_text(encoding="utf-8")
            patch_targets = [
                Path(line[len("--- a/"):].strip())
                for line in patch_text.splitlines()
                if line.startswith("--- a/")
            ]
            before = {rel: (overlay_dir / rel).read_bytes() for rel in patch_targets}
            check = execute_command(
                ["git", "-c", "core.autocrlf=false", "apply", "-p1", "--check", f"--directory={overlay_rel}", str(patch)],
                working_dir=self.root,
                print_stdout=False,
                print_stderr=False,
                stderr_is_error=False,
            )
            if not check.success:
                raise RuntimeError(
                    f"Go toolchain patch {patch.name} does not apply (toolchain drift?): {command_failure(check)}"
                )
            result = execute_command(
                ["git", "-c", "core.autocrlf=false", "apply", "-p1", f"--directory={overlay_rel}", str(patch)],
                working_dir=self.root,
                stdout_prefix="[patch]",
                stderr_prefix="[patch]",
                stderr_is_error=False,
            )
            if not result.success:
                raise RuntimeError(f"Failed to apply toolchain patch {patch.name}: {command_failure(result)}")
            if all((overlay_dir / rel).read_bytes() == before[rel] for rel in patch_targets):
                raise RuntimeError(f"Toolchain patch {patch.name} was silently skipped: no target file changed")
            print(f"[GoCore]   applied toolchain patch: {patch.name}")
        overlay_file = overlay_dir / "overlay.json"
        overlay_file.write_text(
            json.dumps(
                {
                    "Replace": {
                        (goroot / rel).as_posix(): (overlay_dir / rel).as_posix()
                        for rel in targets
                    }
                },
                indent=2,
            )
            + "\n",
            encoding="utf-8",
        )
        print(f"[GoCore] Toolchain overlay: {overlay_file}")
        return overlay_file

    def build_for_abi(self, abi: str) -> None:
        arch = self.ABI_TO_GO_ARCH.get(abi)
        if not arch:
            raise RuntimeError(f"[GoCore] Unsupported ABI: {abi}")
        print(f"[building] Building for {abi} (Go shared core, arch: {arch})...")
        output_file = self.output_dir / abi / self.OUTPUT_LIBRARY_NAME
        output_file.parent.mkdir(parents=True, exist_ok=True)
        flags = self.merge_core_ldflags(self.build_flags, self.core_version_stamp)
        command = ["go", "build", "-buildmode", "c-shared", *flags]
        if self.toolchain_overlay is not None:
            command.extend(["-overlay", str(self.toolchain_overlay)])
        if self.build_tags:
            command.extend(["-tags", ",".join(self.build_tags)])
        command.extend(["-o", str(output_file), self.package_name])
        environment = {
                "CGO_ENABLED": "1",
                "GOOS": "android",
                "GOARCH": arch,
                "CC": str(self.ndk_tools.get_clang_path(abi)),
                "GOCACHE": str(self.root / "build/go-cache"),
            }
        if abi == "armeabi-v7a":
            environment["GOARM"] = "7"
        result = execute_command(
            command,
            working_dir=self.source_dir,
            environment=environment,
            stdout_prefix=f"[building][{abi}]",
            stderr_prefix=f"[building][{abi}]",
            stderr_is_error=False,
        )
        if not result.success or not output_file.is_file():
            raise RuntimeError(f"[GoCore] Failed to build {abi}: {command_failure(result)}")
        destination = self.app_jni_root / abi / self.OUTPUT_LIBRARY_NAME
        destination.parent.mkdir(parents=True, exist_ok=True)
        destination.write_bytes(output_file.read_bytes())
        print(f"[GoCore] Copied to {destination}")

    @classmethod
    def merge_core_ldflags(cls, base_flags: list[str], stamp: CoreVersionStamp | None) -> list[str]:
        additions = [cls.ANDROID_PACKED_RELOCATIONS_LDFLAG]
        if stamp and stamp.commit != "unknown":
            additions.extend([
                f"-X github.com/metacubex/mihomo/constant.Version={stamp.display_version.lower()}",
                f"-X github.com/metacubex/mihomo/constant.BuildTime={stamp.build_time}",
            ])
        inject = " ".join(additions)
        flags = list(base_flags)
        try:
            index = flags.index("-ldflags")
        except ValueError:
            flags.extend(["-ldflags", f"-s -w {inject}"])
        else:
            if index + 1 < len(flags):
                flags[index + 1] = f"{flags[index + 1].strip()} {inject}"
            else:
                flags.insert(index + 1, f"-s -w {inject}")
        return flags
