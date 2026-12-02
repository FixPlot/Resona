#!/usr/bin/env bash
set -euo pipefail
F="app/build.gradle.kts"
MODE="${1:-patch}"; MSG="${2:-}"
CODE=$(sed -nE 's/^[[:space:]]*versionCode = ([0-9]+).*/\1/p' "$F" | head -n1)
VER=$(sed -nE 's/^[[:space:]]*versionName = "([0-9]+\.[0-9]+\.[0-9]+)".*/\1/p' "$F" | head -n1)
IFS='.' read -r MAJ MIN PAT <<< "$VER"
case "$MODE" in
  major) MAJ=$((MAJ+1)); MIN=0; PAT=0 ;;
  minor) MIN=$((MIN+1)); PAT=0 ;;
  patch) PAT=$((PAT+1)) ;;
  *) echo "Usage: ./bump.sh [patch|minor|major] [commit msg]"; exit 1 ;;
esac
NC=$((CODE+1)); NV="${MAJ}.${MIN}.${PAT}"
sed -i -E "s/^([[:space:]]*versionCode = )[0-9]+/\1${NC}/" "$F"
sed -i -E "s/^([[:space:]]*versionName = \")[0-9]+\.[0-9]+\.[0-9]+(\")/\1${NV}\2/" "$F"
echo "Resona: v${VER} (${CODE}) -> v${NV} (${NC})"
if [ -n "$MSG" ]; then
  git add -A && git commit -m "v${NV}: ${MSG}" && git push
fi
