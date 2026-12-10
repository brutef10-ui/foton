package com.foton.assistant.actions

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import com.foton.assistant.service.FotonAccessibilityService

/**
 * Запуск экранов из фона. Служба спец. возможностей освобождена от запрета фоновых запусков
 * активностей, поэтому запускаем от её имени; без неё — от приложения.
 */
class Launcher(private val app: Context) {
    private val ctx: Context get() = FotonAccessibilityService.instance ?: app

    fun start(intent: Intent): Boolean = try {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
