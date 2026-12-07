#!/usr/bin/env bash
# Manual build: aapt2 -> javac -> d8 -> zipalign -> apksigner. Intermediates go to /tmp.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
APP="$(cd "$HERE/.." && pwd)"
SRC=$APP/src/main
# Android SDK: set ANDROID_SDK_ROOT (or ANDROID_HOME) to your Android SDK folder, e.g.
#   ANDROID_SDK_ROOT=/path/to/android-sdk KS_PASS=... tools/build.sh
# It needs build-tools/35.0.0 (aapt2, d8, zipalign, apksigner) and platforms/android-35/android.jar.
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
if [ -z "$SDK" ] || [ ! -d "$SDK/build-tools/35.0.0" ] || [ ! -f "$SDK/platforms/android-35/android.jar" ]; then
  echo "ERROR: set ANDROID_SDK_ROOT to an Android SDK that has build-tools/35.0.0 and platforms/android-35." >&2
  exit 1
fi
BT=$SDK/build-tools/35.0.0
AJAR=$SDK/platforms/android-35/android.jar
OUT=${OUT:-${TMPDIR:-/tmp}/dockunlock-buildwork}
REL=${REL:-$APP/../releases}
# Release signing key: keystore/dockunlock-pub.jks (certificate DN "CN=DockUnlock"). Keep the keystore and its password private; never commit them.
KS=$APP/keystore/dockunlock-pub.jks
KS_ALIAS=${KS_ALIAS:-dockunlock}
PKG_PATH=org/dockunlock/app
MIN=23
TARGET=35
VC=${VC:-1}
VN=${VN:-1.0}

rm -rf "$OUT"; mkdir -p "$OUT/compiled" "$OUT/classes" "$OUT/dex" "$REL"

echo "== aapt2 compile"
"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/compiled/res.zip"
echo "== aapt2 link"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$AJAR" \
  --manifest "$SRC/AndroidManifest.xml" \
  --min-sdk-version $MIN --target-sdk-version $TARGET \
  --version-code $VC --version-name "$VN" \
  --java "$OUT/gen" \
  "$OUT/compiled/res.zip"

echo "== javac"
find "$SRC/java" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$AJAR" -classpath "$AJAR" \
  -d "$OUT/classes" @"$OUT/sources.txt" 2>&1 | grep -v "^Note:" || true
test -f "$OUT/classes/$PKG_PATH/MainActivity.class"

echo "== d8"
"$BT/d8" --release --min-api $MIN --lib "$AJAR" --output "$OUT/dex" $(find "$OUT/classes" -name '*.class')

echo "== package dex"
cp "$OUT/unsigned.apk" "$OUT/withdex.apk"
(cd "$OUT/dex" && zip -q "$OUT/withdex.apk" classes.dex)

echo "== zipalign"
"$BT/zipalign" -f -p 4 "$OUT/withdex.apk" "$OUT/aligned.apk"

if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  echo "== creating self-made release keystore"
  keytool -genkeypair -keystore "$KS" -alias "$KS_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "${KS_PASS:?set KS_PASS}" -keypass "${KS_PASS}" \
    -dname "CN=DockUnlock" >/dev/null 2>&1
fi

echo "== sign"
"$BT/apksigner" sign --ks "$KS" --ks-key-alias "$KS_ALIAS" \
  --ks-pass "pass:${KS_PASS:?set KS_PASS}" --key-pass "pass:${KS_PASS}" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$REL/DockUnlock-$VN.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify --verbose --print-certs "$REL/DockUnlock-$VN.apk" | grep -E "Verified using|Signer #1 certificate (DN|SHA-256)"
sha256sum "$REL/DockUnlock-$VN.apk"
