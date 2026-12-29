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

V35_MODEL_COMMIT="3f1dd14ab8e172e9be09ed02b9772678b9b5705a"
V35_MODEL_URL="https://huggingface.co/Miwa-Keita/zenz-v3.5-xsmall-gguf/resolve/${V35_MODEL_COMMIT}/ggml-model-Q8_0.gguf"
V35_MODEL_SHA256="47267b1158ef284d6b1229afd96c66ac6e1c520c41f73219792c49c9381df64b"
V35_MODEL_PATH="${WORK_DIR}/zenz-v3.5-xsmall-Q8_0.gguf"

SWEET_MODEL_COMMIT="05d91c13908437cbd98cbac68dab8aac70026774"
SWEET_MODEL_URL="https://huggingface.co/haruuuuu-1256/sweet-zenz-v1.2-xsmall-gguf/resolve/${SWEET_MODEL_COMMIT}/ggml-model-Q8_0.gguf"
SWEET_MODEL_SHA256="31b5e772810428a3ccb1c3553204af316a06bb304ca55249fc5a9ea1fda88a4c"
SWEET_MODEL_PATH="${WORK_DIR}/sweet-zenz-v1.2-xsmall-Q8_0.gguf"

download_and_verify() {
  local url="$1"
  local expected_sha256="$2"
  local dest="$3"
  local label="$4"

  if [[ -f "${dest}" ]] && echo "${expected_sha256}  ${dest}" | sha256sum -c - >/dev/null 2>&1; then
    echo "Verified cached test model: ${label}"
    return 0
  fi

  echo "Downloading test-only ${label}..."
  rm -f "${dest}" "${dest}.tmp"
  curl -fsSL -L "${url}" -o "${dest}.tmp"
  echo "${expected_sha256}  ${dest}.tmp" | sha256sum -c -
  mv -f "${dest}.tmp" "${dest}"
}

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

download_and_verify "${V35_MODEL_URL}" "${V35_MODEL_SHA256}" "${V35_MODEL_PATH}" "Miwa-Keita/zenz-v3.5-xsmall-gguf (ggml-model-Q8_0.gguf)"
download_and_verify "${SWEET_MODEL_URL}" "${SWEET_MODEL_SHA256}" "${SWEET_MODEL_PATH}" "haruuuuu-1256/sweet-zenz-v1.2-xsmall-gguf (ggml-model-Q8_0.gguf)"

echo "--- [1/2] Running real Miwa-Keita/zenz-v3.5-xsmall-gguf (zenz-hc4) inference + KV-LCP check ---"
"${HOST_BUILD_DIR}/zenzai_smoke_test" "${V35_MODEL_PATH}"

echo "--- [2/2] Running real sweet-zenz-v1.2-xsmall-gguf (GPT-2) inference + KV-LCP check ---"
"${HOST_BUILD_DIR}/zenzai_smoke_test" "${SWEET_MODEL_PATH}"
