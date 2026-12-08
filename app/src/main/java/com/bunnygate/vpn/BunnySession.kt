package com.bunnygate.vpn

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.UUID

object BunnySession {

    private const val START_BUDGET_MS = 20_000L

    data class Session(
        val host: String,
        val port: Int,
        val user: String,
        val pass: String,
        val expiresAt: Long,
        val serverKey: String,
        val scheme: String = "http",
    )

    data class PublicProxy(val host: String, val port: Int, val label: String)

    val FALLBACK_KEYS: List<Pair<String, String>> = listOf(
        "frankfurt" to "Франкфурт",
        "frankfurt_backup_7" to "Франкфурт",
        "frankfurt_backup_8" to "Франкфурт",
        "frankfurt_backup_13" to "Франкфурт",
        "frankfurt_backup_14" to "Франкфурт",
        "frankfurt_backup_15" to "Франкфурт",
        "frankfurt_backup_16" to "Франкфурт",
        "frankfurt_backup_19" to "Франкфурт",
        "frankfurt_backup_21" to "Франкфурт",
        "frankfurt_backup_22" to "Франкфурт",
        "frankfurt_backup_23" to "Франкфурт",
        "frankfurt_backup_24" to "Франкфурт",
        "frankfurt_backup_25" to "Франкфурт",
        "frankfurt_backup_26" to "Франкфурт",
        "frankfurt_backup_27" to "Франкфурт",
        "frankfurt_backup_28" to "Франкфурт",
        "netherlands_free" to "Нидерланды",
        "netherlands_backup_8" to "Нидерланды",
        "netherlands_backup_9" to "Нидерланды",
        "netherlands_backup_10" to "Нидерланды",
        "vienna_free" to "Вена",
        "vienna_free_2" to "Вена",
        "vienna_free_3" to "Вена",
        "vienna_free_5" to "Вена",
        "vienna_free_6" to "Вена",
    )

    val SERVERS: List<Pair<String, String>> = FALLBACK_KEYS

    private var cached: Session? = null
    private var publicCache: List<PublicProxy>? = null
    private var publicProxyInUse: PublicProxy? = null
    private var apiUnreachable = false
    private var activeNode: Catalog.Node? = null

    fun currentPublicProxy(): PublicProxy? = publicProxyInUse

    fun publicProxies(context: Context): List<PublicProxy> {
        publicCache?.let { return it }
        val list = try {
            val text = context.assets.open("proxies.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(text).getJSONArray("proxies")
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val host = o.getString("host")
                val port = o.getInt("port")
                val country = o.optString("country")
                val label = if (country.isEmpty()) "$host:$port" else "$country · $host:$port"
                PublicProxy(host, port, label)
            }
        } catch (_: Exception) {
            emptyList()
        }
        publicCache = list
        return list
    }

    fun installId(context: Context): String {
        val file = File(context.filesDir, "install_id.txt")
        if (file.exists()) {
            val id = file.readText().trim()
            if (id.isNotEmpty()) return id
        }
        val id = UUID.randomUUID().toString()
        file.writeText(id)
        return id
    }

    suspend fun request(context: Context, serverKey: String): Session? = withContext(Dispatchers.IO) {
        try {
            val id = installId(context)
            val body = JSONObject().apply {
                put("actualServer", serverKey)
                put("installId", id)
                put("version", "2.0.73")
                put("client", "chrome-extension")
                put("supportedProxySchemes", org.json.JSONArray(listOf("http")))
            }.toString()
            val conn = URL("https://bal.clause.su/api/proxy-session/v2").openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            conn.disconnect()
            if (code !in 200..299) {
                Log.e("BunnySession", "request failed $code: $text")
                return@withContext null
            }
            val json = JSONObject(text)
            val server = json.getJSONObject("server")
            val auth = json.getJSONObject("auth")
            val session = Session(
                host = server.getString("host"),
                port = server.getInt("port"),
                user = auth.getString("username"),
                pass = auth.getString("password"),
                expiresAt = System.currentTimeMillis() + auth.getLong("ttlSeconds") * 1000,
                serverKey = serverKey,
            )
            cached = session
            apiUnreachable = false
            session
        } catch (e: Exception) {
            Log.e("BunnySession", "API недоступен: ${e.javaClass.simpleName}")
            apiUnreachable = true
            return@withContext null
        }
    }

