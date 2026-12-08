package com.bunnygate.vpn

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

private val SOURCE_PREFIXES = listOf("bunny:", "censor:", "rusvpn:", "dp:", "anonvpn:", "unified:", "browser:")

private val MACHINE_KEY_HINTS = listOf("relay", "backup", "free", "node")

private fun looksLikeMachineKey(part: String): Boolean {
    val p = part.lowercase()
    return '_' in p || MACHINE_KEY_HINTS.any { p.contains(it) }
}

// первый сегмент label; если он похож на ключ машины — следующий, иначе «Другое»
private fun fallbackGroupName(label: String): String {
    val parts = label.split(" · ").map { it.trim() }.filter { it.isNotEmpty() }
    val first = parts.getOrNull(0) ?: return "Другое"
    if (!looksLikeMachineKey(first)) return first
    val second = parts.getOrNull(1)
    return if (second != null && !looksLikeMachineKey(second)) second else "Другое"
}

private fun containsWord(hay: String, word: String): Boolean =
    Regex("(?<![a-zа-я0-9])${Regex.escape(word)}(?![a-zа-я0-9])").containsMatchIn(hay)

private fun normalizeGroupName(label: String, key: String): String {
    val raw = "$label $key".lowercase()
    val keyLower = key.lowercase()
    return when {
        raw.contains("frankfurt") || raw.contains("франкфурт") ||
            raw.contains("germany") || raw.contains("германия") || raw.contains("de-") -> "Франкфурт"
        raw.contains("netherlands") || raw.contains("нидерланд") ||
            raw.contains("nl-") || raw.contains("amsterdam") -> "Нидерланды"
        raw.contains("vienna") || raw.contains("вена") || raw.contains("at-") -> "Вена"
        raw.contains("ct-relay") || raw.contains("ct ·") || keyLower.startsWith("ct") -> "CT"
        raw.contains("auto") || raw.contains("авто") -> "Авто"
        containsWord(raw, "us") || raw.contains("сша") || raw.contains("america") -> "США"
        containsWord(raw, "gb") || containsWord(raw, "uk") ||
            raw.contains("британ") || raw.contains("london") -> "Британия"
        raw.contains("poland") || raw.contains("польша") || raw.contains("warsaw") -> "Польша"
        else -> fallbackGroupName(label)
    }
}

object Catalog {

    const val CATALOG_URL = "https://raw.githubusercontent.com/Arachundr/nu-vpn-pogodi-catalog/master/servers.json"

    private const val CACHE = "servers_catalog_cache.json"
    private const val TTL = 10 * 60_000L

    data class Node(
        val id: String,
        val source: String,
        val key: String,
        val label: String,
        val scheme: String,
        val host: String,
        val port: Int,
        val needsAuth: Boolean,
        val exitIp: String,
        val pingMs: Int?,
        val status: String,
        val measuredMs: Int? = null,
        val alive: Boolean = true,
        val trafficDead: Boolean = false,
    ) {
        val isOk: Boolean get() = status == "ok"
        val isDp: Boolean get() = source == "dp"

        // нормализованное место («один город = одна строка»), считается один раз на узел
        val groupName: String by lazy { normalizeGroupName(label, key) }

        // человеческое короткое имя: отбрасываем источник и дубль места, обрезаем до 22 символов
        val shortName: String
            get() {
                val g = groupName
                val candidate = label.split(" · ")
                    .filterNot { part ->
                        SOURCE_PREFIXES.any { part.startsWith(it) } || part.equals(g, ignoreCase = true)
                    }
                    .firstOrNull { it.isNotBlank() }
                    ?.trim()
                    .orEmpty()
                val base = candidate.ifBlank { key.ifBlank { id } }
                val cut = if (base.length > 22) base.take(21) + "…" else base
                return if (base == g) key.ifBlank { id } else cut
            }
    }

    // приоритет источника при схлопывании копий одного host:port
    private val SOURCE_PRIORITY = mapOf(
        "bunny" to 6,
        "censor" to 5,
        "rusvpn" to 4,
        "dp" to 3,
        "anonvpn" to 2,
        "unified" to 1,
    )

