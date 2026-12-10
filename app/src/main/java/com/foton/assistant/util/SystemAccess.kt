package com.foton.assistant.util

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import com.foton.assistant.service.FotonAccessibilityService

/** Проверки разрешений и переходы в системные настройки. */
object SystemAccess {

    fun micGranted(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun notificationsGranted(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun accessibilityComponent(ctx: Context) = ComponentName(ctx, FotonAccessibilityService::class.java)

    /** Служба включена в настройках (может быть ещё не подключена). */
    fun accessibilityEnabled(ctx: Context): Boolean {
        val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = accessibilityComponent(ctx)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    fun batteryUnrestricted(ctx: Context): Boolean =
        ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

    fun overlayAllowed(ctx: Context) = Settings.canDrawOverlays(ctx)

    // ---------- Переходы ----------

    fun openAccessibilitySettings(ctx: Context) {
        val details = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra(Intent.EXTRA_COMPONENT_NAME, accessibilityComponent(ctx).flattenToString())
        if (!tryStart(ctx, details)) tryStart(ctx, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }

    /** «О приложении»: там ⋮ → «Разрешить ограниченные настройки» для APK не из магазина. */
    fun openAppDetails(ctx: Context) {
        tryStart(ctx, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
    }

    fun requestIgnoreBattery(ctx: Context) {
        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
        if (!tryStart(ctx, i)) tryStart(ctx, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    /** Samsung: «Батарея → Ограничения фонового использования → Приложения, которые никогда не спят». */
    fun openSamsungNeverSleeping(ctx: Context) {
        val candidates = listOf(
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.battery.ui.BatteryActivity"),
            ComponentName("com.samsung.android.lool", "com.samsung.android.sm.ui.battery.BatteryActivity"),
            ComponentName("com.samsung.android.sm", "com.samsung.android.sm.battery.ui.BatteryActivity"),
        )
        for (cn in candidates) if (tryStart(ctx, Intent().setComponent(cn))) return
        if (!tryStart(ctx, Intent(Intent.ACTION_POWER_USAGE_SUMMARY))) openAppDetails(ctx)
    }

    fun openOverlaySettings(ctx: Context) {
        tryStart(ctx, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")))
    }

    /** Приложения по умолчанию → «Цифровой помощник». */
    fun openDefaultAssistant(ctx: Context) {
        if (!tryStart(ctx, Intent("android.settings.VOICE_INPUT_SETTINGS"))) {
            tryStart(ctx, Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
        }
    }

    fun tryStart(ctx: Context, intent: Intent): Boolean = try {
        if (ctx !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ctx.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}
