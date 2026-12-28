# Kernel Patches

Patch sets are layered per runtime. Each directory's `[0-9]*-*.patch` files are applied in
sorted order with `git apply --ignore-whitespace`:

- `mihomo/`: Patches for the mihomo kernel source (all mihomo channels — `alpha`, `meta`,
  `smart`; there is no `ebpf` sync channel), applied by `scripts/sync-kernel.sh` when the
  source is fetched (fails if a patch is already applied) and re-applied at build time by
  `scripts/native/go_core.py`, which is idempotent via `git apply --reverse --check`.
  - `mihomo/smart/`, `mihomo/ebpf/`: variant overrides — a file here replaces the top-level
    patch of the same name for that channel. `sync-kernel.sh` picks the variant from the
    channel argument (`smart`); `go_core.py` picks it from `external.mihomo.suffix` in
    `kernel.properties` (this is the only path that can select the `ebpf` variant).
- `concord/`, `clash-rs/`, `meow-rs/`: Runtime-specific patches for the Rust kernel sources
  under `lib/<runtime>/<runtime>`, applied by `scripts/sync-kernel.sh` on fetch and
  idempotently at build time by `scripts/native/adapter_builder.py`.
- `go/`: Go toolchain overlay patches (e.g. the vDSO vgetrandom fix), applied by
  `scripts/native/go_core.py` to a copy of the toolchain under `build/generated/go-overlay`
  and wired in with `go build -overlay` — GOROOT itself stays untouched.

Keep patches small; build-time application must stay idempotent against
`git apply --reverse --check`.
