#!/usr/bin/env bash
# Fetch the microPLaMo v2.0 Android JNI engine and place it in the companion jniLibs.
#
# Only libplamo3_nano.so is extracted; the rest of the upstream APK is discarded.
# Both the APK and the extracted library are verified against pinned SHA-256 values,
# so a changed/re-uploaded upstream asset fails instead of silently entering a build.
#
# Usage: companion/fetch-engine.sh
# Requirements: curl (or wget), unzip, sha256sum (or shasum)
set -euo pipefail

UPSTREAM_RELEASE="v2.0"
UPSTREAM_ASSET="MicroPlamo-arm64-v8a-generic.apk"
UPSTREAM_URL="https://github.com/IBA-HOK/microPLaMo/releases/download/${UPSTREAM_RELEASE}/${UPSTREAM_ASSET}"

# SHA-256 of the unmodified v2.0 release asset:
#   https://github.com/IBA-HOK/microPLaMo/releases/download/v2.0/MicroPlamo-arm64-v8a-generic.apk
APK_SHA256="c05499849a509c9080276aba5beabdadbf19f2a8acd4c2d9e7e9ce3cf364e4d4"

# SHA-256 of lib/arm64-v8a/libplamo3_nano.so inside that APK.
LIBRARY_SHA256="c37339b6e445891d0655608e6800aadbed24abc8e5cecdabc313447e1503af46"
LIBRARY_MEMBER="lib/arm64-v8a/libplamo3_nano.so"

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
DEST_DIR="${SCRIPT_DIR}/src/main/jniLibs/arm64-v8a"
DEST="${DEST_DIR}/libplamo3_nano.so"
TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/microplamo-fetch.XXXXXX")"
trap 'rm -rf "${TMP_DIR}"' EXIT
APK="${TMP_DIR}/${UPSTREAM_ASSET}"
EXTRACTED="${TMP_DIR}/libplamo3_nano.so"

sha256_of() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | awk '{print $1}'
    elif command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | awk '{print $1}'
    else
        echo "error: sha256sum or shasum is required" >&2
        exit 1
    fi
}

if [[ -f "$DEST" && "$(sha256_of "$DEST")" == "$LIBRARY_SHA256" ]]; then
    echo "Verified cached microPLaMo ${UPSTREAM_RELEASE} library"
    exit 0
fi

if command -v unzip >/dev/null 2>&1; then
    EXTRACT=(unzip -p)
elif command -v python3 >/dev/null 2>&1; then
    EXTRACT=(python3 -c 'import sys,zipfile; sys.stdout.buffer.write(zipfile.ZipFile(sys.argv[1]).read(sys.argv[2]))')
else
    echo "error: unzip or python3 is required" >&2
    exit 1
fi

echo "Downloading microPLaMo ${UPSTREAM_RELEASE} Android engine..."
if command -v curl >/dev/null 2>&1; then
    curl -fL --retry 3 --retry-delay 2 -o "${APK}" "${UPSTREAM_URL}"
elif command -v wget >/dev/null 2>&1; then
    wget -O "${APK}" "${UPSTREAM_URL}"
else
    echo "error: curl or wget is required" >&2
    exit 1
fi

ACTUAL_APK_SHA256="$(sha256_of "${APK}")"
if [[ "${ACTUAL_APK_SHA256}" != "${APK_SHA256}" ]]; then
    echo "error: ${UPSTREAM_ASSET} SHA-256 mismatch" >&2
    echo "  expected: ${APK_SHA256}" >&2
    echo "  actual:   ${ACTUAL_APK_SHA256}" >&2
    exit 1
fi

"${EXTRACT[@]}" "${APK}" "${LIBRARY_MEMBER}" > "${EXTRACTED}"

ACTUAL_LIBRARY_SHA256="$(sha256_of "${EXTRACTED}")"
if [[ "${ACTUAL_LIBRARY_SHA256}" != "${LIBRARY_SHA256}" ]]; then
    echo "error: ${LIBRARY_MEMBER} SHA-256 mismatch" >&2
    echo "  expected: ${LIBRARY_SHA256}" >&2
    echo "  actual:   ${ACTUAL_LIBRARY_SHA256}" >&2
    exit 1
fi

mkdir -p "${DEST_DIR}"
cp "${EXTRACTED}" "${DEST}.tmp"
mv "${DEST}.tmp" "${DEST}"
echo "Installed ${DEST}"
echo "  APK SHA-256:     ${APK_SHA256}"
echo "  Library SHA-256: ${LIBRARY_SHA256}"