    private fun priority(source: String): Int = SOURCE_PRIORITY[source] ?: 0

    fun dedup(nodes: List<Node>): List<Node> {
        val best = LinkedHashMap<String, Node>()
        for (n in nodes) {
            val key = if (n.host.isNotEmpty() && n.port > 0) "${n.host}:${n.port}" else "id:${n.id}"
            val current = best[key]
            if (current == null || priority(n.source) > priority(current.source)) best[key] = n
        }
        return best.values.toList()
    }

    fun locations(nodes: List<Node>): List<Node> =
        nodes.filter { !Ban.isBanned(it) }.groupBy { it.groupName }.mapNotNull { (_, group) ->
            val alive = group.filter { it.alive }
            val pool = if (alive.isNotEmpty()) alive else group
            pool.minWithOrNull(
                compareBy<Node>(
                    { it.measuredMs ?: Int.MAX_VALUE },
                    { it.pingMs ?: Int.MAX_VALUE },
                    { it.groupName },
                    { it.shortName },
                ),
            )
        }.sortedWith(
            compareBy<Node>(
                { if (it.alive) 0 else 1 },
                { it.measuredMs ?: Int.MAX_VALUE },
                { it.pingMs ?: Int.MAX_VALUE },
                { it.groupName },
            ),
        )

    @Volatile
    private var memory: List<Node>? = null

    @Volatile
    private var memoryAt = 0L

    fun isLiteralIp(host: String): Boolean =
        Regex("^(\\d{1,3}\\.){3}\\d{1,3}$").matches(host)

    // прежний контракт, но живые узлы с status=fail больше не отбрасываются
    fun selectable(nodes: List<Node>): List<Node> =
        nodes.filter {
            (it.isOk || it.alive) && !it.isDp && !Ban.isBanned(it) &&
                (it.source == "bunny" || (it.host.isNotEmpty() && it.port > 0))
        }.sortedBy { it.pingMs ?: Int.MAX_VALUE }

    fun cached(context: Context): List<Node> {
        memory?.let { return it }
        val disk = readCache(context)
        if (disk != null) {
            memory = disk.first
            memoryAt = disk.second
            return disk.first
        }
        return fallbackNodes()
    }

    fun lastUpdatedAt(context: Context): Long {
        if (memoryAt > 0) return memoryAt
        return readCache(context)?.second ?: 0L
    }

