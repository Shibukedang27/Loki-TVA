// JNI wrapper around llama.cpp for Loki's offline model.
// Kotlin side: com.loki.agent.brain.local.LlamaNative
// One model + one context per handle. Every generate call starts from an empty
// KV cache, so calls don't depend on each other.

#include <jni.h>
#include <atomic>
#include <cstring>
#include <string>
#include <vector>
#include "llama.h"

#ifdef __ANDROID__
#include <android/log.h>
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "loki_llm", __VA_ARGS__)
#else
#include <cstdio>
#define LOGE(...) fprintf(stderr, __VA_ARGS__)
#endif

namespace {

struct Handle {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    llama_batch_ext *batch = nullptr;
    int n_batch = 512;
};

std::atomic<bool> g_stop{false};
std::string g_error;

bool abort_cb(void *) { return g_stop.load(); }

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}

// Java's NewStringUTF wants modified UTF-8 and crashes on broken sequences, so
// build the string from UTF-16 instead and drop anything invalid.
jstring to_jstring(JNIEnv *env, const std::string &s) {
    std::u16string out;
    size_t i = 0;
    while (i < s.size()) {
        unsigned char c = s[i];
        uint32_t cp; int len;
        if (c < 0x80) { cp = c; len = 1; }
        else if ((c >> 5) == 6) { cp = c & 0x1f; len = 2; }
        else if ((c >> 4) == 14) { cp = c & 0x0f; len = 3; }
        else if ((c >> 3) == 30) { cp = c & 0x07; len = 4; }
        else { i++; continue; }
        if (i + len > s.size()) break;
        bool ok = true;
        for (int k = 1; k < len; k++) {
            unsigned char cc = s[i + k];
            if ((cc >> 6) != 2) { ok = false; break; }
            cp = (cp << 6) | (cc & 0x3f);
        }
        if (!ok) { i++; continue; }
        i += len;
        if (cp >= 0x10000) {
            cp -= 0x10000;
            out.push_back(char16_t(0xD800 + (cp >> 10)));
            out.push_back(char16_t(0xDC00 + (cp & 0x3ff)));
        } else out.push_back(char16_t(cp));
    }
    return env->NewString(reinterpret_cast<const jchar *>(out.data()), (jsize) out.size());
}

