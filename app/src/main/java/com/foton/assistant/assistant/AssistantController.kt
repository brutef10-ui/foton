package com.foton.assistant.assistant

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.foton.assistant.actions.AppIndex
import com.foton.assistant.actions.Launcher
import com.foton.assistant.agent.Agent
import com.foton.assistant.agent.AgentResult
import com.foton.assistant.agent.OpenAppInfoTool
import com.foton.assistant.agent.OpenAppTool
import com.foton.assistant.agent.OpenSettingsTool
import com.foton.assistant.agent.ToolRegistry
import com.foton.assistant.core.FotonSettings
import com.foton.assistant.core.History
import com.foton.assistant.core.HistoryEntry
import com.foton.assistant.core.Settings
import com.foton.assistant.llm.LlmLoadInfo
import com.foton.assistant.llm.LlmService
import com.foton.assistant.model.ModelManager
import com.foton.assistant.overlay.BubbleKind
import com.foton.assistant.overlay.OverlayManager
import com.foton.assistant.service.ActiveService
import com.foton.llama.LlamaParams
import com.foton.llama.PrefixSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Режимы Фотона. Сон: круга нет, модель выгружена. Активный: круг и поле команды на экране,
 * Qwen в памяти, команды выполняются по очереди.
 */
class AssistantController(
    private val context: Context,
    private val settings: Settings,
    private val models: ModelManager,
    val history: History,
) {
    enum class Mode { SLEEP, ACTIVE }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val overlay = OverlayManager(
        context, settings,
        onTap = { deactivate("касание круга") },
        onCommand = { submit(it) },
        onEscape = { deactivate("Esc") },
        onActivity = { lastActivityAt = SystemClock.uptimeMillis() },
    )

    private val _mode = MutableStateFlow(Mode.SLEEP)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    /** Короткая строка о том, что сейчас происходит (для главного экрана). */
    private val _status = MutableStateFlow("Спит")
    val status: StateFlow<String> = _status.asStateFlow()

    private val llm = LlmService(File(context.filesDir, "llm_cache").apply { mkdirs() })
    private val llmLock = Mutex()
    private val appIndex = AppIndex(context)
    private val launcher = Launcher(context)
    val agent = Agent(
        llm,
        ToolRegistry(
            listOf(
                OpenAppTool(appIndex, launcher),
                OpenSettingsTool(launcher),
                OpenAppInfoTool(appIndex, launcher),
            ),
        ),
    )

    private var session: Job? = null
    private var commands: Channel<String>? = null
    private var lastToggleAt = 0L
    @Volatile private var lastActivityAt = 0L

    /** Ярлык, боковая кнопка, кнопка в приложении: включить или выключить. */
    fun toggle(source: String) {
        if (!debounce()) return
        if (_mode.value == Mode.SLEEP) activate(source) else deactivate(source)
    }

    /**
     * Сочетание клавиш. Если Фотон активен, но клавиатура у другого приложения, — вернуть её в поле;
     * если поле уже в фокусе — выключить.
     */
    fun onHotkey() {
        if (!debounce()) return
        when {
            _mode.value == Mode.SLEEP -> activate("сочетание клавиш")
            overlay.isShowing && !overlay.inputFocused -> overlay.focusInput()
            else -> deactivate("сочетание клавиш")
        }
    }

    private fun debounce(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - lastToggleAt < 400) return false
        lastToggleAt = now
        return true
    }

    fun activate(source: String) {
        if (_mode.value == Mode.ACTIVE) return
        Log.i(TAG, "activate: $source")
        _mode.value = Mode.ACTIVE
        _status.value = "Жду команду"
        lastActivityAt = SystemClock.uptimeMillis()

        // 1. Сначала окна (видимое окно даёт право запустить службу из фона), 2. потом foreground-служба.
        val shown = overlay.show()
        if (!shown) _status.value = "Круг не показать: включи службу Фотона"
        runCatching { ActiveService.start(context) }.onFailure { Log.w(TAG, "FGS start failed", it) }

        val channel = Channel<String>(capacity = 8)
        commands = channel
        session = scope.launch { runSession(channel) }
    }

    fun deactivate(reason: String) {
        if (_mode.value == Mode.SLEEP) return
        Log.i(TAG, "deactivate: $reason")
        _mode.value = Mode.SLEEP
        _status.value = "Спит"
        llm.abort()
        session?.cancel()
        session = null
        commands?.close()
        commands = null
        overlay.setThinking(false)
        overlay.hide()
        ActiveService.stop(context)
        scope.launch {
            withContext(NonCancellable) {
                if (_mode.value == Mode.SLEEP && !textTestOpen) llm.unload()
            }
        }
    }

    fun onAccessibilityConnected() {
        if (_mode.value == Mode.ACTIVE && !overlay.isShowing) overlay.show()
    }

    fun onAccessibilityLost() {
        overlay.removeAll()
        overlay.attachAccessibility(null)
    }

    private fun submit(text: String) {
        if (_mode.value != Mode.ACTIVE) return
        commands?.trySend(text)
    }

    /** Текст у поля — только в активном режиме (после сна запоздавшие сообщения не всплывают). */
    private fun say(text: String, kind: BubbleKind = BubbleKind.TEXT, durationMs: Long = -1) {
        if (_mode.value != Mode.ACTIVE) return
        if (durationMs >= 0) overlay.showText(text, kind, durationMs) else overlay.showText(text, kind)
    }

    private suspend fun runSession(channel: Channel<String>) = coroutineScope {
        val s = settings.current
        val llmReady = CompletableDeferred<Result<LlmLoadInfo>>()

        // Qwen грузится сразу при активации, пока пользователь печатает.
        if (!models.isReady(s.llmModel)) {
            llmReady.complete(Result.failure(IllegalStateException("Языковая модель не скачана")))
            say("Языковая модель не скачана: открой Фотон → Мастер настройки.", BubbleKind.ERROR, 10_000)
        } else {
            launch { llmReady.complete(runCatching { loadLlm(s) }) }
        }

        launch { inactivityWatchdog() }

        for (text in channel) {
            lastActivityAt = SystemClock.uptimeMillis()
            overlay.setThinking(true)
            if (!llmReady.isCompleted) {
                _status.value = "Загружаю модель…"
                say("› $text\nзагружаю модель…", BubbleKind.STATUS, 0)
            } else {
                say("› $text", BubbleKind.STATUS, 0)
            }
            val load = llmReady.await()
            if (load.isFailure) {
                idle()
                val why = load.exceptionOrNull()?.message ?: "ошибка"
                overlay.flash(false)
                say("$why. Скачай Qwen в мастере настройки.", BubbleKind.ERROR)
                history.add(HistoryEntry(System.currentTimeMillis(), text, why, ok = false))
                continue
            }

            _status.value = "Думаю…"
            val result = runCatching { llmLock.withLock { agent.run(text) } }
            if (_mode.value != Mode.ACTIVE) break
            idle()
            result.onSuccess { r ->
                overlay.flash(r.ok)
                say(r.reply, if (r.ok) BubbleKind.TEXT else BubbleKind.ERROR)
                history.add(HistoryEntry(System.currentTimeMillis(), text, r.reply, details(r), r.ok))
            }.onFailure {
                val msg = "Ошибка модели: ${it.message}"
                overlay.flash(false)
                say(msg, BubbleKind.ERROR)
                history.add(HistoryEntry(System.currentTimeMillis(), text, msg, ok = false))
            }
        }
    }

    private fun idle() {
        overlay.setThinking(false)
        if (_mode.value == Mode.ACTIVE) _status.value = "Жду команду"
    }

    private suspend fun loadLlm(s: FotonSettings): LlmLoadInfo {
        val info = llm.ensureLoaded(
            models.file(s.llmModel),
            LlamaParams(threads = s.llmThreads, threadsBatch = s.llmBatchThreads),
            agent.systemPrefix,
        )
        if (info.prefixSource == PrefixSource.COMPUTED) {
            Log.i(TAG, "system prompt computed: ${info.prefixTokens} tok in ${info.prefixMs} ms (saved to disk)")
        }
        return info
    }

    private fun details(r: AgentResult): String = buildString {
        append("Qwen ${r.llmMs} мс (${r.promptTokens}+${r.genTokens} ток")
        r.stats.lastOrNull()?.let { if (it.genTokens > 0) append(", %.1f ток/с".format(it.tokensPerSecond)) }
        append(")")
        for (st in r.steps) append("\n• ").append(st.description).append(if (st.result.ok) "" else " ✗")
    }

    private suspend fun inactivityWatchdog() {
        while (currentCoroutineContext().isActive && _mode.value == Mode.ACTIVE) {
            delay(5_000)
            val minutes = settings.current.autoSleepMinutes
            if (minutes > 0 && SystemClock.uptimeMillis() - lastActivityAt > minutes * 60_000L) {
                deactivate("нет активности $minutes мин")
                return
            }
        }
    }

    // ---- Проверка текстом (экран в приложении) ----

    @Volatile private var textTestOpen = false

    private val _llmStatus = MutableStateFlow("Модель не загружена")
    val llmStatus: StateFlow<String> = _llmStatus.asStateFlow()

    fun onTextTestOpened() {
        textTestOpen = true
    }

    fun onTextTestClosed() {
        textTestOpen = false
        if (_mode.value == Mode.SLEEP) scope.launch { withContext(NonCancellable) { llm.unload() } }
        _llmStatus.value = "Модель не загружена"
    }

    data class TextRun(val result: AgentResult?, val load: LlmLoadInfo?, val error: String?)

    suspend fun textCommand(text: String, dryRun: Boolean): TextRun {
        val s = settings.current
        if (!models.isReady(s.llmModel)) return TextRun(null, null, "Языковая модель не скачана: Мастер настройки")
        return llmLock.withLock {
            _llmStatus.value = if (llm.isLoaded) "Проверяю системный промпт…" else "Загружаю Qwen (≈5–15 с)…"
            val load = runCatching { loadLlm(s) }.getOrElse {
                _llmStatus.value = "Ошибка загрузки"
                return@withLock TextRun(null, null, it.message ?: "Ошибка загрузки")
            }
            _llmStatus.value = "Думаю…"
            val r = runCatching { agent.run(text, dryRun) }
            _llmStatus.value = "Модель загружена"
            r.fold({ TextRun(it, load, null) }, { TextRun(null, load, it.message ?: "Ошибка генерации") })
        }
    }

    fun abortText() = llm.abort()

    fun clearLlmCache() = llm.clearCache()

    companion object {
        private const val TAG = "Foton"
    }
}
