#!/usr/bin/env python3
"""在构建 Concord 前修复 boring-sys 的 ``ErrLib`` 别名。

``boring-sys`` 会向生成的 bindings 追加 ``pub use <enum> as ErrLib;``：
它先找 ``ERR_LIB_SSL:``（无空格），失败则回退 ``_bindgen_ty_1``；而 bindgen
实际写出的是带空格的 ``ERR_LIB_SSL : _bindgen_ty_N``，且 ``N`` 取决于之前
生成的匿名条目数量——某些 Android ABI 上回退名指向不存在的类型，导致 crate
报 E0432。

在 ``cargo fetch`` 之后（registry 源码已解包）、Concord 构建之前运行。
本脚本幂等。
"""

from __future__ import annotations

import os
import sys
from pathlib import Path

OLD = ".split_once(\"ERR_LIB_SSL:\")"
NEW = (
    ".split_once(\"ERR_LIB_SSL\")"
    "\n        .and_then(|(_, def)| def.split_once(':'))"
)


def cargo_registry_sources() -> Path:
    cargo_home = os.environ.get("CARGO_HOME")
    root = Path(cargo_home) if cargo_home else Path.home() / ".cargo"
    return root / "registry" / "src"


def main() -> int:
    sources = cargo_registry_sources()
    candidates = sorted(sources.glob("*/boring-sys-*/build/main.rs"))
    if not candidates:
        print(f"boring-sys source not found under {sources}", file=sys.stderr)
        return 1
    for path in candidates:
        text = path.read_text(encoding="utf-8")
        if NEW in text:
            print(f"Already patched: {path}")
            continue
        if OLD not in text:
            print(f"Unexpected boring-sys build script (no match): {path}", file=sys.stderr)
            return 1
        path.write_text(text.replace(OLD, NEW, 1), encoding="utf-8")
        print(f"Patched: {path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
