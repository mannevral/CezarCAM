package com.cezar.camera

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager

/** Не даёт системе остановить долгую обработку, когда приложение свёрнуто или экран погас. */
class ProcessingService : Service() {
    private var lock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cezar:processing")
            .apply { acquire(60 * 60 * 1000L) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("processing", "Обработка фото", NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, "processing")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("ČEZAR Camera обрабатывает фото")
            .build()
        // Сначала всегда startForeground: иначе Android завершит приложение.
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (intent?.action == STOP) stopSelf()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        lock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val STOP = "stop"

        // Если система не разрешит службу, обработка всё равно идёт, пока приложение открыто.
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, ProcessingService::class.java)) }
        }

        fun stop(context: Context) {
            runCatching {
                context.startForegroundService(Intent(context, ProcessingService::class.java).setAction(STOP))
            }
        }
    }
}
