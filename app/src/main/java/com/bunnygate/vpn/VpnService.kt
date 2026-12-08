package com.bunnygate.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.ExchangeContext
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState

class VpnService : android.net.VpnService(), PlatformInterface {

    companion object {
        private const val TAG = "BunnyGate"
        private const val CHANNEL = "bunnygate"
        private const val NOTIF_ID = 1
        const val ACTION_STOP = "com.bunnygate.vpn.STOP"
        const val ACTION_RESTART = "com.bunnygate.vpn.RESTART"
        const val ACTION_CANCEL = "com.bunnygate.vpn.CANCEL"
    }

    private var netCallback: android.net.ConnectivityManager.NetworkCallback? = null

    override fun onCreate() {
        super.onCreate()
        val cm = getSystemService(android.net.ConnectivityManager::class.java)
        val cb = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                BunnyBox.onNetworkChanged(this@VpnService)
            }

            override fun onLost(network: android.net.Network) {
                BunnyBox.onNetworkChanged(this@VpnService)
            }
        }
        netCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                BunnyBox.stop(this)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CANCEL -> {
                BunnyBox.cancelStart()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        val started = runCatching { startForeground(NOTIF_ID, buildNotification()) }.isSuccess
        if (!started) {
            BunnyBox.fail("система не разрешила запустить службу")
            stopSelf()
            return START_NOT_STICKY
        }
        if (Settings.allowlist(this).isEmpty()) {
            BunnyBox.fail("сначала отметьте приложения в списке")
            stopSelf()
            return START_NOT_STICKY
        }
        if (BunnyBox.status.value == 1) return START_STICKY
        CoroutineScope(Dispatchers.IO).launch {
            val config = runCatching { BunnySession.buildConfigForStart(this@VpnService) }
                .getOrElse { e ->
                    BunnyBox.fail(e.message ?: e.javaClass.simpleName)
                    null
                }
            if (config == null) {
                if (BunnyBox.errorText.value.isNullOrEmpty()) BunnyBox.fail("не удалось получить сессию Bunny")
                stopSelf()
            } else {
                runCatching { BunnyBox.start(this@VpnService, config) }
                    .onFailure { BunnyBox.fail(it.message ?: it.javaClass.simpleName) }
            }
        }
        return START_STICKY
    }

    private fun buildNotification(): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW),
            )
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(getString(R.string.notif_vpn_title))
            .setContentText(getString(R.string.notif_vpn_text))
            .setSmallIcon(R.drawable.ic_check)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        runCatching {
            netCallback?.let { getSystemService(android.net.ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        }
        netCallback = null
        BunnyBox.stop(this)
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onRevoke() {
        BunnyBox.stop(this)
        stopSelf()
        super.onRevoke()
    }

    override fun autoDetectInterfaceControl(fd: Int) {
        if (!protect(fd)) Log.e(TAG, "protect(fd) не сработал")
    }

    override fun openTun(options: TunOptions): Int {
        if (prepare(this) != null) {
            Log.e(TAG, "нет разрешения VPN")
            BunnyBox.fail("нет разрешения VPN")
            return -1
        }
        val builder = Builder()
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addRoute("::", 0)
            .setMtu(options.mtu)
            .setSession("Ну, ВПН, погоди!")
        runCatching {
            val dnsIter = options.dnsServerAddress
            val dnsList = mutableListOf<String>()
            while (dnsIter.hasNext()) dnsList.add(dnsIter.next())
            if (dnsList.isEmpty()) dnsList.add("8.8.8.8")
            for (dns in dnsList) builder.addDnsServer(dns)
        }
        runCatching {
            val include = options.includePackage
            while (include.hasNext()) {
                val pkg = include.next()
                runCatching { builder.addAllowedApplication(pkg) }
                    .onFailure { Log.e(TAG, "addAllowedApplication $pkg", it) }
            }
        }
        builder.allowBypass()
        val pfd = runCatching { builder.establish() }.getOrNull()
        if (pfd == null) {
            Log.e(TAG, "establish вернул null")
            BunnyBox.fail("не удалось создать туннель")
            return -1
        }
        runCatching { setUnderlyingNetworks(null) }
        runCatching { registerMyInterface("tun0") }
        BunnyBox.fileDescriptor = pfd
        return pfd.fd
    }

    override fun usePlatformAutoDetectInterfaceControl(): Boolean = true
    override fun usePlatformBridge(): Boolean = false
    override fun usePlatformShell(): Boolean = false
    override fun underNetworkExtension(): Boolean = false
    override fun includeAllNetworks(): Boolean = false
    override fun clearDNSCache() {}
    override fun registerMyInterface(name: String?) {}
    override fun checkPlatformShell() {}
    override fun readSystemSSHHostKey(): String = ""
    override fun lookupSFTPServer(): String = ""
    override fun tailscaleHostname(): String = ""
    override fun readWIFIState(): WIFIState = WIFIState("", "")
    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener?) {
        netCallback = null
    }
    override fun startNeighborMonitor(listener: NeighborUpdateListener?) {}
    override fun closeNeighborMonitor(listener: NeighborUpdateListener?) {}
    override fun createBridge(options: BridgeOptions?): BridgeSession =
        throw UnsupportedOperationException("bridge")
    override fun openShellSession(
        user: PlatformUser?,
        command: String?,
        environ: StringIterator?,
        term: String?,
        rows: Int,
        cols: Int,
    ): ShellSession = throw UnsupportedOperationException("shell")

    override fun lookupUser(username: String?): PlatformUser =
        throw UnsupportedOperationException("user")

    override fun getInterfaces(): NetworkInterfaceIterator {
        val result = ArrayList<io.nekohasekai.libbox.NetworkInterface>()
        try {
            for (nif in java.net.NetworkInterface.getNetworkInterfaces()) {
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name ?: continue
                if (name.startsWith("tun") || name.startsWith("ipsec")) continue
                val addrs = ArrayList<String>()
                for (ia in nif.interfaceAddresses) {
                    val a = ia.address ?: continue
                    addrs.add(a.hostAddress + "/" + ia.networkPrefixLength)
                }
                val libNif = io.nekohasekai.libbox.NetworkInterface()
                libNif.name = name
                libNif.index = nif.index
                libNif.mtu = runCatching { nif.mtu }.getOrDefault(1500)
                libNif.addresses = com.bunnygate.vpn.StringIterator(addrs)
                libNif.flags = 1
                libNif.type = when {
                    name.startsWith("wlan") -> io.nekohasekai.libbox.Libbox.InterfaceTypeWIFI
                    name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp") -> io.nekohasekai.libbox.Libbox.InterfaceTypeCellular
                    name.startsWith("eth") -> io.nekohasekai.libbox.Libbox.InterfaceTypeEthernet
                    else -> io.nekohasekai.libbox.Libbox.InterfaceTypeOther
                }
                result.add(libNif)
            }
        } catch (_: Exception) {
        }
        return object : NetworkInterfaceIterator {
            private var i = 0
            override fun hasNext(): Boolean = i < result.size
            override fun next(): io.nekohasekai.libbox.NetworkInterface = result[i++]
        }
    }

    override fun localDNSTransport(): LocalDNSTransport = object : LocalDNSTransport {
        override fun raw(): Boolean = false
        override fun exchange(context: ExchangeContext, message: ByteArray) { context.errorCode(1) }
        override fun lookup(context: ExchangeContext, network: String, domain: String) {
            try {
                val addresses = java.net.InetAddress.getAllByName(domain)
                for (a in addresses) context.success(a.hostAddress ?: continue)
            } catch (e: Exception) { context.errorCode(1) }
        }
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): ConnectionOwner = ConnectionOwner()

    override fun sendNotification(notification: io.nekohasekai.libbox.Notification?) {}

    override fun cancelNotification(identifier: String?, typeID: Int) {}
}