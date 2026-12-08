package com.bunnygate.vpn

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Чёрный список узлов, проваливших проверку трафика, на 30 минут. */
object Ban {
    private const val FILE = "fail_cache.json"
    private const val TTL = 30 * 60_000L

    @Volatile
    private var ctx: Context? = null

    @Volatile
    private var map: MutableMap<String, Long> = mutableMapOf()

    fun install(context: Context) {
        ctx = context.applicationContext
        map = read()
    }

    private fun key(host: String, port: Int) = "$host:$port"

    fun isBanned(node: Catalog.Node): Boolean = isBanned(node.host, node.port)

    @Synchronized
    fun isBanned(host: String, port: Int): Boolean {
        if (host.isEmpty() || port <= 0) return false
        val at = map[key(host, port)] ?: return false
        if (System.currentTimeMillis() - at > TTL) {
            map.remove(key(host, port))
            save()
            return false
        }
        return true
    }

    @Synchronized
    fun ban(node: Catalog.Node) {
        if (node.host.isEmpty() || node.port <= 0) return
        map[key(node.host, node.port)] = System.currentTimeMillis()
        save()
    }

    @Synchronized
    fun unban(host: String, port: Int) {
        if (host.isEmpty() || port <= 0) return
        if (map.remove(key(host, port)) != null) save()
    }

    private fun read(): MutableMap<String, Long> {
        val c = ctx ?: return mutableMapOf()
        val file = File(c.filesDir, FILE)
        if (!file.exists()) return mutableMapOf()
        return runCatching {
            val o = JSONObject(file.readText())
            val m = mutableMapOf<String, Long>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                m[k] = o.optLong(k, 0L)
            }
            m
        }.getOrDefault(mutableMapOf())
    }

    private fun save() {
        val c = ctx ?: return
        runCatching {
            val o = JSONObject()
            for ((k, v) in map) o.put(k, v)
            val text = o.toString()
            val file = File(c.filesDir, FILE)
            val tmp = File(c.filesDir, "$FILE.tmp")
            tmp.writeText(text)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
    }
}
