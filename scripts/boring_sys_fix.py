#!/usr/bin/env python3
"""Repair boring-sys's ``ErrLib`` alias before building Concord.

``boring-sys`` appends ``pub use <enum> as ErrLib;`` to its generated bindings.
It looks for ``ERR_LIB_SSL:`` (no space) and falls back to ``_bindgen_ty_1``.
bindgen writes ``ERR_LIB_SSL : _bindgen_ty_N`` with a space, and ``N`` depends on
how many anonymous items were generated before it - so on some Android ABIs the
fallback names a type that does not exist and the crate fails with E0432.

Run it after ``cargo fetch`` (the registry source must be unpacked) and before
the Concord build. It is idempotent.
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
