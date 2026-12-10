package com.foton.assistant.assistant

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.foton.assistant.audio.AudioCapture
import com.foton.assistant.audio.UtteranceSegmenter
import com.foton.assistant.audio.VoiceAnalyzer
import com.foton.assistant.core.History
import com.foton.assistant.core.HistoryEntry
import com.foton.assistant.core.Settings
import com.foton.assistant.model.ModelManager
import com.foton.assistant.overlay.BubbleKind
import com.foton.assistant.overlay.OverlayManager
import com.foton.assistant.service.ListeningService
import com.foton.assistant.stt.SpeechToText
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
import kotlinx.coroutines.withContext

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
        session?.cancel()
        session = null
        utterances?.close()
        utterances = null
        overlay.hide()
        ListeningService.stop(context)
        scope.launch { withContext(NonCancellable) { stt.unload() } }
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
        val modelFile = models.file(s.whisperModel)
        val ready = CompletableDeferred<Result<Unit>>()

        // Загрузка Whisper сразу при активации, параллельно с речью пользователя.
        if (!models.isReady(s.whisperModel)) {
            ready.complete(Result.failure(IllegalStateException("Модель распознавания не скачана")))
            say("Модель распознавания не скачана. Открой Фотон → Мастер настройки.", BubbleKind.ERROR, 8000)
        } else {
            launch {
                ready.complete(runCatching { stt.load(modelFile) })
            }
        }

        launch { silenceWatchdog() }

        for (pcm in channel) {
            overlay.setThinking(true)
            _status.value = "Распознаю…"
            val loaded = ready.await()
            if (loaded.isFailure) {
                overlay.setThinking(false)
                _status.value = "Слушаю"
                say("Распознавание недоступно: ${loaded.exceptionOrNull()?.message}", BubbleKind.ERROR, 6000)
                continue
            }
            val res = runCatching { stt.transcribe(pcm, s.whisperThreads, s.whisperFastMode) }
            if (_mode.value != Mode.ACTIVE) break
            overlay.setThinking(false)
            _status.value = "Слушаю"
            res.onSuccess { r ->
                val text = r.text ?: return@onSuccess
                val secs = pcm.size / 16000f
                Log.i(TAG, "stt %.1fs audio in %d ms".format(secs, r.millis))
                history.add(HistoryEntry(System.currentTimeMillis(), text, "распознано за ${r.millis} мс"))
                say(text)
            }.onFailure {
                say("Ошибка распознавания: ${it.message}", BubbleKind.ERROR, 6000)
            }
        }
    }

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
