#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
APKTOOL_JAR="${APKTOOL_JAR:-/tmp/opencode/apktool.jar}"
BT="${BUILD_TOOLS:-$SDK/build-tools/35.0.0}"
ZA="${ZIPALIGN:-$SDK/build-tools/34.0.0/zipalign}"
KEYSTORE="${KEYSTORE:-$ROOT/work/fork.keystore}"
KEY_PASS="${KEY_PASS:-android}"
KEY_ALIAS="${KEY_ALIAS:-fork}"
OUT="${OUT:-$ROOT/work/signed/base.apk}"

"$ROOT/scripts/patch_bundle.py"
"$ROOT/scripts/build_overlay.sh"

mkdir -p "$ROOT/work/tmp" "$(dirname "$OUT")"
java -jar "$APKTOOL_JAR" b "$ROOT/work/decoded" -o "$ROOT/work/tmp/base_unsigned.apk"
"$ZA" -f -p 4 "$ROOT/work/tmp/base_unsigned.apk" "$ROOT/work/tmp/base_aligned.apk"
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KEY_PASS" --key-pass "pass:$KEY_PASS" \
  --ks-key-alias "$KEY_ALIAS" --out "$OUT" "$ROOT/work/tmp/base_aligned.apk"
"$BT/apksigner" verify --verbose --print-certs "$OUT" | head -8
echo "signed APK: $OUT"
