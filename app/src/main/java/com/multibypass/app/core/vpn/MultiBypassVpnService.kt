package com.multibypass.app.core.vpn

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.app.NotificationCompat
import com.multibypass.app.MainActivity
import com.multibypass.app.MultiBypassApplication
import com.multibypass.app.R
import com.multibypass.app.core.byedpi.ByeDpiController
import com.multibypass.app.core.operaproxy.OperaProxyController
import com.multibypass.app.core.smarthosts.SmartHostsManager
import com.multibypass.app.core.tgproxy.NativeTgProxy
import com.multibypass.app.core.watchdog.ServiceWatchdog
import com.multibypass.app.data.model.TELEGRAM_PACKAGES
import com.multibypass.app.data.model.TunnelEngine
import com.multibypass.app.data.model.VpnStatus
import com.multibypass.app.data.repository.SettingsRepository
import io.github.romanvht.byedpi.core.ByeDpiProxy
import hev.htproxy.TProxyService
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.DatagramSocket
import java.net.Socket

class MultiBypassVpnService : VpnService() {

    companion object {
        private const val TAG = "MultiBypassVpnService"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.multibypass.app.START_VPN"
        const val ACTION_STOP = "com.multibypass.app.STOP_VPN"
        const val ACTION_RECONNECT = "com.multibypass.app.RECONNECT_VPN"

        private val _vpnStatus = MutableStateFlow(VpnStatus.DISCONNECTED)
        val vpnStatus: StateFlow<VpnStatus> = _vpnStatus.asStateFlow()

        @Volatile
        private var instance: MultiBypassVpnService? = null

        fun protectSocket(socket: DatagramSocket): Boolean {
            return instance?.protect(socket) ?: false
        }

        fun protectSocket(socket: Socket): Boolean {
            return instance?.protect(socket) ?: false
        }

        fun start(context: Context) {
            val intent = Intent(context, MultiBypassVpnService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MultiBypassVpnService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }

        fun reconnect(context: Context) {
            val intent = Intent(context, MultiBypassVpnService::class.java).apply {
                action = ACTION_RECONNECT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    private var tunFd: ParcelFileDescriptor? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val vpnMutex = Mutex()
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopVpn()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                startVpn()
            }
            ACTION_RECONNECT -> {
                reconnectVpn()
            }
            else -> {
                if (_vpnStatus.value == VpnStatus.CONNECTED) {
                    startForeground(NOTIFICATION_ID, createNotification())
                } else {
                    startVpn()
                }
            }
        }
        return START_STICKY
    }

    private fun startVpn() {
        if (_vpnStatus.value == VpnStatus.CONNECTED || _vpnStatus.value == VpnStatus.CONNECTING) {
            return
        }

        _vpnStatus.value = VpnStatus.CONNECTING
        startForeground(NOTIFICATION_ID, createNotification())

        serviceScope.launch {
            vpnMutex.withLock {
                startVpnLocked()
            }
        }
    }

    private suspend fun startEnginesLocked(repository: SettingsRepository) {
        val antiDpiConfig = repository.antiDpiConfig.value
        val engine = repository.tunnelEngine.value
        val operaConfig = repository.operaConfig.value
        val tgConfig = repository.tgConfig.value

        SmartHostsManager.initialize(applicationContext)

        if (engine == TunnelEngine.OPERA_PROXY) {
            var operaOk = OperaProxyController.start(
                context = applicationContext,
                config = operaConfig,
                upstreamSocksPort = null
            )
            if (!operaOk && operaConfig.fallbackViaByeDpi) {
                Log.w(TAG, "Opera Proxy direct bootstrap failed, retrying via ByeByeDPI")
                ByeDpiController.ensureHostsFile(applicationContext)
                ByeDpiController.start(
                    strategy = antiDpiConfig.strategy,
                    instagramStrategy = antiDpiConfig.instagramStrategy,
                    separateProfiles = antiDpiConfig.separateProfiles,
                    port = ByeDpiController.DEFAULT_PORT
                )
                delay(300)
                try { ByeDpiProxy.setDnsRedirectPort(0) } catch (_: Exception) {}
                operaOk = OperaProxyController.start(
                    context = applicationContext,
                    config = operaConfig,
                    upstreamSocksPort = ByeDpiController.DEFAULT_PORT
                )
            }
            if (!operaOk) {
                Log.w(TAG, "Opera Proxy unavailable; falling back to ByeByeDPI")
                ByeDpiController.ensureHostsFile(applicationContext)
                ByeDpiController.start(
                    strategy = antiDpiConfig.strategy,
                    instagramStrategy = antiDpiConfig.instagramStrategy,
                    separateProfiles = antiDpiConfig.separateProfiles,
                    port = ByeDpiController.DEFAULT_PORT
                )
                delay(300)
                try { ByeDpiProxy.setDnsRedirectPort(0) } catch (_: Exception) {}
            } else if (!operaConfig.fallbackViaByeDpi) {
                ByeDpiController.stop()
            }
        } else {
            OperaProxyController.stop()
            ByeDpiController.ensureHostsFile(applicationContext)
            ByeDpiController.start(
                strategy = antiDpiConfig.strategy,
                instagramStrategy = antiDpiConfig.instagramStrategy,
                separateProfiles = antiDpiConfig.separateProfiles,
                port = ByeDpiController.DEFAULT_PORT
            )
            delay(400)
            try { ByeDpiProxy.setDnsRedirectPort(0) } catch (_: Exception) {}
        }

        if (tgConfig.enabled && (engine == TunnelEngine.BYEDPI || !OperaProxyController.isAlive())) {
            NativeTgProxy.startTransparentSocks(
                context = applicationContext,
                port = tgConfig.port
            )
        } else {
            NativeTgProxy.stopTransparentSocks()
        }
    }

    private suspend fun startVpnLocked() {
        try {
            val repository = SettingsRepository.getInstance(applicationContext)
            startEnginesLocked(repository)

            val routeAll = repository.routeAllApps.value
            val allowedApps = repository.routedApps.value
            val tgEnabled = repository.tgConfig.value.enabled

            val effectiveAllowedApps = if (!routeAll) {
                val installedTg = if (tgEnabled) {
                    TELEGRAM_PACKAGES.filter { pkg ->
                        try {
                            packageManager.getPackageInfo(pkg, 0)
                            true
                        } catch (_: Exception) {
                            false
                        }
                    }
                } else {
                    emptyList()
                }
                (allowedApps + installedTg).filter { it != packageName }.distinct()
            } else {
                emptyList()
            }

            val builder = Builder().apply {
                setSession(getString(R.string.app_name))
                setConfigureIntent(
                    PendingIntent.getActivity(
                        this@MultiBypassVpnService,
                        0,
                        Intent(this@MultiBypassVpnService, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE
                    )
                )
                addAddress("10.10.10.10", 32)
                setMtu(1500)
                setupRoutesWithLanBypass(this)
                addDnsServer("10.10.10.53")

                allowBypass()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setMetered(false)
                }

                if (!routeAll && effectiveAllowedApps.isNotEmpty()) {
                    for (pkg in effectiveAllowedApps) {
                        try {
                            addAllowedApplication(pkg)
                        } catch (e: Exception) {
                            Log.w(TAG, "Cannot add allowed app: $pkg", e)
                        }
                    }
                } else {
                    try {
                        addDisallowedApplication(packageName)
                    } catch (e: Exception) {
                        Log.w(TAG, "Cannot add disallowed app: $packageName", e)
                    }
                }
            }

            val fd = builder.establish() ?: throw IllegalStateException("VPN establish() failed")
            tunFd = fd

            Socks5Dispatcher.start(
                context = applicationContext,
                listenPort = Socks5Dispatcher.DEFAULT_PORT,
                downstreamPort = ByeDpiController.DEFAULT_PORT
            )

            val tunConfig = buildString {
                appendLine("tunnel:")
                appendLine("  mtu: 1500")
                appendLine("misc:")
                appendLine("  task-stack-size: 81920")
                appendLine("socks5:")
                appendLine("  address: 127.0.0.1")
                appendLine("  port: ${Socks5Dispatcher.DEFAULT_PORT}")
                appendLine("  udp: udp")
            }

            val configFile = File.createTempFile("hev_tun", ".yml", cacheDir).apply {
                writeText(tunConfig)
            }

            val started = TProxyService.TProxyStartService(configFile.absolutePath, fd.fd)
            if (!started) {
                Log.w(TAG, "hev-socks5-tunnel start returned false, tunnel may already be active")
            }

            registerNetworkTracking()

            _vpnStatus.value = VpnStatus.CONNECTED
            Log.i(TAG, "MultiBypass VPN connected (${repository.tunnelEngine.value}, tg=${tgEnabled})")
            ServiceWatchdog.triggerCheck(1000)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start VPN service", e)
            _vpnStatus.value = VpnStatus.FAILED
            stopTunnelLocked()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private suspend fun stopTunnelLocked() {
        unregisterNetworkTracking()

        try { TProxyService.TProxyStopService() } catch (e: Exception) {
            Log.e(TAG, "Error stopping TProxy", e)
        }
        delay(100)
        try { Socks5Dispatcher.stop() } catch (e: Exception) {
            Log.e(TAG, "Error stopping Socks5Dispatcher", e)
        }
        try { tunFd?.close() } catch (_: Exception) {}
        tunFd = null

        try { OperaProxyController.stop() } catch (e: Exception) {
            Log.e(TAG, "Error stopping Opera Proxy", e)
        }
        try { NativeTgProxy.stopTransparentSocks() } catch (e: Exception) {
            Log.e(TAG, "Error stopping transparent TG SOCKS5", e)
        }
        try { ByeDpiController.stop() } catch (e: Exception) {
            Log.e(TAG, "Error stopping ByeDPI", e)
        }
        try { ByeDpiProxy.setDnsRedirectPort(0) } catch (_: Exception) {}
    }

    private fun stopVpn() {
        _vpnStatus.value = VpnStatus.DISCONNECTED

        serviceScope.launch {
            vpnMutex.withLock {
                stopTunnelLocked()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun reconnectVpn() {
        serviceScope.launch {
            if (_vpnStatus.value != VpnStatus.CONNECTED) {
                startVpn()
                return@launch
            }
            Log.i(TAG, "Reconnecting MultiBypass VPN engines & TUN...")
            _vpnStatus.value = VpnStatus.CONNECTING
            vpnMutex.withLock {
                stopTunnelLocked()
                delay(200)
                startVpnLocked()
            }
        }
    }

    private fun handleUnderlyingNetworkMigration(network: Network) {
        serviceScope.launch {
            try {
                Log.i(TAG, "Migrating VPN components to new active network: $network")
                com.multibypass.app.core.smarthosts.SmartHostsDnsRelay.refreshUpstreamDns(applicationContext)
                val isAutoTesting = com.multibypass.app.core.byedpi.StrategyTester.getInstance(applicationContext).isTesting.value
                if (!isAutoTesting) {
                    com.multibypass.app.core.vpn.Socks5Dispatcher.resetActiveConnections()
                }
                com.multibypass.app.core.watchdog.ServiceWatchdog.triggerCheck(500)
            } catch (e: Exception) {
                Log.w(TAG, "Error during network handover migration: ${e.message}")
            }
        }
    }

    private fun findPhysicalNetwork(cm: ConnectivityManager): Network? {
        val candidates = cm.allNetworks.mapNotNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@mapNotNull null
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            ) {
                return@mapNotNull null
            }
            net to caps
        }
        return candidates.firstOrNull { it.second.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) }?.first
            ?: candidates.firstOrNull { it.second.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) }?.first
            ?: candidates.firstOrNull()?.first
    }

    private fun registerNetworkTracking() {
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            connectivityManager = cm
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()

            networkCallback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val caps = cm.getNetworkCapabilities(network)
                    if (caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
                    Log.i(TAG, "Active underlying network changed to: $network")
                    setUnderlyingNetworks(arrayOf(network))
                    handleUnderlyingNetworkMigration(network)
                }

                override fun onLost(network: Network) {
                    Log.i(TAG, "Active underlying network lost: $network")
                    val physical = findPhysicalNetwork(cm)
                    if (physical != null) {
                        setUnderlyingNetworks(arrayOf(physical))
                        handleUnderlyingNetworkMigration(physical)
                    } else {
                        setUnderlyingNetworks(null)
                    }
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        setUnderlyingNetworks(arrayOf(network))
                        handleUnderlyingNetworkMigration(network)
                    }
                }
            }
            cm.registerNetworkCallback(request, networkCallback!!)
            val initialNet = findPhysicalNetwork(cm)
            if (initialNet != null) {
                setUnderlyingNetworks(arrayOf(initialNet))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register network tracking: ${e.message}")
        }
    }

