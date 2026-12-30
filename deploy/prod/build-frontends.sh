#!/usr/bin/env bash
set -Eeuo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
OUT_DIR="${1:-$ROOT_DIR/deploy/prod/dist}"
mkdir -p "$OUT_DIR"
TMP_DIR="$(mktemp -d "$OUT_DIR/.build.XXXXXX")"
trap 'rm -rf "$TMP_DIR"' EXIT
docker run --rm --user "$(id -u):$(id -g)"   -e HOME=/tmp -e NPM_CONFIG_CACHE=/tmp/.npm -e PNPM_HOME=/tmp/.pnpm   -e COREPACK_ENABLE_DOWNLOAD_PROMPT=0   -v "$ROOT_DIR:/workspace" -w /workspace   node:22-bookworm bash -lc 'npx --yes pnpm@10.34.9 install --frozen-lockfile && npx --yes pnpm@10.34.9 --filter web-store build && npx --yes pnpm@10.34.9 --filter web-admin build'
mkdir -p "$TMP_DIR/web-store" "$TMP_DIR/web-admin"
cp -a "$ROOT_DIR/web-store/dist/." "$TMP_DIR/web-store/"
cp -a "$ROOT_DIR/web-admin/dist/." "$TMP_DIR/web-admin/"
rm -rf "$OUT_DIR/web-store" "$OUT_DIR/web-admin"
mv "$TMP_DIR/web-store" "$OUT_DIR/web-store"
mv "$TMP_DIR/web-admin" "$OUT_DIR/web-admin"
printf 'Built static assets under %s\n' "$OUT_DIR"
