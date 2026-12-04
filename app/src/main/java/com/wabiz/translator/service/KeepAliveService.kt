package com.wabiz.translator.service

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
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.wabiz.translator.R
import com.wabiz.translator.ui.MainActivity

/**
 * Lightweight silent foreground service that protects the app process from being killed
 * when the user swipes the main Activity away from Recents on Chinese Android ROMs,
 * preventing AccessibilityService from entering a zombie (settings-ON-but-dead) state.
 */
class KeepAliveService : Service() {

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = buildNotification()
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "实时翻译后台保活",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "保持 WhatsApp Business 实时翻译无障碍服务在后台稳定运行，不会响铃或震动"
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("WA 商务实时翻译运行中")
            .setContentText("正在守护无障碍服务，打开 WhatsApp Business 自动生效")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(pendingIntent)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "wa_translator_keep_alive"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "com.wabiz.translator.action.START_KEEP_ALIVE"
        private const val ACTION_STOP = "com.wabiz.translator.action.STOP_KEEP_ALIVE"

        fun start(context: Context) {
            val intent = Intent(context.applicationContext, KeepAliveService::class.java).apply {
                action = ACTION_START
            }
            runCatching {
                context.applicationContext.startForegroundService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context.applicationContext, KeepAliveService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching {
                context.applicationContext.stopService(intent)
            }
        }
    }
}
