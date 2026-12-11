package com.foton.assistant.assistant

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.foton.assistant.actions.AppIndex
import com.foton.assistant.actions.Launcher
import com.foton.assistant.agent.Agent
import com.foton.assistant.agent.AgentResult
import com.foton.assistant.agent.MemoryExtractor
import com.foton.assistant.agent.OpenAppInfoTool
import com.foton.assistant.agent.OpenAppTool
import com.foton.assistant.agent.OpenSettingsTool
import com.foton.assistant.agent.PermissionCategory
import com.foton.assistant.agent.PermissionGate
import com.foton.assistant.agent.PermissionLevel
import com.foton.assistant.agent.AskClaudeTool
import com.foton.assistant.agent.DeepResearchTool
import com.foton.assistant.agent.Fallbacks
import com.foton.assistant.agent.OpenChatTool
import com.foton.assistant.agent.ReadChatTool
import com.foton.assistant.agent.SendInChatTool
import com.foton.assistant.agent.SendMessageTool
import com.foton.assistant.claude.ClaudeBridge
import com.foton.assistant.contacts.ContactsIndex
import com.foton.assistant.research.Research
import com.foton.assistant.research.ResearchStore
import com.foton.assistant.research.Researcher
import com.foton.assistant.service.ResearchService
import com.foton.assistant.agent.PlayVideoTool
import com.foton.assistant.agent.ReadScreenTool
import com.foton.assistant.agent.RememberTool
import com.foton.assistant.agent.SearchTool
import com.foton.assistant.agent.WebLookupTool
import com.foton.assistant.actions.ScreenReader
import com.foton.assistant.core.DraftModelChoice
import com.foton.assistant.net.WebLookup
import com.foton.assistant.service.FotonAccessibilityService
import com.foton.assistant.agent.ToolRegistry
import com.foton.assistant.core.FotonSettings
import com.foton.assistant.core.History
import com.foton.assistant.core.HistoryEntry
import com.foton.assistant.core.Settings
import com.foton.assistant.llm.LlmLoadInfo
import com.foton.assistant.llm.LlmService
import com.foton.assistant.llm.QwenPrompt
import com.foton.assistant.memory.Fact
import com.foton.assistant.memory.MemoryStore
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
    val memory: MemoryStore,
) {
    enum class Mode { SLEEP, ACTIVE }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val overlay = OverlayManager(
        context, settings,
        onTap = { deactivate("касание круга") },
        onCommand = { submit(it) },
        onEscape = { deactivate("Esc") },
        onActivity = { lastActivityAt = SystemClock.uptimeMillis() },
        onNewDialog = { newDialog() },
    )
    private val main = Handler(Looper.getMainLooper())

    private val _mode = MutableStateFlow(Mode.SLEEP)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    /** Короткая строка о том, что сейчас происходит (для главного экрана). */
    private val _status = MutableStateFlow("Спит")
    val status: StateFlow<String> = _status.asStateFlow()

    private val llm = LlmService(File(context.filesDir, "llm_cache").apply { mkdirs() })
    private val llmLock = Mutex()
    private val appIndex = AppIndex(context)
    private val launcher = Launcher(context)
    private val web = WebLookup()
    val contacts = ContactsIndex(context)
    val claude = ClaudeBridge(context)
    val research = ResearchStore(context)
    val agent = Agent(
        llm,
        ToolRegistry(
            listOf(
                OpenAppTool(appIndex, launcher),
                OpenSettingsTool(launcher),
                OpenAppInfoTool(appIndex, launcher),
                PlayVideoTool(launcher, web) { settings.current.permission(PermissionCategory.INTERNET) != PermissionLevel.DENY },
                SearchTool(launcher),
                WebLookupTool(web),
                ReadScreenTool {
                    withContext(Dispatchers.Default) { FotonAccessibilityService.instance?.let { ScreenReader.read(it) } }
                },
                SendMessageTool(contacts, launcher),
                OpenChatTool(contacts, launcher),
                ReadChatTool({ memory.style.value }, memory::addStyleSamples),
                SendInChatTool(),
                DeepResearchTool(
                    start = { task, useClaude -> startResearch(task, useClaude) },
                    claude = claude,
                    claudeLevel = { settings.current.permission(PermissionCategory.CLAUDE) },
                    ask = { q -> if (overlay.isShowing) overlay.ask(q) else false },
                ),
                AskClaudeTool(claude),
                RememberTool(memory::addFact),
            ),
        ),
        PermissionGate(settings),
    )

    private val researcher = Researcher(llm, llmLock, web, claude) {
        if (!llm.isLoaded) loadLlm(settings.current)
    }
    private val researchJobs = HashMap<Long, Job>()

    /** Запустить исследование в фоне: прогресс — в уведомлении и в «Исследованиях», итог — уведомлением. */
    fun startResearch(task: String, useClaude: Boolean): Long {
        val id = System.currentTimeMillis()
        research.upsert(Research(id, task, Research.Status.RUNNING, "начинаю", "", id))
        ResearchService.start(context, task)
        unloadJob?.cancel()
        var lastNotify = 0L
        researchJobs[id] = scope.launch {
            val result = runCatching {
                researcher.run(task, useClaude) { step ->
                    research.get(id)?.let { research.upsert(it.copy(progress = step)) }
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastNotify > 1500) {
                        lastNotify = now
                        ResearchService.update(context, step)
                    }
                }
            }
            researchJobs.remove(id)
            val r = research.get(id) ?: return@launch
            result.onSuccess { out ->
                research.upsert(
                    r.copy(status = Research.Status.DONE, progress = "готово", report = out.report, finished = System.currentTimeMillis(),
                        sources = out.sources, claude = out.claude),
                )
                ResearchService.done(context, id, "Исследование готово", "$task — ${out.sources} источников. Открой Фотон → Исследования.")
                say("Исследование «$task» готово: Фотон → Исследования", BubbleKind.TEXT, 8000)
                history.add(HistoryEntry(System.currentTimeMillis(), "Исследование: $task", "Готово, ${out.sources} источников" +
                    if (out.claude.isNotEmpty()) "; Claude: ${out.claude}" else ""))
            }.onFailure { e ->
                val cancelled = e is kotlinx.coroutines.CancellationException
                research.upsert(
                    r.copy(status = if (cancelled) Research.Status.CANCELLED else Research.Status.FAILED,
                        progress = if (cancelled) "остановлено" else (e.message ?: "ошибка"), finished = System.currentTimeMillis()),
                )
                if (!cancelled) ResearchService.done(context, id, "Исследование не удалось", "$task: ${e.message}")
            }
            if (researchJobs.isEmpty()) {
                ResearchService.stop(context)
                scheduleUnload()
            }
        }
        return id
    }

    fun cancelResearch(id: Long) {
        researchJobs[id]?.cancel()
    }

    private var session: Job? = null
    private var commands: Channel<String>? = null
    private var lastToggleAt = 0L
    @Volatile private var refreshPrefix = false
    @Volatile private var commandPending = false
    /** Команда, которая ждёт загрузки модели (показывается вместе с прогрессом). */
    @Volatile private var pendingText: String? = null
    /** Как прошла последняя загрузка — один раз показывается в ленте. */
    @Volatile private var lastLoad: com.foton.assistant.llm.LlmLoadInfo? = null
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
        unloadJob?.cancel()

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
                extractFacts()
                scheduleUnload()
            }
        }
    }

    private var unloadJob: Job? = null

    /** Модель остаётся в памяти ещё N минут после сна: повторное включение — мгновенно. */
    private fun scheduleUnload() {
        unloadJob?.cancel()
        if (_mode.value != Mode.SLEEP || textTestOpen || researchJobs.isNotEmpty()) return
        val minutes = settings.current.keepModelMinutes
        if (minutes < 0) return
        unloadJob = scope.launch {
            if (minutes > 0) delay(minutes * 60_000L)
            if (_mode.value == Mode.SLEEP && !textTestOpen && researchJobs.isEmpty()) {
                withContext(NonCancellable) { llm.unload() }
                Log.i(TAG, "model unloaded after sleep")
            }
        }
    }

    /** Новый разговор: контекст беседы забыт, факты о пользователе остаются. */
    fun newDialog() {
        memory.clearDialog()
        refreshPrefix = true
        say("Новый разговор", BubbleKind.STATUS, 2500)
    }

    /** Пока модель в памяти — выписать из свежего разговора факты о пользователе. */
    private suspend fun extractFacts() {
        val s = settings.current
        if (!s.autoMemory || s.permission(PermissionCategory.MEMORY) != PermissionLevel.ALLOW || !llm.isLoaded) return
        val since = memory.extractedUntil
        val fresh = memory.dialog.value.filter { it.time > since }
        if (fresh.sumOf { it.userText.length } < 40) return
        val found = runCatching {
            llmLock.withLock { MemoryExtractor.extract(llm, fresh, memory.facts.value.map { it.text }) }
        }.getOrElse {
            Log.w(TAG, "fact extraction failed", it)
            return
        }
        val added = found.count { memory.addFact(it, Fact.Source.AUTO) }
        memory.extractedUntil = fresh.maxOf { it.time }
        Log.i(TAG, "facts: found ${found.size}, new $added")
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
            val wasLoaded = llm.isLoaded
            launch {
                val t0 = SystemClock.elapsedRealtime()
                val r = runCatching {
                    loadLlm(s) { msg ->
                        main.post {
                            if (_mode.value == Mode.ACTIVE) {
                                val shown = pendingText?.let { "› $it\n$msg" } ?: msg
                                overlay.showText(shown, BubbleKind.STATUS, 0)
                            }
                        }
                    }
                }
                llmReady.complete(r)
                r.onSuccess { info ->
                    lastLoad = info
                    val sec = (SystemClock.elapsedRealtime() - t0) / 1000.0
                    if (!wasLoaded && !commandPending) say("Готов (загрузка %.0f с)".format(sec), BubbleKind.STATUS, 3000)
                }.onFailure { e ->
                    say("Модель не загрузилась: ${e.message}", BubbleKind.ERROR, 10_000)
                }
            }
        }

        launch { inactivityWatchdog() }

        for (text in channel) {
            commandPending = true
            lastActivityAt = SystemClock.uptimeMillis()
            overlay.setThinking(true)
            if (!llmReady.isCompleted) {
                _status.value = "Загружаю модель…"
                pendingText = text
                say("› $text\nжду загрузку модели…", BubbleKind.STATUS, 0)
            } else {
                say("› $text", BubbleKind.STATUS, 0)
            }
            var load = llmReady.await()
            pendingText = null
            if (load.isSuccess && refreshPrefix) {
                // Новый разговор: подхватить свежие правила и факты (считается только их блок).
                refreshPrefix = false
                load = runCatching { loadLlm(settings.current) }
            }
            if (load.isFailure) {
                idle()
                val why = load.exceptionOrNull()?.message ?: "ошибка"
                overlay.flash(false)
                say("$why. Скачай Qwen в мастере настройки.", BubbleKind.ERROR)
                history.add(HistoryEntry(System.currentTimeMillis(), text, why, ok = false))
                continue
            }

            _status.value = "Думаю…"
            val past = memory.dialogFor(System.currentTimeMillis())
            val result = runCatching {
                llmLock.withLock {
                    agent.run(
                        text,
                        history = past,
                        think = settings.current.thinkTasks && Fallbacks.isTask(text),
                        onStatus = { st -> main.post { if (_mode.value == Mode.ACTIVE) overlay.showText(st, BubbleKind.STATUS, 0) } },
                        confirm = { q ->
                            overlay.setThinking(false)
                            val ok = overlay.ask(q)
                            overlay.setThinking(true)
                            ok
                        },
                        onPartial = { partial -> main.post { if (_mode.value == Mode.ACTIVE) overlay.showText(partial, BubbleKind.TEXT, 0) } },
                    )
                }
            }
            if (_mode.value != Mode.ACTIVE) break
            main.removeCallbacksAndMessages(null)
            idle()
            result.onSuccess { r ->
                memory.dropOldest(r.droppedHistory)
                memory.append(r.exchange)
                overlay.flash(r.ok)
                say(r.reply, if (r.ok) BubbleKind.TEXT else BubbleKind.ERROR, 0)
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
        commandPending = false
        overlay.setThinking(false)
        if (_mode.value == Mode.ACTIVE) _status.value = "Жду команду"
    }

    private suspend fun loadLlm(s: FotonSettings, onProgress: ((String) -> Unit)? = null): LlmLoadInfo {
        val block = QwenPrompt.contextBlock(s.ruleList, memory.facts.value.map { it.text })
        val modelFile = models.file(s.llmModel)
        val params = LlamaParams(threads = s.llmThreads, threadsBatch = s.llmBatchThreads)
        var draft = if (s.speculative && models.isReady(DraftModelChoice.QWEN3_06B)) models.file(DraftModelChoice.QWEN3_06B) else null
        if (!llm.isLoaded) {
            // Не хватает памяти — система начнёт выгружать её на диск, и загрузка растянется на минуты.
            val avail = availableMemory()
            val needMain = modelFile.length() + params.nCtx * 80_000L + 700_000_000L
            val needDraft = (draft?.length() ?: 0L) + params.nCtx * 64_000L + 200_000_000L
            if (draft != null && avail < needMain + needDraft) {
                draft = null
                onProgress?.invoke("Мало свободной памяти — ускоритель пропускаю")
                Log.i(TAG, "draft skipped: avail ${avail / 1_000_000} MB")
            }
            if (avail < needMain) {
                val gb = { b: Long -> "%.1f".format(b / 1e9) }
                say(
                    "Свободно ${gb(avail)} ГБ памяти, модели нужно ≈${gb(needMain)} ГБ — загрузка может идти минуты. " +
                        "Закрой тяжёлые приложения (игры, браузер с кучей вкладок).",
                    BubbleKind.ERROR, 12_000,
                )
            }
        }
        val info = llm.ensureLoaded(modelFile, params, agent.systemPrefix, block, draftFile = draft, onProgress = onProgress)
        if (info.prefixSource == PrefixSource.COMPUTED) {
            Log.i(TAG, "system prompt computed: ${info.prefixTokens} tok in ${info.prefixMs} ms (saved to disk)")
        }
        return info
    }

    private fun availableMemory(): Long = runCatching {
        val mi = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java).getMemoryInfo(mi)
        mi.availMem
    }.getOrDefault(Long.MAX_VALUE)

    private fun details(r: AgentResult): String = buildString {
        lastLoad?.let { l ->
            val d = l.describe()
            if (d.isNotEmpty()) append("Загрузка: ").append(d).append('\n')
            lastLoad = null
        }
        append("Qwen ${r.llmMs} мс (${r.promptTokens}+${r.genTokens} ток")
        val genMs = r.stats.sumOf { it.genMs }
        if (r.genTokens > 0 && genMs > 0) append(", %.1f ток/с".format(r.genTokens * 1000.0 / genMs))
        if (r.drafted > 0) append(", ускоритель угадал ${r.accepted * 100 / r.drafted}%")
        if (r.thought) append(", размышлял")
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
        scheduleUnload()
        _llmStatus.value = "Модель не загружена"
    }

    data class TextRun(val result: AgentResult?, val load: LlmLoadInfo?, val error: String?)

    suspend fun textCommand(text: String, dryRun: Boolean, confirm: suspend (String) -> Boolean): TextRun {
        val s = settings.current
        if (!models.isReady(s.llmModel)) return TextRun(null, null, "Языковая модель не скачана: Мастер настройки")
        return llmLock.withLock {
            _llmStatus.value = if (llm.isLoaded) "Проверяю системный промпт…" else "Загружаю Qwen (≈5–15 с)…"
            val load = runCatching { loadLlm(s) }.getOrElse {
                _llmStatus.value = "Ошибка загрузки"
                return@withLock TextRun(null, null, it.message ?: "Ошибка загрузки")
            }
            _llmStatus.value = "Думаю…"
            val r = runCatching {
                agent.run(text, dryRun = dryRun, think = s.thinkTasks && Fallbacks.isTask(text), confirm = confirm)
            }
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