    suspend fun load(): Map<String, Int> = withContext(Dispatchers.IO) {
        try {
            val conn = URL("https://bal.clause.su/api/server-load-20261111-ext1").openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val servers = JSONObject(text).getJSONObject("servers")
            val result = mutableMapOf<String, Int>()
            val keys = servers.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val o = servers.optJSONObject(key) ?: continue
                if (!o.optBoolean("proxyOnline", false)) continue
                result[key] = o.optInt("load", 0).coerceIn(0, 100)
            }
            result
        } catch (e: Exception) {
            Log.e("BunnySession", "load недоступен: ${e.javaClass.simpleName}")
            emptyMap()
        }
    }

    private fun readCatalogCache(file: File): Pair<List<String>, Long>? = try {
        if (!file.exists()) null else {
            val o = JSONObject(file.readText())
            val arr = o.getJSONArray("keys")
            (0 until arr.length()).map { arr.getString(it) } to o.optLong("at", 0L)
        }
    } catch (_: Exception) {
        null
    }

    suspend fun fetchCatalog(context: Context): List<String> = withContext(Dispatchers.IO) {
        val cacheFile = File(context.filesDir, "catalog_cache.json")
        val cached = readCatalogCache(cacheFile)
        if (cached != null && System.currentTimeMillis() - cached.second < 3600_000L) {
            return@withContext cached.first
        }
        try {
            val conn = URL("https://bal.clause.su/api/extension-servers-20261111-ext1").openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val arr = JSONObject(text).getJSONObject("data").getJSONArray("servers")
            val keys = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("product") == "free" && o.optBoolean("enabled", false)) {
                    val key = o.optString("key")
                    if (key.isNotEmpty()) keys.add(key)
                }
            }
            cacheFile.writeText(JSONObject().apply {
                put("at", System.currentTimeMillis())
                put("keys", org.json.JSONArray(keys))
            }.toString())
            keys
        } catch (e: Exception) {
            Log.e("BunnySession", "каталог недоступен: ${e.javaClass.simpleName}")
            cached?.first ?: FALLBACK_KEYS.map { it.first }
        }
    }

    private fun applyMeasured(
        nodes: List<Catalog.Node>,
        base: List<Catalog.Node>,
        pings: Map<String, Pinger.Ping>,
    ): List<Catalog.Node> {
        val byAddr = HashMap<String, Pinger.Ping>()
        for (n in base) pings[n.id]?.let { byAddr["${n.host}:${n.port}"] = it }
        return nodes.map { n ->
            val p = byAddr["${n.host}:${n.port}"]
            if (p != null) n.copy(measuredMs = p.ms, alive = p.alive, trafficDead = !p.alive && p.trafficFail) else n
        }
    }

    private suspend fun rankedPlaces(context: Context): List<Catalog.Node> {
        val base = Catalog.dedup(Catalog.selectable(Catalog.load(context)))
        val measured = applyMeasured(base, base, Pinger.measured(context, base))
        return Catalog.locations(measured)
    }

    /** «Авто» = первая строка того же списка мест. Возвращает ключ предпочтительно bunny. */
    suspend fun pickAuto(context: Context): String? = withContext(Dispatchers.IO) {
        val places = rankedPlaces(context)
        val chosen = places.firstOrNull { it.alive && it.source == "bunny" }
            ?: places.firstOrNull { it.alive }
            ?: places.firstOrNull { it.source == "bunny" }
            ?: places.firstOrNull()
        chosen?.key
    }

    fun activeNode(): Catalog.Node? = activeNode

    fun current(): Session? = cached?.takeIf { it.expiresAt > System.currentTimeMillis() }

    fun hasActiveNode(): Boolean = activeNode != null

    suspend fun probeAlive(s: Session, budgetMs: Int = 5000): Boolean =
        withContext(Dispatchers.IO) {
            portOpen(s.host, s.port, 2500) && verifyThroughProxy(s, budgetMs)
        }

    /** Проверка «возит ли трафик» для узла каталога через его схему (http/https). */
    suspend fun verifyNode(node: Catalog.Node, timeoutMs: Int = 3000): Boolean {
        if (node.host.isEmpty() || node.port <= 0) return false
        return verifyThroughProxy(
            Session(
                host = node.host,
                port = node.port,
                user = "",
                pass = "",
                expiresAt = Long.MAX_VALUE,
                serverKey = node.key,
                scheme = node.scheme,
            ),
            timeoutMs,
        )
    }

    suspend fun refreshIfNeeded(context: Context): Boolean {
        val now = System.currentTimeMillis()
        val c = cached
        val node = activeNode
        if (node?.source == "anonvpn" && (c == null || c.expiresAt - now < 10 * 60_000L)) {
            val cred = AnonVpn.credentials(context.filesDir, node.key) ?: return false
            cached = Session(
                host = c?.host ?: node.host,
                port = c?.port ?: node.port,
                user = cred.first,
                pass = cred.second,
                expiresAt = now + 6 * 3600_000L,
                serverKey = c?.serverKey ?: node.key,
                scheme = c?.scheme ?: node.scheme,
            )
            return true
        }
        if (c != null && c.expiresAt - now >= 120000) return false
        if (node != null && node.source != "bunny") return false
        val selected = Settings.selectedServer(context)
        val raw = node?.key
            ?: Catalog.cached(context).firstOrNull { it.id == selected }?.key
            ?: selected
        val serverKey = if (raw == "auto") pickAuto(context) ?: return false else raw
        return request(context, serverKey) != null
    }

    fun buildConfig(s: Session): String = buildConfigFor(s.host, s.port, s.user, s.pass, s.scheme)

    private fun buildConfigFor(
        host: String,
        port: Int,
        user: String,
        pass: String,
        scheme: String = "http",
    ): String {
        val json = JSONObject().apply {
            put("log", JSONObject().put("level", "info"))
            put("dns", JSONObject().apply {
                put("servers", org.json.JSONArray().apply {
                    put(JSONObject().apply {
                        put("tag", "dns-proxy")
                        put("type", "https")
                        put("server", "1.1.1.1")
                        put("path", "/dns-query")
                        put("tls", JSONObject().put("server_name", "cloudflare-dns.com"))
                        put("detour", "bunny")
                    })
                })
                put("rules", org.json.JSONArray().apply {
                    put(JSONObject().apply {
                        put("inbound", org.json.JSONArray(listOf("tun-in")))
                        put("server", "dns-proxy")
                    })
                })
                put("final", "dns-proxy")
            })
            put("inbounds", org.json.JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "tun")
                    put("tag", "tun-in")
                    put("address", org.json.JSONArray(listOf("172.19.0.1/30")))
                    put("mtu", 1500)
                    put("auto_route", true)
                    put("strict_route", false)
                    put("stack", "gvisor")
                    put("dns_mode", "hijack")
                    put("dns_address", org.json.JSONArray(listOf("172.19.0.2")))
                })
            })
            put("outbounds", org.json.JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "http")
                    put("tag", "bunny")
                    put("server", host)
                    put("server_port", port)
                    put("domain_strategy", "ipv4_only")
                    if (user.isNotEmpty()) put("username", user)
                    if (pass.isNotEmpty()) put("password", pass)
                    if (scheme == "https") {
                        put("tls", JSONObject().apply {
                            put("enabled", true)
                            if (Catalog.isLiteralIp(host)) put("server_name", host)
                        })
                    }
                })
                put(JSONObject().apply {
                    put("type", "direct")
                    put("tag", "direct")
                })
            })
            put("route", JSONObject().apply {
                put("auto_detect_interface", false)
                put("override_android_vpn", true)
                put("final", "bunny")
                put("rules", org.json.JSONArray().apply {
                    // DNS-перехват раньше ip_is_private→direct, иначе запросы к 172.19.0.2 уходят в direct и висят до таймаута
                    put(JSONObject().apply {
                        put("ip_cidr", org.json.JSONArray(listOf("172.19.0.2/32")))
                        put("inbound", org.json.JSONArray(listOf("tun-in")))
                        put("action", "hijack-dns")
                    })
                    put(JSONObject().apply {
                        put("inbound", org.json.JSONArray(listOf("tun-in")))
                        put("port", org.json.JSONArray(listOf(53)))
                        put("action", "hijack-dns")
                    })
                    put(JSONObject().apply {
                        put("inbound", org.json.JSONArray(listOf("tun-in")))
                        put("protocol", "dns")
                        put("action", "hijack-dns")
                    })
                    put(JSONObject().apply {
                        put("inbound", org.json.JSONArray(listOf("tun-in")))
                        put("port", org.json.JSONArray(listOf(853)))
                        put("action", "reject")
                    })
                    put(JSONObject().apply {
                        put("ip_is_private", true)
                        put("outbound", "direct")
                    })
                    if (Regex("^(\\d{1,3}\\.){3}\\d{1,3}$").matches(host)) {
                        put(JSONObject().apply {
                            put("ip_cidr", org.json.JSONArray(listOf(host + "/32")))
                            put("outbound", "direct")
                        })
                    }
                    put(JSONObject().apply {
                        put("inbound", org.json.JSONArray(listOf("tun-in")))
                        put("ip_version", 6)
                        put("action", "reject")
                    })
                    put(JSONObject().apply {
                        put("inbound", org.json.JSONArray(listOf("tun-in")))
                        put("network", "udp")
                        put("action", "reject")
                    })
                })
                put("default_domain_resolver", JSONObject().put("server", "dns-proxy"))
            })
            put("experimental", JSONObject().apply {
                put("clash_api", JSONObject().apply {
                    put("external_controller", "127.0.0.1:9090")
                })
            })
        }
        return json.toString()
    }

    fun blockConfig(): String {
        val json = JSONObject().apply {
            put("inbounds", org.json.JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "tun")
                    put("tag", "tun-in")
                    put("address", org.json.JSONArray(listOf("172.19.0.1/30")))
                    put("mtu", 1500)
                    put("auto_route", true)
                    put("strict_route", false)
                    put("stack", "gvisor")
                    put("dns_mode", "hijack")
                    put("dns_address", org.json.JSONArray(listOf("172.19.0.2")))
                })
            })
            put("dns", JSONObject().apply {
                put("servers", org.json.JSONArray().apply {
                    put(JSONObject().apply {
                        put("tag", "dns-proxy")
                        put("type", "https")
                        put("server", "1.1.1.1")
                        put("path", "/dns-query")
                        put("tls", JSONObject().put("server_name", "cloudflare-dns.com"))
                    })
                })
                put("final", "dns-proxy")
            })
            put("outbounds", org.json.JSONArray().apply {
                put(JSONObject().apply {
                    put("type", "direct")
                    put("tag", "direct")
                })
            })
            put("route", JSONObject().apply {
                put("auto_detect_interface", false)
                put("override_android_vpn", true)
                put("final", "direct")
                put("rules", org.json.JSONArray().apply {
                    put(JSONObject().apply {
                        put("inbound", org.json.JSONArray(listOf("tun-in")))
                        put("action", "reject")
                    })
                })
            })
        }
        return json.toString()
    }

    private fun portOpen(host: String, port: Int, timeoutMs: Int = 4000): Boolean = try {
        java.net.Socket().use {
            it.connect(java.net.InetSocketAddress(host, port), timeoutMs)
            true
        }
    } catch (_: Exception) {
        false
    }

    private suspend fun requestAlive(context: Context, serverKey: String): Session? {
        val s = request(context, serverKey) ?: return null
        if (!portOpen(s.host, s.port)) {
            Log.e("BunnySession", "сервер ${s.host}:${s.port} недоступен")
            return null
        }
        return s
    }

    suspend fun buildConfigForKey(context: Context, key: String): String? =
        buildConfigForOrder(context, listOf(key) + fetchCatalog(context).filter { it != key })

    suspend fun buildConfigForStart(context: Context): String? {
        apiUnreachable = false
        val selected = Settings.selectedServer(context)
        val all = Catalog.load(context)
        val base = Catalog.dedup(Catalog.selectable(all))
        val measured = applyMeasured(all, base, Pinger.measured(context, base))
        val places = Catalog.locations(Catalog.dedup(Catalog.selectable(measured)))

        val ordered = ArrayList<Catalog.Node>()
        if (selected != "auto") {
            (measured.firstOrNull { it.id == selected } ?: measured.firstOrNull { it.key == selected })
                ?.let { ordered.add(it) }
        } else {
            places.firstOrNull()?.let { BunnyBox.log("авто выбрал ${it.groupName} · ${it.key}") }
        }
        for (n in places) if (ordered.none { it.id == n.id }) ordered.add(n)
        // резерв: остальные измеренные живые узлы, если места не сработают
        for (n in measured) if (n.alive && ordered.none { it.id == n.id }) ordered.add(n)

        val deadline = System.currentTimeMillis() + START_BUDGET_MS
        for (node in ordered) {
            currentCoroutineContext().ensureActive()
            if (System.currentTimeMillis() > deadline) break
            if (node.source == "bunny" && apiUnreachable) continue
            val session = resolveNode(context, node) ?: continue
            if (!verifyThroughProxy(session)) {
                Ban.ban(node)
                BunnyBox.log("узел ${node.key} не ходит в интернет, дальше")
                continue
            }
            Ban.unban(session.host, session.port)
            Ban.unban(node.host, node.port)
            publicProxyInUse = null
            activeNode = node
            cached = session
            BunnyBox.log("подключено через ${node.groupName} · ${node.key} · ${session.host}")
            return buildConfigFor(
                session.host, session.port, session.user, session.pass, session.scheme,
            )
        }

        activeNode = null
        val order = if (System.currentTimeMillis() < deadline) legacyOrder(context, selected) else emptyList()
        return buildConfigForOrder(context, order, deadline)
    }

    private suspend fun resolveNode(context: Context, node: Catalog.Node): Session? {
        if (node.source == "bunny") {
            if (node.host.isNotEmpty() && !portOpen(node.host, node.port, 2500)) return null
            return request(context, node.key)
        }
        if (node.source == "anonvpn") {
            if (node.host.isEmpty() || node.port <= 0) return null
            if (!portOpen(node.host, node.port, 2500)) return null
            val cred = AnonVpn.credentials(context.filesDir, node.key) ?: run {
                BunnyBox.log("anonvpn: нет пароля для ${node.key}")
                return null
            }
            BunnyBox.log("anonvpn: ${node.key} пароль получен")
            return Session(
                host = node.host,
                port = node.port,
                user = cred.first,
                pass = cred.second,
                expiresAt = System.currentTimeMillis() + 6 * 3600_000L,
                serverKey = node.key,
                scheme = node.scheme,
            )
        }
        if (node.needsAuth && node.source != "bunny" && node.source != "anonvpn") {
            BunnyBox.log("узел ${node.key} требует пароль, пропускаю")
            return null
        }
        if (node.host.isEmpty() || node.port <= 0) return null
        return Session(
            host = node.host,
            port = node.port,
            user = "",
            pass = "",
            expiresAt = Long.MAX_VALUE,
            serverKey = node.key,
            scheme = node.scheme,
        )
    }

    private suspend fun verifyThroughProxy(s: Session, timeoutMs: Int = 4000): Boolean =
        withContext(Dispatchers.IO) {
            var socket: java.net.Socket? = null
            try {
                val raw = java.net.Socket()
                socket = raw
                raw.connect(java.net.InetSocketAddress(s.host, s.port), timeoutMs)
                raw.soTimeout = timeoutMs
                // https-прокси (TLS): сначала рукопожатие с прокси, потом CONNECT уже в TLS
                val stream: java.net.Socket = if (s.scheme == "https") {
                    val proxyFactory = javax.net.ssl.SSLContext.getDefault().socketFactory
                    // литеральный IP или имя — в SNI передаём как есть
                    (proxyFactory.createSocket(raw, s.host, s.port, true) as javax.net.ssl.SSLSocket).also {
                        it.soTimeout = timeoutMs
                        it.startHandshake()
                    }
                } else {
                    raw
                }
                val authB64 = android.util.Base64.encodeToString(
                    (s.user + ":" + s.pass).toByteArray(),
                    android.util.Base64.NO_WRAP,
                )
                val connectReq = "CONNECT 1.1.1.1:443 HTTP/1.1\r\n" +
                    "Host: 1.1.1.1:443\r\n" +
                    "Proxy-Authorization: Basic " + authB64 + "\r\n" +
                    "\r\n"
                stream.getOutputStream().write(connectReq.toByteArray())
                stream.getOutputStream().flush()
                val reader = stream.getInputStream().bufferedReader()
                val statusLine = reader.readLine() ?: return@withContext false
                if (!statusLine.contains(" 200")) return@withContext false
                var line = reader.readLine()
                while (!line.isNullOrEmpty()) line = reader.readLine()

                val factory = javax.net.ssl.SSLContext.getDefault().socketFactory
                val ssl = factory.createSocket(stream, "cloudflare-dns.com", 443, true) as javax.net.ssl.SSLSocket
                ssl.soTimeout = timeoutMs
                ssl.startHandshake()
                ssl.getOutputStream().write(
                    ("GET /dns-query?name=example.com&type=A HTTP/1.1\r\n" +
                        "Host: cloudflare-dns.com\r\n" +
                        "Accept: application/dns-json\r\n" +
                        "Connection: close\r\n" +
                        "\r\n").toByteArray(),
                )
                val sr = ssl.getInputStream().bufferedReader()
                val status = sr.readLine() ?: return@withContext false
                val body = sr.readText()
                status.contains(" 200") && body.isNotEmpty()
            } catch (e: Exception) {
                BunnyBox.log("узел ${s.serverKey}: ${e.message}")
                false
            } finally {
                runCatching { socket?.close() }
            }
        }

    private suspend fun legacyOrder(context: Context, selected: String): List<String> {
        val catalog = fetchCatalog(context)
        val known = selected == "auto" || selected in catalog || FALLBACK_KEYS.any { it.first == selected }
        val key = if (known) selected else "auto"
        return if (key == "auto") {
            catalog
        } else {
            listOf(key) + catalog.filter { it != key }
        }
    }

    private suspend fun buildConfigForOrder(
        context: Context,
        order: List<String>,
        deadlineMs: Long = Long.MAX_VALUE,
    ): String? {
        apiUnreachable = false
        for (k in order) {
            if (System.currentTimeMillis() > deadlineMs) break
            val cachedSession = current()?.takeIf { it.serverKey == k && portOpen(it.host, it.port, 2000) }
            val s = cachedSession ?: requestAlive(context, k)
            if (s != null) {
                publicProxyInUse = null
                return buildConfig(s)
            }
            // API недоступен — остальные ключи ходят на тот же хост, идём сразу к публичным прокси
            if (apiUnreachable) break
        }
        // третий эшелон — публичные прокси
        for (p in publicProxies(context).take(3)) {
            if (portOpen(p.host, p.port, 2000)) {
                Log.i("BunnySession", "резерв: публичный прокси ${p.host}:${p.port}")
                BunnyBox.log("резерв: публичный прокси ${p.host}:${p.port}")
                publicProxyInUse = p
                return buildConfigFor(p.host, p.port, "", "")
            }
        }
        Log.e("BunnySession", "нет живых серверов")
        return null
    }
}
