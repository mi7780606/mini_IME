#include <jni.h>
#include <android/log.h>

#include "llama.h"

#include <algorithm>
#include <atomic>
#include <climits>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#define LOG_TAG "MiniIme.ZenzaiJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr jsize kMaxPromptBytes = 16384;
constexpr int32_t kMaxPromptTokens = 4096;
constexpr int32_t kMaxPieceBytes = 4096;
constexpr size_t kMaxGeneratedBytes = 16384;

std::string sanitize_ascii(const std::string & in) {
    std::string out;
    out.reserve(in.size());
    for (unsigned char c : in) {
        if (c >= 0x20 && c <= 0x7E) {
            out.push_back(static_cast<char>(c));
        } else {
            out.push_back('?');
        }
    }
    return out;
}

void sanitize_ascii_inplace(char * buf, size_t maxLen) {
    if (buf == nullptr || maxLen == 0) return;
    buf[maxLen - 1] = '\0';
    for (size_t i = 0; i < maxLen && buf[i] != '\0'; ++i) {
        const unsigned char c = static_cast<unsigned char>(buf[i]);
        if (c < 0x20 || c > 0x7E) {
            buf[i] = '?';
        }
    }
}

std::once_flag g_backend_once;
std::mutex g_engine_mutex;

llama_model * g_model = nullptr;
llama_context * g_ctx = nullptr;
llama_batch g_batch{};
bool g_batch_allocated = false;
int32_t g_batch_cap = 0;
llama_sampler * g_sampler = nullptr;
int32_t g_n_ctx = 512;
int32_t g_n_threads = 2;
std::string g_last_diag;

// Mirrors the exact token sequence currently stored in seq 0 of the llama KV cache,
// enabling longest-common-prefix (LCP) KV cache reuse across consecutive keystrokes.
// In azooKey/llama.cpp (feat/zenz-hc4-gguf), Engram models also track token IDs inside
// each KV cell, so llama_kv_cache_seq_rm(g_ctx, 0, lcp, -1) preserves exact Engram history.
std::vector<llama_token> g_cached_tokens;

// Lock-free generation counter synchronized directly with Kotlin's AtomicLong.
// A generation < 0 indicates a manual diagnostic request not aborted by normal typing events,
// while monotonic g_abort_epoch deterministically interrupts ALL waiting and running inferences
// (including diagnostics) across model unload/reload without any boolean reset race window.
std::atomic<int64_t> g_latest_generation{0};
std::atomic<int64_t> g_running_generation{0};
std::atomic<uint64_t> g_abort_epoch{0};
std::atomic<uint64_t> g_running_abort_epoch{0};

bool is_cancelled(int64_t generation, uint64_t entry_epoch) {
    if (g_abort_epoch.load(std::memory_order_acquire) != entry_epoch) {
        return true;
    }
    if (generation < 0) {
        return false;
    }
    return g_latest_generation.load(std::memory_order_acquire) != generation;
}

bool zenzai_abort_callback(void * /*user_data*/) {
    if (g_abort_epoch.load(std::memory_order_acquire) !=
        g_running_abort_epoch.load(std::memory_order_acquire)) {
        return true;
    }
    const int64_t running = g_running_generation.load(std::memory_order_acquire);
    if (running < 0) {
        return false;
    }
    return g_latest_generation.load(std::memory_order_acquire) != running;
}

void clear_kv_cache_locked() {
    g_cached_tokens.clear();
    if (g_ctx != nullptr) {
        llama_kv_cache_clear(g_ctx);
    }
}

// Preserves valid evaluated prefix [0, keep_len) when a decode is aborted mid-flight;
// falls back to full cache clear only if sequence rollback fails.
void rollback_kv_cache_locked(size_t keep_len) {
    if (g_ctx == nullptr || keep_len == 0) {
        clear_kv_cache_locked();
        return;
    }
    if (keep_len > g_cached_tokens.size()) {
        keep_len = g_cached_tokens.size();
    }
    if (!llama_kv_cache_seq_rm(g_ctx, 0, static_cast<llama_pos>(keep_len), -1)) {
        clear_kv_cache_locked();
        return;
    }
    g_cached_tokens.resize(keep_len);
}

