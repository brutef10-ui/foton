// JNI-мост Фотона к llama.cpp: модель, контекст, кэш системной части (в памяти и на диске),
// переиспользование общего начала запросов (история разговора), жадная генерация и
// спекулятивное декодирование с маленькой моделью-черновиком (ответ тот же, быстрее).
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
    int drafted = 0;  // токенов предложено черновиком
    int accepted = 0; // из них совпало с основной моделью
};

/** Модель с контекстом и списком токенов, лежащих в её KV-кэше с позиции 0. */
struct Side {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    llama_batch_ext *batch = nullptr;
    std::vector<llama_token> kv;
    int n_batch = 512;

    bool ok() const { return ctx != nullptr; }

    void free_all() {
        if (batch) llama_batch_ext_free(batch);
        if (ctx) llama_free(ctx);
        if (model) llama_model_free(model);
        batch = nullptr;
        ctx = nullptr;
        model = nullptr;
        kv.clear();
    }
};

struct Llm {
    Side t; // основная модель
    Side d; // черновик (может отсутствовать)
    const llama_vocab *vocab = nullptr;
    int n_vocab = 0;
    int draft_k = 5;
    std::vector<llama_token> prefix; // токены системной части (начало каждого запроса)
    std::atomic<bool> abort{false};
    Stats stats;
};

std::once_flag g_backend_once;

void log_cb(enum ggml_log_level level, const char *text, void *) {
    if (level >= GGML_LOG_LEVEL_WARN && level != GGML_LOG_LEVEL_CONT) __android_log_write(ANDROID_LOG_WARN, TAG, text);
}

// Прогресс долгих шагов (загрузка модели, расчёт системной части) — в Kotlin через ProgressListener.
// stage: 0 — загрузка модели, 1 — системная часть, 2 — системная часть черновика, 3 — загрузка черновика.
struct Progress {
    JNIEnv *env = nullptr;
    jobject listener = nullptr;
    jmethodID mid = nullptr;
    int stage = 0;
    int last = -1;

    void report(int done, int total) {
        if (!listener || !mid || total <= 0) return;
        const int pct = (int) ((long long) done * 100 / total);
        if (pct == last) return;
        last = pct;
        env->CallVoidMethod(listener, mid, stage, done, total);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            listener = nullptr;
        }
    }
};

thread_local Progress *g_progress = nullptr;

struct ProgressScope {
    Progress p;
    ProgressScope(JNIEnv *env, jobject listener, int stage) {
        if (listener) {
            jclass cls = env->GetObjectClass(listener);
            p.mid = env->GetMethodID(cls, "onProgress", "(III)V");
            env->DeleteLocalRef(cls);
            if (!p.mid) env->ExceptionClear();
            p.env = env;
            p.listener = listener;
        }
        p.stage = stage;
        g_progress = &p;
    }
    void stage(int st) {
        p.stage = st;
        p.last = -1;
    }
    ~ProgressScope() { g_progress = nullptr; }
};