    suspend fun load(context: Context, force: Boolean = false): List<Node> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        memory?.let { if (!force && now - memoryAt < TTL) return@withContext it }
        if (!force && memory == null) {
            val disk = readCache(context)
            if (disk != null && now - disk.second < TTL) {
                val merged = mergeAnonVpn(context, disk.first)
                memory = merged
                memoryAt = disk.second
                return@withContext merged
            }
        }
        try {
            val nodes = mergeAnonVpn(context, fetchNetwork())
            writeCache(context, nodes, now)
            memory = nodes
            memoryAt = now
            nodes
        } catch (e: Exception) {
            Log.e("Catalog", "каталог недоступен: ${e.javaClass.simpleName}")
            val disk = readCache(context)
            if (disk != null) {
                val merged = mergeAnonVpn(context, disk.first)
                memory = merged
                memoryAt = disk.second
                return@withContext merged
            }
            memory?.let { return@withContext it }
            val fallback = mergeAnonVpn(context, fallbackNodes())
            memory = fallback
            memoryAt = 0L
            fallback
        }
    }

    private fun mergeAnonVpn(context: Context, nodes: List<Node>): List<Node> {
        val anon = try {
            AnonVpn.fetchNodes(context.filesDir)
        } catch (_: Exception) {
            return nodes
        }
        if (anon.isEmpty()) return nodes
        val seen = nodes.mapTo(HashSet()) { "${it.host}:${it.port}" }
        val result = ArrayList<Node>(nodes.size + anon.size)
        result.addAll(nodes)
        for (n in anon) {
            if (!seen.add(n.key)) continue
            val label = if (n.country.isNotEmpty()) "${n.country} · ${n.key}" else n.key
            result.add(
                Node(
                    id = "anonvpn:${n.key}",
                    source = "anonvpn",
                    key = n.key,
                    label = label,
                    scheme = "http",
                    host = n.host,
                    port = n.port,
                    needsAuth = true,
                    exitIp = "",
                    pingMs = null,
                    status = "ok",
                ),
            )
        }
        return result
    }

    private fun fetchNetwork(): List<Node> {
        val conn = URL(CATALOG_URL).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 8000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return parse(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(text: String): List<Node> {
        val arr = JSONObject(text).getJSONArray("servers")
        val list = mutableListOf<Node>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val host = o.optString("host")
            val source = o.optString("source")
            val key = o.optString("key")
            val id = o.optString("id").ifEmpty { "$source:$key" }
            if (source.isEmpty() && id.isEmpty()) continue
            val ping = when (val p = o.opt("ping_ms")) {
                is Number -> p.toInt()
                else -> null
            }
            list.add(
                Node(
                    id = id,
                    source = source,
                    key = key,
                    label = o.optString("label").ifEmpty { key.ifEmpty { id } },
                    scheme = o.optString("scheme", "http").lowercase(),
                    host = host,
                    port = o.optInt("port", 0),
                    needsAuth = o.optBoolean("needs_auth", false),
                    exitIp = o.optString("exit_ip"),
                    pingMs = ping,
                    status = o.optString("status").lowercase(),
                ),
            )
        }
        return list
    }

    private fun readCache(context: Context): Pair<List<Node>, Long>? = try {
        val file = File(context.filesDir, CACHE)
        if (!file.exists()) null else {
            val o = JSONObject(file.readText())
            val at = o.optLong("at", 0L)
            val arr = o.optJSONArray("servers") ?: JSONArray()
            val list = mutableListOf<Node>()
            for (i in 0 until arr.length()) {
                val n = arr.optJSONObject(i) ?: continue
                list.add(
                    Node(
                        id = n.optString("id"),
                        source = n.optString("source"),
                        key = n.optString("key"),
                        label = n.optString("label"),
                        scheme = n.optString("scheme", "http"),
                        host = n.optString("host"),
                        port = n.optInt("port", 0),
                        needsAuth = n.optBoolean("needs_auth", false),
                        exitIp = n.optString("exit_ip"),
                        pingMs = when (val p = n.opt("ping_ms")) {
                            is Number -> p.toInt()
                            else -> null
                        },
                        status = n.optString("status"),
                    ),
                )
            }
            list to at
        }
    } catch (_: Exception) {
        null
    }

    private fun writeCache(context: Context, nodes: List<Node>, at: Long) {
        runCatching {
            val arr = JSONArray()
            for (n in nodes) {
                arr.put(JSONObject().apply {
                    put("id", n.id)
                    put("source", n.source)
                    put("key", n.key)
                    put("label", n.label)
                    put("scheme", n.scheme)
                    put("host", n.host)
                    put("port", n.port)
                    put("needs_auth", n.needsAuth)
                    put("exit_ip", n.exitIp)
                    put("ping_ms", n.pingMs ?: JSONObject.NULL)
                    put("status", n.status)
                })
            }
            val text = JSONObject().apply {
                put("at", at)
                put("servers", arr)
            }.toString()
            val file = File(context.filesDir, CACHE)
            val tmp = File(context.filesDir, "$CACHE.tmp")
            tmp.writeText(text)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        }
    }

    private fun fallbackNodes(): List<Node> = BunnySession.FALLBACK_KEYS.map { (key, label) ->
        Node(
            id = "bunny:$key",
            source = "bunny",
            key = key,
            label = label,
            scheme = "http",
            host = "",
            port = 0,
            needsAuth = true,
            exitIp = "",
            pingMs = null,
            status = "ok",
        )
    }
}
