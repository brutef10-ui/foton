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
    val llmModel: LlmModelChoice = LlmModelChoice.QWEN3_8B,
    /** Потоки генерации (по одному токену) и обработки промпта. */
    val llmThreads: Int = 4,
    val llmBatchThreads: Int = 8,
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
            llmModel = enumOr(prefs.getString("llmModel", null), d.llmModel),
            llmThreads = prefs.getInt("llmThreads", d.llmThreads),
            llmBatchThreads = prefs.getInt("llmBatchThreads", d.llmBatchThreads),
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
            .putString("llmModel", s.llmModel.name)
            .putInt("llmThreads", s.llmThreads)
            .putInt("llmBatchThreads", s.llmBatchThreads)
            .putBoolean("setupDone", s.setupDone)
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
        name?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: fallback
}
