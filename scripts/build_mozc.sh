#!/usr/bin/env bash
# Build upstream Google Mozc C++ JNI library (arm64-v8a, 16KB page-aligned) and OSS dictionary (mozc.data).
# Follows upstream google/mozc docs/build_mozc_for_android.md and .github/workflows/android.yaml.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK_DIR="${ROOT_DIR}/mozc-build"
MOZC_DIR="${WORK_DIR}/mozc"
MOZC_REF="${MOZC_REF:-master}"

JNI_OUT_DIR="${ROOT_DIR}/app/src/main/jniLibs/arm64-v8a"
ASSETS_OUT_DIR="${ROOT_DIR}/app/src/main/assets"

echo "=== Mini IME: Upstream Mozc Native Build (arm64-v8a + mozc.data) ==="

mkdir -p "${WORK_DIR}" "${JNI_OUT_DIR}" "${ASSETS_OUT_DIR}"

# Ensure bazelisk is available
if command -v bazelisk >/dev/null 2>&1; then
  BAZEL_CMD="bazelisk"
elif [[ -x "${WORK_DIR}/bazelisk" ]]; then
  BAZEL_CMD="${WORK_DIR}/bazelisk"
else
  echo "Downloading Bazelisk..."
  curl -fsSL "https://github.com/bazelbuild/bazelisk/releases/latest/download/bazelisk-linux-amd64" -o "${WORK_DIR}/bazelisk"
  chmod +x "${WORK_DIR}/bazelisk"
  BAZEL_CMD="${WORK_DIR}/bazelisk"
fi

# Clone upstream google/mozc (submodules are NOT required; update_deps.py fetches NDK & deps)
if [[ ! -d "${MOZC_DIR}/.git" ]]; then
  echo "Cloning google/mozc (${MOZC_REF})..."
  git clone --depth 1 --branch "${MOZC_REF}" https://github.com/google/mozc.git "${MOZC_DIR}"
else
  echo "Using existing Mozc checkout at ${MOZC_DIR}"
fi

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
