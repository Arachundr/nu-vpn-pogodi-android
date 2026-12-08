package com.bunnygate.vpn

import android.app.Application
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions

class BunnyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // системная тёмная тема инвертирует маскота и палитру, поэтому тема всегда светлая
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO)
        Pinger.install(this)
        Ban.install(this)
        val options = SetupOptions().apply {
            basePath = filesDir.absolutePath
            workingPath = filesDir.absolutePath
            tempPath = filesDir.absolutePath
            appVersion = BuildConfig.VERSION_NAME
            debug = false
        }
        Libbox.setup(options)
    }
}