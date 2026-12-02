package com.bunnygate.vpn

import android.util.Log
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.SystemProxyStatus

class CommandServerHandlerImpl : CommandServerHandler {
    override fun connectSSHAgent(): Int = 0

    override fun getSystemProxyStatus(): SystemProxyStatus = SystemProxyStatus()

    override fun serviceReload() {
        Log.i(TAG, "serviceReload")
        BunnyBox.restart()
    }

    override fun serviceStop() {
        Log.i(TAG, "serviceStop")
        BunnyBox.stop()
    }

    override fun setSystemProxyEnabled(enabled: Boolean) {
        Log.i(TAG, "setSystemProxyEnabled: $enabled")
    }

    override fun triggerNativeCrash() {
        Log.i(TAG, "triggerNativeCrash")
    }

    override fun writeDebugMessage(message: String) {
        Log.d(TAG, message)
    }

    companion object {
        private const val TAG = "BunnyGate"
    }
}