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
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.res.ResourcesCompat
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
    private lateinit var keepAliveSwitch: SwitchCompat
    private lateinit var killSwitchSwitch: SwitchCompat
    private lateinit var autoStartSwitch: SwitchCompat
    private lateinit var checkIpButton: Button
    private lateinit var errorView: TextView
    private lateinit var poolView: TextView
    private lateinit var serverList: LinearLayout
    private lateinit var refreshServersButton: Button
    private lateinit var catalogTimeView: TextView
    private lateinit var aboutSignature: TextView
    private lateinit var aboutDetails: TextView
    private lateinit var mascotView: BunnyWolfMascot

    private lateinit var vpnPermission: androidx.activity.result.ActivityResultLauncher<Intent>

    private lateinit var adapter: AppAdapter
    private var allApps: List<AppEntry> = emptyList()
    private var serverNodes: List<Catalog.Node> = emptyList()
    private var autoStartDone = false
    // раскрыт ли список серверов (сбрасывается при перезапуске)
    private var serversExpanded = false
    // когда последний раз мерили пинг (0 — ещё не мерили)
    private var pingAt = 0L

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
        killSwitchSwitch = findViewById(R.id.killSwitch)
        autoStartSwitch = findViewById(R.id.autoStartSwitch)
        checkIpButton = findViewById(R.id.checkIpButton)
        errorView = findViewById(R.id.errorView)
        poolView = findViewById(R.id.poolView)
        serverList = findViewById(R.id.serverList)
        refreshServersButton = findViewById(R.id.refreshServersButton)
        catalogTimeView = findViewById(R.id.catalogTimeView)
        aboutSignature = findViewById(R.id.aboutSignature)
        aboutDetails = findViewById(R.id.aboutDetails)
        mascotView = findViewById(R.id.mascot)
        aboutSignature.setOnClickListener {
            aboutDetails.visibility = if (aboutDetails.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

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

        setupServers()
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

    private fun setupServers() {
        refreshServersButton.setOnClickListener { loadServers(force = true) }
        serverNodes = Catalog.cached(this)
        renderServers()
        updateCatalogTime()
        loadServers(force = false)
    }

    private fun renderServers() {
        serverList.removeAllViews()
        val selected = Settings.selectedServer(this)
        val density = resources.displayMetrics.density
        fun addRow(id: String, name: String, current: Boolean, dead: Boolean = false, ping: String? = null) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(
                    (12 * density).toInt(), (13 * density).toInt(),
                    (12 * density).toInt(), (13 * density).toInt(),
                )
                setBackgroundResource(if (current) R.drawable.bg_chip_selected else R.drawable.bg_chip)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (4 * density).toInt() }
                setOnClickListener { selectServer(id) }
            }
            val nameView = TextView(this).apply {
                text = if (current) getString(R.string.server_current, name) else name
                setTextColor(getColor(if (dead) R.color.text_dim else R.color.ink))
                textSize = 15.5f
                typeface = ResourcesCompat.getFont(this@MainActivity, R.font.nunito_semibold)
                letterSpacing = 0.02f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f,
                )
            }
            row.addView(nameView)
            if (ping != null) {
                val pingView = TextView(this).apply {
                    text = ping
                    setTextColor(getColor(R.color.live))
                    textSize = 15.5f
                    typeface = ResourcesCompat.getFont(this@MainActivity, R.font.nunito_bold)
                    maxLines = 1
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginStart = (8 * density).toInt() }
                }
                row.addView(pingView)
            }
            serverList.addView(row)
        }
        addRow("auto", getString(R.string.server_auto_row), selected == "auto")
        // строки = места; в свёрнутом виде топ-3 + текущее место
        val places = Catalog.locations(Catalog.dedup(Catalog.selectable(serverNodes)))
        val shown = if (serversExpanded) {
            places
        } else {
            val top = places.take(3)
            val current = places.firstOrNull { it.id == selected || it.key == selected }
            if (current != null && top.none { it.id == current.id }) top + current else top
        }
        for (n in shown) {
            val ping = when {
                !n.alive -> getString(if (n.trafficDead) R.string.ping_dead_traffic else R.string.ping_dead)
                n.measuredMs != null -> getString(R.string.ping_ms, n.measuredMs)
                n.pingMs != null -> getString(R.string.ping_approx, n.pingMs)
                else -> getString(R.string.ping_none)
            }
            addRow(
                n.id,
                "${n.groupName} · ${n.shortName}",
                selected == n.id || selected == n.key,
                dead = !n.alive,
                ping = ping,
            )
        }
        // переключатель показываем только если есть что скрывать
        if (places.size > 3) {
            val toggle = TextView(this).apply {
                text = if (serversExpanded) {
                    getString(R.string.servers_collapse)
                } else {
                    getString(R.string.servers_show_all, places.size)
                }
                setTextColor(getColor(R.color.sea))
                textSize = 13f
                typeface = ResourcesCompat.getFont(this@MainActivity, R.font.nunito_semibold)
                letterSpacing = 0.02f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = android.view.Gravity.CENTER
                setPadding(
                    (12 * density).toInt(), (10 * density).toInt(),
                    (12 * density).toInt(), (10 * density).toInt(),
                )
                setBackgroundResource(R.drawable.bg_chip)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = (4 * density).toInt() }
                setOnClickListener {
                    serversExpanded = !serversExpanded
                    renderServers()
                }
            }
            serverList.addView(toggle)
        }
    }

    private fun selectServer(id: String) {
        if (Settings.selectedServer(this) == id && BunnyBox.status.value != 1) return
        Settings.selectedServer(this, id)
        renderServers()
        refreshStatus()
        if (BunnyBox.status.value == 1) {
            BunnyBox.log("переключаю сервер…")
            BunnyBox.switchServer(this)
        }
    }

    private fun loadServers(force: Boolean) {
        if (force) {
            refreshServersButton.isEnabled = false
            refreshServersButton.text = getString(R.string.refreshing)
        }
        lifecycleScope.launch {
            val before = Catalog.lastUpdatedAt(this@MainActivity)
            val nodes = withContext(Dispatchers.IO) { Catalog.load(this@MainActivity, force) }
            serverNodes = nodes
            renderServers()
            updateCatalogTime()
            refreshStatus()
            // пинг мерим в фоне и перерисовываем один раз после замера
            val base = withContext(Dispatchers.IO) { Catalog.dedup(Catalog.selectable(nodes)) }
            val pings = withContext(Dispatchers.IO) { Pinger.measure(base) }
            serverNodes = applyPings(nodes, base, pings)
            pingAt = System.currentTimeMillis()
            renderServers()
            updateCatalogTime()
            refreshStatus()
            if (force) {
                refreshServersButton.isEnabled = true
                refreshServersButton.text = getString(R.string.refresh_servers)
                val places = Catalog.locations(Catalog.dedup(Catalog.selectable(serverNodes)))
                val updated = Catalog.lastUpdatedAt(this@MainActivity) > before
                val msg = if (updated) {
                    getString(R.string.catalog_refreshed_places, places.size, places.count { it.alive })
                } else {
                    getString(R.string.catalog_refresh_failed)
                }
                Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                BunnyBox.log(msg)
            }
        }
    }

    private fun applyPings(
        nodes: List<Catalog.Node>,
        base: List<Catalog.Node>,
        pings: Map<String, Pinger.Ping>,
    ): List<Catalog.Node> {
        val byAddr = HashMap<String, Pinger.Ping>()
        for (n in base) {
            val p = pings[n.id] ?: continue
            byAddr["${n.host}:${n.port}"] = p
        }
        return nodes.map { n ->
            val p = byAddr["${n.host}:${n.port}"]
            if (p != null) n.copy(measuredMs = p.ms, alive = p.alive, trafficDead = !p.alive && p.trafficFail) else n
        }
    }

    private fun updateCatalogTime() {
        val at = Catalog.lastUpdatedAt(this)
        val fmt = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault())
        val base = if (at > 0) {
            getString(R.string.catalog_updated, fmt.format(Date(at)))
        } else {
            getString(R.string.catalog_never)
        }
        catalogTimeView.text = if (pingAt > 0) {
            base + " · " + getString(R.string.ping_checked, fmt.format(Date(pingAt)))
        } else {
            base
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
        killSwitchSwitch.isChecked = Settings.killSwitch(this)
        killSwitchSwitch.setOnCheckedChangeListener { _, checked ->
            Settings.killSwitch(this, checked)
        }
        autoStartSwitch.isChecked = Settings.autoStart(this)
        autoStartSwitch.setOnCheckedChangeListener { _, checked ->
            Settings.autoStart(this, checked)
        }
    }

    private fun setupActions() {
        toggleButton.setOnClickListener {
            when (BunnyBox.status.value) {
                2 -> {
                    BunnyBox.log("отменяю запуск")
                    startService(Intent(this, VpnService::class.java).setAction(VpnService.ACTION_CANCEL))
                }
                1 -> stopVpn()
                else -> startVpn()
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
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName,
            )
        } else {
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName,
            )
        }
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
        mascotView.setState(code)
        when (code) {
            1 -> {
                toggleButton.text = getString(R.string.disable)
                toggleButton.setBackgroundResource(R.drawable.bg_button_on)
                toggleButton.setTextColor(getColor(R.color.card))
                toggleButton.isEnabled = true
            }
            2 -> {
                toggleButton.text = getString(R.string.cancel_connect)
                toggleButton.setBackgroundResource(R.drawable.bg_button_off)
                toggleButton.setTextColor(getColor(R.color.text_main))
                toggleButton.isEnabled = true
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
        val active = BunnySession.activeNode()
        val activeLabel = active?.let { "${it.groupName} · ${it.shortName}" }
        val selectedLabel = serverNodes.firstOrNull { it.id == selected || it.key == selected }
            ?.let { "${it.groupName} · ${it.shortName}" } ?: selected
        val serverName = if (code == 1) {
            when {
                active != null && selected == "auto" -> getString(R.string.server_auto_to, activeLabel)
                active != null -> {
                    val host = BunnySession.current()?.host ?: active.host
                    if (host.isNotEmpty()) getString(R.string.server_manual, activeLabel, host) else activeLabel.orEmpty()
                }
                selected == "auto" -> getString(R.string.server_auto)
                else -> selectedLabel
            }
        } else {
            if (selected == "auto") getString(R.string.server_auto) else selectedLabel
        }
        serverView.text = getString(R.string.status_server, serverName)

        val session = BunnySession.current()
        sessionView.text = when {
            code == 2 -> getString(R.string.session_connecting)
            code == 1 && session != null -> {
                val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
                getString(R.string.status_session, fmt.format(Date(session.expiresAt)))
            }
            else -> getString(R.string.session_expired)
        }
        val appsCount = adapter.checkedPackages().size
        appsCountView.text = resources.getQuantityString(R.plurals.status_apps, appsCount, appsCount)

        synchronized(BunnyBox.logs) {
            logView.text = BunnyBox.logs.takeLast(12).joinToString("\n").ifEmpty { getString(R.string.log_empty) }
        }

        val places = Catalog.locations(Catalog.dedup(Catalog.selectable(serverNodes)))
        val publicCount = BunnySession.publicProxies(this).size
        poolView.text = getString(R.string.pool_hint, places.count { it.alive }, publicCount)
    }

    private fun checkIp() {
        checkIpButton.isEnabled = false
        checkIpButton.text = getString(R.string.checking)
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { fetchIp() } }
            checkIpButton.isEnabled = true
            checkIpButton.text = getString(R.string.check_ip)
            result.onSuccess { res ->
                val text = if (res.direct) {
                    getString(R.string.ip_result_direct, res.ip).also {
                        BunnyBox.log("проверка IP: туннель не участвует, показан настоящий IP")
                    }
                } else {
                    getString(R.string.ip_result, res.ip)
                }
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

    data class IpResult(val ip: String, val direct: Boolean)

    private fun fetchIp(): IpResult {
        var lastError: Exception = IllegalStateException("нет сессии Bunny")
        for (attempt in 0..1) {
            val session = if (attempt == 0) {
                BunnySession.current() ?: requestFreshSession()
            } else {
                requestFreshSession()
            } ?: continue
            try {
                return IpResult(ipThroughProxy(session), false)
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
                return IpResult(ipThroughPublicProxy(p), false)
            } catch (_: Exception) {
                // идём к следующему
            }
        }
        try {
            BunnyBox.log("проверка IP напрямую (резервный режим)")
            return IpResult(ipDirect(), true)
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
        val selected = Settings.selectedServer(this)
        val node = Catalog.cached(this).firstOrNull { it.id == selected }
        if (node != null && node.source != "bunny") return null
        val key = node?.key ?: selected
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

            val factory = javax.net.ssl.SSLContext.getDefault().socketFactory
            val ssl = factory.createSocket(socket, "api.ipify.org", 443, true) as javax.net.ssl.SSLSocket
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
