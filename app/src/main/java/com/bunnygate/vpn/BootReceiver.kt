package com.bunnygate.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Settings.autoStart(context)) return
        val i = Intent(context, VpnService::class.java)
        runCatching {
            ContextCompat.startForegroundService(context, i)
        }.onFailure {
            BunnyBox.log("автозапуск не удался: ${it.message}")
        }
    }
}