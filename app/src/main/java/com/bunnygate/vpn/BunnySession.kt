package com.bunnygate.vpn

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

object BunnySession {

    data class Session(
        val host: String,
        val port: Int,
        val user: String,
        val pass: String,
        val expiresAt: Long,
        val serverKey: String,
    )

    val SERVERS = listOf(
        "frankfurt" to "Франкфурт",
        "netherlands_free" to "Нидерланды",
        "vienna_free" to "Вена",
    )

    private var cached: Session? = null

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

    internal fun trustAll(): SSLContext {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        return SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }
    }

    suspend fun request(context: Context, serverKey: String): Session? = withContext(Dispatchers.IO) {
        val id = installId(context)
        val body = JSONObject().apply {
            put("actualServer", serverKey)
            put("installId", id)
            put("version", "2.0.23")
            put("client", "chrome-extension")
            put("supportedProxySchemes", org.json.JSONArray(listOf("http")))
        }.toString()
        val conn = URL("https://bal.clause.su/api/proxy-session/v2").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        if (conn is HttpsURLConnection) {
            conn.sslSocketFactory = trustAll().socketFactory
        }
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
        session
    }

    suspend fun load(): Map<String, Int> = withContext(Dispatchers.IO) {
        val conn = URL("https://bal.clause.su/api/server-load").openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        if (conn is HttpsURLConnection) {
            conn.sslSocketFactory = trustAll().socketFactory
        }
        val text = conn.inputStream.bufferedReader().use { it.readText() }
        conn.disconnect()
        val json = JSONObject(text)
        val servers = json.getJSONObject("servers")
        val result = mutableMapOf<String, Int>()
        val keys = servers.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            result[key] = servers.optJSONObject(key)?.optInt("load", 0) ?: 0
        }
        result
    }

    suspend fun pickAuto(): String? = withContext(Dispatchers.IO) {
        val loads = runCatching { load() }.getOrNull() ?: return@withContext null
        val online = SERVERS.map { it.first }.filter { loads.containsKey(it) }
        online.minByOrNull { loads[it] ?: Int.MAX_VALUE }
    }

    fun current(): Session? = cached?.takeIf { it.expiresAt > System.currentTimeMillis() }

    suspend fun refreshIfNeeded(context: Context): Boolean {
        val now = System.currentTimeMillis()
        val c = cached
        if (c != null && c.expiresAt - now >= 120000) return false
        val key = Settings.selectedServer(context)
        val serverKey = if (key == "auto") pickAuto() ?: return false else key
        return request(context, serverKey) != null
    }

    fun buildConfig(s: Session): String {
        val json = JSONObject().apply {
            put("log", JSONObject().put("level", "debug"))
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
                    put("mtu", 9000)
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
                    put("server", s.host)
                    put("server_port", s.port)
                    put("username", s.user)
                    put("password", s.pass)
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
                    if (Regex("^(\\d{1,3}\\.){3}\\d{1,3}$").matches(s.host)) {
                        put(JSONObject().apply {
                            put("ip_cidr", org.json.JSONArray(listOf(s.host + "/32")))
                            put("outbound", "direct")
                        })
                    }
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
        buildConfigForOrder(context, listOf(key) + SERVERS.map { it.first }.filter { it != key })

    suspend fun buildConfigForStart(context: Context): String? {
        val key = Settings.selectedServer(context)
        val order = if (key == "auto") {
            val loads = runCatching { load() }.getOrNull().orEmpty()
            SERVERS.map { it.first }.sortedBy { loads[it] ?: Int.MAX_VALUE }
        } else {
            listOf(key) + SERVERS.map { it.first }.filter { it != key }
        }
        return buildConfigForOrder(context, order)
    }

    private suspend fun buildConfigForOrder(context: Context, order: List<String>): String? {
        for (k in order) {
            val cachedSession = current()?.takeIf { it.serverKey == k && portOpen(it.host, it.port, 2000) }
            val s = cachedSession ?: requestAlive(context, k)
            if (s != null) return buildConfig(s)
        }
        Log.e("BunnySession", "нет живых серверов")
        return null
    }
}
