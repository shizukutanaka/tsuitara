#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME=/home/hatch/tools/jdk21
export PATH="$JAVA_HOME/bin:$PATH"
BT=/home/hatch/tools/android-sdk/build-tools/34.0.0
ANDROID_JAR=/home/hatch/tools/android-sdk/platforms/android-35/android.jar
"$ROOT/tools/verify.sh"
V="$ROOT/build/verify"
A="$ROOT/build/apk"
rm -rf "$A"
mkdir -p "$A/dex"
find "$V/android-classes" -name '*.class' | sort > "$A/classes.list"
"$BT/d8" --lib "$ANDROID_JAR" --min-api 26 --output "$A/dex" @"$A/classes.list" /home/hatch/tools/kotlinc/lib/kotlin-stdlib.jar >"$A/d8.log" 2>&1 || {
  cat "$A/d8.log" >&2
  exit 1
}
cp "$V/resources.apk" "$A/tsuitara-unsigned.apk"
(cd "$A/dex" && zip -0 -q ../tsuitara-unsigned.apk classes.dex)
"$BT/zipalign" -f 4 "$A/tsuitara-unsigned.apk" "$A/tsuitara-aligned.apk"
keytool -genkeypair \
  -keystore "$A/debug.keystore" \
  -storepass android \
  -keypass android \
  -alias androiddebugkey \
  -keyalg RSA \
  -keysize 2048 \
  -validity 10000 \
  -dname 'CN=Android Debug,O=Android,C=US' >/dev/null 2>&1
"$BT/apksigner" sign \
  --ks "$A/debug.keystore" \
  --ks-pass pass:android \
  --key-pass pass:android \
  --out "$A/tsuitara-debug.apk" \
  "$A/tsuitara-aligned.apk"
if ! grep -a -q 'dev/tsuitara/R' "$A/dex/classes.dex"; then
  echo 'generated R class missing from classes.dex' >&2
  exit 1
fi
"$BT/apksigner" verify "$A/tsuitara-debug.apk"
echo "APK_READY $A/tsuitara-debug.apk"
