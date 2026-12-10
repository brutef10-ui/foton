package com.foton.assistant.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import com.foton.assistant.FotonApp
import com.foton.assistant.R
import com.foton.assistant.ui.MainActivity

/**
 * Foreground-служба на время активного режима: не даёт системе выгрузить процесс, пока в памяти
 * языковая модель, и показывает уведомление «Фотон активен» с кнопкой «Выключить».
 */
class ActiveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            FotonApp.get(this).controller.deactivate("уведомление")
            return START_NOT_STICKY
        }
        ensureChannel()
        try {
            startForeground(NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: Exception) {
            Log.w(TAG, "FGS refused", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(CHANNEL_ID, "Фотон активен", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Показывается, пока Фотон ждёт команды"
                setShowBadge(false)
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ActiveService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_foton)
            .setContentTitle("Фотон активен")
            .setContentText("Пиши команду в поле у круга. Ctrl+Shift или касание круга — выключить.")
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Выключить", stop).build())
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "FotonFgs"
        private const val CHANNEL_ID = "foton_active"
        private const val NOTIFICATION_ID = 17
        private const val ACTION_STOP = "com.foton.assistant.STOP"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, ActiveService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ActiveService::class.java))
        }
    }
}
