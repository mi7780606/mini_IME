#!/usr/bin/env bash
set -euo pipefail

# Builds self-contained 16KB-page-aligned libzenzai_llama.so (arm64-v8a)
# using azooKey/llama.cpp (feat/zenz-hc4-gguf, PR #1), supporting BOTH:
#   - Miwa-Keita/zenz-v3.5-xsmall-gguf (zenz-hc4: HC4 + Engram + GQA + Top-1 MoE)
#   - Existing GPT-2 Zenzai & sweet-zenz GGUFs (zenz-v3.2 / v3.1 / v2.5 / sweet-zenz-v1.2)
# with built-in gpt2-small-japanese-char tokenizer & special-token handling.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK_DIR="${ROOT_DIR}/zenzai-build"
LLAMA_REPO="https://github.com/azooKey/llama.cpp.git"
LLAMA_BRANCH="feat/zenz-hc4-gguf"
LLAMA_COMMIT="1d50055985c521dde0d784f042b8fbc5fcd6958e"
LLAMA_DIR="${WORK_DIR}/llama.cpp"
BUILD_DIR="${WORK_DIR}/build-arm64-v8a"
OUT_SO="${ROOT_DIR}/app/src/main/jniLibs/arm64-v8a/libzenzai_llama.so"

echo "=== Mini IME: Building azooKey/llama.cpp (${LLAMA_BRANCH} @ ${LLAMA_COMMIT:0:10}) for arm64-v8a ==="

# Resolve Android NDK (prefer pinned NDK 27.2.12479018 for reproducible hardened builds)
PINNED_NDK_VERSION="27.2.12479018"
NDK_DIR="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [[ -z "${NDK_DIR}" || ! -d "${NDK_DIR}" ]]; then
  if [[ -n "${ANDROID_HOME:-}" && -d "${ANDROID_HOME}/ndk/${PINNED_NDK_VERSION}" ]]; then
    NDK_DIR="${ANDROID_HOME}/ndk/${PINNED_NDK_VERSION}"
  elif [[ -n "${ANDROID_HOME:-}" && -d "${ANDROID_HOME}/ndk" ]]; then
    NDK_DIR="$(ls -d "${ANDROID_HOME}"/ndk/* 2>/dev/null | sort -V | tail -n 1 || true)"
  fi
fi

if [[ -z "${NDK_DIR}" || ! -d "${NDK_DIR}" ]]; then
  if [[ -n "${ANDROID_HOME:-}" && -x "${ANDROID_HOME}/cmdline-tools/latest/bin/sdkmanager" ]]; then
    echo "Installing Android NDK ${PINNED_NDK_VERSION} via sdkmanager..."
    yes | "${ANDROID_HOME}/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null 2>&1 || true
    "${ANDROID_HOME}/cmdline-tools/latest/bin/sdkmanager" "ndk;${PINNED_NDK_VERSION}"
    NDK_DIR="${ANDROID_HOME}/ndk/${PINNED_NDK_VERSION}"
  else
    echo "ERROR: ANDROID_NDK_HOME not found and sdkmanager unavailable."
    exit 1
  fi
fi

echo "Using Android NDK: ${NDK_DIR}"

mkdir -p "${WORK_DIR}"
if [[ -d "${LLAMA_DIR}/.git" ]]; then
  CURRENT_ORIGIN="$(git -C "${LLAMA_DIR}" remote get-url origin 2>/dev/null || true)"
  CURRENT_HEAD="$(git -C "${LLAMA_DIR}" rev-parse HEAD 2>/dev/null || true)"
  if [[ "${CURRENT_ORIGIN}" != "${LLAMA_REPO}" || "${CURRENT_HEAD}" != "${LLAMA_COMMIT}" ]]; then
    echo "Refreshing llama.cpp checkout to ${LLAMA_REPO} @ ${LLAMA_COMMIT}..."
    rm -rf "${LLAMA_DIR}"
  fi
fi

if [[ ! -d "${LLAMA_DIR}/.git" ]]; then
  echo "Cloning ${LLAMA_REPO} (${LLAMA_BRANCH})..."
  git clone --depth 1 --branch "${LLAMA_BRANCH}" "${LLAMA_REPO}" "${LLAMA_DIR}"
  CURRENT_HEAD="$(git -C "${LLAMA_DIR}" rev-parse HEAD)"
  if [[ "${CURRENT_HEAD}" != "${LLAMA_COMMIT}" ]]; then
    git -C "${LLAMA_DIR}" fetch --depth 1 origin "${LLAMA_COMMIT}"
    git -C "${LLAMA_DIR}" checkout --detach "${LLAMA_COMMIT}"
  fi
fi

echo "Verified llama.cpp commit: $(git -C "${LLAMA_DIR}" rev-parse HEAD)"

# Ensure GPT-2 models with tied word embeddings (e.g. sweet-zenz-v1.2-xsmall-gguf, which omit
# duplicate output.weight) load cleanly alongside zenz-v3.5-xsmall-gguf (zenz-hc4).
git -C "${LLAMA_DIR}" checkout -- src/llama-model.cpp
MODEL_CPP="${LLAMA_DIR}/src/llama-model.cpp"
python3 - "${MODEL_CPP}" <<'PYEOF'
import sys

