// JNI-мост Фотона к llama.cpp: модель, контекст, кэш системного промпта (в памяти и на диске), генерация.
#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <mutex>
#include <string>
#include <vector>
#include "llama.h"

#define TAG "FotonLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

namespace {

using Clock = std::chrono::steady_clock;

double ms_since(Clock::time_point t0) {
    return std::chrono::duration<double, std::milli>(Clock::now() - t0).count();
}

struct Stats {
    int prompt_tokens = 0;
    double prompt_ms = 0;
    int gen_tokens = 0;
    double gen_ms = 0;
    int prefix_tokens = 0;
    int prefix_source = 0; // 0 — посчитан сейчас, 1 — из файла, 2 — уже был в памяти
    double prefix_ms = 0;
};

struct Llm {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    const llama_vocab *vocab = nullptr;
    llama_batch_ext *batch = nullptr;
    llama_sampler *smpl = nullptr;
    int n_batch = 512;
    std::vector<llama_token> prefix; // токены системной части (начало каждого запроса)
    std::vector<llama_token> kv;     // токены, которые сейчас лежат в KV-кэше с позиции 0
    std::atomic<bool> abort{false};
    Stats stats;
};

std::once_flag g_backend_once;

void log_cb(enum ggml_log_level level, const char *text, void *) {
    if (level >= GGML_LOG_LEVEL_WARN && level != GGML_LOG_LEVEL_CONT) __android_log_write(ANDROID_LOG_WARN, TAG, text);
}

bool abort_cb(void *data) {
    return static_cast<Llm *>(data)->abort.load();
}

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const jsize len = env->GetStringUTFLength(s);
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "", c ? (size_t) len : 0);
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

// Корректная строка из UTF-8 (NewStringUTF не понимает 4-байтовые символы).
jstring to_jstring(JNIEnv *env, const std::string &s) {
    jbyteArray bytes = env->NewByteArray((jsize) s.size());
    env->SetByteArrayRegion(bytes, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    jclass strClass = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(strClass, "<init>", "([BLjava/lang/String;)V");
    jstring charset = env->NewStringUTF("UTF-8");
    auto result = (jstring) env->NewObject(strClass, ctor, bytes, charset);
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(charset);
    env->DeleteLocalRef(strClass);
    return result;
}

// Java String -> корректный UTF-8 (через getBytes("UTF-8"), а не модифицированный UTF-8 JNI).
std::string from_jstring_utf8(JNIEnv *env, jstring s) {
    if (!s) return {};
    jclass strClass = env->FindClass("java/lang/String");
    jmethodID getBytes = env->GetMethodID(strClass, "getBytes", "(Ljava/lang/String;)[B");
    jstring charset = env->NewStringUTF("UTF-8");
    auto arr = (jbyteArray) env->CallObjectMethod(s, getBytes, charset);
    jsize n = env->GetArrayLength(arr);
    std::string out((size_t) n, '\0');
    env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    env->DeleteLocalRef(arr);
    env->DeleteLocalRef(charset);
    env->DeleteLocalRef(strClass);
    return out;
}

std::vector<llama_token> tokenize(const llama_vocab *vocab, const std::string &text, bool add_special) {
    int n = -llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), nullptr, 0, add_special, true);
    std::vector<llama_token> tokens((size_t) std::max(n, 0));
    if (n > 0) llama_tokenize(vocab, text.c_str(), (int32_t) text.size(), tokens.data(), n, add_special, true);
    return tokens;
}

std::string piece(const llama_vocab *vocab, llama_token t) {
    char buf[256];
    int n = llama_token_to_piece(vocab, t, buf, sizeof(buf), 0, true);
    if (n >= 0) return std::string(buf, (size_t) n);
    std::string big((size_t) -n, '\0');
    n = llama_token_to_piece(vocab, t, &big[0], (int32_t) big.size(), 0, true);
    big.resize((size_t) std::max(n, 0));
    return big;
}

// Прогоняет токены через модель кусками по n_batch, начиная с позиции pos0.
// Логиты нужны только у последнего токена (если want_logits). Возвращает 0 при успехе.
int eval_tokens(Llm *s, const std::vector<llama_token> &tokens, int pos0, bool want_logits) {
    const int n = (int) tokens.size();
    for (int i = 0; i < n; i += s->n_batch) {
        const int m = std::min(s->n_batch, n - i);
        llama_batch_ext_clear(s->batch);
        for (int j = 0; j < m; ++j) {
            const int32_t idx = llama_batch_ext_add_token(s->batch, 0, tokens[(size_t) (i + j)]);
            const llama_pos pos = pos0 + i + j;
            llama_batch_ext_set_pos(s->batch, idx, &pos);
            if (want_logits && i + j == n - 1) llama_batch_ext_set_output_logits(s->batch, idx, true);
        }
        const int rc = llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, s->batch);
        if (rc != 0) return rc;
    }
    return 0;
}

