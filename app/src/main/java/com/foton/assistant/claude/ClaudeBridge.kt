package com.foton.assistant.claude

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Claude Code в Termux: команда `claude -p "<запрос>"` через RUN_COMMAND, ответ приходит обратно
 * через PendingIntent. Нужны: Termux, установленный и авторизованный Claude Code,
 * allow-external-apps=true в ~/.termux/termux.properties и разрешение «Выполнять команды в Termux».
 */
class ClaudeBridge(private val context: Context) {

    sealed interface Status {
        data object Ready : Status
        data object NoTermux : Status
        data object NoPermission : Status
    }

    fun status(): Status = when {
        !termuxInstalled() -> Status.NoTermux
        context.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED -> Status.NoPermission
        else -> Status.Ready
    }

    fun termuxInstalled(): Boolean =
        runCatching { context.packageManager.getPackageInfo(TERMUX, 0); true }.getOrDefault(false)

    /** Спросить Claude. Ответ — текст stdout, ошибка — с объяснением, что поправить. */
    suspend fun ask(prompt: String, timeoutMs: Long = 10 * 60_000L, allowWeb: Boolean = false): Result<String> {
        if (allowWeb) {
            // С доступом к поиску в интернете; если версия Claude Code не знает флаг — без него.
            val r = run(arrayOf("-lc", "$LOCATE \$C -p \"\$1\" --allowedTools WebSearch WebFetch", "foton", prompt), timeoutMs)
            if (r.isSuccess || r.exceptionOrNull()?.message?.contains("не ответил") == true) return r
        }
        return run(arrayOf("-lc", "$LOCATE \$C -p \"\$1\"", "foton", prompt), timeoutMs)
    }

    /** Проверка установки: `claude --version` (в Termux или в Debian через proot-distro). */
    suspend fun version(): Result<String> = run(arrayOf("-lc", "$LOCATE \$C --version"), 60_000L)

    private suspend fun run(args: Array<String>, timeoutMs: Long): Result<String> {
        when (status()) {
            Status.NoTermux -> return Result.failure(IllegalStateException("Termux не установлен"))
            Status.NoPermission -> return Result.failure(IllegalStateException("Нет разрешения «Выполнять команды в Termux»"))
            Status.Ready -> Unit
        }
        val id = counter.incrementAndGet()
        val deferred = CompletableDeferred<Result<String>>()
        pending[id] = deferred
        val back = Intent(context, ClaudeResultReceiver::class.java).putExtra(EXTRA_ID, id)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
        val pi = PendingIntent.getBroadcast(context, id, back, flags)
        val intent = Intent("com.termux.RUN_COMMAND")
            .setClassName(TERMUX, "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", args)
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", "/data/data/com.termux/files/home")
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
            .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pi)
        try {
            context.startForegroundService(intent)
        } catch (e: Exception) {
            pending.remove(id)
            return Result.failure(IllegalStateException("Termux не принял команду: ${e.message}. Отключи для Termux оптимизацию батареи."))
        }
        val r = withTimeoutOrNull(timeoutMs) { deferred.await() }
        pending.remove(id)
        return r ?: Result.failure(IllegalStateException("Claude не ответил за ${timeoutMs / 60_000} мин"))
    }

    companion object {
        const val TERMUX = "com.termux"

        /**
         * Где Claude Code: прямо в Termux или, если там он не запускается (нет сборки под Android),
         * внутри Debian, поставленного через proot-distro (официальный установщик кладёт его в ~/.local/bin).
         */
        private const val LOCATE =
            "C=claude; if ! claude --version >/dev/null 2>&1; then " +
                "if command -v proot-distro >/dev/null 2>&1; then C='proot-distro login debian -- /root/.local/bin/claude'; fi; fi;"
        const val PERMISSION = "com.termux.permission.RUN_COMMAND"
        internal const val EXTRA_ID = "foton_claude_id"
        private val counter = AtomicInteger(1000)
        private val pending = ConcurrentHashMap<Int, CompletableDeferred<Result<String>>>()

        internal fun complete(id: Int, stdout: String, stderr: String, exitCode: Int, errmsg: String?) {
            val d = pending[id] ?: return
            when {
                !errmsg.isNullOrBlank() -> d.complete(Result.failure(IllegalStateException(explain(errmsg))))
                exitCode != 0 && stdout.isBlank() -> d.complete(Result.failure(IllegalStateException(explain(stderr.ifBlank { "код $exitCode" }))))
                else -> d.complete(Result.success(stdout.trim()))
            }
        }

        private fun explain(err: String): String = when {
            err.contains("allow-external-apps") -> "В Termux не включено allow-external-apps (см. Мастер настройки → Claude)"
            err.contains("native binary") -> "Claude Code не запускается прямо в Termux — поставь его в Debian (proot-distro), см. Мастер настройки → Claude"
            err.contains("command not found") || err.contains("not found") || err.contains("No such file") ->
                "Claude Code не найден ни в Termux, ни в Debian (proot-distro) — см. Мастер настройки → Claude"
            err.contains("login", ignoreCase = true) || err.contains("auth", ignoreCase = true) -> "Claude Code не авторизован: запусти `claude` в Termux и войди"
            else -> err.take(300)
        }
    }
}

/** Результат команды Termux: stdout/stderr/код выхода в Bundle "result". */
class ClaudeResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(ClaudeBridge.EXTRA_ID, -1)
        val b = intent.getBundleExtra("result")
        ClaudeBridge.complete(
            id,
            b?.getString("stdout").orEmpty(),
            b?.getString("stderr").orEmpty(),
            b?.getInt("exitCode", 0) ?: -1,
            b?.getString("errmsg"),
        )
    }
}
