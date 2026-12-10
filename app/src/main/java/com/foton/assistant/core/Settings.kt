package com.foton.assistant.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class OverlayCorner(val title: String) {
    BOTTOM_RIGHT("Справа снизу"),
    BOTTOM_LEFT("Слева снизу"),
    TOP_RIGHT("Справа сверху"),
    TOP_LEFT("Слева сверху"),
}

/** Вид модели: где лежит и как проверить, что файл — та самая модель. */
enum class ModelKind(val magic: ByteArray) {
    /** ggml-файл whisper.cpp: GGML_FILE_MAGIC 0x67676d6c, little-endian. */
    WHISPER(byteArrayOf(0x6c, 0x6d, 0x67, 0x67)),
    /** GGUF llama.cpp. */
    LLM(byteArrayOf(0x47, 0x47, 0x55, 0x46)),
}

interface ModelChoice {
    val name: String
    val title: String
    val fileName: String
    val approxBytes: Long
    val url: String
    val kind: ModelKind
}

enum class WhisperModelChoice(override val title: String, override val fileName: String, override val approxBytes: Long) : ModelChoice {
    SMALL_Q8("Whisper small, сжатая Q8 (≈265 МБ) — быстрее", "ggml-small-q8_0.bin", 264_464_607L),
    SMALL_F16("Whisper small, полная (≈488 МБ)", "ggml-small.bin", 487_601_967L),
    ;

    override val url: String get() = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/$fileName"
    override val kind: ModelKind get() = ModelKind.WHISPER
}

enum class LlmModelChoice(
    override val title: String,
    override val fileName: String,
    override val approxBytes: Long,
    private val repo: String,
) : ModelChoice {
    QWEN3_8B("Qwen3 8B, Q4_K_M (≈5 ГБ) — основная", "Qwen3-8B-Q4_K_M.gguf", 5_027_783_488L, "Qwen/Qwen3-8B-GGUF"),
    QWEN3_4B("Qwen3 4B, Q4_K_M (≈2,5 ГБ) — запасная: быстрее, но проще", "Qwen3-4B-Q4_K_M.gguf", 2_497_280_256L, "Qwen/Qwen3-4B-GGUF"),
    ;

    override val url: String get() = "https://huggingface.co/$repo/resolve/main/$fileName"
    override val kind: ModelKind get() = ModelKind.LLM
}

data class FotonSettings(
    val hotkey: List<Int> = Hotkey.DEFAULT,
    val autoSleepMinutes: Int = 0,
    val overlaySizeDp: Int = 64,
    val overlayCorner: OverlayCorner = OverlayCorner.BOTTOM_RIGHT,
    /** Положение после перетаскивания, -1 = по углу. */
    val overlayX: Int = -1,
    val overlayY: Int = -1,
    val whisperModel: WhisperModelChoice = WhisperModelChoice.SMALL_Q8,
    val whisperThreads: Int = 4,
    val whisperFastMode: Boolean = false,
    val llmModel: LlmModelChoice = LlmModelChoice.QWEN3_8B,
    /** Потоки генерации (по одному токену) и обработки промпта. */
    val llmThreads: Int = 4,
    val llmBatchThreads: Int = 8,
    /** Пауза тишины, после которой фраза считается законченной. */
    val endOfSpeechMs: Int = 800,
    /** Чувствительность микрофона: 0 — низкая, 1 — средняя, 2 — высокая. */
    val micSensitivity: Int = 1,
    val setupDone: Boolean = false,
)

/** Настройки в SharedPreferences, наружу — StateFlow. */
class Settings(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("foton_settings", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<FotonSettings> = _state.asStateFlow()
    val current: FotonSettings get() = _state.value

    fun update(block: (FotonSettings) -> FotonSettings) {
        val next = block(_state.value)
        write(next)
        _state.value = next
    }

    private fun read(): FotonSettings {
        val d = FotonSettings()
        return FotonSettings(
            hotkey = Hotkey.parse(prefs.getString("hotkey", null)) ?: d.hotkey,
            autoSleepMinutes = prefs.getInt("autoSleepMinutes", d.autoSleepMinutes),
            overlaySizeDp = prefs.getInt("overlaySizeDp", d.overlaySizeDp),
            overlayCorner = enumOr(prefs.getString("overlayCorner", null), d.overlayCorner),
            overlayX = prefs.getInt("overlayX", d.overlayX),
            overlayY = prefs.getInt("overlayY", d.overlayY),
            whisperModel = enumOr(prefs.getString("whisperModel", null), d.whisperModel),
            whisperThreads = prefs.getInt("whisperThreads", d.whisperThreads),
            whisperFastMode = prefs.getBoolean("whisperFastMode", d.whisperFastMode),
            llmModel = enumOr(prefs.getString("llmModel", null), d.llmModel),
            llmThreads = prefs.getInt("llmThreads", d.llmThreads),
            llmBatchThreads = prefs.getInt("llmBatchThreads", d.llmBatchThreads),
            endOfSpeechMs = prefs.getInt("endOfSpeechMs", d.endOfSpeechMs),
            micSensitivity = prefs.getInt("micSensitivity", d.micSensitivity),
            setupDone = prefs.getBoolean("setupDone", d.setupDone),
        )
    }

    private fun write(s: FotonSettings) {
        prefs.edit()
            .putString("hotkey", Hotkey.serialize(s.hotkey))
            .putInt("autoSleepMinutes", s.autoSleepMinutes)
            .putInt("overlaySizeDp", s.overlaySizeDp)
            .putString("overlayCorner", s.overlayCorner.name)
            .putInt("overlayX", s.overlayX)
            .putInt("overlayY", s.overlayY)
            .putString("whisperModel", s.whisperModel.name)
            .putInt("whisperThreads", s.whisperThreads)
            .putBoolean("whisperFastMode", s.whisperFastMode)
            .putString("llmModel", s.llmModel.name)
            .putInt("llmThreads", s.llmThreads)
            .putInt("llmBatchThreads", s.llmBatchThreads)
            .putInt("endOfSpeechMs", s.endOfSpeechMs)
            .putInt("micSensitivity", s.micSensitivity)
            .putBoolean("setupDone", s.setupDone)
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
        name?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: fallback
}
