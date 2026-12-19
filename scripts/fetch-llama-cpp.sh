#!/usr/bin/env bash
# Fetch the official llama.cpp v1.2.0 sources used by the on-device GGUF runtime.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
DEST="$ROOT/third_party/llama.cpp"
PINNED_COMMIT="7b923e60af99239b876f33c192b736623ab573cf"
PINNED_TAG="v1.2.0"
REPO_URL="https://github.com/ggml-org/llama.cpp.git"

if [[ -f "$DEST/include/llama.h" && -f "$DEST/CMakeLists.txt" ]]; then
  if [[ -d "$DEST/.git" ]]; then
    CURRENT="$(git -C "$DEST" rev-parse HEAD 2>/dev/null || true)"
    if [[ "$CURRENT" == "$PINNED_COMMIT" ]]; then
      exit 0
    fi
  elif [[ -f "$DEST/.skydive-llama-pin" ]] && grep -qx "$PINNED_COMMIT" "$DEST/.skydive-llama-pin"; then
    exit 0
  fi
fi

rm -rf "$DEST"
mkdir -p "$ROOT/third_party"

if command -v git >/dev/null 2>&1; then
  git clone --depth 1 --branch "$PINNED_TAG" "$REPO_URL" "$DEST"
  CURRENT="$(git -C "$DEST" rev-parse HEAD)"
  if [[ "$CURRENT" != "$PINNED_COMMIT" ]]; then
    echo "llama.cpp $PINNED_TAG resolved to $CURRENT, expected $PINNED_COMMIT" >&2
    exit 1
  fi
else
  TMP="$(mktemp -d)"
  curl -L --fail --retry 4 --retry-delay 4 \
    -o "$TMP/llama.tar.gz" \
    "https://github.com/ggml-org/llama.cpp/archive/${PINNED_COMMIT}.tar.gz"
  tar -xzf "$TMP/llama.tar.gz" -C "$TMP"
  mv "$TMP"/llama.cpp-"$PINNED_COMMIT" "$DEST"
  rm -rf "$TMP"
fi

printf '%s\n' "$PINNED_COMMIT" > "$DEST/.skydive-llama-pin"
