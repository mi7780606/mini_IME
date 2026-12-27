#include "llama.h"

#include <algorithm>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

static void batch_set_tokens(llama_batch & batch, const llama_token * tokens, int32_t n_tokens, llama_pos pos0) {
    batch.n_tokens = n_tokens;
    for (int32_t i = 0; i < n_tokens; ++i) {
        batch.token[i]     = tokens[i];
        batch.pos[i]       = pos0 + i;
        batch.n_seq_id[i]  = 1;
        batch.seq_id[i][0] = 0;
        batch.logits[i]    = (i == n_tokens - 1) ? 1 : 0;
    }
}

static size_t find_stop_offset(const std::string & text) {
    const size_t n = text.size();
    for (size_t i = 0; i < n; ++i) {
        const unsigned char c = static_cast<unsigned char>(text[i]);
        if (c == '\n' || c == '\r' || c == '\0') return i;
        if (c == 0xEE && i + 2 < n) {
            const unsigned char c1 = static_cast<unsigned char>(text[i + 1]);
            const unsigned char c2 = static_cast<unsigned char>(text[i + 2]);
            if (c1 == 0xB8 && (c2 >= 0x80 && c2 <= 0x8F)) return i;
        }
    }
    return std::string::npos;
}

static std::string run_convert_with_lcp(
        llama_model * model,
        llama_context * ctx,
        llama_batch & batch,
        llama_sampler * sampler,
        std::vector<llama_token> & cached_tokens,
        const std::string & prompt,
        int32_t max_tokens) {
    const llama_vocab * vocab = llama_model_get_vocab(model);
    const int32_t needed = -llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, true, false);
    if (needed <= 0) {
        std::fprintf(stderr, "ERROR: needed=%d\n", needed);
        return "";
    }
    std::vector<llama_token> tokens((size_t) needed);
    const int32_t n_tok = llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), tokens.data(), needed, true, false);
    std::printf("Prompt tokens (%d):", n_tok);
    for (int i = 0; i < n_tok; ++i) std::printf(" %d", tokens[i]);
    std::printf("\n");

    size_t lcp = 0;
    const size_t max_lcp = std::min(cached_tokens.size(), (size_t) (n_tok - 1));
    while (lcp < max_lcp && cached_tokens[lcp] == tokens[lcp]) {
        ++lcp;
    }
    if (lcp > 0) {
        if (!llama_kv_cache_seq_rm(ctx, 0, (llama_pos) lcp, -1)) {
            llama_kv_cache_clear(ctx);
            lcp = 0;
        }
    } else {
        llama_kv_cache_clear(ctx);
    }
    cached_tokens.resize(lcp);
    std::printf("KV-LCP reused: %zu / %d tokens\n", lcp, n_tok);

    batch_set_tokens(batch, tokens.data() + lcp, n_tok - (int32_t) lcp, (llama_pos) lcp);
    int32_t st = llama_decode(ctx, batch);
    if (st != 0) {
        std::fprintf(stderr, "ERROR: prompt llama_decode status=%d\n", st);
        cached_tokens.clear();
        llama_kv_cache_clear(ctx);
        return "";
    }
    cached_tokens.insert(cached_tokens.end(), tokens.begin() + (std::ptrdiff_t) lcp, tokens.end());

    const llama_token eos = llama_vocab_eos(vocab);
    std::string generated;
    llama_pos pos = n_tok;
    std::printf("Generated tokens:");
    for (int32_t step = 0; step < max_tokens; ++step) {
        const llama_token tok = llama_sampler_sample(sampler, ctx, -1);
        std::printf(" %d", tok);
        if (tok == eos || llama_vocab_is_eog(vocab, tok)) {
            std::printf(" [EOG]\n");
            break;
        }
        char buf[256];
        int32_t len = llama_token_to_piece(vocab, tok, buf, (int32_t) sizeof(buf), 0, false);
        if (len > 0) {
            generated.append(buf, (size_t) len);
            size_t stop = find_stop_offset(generated);
            if (stop != std::string::npos) {
                generated.resize(stop);
                std::printf(" [STOP_TAG]\n");
                break;
            }
        }
        if (step + 1 >= max_tokens) {
            std::printf(" [MAX]\n");
            break;
        }
        batch_set_tokens(batch, &tok, 1, pos++);
        st = llama_decode(ctx, batch);
        if (st != 0) {
            std::fprintf(stderr, "\nERROR: step llama_decode status=%d\n", st);
            cached_tokens.clear();
            llama_kv_cache_clear(ctx);
            return "";
        }
        cached_tokens.push_back(tok);
    }
    return generated;
}

