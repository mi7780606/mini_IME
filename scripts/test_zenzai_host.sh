#!/usr/bin/env bash
set -euo pipefail

# Host-side end-to-end verification test of azooKey/llama.cpp (feat/zenz-hc4-gguf)
# against BOTH real models (test-only downloads, never bundled in APK):
#   1. Miwa-Keita/zenz-v3.5-xsmall-gguf (zenz-hc4: HC4 + Engram + GQA + Top-1 MoE, 256 ctx)
#   2. haruuuuu-1256/sweet-zenz-v1.2-xsmall-gguf (GPT-2 Japanese char, 512 ctx)

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK_DIR="${ROOT_DIR}/zenzai-build"
LLAMA_DIR="${WORK_DIR}/llama.cpp"
HOST_BUILD_DIR="${WORK_DIR}/build-host-smoke"

V35_MODEL_URL="https://huggingface.co/Miwa-Keita/zenz-v3.5-xsmall-gguf/resolve/main/ggml-model-Q8_0.gguf"
V35_MODEL_PATH="${WORK_DIR}/zenz-v3.5-xsmall-Q8_0.gguf"

SWEET_MODEL_URL="https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-xsmall-gguf/resolve/main/ggml-model-Q8_0.gguf"
SWEET_MODEL_PATH="${WORK_DIR}/sweet-zenz-v1.2-xsmall-Q8_0.gguf"

if [[ ! -d "${LLAMA_DIR}" ]]; then
  echo "ERROR: ${LLAMA_DIR} not found. Run scripts/build_llama_zenzai.sh first."
  exit 1
fi

echo "=== Mini IME: Host End-to-End Inference Smoke Test (zenz-v3.5-xsmall + sweet-zenz-v1.2) ==="

GENERATOR_ARGS=()
if command -v ninja >/dev/null 2>&1; then
  GENERATOR_ARGS=(-G Ninja)
fi

rm -rf "${HOST_BUILD_DIR}"
cmake -S "${ROOT_DIR}/native/zenzai" -B "${HOST_BUILD_DIR}" \
  "${GENERATOR_ARGS[@]}" \
  -DCMAKE_BUILD_TYPE=Release \
  -DLLAMA_CPP_DIR="${LLAMA_DIR}"

NPROC="$(nproc 2>/dev/null || echo 4)"
cmake --build "${HOST_BUILD_DIR}" --target zenzai_smoke_test --parallel "${NPROC}"

if [[ ! -f "${V35_MODEL_PATH}" ]]; then
  echo "Downloading test-only Miwa-Keita/zenz-v3.5-xsmall-gguf (ggml-model-Q8_0.gguf)..."
  curl -fsSL -L "${V35_MODEL_URL}" -o "${V35_MODEL_PATH}"
fi

if [[ ! -f "${SWEET_MODEL_PATH}" ]]; then
  echo "Downloading test-only sweet-zenz-v1.2-xsmall-Q8_0.gguf (~24 MB)..."
  curl -fsSL -L "${SWEET_MODEL_URL}" -o "${SWEET_MODEL_PATH}"
fi

echo "--- [1/2] Running real Miwa-Keita/zenz-v3.5-xsmall-gguf (zenz-hc4) inference + KV-LCP check ---"
"${HOST_BUILD_DIR}/zenzai_smoke_test" "${V35_MODEL_PATH}"

echo "--- [2/2] Running real sweet-zenz-v1.2-xsmall-gguf (GPT-2) inference + KV-LCP check ---"
"${HOST_BUILD_DIR}/zenzai_smoke_test" "${SWEET_MODEL_PATH}"
