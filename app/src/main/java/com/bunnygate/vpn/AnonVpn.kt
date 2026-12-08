package com.bunnygate.vpn

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

object AnonVpn {

    data class Node(val host: String, val port: Int, val country: String) {
        val key: String get() = "$host:$port"
    }

    private const val HMAC_KEY_HEX = "901734b2192c892f416365f223a6b91717780030770ec6c2f5d8bcab379037f8"
    private const val SHARED_SECRET_HEX = "98b84a9c7dd4a12f29b6eb074642174a7e4fff4255b0d2a344d17a6e847505b4"
    private const val HKDF_INFO = "AnonVPN-ProxyList-v1"
    private const val EXT_ID = "pieoffaiheelaipjennepjbhnbdhcfck"
    private const val EXT_VERSION = "3.3.4"
    private const val PROTO_VERSION = "1"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    private val DOMAINS = listOf(
        "https://t8qr6.1150.ru",
        "https://m4yw6.adsdzr.ru",
        "https://c9iv8.booktabs.ru",
        "https://d2vw9.bot-support.ru",
        "https://v9zj4.construct2free.ru",
        "https://x9af6.convetra.ru",
        "https://g8wk8.apiget.ru",
        "https://p8ez7.foofle.ru",
        "https://i6va4.ets2multiplayer.ru",
        "https://c2pt2.pro100kino.ru",
        "https://k5pu6.sibirlife.ru",
        "https://d7ak3.steamcatalog.ru",
        "https://q8ci2.unkill.ru",
        "https://w3rm9.ipgeo.ru",
        "https://x2rm3.1150.ru",
    )

    private const val TIMEOUT_MS = 10_000
    private const val CRED_TTL_SEC = 6 * 3600L
    private const val CRED_BATCH = 8
    private const val POOL_TTL_MS = 240_000L
    private const val NODES_TTL_SEC = 6 * 3600L
    private const val NODES_CACHE_FILE = "anonvpn_nodes.json"

    private const val HEX = "0123456789abcdef"
    private const val BASE36 = "0123456789abcdefghijklmnopqrstuvwxyz"

    private val random = SecureRandom()
    private val lock = Any()

    @Volatile
    private var lastDomain: String? = null

    @Volatile
    private var poolAt = 0L

    @Volatile
    private var lastList: JSONObject? = null

    private fun ensurePool(force: Boolean = false): JSONObject {
        synchronized(lock) {
            if (!force && System.currentTimeMillis() - poolAt < POOL_TTL_MS) {
                lastList?.let { return it }
            }
            val data = requestEnvelope("/AnonVPN/version/$EXT_VERSION/proxy_list.php", null)
            lastList = data
            poolAt = System.currentTimeMillis()
            return data
        }
    }

    fun credentials(dir: File, key: String): Pair<String, String>? = synchronized(lock) {
        val file = File(dir, "anonvpn_creds.json")
        val now = System.currentTimeMillis() / 1000
        val cache = readCredsCache(file)
        cache?.optJSONObject(key)?.let { entry ->
            if (entry.optLong("exp", 0L) > now + 60) {
                val u = entry.optString("u")
                val p = entry.optString("p")
                if (u.isNotEmpty() && p.isNotEmpty()) return@synchronized u to p
            }
        }
        try {
            ensurePool()
        } catch (_: Exception) {
            return@synchronized null
        }
        val path = "/AnonVPN/version/$EXT_VERSION/node_cred.php"
        val creds = try {
            val payload = JSONObject().put("nodes", JSONArray().put(key))
            requestEnvelope(path, payload).optJSONObject("creds")
        } catch (e: Exception) {
            if (e.message?.contains("pool_changed") == true) {
                try {
                    ensurePool(force = true)
                    val payload = JSONObject().put("nodes", JSONArray().put(key))
                    requestEnvelope(path, payload).optJSONObject("creds")
                } catch (_: Exception) {
                    null
                }
            } else null
        } ?: return@synchronized null

        val info = creds.optJSONObject(key) ?: return@synchronized null
        val username = info.optString("username")
        val password = info.optString("password")
        if (username.isEmpty() || password.isEmpty()) return@synchronized null

        writeCredsCache(file, cache, key, username, password, now + CRED_TTL_SEC)
        username to password
    }