bool load_progress_cb(float progress, void *data) {
    auto *s = static_cast<Progress *>(data);
    if (s) s->report((int) (progress * 1000), 1000);
    return true;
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

enum class Logits { NONE, LAST, ALL };

// Прогоняет токены через модель кусками по n_batch, начиная с позиции pos0. Возвращает 0 при успехе.
int eval_tokens(Side &s, const std::vector<llama_token> &tokens, int pos0, Logits logits) {
    const int n = (int) tokens.size();
    for (int i = 0; i < n; i += s.n_batch) {
        const int m = std::min(s.n_batch, n - i);
        llama_batch_ext_clear(s.batch);
        for (int j = 0; j < m; ++j) {
            const int32_t idx = llama_batch_ext_add_token(s.batch, 0, tokens[(size_t) (i + j)]);
            const llama_pos pos = pos0 + i + j;
            llama_batch_ext_set_pos(s.batch, idx, &pos);
            const bool want = logits == Logits::ALL || (logits == Logits::LAST && i + j == n - 1);
            if (want) llama_batch_ext_set_output_logits(s.batch, idx, true);
        }
        const int rc = llama_process(s.ctx, LLAMA_PROCESS_TYPE_DECODE, s.batch);
        if (rc != 0) return rc;
        if (g_progress && n > s.n_batch) g_progress->report(i + m, n);
    }
    return 0;
}

// Кладёт tokens в KV-кэш, переиспользуя общее начало с тем, что уже там лежит
// (системная часть, правила, прошлые реплики разговора). Пересчитывается только новый хвост.
// logits_last — нужны логиты последнего токена: тогда хотя бы один токен считается.
int ensure(Side &s, const std::vector<llama_token> &tokens, bool logits_last) {
    llama_memory_t mem = llama_get_memory(s.ctx);
    size_t lcp = 0;
    while (lcp < s.kv.size() && lcp < tokens.size() && s.kv[lcp] == tokens[lcp]) ++lcp;
    if (logits_last && lcp == tokens.size() && lcp > 0) --lcp;
    if (lcp < s.kv.size()) {
        if (!llama_memory_seq_rm(mem, 0, (llama_pos) lcp, -1)) {
            llama_memory_clear(mem, true);
            lcp = 0;
        }
        s.kv.resize(lcp);
    }
    if (lcp == tokens.size()) return 0;
    std::vector<llama_token> rest(tokens.begin() + (long) lcp, tokens.end());
    const int rc = eval_tokens(s, rest, (int) lcp, logits_last ? Logits::LAST : Logits::NONE);
    if (rc != 0) {
        llama_memory_seq_rm(mem, 0, (llama_pos) lcp, -1);
        return rc;
    }
    s.kv.insert(s.kv.end(), rest.begin(), rest.end());
    return 0;
}

// Убрать из KV всё начиная с позиции n.
void truncate(Side &s, size_t n) {
    if (s.kv.size() <= n) return;
    if (!llama_memory_seq_rm(llama_get_memory(s.ctx), 0, (llama_pos) n, -1)) {
        llama_memory_clear(llama_get_memory(s.ctx), true);
        s.kv.clear();
        return;
    }
    s.kv.resize(n);
}

// Самый вероятный токен, кроме запрещённых (например, <think> там, где размышлять не нужно).
llama_token argmax(llama_context *ctx, int32_t idx, int n_vocab, const std::vector<llama_token> &banned) {
    const float *logits = llama_get_logits_ith(ctx, idx);
    if (!logits) return -1;
    int best = -1;
    for (int i = 0; i < n_vocab; ++i) {
        if (best >= 0 && logits[i] <= logits[best]) continue;
        if (!banned.empty() && std::find(banned.begin(), banned.end(), i) != banned.end()) continue;
        best = i;
    }
    return best;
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

// Длина начала строки, не обрывающего многобайтный символ UTF-8 (для показа текста по ходу генерации).
size_t utf8_complete(const std::string &t) {
    size_t n = t.size();
    size_t i = n;
    int back = 0;
    while (i > 0 && back < 4) {
        const unsigned char c = (unsigned char) t[i - 1];
        if ((c & 0xC0) != 0x80) {
            const int need = c < 0x80 ? 1 : (c >> 5) == 6 ? 2 : (c >> 4) == 14 ? 3 : (c >> 3) == 30 ? 4 : 1;
            return (back + 1 >= need) ? n : i - 1;
        }
        --i;
        ++back;
    }
    return n;
}

llama_context *make_context(llama_model *model, Llm *s, int n_ctx, int n_batch, int threads, int threads_batch) {
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) n_ctx;
    cp.n_batch = (uint32_t) n_batch;
    cp.n_ubatch = (uint32_t) n_batch;
    cp.n_seq_max = 1;
    cp.n_threads = threads;
    cp.n_threads_batch = threads_batch;
    cp.no_perf = true;
    cp.abort_callback = abort_cb;
    cp.abort_callback_data = s;
    // KV-кэш в q8_0 (вдвое меньше памяти при длинном разговоре); квантованному V нужен flash attention.
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;
    cp.type_k = GGML_TYPE_Q8_0;
    cp.type_v = GGML_TYPE_Q8_0;
    llama_context *ctx = llama_init_from_model(model, cp);
    if (!ctx) {
        LOGW("q8_0 KV + flash attention refused, falling back to f16");
        cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
        cp.type_k = GGML_TYPE_F16;
        cp.type_v = GGML_TYPE_F16;
        ctx = llama_init_from_model(model, cp);
    }
    return ctx;
}

// Системная часть в KV одной из моделей: из памяти, из файла или посчитать (с переиспользованием начала).
// Возвращает 0 — посчитана, 1 — из файла, 2 — уже была, <0 — ошибка (-10 — прервано).
int prime(Side &side, const std::vector<llama_token> &tokens, const std::string &cache) {
    llama_memory_t mem = llama_get_memory(side.ctx);
    if (side.kv.size() >= tokens.size() && std::equal(tokens.begin(), tokens.end(), side.kv.begin())) return 2;
    if (!cache.empty()) {
        FILE *f = std::fopen(cache.c_str(), "rb");
        if (f) {
            std::fclose(f);
            llama_memory_clear(mem, true);
            side.kv.clear();
            std::vector<llama_token> saved(tokens.size() + 16);
            size_t n_saved = 0;
            size_t rd = llama_state_seq_load_file(side.ctx, cache.c_str(), 0, saved.data(), saved.size(), &n_saved);
            if (rd > 0 && n_saved == tokens.size() && std::equal(tokens.begin(), tokens.end(), saved.begin())) {
                side.kv = tokens;
                return 1;
            }
            llama_memory_clear(mem, true);
            std::remove(cache.c_str());
        }
    }
    const int rc = ensure(side, tokens, false);
    if (rc != 0) return rc == 2 ? -10 : -4;
    if (!cache.empty()) llama_state_seq_save_file(side.ctx, cache.c_str(), 0, tokens.data(), tokens.size());
    return 0;
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_foton_llama_LlamaNative_nativeLoad(JNIEnv *env, jclass, jstring jpath, jint nCtx, jint nThreads,
                                            jint nThreadsBatch, jint nBatch, jobject listener) {
    std::call_once(g_backend_once, [] {
        llama_log_set(log_cb, nullptr);
        llama_backend_init();
    });
    const std::string path = jstr(env, jpath);
    auto t0 = Clock::now();
    ProgressScope progress(env, listener, 0);

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.progress_callback = load_progress_cb;
    mp.progress_callback_user_data = &progress.p;
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) {
        LOGW("failed to load model %s", path.c_str());
        return 0;
    }

    auto *s = new Llm();
    s->t.model = model;
    s->vocab = llama_model_get_vocab(model);
    s->n_vocab = llama_vocab_n_tokens(s->vocab);
    s->t.n_batch = nBatch > 0 ? nBatch : 512;
    s->t.ctx = make_context(model, s, nCtx > 0 ? nCtx : 8192, s->t.n_batch, nThreads > 0 ? nThreads : 4,
                            nThreadsBatch > 0 ? nThreadsBatch : 8);
    if (!s->t.ctx) {
        LOGW("failed to create context");
        llama_model_free(model);
        delete s;
        return 0;
    }
    s->t.batch = llama_batch_ext_init(s->t.ctx);
    LOGI("model loaded in %.0f ms, n_ctx=%d, threads=%d/%d", ms_since(t0), nCtx, nThreads, nThreadsBatch);
    return reinterpret_cast<jlong>(s);
}

/** Модель-черновик для спекулятивного декодирования. Словарь должен совпадать с основной. */
JNIEXPORT jboolean JNICALL
Java_com_foton_llama_LlamaNative_nativeLoadDraft(JNIEnv *env, jclass, jlong h, jstring jpath, jint nThreads, jint draftK,
                                                 jobject listener) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return JNI_FALSE;
    s->d.free_all();
    const std::string path = jstr(env, jpath);
    auto t0 = Clock::now();
    ProgressScope progress(env, listener, 3);
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.progress_callback = load_progress_cb;
    mp.progress_callback_user_data = &progress.p;
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) return JNI_FALSE;
    const llama_vocab *dv = llama_model_get_vocab(model);
    // Проверка совместимости словарей: тип, размер и одинаковая разбивка служебной строки.
    const std::string probe = "<|im_start|>user\nПривет, how are you? 123<|im_end|>\n<tool_call>{\"name\"}</tool_call>";
    const bool same = llama_vocab_type(dv) == llama_vocab_type(s->vocab) &&
                      std::abs(llama_vocab_n_tokens(dv) - s->n_vocab) <= 128 &&
                      tokenize(dv, probe, false) == tokenize(s->vocab, probe, false);
    if (!same) {
        LOGW("draft vocab differs from target, speculative decoding off");
        llama_model_free(model);
        return JNI_FALSE;
    }
    s->d.model = model;
    s->d.n_batch = 512;
    s->d.ctx = make_context(model, s, (int) llama_n_ctx(s->t.ctx), 512, nThreads > 0 ? nThreads : llama_n_threads(s->t.ctx),
                            llama_n_threads_batch(s->t.ctx));
    if (!s->d.ctx) {
        llama_model_free(model);
        s->d.model = nullptr;
        return JNI_FALSE;
    }
    s->d.batch = llama_batch_ext_init(s->d.ctx);
    s->draft_k = std::clamp((int) draftK, 1, 12);
    LOGI("draft loaded in %.0f ms, k=%d", ms_since(t0), s->draft_k);
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_foton_llama_LlamaNative_nativeFreeDraft(JNIEnv *, jclass, jlong h) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (s) s->d.free_all();
}

