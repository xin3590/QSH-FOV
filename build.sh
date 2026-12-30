#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD="${BUILD_DIR:-$ROOT/build}"
DIST="${DIST_DIR:-$ROOT/dist}"
ANDROID_JAR="${ANDROID_JAR:-/usr/lib/android-sdk/platforms/android-34/android.jar}"
DX="${DX:-/usr/lib/android-sdk/build-tools/debian/dx}"
APKTOOL="${APKTOOL:-apktool}"
ZIPALIGN="${ZIPALIGN:-zipalign}"
APKSIGNER="${APKSIGNER:-apksigner}"
KEYSTORE="${KEYSTORE:-$ROOT/source/signing/qsh_test.keystore}"
KEY_ALIAS="${KEY_ALIAS:-qsh}"
KEY_PASS="${KEY_PASS:-qshpass}"

mkdir -p "$BUILD" "$DIST"

if [ ! -f "$ROOT/source/base/QSH_2.6.apk" ]; then
  echo "错误：缺少原版底座 $ROOT/source/base/QSH_2.6.apk" >&2
  echo "请自行准备原版 QSH广角 2.6 APK 放到该路径后重试。" >&2
  exit 1
fi

echo "[1/6] build native probe"
g++ -static -Os -s -std=c++17 -fno-exceptions -fno-rtti \
  -ffunction-sections -fdata-sections -Wl,--gc-sections \
  "$ROOT/source/native/probe.cpp" -o "$BUILD/qsh_fovd"

echo "[2/6] compile java"
rm -rf "$BUILD/classes"
mkdir -p "$BUILD/classes"
javac -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$ANDROID_JAR" \
  -d "$BUILD/classes" \
  "$ROOT"/source/android/src/com/qsh/fov/*.java

echo "[3/6] dex"
(cd "$BUILD/classes" && "$DX" --dex --output="$BUILD/classes.dex" .)

echo "[4/6] rebuild base manifest/resources via apktool"
rm -rf "$BUILD/apk_dec"
"$APKTOOL" d -f -o "$BUILD/apk_dec" "$ROOT/source/base/QSH_2.6.apk" >/dev/null
python3 - "$BUILD/apk_dec/apktool.yml" <<'PY'
import re, sys
p = sys.argv[1]
s = open(p, encoding='utf-8').read()
s = re.sub(r'(?m)^(\s*versionCode:).*$', r"\1 '25'", s)
s = re.sub(r'(?m)^(\s*versionName:).*$', r"\1 '2.6.8'", s)
open(p, 'w', encoding='utf-8').write(s)
PY
"$APKTOOL" b "$BUILD/apk_dec" -o "$BUILD/base.apk" >/dev/null

echo "[5/6] repack modified dex/assets and sign"
python3 "$ROOT/source/tools/repack.py" \
  "$BUILD/base.apk" "$BUILD/classes.dex" "$BUILD/qsh_fovd" \
  "$ROOT/source/android/assets/common.js" "$ROOT/source/android/assets/panel.html" \
  "$BUILD/unsigned.apk"
"$ZIPALIGN" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$KEY_PASS" --key-pass "pass:$KEY_PASS" \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$DIST/QSH广角_2.6.8_双模式版.apk" "$BUILD/aligned.apk"

echo "[6/6] verify"
"$APKSIGNER" verify --verbose "$DIST/QSH广角_2.6.8_双模式版.apk" | head -12
echo "done: $DIST/QSH广角_2.6.8_双模式版.apk"
