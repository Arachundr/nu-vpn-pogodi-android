package com.bunnygate.vpn

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.lifecycle.MutableLiveData
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object BunnyBox {
    private const val TAG = "BunnyGate"

    val status = MutableLiveData(0)      // 0 выкл, 2 подключаюсь, 1 включён, 3 ошибка
    val logTick = MutableLiveData(0)
    val errorText = MutableLiveData("")
    val logs = mutableListOf<String>()

    @Volatile
    var fileDescriptor: ParcelFileDescriptor? = null

    @Volatile
    var commandServer: CommandServer? = null

    @Volatile
    private var lastConfig: String = ""

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var lastNetworkAt = 0L

    @Volatile
    private var fails = 0

    private var refreshJob: Job? = null

    @Volatile
    private var startJob: Job? = null

    @Volatile
    private var logClient: io.nekohasekai.libbox.CommandClient? = null

    @Volatile
    private var lastTickAt = 0L

    // Все обращения к libbox идут строго по очереди: включение и выключение не могут пересечься.
    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bunnybox-io").apply { isDaemon = true }
    }
    private val scope = CoroutineScope(executor.asCoroutineDispatcher() + SupervisorJob())

    val isOn: Boolean
        get() = status.value == 1 && commandServer != null

    private fun startLogClient() {
        if (logClient != null) return
        val options = io.nekohasekai.libbox.CommandClientOptions()
        options.addCommand(Libbox.CommandLog)
        val handler = object : io.nekohasekai.libbox.CommandClientHandler {
            override fun clearLogs() {}
            override fun connected() {}
            override fun disconnected(reason: String?) {
                log("[sb] отключён")
                logClient = null
            }
            override fun initializeClashMode(mode: io.nekohasekai.libbox.StringIterator, currentMode: String) {}
            override fun setDefaultLogLevel(level: Int) {}
            override fun updateClashMode(mode: String?) {}
            override fun writeConnectionEvents(events: io.nekohasekai.libbox.ConnectionEvents?) {}
            override fun writeGroups(groups: io.nekohasekai.libbox.OutboundGroupIterator?) {}
            override fun writeLogs(it: io.nekohasekai.libbox.LogIterator?) {
                if (it == null) return
                while (it.hasNext()) {
                    val entry = it.next()
                    log("[sb] " + entry.message)
                }
            }
            override fun writeOutbounds(outbounds: io.nekohasekai.libbox.OutboundGroupItemIterator?) {}
            override fun writeStatus(status: io.nekohasekai.libbox.StatusMessage?) {}
        }
        logClient = runCatching { Libbox.newCommandClient(handler, options) }.getOrNull()
        runCatching { logClient?.connect() }.onFailure { log("лог-клиент: ${it.message}") }
    }

    private fun overrideOptions(context: Context?): OverrideOptions {
        val allow = context?.let { Settings.allowlist(it) } ?: emptySet()
        return OverrideOptions().apply {
            if (allow.isNotEmpty()) includePackage = StringIterator(allow.toList())
        }
    }

    fun log(raw: String) {
        val line = raw.replace(Regex("\u001B\\[[0-9;]*[A-Za-z]"), "")
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        Log.d(TAG, "$stamp $line")
        synchronized(logs) {
            logs.add("$stamp $line")
            while (logs.size > 100) logs.removeAt(0)
        }
        if (System.currentTimeMillis() - lastTickAt >= 250) {
            lastTickAt = System.currentTimeMillis()
            logTick.postValue((logTick.value ?: 0) + 1)
        }
    }

    fun fail(message: String) {
        log("ошибка: $message")
        errorText.postValue(message)
        status.postValue(3)
    }

    /** Полное выключение. Сервис sing-box останавливается, сам CommandServer живёт до конца процесса. */
    fun stop(context: Context? = null) {
        fails = 0
        runCatching { startJob?.cancel() }
        startJob = null
        (context ?: appContext)?.let { Settings.running(it, false) }
        refreshJob?.cancel()
        refreshJob = null
        status.postValue(0)
        errorText.postValue("")
        val server = commandServer
        val client = logClient
        logClient = null
        scope.launch {
            runCatching { client?.disconnect() }
            runCatching { server?.closeService() }
            runCatching { fileDescriptor?.close() }
            fileDescriptor = null
            log("VPN выключен")
        }
    }

    /** Запуск туннеля. Повторный вызов при уже работающем туннеле игнорируется. */
    fun start(service: VpnService, configJson: String) {
        if (Settings.allowlist(service).isEmpty()) {
            fail("сначала отметьте приложения в списке")
            return
        }
        if (status.value == 1) {
            log("туннель уже работает")
            return
        }
        appContext = service.applicationContext
        fails = 0
        val app = service.applicationContext
        lastConfig = configJson
        status.postValue(2)
        errorText.postValue("")
        startJob = scope.launch {
            try {
            runCatching { Libbox.checkConfig(configJson) }.onFailure {
                fail(it.message ?: it.javaClass.simpleName)
                return@launch
            }
            var server = commandServer
            if (server == null) {
                server = runCatching {
                    CommandServer(CommandServerHandlerImpl(), service as PlatformInterface).also { it.start() }
                }.getOrElse {
                    fail("движок не стартовал: ${it.message}")
                    return@launch
                }
                commandServer = server
            }
            runCatching {
                server.startOrReloadService(configJson, overrideOptions(app))
            }.onFailure {
                fail(it.message ?: it.javaClass.simpleName)
                runCatching { server.closeService() }
                runCatching { server.close() }
                commandServer = null
                return@launch
            }
            Settings.running(app, true)
            status.postValue(1)
            log("VPN запущен")
            startLogClient()
            startRefreshLoop(app)
            } finally {
                startJob = null
            }
        }
    }

    fun cancelStart() {
        runCatching { startJob?.cancel() }
        startJob = null
        if (status.value == 2) {
            status.postValue(0)
            log("запуск отменён")
        }
    }

    /** Переключение сервера на лету: пересобирает конфиг и перезапускает сервис без участия пользователя. */
    fun switchServer(context: Context) {
        val app = context.applicationContext
        appContext = app
        scope.launch {
            val config = BunnySession.buildConfigForStart(app)
            if (config == null) {
                fail("нет доступных серверов")
                return@launch
            }
            val server = commandServer
            if (server == null) {
                lastConfig = config
                log("сервер выбран, туннель поднимется при включении")
                return@launch
            }
            status.postValue(2)
            lastConfig = config
            runCatching { server.startOrReloadService(config, overrideOptions(app)) }
                .onFailure {
                    fail("переключение не удалось: ${it.message}")
                    return@launch
                }
            errorText.postValue("")
            status.postValue(1)
            log("сервер переключён")
        }
    }

    fun onNetworkChanged(context: Context) {
        if (status.value != 1) return
        val now = System.currentTimeMillis()
        if (now - lastNetworkAt < 12000) return
        lastNetworkAt = now
        log("сеть сменилась, переподключаюсь")
        scope.launch {
            val config = BunnySession.buildConfigForStart(context.applicationContext)
            if (config != null) {
                lastConfig = config
                runCatching { commandServer?.startOrReloadService(config, overrideOptions(context)) }
                    .onFailure { log("переподключение: ${it.message}") }
                fails = 0
                log("переподключено")
            } else {
                log("после смены сети живых серверов нет")
            }
        }
    }

    fun startRefreshLoop(context: Context) {
        refreshJob?.cancel()
        val app = context.applicationContext
        refreshJob = CoroutineScope(executor.asCoroutineDispatcher() + SupervisorJob()).launch {
            while (isActive) {
                delay(20_000)
                if (status.value != 1) continue
                val s = BunnySession.current()
                if (s != null && BunnySession.probeAlive(s)) {
                    fails = 0
                    if (BunnySession.refreshIfNeeded(app)) {
                        val session = BunnySession.current() ?: continue
                        val newConfig = BunnySession.buildConfig(session)
                        if (newConfig == lastConfig) continue
                        lastConfig = newConfig
                        runCatching {
                            commandServer?.startOrReloadService(newConfig, overrideOptions(app))
                        }.onFailure { log("обновление сессии: ${it.message}") }
                        log("сессия обновлена")
                    }
                } else {
                    fails++
                    log("туннель не отвечает: попытка $fails")
                    val config = BunnySession.buildConfigForStart(app)
                    if (config != null) {
                        fails = 0
                        lastConfig = config
                        runCatching {
                            commandServer?.startOrReloadService(config, overrideOptions(app))
                        }.onFailure { log("переподключение: ${it.message}") }
                        log("переподключился")
                    } else if (fails >= 2) {
                        if (Settings.killSwitch(app)) engageBlock(app) else log("туннель потерян")
                    }
                    if (fails >= 2) fail("туннель потерян")
                }
            }
        }
    }

    private fun engageBlock(context: Context) {
        runCatching {
            commandServer?.startOrReloadService(BunnySession.blockConfig(), overrideOptions(context))
        }
        log("интернет заблокирован до восстановления (стоп-кран)")
    }

    fun restart(context: Context? = null) {
        if (context != null) appContext = context.applicationContext
        val app = appContext ?: return
        val server = commandServer ?: return
        scope.launch {
            runCatching { server.startOrReloadService(lastConfig, overrideOptions(app)) }
                .onFailure { fail("перезапуск: ${it.message}") }
            log("перезапуск")
        }
    }
}
