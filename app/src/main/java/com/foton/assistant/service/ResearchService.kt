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
import com.foton.assistant.R
import com.foton.assistant.ui.MainActivity

/** Держит процесс, пока идёт исследование (модель в памяти), и показывает прогресс в уведомлении. */
class ResearchService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannels(this)
        try {
            startForeground(ID_PROGRESS, progress(this, "Фотон исследует", intent?.getStringExtra(EXTRA_TEXT).orEmpty()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } catch (e: Exception) {
            Log.w("FotonResearch", "FGS refused", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    companion object {
        private const val CH_PROGRESS = "foton_research"
        private const val CH_DONE = "foton_research_done"
        private const val ID_PROGRESS = 31
        private const val EXTRA_TEXT = "text"

        fun start(context: Context, text: String) {
            runCatching { context.startForegroundService(Intent(context, ResearchService::class.java).putExtra(EXTRA_TEXT, text)) }
        }

        fun update(context: Context, text: String) {
            ensureChannels(context)
            runCatching { context.getSystemService(NotificationManager::class.java).notify(ID_PROGRESS, progress(context, "Фотон исследует", text)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ResearchService::class.java))
        }

        fun done(context: Context, id: Long, title: String, text: String) {
            ensureChannels(context)
            val n = Notification.Builder(context, CH_DONE)
                .setSmallIcon(R.drawable.ic_stat_foton)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open(context))
                .setAutoCancel(true)
                .build()
            runCatching { context.getSystemService(NotificationManager::class.java).notify((id % 100000).toInt() + 1000, n) }
        }

        private fun open(context: Context): PendingIntent = PendingIntent.getActivity(
            context, 3,
            Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SCREEN, "RESEARCH")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun progress(context: Context, title: String, text: String): Notification =
            Notification.Builder(context, CH_PROGRESS)
                .setSmallIcon(R.drawable.ic_stat_foton)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open(context))
                .setCategory(Notification.CATEGORY_PROGRESS)
                .build()

        private fun ensureChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CH_PROGRESS) == null) {
                nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "Исследование идёт", NotificationManager.IMPORTANCE_LOW))
            }
            if (nm.getNotificationChannel(CH_DONE) == null) {
                nm.createNotificationChannel(NotificationChannel(CH_DONE, "Исследование готово", NotificationManager.IMPORTANCE_DEFAULT))
            }
        }
    }
}
