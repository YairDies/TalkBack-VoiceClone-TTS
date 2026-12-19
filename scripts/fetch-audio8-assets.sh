#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0`n# OPTIONAL developer helper: prefetches Audio8-TTS-Realistic files into models/audio8-tts.`n# The app downloads the same files on demand; model weights are never committed.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DEST="$ROOT/models/audio8-tts"
BASE="https://huggingface.co/litert-community/Audio8-TTS-Realistic-0.6b/resolve/main"
mkdir -p "$DEST"

# SHA-256 values from the model repository's SHA256SUMS.
files=$(cat <<'EOF'
8a54c2a1d331e0bb9efa42c98506672ab7739a1d9a77cf54f7d383c8903d882e  slow_ar_int8.tflite
0a0bc9f0a969c09f9b2af69231a677db3cb93852b2b8a04609413096b5e48ac0  fast_ar_int8.tflite
e1f187dcf29d3caef749af2aaca68039020220c6cb491c2a780faba62f232a79  codec_decoder_fp16_T128.tflite
21c04bd04ed27c42ec6fc92cf26a854850fc7c8d746fb766cca04bc3640d1b68  codec_decoder_fp16_T192.tflite
e27deb6663e25919d2149c63ff70e10418f0f341df963d2ae458d1466359a977  codec_encoder_fp16_10s.tflite
f24e08099d45a8adf3f52f5f0b03276e433bb9d689bb15fcbcc48ce58744588b  tokenizer.json
EOF
)

hash_file() {
  if command -v sha256sum >/dev/null 2>&1; then
    sha256sum "$1" | awk '{print $1}'
  else
    shasum -a 256 "$1" | awk '{print $1}'
  fi
}

while read -r hash name; do
  [ -n "$hash" ] || continue
  target="$DEST/$name"
  if [ -f "$target" ] && [ "$(hash_file "$target")" = "$hash" ]; then
    echo "OK (already present) $name"
    continue
  fi
  tmp="$target.part"
  echo "GET $name"
  curl -L --fail --retry 5 --retry-delay 3 --retry-all-errors "$BASE/$name" -o "$tmp"
  actual="$(hash_file "$tmp")"
  if [ "$actual" != "$hash" ]; then
    rm -f "$tmp"
    echo "SHA-256 mismatch for $name: got $actual" >&2
    exit 1
  fi
  mv -f "$tmp" "$target"
  echo "OK $name"
done <<< "$files"

echo "All Audio8-TTS assets are present and verified."
