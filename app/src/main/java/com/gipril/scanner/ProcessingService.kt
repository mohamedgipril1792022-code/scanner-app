package com.gipril.scanner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * نسخة 25: تحسين الصفحات يكمّل لو خرجت من البرنامج.
 * أندرويد بيوقف البرامج اللي في الخلفية، فطول ما فيه صفحات بتتحسن بنشغّل «خدمة» بإشعار صغير
 * («بيحسّن الصفحات… فاضل n»)، وبتقفل لوحدها أول ما آخر صفحة تخلص.
 */
class ProcessingService : Service() {
    private var wake: PowerManager.WakeLock? = null
    private val listener: () -> Unit = { update() }
    private var listening = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Lang.init(this)
        val left = PageStore.busyCount()
        try {
            ServiceCompat.startForeground(this, ID, build(left),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        } catch (e: Throwable) {
            Log.e("scanner", "startForeground", e); stopSelf(); return START_NOT_STICKY
        }
        if (!listening) { PageStore.addListener(listener); listening = true }
        if (wake == null) {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "scanner:process").apply {
                    setReferenceCounted(false); acquire(30 * 60 * 1000L)
                }
        }
        update()
        return START_NOT_STICKY
    }

    private fun update() {
        val left = PageStore.busyCount()
        if (left == 0) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).notify(ID, build(left))
        } catch (_: Throwable) {}
    }

    private fun build(left: Int): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26)   // لو القناة موجودة، ده بيحدّث اسمها بس
            nm.createNotificationChannel(NotificationChannel(CH, tr("تحسين الصفحات", "Page enhancement"), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            })
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(tr("بيحسّن الصفحات…", "Enhancing pages…"))
            .setContentText(if (left <= 1) tr("فاضل صفحة واحدة", "1 page left") else Ui.ar(tr("فاضل $left صفحات", "$left pages left")))
            .setProgress(0, 0, true)
            .setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setContentIntent(open)
            .build()
    }

    override fun onDestroy() {
        if (listening) PageStore.removeListener(listener)
        try { wake?.release() } catch (_: Throwable) {}
        super.onDestroy()
    }

    companion object {
        private const val CH = "processing"
        private const val ID = 25

        fun start(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, ProcessingService::class.java))
            } catch (e: Throwable) { Log.e("scanner", "service start", e) }   // لو أندرويد رفض، التحسين بيكمّل عادي والبرنامج مفتوح
        }
    }
}
