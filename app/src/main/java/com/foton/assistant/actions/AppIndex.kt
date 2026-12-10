package com.foton.assistant.actions

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock

/** Список приложений с иконкой на рабочем столе (кэш на минуту). */
class AppIndex(private val context: Context) {
    @Volatile private var cache: List<AppEntry> = emptyList()
    @Volatile private var loadedAt = 0L

    fun apps(forceRefresh: Boolean = false): List<AppEntry> {
        val now = SystemClock.elapsedRealtime()
        if (!forceRefresh && cache.isNotEmpty() && now - loadedAt < 60_000) return cache
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
            .mapNotNull { ri ->
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty()
                val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
                if (label.isEmpty() || pkg == context.packageName) null else AppEntry(label, pkg)
            }
            .distinctBy { it.packageName + "|" + it.label }
        cache = list
        loadedAt = now
        return list
    }

    fun launchIntent(app: AppEntry): Intent? =
        context.packageManager.getLaunchIntentForPackage(app.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
}
