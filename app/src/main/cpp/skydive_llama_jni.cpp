#include <jni.h>
#include <android/log.h>

#include <atomic>
#include <mutex>
#include <string>
#include <vector>
#include <algorithm>

#include "llama.h"

#define LOG_TAG "SkydiveLlama"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {

std::mutex g_mutex;
std::atomic<bool> g_cancel{false};
std::atomic<bool> g_backend_ready{false};
std::atomic<bool> g_loaded{false};

llama_model * g_model = nullptr;
llama_context * g_context = nullptr;
llama_sampler * g_sampler = nullptr;
llama_batch_ext * g_batch = nullptr;
int32_t g_n_batch = 512;
int32_t g_n_ctx = 4096;
bool g_gpu_requested = false;
bool g_gpu_active = false;

bool abort_cb(void * /*data*/) {
    return g_cancel.load();
}

void llama_log_cb(enum ggml_log_level level, const char * text, void * /*user*/) {
    if (level >= GGML_LOG_LEVEL_ERROR && text != nullptr) {
        LOGE("%s", text);
    }
}

void unload_locked() {
    if (g_batch != nullptr) {
        llama_batch_ext_free(g_batch);
        g_batch = nullptr;
    }
    if (g_sampler != nullptr) {
        llama_sampler_free(g_sampler);
        g_sampler = nullptr;
    }
    if (g_context != nullptr) {
        llama_free(g_context);
        g_context = nullptr;
    }
    if (g_model != nullptr) {
        llama_model_free(g_model);
        g_model = nullptr;
    }
    g_gpu_active = false;
    g_loaded.store(false);
}

bool ensure_backend_locked() {
    if (g_backend_ready.load()) {
        return true;
    }
    llama_log_set(llama_log_cb, nullptr);
    llama_backend_init();
    g_backend_ready.store(true);
    return true;
}