    fun fetchNodes(dir: File): List<Node> = synchronized(lock) {
        val file = File(dir, NODES_CACHE_FILE)
        val now = System.currentTimeMillis() / 1000
        val cache = readNodesCache(file)
        val cacheFresh = cache != null && cache.second.isNotEmpty() && now - cache.first < NODES_TTL_SEC
        val cachedNodes = cache?.second?.takeIf { it.isNotEmpty() }
        try {
            val nodes = parseNodes(ensurePool(force = true))
            if (nodes.isEmpty()) {
                // сервер отдал поддельный список: кэш не затираем
                val cached = cache?.second
                return@synchronized if (cached != null && cached.isNotEmpty() && now - cache.first < 24 * 3600L) {
                    cached
                } else {
                    emptyList()
                }
            }
            writeNodesCache(file, nodes, now)
            nodes
        } catch (_: Exception) {
            if (cacheFresh) cachedNodes!! else cachedNodes ?: emptyList()
        }
    }

    private fun parseNodes(data: JSONObject): List<Node> {
        val arr = data.optJSONArray("proxies") ?: return emptyList()
        val out = ArrayList<Node>()
        val seen = HashSet<String>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("type") != "free") continue
            val host = o.optString("host")
            if (!isPublicIpv4(host)) continue
            val port = o.optInt("port", 0)
            if (port !in 1..65535) continue
            val node = Node(host, port, o.optString("country"))
            if (seen.add(node.key)) out.add(node)
        }
        return out
    }

    private fun readNodesCache(file: File): Pair<Long, List<Node>>? = try {
        if (!file.exists()) null else {
            val o = JSONObject(file.readText())
            val at = o.optLong("saved_at", 0L)
            val arr = o.optJSONArray("nodes") ?: JSONArray()
            val list = ArrayList<Node>()
            for (i in 0 until arr.length()) {
                val n = arr.optJSONObject(i) ?: continue
                val host = n.optString("host")
                val port = n.optInt("port", 0)
                if (host.isEmpty() || port !in 1..65535) continue
                list.add(Node(host, port, n.optString("country")))
            }
            at to list
        }
    } catch (_: Exception) {
        null
    }

    private fun writeNodesCache(file: File, nodes: List<Node>, savedAt: Long) {
        try {
            val arr = JSONArray()
            for (n in nodes) {
                arr.put(JSONObject().apply {
                    put("host", n.host)
                    put("port", n.port)
                    put("country", n.country)
                })
            }
            val text = JSONObject().apply {
                put("saved_at", savedAt)
                put("nodes", arr)
            }.toString()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(text)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        } catch (_: Exception) {
            // кэш не критичен: следующая попытка просто сходит в сеть
        }
    }

    fun isPublicIpv4(text: String): Boolean {
        val parts = text.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0..3) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3) return false
            if (!part.all { it in '0'..'9' }) return false
            if (part.length > 1 && part[0] == '0') return false
            val value = part.toInt()
            if (value > 255) return false
            octets[i] = value
        }
        val a = octets[0]
        val b = octets[1]
        val c = octets[2]
        if (a == 0 || a == 10 || a == 127 || a >= 224) return false
        if (a == 169 && b == 254) return false
        if (a == 172 && b in 16..31) return false
        if (a == 192 && b == 168) return false
        if (a == 100 && b in 64..127) return false
        if (a == 192 && b == 0 && c == 2) return false
        if (a == 198 && b == 51 && c == 100) return false
        if (a == 203 && b == 0 && c == 113) return false
        return true
    }

    private fun requestEnvelope(path: String, payload: JSONObject?): JSONObject {
        var last = "нет доменов"
        for (domain in domainOrder()) {
            try {
                val uid = newUid()
                val ts = System.currentTimeMillis() / 1000
                val nonce = randomHex(16)
                val (sig, sig2) = sign(uid, ts, nonce)
                val body = payload?.toString()?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)

                val conn = URL(domain + path).openConnection() as HttpURLConnection
                try {
                    conn.requestMethod = "POST"
                    conn.connectTimeout = TIMEOUT_MS
                    conn.readTimeout = TIMEOUT_MS
                    conn.doOutput = true
                    conn.setRequestProperty("User-Agent", USER_AGENT)
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.setRequestProperty("X-AnonVPN-Proto", PROTO_VERSION)
                    conn.setRequestProperty("X-AnonVPN-Version", EXT_VERSION)
                    conn.setRequestProperty("X-AnonVPN-ExtID", EXT_ID)
                    conn.setRequestProperty("X-AnonVPN-UID", uid)
                    conn.setRequestProperty("X-AnonVPN-Timestamp", ts.toString())
                    conn.setRequestProperty("X-AnonVPN-Nonce", nonce)
                    conn.setRequestProperty("X-AnonVPN-Sig", sig)
                    conn.setRequestProperty("X-AnonVPN-Sig2", sig2)
                    conn.outputStream.use { it.write(body) }

                    val code = conn.responseCode
                    if (code !in 200..299) {
                        val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                        throw IllegalStateException("HTTP $code: $err")
                    }
                    val text = conn.inputStream.bufferedReader().use { it.readText() }
                    val result = decryptEnvelope(uid, JSONObject(text))
                    lastDomain = domain
                    return result
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                last = "$domain: ${e.javaClass.simpleName}: ${e.message}"
            }
        }
        throw IllegalStateException("anonvpn: все домены недоступны ($last)")
    }

    private fun domainOrder(): List<String> {
        val active = lastDomain
        val order = ArrayList<String>(DOMAINS.size)
        if (active != null) order.add(active)
        for (d in DOMAINS) if (d != active) order.add(d)
        return order
    }

    private fun decryptEnvelope(uid: String, envelope: JSONObject): JSONObject {
        val ts = envelope.getLong("ts")
        val iv = hexToBytes(envelope.getString("iv"))
        val ct = hexToBytes(envelope.getString("ct"))
        val mac = envelope.getString("mac")

        val km = hkdfSha256(
            hexToBytes(SHARED_SECRET_HEX),
            "$uid|$ts".toByteArray(Charsets.UTF_8),
            HKDF_INFO.toByteArray(Charsets.UTF_8),
            64,
        )
        val encKey = km.copyOfRange(0, 32)
        val macKey = km.copyOfRange(32, 64)

        val expected = hmacSha256(
            macKey,
            "$EXT_ID|$EXT_VERSION".toByteArray(Charsets.UTF_8) + iv + ct,
        ).toHex()
        if (!MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), mac.toByteArray(Charsets.UTF_8))) {
            throw IllegalStateException("anonvpn: MAC конверта не совпал")
        }

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(encKey, "AES"), IvParameterSpec(iv))
        val plain = cipher.doFinal(ct)
        return JSONObject(String(plain, Charsets.UTF_8))
    }

    private fun sign(uid: String, ts: Long, nonce: String): Pair<String, String> {
        val s = "$uid|$ts|$nonce|$EXT_ID|$EXT_VERSION".toByteArray(Charsets.UTF_8)
        val sig = hmacSha256(hexToBytes(HMAC_KEY_HEX), s).toHex()
        val sig2 = hmacSha256(sk2(), s).toHex()
        return sig to sig2
    }

    private fun sk2(): ByteArray {
        val d = intArrayOf(
            241, 95, 213, 213, 191, 154, 159, 24, 231, 0, 244, 212, 120, 164, 148, 122,
            228, 119, 152, 168, 244, 244, 51, 146, 97, 39, 88, 197, 139, 238, 82, 148,
        )
        val out = ByteArray(32)
        for (i in 0..31) {
            out[31 - i] = (d[i] xor 0x5c xor ((i * 13 + 29) and 0xFF)).toByte()
        }
        return out
    }

    private fun newUid(): String {
        val stamp = base36(System.currentTimeMillis())
        val raw = ByteArray(5).also { random.nextBytes(it) }
        var value = 0L
        for (b in raw) value = (value shl 8) or (b.toLong() and 0xFF)
        val tail = base36(value).padStart(8, '0')
        return "u_${stamp}_$tail"
    }

    private fun base36(value: Long): String {
        if (value <= 0) return "0"
        var v = value
        val sb = StringBuilder()
        while (v > 0) {
            sb.append(BASE36[(v % 36).toInt()])
            v /= 36
        }
        return sb.reverse().toString()
    }

    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmacSha256(salt, ikm)
        val okm = ByteArray(length)
        var block = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            block = hmacSha256(prk, block + info + byteArrayOf(counter.toByte()))
            val n = minOf(block.size, length - offset)
            System.arraycopy(block, 0, okm, offset, n)
            offset += n
            counter++
        }
        return okm
    }

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    private fun randomHex(n: Int): String {
        val bytes = ByteArray(n)
        random.nextBytes(bytes)
        return bytes.toHex()
    }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "нечётная длина hex" }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "неверный hex" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    private fun ByteArray.toHex(): String {
        val sb = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return sb.toString()
    }

    private fun readCredsCache(file: File): JSONObject? = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (_: Exception) {
        null
    }

    private fun writeCredsCache(
        file: File,
        existing: JSONObject?,
        key: String,
        username: String,
        password: String,
        exp: Long,
    ) {
        try {
            val root = existing ?: JSONObject()
            root.put(key, JSONObject().apply {
                put("u", username)
                put("p", password)
                put("exp", exp)
            })
            val text = root.toString()
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(text)
            if (file.exists()) file.delete()
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        } catch (_: Exception) {
            // кэш не критичен: следующая попытка просто сходит в сеть
        }
    }
}