bool ends_with_any(const std::string &text, const std::vector<std::string> &stops, size_t &cut) {
    for (const auto &st : stops) {
        if (!st.empty() && text.size() >= st.size() && text.compare(text.size() - st.size(), st.size(), st) == 0) {
            cut = text.size() - st.size();
            return true;
        }
    }
    return false;
}

// Кладёт tokens в KV-кэш, переиспользуя общее начало с тем, что уже там лежит
// (системная часть, правила, прошлые реплики разговора). Пересчитывается только новый хвост.
// logits_last — нужны логиты последнего токена (для генерации): тогда хотя бы один токен считается.
// Возвращает 0 при успехе, 2 — прервано, иное — ошибка.
int ensure(Llm *s, const std::vector<llama_token> &tokens, bool logits_last) {
    llama_memory_t mem = llama_get_memory(s->ctx);
    size_t lcp = 0;
    while (lcp < s->kv.size() && lcp < tokens.size() && s->kv[lcp] == tokens[lcp]) ++lcp;
    if (logits_last && lcp == tokens.size() && lcp > 0) --lcp;
    if (lcp < s->kv.size()) {
        if (!llama_memory_seq_rm(mem, 0, (llama_pos) lcp, -1)) {
            llama_memory_clear(mem, true);
            lcp = 0;
        }
        s->kv.resize(lcp);
    }
    if (lcp == tokens.size()) return 0;
    std::vector<llama_token> rest(tokens.begin() + (long) lcp, tokens.end());
    const int rc = eval_tokens(s, rest, (int) lcp, logits_last);
    if (rc != 0) {
        llama_memory_seq_rm(mem, 0, (llama_pos) lcp, -1);
        return rc;
    }
    s->kv.insert(s->kv.end(), rest.begin(), rest.end());
    return 0;
}

// Длина начала строки, не обрывающего многобайтный символ UTF-8 (для показа текста по ходу генерации).
size_t utf8_complete(const std::string &t) {
    size_t n = t.size();
    size_t i = n;
    int back = 0;
    while (i > 0 && back < 4) {
        const unsigned char c = (unsigned char) t[i - 1];
        if ((c & 0xC0) != 0x80) { // начало символа
            const int need = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : (c >> 3) == 30 ? 4 : 1;
            return (back + 1 >= need) ? n : i - 1;
        }
        --i;
        ++back;
    }
    return n;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_foton_llama_LlamaNative_nativeLoad(JNIEnv *env, jclass, jstring jpath, jint nCtx, jint nThreads,
                                            jint nThreadsBatch, jint nBatch) {
    std::call_once(g_backend_once, [] {
        llama_log_set(log_cb, nullptr);
        llama_backend_init();
    });
    const std::string path = jstr(env, jpath);
    auto t0 = Clock::now();

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) {
        LOGW("failed to load model %s", path.c_str());
        return 0;
    }

    auto *s = new Llm();
    s->model = model;
    s->vocab = llama_model_get_vocab(model);
    s->n_batch = nBatch > 0 ? nBatch : 512;

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) (nCtx > 0 ? nCtx : 4096);
    cp.n_batch = (uint32_t) s->n_batch;
    cp.n_ubatch = (uint32_t) s->n_batch;
    cp.n_seq_max = 1;
    cp.n_threads = nThreads > 0 ? nThreads : 4;
    cp.n_threads_batch = nThreadsBatch > 0 ? nThreadsBatch : 8;
    // KV-кэш в q8_0 (вдвое меньше памяти при длинном разговоре); квантованному V нужен flash attention.
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    cp.type_k = GGML_TYPE_Q8_0;
    cp.type_v = GGML_TYPE_Q8_0;
    cp.no_perf = true;
    cp.abort_callback = abort_cb;
    cp.abort_callback_data = s;
    s->ctx = llama_init_from_model(model, cp);
    if (!s->ctx) {
        LOGW("q8_0 KV + flash attention refused, falling back to f16");
        cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
        cp.type_k = GGML_TYPE_F16;
        cp.type_v = GGML_TYPE_F16;
        s->ctx = llama_init_from_model(model, cp);
    }
    if (!s->ctx) {
        LOGW("failed to create context");
        llama_model_free(model);
        delete s;
        return 0;
    }
    s->batch = llama_batch_ext_init(s->ctx);
    llama_sampler_chain_params sp = llama_sampler_chain_default_params();
    sp.no_perf = true;
    s->smpl = llama_sampler_chain_init(sp);
    llama_sampler_chain_add(s->smpl, llama_sampler_init_greedy());

    LOGI("model loaded in %.0f ms, n_ctx=%d, threads=%d/%d", ms_since(t0), nCtx, nThreads, nThreadsBatch);
    return reinterpret_cast<jlong>(s);
}

