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
import com.foton.assistant.audio.AudioCapture
import com.foton.assistant.audio.UtteranceSegmenter
import com.foton.assistant.audio.VoiceAnalyzer
import com.foton.assistant.core.History
import com.foton.assistant.core.HistoryEntry
import com.foton.assistant.core.FotonSettings
import com.foton.assistant.core.Settings
import com.foton.assistant.llm.LlmLoadInfo
import com.foton.assistant.llm.LlmService
import com.foton.assistant.model.ModelManager
import com.foton.assistant.overlay.BubbleKind
import com.foton.assistant.overlay.OverlayManager
import com.foton.assistant.service.ListeningService
import com.foton.assistant.stt.SpeechToText
import com.foton.llama.LlamaParams
import com.foton.llama.PrefixSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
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
 * Режимы Фотона. Сон: круга нет, микрофон выключен, модели выгружены.
 * Активный: круг виден, микрофон слушает, фразы распознаются одна за другой.
 */
class AssistantController(
    private val context: Context,
    private val settings: Settings,
    private val models: ModelManager,
    val history: History,
) {
    enum class Mode { SLEEP, ACTIVE }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val overlay = OverlayManager(context, settings, onTap = { deactivate("касание круга") })

    private val _mode = MutableStateFlow(Mode.SLEEP)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    /** Короткая строка о том, что сейчас происходит (для главного экрана). */
    private val _status = MutableStateFlow("Спит")
    val status: StateFlow<String> = _status.asStateFlow()

    private val analyzer = VoiceAnalyzer()
    private val stt = SpeechToText()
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
    private var capture: AudioCapture? = null
    private var session: Job? = null
    private var utterances: Channel<FloatArray>? = null
    private var segmenter: UtteranceSegmenter? = null
    private var micStarted = false
    private var lastToggleAt = 0L
    @Volatile private var lastSpeechAt = 0L

    fun toggle(source: String) {
        val now = SystemClock.uptimeMillis()
        if (now - lastToggleAt < 400) return
        lastToggleAt = now
        if (_mode.value == Mode.SLEEP) activate(source) else deactivate(source)
    }

    fun activate(source: String) {
        if (_mode.value == Mode.ACTIVE) return
        Log.i(TAG, "activate: $source")
        _mode.value = Mode.ACTIVE
        _status.value = "Слушаю"
        lastSpeechAt = SystemClock.uptimeMillis()
        micStarted = false

        // 1. Сначала оверлей (видимое окно), 2. потом foreground-служба микрофона.
        val shown = overlay.show()
        if (!shown) _status.value = "Слушаю (круг не показать: включи службу Фотона)"

        val channel = Channel<FloatArray>(capacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
        utterances = channel
        segmenter = UtteranceSegmenter(endSilenceMs = settings.current.endOfSpeechMs) { pcm ->
            channel.trySend(pcm)
        }

        try {
            ListeningService.start(context)
        } catch (e: Exception) {
            Log.w(TAG, "FGS start failed, mic directly", e)
            startMic()
        }

        session = scope.launch { runSession(channel) }
    }

    fun deactivate(reason: String) {
        if (_mode.value == Mode.SLEEP) return
        Log.i(TAG, "deactivate: $reason")
        _mode.value = Mode.SLEEP
        _status.value = "Спит"
        stopMic()
        stt.abort()
        llm.abort()
        session?.cancel()
        session = null
        utterances?.close()
        utterances = null
        overlay.hide()
        ListeningService.stop(context)
        scope.launch {
            withContext(NonCancellable) {
                stt.unload()
                if (_mode.value == Mode.SLEEP && !textTestOpen) llm.unload()
            }
        }
    }

    /** Колбэк службы: foreground запущен (или нет) — включаем микрофон. */
    fun onListeningServiceStarted(ok: Boolean, error: String?) {
        if (!ok) Log.w(TAG, "FGS failed: $error")
        if (_mode.value == Mode.ACTIVE) startMic()
    }

    fun onAccessibilityConnected() {
        if (_mode.value == Mode.ACTIVE && !overlay.isShowing) overlay.show()
    }

    fun onAccessibilityLost() {
        overlay.removeAll()
        overlay.attachAccessibility(null)
    }

    private fun startMic() {
        if (micStarted || _mode.value != Mode.ACTIVE) return
        micStarted = true
        val s = settings.current
        analyzer.reset()
        analyzer.sensitivity = s.micSensitivity
        segmenter?.endSilenceMs = s.endOfSpeechMs
        capture = AudioCapture(
            onFrame = { frame ->
                val v = analyzer.process(frame)
                segmenter?.push(frame, analyzer.voicedNow)
                if (v.speaking) lastSpeechAt = SystemClock.uptimeMillis()
                overlay.setVoice(v)
            },
            onSilenced = {
                scope.launch {
                    say("Система глушит микрофон. Проверь разрешение «Микрофон» и что Фотон не в спящих приложениях.", BubbleKind.ERROR, 8000)
                }
            },
            onError = { msg -> scope.launch { say(msg, BubbleKind.ERROR, 8000) } },
        ).also { it.start() }
    }

    /** Текст рядом с кругом — только в активном режиме (после сна запоздавшие сообщения не всплывают). */
    private fun say(text: String, kind: BubbleKind = BubbleKind.TEXT, durationMs: Long = 0) {
        if (_mode.value != Mode.ACTIVE) return
        if (durationMs > 0) overlay.showText(text, kind, durationMs) else overlay.showText(text, kind)
    }

    private fun stopMic() {
        capture?.stop()
        capture = null
        micStarted = false
    }

    private suspend fun runSession(channel: Channel<FloatArray>) = coroutineScope {
        val s = settings.current
        val sttReady = CompletableDeferred<Result<Unit>>()
        val llmReady = CompletableDeferred<Result<LlmLoadInfo>>()

        // Whisper и Qwen грузятся сразу при активации, параллельно с речью пользователя.
        if (!models.isReady(s.whisperModel)) {
            sttReady.complete(Result.failure(IllegalStateException("Модель распознавания не скачана")))
            say("Модель распознавания не скачана. Открой Фотон → Мастер настройки.", BubbleKind.ERROR, 8000)
        } else {
            launch { sttReady.complete(runCatching { stt.load(models.file(s.whisperModel)) }) }
        }
        if (!models.isReady(s.llmModel)) {
            llmReady.complete(Result.failure(IllegalStateException("Языковая модель не скачана")))
        } else {
            launch { llmReady.complete(runCatching { loadLlm(s) }) }
        }

        launch { silenceWatchdog() }

        for (pcm in channel) {
            overlay.setThinking(true)
            _status.value = "Распознаю…"
            val loaded = sttReady.await()
            if (loaded.isFailure) {
                idle()
                say("Распознавание недоступно: ${loaded.exceptionOrNull()?.message}", BubbleKind.ERROR, 6000)
                continue
            }
            val heard = runCatching { stt.transcribe(pcm, s.whisperThreads, s.whisperFastMode) }
            if (_mode.value != Mode.ACTIVE) break
            val sttResult = heard.getOrElse {
                idle()
                say("Ошибка распознавания: ${it.message}", BubbleKind.ERROR, 6000)
                continue
            }
            val text = sttResult.text
            if (text == null) {
                idle()
                continue
            }
            Log.i(TAG, "stt %.1fs audio in %d ms".format(pcm.size / 16000f, sttResult.millis))

            if (!llmReady.isCompleted) {
                _status.value = "Готовлю модель…"
                say("«$text» — модель ещё загружается", BubbleKind.STATUS)
            } else {
                say("«$text»", BubbleKind.STATUS)
            }
            val llmLoad = llmReady.await()
            if (llmLoad.isFailure) {
                idle()
                val why = llmLoad.exceptionOrNull()?.message ?: "ошибка"
                say("$text\n\n$why. Скачай Qwen в мастере настройки.", BubbleKind.ERROR, 8000)
                history.add(HistoryEntry(System.currentTimeMillis(), text, why, "речь ${sttResult.millis} мс", ok = false))
                continue
            }

            _status.value = "Думаю…"
            val result = runCatching { llmLock.withLock { agent.run(text) } }
            if (_mode.value != Mode.ACTIVE) break
            idle()
            result.onSuccess { r ->
                say(r.reply, if (r.ok) BubbleKind.TEXT else BubbleKind.ERROR, if (r.ok) 4000 else 7000)
                history.add(HistoryEntry(System.currentTimeMillis(), text, r.reply, details(sttResult.millis, r), r.ok))
            }.onFailure {
                val msg = "Ошибка модели: ${it.message}"
                say(msg, BubbleKind.ERROR, 6000)
                history.add(HistoryEntry(System.currentTimeMillis(), text, msg, "речь ${sttResult.millis} мс", ok = false))
            }
        }
    }

    private fun idle() {
        overlay.setThinking(false)
        if (_mode.value == Mode.ACTIVE) _status.value = "Слушаю"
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

    private fun details(sttMs: Long, r: AgentResult): String = buildString {
        append("речь $sttMs мс · Qwen ${r.llmMs} мс (${r.promptTokens}+${r.genTokens} ток")
        r.stats.lastOrNull()?.let { if (it.genTokens > 0) append(", %.1f ток/с".format(it.tokensPerSecond)) }
        append(")")
        for (st in r.steps) append("\n• ").append(st.description).append(if (st.result.ok) "" else " ✗")
    }

    // ---- Проверка текстом (экран в приложении) ----

    @Volatile private var textTestOpen = false

    /** Состояние для экрана проверки: загрузка, промпт и т. п. */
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
        if (!models.isReady(s.llmModel)) return TextRun(null, null, "Языковая модель не скачана: Мастер настройки → шаг 6")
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

    private suspend fun silenceWatchdog() {
        while (currentCoroutineContext().isActive && _mode.value == Mode.ACTIVE) {
            delay(5_000)
            val minutes = settings.current.autoSleepMinutes
            if (minutes > 0 && SystemClock.uptimeMillis() - lastSpeechAt > minutes * 60_000L) {
                deactivate("тишина $minutes мин")
                return
            }
        }
    }

    companion object {
        private const val TAG = "Foton"
    }
}
