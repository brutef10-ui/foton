package com.foton.assistant.core

import android.content.Context
import android.content.SharedPreferences
import com.foton.assistant.agent.PermissionCategory
import com.foton.assistant.agent.PermissionLevel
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
    /** GGUF llama.cpp: основная модель. */
    LLM(byteArrayOf(0x47, 0x47, 0x55, 0x46)),
    /** GGUF: маленькая модель-черновик для ускорения. */
    DRAFT(byteArrayOf(0x47, 0x47, 0x55, 0x46)),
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
    /** Любой GGUF с шаблоном Qwen3 / ChatML (например, дообученный вариант) — только через «Выбрать файл». */
    CUSTOM("Своя модель (файл GGUF, совместимый с Qwen3)", "custom.gguf", 500_000_000L, ""),
    ;

    val canDownload: Boolean get() = repo.isNotEmpty()

    override val url: String get() = "https://huggingface.co/$repo/resolve/main/$fileName"
    override val kind: ModelKind get() = ModelKind.LLM
}

/** Ускоритель: маленькая модель той же семьи предлагает слова, основная их проверяет — ответ тот же. */
enum class DraftModelChoice(
    override val title: String,
    override val fileName: String,
    override val approxBytes: Long,
) : ModelChoice {
    QWEN3_06B("Qwen3 0.6B, Q8_0 (≈0,64 ГБ) — ускоритель для Qwen3", "Qwen3-0.6B-Q8_0.gguf", 639_446_688L),
    ;

    override val url: String get() = "https://huggingface.co/Qwen/Qwen3-0.6B-GGUF/resolve/main/$fileName"
    override val kind: ModelKind get() = ModelKind.DRAFT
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
    /** Правила пользователя: по одному на строку, идут в системную часть промпта. */
    val rules: String = "",
    val permissions: Map<PermissionCategory, PermissionLevel> = emptyMap(),
    /** Выписывать факты о пользователе из разговора, когда Фотон засыпает. */
    val autoMemory: Boolean = true,
    /** Ускорять ответы моделью-черновиком (если скачана). */
    val speculative: Boolean = true,
    /** Размышлять перед ответом на задачи (математика, логика, код). */
    val thinkTasks: Boolean = true,
    /** Сколько минут держать модель в памяти после сна (0 — выгружать сразу, -1 — не выгружать). */
    val keepModelMinutes: Int = 15,
    val setupDone: Boolean = false,
) {
    fun permission(c: PermissionCategory): PermissionLevel = permissions[c] ?: c.default

    val ruleList: List<String>
        get() = rules.lines().map { it.trim().removePrefix("-").removePrefix("•").trim() }.filter { it.isNotEmpty() }
}

/** «OPEN_APPS=ALLOW;SEARCH=ASK» ⇄ карта уровней. */
object PermissionCodec {
    fun encode(map: Map<PermissionCategory, PermissionLevel>): String =
        map.entries.sortedBy { it.key.ordinal }.joinToString(";") { "${it.key.name}=${it.value.name}" }

    fun decode(s: String?): Map<PermissionCategory, PermissionLevel> {
        if (s.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<PermissionCategory, PermissionLevel>()
        for (part in s.split(';')) {
            val (k, v) = part.split('=').takeIf { it.size == 2 } ?: continue
            val c = runCatching { PermissionCategory.valueOf(k.trim()) }.getOrNull() ?: continue
            val l = runCatching { PermissionLevel.valueOf(v.trim()) }.getOrNull() ?: continue
            out[c] = l
        }
        return out
    }
}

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
            rules = prefs.getString("rules", d.rules) ?: "",
            permissions = PermissionCodec.decode(prefs.getString("permissions", null)),
            autoMemory = prefs.getBoolean("autoMemory", d.autoMemory),
            speculative = prefs.getBoolean("speculative", d.speculative),
            thinkTasks = prefs.getBoolean("thinkTasks", d.thinkTasks),
            keepModelMinutes = prefs.getInt("keepModelMinutes", d.keepModelMinutes),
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
            .putString("rules", s.rules)
            .putString("permissions", PermissionCodec.encode(s.permissions))
            .putBoolean("autoMemory", s.autoMemory)
            .putBoolean("speculative", s.speculative)
            .putBoolean("thinkTasks", s.thinkTasks)
            .putInt("keepModelMinutes", s.keepModelMinutes)
            .putBoolean("setupDone", s.setupDone)
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, fallback: E): E =
        name?.let { runCatching { enumValueOf<E>(it) }.getOrNull() } ?: fallback
}