// how many bytes at the end of s are an unfinished UTF-8 character
size_t incomplete_tail(const std::string &s) {
    for (size_t back = 1; back <= 4 && back <= s.size(); back++) {
        unsigned char c = s[s.size() - back];
        if ((c >> 6) == 2) continue;          // continuation byte, keep looking
        int need = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : (c >> 3) == 30 ? 4 : 1;
        return need > (int) back ? back : 0;
    }
    return 0;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_loki_agent_brain_local_LlamaNative_nLoad(JNIEnv *env, jobject, jstring path, jint n_ctx, jint n_threads) {
    static bool backend = false;
    if (!backend) {
        llama_log_set([](ggml_log_level level, const char *text, void *) {
            if (level >= GGML_LOG_LEVEL_ERROR) LOGE("%s", text);
        }, nullptr);
        llama_backend_init();
        backend = true;
    }
    g_error.clear();
    std::string p = jstr(env, path);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;   // CPU only
    llama_model *model = llama_model_load_from_file(p.c_str(), mp);
    if (!model) { g_error = "could not load the model file"; return 0; }

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = n_threads;
    cp.n_threads_batch = n_threads;
    cp.abort_callback = abort_cb;
    cp.abort_callback_data = nullptr;
    llama_context *ctx = llama_init_from_model(model, cp);
    if (!ctx) { llama_model_free(model); g_error = "not enough memory for the context"; return 0; }

    auto *h = new Handle();
    h->model = model;
    h->ctx = ctx;
    h->batch = llama_batch_ext_init(ctx);
    h->n_batch = 512;
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT jstring JNICALL
Java_com_loki_agent_brain_local_LlamaNative_nLastError(JNIEnv *env, jobject) {
    return to_jstring(env, g_error);
}

JNIEXPORT jstring JNICALL
Java_com_loki_agent_brain_local_LlamaNative_nChatTemplate(JNIEnv *env, jobject, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    const char *t = h ? llama_model_chat_template(h->model, nullptr) : nullptr;
    return to_jstring(env, t ? t : "");
}

// Formats messages with the template stored in the model file. Returns "" if the
// model has no template llama.cpp understands (Kotlin then uses its own format).
JNIEXPORT jstring JNICALL
Java_com_loki_agent_brain_local_LlamaNative_nApplyTemplate(JNIEnv *env, jobject, jlong ptr,
                                                           jobjectArray roles, jobjectArray contents) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    const char *tmpl = h ? llama_model_chat_template(h->model, nullptr) : nullptr;
    if (!tmpl) return to_jstring(env, "");
    jsize n = env->GetArrayLength(roles);
    std::vector<std::string> r(n), c(n);
    std::vector<llama_chat_message> msgs(n);
    size_t total = 0;
    for (jsize i = 0; i < n; i++) {
        r[i] = jstr(env, (jstring) env->GetObjectArrayElement(roles, i));
        c[i] = jstr(env, (jstring) env->GetObjectArrayElement(contents, i));
        total += c[i].size();
    }
    for (jsize i = 0; i < n; i++) msgs[i] = {r[i].c_str(), c[i].c_str()};
    std::vector<char> buf(total * 2 + 512);
    int len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
    if (len > (int) buf.size()) {
        buf.resize(len + 1);
        len = llama_chat_apply_template(tmpl, msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
    }
    if (len < 0) return to_jstring(env, "");
    return to_jstring(env, std::string(buf.data(), len));
}

JNIEXPORT jint JNICALL
Java_com_loki_agent_brain_local_LlamaNative_nCountTokens(JNIEnv *env, jobject, jlong ptr, jstring text) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (!h) return -1;
    std::string t = jstr(env, text);
    const llama_vocab *vocab = llama_model_get_vocab(h->model);
    return -llama_tokenize(vocab, t.c_str(), (int32_t) t.size(), nullptr, 0, true, true);
}

// Runs the already formatted prompt and returns the reply. Errors come back as a
// string starting with "\u0000ERR:" so Kotlin can tell them apart from text.
JNIEXPORT jstring JNICALL
Java_com_loki_agent_brain_local_LlamaNative_nGenerate(JNIEnv *env, jobject, jlong ptr, jstring jprompt,
                                                      jint max_tokens, jfloat temp, jint seed) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (!h) return to_jstring(env, std::string("\0ERR:model not loaded", 21));
    g_stop = false;
    std::string prompt = jstr(env, jprompt);
    const llama_vocab *vocab = llama_model_get_vocab(h->model);
    llama_memory_clear(llama_get_memory(h->ctx), true);

    int n = -llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), nullptr, 0, true, true);
    std::vector<llama_token> toks(n);
    if (llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), toks.data(), n, true, true) < 0)
        return to_jstring(env, std::string("\0ERR:could not tokenize", 23));
    int n_ctx = (int) llama_n_ctx(h->ctx);
    if (n + max_tokens > n_ctx)
        return to_jstring(env, std::string("\0ERR:prompt too long for the context", 36));

    // prompt in chunks of n_batch
    int pos = 0;
    while (pos < n) {
        int len = std::min(h->n_batch, n - pos);
        llama_batch_ext_clear(h->batch);
        for (int i = 0; i < len; i++) {
            int idx = llama_batch_ext_add_token(h->batch, 0, toks[pos + i]);
            llama_pos p = pos + i;
            llama_batch_ext_set_pos(h->batch, idx, &p);
        }
        if (pos + len == n) llama_batch_ext_set_output_logits(h->batch, len - 1, true);
        int ret = llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch);
        if (ret != 0) return to_jstring(env, std::string("\0ERR:", 5) + (g_stop ? "stopped" : "decode failed " + std::to_string(ret)));
        pos += len;
    }

    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temp <= 0.0f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(seed < 0 ? LLAMA_DEFAULT_SEED : (uint32_t) seed));
    }

    std::string out;
    for (int i = 0; i < max_tokens && !g_stop; i++) {
        llama_token t = llama_sampler_sample(smpl, h->ctx, -1);
        if (llama_vocab_is_eog(vocab, t)) break;
        char buf[256];
        int m = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, false);
        if (m > 0) out.append(buf, m);
        llama_batch_ext_clear(h->batch);
        int idx = llama_batch_ext_add_token(h->batch, 0, t);
        llama_pos p = pos++;
        llama_batch_ext_set_pos(h->batch, idx, &p);
        llama_batch_ext_set_output_logits(h->batch, idx, true);
        if (pos >= n_ctx) break;
        if (llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, h->batch) != 0) break;
    }
    llama_sampler_free(smpl);
    out.resize(out.size() - incomplete_tail(out));
    return to_jstring(env, out);
}

JNIEXPORT void JNICALL
Java_com_loki_agent_brain_local_LlamaNative_nStop(JNIEnv *, jobject) { g_stop = true; }

JNIEXPORT void JNICALL
Java_com_loki_agent_brain_local_LlamaNative_nFree(JNIEnv *, jobject, jlong ptr) {
    auto *h = reinterpret_cast<Handle *>(ptr);
    if (!h) return;
    if (h->batch) llama_batch_ext_free(h->batch);
    if (h->ctx) llama_free(h->ctx);
    if (h->model) llama_model_free(h->model);
    delete h;
}

} // extern "C"
