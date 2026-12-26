# Kernel Patches

Patch sets are layered per runtime. Each directory's `*.patch` files are applied in sorted
order with `git apply` (idempotent via `git apply --reverse --check`):

- `mihomo/`: Patches for every mihomo channel (`alpha`, `meta`, `smart`, `ebpf`), applied by
  `scripts/sync-kernel.sh` and `scripts/native/go_core.py`.
  - `mihomo/smart/`, `mihomo/ebpf/`: variant overrides — a file here replaces the top-level
    patch of the same name for that channel (selected via `external.mihomo.suffix`).
- `concord/`, `clash-rs/`, `meow-rs/`: Runtime-specific patches for the Rust kernel sources
  under `lib/<runtime>/<runtime>`, applied by `scripts/sync-kernel.sh` and
  `scripts/native/adapter_builder.py`.

Keep patches small and idempotent against `git apply --reverse --check`.
