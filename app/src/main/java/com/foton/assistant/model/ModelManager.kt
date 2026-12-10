package com.foton.assistant.model

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.StatFs
import com.foton.assistant.core.LlmModelChoice
import com.foton.assistant.core.ModelChoice
import com.foton.assistant.core.ModelKind
import com.foton.assistant.core.WhisperModelChoice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile

sealed interface DownloadState {
    data object Idle : DownloadState
    data class Running(val bytes: Long, val total: Long) : DownloadState
    data object Done : DownloadState
    data class Failed(val message: String) : DownloadState
}

/**
 * Файлы моделей (Whisper, Qwen): скачивание системным DownloadManager (переживает сворачивание,
 * докачивает, показывает уведомление) или импорт готового файла. В APK модели не входят.
 */
class ModelManager(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("foton_models", Context.MODE_PRIVATE)
    private val dm = context.getSystemService(DownloadManager::class.java)
    private val pollJobs = HashMap<ModelKind, Job>()
    private val states = ModelKind.entries.associateWith { MutableStateFlow<DownloadState>(DownloadState.Idle) }

    val dir: File get() = (context.getExternalFilesDir(DIR) ?: File(context.filesDir, DIR)).apply { mkdirs() }

    fun state(kind: ModelKind): StateFlow<DownloadState> = states.getValue(kind).asStateFlow()

    fun file(choice: ModelChoice): File = File(dir, choice.fileName)

    fun isReady(choice: ModelChoice): Boolean {
        val f = file(choice)
        return f.exists() && f.length() >= choice.approxBytes / 2 && hasMagic(f, choice.kind)
    }

    /** Продолжить слежение за загрузками, начатыми до перезапуска приложения. */
    fun resume() {
        for (kind in ModelKind.entries) {
            val id = prefs.getLong(keyId(kind), -1L)
            if (id >= 0 && pollJobs[kind]?.isActive != true) poll(kind, id, prefs.getString(keyChoice(kind), null))
        }
    }

    fun download(choice: ModelChoice) {
        val kind = choice.kind
        cancel(kind)
        val target = file(choice)
        target.delete()
        val free = runCatching { StatFs(dir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
        if (free < choice.approxBytes + 300_000_000L) {
            states.getValue(kind).value = DownloadState.Failed(
                "Мало места: нужно ≈${choice.approxBytes / 1_000_000_000.0} ГБ, свободно ${"%.1f".format(free / 1e9)} ГБ",
            )
            return
        }
        val req = DownloadManager.Request(Uri.parse(choice.url))
            .setTitle("Фотон: ${if (kind == ModelKind.LLM) "языковая модель" else "модель распознавания речи"}")
            .setDescription(choice.title)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .setDestinationInExternalFilesDir(context, DIR, choice.fileName)
        val id = dm.enqueue(req)
        prefs.edit().putLong(keyId(kind), id).putString(keyChoice(kind), choice.name).apply()
        states.getValue(kind).value = DownloadState.Running(0, choice.approxBytes)
        poll(kind, id, choice.name)
    }

    fun cancel(kind: ModelKind) {
        val id = prefs.getLong(keyId(kind), -1L)
        if (id >= 0) runCatching { dm.remove(id) }
        prefs.edit().remove(keyId(kind)).apply()
        pollJobs[kind]?.cancel()
        states.getValue(kind).value = DownloadState.Idle
    }

    /** Импорт уже скачанного файла (например, через браузер) в папку моделей. */
    suspend fun import(uri: Uri, choice: ModelChoice): Result<Unit> = withContext(Dispatchers.IO) {
        val state = states.getValue(choice.kind)
        runCatching {
            val target = file(choice)
            val tmp = File(dir, choice.fileName + ".part")
            val input = context.contentResolver.openInputStream(uri) ?: error("Не удалось открыть файл")
            input.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    var total = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        if (total - lastReport > 16 shl 20) {
                            lastReport = total
                            state.value = DownloadState.Running(total, choice.approxBytes)
                        }
                    }
                }
            }
            if (!hasMagic(tmp, choice.kind)) {
                tmp.delete()
                error(if (choice.kind == ModelKind.LLM) "Это не файл GGUF" else "Это не модель whisper.cpp (ggml)")
            }
            target.delete()
            check(tmp.renameTo(target)) { "Не удалось сохранить файл" }
            state.value = DownloadState.Done
        }.onFailure { state.value = DownloadState.Failed(it.message ?: "Ошибка импорта") }
    }

    private fun poll(kind: ModelKind, id: Long, choiceName: String?) {
        pollJobs[kind]?.cancel()
        val state = states.getValue(kind)
        pollJobs[kind] = scope.launch {
            val choice: ModelChoice? = choiceName?.let { n ->
                when (kind) {
                    ModelKind.WHISPER -> runCatching { WhisperModelChoice.valueOf(n) }.getOrNull()
                    ModelKind.LLM -> runCatching { LlmModelChoice.valueOf(n) }.getOrNull()
                }
            }
            while (isActive) {
                val c = dm.query(DownloadManager.Query().setFilterById(id))
                if (c == null || !c.moveToFirst()) {
                    c?.close()
                    state.value = DownloadState.Failed("Загрузка пропала из очереди")
                    prefs.edit().remove(keyId(kind)).apply()
                    return@launch
                }
                val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val bytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                c.close()
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        prefs.edit().remove(keyId(kind)).apply()
                        state.value = if (choice == null || isReady(choice)) DownloadState.Done
                        else DownloadState.Failed("Файл скачался, но не похож на модель")
                        return@launch
                    }
                    DownloadManager.STATUS_FAILED -> {
                        prefs.edit().remove(keyId(kind)).apply()
                        state.value = DownloadState.Failed("Загрузка не удалась (код $reason)")
                        return@launch
                    }
                    else -> state.value = DownloadState.Running(
                        bytes.coerceAtLeast(0),
                        if (total > 0) total else choice?.approxBytes ?: 0,
                    )
                }
                delay(1000)
            }
        }
    }

    private fun hasMagic(f: File, kind: ModelKind): Boolean = runCatching {
        RandomAccessFile(f, "r").use { raf ->
            val b = ByteArray(4)
            raf.readFully(b)
            b.contentEquals(kind.magic)
        }
    }.getOrDefault(false)

    private fun keyId(kind: ModelKind) = "download_id_${kind.name}"
    private fun keyChoice(kind: ModelKind) = "download_choice_${kind.name}"

    companion object {
        private const val DIR = "models"
    }
}