JNIEXPORT void JNICALL
Java_com_foton_llama_LlamaNative_nativeFree(JNIEnv *, jclass, jlong h) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return;
    s->d.free_all();
    s->t.free_all();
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

JNIEXPORT jintArray JNICALL
Java_com_foton_llama_LlamaNative_nativeTokenize(JNIEnv *env, jclass, jlong h, jstring text) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return nullptr;
    const std::vector<llama_token> t = tokenize(s->vocab, from_jstring_utf8(env, text), false);
    jintArray arr = env->NewIntArray((jsize) t.size());
    if (!t.empty()) env->SetIntArrayRegion(arr, 0, (jsize) t.size(), reinterpret_cast<const jint *>(t.data()));
    return arr;
}

/**
 * Кладёт системную часть в KV-кэш (позиции с 0) основной модели и черновика. Сначала пробует файл
 * cachePath (сохранённое состояние того же текста), иначе считает (переиспользуя общее начало) и сохраняет.
 * @return 0 — посчитана, 1 — загружена из файла, 2 — уже была в памяти, <0 — ошибка.
 */
JNIEXPORT jint JNICALL
Java_com_foton_llama_LlamaNative_nativeSetPrefix(JNIEnv *env, jclass, jlong h, jstring jtext, jstring jcache,
                                                 jobject listener) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return -1;
    s->abort.store(false);
    auto t0 = Clock::now();
    const std::string text = from_jstring_utf8(env, jtext);
    const std::string cache = jstr(env, jcache);
    std::vector<llama_token> tokens = tokenize(s->vocab, text, true);
    if (tokens.empty()) return -2;
    if ((int) tokens.size() + 512 > (int) llama_n_ctx(s->t.ctx)) return -3;

    ProgressScope progress(env, listener, 1);
    const int source = prime(s->t, tokens, cache);
    if (source < 0) {
        LOGW("prefix failed: %d", source);
        return source;
    }
    if (s->d.ok()) {
        progress.stage(2);
        const int ds = prime(s->d, tokens, cache.empty() ? cache : cache + ".draft");
        if (ds < 0) {
            LOGW("draft prefix failed: %d", ds);
            if (ds == -10) return -10;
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
 * Генерация: prefix + suffix → ответ. Общее начало с прошлым запросом не пересчитывается.
 * С черновиком: он предлагает до draft_k токенов, основная модель проверяет их одним проходом;
 * принимаются только совпавшие с её собственным выбором, поэтому текст тот же, что без черновика.
 * Остановка: конец хода (EOG), maxTokens, стоп-строка, abort. listener.onText(String) — текст по ходу.
 */
JNIEXPORT jstring JNICALL
Java_com_foton_llama_LlamaNative_nativeGenerate(JNIEnv *env, jclass, jlong h, jstring jsuffix, jint maxTokens,
                                                jobjectArray jstops, jobject listener, jintArray jbanned) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return nullptr;
    s->abort.store(false);
    Stats &st = s->stats;
    st.prompt_tokens = st.gen_tokens = 0;
    st.prompt_ms = st.gen_ms = 0;
    st.drafted = st.accepted = 0;

    std::vector<std::string> stops;
    if (jstops) {
        const jsize n = env->GetArrayLength(jstops);
        for (jsize i = 0; i < n; ++i) {
            auto js = (jstring) env->GetObjectArrayElement(jstops, i);
            stops.push_back(from_jstring_utf8(env, js));
            env->DeleteLocalRef(js);
        }
    }
    std::vector<llama_token> banned;
    if (jbanned) {
        const jsize n = env->GetArrayLength(jbanned);
        banned.resize((size_t) n);
        if (n > 0) env->GetIntArrayRegion(jbanned, 0, n, reinterpret_cast<jint *>(banned.data()));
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
    const int n_ctx = (int) llama_n_ctx(s->t.ctx);
    if ((int) tokens.size() + 16 >= n_ctx) {
        LOGW("prompt too long: %zu", tokens.size());
        return nullptr;
    }
    size_t reuse = 0;
    while (reuse < s->t.kv.size() && reuse < tokens.size() && s->t.kv[reuse] == tokens[reuse]) ++reuse;
    if (ensure(s->t, tokens, true) != 0) {
        LOGW("prompt eval failed");
        return nullptr;
    }
    bool spec = s->d.ok();
    if (spec && ensure(s->d, tokens, false) != 0) spec = false;
    st.prompt_tokens = (int) (tokens.size() - std::min(reuse, tokens.size() - 1));
    st.prompt_ms = ms_since(t0);

    std::string out;
    size_t sent = 0;
    bool done = false;
    const int limit = std::min((int) maxTokens, n_ctx - (int) tokens.size() - s->draft_k - 2);

    // Добавить токен к ответу; false — пора остановиться (конец хода, стоп-строка, лимит).
    auto emit = [&](llama_token t) -> bool {
        if (llama_vocab_is_eog(s->vocab, t)) return false;
        out += piece(s->vocab, t);
        st.gen_tokens++;
        size_t cut = 0;
        if (ends_with_any(out, stops, cut)) {
            out.resize(cut);
            return false;
        }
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
        return st.gen_tokens < limit;
    };

    auto t1 = Clock::now();
    int k_cur = s->draft_k; // длина черновика подстраивается под то, как часто он угадывает
    llama_token next = argmax(s->t.ctx, -1, s->n_vocab, banned);
    // Обычный шаг без черновика: next в KV, следующий токен — по логитам.
    auto plain = [&](size_t p) -> bool {
        std::vector<llama_token> one{next};
        if (eval_tokens(s->t, one, (int) p, Logits::LAST) != 0) return false;
        s->t.kv.push_back(next);
        next = argmax(s->t.ctx, -1, s->n_vocab, banned);
        return true;
    };
    while (!done && next >= 0) {
        if (s->abort.load()) break;
        if (!emit(next)) break;
        const size_t p = s->t.kv.size(); // позиция next

        if (!spec || limit - st.gen_tokens < 2) {
            if (!plain(p)) break;
            continue;
        }

        // 1. Черновик догоняет основную модель и предлагает до k токенов.
        std::vector<llama_token> seq = s->t.kv;
        seq.push_back(next);
        std::vector<llama_token> draft;
        if (ensure(s->d, seq, true) == 0) {
            const int k = std::min(k_cur, limit - st.gen_tokens);
            for (int j = 0; j < k; ++j) {
                const llama_token dj = argmax(s->d.ctx, -1, s->n_vocab, banned);
                if (dj < 0) break;
                draft.push_back(dj);
                if (llama_vocab_is_eog(s->vocab, dj) || j == k - 1) break;
                std::vector<llama_token> one{dj};
                if (eval_tokens(s->d, one, (int) s->d.kv.size(), Logits::LAST) != 0) break;
                s->d.kv.push_back(dj);
            }
        } else {
            spec = false;
        }
        if (draft.empty()) {
            if (!plain(p)) break;
            continue;
        }
        st.drafted += (int) draft.size();

        // 2. Основная модель проверяет [next, d1..dm] одним проходом.
        std::vector<llama_token> verify{next};
        verify.insert(verify.end(), draft.begin(), draft.end());
        if (eval_tokens(s->t, verify, (int) p, Logits::ALL) != 0) break;
        s->t.kv.insert(s->t.kv.end(), verify.begin(), verify.end());

        size_t a = 0;
        llama_token correction = -1;
        for (size_t i = 0; i <= draft.size(); ++i) {
            const llama_token ti = argmax(s->t.ctx, (int32_t) i, s->n_vocab, banned);
            if (i < draft.size() && ti == draft[i]) {
                ++a;
                continue;
            }
            correction = ti;
            break;
        }
        st.accepted += (int) a;
        if (a == draft.size()) k_cur = std::min(k_cur + 1, 10);
        else if (a == 0) k_cur = std::max(k_cur - 1, 2);
        // Черновик почти не угадывает — дальше без него (иначе было бы медленнее).
        if (st.drafted >= 24 && st.accepted * 4 < st.drafted) spec = false;
        // 3. Отбросить непринятые черновые токены из KV основной модели.
        truncate(s->t, p + 1 + a);
        for (size_t i = 0; i < a && !done; ++i) {
            if (s->abort.load() || !emit(draft[i])) done = true;
        }
        next = correction;
    }
    st.gen_ms = ms_since(t1);
    return to_jstring(env, out);
}

JNIEXPORT jstring JNICALL
Java_com_foton_llama_LlamaNative_nativeStats(JNIEnv *env, jclass, jlong h) {
    auto *s = reinterpret_cast<Llm *>(h);
    if (!s) return nullptr;
    const Stats &st = s->stats;
    char buf[400];
    std::snprintf(buf, sizeof(buf),
                  "{\"promptTokens\":%d,\"promptMs\":%.1f,\"genTokens\":%d,\"genMs\":%.1f,"
                  "\"prefixTokens\":%d,\"prefixSource\":%d,\"prefixMs\":%.1f,\"drafted\":%d,\"accepted\":%d,\"draft\":%s}",
                  st.prompt_tokens, st.prompt_ms, st.gen_tokens, st.gen_ms,
                  st.prefix_tokens, st.prefix_source, st.prefix_ms, st.drafted, st.accepted,
                  s->d.ok() ? "true" : "false");
    return to_jstring(env, buf);
}

JNIEXPORT jstring JNICALL
Java_com_foton_llama_LlamaNative_nativeSystemInfo(JNIEnv *env, jclass) {
    return to_jstring(env, llama_print_system_info());
}

} // extern "C"
