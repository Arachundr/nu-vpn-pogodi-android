package com.bunnygate.vpn

import android.content.Context
import android.content.SharedPreferences

object Settings {
    private const val PREFS = "bunnygate"
    private const val AUTO_START = "autoStart"
    private const val MODE = "mode"
    private const val KEEP_ALIVE = "keepAlive"
    private const val SELECTED_SERVER = "selectedServer"
    private const val ALLOWLIST = "allowlist"
    private const val MANUAL_OFF = "manualOff"
    private const val KILL_SWITCH = "killSwitch"

    const val MODE_ALWAYS = "always"
    const val MODE_ONAPP = "onapp"

    private fun Context.prefs(): SharedPreferences =
        getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun autoStart(context: Context): Boolean =
        context.prefs().getBoolean(AUTO_START, false)

    fun autoStart(context: Context, value: Boolean) {
        context.prefs().edit().putBoolean(AUTO_START, value).apply()
    }

    fun mode(context: Context): String =
        context.prefs().getString(MODE, MODE_ALWAYS) ?: MODE_ALWAYS

    fun mode(context: Context, value: String) {
        context.prefs().edit().putString(MODE, value).apply()
    }

    fun keepAlive(context: Context): Boolean =
        context.prefs().getBoolean(KEEP_ALIVE, false)

    fun keepAlive(context: Context, value: Boolean) {
        context.prefs().edit().putBoolean(KEEP_ALIVE, value).apply()
    }

    fun selectedServer(context: Context): String =
        context.prefs().getString(SELECTED_SERVER, "auto") ?: "auto"

    fun selectedServer(context: Context, value: String) {
        context.prefs().edit().putString(SELECTED_SERVER, value).apply()
    }

    fun allowlist(context: Context): Set<String> =
        context.prefs().getStringSet(ALLOWLIST, emptySet())?.toSet() ?: emptySet()

    fun allowlist(context: Context, value: Set<String>) {
        context.prefs().edit().putStringSet(ALLOWLIST, value).apply()
    }

    fun manualOff(context: Context): Boolean =
        context.prefs().getBoolean(MANUAL_OFF, false)

    fun manualOff(context: Context, value: Boolean) {
        context.prefs().edit().putBoolean(MANUAL_OFF, value).apply()
    }

    fun killSwitch(context: Context): Boolean =
        context.prefs().getBoolean(KILL_SWITCH, true)

    fun killSwitch(context: Context, value: Boolean) {
        context.prefs().edit().putBoolean(KILL_SWITCH, value).apply()
    }

    fun toggleApp(context: Context, pkg: String, add: Boolean) {
        val current = allowlist(context).toMutableSet()
        if (add) current.add(pkg) else current.remove(pkg)
        allowlist(context, current)
    }

    private const val RUNNING = "vpnRunning"

    fun running(context: Context): Boolean =
        context.prefs().getBoolean(RUNNING, false)

    fun running(context: Context, value: Boolean) {
        context.prefs().edit().putBoolean(RUNNING, value).apply()
    }
}
