package com.foton.assistant.model

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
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
 * Файлы моделей: скачивание системным DownloadManager (переживает сворачивание,
 * сам докачивает и показывает уведомление) или импорт готового файла.
 * Модели в APK не входят.
 */
class ModelManager(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs = context.getSharedPreferences("foton_models", Context.MODE_PRIVATE)
    private val dm = context.getSystemService(DownloadManager::class.java)
    private var pollJob: Job? = null

    private val _whisper = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val whisperDownload: StateFlow<DownloadState> = _whisper.asStateFlow()

    val dir: File get() = (context.getExternalFilesDir(DIR) ?: File(context.filesDir, DIR)).apply { mkdirs() }

    fun file(choice: WhisperModelChoice): File = File(dir, choice.fileName)

    fun isReady(choice: WhisperModelChoice): Boolean {
        val f = file(choice)
        return f.exists() && f.length() >= choice.approxBytes / 2 && hasGgmlMagic(f)
    }

    /** Продолжить слежение за загрузкой, начатой до перезапуска приложения. */
    fun resume() {
        val id = prefs.getLong(KEY_WHISPER_ID, -1L)
        if (id >= 0 && pollJob?.isActive != true) poll(id, prefs.getString(KEY_WHISPER_CHOICE, null))
    }

    fun downloadWhisper(choice: WhisperModelChoice) {
        cancelWhisper()
        val target = file(choice)
        target.delete()
        val req = DownloadManager.Request(Uri.parse(choice.url))
            .setTitle("Фотон: модель распознавания речи")
            .setDescription(choice.title)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
            .setDestinationInExternalFilesDir(context, DIR, choice.fileName)
        val id = dm.enqueue(req)
        prefs.edit().putLong(KEY_WHISPER_ID, id).putString(KEY_WHISPER_CHOICE, choice.name).apply()
        _whisper.value = DownloadState.Running(0, choice.approxBytes)
        poll(id, choice.name)
    }

    fun cancelWhisper() {
        val id = prefs.getLong(KEY_WHISPER_ID, -1L)
        if (id >= 0) runCatching { dm.remove(id) }
        prefs.edit().remove(KEY_WHISPER_ID).apply()
        pollJob?.cancel()
        _whisper.value = DownloadState.Idle
    }

    /** Импорт уже скачанного файла (например, через браузер) в папку моделей. */
    suspend fun importWhisper(uri: Uri, choice: WhisperModelChoice): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val target = file(choice)
            val tmp = File(dir, choice.fileName + ".part")
            val input = context.contentResolver.openInputStream(uri) ?: error("Не удалось открыть файл")
            input.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    var total = 0L
                    while (true) {
                        val n = inp.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                        _whisper.value = DownloadState.Running(total, choice.approxBytes)
                    }
                }
            }
            if (!hasGgmlMagic(tmp)) {
                tmp.delete()
                error("Это не модель whisper.cpp (ggml)")
            }
            target.delete()
            check(tmp.renameTo(target)) { "Не удалось сохранить файл" }
            _whisper.value = DownloadState.Done
        }.onFailure { _whisper.value = DownloadState.Failed(it.message ?: "Ошибка импорта") }
    }

    private fun poll(id: Long, choiceName: String?) {
        pollJob?.cancel()
        pollJob = scope.launch {
            val choice = choiceName?.let { runCatching { WhisperModelChoice.valueOf(it) }.getOrNull() }
            while (isActive) {
                val q = DownloadManager.Query().setFilterById(id)
                val c = dm.query(q)
                if (c == null || !c.moveToFirst()) {
                    c?.close()
                    _whisper.value = DownloadState.Failed("Загрузка пропала из очереди")
                    prefs.edit().remove(KEY_WHISPER_ID).apply()
                    return@launch
                }
                val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val bytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                c.close()
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        prefs.edit().remove(KEY_WHISPER_ID).apply()
                        _whisper.value = if (choice == null || isReady(choice)) DownloadState.Done
                        else DownloadState.Failed("Файл скачался, но не похож на модель")
                        return@launch
                    }
                    DownloadManager.STATUS_FAILED -> {
                        prefs.edit().remove(KEY_WHISPER_ID).apply()
                        _whisper.value = DownloadState.Failed("Загрузка не удалась (код $reason)")
                        return@launch
                    }
                    else -> _whisper.value = DownloadState.Running(bytes.coerceAtLeast(0), if (total > 0) total else choice?.approxBytes ?: 0)
                }
                delay(700)
            }
        }
    }

    private fun hasGgmlMagic(f: File): Boolean = runCatching {
        RandomAccessFile(f, "r").use { raf ->
            val b = ByteArray(4)
            raf.readFully(b)
            // GGML_FILE_MAGIC 0x67676d6c, little-endian.
            b[0] == 0x6c.toByte() && b[1] == 0x6d.toByte() && b[2] == 0x67.toByte() && b[3] == 0x67.toByte()
        }
    }.getOrDefault(false)

    companion object {
        private const val DIR = "models"
        private const val KEY_WHISPER_ID = "whisper_download_id"
        private const val KEY_WHISPER_CHOICE = "whisper_download_choice"
    }
}
