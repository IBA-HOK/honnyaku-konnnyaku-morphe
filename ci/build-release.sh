#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
bt="${ANDROID_HOME:?}/build-tools/36.0.0"
tmp=$(mktemp -d)
mkdir -p build/unsigned

fetch() {
  curl --fail --silent --show-error --location --retry 3 --proto '=https' "$1" -o "$tmp/$2"
  printf '%s  %s\n' "$3" "$tmp/$2" | sha256sum --check
}
fetch 'https://github.com/MorpheApp/morphe-desktop/releases/download/v2.9.0/morphe-desktop-2.9.0-all.jar' morphe.jar \
  3da858a137836cf0c98499183320d8689a4df90c7fc62e560156ff6c9d4b54bd
# Third-party mirror. Accept only the pinned, Google-signed standalone ARM64 APK.
fetch 'https://github.com/SuperSaveGroup/GBoardAPK/releases/download/16.6.3.855170483/Gboard.-.the.Google.Keyboard_16.6.3.855170483-release-arm64-v8a_APKPure.apk' stock.apk \
  04f6eb301f558141cd8afa8848f7cc51264f0991ba3ec83c2b5cf91ba9cb97ce
"$bt/apksigner" verify --print-certs "$tmp/stock.apk" > "$tmp/signers"
grep -Fq 'certificate SHA-256 digest: f0fd6c5b410f25cb25c3b53346c8972fae30f8ee7411df910480ad6b2d60db83' "$tmp/signers"
grep -Fq 'certificate SHA-256 digest: 7ce83c1b71f3d572fed04c8d40c5cb10ff75e6d87d9df6fbd53f0468c2905053' "$tmp/signers"

./tests/run.sh
./companion/build.sh --unsigned
(cd morphe && ./gradlew --no-daemon buildAndroid)
patch=build/unsigned/translate-bar.mpp
cp morphe/patches/build/libs/patches-1.0.0.mpp "$patch"
./tests/patch.sh "$tmp/morphe.jar" "$patch"
java -Xmx5g -jar "$tmp/morphe.jar" patch --unsigned -p "$patch" -o "$tmp/patched.apk" "$tmp/stock.apk"
"$bt/aapt2" dump xmltree "$tmp/patched.apk" --file AndroidManifest.xml > "$tmp/manifest"
grep -Fq '"jp.hkm.translator"' "$tmp/manifest"
"$bt/zipalign" -f -P 16 4 "$tmp/patched.apk" build/unsigned/gboard.apk
cp companion/build/hkm-translator-unsigned.apk build/unsigned/translator.apk