JNIEXPORT void JNICALL
Java_com_foton_llama_LlamaNative_nativeFree(JNIEnv *, jclass, jlong h) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return;
    if (s->smpl) llama_sampler_free(s->smpl);
    if (s->batch) llama_batch_ext_free(s->batch);
    if (s->ctx) llama_free(s->ctx);
    if (s->model) llama_model_free(s->model);
    delete s;
}

JNIEXPORT void JNICALL
Java_com_foton_llama_LlamaNative_nativeAbort(JNIEnv *, jclass, jlong h) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (s) s->abort.store(true);
}

JNIEXPORT jint JNICALL
Java_com_foton_llama_LlamaNative_nativeTokenCount(JNIEnv *env, jclass, jlong h, jstring text) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return -1;
    return (jint) tokenize(s->vocab, from_jstring_utf8(env, text), false).size();
}

/**
 * Кладёт системный промпт в KV-кэш (позиции с 0). Сначала пробует файл cachePath
 * (сохранённое состояние того же промпта), иначе считает и сохраняет.
 * @return 0 — посчитан, 1 — загружен из файла, 2 — уже был в памяти, <0 — ошибка.
 */
JNIEXPORT jint JNICALL
Java_com_foton_llama_LlamaNative_nativeSetPrefix(JNIEnv *env, jclass, jlong h, jstring jtext, jstring jcache) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return -1;
    s->abort.store(false);
    auto t0 = Clock::now();
    const std::string text = from_jstring_utf8(env, jtext);
    const std::string cache = jstr(env, jcache);
    std::vector<llama_token> tokens = tokenize(s->vocab, text, true);
    if (tokens.empty()) return -2;
    if ((int) tokens.size() + 512 > (int) llama_n_ctx(s->ctx)) return -3;

    llama_memory_t mem = llama_get_memory(s->ctx);
    int source = 0;
    const bool in_memory = s->kv.size() >= tokens.size() && std::equal(tokens.begin(), tokens.end(), s->kv.begin());
    if (in_memory) {
        source = 2;
    } else {
        bool loaded = false;
        if (!cache.empty()) {
            FILE *f = std::fopen(cache.c_str(), "rb");
            if (f) {
                std::fclose(f);
                llama_memory_clear(mem, true);
                s->kv.clear();
                std::vector<llama_token> saved(tokens.size() + 16);
                size_t n_saved = 0;
                size_t rd = llama_state_seq_load_file(s->ctx, cache.c_str(), 0, saved.data(), saved.size(), &n_saved);
                if (rd > 0 && n_saved == tokens.size() && std::equal(tokens.begin(), tokens.end(), saved.begin())) {
                    loaded = true;
                    s->kv = tokens;
                } else {
                    llama_memory_clear(mem, true);
                    std::remove(cache.c_str());
                }
            }
        }
        if (loaded) {
            source = 1;
        } else {
            // Общее начало (например, системная часть без правил) переиспользуется.
            int rc = ensure(s, tokens, false);
            if (rc != 0) {
                LOGW("prefix eval failed: %d", rc);
                return rc == 2 ? -10 : -4;
            }
            if (!cache.empty()) {
                llama_state_seq_save_file(s->ctx, cache.c_str(), 0, tokens.data(), tokens.size());
            }
        }
    }
    s->prefix = tokens;
    s->stats.prefix_tokens = (int) tokens.size();
    s->stats.prefix_source = source;
    s->stats.prefix_ms = ms_since(t0);
    LOGI("prefix %zu tokens, source=%d, %.0f ms", tokens.size(), source, s->stats.prefix_ms);
    return source;
}