int main(int argc, char ** argv) {
    if (argc < 2) {
        std::fprintf(stderr, "Usage: %s <model.gguf>\n", argv[0]);
        return 2;
    }
    llama_backend_init();

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model * model = llama_model_load_from_file(argv[1], mp);
    if (!model) {
        std::fprintf(stderr, "ERROR: failed to load %s\n", argv[1]);
        return 1;
    }

    const llama_vocab * vocab = llama_model_get_vocab(model);
    const int32_t train_ctx = llama_model_n_ctx_train(model);
    int32_t n_ctx = 512;
    if (train_ctx > 0 && n_ctx > train_ctx) {
        n_ctx = train_ctx;
    }
    char desc[128] = "unknown";
    llama_model_desc(model, desc, sizeof(desc));
    std::printf("Loaded model: desc=%s vocab=%d bos=%d eos=%d add_bos=%d is_eog(3)=%d n_ctx=%d/%d\n",
                desc,
                llama_vocab_n_tokens(vocab),
                llama_vocab_bos(vocab),
                llama_vocab_eos(vocab),
                llama_vocab_get_add_bos(vocab) ? 1 : 0,
                llama_vocab_is_eog(vocab, 3) ? 1 : 0,
                n_ctx,
                train_ctx);

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = (uint32_t) n_ctx;
    cp.n_ubatch = (uint32_t) std::min<int32_t>(n_ctx, 256);
    cp.n_seq_max = 1;
    cp.n_threads = 4;
    cp.n_threads_batch = 4;
    cp.no_perf = true;
    llama_context * ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        std::fprintf(stderr, "ERROR: failed to create llama_context\n");
        llama_model_free(model);
        return 1;
    }
    llama_batch batch = llama_batch_init(n_ctx, 0, 1);
    llama_sampler_chain_params sp = llama_sampler_chain_default_params();
    sp.no_perf = true;
    llama_sampler * sampler = llama_sampler_chain_init(sp);
    llama_sampler_chain_add(sampler, llama_sampler_init_greedy());

    std::vector<llama_token> cached_tokens;

    // Test 1: v3 context prompt (exact same prompt as Settings test screen!)
    const std::string p1 = "\xEE\xB8\x82今日は天気がいいので\xEE\xB8\x80コウエンニサンポ\xEE\xB8\x81";
    const std::string out1 = run_convert_with_lcp(model, ctx, batch, sampler, cached_tokens, p1, 48);
    std::printf("TEST 1 OUTPUT: [%s]\n", out1.c_str());

    // Test 2: Sequential prefix extension sharing left context + reading (exercises KV-LCP & Engram token tracking!)
    const std::string p2 = "\xEE\xB8\x82今日は天気がいいので\xEE\xB8\x80コウエンニサンポニイキタイ\xEE\xB8\x81";
    const std::string out2 = run_convert_with_lcp(model, ctx, batch, sampler, cached_tokens, p2, 48);
    std::printf("TEST 2 (KV-LCP) OUTPUT: [%s]\n", out2.c_str());

    // Test 3: No-context short reading (model card example)
    const std::string p3 = "\xEE\xB8\x80キョウトデハタラク\xEE\xB8\x81";
    const std::string out3 = run_convert_with_lcp(model, ctx, batch, sampler, cached_tokens, p3, 32);
    std::printf("TEST 3 OUTPUT: [%s]\n", out3.c_str());

    // Test 4: Verify KV-LCP output matches a cold-cache evaluation on p2 (crucial for Engram correctness!)
    cached_tokens.clear();
    llama_kv_cache_clear(ctx);
    const std::string out2_cold = run_convert_with_lcp(model, ctx, batch, sampler, cached_tokens, p2, 48);
    std::printf("TEST 4 (COLD p2) OUTPUT: [%s]\n", out2_cold.c_str());

    llama_batch_free(batch);
    llama_sampler_free(sampler);
    llama_free(ctx);
    llama_model_free(model);

    if (out1.empty() || out2.empty() || out3.empty() || out2_cold.empty()) {
        std::fprintf(stderr, "FAIL: Empty conversion output!\n");
        return 1;
    }
    if (out2 != out2_cold) {
        std::fprintf(stderr, "FAIL: KV-LCP output [%s] diverged from cold output [%s]!\n",
                     out2.c_str(), out2_cold.c_str());
        return 1;
    }
    std::printf("PASS: End-to-end inference & KV-LCP exact-match verification succeeded for %s!\n", argv[1]);
    return 0;
}
