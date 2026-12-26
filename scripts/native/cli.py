"""Command-line orchestration for native builds."""

from __future__ import annotations

import argparse
import shutil
from pathlib import Path

if __package__ in (None, ""):
    # Direct execution (`python scripts/native/cli.py`) has no package context.
    import sys

    sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
    __package__ = "native"

from .command import command_exists
from .adapter_builder import AdapterBuilder
from .cmake_builder import compat_builder, shell_builder
from .config import NdkTools, ProjectConfig, SystemDetector
from .geo import ResourceDownloader
from .go_core import GoCoreBuilder
from .rust_builder import RustBuilder

MESSAGE = r"""
  _____  _           ____       _
 |  ___)| | _   _   / ___| __ _| |_
 | |_   | || | | | | |    / _ `| __|
 |  _|  | || |_| | | |___| (_| | |_
 | |    | |\_\_/_|  \____|\__,_|\__|
 |_|    \_\\   | |
           |\__| |
           \_____/
""".strip()

# Kernel runtimes: mihomo builds via GoCoreBuilder, the rest via AdapterBuilder (cargo-ndk).
GO_RUNTIME = "mihomo"
RUST_RUNTIMES = ("concord", "clash-rs", "meow-rs")


def parser() -> argparse.ArgumentParser:
    result = argparse.ArgumentParser(description="FlyCat Native Build Tool")
    result.add_argument("--go", action="store_true", help="Build the mihomo core adapter (c-shared Shell ABI v3 library)")
    result.add_argument("--coreexe", action="store_true", help="Compatibility alias of --go")
    result.add_argument("--rust", action="store_true", help="Build Rust config-compiler override library")
    result.add_argument("--shell", action="store_true", help="Build the PIE kernel shell (libmihomo.so)")
    result.add_argument("--compat", action="store_true", help="Build the out-of-process core bridge (libcompat.so)")
    result.add_argument(
        "--runtime",
        choices=(GO_RUNTIME, *RUST_RUNTIMES),
        default=None,
        help="Build one kernel runtime: mihomo (same as --go) or a Rust adapter "
        "(run scripts/sync-kernel.sh <runtime> first for Rust)",
    )
    result.add_argument("--concord", action="store_true", help=argparse.SUPPRESS)  # hidden alias of --runtime concord
    result.add_argument("--geo", action="store_true", help="Download Geo databases and BundleMRS.7z")
    result.add_argument("--clean", action="store_true", help="Clean build outputs")
    result.add_argument("--all", action="store_true", help="Build everything")
    return result


def clean_build_outputs(root: Path) -> None:
    print("[Clean] Removing build outputs...")
    for relative in ("build/native", "build/generated"):
        shutil.rmtree(root / relative, ignore_errors=True)
    for name in ("geoip.metadb.xz", "geosite.dat.xz", "ASN.mmdb.xz"):
        (root / "app/assets" / name).unlink(missing_ok=True)
    for abi in ("armeabi-v7a", "arm64-v8a", "x86", "x86_64"):
        # libloader.so: legacy :pack loader artifact purge
        for name in (
            "libmihomo.so",
            "libmihomocore.so",
            "libpreview.so",
            "libcompat.so",
            "libconcord.so",
            "liboverride.so",
            "libloader.so",
            "libc++_shared.so",
            "core-version.properties",
        ):
            (root / "jniLibs" / abi / name).unlink(missing_ok=True)
    (root / "build/generated/core-version.properties").unlink(missing_ok=True)
    print("[Clean] Done")


def main(argv: list[str] | None = None) -> int:
    args = parser().parse_args(argv)
    root = Path(__file__).resolve().parents[2]
    if args.clean:
        clean_build_outputs(root)
        return 0

    print(MESSAGE)
    print("=== FlyCat Native Build Tool ===")
    print(f"OS: {SystemDetector.os_name()}, Host: {SystemDetector.host_tag()}")
    config = ProjectConfig(root)
    # --concord is a hidden alias for --runtime concord (kept for older invocations).
    runtime = args.runtime or ("concord" if args.concord else None)
    explicit = any((args.go, args.coreexe, args.rust, args.shell, args.compat, runtime, args.geo, args.all))
    build_go = not explicit or args.all or args.go or args.coreexe or runtime == GO_RUNTIME
    build_rust = not explicit or args.all or args.rust
    build_shell = build_go or args.all or args.shell
    build_compat = not explicit or args.all or args.compat
    # --all stays go + rust + shell + compat + geo; adapters only build on an explicit --runtime.
    build_adapter = runtime in RUST_RUNTIMES
    download_geo = not explicit or args.all or args.geo
    needs_ndk = build_go or build_adapter or build_shell or build_compat
    ndk_tools = NdkTools(config) if needs_ndk else None
    if ndk_tools:
        print(f"NDK: {ndk_tools.ndk_dir}")
    print(f"Go: {'OK' if command_exists('go') else 'NOT FOUND'}")
    print(f"Rust: {'OK' if command_exists('cargo') else 'NOT FOUND'}")
    print("XZ: Python standard library lzma")

    if build_go:
        GoCoreBuilder(config, ndk_tools).build_all()
    if build_shell:
        shell_builder(config, ndk_tools).build_all()
    if build_compat:
        compat_builder(config, ndk_tools).build_all()
    if build_rust:
        RustBuilder(config).build_all()
    if build_adapter:
        AdapterBuilder(config, ndk_tools, runtime).build_all()
    if download_geo:
        ResourceDownloader(config).download_geo_files()
    print("=== Build Complete ===")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