void unload_locked() {
    g_cached_tokens.clear();
    if (g_batch_allocated) {
        llama_batch_free(g_batch);
        g_batch = {};
        g_batch_allocated = false;
        g_batch_cap = 0;
    }
    if (g_sampler != nullptr) {
        llama_sampler_free(g_sampler);
        g_sampler = nullptr;
    }
    if (g_ctx != nullptr) {
        llama_free(g_ctx);
        g_ctx = nullptr;
    }
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
}

void batch_set_tokens(llama_batch & batch, const llama_token * tokens, int32_t n_tokens, llama_pos pos0) {
    batch.n_tokens = n_tokens;
    for (int32_t i = 0; i < n_tokens; ++i) {
        batch.token[i]     = tokens[i];
        batch.pos[i]       = pos0 + i;
        batch.n_seq_id[i]  = 1;
        batch.seq_id[i][0] = 0;
        batch.logits[i]    = (i == n_tokens - 1) ? 1 : 0;
    }
}

// Single-pass tokenization using a pre-sized buffer (retries once only if the buffer is too small).
int32_t tokenize_single_pass(
        const llama_vocab * vocab,
        const std::string & text,
        std::vector<llama_token> & outTokens) {
    if (text.empty() || text.size() > static_cast<size_t>(kMaxPromptBytes)) {
        outTokens.clear();
        return -1;
    }
    const size_t initialCap = std::min<size_t>(
            std::max<size_t>(text.size() + 16, 64),
            static_cast<size_t>(kMaxPromptTokens));
    outTokens.resize(initialCap);
    int32_t n = llama_tokenize(
            vocab,
            text.c_str(),
            static_cast<int32_t>(text.size()),
            outTokens.data(),
            static_cast<int32_t>(outTokens.size()),
            /*add_special=*/true,
            /*parse_special=*/false);
    if (n < 0) {
        if (n == INT32_MIN) {
            outTokens.clear();
            return -1;
        }
        const int32_t needed = -n;
        if (needed <= 0 || needed > kMaxPromptTokens) {
            outTokens.clear();
            return -1;
        }
        outTokens.resize(static_cast<size_t>(needed));
        n = llama_tokenize(
                vocab,
                text.c_str(),
                static_cast<int32_t>(text.size()),
                outTokens.data(),
                needed,
                /*add_special=*/true,
                /*parse_special=*/false);
    }
    if (n <= 0 || n > kMaxPromptTokens) {
        outTokens.clear();
        return -1;
    }
    outTokens.resize(static_cast<size_t>(n));
    return n;
}

// Advances offset forward to the next valid UTF-8 codepoint boundary.
size_t next_utf8_boundary(const std::string & s, size_t offset) {
    size_t i = std::min(offset, s.size());
    while (i < s.size() && (static_cast<unsigned char>(s[i]) & 0xC0) == 0x80) {
        ++i;
    }
    return i;
}

// Detects Zenzai PUA control tokens U+EE00..U+EE0F (UTF-8: 0xEE 0xB8 0x80..0x8F) or newlines
size_t find_stop_offset(const std::string & text) {
    const size_t n = text.size();
    for (size_t i = 0; i < n; ++i) {
        const unsigned char c = static_cast<unsigned char>(text[i]);
        if (c == '\n' || c == '\r' || c == '\0') {
            return i;
        }
        if (c == 0xEE && i + 2 < n) {
            const unsigned char c1 = static_cast<unsigned char>(text[i + 1]);
            const unsigned char c2 = static_cast<unsigned char>(text[i + 2]);
            if (c1 == 0xB8 && (c2 >= 0x80 && c2 <= 0x8F)) {
                return i;
            }
        }
    }
    return std::string::npos;
}

