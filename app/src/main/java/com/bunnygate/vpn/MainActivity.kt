package com.bunnygate.vpn

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings as AndroidSettings
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var toggleButton: Button
    private lateinit var serverView: TextView
    private lateinit var sessionView: TextView
    private lateinit var appsCountView: TextView
    private lateinit var logView: TextView
    private lateinit var searchBox: EditText
    private lateinit var appList: RecyclerView
    private lateinit var emptyAppsView: TextView
    private lateinit var modeGroup: RadioGroup
    private lateinit var keepAliveSwitch: Switch
    private lateinit var autoStartSwitch: Switch
    private lateinit var checkIpButton: Button
    private lateinit var errorView: TextView
    private lateinit var poolView: TextView

    private lateinit var vpnPermission: androidx.activity.result.ActivityResultLauncher<Intent>

    private lateinit var adapter: AppAdapter
    private var allApps: List<AppEntry> = emptyList()
    private var autoStartDone = false
    private val chips by lazy { listOf(chipAuto, chipFrankfurt, chipNetherlands, chipVienna) }

    private lateinit var chipAuto: TextView
    private lateinit var chipFrankfurt: TextView
    private lateinit var chipNetherlands: TextView
    private lateinit var chipVienna: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 29) window.decorView.setForceDarkAllowed(false)
        setContentView(R.layout.activity_main)

        toggleButton = findViewById(R.id.toggleButton)
        serverView = findViewById(R.id.serverView)
        sessionView = findViewById(R.id.sessionView)
        appsCountView = findViewById(R.id.appsCountView)
        logView = findViewById(R.id.logView)
        searchBox = findViewById(R.id.searchBox)
        appList = findViewById(R.id.appList)
        emptyAppsView = findViewById(R.id.emptyAppsView)
        modeGroup = findViewById(R.id.modeGroup)
        keepAliveSwitch = findViewById(R.id.keepAliveSwitch)
        autoStartSwitch = findViewById(R.id.autoStartSwitch)
        checkIpButton = findViewById(R.id.checkIpButton)
        errorView = findViewById(R.id.errorView)
        poolView = findViewById(R.id.poolView)
        chipAuto = findViewById(R.id.chipAuto)
        chipFrankfurt = findViewById(R.id.chipFrankfurt)
        chipNetherlands = findViewById(R.id.chipNetherlands)
        chipVienna = findViewById(R.id.chipVienna)

        vpnPermission = registerForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
        ) { result ->
            if (result.resultCode == RESULT_OK) startVpnService() else BunnyBox.log("разрешение VPN не выдано")
        }

        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1001)
        }

        adapter = AppAdapter(packageManager) { entry ->
            Settings.toggleApp(this, entry.pkg, entry.checked)
            refreshStatus()
        }
        appList.layoutManager = LinearLayoutManager(this)
        appList.adapter = adapter

        setupChips()
        setupMode()
        setupActions()
        loadApps()

        BunnyBox.status.observe(this) { refreshStatus() }
        BunnyBox.logTick.observe(this) { refreshStatus() }
        BunnyBox.errorText.observe(this) { refreshStatus() }
        refreshStatus()
        val bunnyBackup = (BunnySession.SERVERS.size - 3).coerceAtLeast(0)
        val publicCount = BunnySession.publicProxies(this).size
        BunnyBox.log("пул: 3 основных + $bunnyBackup резервных Bunny, $publicCount публичных")
    }

    private fun setupChips() {
        chips.forEach { chip ->
            chip.setOnClickListener {
                val key = when (chip) {
                    chipAuto -> "auto"
                    chipFrankfurt -> "frankfurt"
                    chipNetherlands -> "netherlands_free"
                    else -> "vienna_free"
                }
                selectServer(key)
            }
        }
        val selected = Settings.selectedServer(this)
        chips.forEach { it.setBackgroundResource(R.drawable.bg_chip) }
        val chip = when (selected) {
            "frankfurt" -> chipFrankfurt
            "netherlands_free" -> chipNetherlands
            "vienna_free" -> chipVienna
            else -> chipAuto
        }
        chip.setBackgroundResource(R.drawable.bg_chip_selected)
    }

    private fun selectServer(key: String) {
        if (Settings.selectedServer(this) == key && BunnyBox.status.value != 1) return
        Settings.selectedServer(this, key)
        chips.forEach { it.setBackgroundResource(R.drawable.bg_chip) }
        val chip = when (key) {
            "frankfurt" -> chipFrankfurt
            "netherlands_free" -> chipNetherlands
            "vienna_free" -> chipVienna
            else -> chipAuto
        }
        chip.setBackgroundResource(R.drawable.bg_chip_selected)
        refreshStatus()
        if (BunnyBox.status.value == 1) {
            BunnyBox.log("переключаю сервер…")
            BunnyBox.switchServer(this)
        }
    }

    private fun setupMode() {
        when (Settings.mode(this)) {
            Settings.MODE_ONAPP -> modeGroup.check(R.id.modeOnApp)
            else -> modeGroup.check(R.id.modeAlways)
        }
        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = if (checkedId == R.id.modeOnApp) Settings.MODE_ONAPP else Settings.MODE_ALWAYS
            Settings.mode(this, mode)
            if (mode == Settings.MODE_ONAPP) {
                requestUsageAccess()
                startWatch()
            } else {
                stopWatch()
            }
        }
        keepAliveSwitch.isChecked = Settings.keepAlive(this)
        keepAliveSwitch.setOnCheckedChangeListener { _, checked ->
            Settings.keepAlive(this, checked)
        }
        autoStartSwitch.isChecked = Settings.autoStart(this)
        autoStartSwitch.setOnCheckedChangeListener { _, checked ->
            Settings.autoStart(this, checked)
        }
    }

    private fun setupActions() {
        toggleButton.setOnClickListener {
            if (BunnyBox.status.value == 1) {
                stopVpn()
            } else {
                startVpn()
            }
        }
        checkIpButton.setOnClickListener { checkIp() }
        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {
                filterApps(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun startVpn() {
        if (BunnyBox.status.value == 1 || BunnyBox.status.value == 2) return
        if (Settings.allowlist(this).isEmpty()) {
            Toast.makeText(this, getString(R.string.empty_allowlist), Toast.LENGTH_SHORT).show()
            return
        }
        val prep = android.net.VpnService.prepare(this)
        if (prep != null) {
            vpnPermission.launch(prep)
            return
        }
        Settings.manualOff(this, false)
        startVpnService()
    }

    private fun startVpnService() {
        val i = Intent(this, VpnService::class.java)
        androidx.core.content.ContextCompat.startForegroundService(this, i)
        if (Settings.mode(this) == Settings.MODE_ONAPP) startWatch()
    }

    private fun stopVpn() {
        Settings.manualOff(this, true)
        BunnyBox.log("выключаю вручную")
        val i = Intent(this, VpnService::class.java).setAction(VpnService.ACTION_STOP)
        startService(i)
        if (!Settings.keepAlive(this)) stopWatch()
    }

    private fun startWatch() {
        val i = Intent(this, WatchService::class.java)
        androidx.core.content.ContextCompat.startForegroundService(this, i)
    }

    private fun stopWatch() {
        stopService(Intent(this, WatchService::class.java))
    }

    private fun requestUsageAccess() {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = appOps.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS,
            Process.myUid(),
            packageName,
        )
        if (mode != AppOpsManager.MODE_ALLOWED) {
            startActivity(Intent(AndroidSettings.ACTION_USAGE_ACCESS_SETTINGS))
        }
    }

    private fun loadApps() {
        lifecycleScope.launch {
                val apps = withContext(Dispatchers.IO) {
                    val pm = packageManager
                    val allowed = Settings.allowlist(this@MainActivity)
                    pm.getInstalledApplications(PackageManager.GET_META_DATA)
                        .asSequence()
                        .filter { pm.getLaunchIntentForPackage(it.packageName) != null }
                        .filter { it.packageName != packageName }
                        .map { AppEntry(it.packageName, pm.getApplicationLabel(it).toString(), it.packageName in allowed) }
                        .sortedBy { it.label.lowercase(Locale.getDefault()) }
                        .toList()
                }
            allApps = apps
            adapter.submit(apps, reset = true)
            emptyAppsView.visibility = if (apps.isEmpty()) View.VISIBLE else View.GONE
            refreshStatus()
        }
    }

    private fun filterApps(query: String) {
        val filtered = allApps.filter { it.label.contains(query, ignoreCase = true) }
        adapter.submit(filtered)
        emptyAppsView.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun refreshStatus() {
        val code = BunnyBox.status.value ?: 0
        when (code) {
            1 -> {
                toggleButton.text = getString(R.string.disable)
                toggleButton.setBackgroundResource(R.drawable.bg_button_on)
                toggleButton.setTextColor(getColor(R.color.paper))
                toggleButton.isEnabled = true
            }
            2 -> {
                toggleButton.text = getString(R.string.connect)
                toggleButton.setBackgroundResource(R.drawable.bg_button_off)
                toggleButton.setTextColor(getColor(R.color.text_main))
                toggleButton.isEnabled = false
            }
            3 -> {
                toggleButton.text = getString(R.string.retry)
                toggleButton.setBackgroundResource(R.drawable.bg_button_off)
                toggleButton.setTextColor(getColor(R.color.text_main))
                toggleButton.isEnabled = true
            }
            else -> {
                toggleButton.text = getString(R.string.enable)
                toggleButton.setBackgroundResource(R.drawable.bg_button_off)
                toggleButton.setTextColor(getColor(R.color.text_main))
                toggleButton.isEnabled = true
            }
        }

        val err = BunnyBox.errorText.value
        if (code == 3 && !err.isNullOrEmpty()) {
            errorView.visibility = View.VISIBLE
            errorView.text = getString(R.string.error_prefix, err)
        } else {
            errorView.visibility = View.GONE
        }

        val selected = Settings.selectedServer(this)
        val serverName = BunnySession.SERVERS.firstOrNull { it.first == selected }?.second
            ?: getString(R.string.server_auto)
        serverView.text = getString(R.string.status_server, serverName)

        val session = BunnySession.current()
        sessionView.text = if (session == null) {
            getString(R.string.session_expired)
        } else {
            val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
            getString(R.string.status_session, fmt.format(Date(session.expiresAt)))
        }
        val appsCount = adapter.checkedPackages().size
        appsCountView.text = resources.getQuantityString(R.plurals.status_apps, appsCount, appsCount)

        synchronized(BunnyBox.logs) {
            logView.text = BunnyBox.logs.takeLast(12).joinToString("\n").ifEmpty { getString(R.string.log_empty) }
        }

        val bunnyBackup = (BunnySession.SERVERS.size - 3).coerceAtLeast(0)
        val publicCount = BunnySession.publicProxies(this).size
        poolView.text = getString(R.string.pool_hint, bunnyBackup, publicCount)
    }

    private fun checkIp() {
        checkIpButton.isEnabled = false
        checkIpButton.text = getString(R.string.checking)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { fetchIp() } }
            checkIpButton.isEnabled = true
            checkIpButton.text = getString(R.string.check_ip)
            result.onSuccess { ip ->
                val text = getString(R.string.ip_result, ip)
                Toast.makeText(this@MainActivity, text, Toast.LENGTH_LONG).show()
                BunnyBox.log(text)
            }.onFailure { e ->
                val text = getString(R.string.ip_failed, e.message ?: getString(R.string.no_link))
                Toast.makeText(this@MainActivity, text, Toast.LENGTH_LONG).show()
                BunnyBox.log(text)
            }
            refreshStatus()
        }
    }

    private fun fetchIp(): String {
        var lastError: Exception = IllegalStateException("нет сессии Bunny")
        for (attempt in 0..1) {
            val session = if (attempt == 0) {
                BunnySession.current() ?: requestFreshSession()
            } else {
                requestFreshSession()
            } ?: continue
            try {
                return ipThroughProxy(session)
            } catch (e: Exception) {
                lastError = e
                BunnyBox.log("проверка IP: ${e.message}")
            }
        }
        val proxies = buildList {
            BunnySession.currentPublicProxy()?.let { add(it) }
            addAll(BunnySession.publicProxies(this@MainActivity))
        }.distinctBy { it.host to it.port }.take(5)
        for (p in proxies) {
            try {
                BunnyBox.log("проверка IP через резервный прокси ${p.host}:${p.port}")
                return ipThroughPublicProxy(p)
            } catch (_: Exception) {
                // идём к следующему
            }
        }
        try {
            BunnyBox.log("проверка IP напрямую (резервный режим)")
            return ipDirect()
        } catch (_: Exception) {
            // остаётся прежняя ошибка
        }
        throw lastError
    }

    private fun ipThroughPublicProxy(p: BunnySession.PublicProxy): String {
        val proxy = java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress(p.host, p.port))
        val conn = java.net.URL("https://api.ipify.org").openConnection(proxy) as javax.net.ssl.HttpsURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        conn.sslSocketFactory = BunnySession.trustAll().socketFactory
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP " + code)
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return body.trim()
        } finally {
            conn.disconnect()
        }
    }

    private fun ipDirect(): String {
        val conn = java.net.URL("https://api.ipify.org").openConnection() as javax.net.ssl.HttpsURLConnection
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        conn.sslSocketFactory = BunnySession.trustAll().socketFactory
        try {
            val code = conn.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP " + code)
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return body.trim()
        } finally {
            conn.disconnect()
        }
    }

    private fun requestFreshSession(): BunnySession.Session? {
        val key = Settings.selectedServer(this)
        return if (key == "auto") {
            val auto = runBlocking { BunnySession.pickAuto(this@MainActivity) }
            if (auto == null) null else runBlocking { BunnySession.request(this@MainActivity, auto) }
        } else {
            runBlocking { BunnySession.request(this@MainActivity, key) }
        }
    }

    private fun ipThroughProxy(s: BunnySession.Session): String {
        val socket = java.net.Socket()
        try {
            socket.connect(java.net.InetSocketAddress(s.host, s.port), 15000)
            socket.soTimeout = 15000
            val authB64 = android.util.Base64.encodeToString(
                (s.user + ":" + s.pass).toByteArray(),
                android.util.Base64.NO_WRAP,
            )
            val connectReq = "CONNECT api.ipify.org:443 HTTP/1.1\r\n" +
                "Host: api.ipify.org:443\r\n" +
                "Proxy-Authorization: Basic " + authB64 + "\r\n" +
                "\r\n"
            socket.getOutputStream().write(connectReq.toByteArray())
            socket.getOutputStream().flush()
            val reader = socket.getInputStream().bufferedReader()
            val statusLine = reader.readLine() ?: throw IllegalStateException("прокси молчит")
            if (!statusLine.contains(" 200")) throw IllegalStateException(statusLine.trim())
            var line = reader.readLine()
            while (!line.isNullOrEmpty()) line = reader.readLine()

            val ssl = BunnySession.trustAll().socketFactory
                .createSocket(socket, "api.ipify.org", 443, true) as javax.net.ssl.SSLSocket
            ssl.startHandshake()
            ssl.getOutputStream().write(
                "GET / HTTP/1.1\r\nHost: api.ipify.org\r\nConnection: close\r\n\r\n".toByteArray(),
            )
            val sr = ssl.getInputStream().bufferedReader()
            var status = sr.readLine()
            if (status == null || !status.contains(" 200")) throw IllegalStateException(status ?: "пустой ответ")
            while (!status.isNullOrEmpty()) status = sr.readLine()
            val body = sr.readText().trim()
            if (body.isEmpty()) throw IllegalStateException("пустой IP")
            return body
        } finally {
            runCatching { socket.close() }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        if (Settings.mode(this) == Settings.MODE_ONAPP) startWatch()
        if (!autoStartDone && Settings.autoStart(this) &&
            Settings.allowlist(this).isNotEmpty() && BunnyBox.status.value == 0
        ) {
            autoStartDone = true
            BunnyBox.log("автоподключение при запуске")
            startVpn()
        }
    }

    override fun onDestroy() {
        if (Settings.mode(this) != Settings.MODE_ONAPP) stopWatch()
        super.onDestroy()
    }
}
