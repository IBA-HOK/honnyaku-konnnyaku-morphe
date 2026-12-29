#!/usr/bin/env bash
# Build the generic API 28 engine. The v2.0 tag itself has a different JNI API.
set -euo pipefail
cd "$(dirname "$0")"
root=$PWD
rev=81bb905329c2306fbe244e2c584647e43830b75c
source_sha=8d9f6b8ef50fac839b542cd857220e19775ca513cdee2166f74457626e66557f
library_sha=04b32521876d27bb6bc34dffd01310b5ffd75abc02036f9ca7ba9da31eaebb6e
cache="$root/../build/native"
archive="$cache/$rev.tar.gz"
dest="$root/src/main/jniLibs/arm64-v8a/libplamo3_nano.so"
mode=${1:-android}
case "$mode" in
    android)
        if [[ -f $dest && $dest -nt native/inference.patch && $dest -nt fetch-engine.sh ]] &&
           echo "$library_sha  $dest" | sha256sum --check --status; then
            echo 'Verified cached optimized microPLaMo library'
            exit 0
        fi
        ndk=${ANDROID_NDK_HOME:-${ANDROID_HOME:?}/ndk/27.2.12479018}
        compiler="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang++"
        [[ -x $compiler ]] || { echo 'Install Android NDK 27.2.12479018 or set ANDROID_NDK_HOME' >&2; exit 1; } ;;
    host) ;;
    *) echo 'Usage: fetch-engine.sh [android|host]' >&2; exit 2 ;;
esac
mkdir -p "$cache"
work=$(mktemp -d "$cache/build.XXXXXXXX")
trap 'rm -rf -- "${work:?}"' EXIT
if [[ ! -f $archive ]]; then
    curl -fsSL --retry 3 --proto '=https' "https://codeload.github.com/IBA-HOK/microPLaMo/tar.gz/$rev" -o "$work/source.tar.gz"
    echo "$source_sha  $work/source.tar.gz" | sha256sum -c -
    mv "$work/source.tar.gz" "$archive"
fi
echo "$source_sha  $archive" | sha256sum -c -
cd "$work"
tar xzf "$archive" --strip-components=1 --no-same-owner \
    "microPLaMo-$rev/engine" "microPLaMo-$rev/android_app/app/src/main/cpp"
if [[ $mode == host ]]; then
    host_flags=(-std=c++17 -O3 -march=native -pthread -shared -fPIC engine/plamo3_nano.cpp -lm)
    "${CXX:-g++}" "${host_flags[@]}" -o "$cache/baseline.so"
fi
patch --batch --fuzz=0 -p1 < "$root/native/inference.patch"
if [[ $mode == host ]]; then
    "${CXX:-g++}" "${host_flags[@]}" -o "$cache/optimized.so"
    exit 0
fi
# Preserve upstream runtime NEON/SDOT dispatch, static libc++ and 16 KiB pages.
"$compiler" -std=c++17 -O3 -flto -fno-exceptions -fno-rtti -fno-math-errno -ffp-contract=fast \
    -march=armv8-a -DPLAMO3_TARGET_DEVICE=2 -ffunction-sections -fdata-sections \
    -Iengine -shared -fPIC -static-libstdc++ android_app/app/src/main/cpp/plamo3_jni.cpp \
    engine/plamo3_nano.cpp engine/plamo3_convert.cpp -Wl,--gc-sections -Wl,--strip-all \
    -Wl,-z,max-page-size=16384 -llog -lm -o libplamo3_nano.so
echo "$library_sha  libplamo3_nano.so" | sha256sum -c -
mkdir -p "$(dirname "$dest")"
mv libplamo3_nano.so "$dest"
