#!/usr/bin/env bash
# Copyright (c) 2026 Ringophilia and xiaomao
# SPDX-License-Identifier: MPL-2.0
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "$SCRIPT_DIR/../.." && pwd)"
CHROMIUM_SRC=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --chromium-src)
      CHROMIUM_SRC="${2:-}"
      shift 2
      ;;
    -h|--help)
      echo "Usage: $0 [--chromium-src <path-to-chromium-src>]"
      exit 0
      ;;
    *)
      echo "Unknown argument: $1" >&2
      exit 2
      ;;
  esac
done

REQUIRED_GN_FLAGS=(
  'is_debug = false'
  'is_official_build = false'
  'is_component_build = false'
  'dcheck_always_on = false'
  'symbol_level = 0'
  'blink_symbol_level = 0'
  'v8_symbol_level = 0'
  'enable_pdf = false'
  'enable_print_preview = false'
  'enable_remoting = false'
  'safe_browsing_mode = 0'
  'enable_reporting = false'
  'enable_rlz = false'
  'proprietary_codecs = true'
  'ffmpeg_branding = "Chrome"'
  'icu_use_data_file = true'
)

for gn_file in "$SCRIPT_DIR/args-arm64.gn" "$SCRIPT_DIR/args-x64.gn"; do
  [[ -f "$gn_file" ]] || { echo "Missing GN args file: $gn_file" >&2; exit 1; }
  for flag in "${REQUIRED_GN_FLAGS[@]}"; do
    if ! grep -Fxq "$flag" "$gn_file"; then
      echo "GN policy violation in $gn_file: missing '$flag'" >&2
      exit 1
    fi
  done
done

if ! grep -Fxq 'optimize_for_size = true' "$SCRIPT_DIR/args-arm64.gn"; then
  echo "GN policy violation in args-arm64.gn: missing 'optimize_for_size = true'" >&2
  exit 1
fi
echo "[check-patches] GN de-Google & size flags OK (args-arm64.gn, args-x64.gn)"

PATCHES=("$SCRIPT_DIR"/patches/*.patch)
if [[ ${#PATCHES[@]} -eq 0 ]]; then
  echo "No patch files found in $SCRIPT_DIR/patches" >&2
  exit 1
fi

for patch in "${PATCHES[@]}"; do
  [[ -s "$patch" ]] || { echo "Empty patch file: $patch" >&2; exit 1; }
  echo "[check-patches] Found patch: $(basename "$patch") ($(wc -c < "$patch") bytes)"
done

MAVEN_DIR="$REPO_ROOT/tools/local-chromium-repo/app/miru/miru-chromium-engine"
if [[ ! -d "$MAVEN_DIR" ]]; then
  echo "Missing local Chromium Maven directory: $MAVEN_DIR" >&2
  exit 1
fi

while IFS= read -r sha_file; do
  dir="$(dirname "$sha_file")"
  (cd "$dir" && sha256sum -c SHA256SUMS)
done < <(find "$MAVEN_DIR" -name SHA256SUMS | sort)

if [[ -n "$CHROMIUM_SRC" ]]; then
  [[ -d "$CHROMIUM_SRC/.git" ]] || { echo "Not a git checkout: $CHROMIUM_SRC" >&2; exit 1; }
  for patch in "${PATCHES[@]}"; do
    if git -C "$CHROMIUM_SRC" apply --check "$patch" 2>/dev/null; then
      echo "[check-patches] Cleanly applies to $CHROMIUM_SRC: $(basename "$patch")"
    elif git -C "$CHROMIUM_SRC" apply --reverse --check "$patch" 2>/dev/null; then
      echo "[check-patches] Already applied in $CHROMIUM_SRC: $(basename "$patch")"
    else
      echo "[check-patches] CONFLICT against $CHROMIUM_SRC: $(basename "$patch")" >&2
      exit 1
    fi
  done
fi

echo "[check-patches] PASSED"
