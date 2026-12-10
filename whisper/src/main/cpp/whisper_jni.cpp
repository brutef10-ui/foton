// JNI-мост Фотона к whisper.cpp: загрузка модели, распознавание, прерывание.
#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <string>
#include <vector>
#include "whisper.h"

#define TAG "FotonWhisper"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

namespace {

struct Engine {
    whisper_context *ctx = nullptr;
    std::atomic<bool> abort{false};
    float lastNoSpeechProb = 0.0f;
};

void log_cb(enum ggml_log_level level, const char *text, void *) {
    if (level >= GGML_LOG_LEVEL_WARN) __android_log_write(ANDROID_LOG_WARN, TAG, text);
}

bool abort_cb(void *user) {
    auto *e = static_cast<Engine *>(user);
    return e->abort.load();
}

std::string jstr(JNIEnv *env, jstring s) {
    if (!s) return {};
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

// Java String из UTF-8 без NewStringUTF (тот ломается на 4-байтовых символах).
jstring utf8_to_jstring(JNIEnv *env, const std::string &s) {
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

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_foton_whisper_WhisperNative_nativeInit(JNIEnv *env, jclass, jstring modelPath, jboolean flashAttn) {
    whisper_log_set(log_cb, nullptr);
    std::string path = jstr(env, modelPath);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    cparams.flash_attn = flashAttn;
    whisper_context *ctx = whisper_init_from_file_with_params(path.c_str(), cparams);
    if (!ctx) {
        LOGW("failed to load model %s", path.c_str());
        return 0;
    }
    auto *e = new Engine();
    e->ctx = ctx;
    LOGI("model loaded: %s", whisper_model_type_readable(ctx));
    return reinterpret_cast<jlong>(e);
}

JNIEXPORT void JNICALL
Java_com_foton_whisper_WhisperNative_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e) return;
    if (e->ctx) whisper_free(e->ctx);
    delete e;
}

JNIEXPORT void JNICALL
Java_com_foton_whisper_WhisperNative_nativeAbort(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (e) e->abort.store(true);
}

JNIEXPORT jfloat JNICALL
Java_com_foton_whisper_WhisperNative_nativeLastNoSpeechProb(JNIEnv *, jclass, jlong handle) {
    auto *e = reinterpret_cast<Engine *>(handle);
    return e ? e->lastNoSpeechProb : 0.0f;
}

JNIEXPORT jstring JNICALL
Java_com_foton_whisper_WhisperNative_nativeTranscribe(JNIEnv *env, jclass, jlong handle, jfloatArray samples,
                                                      jstring language, jint threads, jint audioCtx,
                                                      jstring initialPrompt) {
    auto *e = reinterpret_cast<Engine *>(handle);
    if (!e || !e->ctx) return nullptr;
    e->abort.store(false);
    e->lastNoSpeechProb = 0.0f;

    jsize n = env->GetArrayLength(samples);
    std::vector<float> pcm((size_t) n);
    env->GetFloatArrayRegion(samples, 0, n, pcm.data());

    std::string lang = jstr(env, language);
    std::string prompt = jstr(env, initialPrompt);

    whisper_full_params p = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    p.n_threads = threads > 0 ? threads : 4;
    p.language = lang.empty() ? "ru" : lang.c_str();
    p.translate = false;
    p.no_context = true;
    p.no_timestamps = true;
    p.single_segment = false;
    p.print_progress = false;
    p.print_realtime = false;
    p.print_special = false;
    p.print_timestamps = false;
    p.suppress_blank = true;
    p.suppress_nst = true;
    p.audio_ctx = audioCtx > 0 ? audioCtx : 0;
    p.initial_prompt = prompt.empty() ? nullptr : prompt.c_str();
    p.abort_callback = abort_cb;
    p.abort_callback_user_data = e;

    int rc = whisper_full(e->ctx, p, pcm.data(), (int) pcm.size());
    if (rc != 0) {
        LOGW("whisper_full failed: %d", rc);
        return nullptr;
    }

    std::string text;
    float noSpeech = 0.0f;
    const int segments = whisper_full_n_segments(e->ctx);
    for (int i = 0; i < segments; ++i) {
        text += whisper_full_get_segment_text(e->ctx, i);
        float ns = whisper_full_get_segment_no_speech_prob(e->ctx, i);
        if (ns > noSpeech) noSpeech = ns;
    }
    e->lastNoSpeechProb = noSpeech;
    return utf8_to_jstring(env, text);
}

JNIEXPORT jstring JNICALL
Java_com_foton_whisper_WhisperNative_nativeSystemInfo(JNIEnv *env, jclass) {
    return utf8_to_jstring(env, whisper_print_system_info());
}

} // extern "C"