llama_sampler * make_sampler(float temperature) {
    auto sparams = llama_sampler_chain_default_params();
    llama_sampler * chain = llama_sampler_chain_init(sparams);
    if (temperature <= 0.0f) {
        llama_sampler_chain_add(chain, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(chain, llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(chain, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(chain, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }
    return chain;
}

bool fill_batch(const llama_token * tokens, int32_t n_tokens, llama_pos pos_0) {
    llama_batch_ext_clear(g_batch);
    for (int32_t i = 0; i < n_tokens; ++i) {
        const int32_t idx = llama_batch_ext_add_token(g_batch, 0, tokens[i]);
        if (idx < 0) {
            return false;
        }
        const llama_pos pos = pos_0 + i;
        if (!llama_batch_ext_set_pos(g_batch, idx, &pos)) {
            return false;
        }
    }
    return llama_batch_ext_set_output_logits(g_batch, n_tokens - 1, true);
}

std::string token_piece(const llama_vocab * vocab, llama_token token) {
    char buf[256];
    int32_t n = llama_token_to_piece(vocab, token, buf, sizeof(buf), 0, false);
    if (n < 0) {
        std::vector<char> large(static_cast<size_t>(-n) + 8);
        n = llama_token_to_piece(vocab, token, large.data(), static_cast<int32_t>(large.size()), 0, false);
        if (n < 0) {
            return {};
        }
        return std::string(large.data(), static_cast<size_t>(n));
    }
    return std::string(buf, static_cast<size_t>(n));
}

bool has_complete_json_object(const std::string & text) {
    const auto start = text.find('{');
    if (start == std::string::npos) {
        return false;
    }
    int depth = 0;
    bool in_string = false;
    bool escape = false;
    for (size_t i = start; i < text.size(); ++i) {
        const char ch = text[i];
        if (in_string) {
            if (escape) {
                escape = false;
            } else if (ch == '\\') {
                escape = true;
            } else if (ch == '"') {
                in_string = false;
            }
            continue;
        }
        if (ch == '"') {
            in_string = true;
        } else if (ch == '{') {
            depth++;
        } else if (ch == '}') {
            depth--;
            if (depth == 0) {
                return true;
            }
        }
    }
    return false;
}

bool should_stop_generation(const std::string & output) {
    if (output.find("<|im_end|>") != std::string::npos || output.find("<|eot_id|>") != std::string::npos) {
        return true;
    }
    const auto think_open = output.rfind("<think>");
    const auto think_close = output.rfind("</think>");
    if (think_open != std::string::npos && (think_close == std::string::npos || think_close < think_open)) {
        return false;
    }
    const std::string & searchable = think_close == std::string::npos
        ? output
        : output.substr(think_close);
    return has_complete_json_object(searchable);
}

bool is_valid_utf8(const std::string & s) {
    const auto * bytes = reinterpret_cast<const unsigned char *>(s.data());
    size_t i = 0;
    while (i < s.size()) {
        int num = 0;
        if ((bytes[i] & 0x80) == 0x00) num = 1;
        else if ((bytes[i] & 0xE0) == 0xC0) num = 2;
        else if ((bytes[i] & 0xF0) == 0xE0) num = 3;
        else if ((bytes[i] & 0xF8) == 0xF0) num = 4;
        else return false;
        if (i + static_cast<size_t>(num) > s.size()) return false;
        for (int j = 1; j < num; ++j) {
            if ((bytes[i + j] & 0xC0) != 0x80) return false;
        }
        i += static_cast<size_t>(num);
    }
    return true;
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_skydive_fold_core_llm_LlamaNative_nativeAvailable(JNIEnv *, jobject) {
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_skydive_fold_core_llm_LlamaNative_nativeLoad(
        JNIEnv * env,
        jobject,
        jstring jpath,
        jint n_ctx,
        jint n_threads,
        jint n_threads_batch,
        jint n_gpu_layers) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_cancel.store(false);
    ensure_backend_locked();
    unload_locked();

    if (jpath == nullptr) {
        return 1;
    }
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    if (path == nullptr) {
        return 1;
    }

    const int32_t ctx_size = n_ctx < 512 ? 512 : n_ctx;
    const int32_t threads = n_threads < 1 ? 1 : n_threads;
    const int32_t batch_threads = n_threads_batch < 1 ? threads : n_threads_batch;
    g_gpu_requested = n_gpu_layers > 0;

    auto try_load = [&](int32_t gpu_layers) -> llama_model * {
        llama_model_params model_params = llama_model_default_params();
        model_params.n_gpu_layers = gpu_layers;
        return llama_model_load_from_file(path, model_params);
    };

    llama_model * model = try_load(g_gpu_requested ? n_gpu_layers : 0);
    if (model == nullptr && g_gpu_requested) {
        LOGI("GPU offload unavailable; falling back to CPU");
        model = try_load(0);
        g_gpu_active = false;
    } else {
        g_gpu_active = g_gpu_requested && model != nullptr;
    }

    env->ReleaseStringUTFChars(jpath, path);
    if (model == nullptr) {
        LOGE("Failed to load GGUF model");
        return 2;
    }

    llama_context_params ctx_params = llama_context_default_params();
    ctx_params.n_ctx = static_cast<uint32_t>(ctx_size);
    ctx_params.n_batch = 512;
    ctx_params.n_ubatch = 512;
    ctx_params.n_threads = threads;
    ctx_params.n_threads_batch = batch_threads;
    ctx_params.abort_callback = abort_cb;
    ctx_params.abort_callback_data = nullptr;
    ctx_params.no_perf = true;

    llama_context * ctx = llama_init_from_model(model, ctx_params);
    if (ctx == nullptr) {
        llama_model_free(model);
        LOGE("Failed to create llama context");
        return 3;
    }
    llama_set_abort_callback(ctx, abort_cb, nullptr);

    g_model = model;
    g_context = ctx;
    g_n_ctx = static_cast<int32_t>(llama_n_ctx(ctx));
    g_n_batch = 512;
    g_batch = llama_batch_ext_init(ctx);
    g_sampler = make_sampler(0.2f);
    if (g_batch == nullptr || g_sampler == nullptr) {
        unload_locked();
        return 4;
    }
    g_loaded.store(true);
    LOGI("GGUF model loaded ctx=%d threads=%d batch_threads=%d gpu=%d", g_n_ctx, threads, batch_threads, g_gpu_active ? 1 : 0);
    return 0;
}

extern "C" JNIEXPORT void JNICALL
Java_com_skydive_fold_core_llm_LlamaNative_nativeUnload(JNIEnv *, jobject) {
    g_cancel.store(true);
    std::lock_guard<std::mutex> lock(g_mutex);
    unload_locked();
    g_cancel.store(false);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_skydive_fold_core_llm_LlamaNative_nativeIsLoaded(JNIEnv *, jobject) {
    return g_loaded.load() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_skydive_fold_core_llm_LlamaNative_nativeGpuActive(JNIEnv *, jobject) {
    return g_gpu_active ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_skydive_fold_core_llm_LlamaNative_nativeCancel(JNIEnv *, jobject) {
    g_cancel.store(true);
}

extern "C" JNIEXPORT void JNICALL
Java_com_skydive_fold_core_llm_LlamaNative_nativeResetCancel(JNIEnv *, jobject) {
    g_cancel.store(false);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_skydive_fold_core_llm_LlamaNative_nativeGenerate(
        JNIEnv * env,
        jobject,
        jstring jprompt,
        jint max_tokens,
        jfloat temperature) {
    std::lock_guard<std::mutex> lock(g_mutex);

    if (g_cancel.load()) {
        return env->NewStringUTF("");
    }
    if (g_model == nullptr || g_context == nullptr || g_batch == nullptr) {
        return env->NewStringUTF("");
    }
    if (jprompt == nullptr) {
        return env->NewStringUTF("");
    }

    const char * prompt_c = env->GetStringUTFChars(jprompt, nullptr);
    if (prompt_c == nullptr) {
        return env->NewStringUTF("");
    }
    std::string prompt(prompt_c);
    env->ReleaseStringUTFChars(jprompt, prompt_c);

    if (g_sampler != nullptr) {
        llama_sampler_free(g_sampler);
    }
    g_sampler = make_sampler(temperature);

    llama_memory_clear(llama_get_memory(g_context), false);

    const llama_vocab * vocab = llama_model_get_vocab(g_model);
    const int32_t n_prompt_guess = -llama_tokenize(
            vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()), nullptr, 0, true, true);
    if (n_prompt_guess <= 0) {
        LOGE("Failed to size prompt tokens");
        return env->NewStringUTF("");
    }

    std::vector<llama_token> tokens(static_cast<size_t>(n_prompt_guess));
    const int32_t n_prompt = llama_tokenize(
            vocab,
            prompt.c_str(),
            static_cast<int32_t>(prompt.size()),
            tokens.data(),
            static_cast<int32_t>(tokens.size()),
            true,
            true);
    if (n_prompt <= 0) {
        LOGE("Failed to tokenize prompt");
        return env->NewStringUTF("");
    }
    tokens.resize(static_cast<size_t>(n_prompt));

    const int32_t predict = max_tokens < 1 ? 1 : max_tokens;
    int32_t usable = n_prompt;
    if (usable + predict + 4 > g_n_ctx) {
        usable = g_n_ctx - predict - 4;
        if (usable < 8) {
            LOGE("Prompt does not fit in context");
            return env->NewStringUTF("");
        }
        tokens.resize(static_cast<size_t>(usable));
    }

    llama_pos n_past = 0;
    for (int32_t i = 0; i < usable; ) {
        if (g_cancel.load()) {
            return env->NewStringUTF("");
        }
        const int32_t chunk = std::min(g_n_batch, usable - i);
        if (!fill_batch(tokens.data() + i, chunk, n_past)) {
            LOGE("Failed to fill prompt batch");
            return env->NewStringUTF("");
        }
        const int32_t rc = llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, g_batch);
        if (rc != 0) {
            if (g_cancel.load() || rc == 2) {
                LOGE("Prompt decode aborted rc=%d cancel=%d", rc, g_cancel.load() ? 1 : 0);
                return env->NewStringUTF("");
            }
            LOGE("Prompt decode failed rc=%d", rc);
            return env->NewStringUTF("");
        }
        n_past += chunk;
        i += chunk;
    }

    std::string output;
    std::string pending;
    for (int32_t i = 0; i < predict; ++i) {
        if (g_cancel.load()) {
            break;
        }
        const llama_token id = llama_sampler_sample(g_sampler, g_context, -1);
        llama_sampler_accept(g_sampler, id);
        if (llama_vocab_is_eog(vocab, id)) {
            break;
        }
        pending += token_piece(vocab, id);
        if (is_valid_utf8(pending)) {
            output += pending;
            pending.clear();
        }
        if (should_stop_generation(output)) {
            break;
        }
        if (!fill_batch(&id, 1, n_past)) {
            break;
        }
        const int32_t rc = llama_process(g_context, LLAMA_PROCESS_TYPE_DECODE, g_batch);
        if (rc != 0) {
            if (g_cancel.load() || rc == 2) {
                LOGE("Token decode aborted rc=%d cancel=%d", rc, g_cancel.load() ? 1 : 0);
            }
            break;
        }
        n_past += 1;
        if (n_past + 2 >= g_n_ctx) {
            break;
        }
    }

    return env->NewStringUTF(output.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_skydive_fold_core_llm_LlamaNative_nativeApplyChatTemplate(
        JNIEnv * env,
        jobject,
        jstring jsystem,
        jstring juser) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const char * sys_c = jsystem ? env->GetStringUTFChars(jsystem, nullptr) : nullptr;
    const char * user_c = juser ? env->GetStringUTFChars(juser, nullptr) : nullptr;
    std::string system = sys_c ? sys_c : "";
    std::string user = user_c ? user_c : "";
    if (jsystem && sys_c) env->ReleaseStringUTFChars(jsystem, sys_c);
    if (juser && user_c) env->ReleaseStringUTFChars(juser, user_c);

    auto fallback = [&]() {
        std::string formatted;
        formatted += "<|im_start|>system\n";
        formatted += system;
        formatted += "<|im_end|>\n<|im_start|>user\n";
        formatted += user;
        formatted += "<|im_end|>\n<|im_start|>assistant\n";
        return env->NewStringUTF(formatted.c_str());
    };

    if (g_model == nullptr) {
        return fallback();
    }
    const char * tmpl = llama_model_chat_template(g_model, nullptr);
    if (tmpl == nullptr || tmpl[0] == '\0') {
        return fallback();
    }

    llama_chat_message messages[2] = {
            {"system", system.c_str()},
            {"user", user.c_str()},
    };
    std::vector<char> buf(system.size() * 2 + user.size() * 2 + 256);
    int32_t n = llama_chat_apply_template(tmpl, messages, 2, true, buf.data(), static_cast<int32_t>(buf.size()));
    if (n < 0) {
        return fallback();
    }
    if (n > static_cast<int32_t>(buf.size())) {
        buf.resize(static_cast<size_t>(n) + 8);
        n = llama_chat_apply_template(tmpl, messages, 2, true, buf.data(), static_cast<int32_t>(buf.size()));
        if (n < 0) {
            return fallback();
        }
    }
    return env->NewStringUTF(std::string(buf.data(), static_cast<size_t>(n)).c_str());
}
