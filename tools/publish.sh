#!/usr/bin/env bash
set -euo pipefail
tag=${1:?Provide a release tag}
[[ "$tag" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]]
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
gh release download "$tag" --repo joy-arz/neko --pattern 'Neko-*.apk' --pattern SHA256SUMS.txt
shasum -a 256 -c SHA256SUMS.txt
for apk in Neko-arm64-v8a.apk Neko-armeabi-v7a.apk; do
    "${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0/apksigner" verify --print-certs "$apk" |
        grep -i '9faa8d45c9c7d92923d0eb4de98d62824ccae7f470a67b8163c2ea9265f92d9b'
done
gh release create "$tag" Neko-arm64-v8a.apk Neko-armeabi-v7a.apk SHA256SUMS.txt \
    --repo joy-arz/neko-releases --title "Nekö $tag" \
    --notes 'Choose arm64-v8a for most Android phones. Use armeabi-v7a for 32-bit ARM. Android 8 or later required. Existing release installs keep their data. Debug builds use a different signing certificate.'
