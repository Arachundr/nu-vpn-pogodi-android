package com.bunnygate.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

object Pinger {

    data class Ping(val key: String, val ms: Int?, val alive: Boolean, val at: Long, val trafficFail: Boolean = false)

    private const val CACHE = "ping_cache.json"
    private const val TTL = 5 * 60_000L
    private const val ATTEMPTS = 3
    private const val TIMEOUT_MS = 2500
    private const val PARALLEL = 10
    private const val TRAFFIC_TIMEOUT_MS = 3000

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var callback: ConnectivityManager.NetworkCallback? = null

    /** Регистрирует сброс кэша при смене сети. Вызывается из BunnyApp, живёт всё время процесса. */
    fun install(context: Context) {
        appContext = context.applicationContext
        if (callback != null) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = dropCache()
            override fun onLost(network: Network) = dropCache()
        }
        callback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    private fun dropCache() {
        val ctx = appContext ?: return
        runCatching { File(ctx.filesDir, CACHE).delete() }
    }

    private fun addr(node: Catalog.Node) = "${node.host}:${node.port}"

    suspend fun measure(nodes: List<Catalog.Node>, budgetMs: Long = 8000): Map<String, Ping> =
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val deadline = now + budgetMs
            val sem = Semaphore(PARALLEL)
            val jobs = coroutineScope {
                nodes.map { node ->
                    async {
                        if (node.host.isEmpty() || node.port <= 0) {
                            Ping(node.id, null, false, now)
                        } else {
                            sem.withPermit {
                                var ms = tcpMedian(node.host, node.port, deadline)
                                var trafficFail = false
                                // «живой» = возит трафик, а не просто открыт порт
                                if (ms != null && !node.needsAuth) {
                                    if (!BunnySession.verifyNode(node, TRAFFIC_TIMEOUT_MS)) {
                                        ms = null
                                        trafficFail = true
                                    }
                                }
                                Ping(node.id, ms, ms != null, now, trafficFail)
                            }
                        }
                    }
                }.awaitAll()
            }
            val map = LinkedHashMap<String, Ping>()
            for (p in jobs) map[p.key] = p
            writeCache(nodes, map)
            if (nodes.isNotEmpty()) logSummary(nodes, map)
            map
        }

    private fun logSummary(nodes: List<Catalog.Node>, map: Map<String, Ping>) {
        val alive = nodes.count { map[it.id]?.alive == true }
        val best = nodes.filter { map[it.id]?.alive == true }
            .minByOrNull { map[it.id]?.ms ?: Int.MAX_VALUE }
        val bestText = best?.let { "${it.groupName} · ${map[it.id]?.ms} мс" } ?: "—"
        BunnyBox.log("пинги: $alive живых из ${nodes.size}, лучший $bestText")
    }

    /** Свежий кэш (≤ 5 мин) на все измеримые узлы, иначе перемер. */
    suspend fun measured(context: Context, nodes: List<Catalog.Node>): Map<String, Ping> {
        val need = nodes.count { it.host.isNotEmpty() && it.port > 0 }
        val cached = cached(context, nodes)
        return if (need > 0 && cached.size >= need) cached else measure(nodes)
    }

    fun cached(context: Context, nodes: List<Catalog.Node>): Map<String, Ping> {
        val file = File(context.filesDir, CACHE)
        if (!file.exists()) return emptyMap()
        val root = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return emptyMap()
        val at = root.optLong("at", 0L)
        if (System.currentTimeMillis() - at > TTL) return emptyMap()
        val pings = root.optJSONObject("pings") ?: return emptyMap()
        val out = LinkedHashMap<String, Ping>()
        for (n in nodes) {
            if (n.host.isEmpty() || n.port <= 0) continue
            if (!pings.has(addr(n))) continue
            val value = pings.optInt(addr(n), -1)
            out[n.id] = Ping(n.id, if (value < 0) null else value, value >= 0, at)
        }
        return out
    }

    private fun tcpMedian(host: String, port: Int, deadline: Long): Int? {
        val samples = ArrayList<Long>(ATTEMPTS)
        repeat(ATTEMPTS) {
            if (System.currentTimeMillis() > deadline) return median(samples)
            val started = System.nanoTime()
            val ok = try {
                Socket().use {
                    it.connect(InetSocketAddress(host, port), TIMEOUT_MS)
                    true
                }
            } catch (_: Exception) {
                false
            }
            if (ok) samples.add((System.nanoTime() - started) / 1_000_000)
        }
        return median(samples)
    }

    private fun median(samples: List<Long>): Int? {
        if (samples.isEmpty()) return null
        val sorted = samples.sorted()
        return sorted[sorted.size / 2].toInt()
    }

    private fun writeCache(nodes: List<Catalog.Node>, map: Map<String, Ping>) {
        val ctx = appContext ?: return
        runCatching {
            val pings = JSONObject()
            for (n in nodes) {
                if (n.host.isEmpty() || n.port <= 0) continue
                val p = map[n.id] ?: continue
                pings.put(addr(n), p.ms ?: -1)
            }
            val text = JSONObject().apply {
                put("at", System.currentTimeMillis())
                put("pings", pings)
            }.toString()
            val file = File(ctx.filesDir, CACHE)
            val tmp = File(ctx.filesDir, "$CACHE.tmp")
            tmp.writeText(text)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
    }
}
