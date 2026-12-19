#!/usr/bin/env bash
# Downloads the offline Whisper model used by the on-device subtitle feature.
# The file is 148 MB, over GitHub's per-file limit, so it is not committed.
set -euo pipefail
dest="$(cd "$(dirname "$0")/.." && pwd)/android-native/app/src/main/assets/models/ggml-base.bin"
url="${CYRILPHOTO_MODEL_URL:-https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base.bin}"
mkdir -p "$(dirname "$dest")"
echo "downloading ggml-base.bin -> $dest"
curl -fL --retry 3 -o "$dest.part" "$url"
mv "$dest.part" "$dest"
ls -l "$dest"
