#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
export JAVA_HOME=/home/hatch/tools/jdk21
export PATH="$JAVA_HOME/bin:$PATH"
KOTLINC=/home/hatch/tools/kotlinc/bin/kotlinc
ANDROID_JAR=/home/hatch/tools/android-sdk/platforms/android-35/android.jar
AAPT2=/home/hatch/tools/android-sdk/build-tools/34.0.0/aapt2
V="$ROOT/build/verify"
rm -rf "$V"
mkdir -p "$V/android-classes" "$V/r-classes" "$V/compiled-res" "$V/r-java"
python3 - "$ROOT" <<'PYGEN'
import pathlib
import re
import sys
root = pathlib.Path(sys.argv[1])
manifest = (root / "app/src/main/AndroidManifest.xml").read_text()
manifest = manifest.replace(
    "<manifest ",
    '<manifest package="dev.tsuitara" android:versionCode="1" android:versionName="0.1.0" ',
    1,
)
manifest = re.sub(
    r"(<manifest\b[^>]*>)",
    r'\1\n    <uses-sdk android:minSdkVersion="26" android:targetSdkVersion="35" />',
    manifest,
    count=1,
)
(root / "build/verify/AndroidManifest.xml").write_text(manifest)
PYGEN
"$AAPT2" compile --dir "$ROOT/app/src/main/res" -o "$V/compiled-res"
"$AAPT2" link \
  -o "$V/resources.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$V/AndroidManifest.xml" \
  --java "$V/r-java" \
  "$V"/compiled-res/*.flat
while IFS= read -r file; do R_FILES+=("$file"); done < <(find "$V/r-java" -name '*.java' | sort)
javac --release 8 -Xlint:-options -cp "$ANDROID_JAR" -d "$V/r-classes" "${R_FILES[@]}"
PURE_FILES=(
  "$ROOT/app/src/main/java/dev/tsuitara/data/GeoModels.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/data/ImportResultFeedback.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/data/MemoEdit.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/data/DistanceMath.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/data/GeofencePlan.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/data/MiniJson.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/data/ReminderCodec.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/data/AtomicFileWrite.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/data/ReminderStore.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/geo/MonitoringRestore.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/geo/GeofenceRefreshController.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/geo/RegistrationPorts.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/geo/RegisteredSignatureCodec.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/geo/NotificationKeys.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/geo/ProximityPendingIntentFlags.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/geo/TransitionThrottle.kt"
  "$ROOT/app/src/main/java/dev/tsuitara/geo/ExitConfirmation.kt"
)
"$KOTLINC" "${PURE_FILES[@]}" "$ROOT/app/src/test/kotlin/dev/tsuitara/LogicTests.kt" -Xmetadata-version=1.9 -classpath "$ANDROID_JAR" -include-runtime -d "$V/tsuitara-tests.jar"
java -jar "$V/tsuitara-tests.jar"
while IFS= read -r file; do MAIN_FILES+=("$file"); done < <(find "$ROOT/app/src/main/java" -name '*.kt' | sort)
"$KOTLINC" "${MAIN_FILES[@]}" -Xmetadata-version=1.9 -classpath "$ANDROID_JAR:$V/r-classes" -d "$V/android-classes"
cp -r "$V/r-classes/." "$V/android-classes/"
python3 - "$ROOT" <<'PYCHECK'
import pathlib
import sys
import xml.etree.ElementTree as ET
root = pathlib.Path(sys.argv[1])
base = ET.parse(root / "app/src/main/res/values/strings.xml").getroot()
ja = ET.parse(root / "app/src/main/res/values-ja/strings.xml").getroot()
base_keys = {x.attrib["name"] for x in base if x.tag == "string"}
ja_keys = {x.attrib["name"] for x in ja if x.tag == "string"}
if base_keys != ja_keys:
    raise SystemExit(f"string resource mismatch: missing={sorted(base_keys - ja_keys)} extra={sorted(ja_keys - base_keys)}")
manifest = (root / "app/src/main/AndroidManifest.xml").read_text()
if "android.permission.INTERNET" in manifest:
    raise SystemExit("INTERNET permission unexpectedly present")
android_ns = "{http://schemas.android.com/apk/res/android}"
manifest_root = ET.fromstring(manifest)
boot_receiver = None
for receiver in manifest_root.findall("./application/receiver"):
    if receiver.attrib.get(android_ns + "name") == ".geo.BootReceiver":
        boot_receiver = receiver
        break
if boot_receiver is None:
    raise SystemExit("BootReceiver is missing from manifest")
receiver_actions = {
    action.attrib.get(android_ns + "name")
    for action in boot_receiver.findall("./intent-filter/action")
}
for required_action in ("android.intent.action.BOOT_COMPLETED", "android.intent.action.MY_PACKAGE_REPLACED"):
    if required_action not in receiver_actions:
        raise SystemExit(f"monitoring restore broadcast missing from BootReceiver: {required_action}")
print("RESOURCE XML AND TRANSLATION KEYS VALID")
print("MONITORING RESTORE BROADCASTS REGISTERED")
PYCHECK
echo 'ANDROID SOURCES COMPILE AGAINST android.jar'
echo 'INTERNET PERMISSION ABSENT'
