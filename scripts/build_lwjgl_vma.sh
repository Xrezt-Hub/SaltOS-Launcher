#!/usr/bin/env bash
# Copyright (c) 2026 Xrezt-Hub. All rights reserved.
# Proprietary and confidential. Unauthorized copying, distribution, or
# modification of this file, via any medium, is strictly prohibited.
#
# Cross-compiles 16 KB ELF-aligned Android arm64-v8a liblwjgl_vma.so (LWJGL 3.4.3)
# with static libc++ when not already present in jniLibs.

set -euo pipefail

VMA_OUT="${1:?Usage: build_lwjgl_vma.sh <output_so_path>}"
if [ -f "${VMA_OUT}" ]; then
  echo "[SaltOS-VMA] ${VMA_OUT} already exists; skipping."
  exit 0
fi

NDK_ROOT="${ANDROID_NDK_ROOT:-${ANDROID_NDK_HOME:-}}"
if [ -z "${NDK_ROOT}" ] || [ ! -d "${NDK_ROOT}" ]; then
  echo "[SaltOS-VMA] ERROR: ANDROID_NDK_ROOT is not set or does not exist." >&2
  exit 1
fi

if [ -z "${JAVA_HOME:-}" ] || [ ! -d "${JAVA_HOME}/include" ]; then
  JAVAC_PATH="$(readlink -f "$(command -v javac)")"
  JAVA_HOME="$(dirname "$(dirname "${JAVAC_PATH}")")"
  export JAVA_HOME
fi

echo "[SaltOS-VMA] Building Android arm64-v8a liblwjgl_vma.so -> ${VMA_OUT}"
echo "[SaltOS-VMA] JAVA_HOME=${JAVA_HOME}"
echo "[SaltOS-VMA] NDK_ROOT=${NDK_ROOT}"

WORK="${RUNNER_TEMP:-/tmp}/saltos_vma_build"
rm -rf "${WORK}"
mkdir -p "${WORK}/obj" "$(dirname "${VMA_OUT}")"

ANT_BIN="$(command -v ant || true)"
if [ -z "${ANT_BIN}" ]; then
  echo "[SaltOS-VMA] Downloading Apache Ant 1.10.14..."
  curl -fsSL -o "${WORK}/ant.tar.gz" "https://archive.apache.org/dist/ant/binaries/apache-ant-1.10.14-bin.tar.gz"
  tar -xzf "${WORK}/ant.tar.gz" -C "${WORK}"
  ANT_BIN="${WORK}/apache-ant-1.10.14/bin/ant"
fi

git clone --depth 1 --branch 3.4.3 https://github.com/LWJGL/lwjgl3.git "${WORK}/lwjgl3"
(
  cd "${WORK}/lwjgl3"
  export ANT_OPTS="-Xmx4G"
  export LWJGL_BUILD_TYPE="release/3.4.3"
  "${ANT_BIN}" compile-templates generate
)

TOOLCHAIN="${NDK_ROOT}/toolchains/llvm/prebuilt/linux-x86_64/bin"
CXX="${TOOLCHAIN}/aarch64-linux-android29-clang++"
STRIP="${TOOLCHAIN}/llvm-strip"
LWJGL="${WORK}/lwjgl3"

VMA_SRCS=()
while IFS= read -r f; do VMA_SRCS+=("$f"); done < <(
  find "${LWJGL}/modules/lwjgl/vma/src/generated/c" -maxdepth 1 \( -name '*.cpp' -o -name '*.c' \) | sort
)
if [ "${#VMA_SRCS[@]}" -eq 0 ]; then
  echo "[SaltOS-VMA] ERROR: No generated VMA C/C++ sources found." >&2
  exit 1
fi

for src in "${VMA_SRCS[@]}"; do
  [ -f "$src" ] || continue
  base="$(echo "$src" | sed 's|[^a-zA-Z0-9._-]|_|g')"
  "${CXX}" -std=c++20 -O3 -fPIC -fvisibility=hidden -pthread -DNDEBUG \
    -DLWJGL_LINUX -DLWJGL_arm64 \
    -I"${JAVA_HOME}/include" \
    -I"${JAVA_HOME}/include/linux" \
    -I"${LWJGL}/modules/lwjgl/core/src/main/c" \
    -I"${LWJGL}/modules/lwjgl/core/src/main/c/linux" \
    -I"${LWJGL}/modules/lwjgl/vma/src/main/c" \
    -I"${LWJGL}/modules/lwjgl/vulkan/src/main/c" \
    -Wno-unused-parameter -Wno-nullability-completeness \
    -c "$src" -o "${WORK}/obj/${base}.o"
done

"${CXX}" -shared -Wl,-z,max-page-size=16384 -Wl,--build-id=sha1 -Wl,--no-undefined \
  -Wl,-soname,liblwjgl_vma.so -static-libstdc++ \
  "${WORK}/obj"/*.o -lm -ldl -llog \
  -o "${VMA_OUT}"

"${STRIP}" --strip-unneeded "${VMA_OUT}"

echo "[SaltOS-VMA] Verifying NEEDED & 16 KB ELF alignment:"
readelf -d "${VMA_OUT}" | grep NEEDED || true
if readelf -d "${VMA_OUT}" | grep -q 'libc++_shared.so'; then
  echo "[SaltOS-VMA] ERROR: liblwjgl_vma.so depends on libc++_shared.so" >&2
  exit 1
fi
bad_align=$(readelf -lW "${VMA_OUT}" | awk '$1 == "LOAD" && $NF !~ /^0x0*(4000|8000|10000)$/ { print $0 }')
if [ -n "${bad_align}" ]; then
  echo "[SaltOS-VMA] ERROR: liblwjgl_vma.so is not 16 KB aligned: ${bad_align}" >&2
  exit 1
fi

ls -lh "${VMA_OUT}"
