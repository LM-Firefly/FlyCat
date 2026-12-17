#!/usr/bin/env sh
#
# This file is part of YumeBox.
#
# YumeBox is free software: you can redistribute it and/or modify
# it under the terms of the GNU Affero General Public License as
# published by the Free Software Foundation, either version 3 of the
# License.
#
# This program is distributed in the hope that it will be useful,
# but WITHOUT ANY WARRANTY; without even the implied warranty of
# MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
# GNU Affero General Public License for more details.
#
# You should have received a copy of the GNU Affero General Public License
# along with this program. If not, see <https://www.gnu.org/licenses/>.
#
# Copyright (c)  YumeYucca 2025 - Present
#
#

set -eu

PROJECT_ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KERNEL_PROPERTIES="$PROJECT_ROOT/kernel.properties"
GOLANG_ROOT="$PROJECT_ROOT/lib/mihomo"
GOLANG_MAIN="$PROJECT_ROOT/lib/native/go"
MIHOMO_DIR="$GOLANG_ROOT/mihomo"
CONCORD_ROOT="$PROJECT_ROOT/lib/concord"
CONCORD_DIR="$CONCORD_ROOT/concord"

usage() {
  echo "Usage: $(basename "$0") <alpha|meta|smart|concord>"
  exit 1
}

CHOICE="${1:-}"
# mihomo：Go 内核源码；concord：Rust 内核源码。
KIND=mihomo
case "$CHOICE" in
  alpha|Alpha)
    REPO_URL="https://github.com/MetaCubeX/mihomo.git"
    BRANCH_NAME="Alpha"
    VERSION_SUFFIX=""
    ;;
  meta|Meta)
    REPO_URL="https://github.com/MetaCubeX/mihomo.git"
    BRANCH_NAME="Meta"
    VERSION_SUFFIX=""
    ;;
  smart|Smart)
    REPO_URL="https://github.com/vernesong/mihomo.git"
    BRANCH_NAME="Alpha"
    VERSION_SUFFIX="-Smart"
    ;;
  concord|Concord)
    KIND=concord
    REPO_URL="${CONCORD_REPO:-https://github.com/concord-net/concord.git}"
    BRANCH_NAME="${CONCORD_REF:-main}"
    VERSION_SUFFIX=""
    ;;
  *)
    usage
    ;;
esac

require_cmd() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "Missing required command: $1" >&2
    exit 1
  fi
}

require_cmd git
if [ "$KIND" = mihomo ]; then
  require_cmd go
fi

update_kernel_properties() {
  tmp_file="$KERNEL_PROPERTIES.tmp.$$"
  : > "$tmp_file"
  seen_repo=0
  seen_branch=0
  seen_suffix=0

  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in
      external.mihomo.repo=*)
        echo "external.mihomo.repo=$REPO_URL" >> "$tmp_file"
        seen_repo=1
        ;;
      external.mihomo.branch=*)
        echo "external.mihomo.branch=$BRANCH_NAME" >> "$tmp_file"
        seen_branch=1
        ;;
      external.mihomo.suffix=*)
        echo "external.mihomo.suffix=$VERSION_SUFFIX" >> "$tmp_file"
        seen_suffix=1
        ;;
      *)
        echo "$line" >> "$tmp_file"
        ;;
    esac
  done < "$KERNEL_PROPERTIES"

  if [ "$seen_repo" -eq 0 ]; then
    echo "external.mihomo.repo=$REPO_URL" >> "$tmp_file"
  fi
  if [ "$seen_branch" -eq 0 ]; then
    echo "external.mihomo.branch=$BRANCH_NAME" >> "$tmp_file"
  fi
  if [ "$seen_suffix" -eq 0 ]; then
    echo "external.mihomo.suffix=$VERSION_SUFFIX" >> "$tmp_file"
  fi

  mv "$tmp_file" "$KERNEL_PROPERTIES"
  echo "Updated kernel.properties -> repo=$REPO_URL branch=$BRANCH_NAME suffix=$VERSION_SUFFIX"
}

sync_repo() {
  if [ -d "$MIHOMO_DIR" ]; then
    echo "Removing existing directory $MIHOMO_DIR"
    rm -rf "$MIHOMO_DIR"
  fi
  echo "Cloning $REPO_URL (branch $BRANCH_NAME) -> $MIHOMO_DIR"
  git clone --branch "$BRANCH_NAME" --single-branch "$REPO_URL" "$MIHOMO_DIR"
}

