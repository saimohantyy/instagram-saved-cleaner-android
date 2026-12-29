#!/bin/sh
# Manual debug APK pipeline (aapt2 + kotlinc + d8 + apksigner).
# Normal builds should use ./gradlew assembleDebug; this exists for
# environments where Gradle cannot reach Maven.
set -eu
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SDK=${ANDROID_HOME:-$HOME/workspace/tools/android-sdk}
JAVA_HOME=${JAVA_HOME:-$HOME/workspace/tools/jdk17}
KOTLINC=${KOTLINC:-$HOME/workspace/tools/kotlinc/bin/kotlinc}
BT=$SDK/build-tools/35.0.0
AJAR=$SDK/platforms/android-35/android.jar
OUT=$ROOT/app/build/manual
rm -rf "$OUT"; mkdir -p "$OUT/res" "$OUT/gen" "$OUT/classes" "$OUT/dex"
export JAVA_HOME
export PATH="$JAVA_HOME/bin:$PATH"
"$BT/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$OUT/res.zip"
sed 's/<manifest /<manifest package="dev.saimohanty.instagramsavedcleaner" /' \
  "$ROOT/app/src/main/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
"$BT/aapt2" link -o "$OUT/unsigned.apk" -I "$AJAR" \
  --manifest "$OUT/AndroidManifest.xml" \
  -A "$ROOT/app/src/main/assets" --java "$OUT/gen" \
  --min-sdk-version 26 --target-sdk-version 35 --version-code 7 --version-name 0.1.6 \
  "$OUT/res.zip"
"$KOTLINC" -cp "$AJAR" -d "$OUT/classes" \
  "$ROOT"/app/src/main/java/dev/saimohanty/instagramsavedcleaner/*.kt \
  "$OUT"/gen/dev/saimohanty/instagramsavedcleaner/R.java
STDLIB=$(dirname "$KOTLINC")/../lib/kotlin-stdlib.jar
"$BT/d8" --lib "$AJAR" --min-api 26 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class') "$STDLIB"
cd "$OUT/dex" && zip -q ../unsigned.apk classes.dex
"$BT/zipalign" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"
# Persistent debug keystore OUTSIDE the wiped build dir, so every debug
# build is signed with the same key and installs over the previous one.
KEYSTORE=${ISC_DEBUG_KEYSTORE:-$ROOT/.local/debug.keystore}
mkdir -p "$(dirname "$KEYSTORE")"
if [ ! -f "$KEYSTORE" ]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEYSTORE" -storepass android \
    -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass pass:android \
  --out "$OUT/app-debug.apk" "$OUT/aligned.apk"
echo "APK: $OUT/app-debug.apk"
