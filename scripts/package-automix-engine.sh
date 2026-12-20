#!/usr/bin/env bash
set -euo pipefail

# Packages the AutoMix AI Engine files for GitHub Releases upload.
# Usage:
#   ./scripts/package-automix-engine.sh
# Then publish once to GitHub Releases:
#   gh release create automix-engine-v2 dist/automix-engine-v2/* \
#     --title "AutoMix AI Engine v2" \
#     --notes "On-demand neural beat, vocal & ending-salience engine pack for Ame production builds."

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/app/src/dev/assets/automix_engine"
OUT="$ROOT/dist/automix-engine-v2"

mkdir -p "$OUT"
cp "$SRC/manifest.json" "$SRC/beat_this_final0_q8.onnx" "$SRC/vocals_umxhq_int8.onnx" "$OUT/"
ls -lh "$OUT"
echo "Ready to upload: $OUT"