path = sys.argv[1]
with open(path, "r", encoding="utf-8") as f:
    src = f.read()

target = (
    '            case LLM_ARCH_GPT2:\n'
    '                {\n'
    '                    tok_embd = create_tensor(tn(LLM_TENSOR_TOKEN_EMBD, "weight"), {n_embd, n_vocab}, 0);\n'
    '                    pos_embd = create_tensor(tn(LLM_TENSOR_POS_EMBD,   "weight"), {n_embd, n_ctx_train}, 0);\n'
    '\n'
    '                    // output\n'
    '                    output_norm   = create_tensor(tn(LLM_TENSOR_OUTPUT_NORM, "weight"), {n_embd}, 0);\n'
    '                    output_norm_b = create_tensor(tn(LLM_TENSOR_OUTPUT_NORM, "bias"),   {n_embd}, 0);\n'
    '                    output        = create_tensor(tn(LLM_TENSOR_OUTPUT,      "weight"), {n_embd, n_vocab}, 0);'
)
replacement = (
    '            case LLM_ARCH_GPT2:\n'
    '                {\n'
    '                    tok_embd = create_tensor(tn(LLM_TENSOR_TOKEN_EMBD, "weight"), {n_embd, n_vocab}, 0);\n'
    '                    pos_embd = create_tensor(tn(LLM_TENSOR_POS_EMBD,   "weight"), {n_embd, n_ctx_train}, 0);\n'
    '\n'
    '                    // output\n'
    '                    output_norm   = create_tensor(tn(LLM_TENSOR_OUTPUT_NORM, "weight"), {n_embd}, 0);\n'
    '                    output_norm_b = create_tensor(tn(LLM_TENSOR_OUTPUT_NORM, "bias"),   {n_embd}, 0);\n'
    '                    output        = create_tensor(tn(LLM_TENSOR_OUTPUT,      "weight"), {n_embd, n_vocab}, TENSOR_NOT_REQUIRED);\n'
    '                    if (output == NULL) {\n'
    '                        output = create_tensor(tn(LLM_TENSOR_TOKEN_EMBD, "weight"), {n_embd, n_vocab}, TENSOR_DUPLICATED);\n'
    '                    }'
)
if target not in src:
    raise SystemExit(f"ERROR: LLM_ARCH_GPT2 anchor not found in {path}")
src = src.replace(target, replacement, 1)
with open(path, "w", encoding="utf-8") as f:
    f.write(src)
print("Patched LLM_ARCH_GPT2 tied output.weight fallback in llama-model.cpp")
PYEOF

# Prefer ninja if installed
GENERATOR_ARGS=()
if command -v ninja >/dev/null 2>&1; then
  GENERATOR_ARGS=(-G Ninja)
fi

rm -rf "${BUILD_DIR}"
cmake -S "${ROOT_DIR}/native/zenzai" -B "${BUILD_DIR}" \
  "${GENERATOR_ARGS[@]}" \
  -DCMAKE_TOOLCHAIN_FILE="${NDK_DIR}/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-34 \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DLLAMA_CPP_DIR="${LLAMA_DIR}" \
  -DCMAKE_C_FLAGS="-O3 -DNDEBUG -march=armv8.2-a+dotprod+fp16 -fstack-protector-strong -D_FORTIFY_SOURCE=2" \
  -DCMAKE_CXX_FLAGS="-O3 -DNDEBUG -march=armv8.2-a+dotprod+fp16 -fstack-protector-strong -D_FORTIFY_SOURCE=2"

NPROC="$(nproc 2>/dev/null || echo 4)"
cmake --build "${BUILD_DIR}" --target zenzai_llama --parallel "${NPROC}"

BUILT_SO="${BUILD_DIR}/libzenzai_llama.so"
if [[ ! -f "${BUILT_SO}" ]]; then
  echo "ERROR: Expected ${BUILT_SO} not found!"
  exit 1
fi

# Strip debug symbols for lean APK size while preserving JNI exports
LLVM_STRIP="${NDK_DIR}/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip"
if [[ -x "${LLVM_STRIP}" ]]; then
  "${LLVM_STRIP}" --strip-unneeded "${BUILT_SO}"
fi

mkdir -p "$(dirname "${OUT_SO}")"
cp -f "${BUILT_SO}" "${OUT_SO}"
ls -lh "${OUT_SO}"

# Verify 16KB ELF segment alignment & binary hardening flags (Full RELRO, NX stack)
LLVM_READELF="${NDK_DIR}/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
if [[ -x "${LLVM_READELF}" ]]; then
  echo "=== ELF LOAD alignment & security hardening check ==="
  "${LLVM_READELF}" -l "${OUT_SO}" | grep -E "LOAD|GNU_RELRO|GNU_STACK|Align" || true
  "${LLVM_READELF}" -d "${OUT_SO}" | grep -E "BIND_NOW|FLAGS" || true
fi

echo "=== Successfully built ${OUT_SO} ==="