sync_concord_repo() {
  if [ -d "$CONCORD_DIR" ]; then
    echo "Removing existing directory $CONCORD_DIR"
    rm -rf "$CONCORD_DIR"
  fi
  mkdir -p "$CONCORD_ROOT"
  echo "Cloning $REPO_URL (branch $BRANCH_NAME) -> $CONCORD_DIR"
  git clone --branch "$BRANCH_NAME" --single-branch "$REPO_URL" "$CONCORD_DIR"
}

update_concord_properties() {
  tmp_file="$KERNEL_PROPERTIES.tmp.$$"
  : > "$tmp_file"
  seen_repo=0
  seen_branch=0
  seen_dir=0

  while IFS= read -r line || [ -n "$line" ]; do
    case "$line" in
      external.concord.repo=*)
        echo "external.concord.repo=$REPO_URL" >> "$tmp_file"
        seen_repo=1
        ;;
      external.concord.branch=*)
        echo "external.concord.branch=$BRANCH_NAME" >> "$tmp_file"
        seen_branch=1
        ;;
      external.concord.dir=*)
        echo "external.concord.dir=lib/concord/concord" >> "$tmp_file"
        seen_dir=1
        ;;
      *)
        echo "$line" >> "$tmp_file"
        ;;
    esac
  done < "$KERNEL_PROPERTIES"

  if [ "$seen_repo" -eq 0 ]; then
    echo "external.concord.repo=$REPO_URL" >> "$tmp_file"
  fi
  if [ "$seen_branch" -eq 0 ]; then
    echo "external.concord.branch=$BRANCH_NAME" >> "$tmp_file"
  fi
  if [ "$seen_dir" -eq 0 ]; then
    echo "external.concord.dir=lib/concord/concord" >> "$tmp_file"
  fi

  mv "$tmp_file" "$KERNEL_PROPERTIES"
  echo "Updated kernel.properties -> concord repo=$REPO_URL branch=$BRANCH_NAME"
}

run_tidy() {
  if [ ! -f "$1/go.mod" ]; then
    echo "Skipping tidy for $1 (no go.mod found)"
    return
  fi
  echo "Running go mod tidy in $1"
  (
    cd "$1"
    go mod tidy
  )
}

apply_patches() {
  PATCH_FILES_DIR="$PROJECT_ROOT/.github/patches/mihomo"
  if [ ! -d "$PATCH_FILES_DIR" ]; then
    echo "No patches directory found at $PATCH_FILES_DIR, skipping"
    return
  fi

  # Determine variant subdirectory for variant-specific patches
  PATCH_VARIANT=""
  case "$CHOICE" in
    smart|Smart) PATCH_VARIANT="smart" ;;
    meta|Meta)   PATCH_VARIANT="meta" ;;
  esac

  patch_count=0
  for patchfile in "$PATCH_FILES_DIR"/[0-9]*-*.patch; do
    [ -f "$patchfile" ] || continue
    basename_patch="$(basename "$patchfile")"

    # Use variant-specific patch if available
    effective_patch="$patchfile"
    if [ -n "$PATCH_VARIANT" ] && [ -f "$PATCH_FILES_DIR/$PATCH_VARIANT/$basename_patch" ]; then
      effective_patch="$PATCH_FILES_DIR/$PATCH_VARIANT/$basename_patch"
      echo "Applying variant ($PATCH_VARIANT) patch: $basename_patch"
    else
      echo "Applying patch: $basename_patch"
    fi

    if git -C "$MIHOMO_DIR" apply --check --ignore-whitespace "$effective_patch" 2>/dev/null; then
      git -C "$MIHOMO_DIR" apply --ignore-whitespace "$effective_patch"
    else
      echo "ERROR: patch $basename_patch did not apply cleanly" >&2; exit 1
    fi
    patch_count=$((patch_count + 1))
  done
  if [ "$patch_count" -eq 0 ]; then
    echo "No patches to apply"
  else
    echo "Applied $patch_count patch(es)"
  fi
}

if [ "$KIND" = concord ]; then
  update_concord_properties
  sync_concord_repo
else
  update_kernel_properties
  sync_repo
  apply_patches
  run_tidy "$GOLANG_ROOT"
  run_tidy "$GOLANG_MAIN"
fi

echo "Done: selected $CHOICE"
