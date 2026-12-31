#!/bin/sh
# Builds build/quark.apk, signed with the local debug key unless KEYSTORE and KEYSTORE_PASS are set.
# APP_ID=dev.arka.quark.x builds a copy that installs beside the others.
set -e
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-/opt/homebrew/share/android-commandlinetools}
export ANDROID_NDK_HOME=${ANDROID_NDK_HOME:-$SDK/ndk/27.1.12297006}
BT=$SDK/build-tools/36.0.0; JAR=$SDK/platforms/android-37.0/android.jar
OUT=$PWD/build; mkdir -p "$OUT"; W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
mkdir -p "$W/apk/lib/arm64-v8a" "$W/classes"

# The native library and the Java shell do not depend on each other.
blood build shell.main --emit cdylib --opt s --target android-arm64 -o "$W/apk/lib/arm64-v8a/libquark.so" & native=$!
javac -source 17 -target 17 -Xlint:-options,-deprecation -nowarn -cp "$JAR" -d "$W/classes" $(find shell/java -name '*.java')
"$BT/d8" --release --min-api 28 --lib "$JAR" --output "$W/apk" $(find "$W/classes" -name '*.class')
python3 scripts/pack_strings.py ../core/i18n/src/main/res "$W/assets/strings" shell/assets/strings-extra
cp -R shell/assets/fonts "$W/assets/"
"$BT/aapt2" compile --dir shell/res -o "$W/res.zip"
"$BT/aapt2" link -o "$W/raw.apk" -I "$JAR" --manifest shell/AndroidManifest.xml --min-sdk-version 28 --target-sdk-version 37 --version-code "${VERSION_CODE:-1}" ${APP_ID:+--rename-manifest-package "$APP_ID" --rename-resources-package "$APP_ID"} -A "$W/assets" "$W/res.zip"
wait $native
export KEYSTORE_PASS=${KEYSTORE_PASS:-android}

(cd "$W/apk" && zip -q -0 "$W/raw.apk" lib/arm64-v8a/libquark.so && zip -q "$W/raw.apk" classes.dex)
"$BT/zipalign" -f -P 16 4 "$W/raw.apk" "$W/aligned.apk"
"$BT/apksigner" sign --v1-signing-enabled false --ks "${KEYSTORE:-$HOME/.android/debug.keystore}" --ks-pass env:KEYSTORE_PASS --out "$OUT/quark.apk" "$W/aligned.apk"
ls -l "$OUT/quark.apk"
