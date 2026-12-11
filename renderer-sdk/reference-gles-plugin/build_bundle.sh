#!/usr/bin/env bash
# Copyright (c) 2026 Xrezt-Hub. All rights reserved.
# Builds the 16 KB ELF-aligned SaltOS Reference GLES 3.2 plugin bundle (.zip)
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SDK_INCLUDE="${SCRIPT_DIR}/../include"
SRC_FILE="${SCRIPT_DIR}/src/saltos_gles_plugin.c"
OUT_DIR="${SCRIPT_DIR}/dist"
STAGE_DIR="${OUT_DIR}/bundle"
ZIP_PATH="${OUT_DIR}/saltos-gles-plugin-bundle.zip"
ANDROID_MIN_API="${ANDROID_MIN_API:-29}"

NDK_ROOT="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "${NDK_ROOT}" ]; then
  echo "Error: ANDROID_NDK_HOME or ANDROID_NDK_ROOT must be set." >&2
  exit 1
fi

TOOLCHAIN_BIN="${NDK_ROOT}/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [ ! -d "${TOOLCHAIN_BIN}" ]; then
  echo "Error: NDK LLVM toolchain not found at ${TOOLCHAIN_BIN}" >&2
  exit 1
fi

rm -rf "${OUT_DIR}"
mkdir -p "${STAGE_DIR}/arm64-v8a" "${STAGE_DIR}/x86_64"
cp "${SCRIPT_DIR}/plugin.json" "${STAGE_DIR}/plugin.json"

compile_abi() {
  local abi="$1"
  local triple="$2"
  local cc="${TOOLCHAIN_BIN}/${triple}${ANDROID_MIN_API}-clang"
  local out_so="${STAGE_DIR}/${abi}/libsaltos_gles_plugin.so"

  "${cc}" \
    -std=c99 -O2 -fPIC -fvisibility=hidden -shared \
    -Wall -Wextra -Werror \
    -Wl,-z,max-page-size=16384 \
    -Wl,-soname,libsaltos_gles_plugin.so \
    -I"${SDK_INCLUDE}" \
    "${SRC_FILE}" \
    -lEGL -lGLESv3 -landroid -llog -ldl \
    -o "${out_so}"

  "${TOOLCHAIN_BIN}/llvm-strip" --strip-unneeded "${out_so}"

  local bad_align
  bad_align=$(readelf -lW "${out_so}" | awk '$1 == "LOAD" && $NF !~ /^0x0*4000$/ { print $0 }')
  if [ -n "${bad_align}" ]; then
    echo "Error: ${out_so} is not 16 KB (0x4000) aligned!" >&2
    echo "${bad_align}" >&2
    exit 1
  fi
  echo "Verified 16 KB ELF alignment: ${out_so}"
}

compile_abi "arm64-v8a" "aarch64-linux-android"
compile_abi "x86_64" "x86_64-linux-android"

(cd "${STAGE_DIR}" && zip -r "${ZIP_PATH}" plugin.json arm64-v8a x86_64)
echo "Created plugin bundle: ${ZIP_PATH}"
