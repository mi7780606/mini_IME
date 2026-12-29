#!/usr/bin/env bash
# Build upstream Google Mozc C++ JNI library (arm64-v8a, 16KB page-aligned) and OSS dictionary (mozc.data).
# Follows upstream google/mozc docs/build_mozc_for_android.md and .github/workflows/android.yaml.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK_DIR="${ROOT_DIR}/mozc-build"
MOZC_DIR="${WORK_DIR}/mozc"
MOZC_REPO="https://github.com/google/mozc.git"
MOZC_COMMIT="${MOZC_COMMIT:-83e3c2bc7dd937cdfaeefc12dffce68a1e4a58bb}"

BAZELISK_VERSION="v1.25.0"
BAZELISK_SHA256="fd8fdff418a1758887520fa42da7e6ae39aefc788cf5e7f7bb8db6934d279fc4"

JNI_OUT_DIR="${ROOT_DIR}/app/src/main/jniLibs/arm64-v8a"
ASSETS_OUT_DIR="${ROOT_DIR}/app/src/main/assets"

echo "=== Mini IME: Upstream Mozc Native Build (arm64-v8a + mozc.data @ ${MOZC_COMMIT:0:10}) ==="

mkdir -p "${WORK_DIR}" "${JNI_OUT_DIR}" "${ASSETS_OUT_DIR}"

# Ensure Bazelisk is available (verify pinned SHA-256 before executing downloaded binary)
if command -v bazelisk >/dev/null 2>&1; then
  BAZEL_CMD="bazelisk"
else
  BAZEL_BIN="${WORK_DIR}/bazelisk"
  if [[ ! -f "${BAZEL_BIN}" ]] || ! echo "${BAZELISK_SHA256}  ${BAZEL_BIN}" | sha256sum -c - >/dev/null 2>&1; then
    echo "Downloading Bazelisk ${BAZELISK_VERSION}..."
    rm -f "${BAZEL_BIN}" "${BAZEL_BIN}.tmp"
    curl -fsSL "https://github.com/bazelbuild/bazelisk/releases/download/${BAZELISK_VERSION}/bazelisk-linux-amd64" -o "${BAZEL_BIN}.tmp"
    echo "${BAZELISK_SHA256}  ${BAZEL_BIN}.tmp" | sha256sum -c -
    mv -f "${BAZEL_BIN}.tmp" "${BAZEL_BIN}"
    chmod +x "${BAZEL_BIN}"
  fi
  BAZEL_CMD="${BAZEL_BIN}"
fi

# Fetch pinned upstream google/mozc commit (submodules not required; update_deps.py fetches NDK & deps)
if [[ -d "${MOZC_DIR}/.git" ]]; then
  CURRENT_HEAD="$(git -C "${MOZC_DIR}" rev-parse HEAD 2>/dev/null || true)"
  if [[ "${CURRENT_HEAD}" != "${MOZC_COMMIT}" ]]; then
    echo "Refreshing Mozc checkout from ${CURRENT_HEAD} to pinned ${MOZC_COMMIT}..."
    rm -rf "${MOZC_DIR}"
  fi
fi

if [[ ! -d "${MOZC_DIR}/.git" ]]; then
  echo "Fetching google/mozc @ ${MOZC_COMMIT}..."
  mkdir -p "${MOZC_DIR}"
  git -C "${MOZC_DIR}" init
  git -C "${MOZC_DIR}" remote add origin "${MOZC_REPO}"
  git -C "${MOZC_DIR}" fetch --depth 1 origin "${MOZC_COMMIT}"
  git -C "${MOZC_DIR}" checkout --detach FETCH_HEAD
else
  echo "Using existing verified Mozc checkout at ${MOZC_DIR}"
fi

VERIFIED_MOZC_HEAD="$(git -C "${MOZC_DIR}" rev-parse HEAD)"
if [[ "${VERIFIED_MOZC_HEAD}" != "${MOZC_COMMIT}" ]]; then
  echo "ERROR: Mozc commit mismatch (expected ${MOZC_COMMIT}, got ${VERIFIED_MOZC_HEAD})"
  exit 1
fi
echo "Verified google/mozc commit: ${VERIFIED_MOZC_HEAD}"

cd "${MOZC_DIR}/src"

echo "[1/3] Fetching Mozc build dependencies (including Android NDK) via update_deps.py..."
python3 build_tools/update_deps.py

BAZEL_CACHE_FLAGS=()
if [[ -n "${RUNNER_TEMP:-}" ]]; then
  BAZEL_CACHE_FLAGS+=(
    "--disk_cache=${RUNNER_TEMP}/bazel_disk_cache"
    "--repository_cache=${RUNNER_TEMP}/bazel_repo_cache"
    "--modify_execution_info=CppLink=+no-cache"
  )
fi

echo "[2/3] Building arm64-v8a libmozc.so (16KB page-aligned)..."
"${BAZEL_CMD}" build //android/jni:mozc.arm64 \
  --config oss_android \
  --config release_build \
  "${BAZEL_CACHE_FLAGS[@]}"

SO_PATH="$("${BAZEL_CMD}" cquery --output=files //android/jni:mozc.arm64 --config oss_android --config release_build | head -n 1)"
if [[ -z "${SO_PATH}" || ! -f "${SO_PATH}" ]]; then
  echo "Fallback: building //android/jni:native_libs..."
  "${BAZEL_CMD}" build //android/jni:native_libs --config oss_android --config release_build "${BAZEL_CACHE_FLAGS[@]}"
  unzip -o -p bazel-bin/android/jni/native_libs.zip libs/arm64-v8a/libmozc.so > "${JNI_OUT_DIR}/libmozc.so"
else
  cp -f "${SO_PATH}" "${JNI_OUT_DIR}/libmozc.so"
fi

echo "[3/3] Building host-side OSS dictionary (mozc.data)..."
"${BAZEL_CMD}" build //data_manager/oss:mozc.data \
  --config oss_linux \
  --config release_build \
  "${BAZEL_CACHE_FLAGS[@]}"

DATA_PATH="$("${BAZEL_CMD}" cquery --output=files //data_manager/oss:mozc.data --config oss_linux --config release_build | head -n 1)"
if [[ -z "${DATA_PATH}" || ! -f "${DATA_PATH}" ]]; then
  DATA_PATH="$(find bazel-bin/data_manager/oss -name 'mozc.data' | head -n 1)"
fi
if [[ -z "${DATA_PATH}" || ! -f "${DATA_PATH}" ]]; then
  echo "ERROR: mozc.data was not found under bazel-bin/data_manager/oss"
  exit 1
fi
cp -f "${DATA_PATH}" "${ASSETS_OUT_DIR}/mozc.data"

echo "=== Mozc build succeeded! ==="
ls -lh "${JNI_OUT_DIR}/libmozc.so" "${ASSETS_OUT_DIR}/mozc.data"
file "${JNI_OUT_DIR}/libmozc.so" || true
