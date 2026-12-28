#!/usr/bin/env bash
# Default: local debug APK. --unsigned: release input for an isolated signer.
set -euo pipefail
cd "$(dirname "$0")"
if [[ -n ${JAVA_HOME:-} ]]; then export PATH="$JAVA_HOME/bin:$PATH"; fi
sdk=${ANDROID_HOME:-${ANDROID_SDK_ROOT:?set ANDROID_HOME}}
bt="$sdk/build-tools/${BUILD_TOOLS:-36.0.0}"
android="$sdk/platforms/android-35/android.jar"
mkdir -p build
out=$(mktemp -d "$PWD/build/temp.XXXXXXXX")
mkdir -p "$out"/{classes,dex,lib/arm64-v8a}
bash fetch-engine.sh
cp src/main/jniLibs/arm64-v8a/*.so "$out/lib/arm64-v8a/"
"$bt/aapt2" link -I "$android" --manifest src/main/AndroidManifest.xml -o "$out/app.apk"
shopt -s globstar
javac -encoding UTF-8 -source 8 -target 8 -Xlint:-options -bootclasspath "$android:$bt/core-lambda-stubs.jar" -d "$out/classes" src/main/java/**/*.java
jar cf "$out/classes.jar" -C "$out/classes" .
"$bt/d8" --min-api 28 --lib "$android" --output "$out/dex" "$out/classes.jar"
jar uf "$out/app.apk" -C "$out/dex" classes.dex -C "$out" lib
"$bt/zipalign" -f -P 16 4 "$out/app.apk" "$out/aligned.apk"
if [[ ${1:-} == --unsigned ]]; then
  cp "$out/aligned.apk" build/hkm-translator-unsigned.apk
  exit 0
fi
if [[ ! -f build/debug.jks ]]; then
  keytool -genkeypair -keystore build/debug.jks -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=Android,C=US'
fi
apk=build/hkm-translator-debug.apk
"$bt/apksigner" sign --ks build/debug.jks --ks-pass pass:android --out "$apk" "$out/aligned.apk"
"$bt/apksigner" verify "$apk"
echo "$PWD/$apk"