/**
 * Генерация после системного промпта: suffix (ход пользователя + начало ответа) → ответ модели.
 * Остановка: конец хода (EOG), maxTokens, одна из стоп-строк, abort.
 */
JNIEXPORT jstring JNICALL
Java_com_foton_llama_LlamaNative_nativeGenerate(JNIEnv *env, jclass, jlong h, jstring jsuffix, jint maxTokens,
                                                jobjectArray jstops, jobject listener) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return nullptr;
    s->abort.store(false);
    Stats &st = s->stats;
    st.prompt_tokens = st.gen_tokens = 0;
    st.prompt_ms = st.gen_ms = 0;

    std::vector<std::string> stops;
    if (jstops) {
        const jsize n = env->GetArrayLength(jstops);
        for (jsize i = 0; i < n; ++i) {
            auto js = (jstring) env->GetObjectArrayElement(jstops, i);
            stops.push_back(from_jstring_utf8(env, js));
            env->DeleteLocalRef(js);
        }
    }
    jmethodID onText = nullptr;
    if (listener) {
        jclass cls = env->GetObjectClass(listener);
        onText = env->GetMethodID(cls, "onText", "(Ljava/lang/String;)V");
        env->DeleteLocalRef(cls);
        if (!onText) env->ExceptionClear();
    }

    auto t0 = Clock::now();
    std::vector<llama_token> tokens = s->prefix;
    const std::vector<llama_token> tail = tokenize(s->vocab, from_jstring_utf8(env, jsuffix), false);
    tokens.insert(tokens.end(), tail.begin(), tail.end());
    const int n_ctx = (int) llama_n_ctx(s->ctx);
    if ((int) tokens.size() + 8 >= n_ctx) {
        LOGW("prompt too long: %zu", tokens.size());
        return nullptr;
    }
    const size_t before = s->kv.size();
    size_t reuse = 0;
    while (reuse < before && reuse < tokens.size() && s->kv[reuse] == tokens[reuse]) ++reuse;
    int rc = ensure(s, tokens, true);
    st.prompt_tokens = (int) (tokens.size() - std::min(reuse, tokens.size() - 1));
    st.prompt_ms = ms_since(t0);
    if (rc != 0) {
        LOGW("prompt eval failed: %d", rc);
        return nullptr;
    }

    llama_sampler_reset(s->smpl);
    std::string out;
    size_t sent = 0;
    int pos = (int) tokens.size();
    const int limit = std::min((int) maxTokens, n_ctx - pos - 1);
    auto t1 = Clock::now();
    for (int i = 0; i < limit; ++i) {
        if (s->abort.load()) break;
        const llama_token t = llama_sampler_sample(s->smpl, s->ctx, -1);
        if (llama_vocab_is_eog(s->vocab, t)) break;
        out += piece(s->vocab, t);
        st.gen_tokens++;
        size_t cut = 0;
        if (ends_with_any(out, stops, cut)) {
            out.resize(cut);
            break;
        }
        std::vector<llama_token> one{t};
        if (eval_tokens(s, one, pos, true) != 0) break;
        s->kv.push_back(t);
        pos++;
        if (onText) {
            const size_t n = utf8_complete(out);
            if (n > sent) {
                sent = n;
                jstring js = to_jstring(env, out.substr(0, n));
                env->CallVoidMethod(listener, onText, js);
                env->DeleteLocalRef(js);
                if (env->ExceptionCheck()) {
                    env->ExceptionClear();
                    onText = nullptr;
                }
            }
        }
    }
    st.gen_ms = ms_since(t1);
    return to_jstring(env, out);
}

JNIEXPORT jstring JNICALL
Java_com_foton_llama_LlamaNative_nativeStats(JNIEnv *env, jclass, jlong h) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return nullptr;
    const Stats &st = s->stats;
    char buf[320];
    std::snprintf(buf, sizeof(buf),
                  "{\"promptTokens\":%d,\"promptMs\":%.1f,\"genTokens\":%d,\"genMs\":%.1f,"
                  "\"prefixTokens\":%d,\"prefixSource\":%d,\"prefixMs\":%.1f}",
                  st.prompt_tokens, st.prompt_ms, st.gen_tokens, st.gen_ms,
                  st.prefix_tokens, st.prefix_source, st.prefix_ms);
    return to_jstring(env, buf);
}

JNIEXPORT jstring JNICALL
Java_com_foton_llama_LlamaNative_nativeSystemInfo(JNIEnv *env, jclass) {
    return to_jstring(env, llama_print_system_info());
}

} // extern "C"