// Prompt prefill scales well up to 4 threads, while autoregressive 1-token GEMV on small models
// avoids big.LITTLE efficiency-core barrier stalls by honoring the caller's thread count (default 2).
int32_t resolve_batch_threads(int32_t decode_threads) {
    if (decode_threads <= 2) {
        return std::min<int32_t>(decode_threads * 2, 4);
    }
    return decode_threads;
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_io_github_miniime_keyboard_engine_ZenzaiJni_nativeForceAbort(
        JNIEnv * /*env*/,
        jclass /*clazz*/) {
    g_abort_epoch.fetch_add(1, std::memory_order_acq_rel);
}

JNIEXPORT jboolean JNICALL
Java_io_github_miniime_keyboard_engine_ZenzaiJni_nativeLoadModel(
        JNIEnv * env,
        jclass /*clazz*/,
        jstring jModelPath,
        jint threads,
        jint contextSize) {
    if (jModelPath == nullptr) {
        return JNI_FALSE;
    }
    const char * pathChars = env->GetStringUTFChars(jModelPath, nullptr);
    if (pathChars == nullptr) {
        return JNI_FALSE;
    }
    std::string modelPath(pathChars);
    env->ReleaseStringUTFChars(jModelPath, pathChars);

    std::call_once(g_backend_once, []() {
        llama_backend_init();
    });

    // Advance abort epoch BEFORE locking mutex so every in-flight or waiting inference exits cleanly
    g_abort_epoch.fetch_add(1, std::memory_order_acq_rel);
    std::lock_guard<std::mutex> lock(g_engine_mutex);

    unload_locked();

    const int32_t clampedThreads = std::max<int32_t>(1, std::min<int32_t>(threads, 8));
    const int32_t batchThreads = resolve_batch_threads(clampedThreads);
    int32_t clampedCtx = std::max<int32_t>(128, std::min<int32_t>(contextSize, 2048));

    llama_model_params modelParams = llama_model_default_params();
    modelParams.n_gpu_layers = 0; // CPU-only for universal Android stability & fast small-model startup

    llama_model * model = llama_model_load_from_file(modelPath.c_str(), modelParams);
    if (model == nullptr) {
        g_last_diag = "load_model_failed";
        LOGE("Failed to load GGUF model from %s", modelPath.c_str());
        return JNI_FALSE;
    }

    // Clamp context window to the model's native training context (e.g. 256 for zenz-v3.5-xsmall)
    const int32_t trainCtx = llama_model_n_ctx_train(model);
    if (trainCtx > 0 && clampedCtx > trainCtx) {
        clampedCtx = trainCtx;
    }

    llama_context_params ctxParams = llama_context_default_params();
    ctxParams.n_ctx = static_cast<uint32_t>(clampedCtx);
    ctxParams.n_batch = static_cast<uint32_t>(clampedCtx);
    ctxParams.n_ubatch = static_cast<uint32_t>(std::min<int32_t>(clampedCtx, 256));
    ctxParams.n_seq_max = 1;
    ctxParams.n_threads = clampedThreads;
    ctxParams.n_threads_batch = batchThreads;
    ctxParams.no_perf = true;
    ctxParams.abort_callback = zenzai_abort_callback;
    ctxParams.abort_callback_data = nullptr;

    llama_context * ctx = llama_init_from_model(model, ctxParams);
    if (ctx == nullptr) {
        g_last_diag = "create_context_failed";
        LOGE("Failed to create llama_context for model %s", modelPath.c_str());
        llama_model_free(model);
        return JNI_FALSE;
    }

    llama_batch batch = llama_batch_init(clampedCtx, /*embd=*/0, /*n_seq_max=*/1);
    if (batch.token == nullptr || batch.pos == nullptr || batch.n_seq_id == nullptr || batch.seq_id == nullptr || batch.logits == nullptr) {
        g_last_diag = "batch_init_failed";
        LOGE("Failed to allocate llama_batch");
        llama_batch_free(batch);
        llama_free(ctx);
        llama_model_free(model);
        return JNI_FALSE;
    }

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    sparams.no_perf = true;
    llama_sampler * sampler = llama_sampler_chain_init(sparams);
    llama_sampler * greedy = llama_sampler_init_greedy();
    if (sampler == nullptr || greedy == nullptr) {
        if (greedy != nullptr) {
            llama_sampler_free(greedy);
        }
        if (sampler != nullptr) {
            llama_sampler_free(sampler);
        }
        llama_batch_free(batch);
        llama_free(ctx);
        llama_model_free(model);
        g_last_diag = "sampler_init_failed";
        LOGE("Failed to initialize llama_sampler");
        return JNI_FALSE;
    }
    llama_sampler_chain_add(sampler, greedy);

    g_model = model;
    g_ctx = ctx;
    g_batch = batch;
    g_batch_allocated = true;
    g_batch_cap = clampedCtx;
    g_sampler = sampler;
    g_n_ctx = clampedCtx;
    g_n_threads = clampedThreads;
    g_cached_tokens.clear();

    const llama_vocab * vocab = llama_model_get_vocab(model);
    char descBuf[96] = "unknown";
    llama_model_desc(model, descBuf, sizeof(descBuf));
    sanitize_ascii_inplace(descBuf, sizeof(descBuf));
    char diagBuf[256];
    std::snprintf(
            diagBuf,
            sizeof(diagBuf),
            "loaded(%s,vocab=%d,bos=%d,eos=%d,add_bos=%d,ctx=%d/%d,th=%d/%d)",
            descBuf,
            vocab ? llama_vocab_n_tokens(vocab) : -1,
            vocab ? llama_vocab_bos(vocab) : -1,
            vocab ? llama_vocab_eos(vocab) : -1,
            vocab ? (llama_vocab_get_add_bos(vocab) ? 1 : 0) : -1,
            g_n_ctx,
            trainCtx,
            g_n_threads,
            batchThreads);
    g_last_diag = diagBuf;
    LOGI("Loaded Zenzai GGUF model: %s", diagBuf);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_io_github_miniime_keyboard_engine_ZenzaiJni_nativeUnloadModel(
        JNIEnv * /*env*/,
        jclass /*clazz*/) {
    g_abort_epoch.fetch_add(1, std::memory_order_acq_rel);
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    unload_locked();
    g_last_diag = "unloaded";
    LOGI("Unloaded Zenzai GGUF model");
}

JNIEXPORT jboolean JNICALL
Java_io_github_miniime_keyboard_engine_ZenzaiJni_nativeSetThreads(
        JNIEnv * /*env*/,
        jclass /*clazz*/,
        jint threads) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    if (g_ctx == nullptr) {
        return JNI_FALSE;
    }
    const int32_t clampedThreads = std::max<int32_t>(1, std::min<int32_t>(threads, 8));
    const int32_t batchThreads = resolve_batch_threads(clampedThreads);
    llama_set_n_threads(g_ctx, clampedThreads, batchThreads);
    g_n_threads = clampedThreads;
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_io_github_miniime_keyboard_engine_ZenzaiJni_nativeSetLatestGeneration(
        JNIEnv * /*env*/,
        jclass /*clazz*/,
        jlong generation) {
    g_latest_generation.store(static_cast<int64_t>(generation), std::memory_order_release);
}

JNIEXPORT jbyteArray JNICALL
Java_io_github_miniime_keyboard_engine_ZenzaiJni_nativeConvert(
        JNIEnv * env,
        jclass /*clazz*/,
        jbyteArray jPromptUtf8,
        jint maxTokens,
        jlong generation) {
    if (jPromptUtf8 == nullptr) {
        return nullptr;
    }

    const uint64_t entryEpoch = g_abort_epoch.load(std::memory_order_acquire);
    const int64_t reqGen = static_cast<int64_t>(generation);
    if (is_cancelled(reqGen, entryEpoch)) {
        return nullptr;
    }

    const jsize promptLen = env->GetArrayLength(jPromptUtf8);
    if (promptLen <= 0 || promptLen > kMaxPromptBytes) {
        return nullptr;
    }

    std::string prompt(static_cast<size_t>(promptLen), '\0');
    env->GetByteArrayRegion(jPromptUtf8, 0, promptLen, reinterpret_cast<jbyte *>(prompt.data()));

    std::lock_guard<std::mutex> lock(g_engine_mutex);
    if (g_model == nullptr || g_ctx == nullptr || !g_batch_allocated || g_sampler == nullptr) {
        g_last_diag = "model_not_loaded";
        return nullptr;
    }
    if (is_cancelled(reqGen, entryEpoch)) {
        g_last_diag = "cancelled_before_run";
        return nullptr;
    }

    g_running_abort_epoch.store(entryEpoch, std::memory_order_release);
    g_running_generation.store(reqGen, std::memory_order_release);

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    if (vocab == nullptr) {
        g_last_diag = "vocab_null";
        return nullptr;
    }

    const int32_t maxAllowedGen = std::max<int32_t>(32, std::min<int32_t>(g_n_ctx / 2, 160));
    int32_t clampedMaxTokens = std::max<int32_t>(4, std::min<int32_t>(maxTokens, maxAllowedGen));

    // Single-pass tokenization; if prompt exceeds n_ctx, trim left context cleanly for both
    // V3/sweet-zenz (\uEE02<ctx>\uEE00<in>\uEE01) and V2 (\uEE00<in>\uEE02<ctx>\uEE01).
    std::vector<llama_token> promptTokens;
    int32_t tokenized = tokenize_single_pass(vocab, prompt, promptTokens);
    if (tokenized <= 0) {
        char buf[96];
        std::snprintf(buf, sizeof(buf), "tokenize_err(%d)", tokenized);
        g_last_diag = buf;
        return nullptr;
    }

    if (tokenized + clampedMaxTokens >= g_n_ctx) {
        // UTF-8 bytes for U+EE00 (INPUT_TAG), U+EE01 (OUTPUT_TAG), and U+EE02 (CONTEXT_TAG)
        const std::string inputTag("\xEE\xB8\x80", 3);
        const std::string outputTag("\xEE\xB8\x81", 3);
        const std::string contextTag("\xEE\xB8\x82", 3);
        const size_t inputPos = prompt.find(inputTag);
        if (inputPos != std::string::npos && inputPos > 0) {
            // V3 / sweet-zenz format: context precedes INPUT_TAG
            std::string trimmedPrompt = prompt;
            for (int attempt = 0; attempt < 4 && tokenized + clampedMaxTokens >= g_n_ctx; ++attempt) {
                const size_t curInputPos = trimmedPrompt.find(inputTag);
                if (curInputPos == std::string::npos || curInputPos == 0) {
                    break;
                }
                if (attempt < 3 && trimmedPrompt.rfind(contextTag, 0) == 0 && curInputPos > 6) {
                    const size_t ctxLen = curInputPos - 3;
                    const size_t dropBytes = next_utf8_boundary(trimmedPrompt, 3 + ctxLen / 2);
                    if (dropBytes < curInputPos) {
                        trimmedPrompt = contextTag + trimmedPrompt.substr(dropBytes);
                    } else {
                        trimmedPrompt = trimmedPrompt.substr(curInputPos);
                    }
                } else {
                    trimmedPrompt = trimmedPrompt.substr(curInputPos);
                }
                tokenized = tokenize_single_pass(vocab, trimmedPrompt, promptTokens);
                if (tokenized <= 0) {
                    break;
                }
            }
        } else if (inputPos == 0) {
            // V2 format: \uEE00<input>\uEE02<context>\uEE01 -> trim between CONTEXT_TAG and OUTPUT_TAG
            std::string trimmedPrompt = prompt;
            for (int attempt = 0; attempt < 4 && tokenized + clampedMaxTokens >= g_n_ctx; ++attempt) {
                const size_t curCtxPos = trimmedPrompt.find(contextTag);
                const size_t curOutPos = trimmedPrompt.find(outputTag);
                if (curCtxPos == std::string::npos || curOutPos == std::string::npos || curOutPos <= curCtxPos + 3) {
                    break;
                }
                if (attempt < 3 && curOutPos - (curCtxPos + 3) > 3) {
                    const size_t ctxLen = curOutPos - (curCtxPos + 3);
                    const size_t dropBytes = next_utf8_boundary(trimmedPrompt, curCtxPos + 3 + ctxLen / 2);
                    if (dropBytes < curOutPos) {
                        trimmedPrompt = trimmedPrompt.substr(0, curCtxPos + 3) + trimmedPrompt.substr(dropBytes);
                    } else {
                        trimmedPrompt = trimmedPrompt.substr(0, curCtxPos) + trimmedPrompt.substr(curOutPos);
                    }
                } else {
                    trimmedPrompt = trimmedPrompt.substr(0, curCtxPos) + trimmedPrompt.substr(curOutPos);
                }
                tokenized = tokenize_single_pass(vocab, trimmedPrompt, promptTokens);
                if (tokenized <= 0) {
                    break;
                }
            }
        }
    }

    if (tokenized <= 0) {
        g_last_diag = "tokenize_trim_err";
        return nullptr;
    }
    if (tokenized + clampedMaxTokens >= g_n_ctx) {
        const int32_t remaining = g_n_ctx - tokenized - 1;
        if (remaining >= 8) {
            clampedMaxTokens = remaining;
        } else {
            g_last_diag = "prompt_exceeds_ctx";
            LOGW("Prompt too long (%d tokens) for n_ctx=%d", tokenized, g_n_ctx);
            return nullptr;
        }
    }

    // Reuse the longest common token prefix (LCP) already evaluated in the KV cache.
    // Always re-evaluate at least the last prompt token so logits at index -1 are valid.
    size_t lcp = 0;
    const size_t maxLcp = std::min(g_cached_tokens.size(), static_cast<size_t>(tokenized - 1));
    while (lcp < maxLcp && g_cached_tokens[lcp] == promptTokens[lcp]) {
        ++lcp;
    }

    if (lcp > 0) {
        if (!llama_kv_cache_seq_rm(g_ctx, 0, static_cast<llama_pos>(lcp), -1)) {
            llama_kv_cache_clear(g_ctx);
            lcp = 0;
        }
    } else {
        llama_kv_cache_clear(g_ctx);
    }
    g_cached_tokens.resize(lcp);

    // Evaluate only the uncached suffix of promptTokens
    const int32_t deltaTokens = tokenized - static_cast<int32_t>(lcp);
    if (deltaTokens <= 0 || deltaTokens > g_batch_cap) {
        clear_kv_cache_locked();
        g_last_diag = "delta_exceeds_batch";
        return nullptr;
    }
    batch_set_tokens(
            g_batch,
            promptTokens.data() + lcp,
            deltaTokens,
            static_cast<llama_pos>(lcp));
    const int32_t promptStatus = llama_decode(g_ctx, g_batch);
    if (promptStatus != 0) {
        // On abort (status > 0), keep the valid [0, lcp) KV prefix instead of wiping the cache!
        if (promptStatus > 0) {
            rollback_kv_cache_locked(lcp);
        } else {
            clear_kv_cache_locked();
        }
        char buf[96];
        std::snprintf(buf, sizeof(buf), "prompt_decode_status(%d,toks=%d,lcp=%zu)", promptStatus, tokenized, lcp);
        g_last_diag = buf;
        return nullptr;
    }
    g_cached_tokens.insert(g_cached_tokens.end(), promptTokens.begin() + static_cast<std::ptrdiff_t>(lcp), promptTokens.end());

    std::string generated;
    generated.reserve(128);

    const llama_token eosTok = llama_vocab_eos(vocab);
    int32_t genCount = 0;
    llama_token firstTok = -1;
    const char * stopReason = "max_tokens";

    llama_pos curPos = tokenized;
    for (int32_t step = 0; step < clampedMaxTokens; ++step) {
        if (is_cancelled(reqGen, entryEpoch)) {
            // Every token currently in g_cached_tokens was cleanly evaluated; preserve KV-LCP!
            g_last_diag = "cancelled_mid_decode";
            return nullptr;
        }

        const llama_token nextTok = llama_sampler_sample(g_sampler, g_ctx, -1);
        if (step == 0) {
            firstTok = nextTok;
        }
        if (nextTok == eosTok || llama_vocab_is_eog(vocab, nextTok) || llama_vocab_is_control(vocab, nextTok)) {
            stopReason = (nextTok == eosTok || llama_vocab_is_eog(vocab, nextTok)) ? "eog" : "control";
            break;
        }

        char pieceBuf[256];
        const int32_t pieceLen = llama_token_to_piece(
                vocab,
                nextTok,
                pieceBuf,
                static_cast<int32_t>(sizeof(pieceBuf)),
                /*lstrip=*/0,
                /*special=*/false);
        if (pieceLen > 0) {
            const size_t safeLen = std::min<size_t>(static_cast<size_t>(pieceLen), sizeof(pieceBuf));
            if (generated.size() + safeLen > kMaxGeneratedBytes) {
                stopReason = "max_bytes";
                break;
            }
            generated.append(pieceBuf, safeLen);
        } else if (pieceLen < 0) {
            if (pieceLen == INT32_MIN) {
                stopReason = "piece_overflow";
                break;
            }
            const int32_t neededPiece = -pieceLen;
            if (neededPiece <= 0 || neededPiece > kMaxPieceBytes) {
                stopReason = "piece_too_large";
                break;
            }
            std::string dynPiece(static_cast<size_t>(neededPiece), '\0');
            const int32_t retryLen = llama_token_to_piece(
                    vocab,
                    nextTok,
                    dynPiece.data(),
                    neededPiece,
                    /*lstrip=*/0,
                    /*special=*/false);
            if (retryLen > 0 && retryLen <= neededPiece) {
                const size_t safeRetryLen = static_cast<size_t>(retryLen);
                if (generated.size() + safeRetryLen > kMaxGeneratedBytes) {
                    stopReason = "max_bytes";
                    break;
                }
                generated.append(dynPiece.data(), safeRetryLen);
            }
        }
        if (!generated.empty()) {
            const size_t stopIdx = find_stop_offset(generated);
            if (stopIdx != std::string::npos) {
                generated.resize(stopIdx);
                stopReason = "pua_or_nl";
                break;
            }
        }
        genCount += 1;

        if (step + 1 >= clampedMaxTokens) {
            break;
        }

        batch_set_tokens(g_batch, &nextTok, 1, curPos);
        curPos += 1;
        const int32_t stepStatus = llama_decode(g_ctx, g_batch);
        if (stepStatus != 0) {
            // On abort (status > 0), roll back only the aborted slot (curPos - 1) so KV-LCP survives!
            if (stepStatus > 0 && curPos > 0) {
                rollback_kv_cache_locked(static_cast<size_t>(curPos - 1));
            } else {
                clear_kv_cache_locked();
            }
            char buf[96];
            std::snprintf(buf, sizeof(buf), "step_decode_status(%d,step=%d)", stepStatus, step);
            g_last_diag = buf;
            return nullptr;
        }
        g_cached_tokens.push_back(nextTok);
    }

    char diagBuf[192];
    std::snprintf(
            diagBuf,
            sizeof(diagBuf),
            "ptok=%d,lcp=%zu,gtok=%d,first=%d,eos=%d,bytes=%zu,stop=%s",
            tokenized,
            lcp,
            genCount,
            firstTok,
            eosTok,
            generated.size(),
            stopReason);
    g_last_diag = diagBuf;

    // Discard non-terminated / overflow decodes so truncated or looping Kanji
    // outputs never replace valid Mozc conversions in Live Conversion.
    if (std::strcmp(stopReason, "max_tokens") == 0 ||
        std::strcmp(stopReason, "max_bytes") == 0 ||
        std::strcmp(stopReason, "piece_overflow") == 0 ||
        std::strcmp(stopReason, "piece_too_large") == 0) {
        LOGW("Zenzai discarded abnormal/non-terminated output: %s", diagBuf);
        return nullptr;
    }

    if (generated.empty()) {
        LOGW("Zenzai empty generation: %s", diagBuf);
        return nullptr;
    }

    jbyteArray outArr = env->NewByteArray(static_cast<jsize>(generated.size()));
    if (outArr == nullptr) {
        return nullptr;
    }
    env->SetByteArrayRegion(
            outArr,
            0,
            static_cast<jsize>(generated.size()),
            reinterpret_cast<const jbyte *>(generated.data()));
    return outArr;
}

JNIEXPORT jstring JNICALL
Java_io_github_miniime_keyboard_engine_ZenzaiJni_nativeGetBackendInfo(
        JNIEnv * env,
        jclass /*clazz*/) {
#if defined(__ARM_FEATURE_DOTPROD)
    std::string info = "azooKey/llama.cpp (zenz-v3.5 HC4/Engram/MoE + Zenzai/sweet-zenz, KV-LCP, arm64-v8.2+dotprod+fp16, 16KB aligned)";
#else
    std::string info = "azooKey/llama.cpp (zenz-v3.5 HC4/Engram/MoE + Zenzai/sweet-zenz, KV-LCP, arm64-v8a CPU, 16KB aligned)";
#endif
    return env->NewStringUTF(info.c_str());
}

JNIEXPORT jstring JNICALL
Java_io_github_miniime_keyboard_engine_ZenzaiJni_nativeGetLastDiag(
        JNIEnv * env,
        jclass /*clazz*/) {
    std::lock_guard<std::mutex> lock(g_engine_mutex);
    const std::string safeDiag = sanitize_ascii(g_last_diag);
    return env->NewStringUTF(safeDiag.c_str());
}

} // extern "C"
