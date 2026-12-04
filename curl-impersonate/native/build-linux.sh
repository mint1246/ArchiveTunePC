#!/usr/bin/env bash
set -euo pipefail

OUTPUT_DIR="${1:?Usage: build-linux.sh <output-dir>}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

CURL_IMP_VERSION="v2.3.3"
ARCHIVE_NAME="libcurl-impersonate-${CURL_IMP_VERSION}.x86_64-linux-gnu.tar.gz"
ARCHIVE_URL="https://github.com/lexiforest/curl-impersonate/releases/download/${CURL_IMP_VERSION}/${ARCHIVE_NAME}"
ARCHIVE_SHA256="5148bed592cd55ac6850634054d3a13233d4697cd36bb3147d026885fbfa4552"

CACHE_DIR="${OUTPUT_DIR}/../downloads"
ARCHIVE_PATH="${CACHE_DIR}/${ARCHIVE_NAME}"

mkdir -p "${OUTPUT_DIR}" "${CACHE_DIR}"

if [[ ! -f "${ARCHIVE_PATH}" ]]; then
    echo "Downloading ${ARCHIVE_NAME}..."
    curl --fail --location --retry 4 --retry-delay 2 -o "${ARCHIVE_PATH}.part" "${ARCHIVE_URL}"
    mv -f "${ARCHIVE_PATH}.part" "${ARCHIVE_PATH}"
fi

ACTUAL_SHA="$(sha256sum "${ARCHIVE_PATH}" | awk '{print $1}')"
if [[ "${ACTUAL_SHA}" != "${ARCHIVE_SHA256}" ]]; then
    echo "SHA-256 mismatch for ${ARCHIVE_NAME}: expected ${ARCHIVE_SHA256}, got ${ACTUAL_SHA}" >&2
    rm -f "${ARCHIVE_PATH}"
    exit 1
fi

TMP_EXTRACT="$(mktemp -d)"
trap 'rm -rf "${TMP_EXTRACT}"' EXIT
tar -xzf "${ARCHIVE_PATH}" -C "${TMP_EXTRACT}" libcurl-impersonate.so.4.8.0

cp -f "${TMP_EXTRACT}/libcurl-impersonate.so.4.8.0" "${OUTPUT_DIR}/libcurl-impersonate.so"
chmod 755 "${OUTPUT_DIR}/libcurl-impersonate.so"

CC="${CC:-gcc}"
if ! command -v "${CC}" >/dev/null 2>&1; then
    CC="clang"
fi

echo "Compiling libarchivetune_curl_impersonate.so with ${CC}..."
"${CC}" -O2 -fPIC -shared -std=c11 -Wall -Wextra \
    -I"${SCRIPT_DIR}" \
    "${SCRIPT_DIR}/archivetune_curl_impersonate.c" \
    -ldl -lpthread \
    -o "${OUTPUT_DIR}/libarchivetune_curl_impersonate.so"

echo "Built: ${OUTPUT_DIR}/libarchivetune_curl_impersonate.so"
echo "Staged: ${OUTPUT_DIR}/libcurl-impersonate.so"
