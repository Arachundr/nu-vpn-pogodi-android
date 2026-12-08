package com.bunnygate.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Следит, какое приложение на экране, и поднимает туннель, когда пользователь
 * открывает приложение из списка. Если список давно не на экране — туннель гасится.
 */
class WatchService : Service() {

    companion object {
        private const val CHANNEL = "bunnygate_watch"
        private const val NOTIF_ID = 2
        private const val IDLE_STOP_MS = 90_000L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastEventTime = 0L
    private var lastForeground: String? = null
    private var idleSince = 0L

    private val ticker = object : Runnable {
        override fun run() {
            runCatching { checkForeground() }.onFailure { BunnyBox.log("слежка: ${it.message}") }
            handler.postDelayed(this, 8000)
        }
    }

    private fun checkForeground() {
        val usm = getSystemService(UsageStatsManager::class.java) ?: return
        val now = System.currentTimeMillis()
        val from = if (lastEventTime == 0L) now - 15_000 else lastEventTime
        val events = usm.queryEvents(from, now) ?: return
        val event = UsageEvents.Event()
        var foreground: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            val isForeground = event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND ||
                (Build.VERSION.SDK_INT >= 29 && event.eventType == UsageEvents.Event.ACTIVITY_RESUMED)
            if (isForeground) {
                foreground = event.packageName
                lastEventTime = event.timeStamp
            }
        }
        if (lastEventTime == 0L) lastEventTime = now
        if (foreground != null) lastForeground = foreground

        val current = lastForeground ?: return
        if (current == packageName) return
        val allowed = Settings.allowlist(this)
        val inList = current in allowed

        if (inList) {
            idleSince = 0L
            if (Settings.manualOff(this@WatchService)) return
            if (BunnyBox.status.value == 0 || BunnyBox.status.value == 3) {
                BunnyBox.log("приложение $current из списка — поднимаю туннель")
                runCatching {
                    ContextCompat.startForegroundService(this, Intent(this, VpnService::class.java))
                }.onFailure { BunnyBox.log("не удалось запустить VPN: ${it.message}") }
            }
        } else if (BunnyBox.status.value == 1) {
            if (idleSince == 0L) {
                idleSince = now
            } else if (now - idleSince > IDLE_STOP_MS) {
                idleSince = 0L
                BunnyBox.log("список приложений не на экране — гашу туннель")
                runCatching {
                    startService(Intent(this, VpnService::class.java).setAction(VpnService.ACTION_STOP))
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
        val n: Notification = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.notif_watch_title))
            .setContentText(getString(R.string.notif_watch_text))
            .setSmallIcon(R.drawable.ic_check)
            .setOngoing(true)
            .build()
        startForeground(NOTIF_ID, n)
        handler.post(ticker)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }
}