    private fun unregisterNetworkTracking() {
        try {
            networkCallback?.let { connectivityManager?.unregisterNetworkCallback(it) }
        } catch (_: Exception) {}
        networkCallback = null
        connectivityManager = null
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        stopVpn()
        serviceScope.cancel()
    }

    private fun createNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, MultiBypassVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, MultiBypassApplication.VPN_NOTIFICATION_CHANNEL_ID)
            .setContentTitle(getString(R.string.vpn_connected))
            .setContentText("SmartHosts и десинхронизация активны")
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setContentIntent(pendingIntent)
            .addAction(0, getString(R.string.vpn_action_stop), stopIntent)
            .setOngoing(true)
            .build()
    }

    private fun setupRoutesWithLanBypass(builder: Builder) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            builder.addRoute("0.0.0.0", 0)
            try {
                // Exclude private home/office LANs without excluding 10.0.0.0/8 (which contains the VPN TUN address 10.10.10.10)
                builder.excludeRoute(android.net.IpPrefix(java.net.InetAddress.getByName("192.168.0.0"), 16))
                builder.excludeRoute(android.net.IpPrefix(java.net.InetAddress.getByName("172.16.0.0"), 12))
                builder.excludeRoute(android.net.IpPrefix(java.net.InetAddress.getByName("169.254.0.0"), 16))
                try {
                    builder.excludeRoute(android.net.IpPrefix(java.net.InetAddress.getByName("224.0.0.0"), 4))
                } catch (_: Exception) {}
            } catch (e: Exception) {
                Log.w(TAG, "excludeRoute failed, falling back to 0.0.0.0/0", e)
            }
        } else {
            val nonLanSubnets = listOf(
                "1.0.0.0" to 8, "2.0.0.0" to 7, "4.0.0.0" to 6, "8.0.0.0" to 7,
                "11.0.0.0" to 8, "12.0.0.0" to 6, "16.0.0.0" to 4, "32.0.0.0" to 3,
                "64.0.0.0" to 2, "128.0.0.0" to 3, "160.0.0.0" to 5, "168.0.0.0" to 6,
                "170.0.0.0" to 7, "172.0.0.0" to 12, "172.32.0.0" to 11, "172.64.0.0" to 10,
                "172.128.0.0" to 9, "173.0.0.0" to 8, "174.0.0.0" to 7, "176.0.0.0" to 4,
                "192.0.0.0" to 9, "192.128.0.0" to 11, "192.160.0.0" to 13, "192.169.0.0" to 16,
                "192.170.0.0" to 15, "192.172.0.0" to 14, "192.176.0.0" to 12, "192.192.0.0" to 10,
                "193.0.0.0" to 8, "194.0.0.0" to 7, "196.0.0.0" to 6, "200.0.0.0" to 5,
                "208.0.0.0" to 4
            )
            for ((addr, prefix) in nonLanSubnets) {
                try {
                    builder.addRoute(addr, prefix)
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to add route $addr/$prefix", e)
                }
            }
        }
    }
}
