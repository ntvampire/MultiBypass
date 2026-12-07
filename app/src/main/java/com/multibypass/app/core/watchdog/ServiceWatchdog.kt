package com.multibypass.app.core.watchdog

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import com.multibypass.app.core.byedpi.ByeDpiController
import com.multibypass.app.core.operaproxy.OperaProxyController
import com.multibypass.app.core.tgproxy.NativeTgProxy
import com.multibypass.app.core.vpn.MultiBypassVpnService
import com.multibypass.app.data.model.TunnelEngine
import com.multibypass.app.data.model.VpnStatus
import com.multibypass.app.data.repository.SettingsRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.InetSocketAddress
import java.net.Socket

object ServiceWatchdog {
    private const val TAG = "ServiceWatchdog"
    private const val CHECK_INTERVAL_MS = 60_000L
    private const val PROBE_TIMEOUT_MS = 400

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val checkMutex = Mutex()

    @Volatile
    private var isInitialized = false
    private var appContext: Context? = null
    private var periodicJob: Job? = null

    fun init(context: Context) {
        if (isInitialized) return
        synchronized(this) {
            if (isInitialized) return
            val app = context.applicationContext
            appContext = app
            isInitialized = true

            registerNetworkCallback(app)
            registerScreenReceiver(app)
            startPeriodicCheck()

            Log.i(TAG, "ServiceWatchdog initialized successfully")
        }
    }

    private var debounceJob: Job? = null

    fun triggerCheck(delayMs: Long = 0L) {
        synchronized(this) {
            debounceJob?.cancel()
            debounceJob = scope.launch {
                if (delayMs > 0) delay(delayMs)
                checkAllServices("debounced-event-trigger")
            }
        }
    }

    private fun startPeriodicCheck() {
        periodicJob?.cancel()
        periodicJob = scope.launch {
            while (isActive) {
                delay(CHECK_INTERVAL_MS)
                checkAllServices("periodic-ticker")
            }
        }
    }

    @Volatile
    private var isTesting: Boolean = false

    fun setTesting(testing: Boolean) {
        isTesting = testing
        Log.d(TAG, "Watchdog setTesting: $testing")
    }

    private suspend fun checkAllServices(source: String) {
        if (isTesting) {
            return
        }
        val context = appContext ?: return
        val repository = SettingsRepository.getInstance(context)

        if (!repository.watchdogEnabled.value) {
            return
        }

        checkMutex.withLock {
            if (isTesting) return@withLock
            try {
                checkVpnComponents(context, repository, source)
            } catch (e: Exception) {
                Log.w(TAG, "Error in ServiceWatchdog check ($source): ${e.message}")
            }
        }
    }

    private suspend fun checkVpnComponents(context: Context, repository: SettingsRepository, source: String) {
        if (isTesting) return
        val vpnConnected = MultiBypassVpnService.vpnStatus.value == VpnStatus.CONNECTED
        if (!vpnConnected) {
            return
        }

        val engine = repository.tunnelEngine.value
        val tgConfig = repository.tgConfig.value
        val operaConfig = repository.operaConfig.value

        if (engine == TunnelEngine.OPERA_PROXY) {
            val operaListening = isPortListening("127.0.0.1", operaConfig.port, PROBE_TIMEOUT_MS)
            if (!operaListening && !isTesting) {
                delay(500)
                if (!isPortListening("127.0.0.1", operaConfig.port, PROBE_TIMEOUT_MS) && !isTesting) {
                    Log.w(TAG, "Watchdog ($source): Opera Proxy on port ${operaConfig.port} down, restarting...")
                    val upstream = if (operaConfig.fallbackViaByeDpi && isPortListening("127.0.0.1", ByeDpiController.DEFAULT_PORT, PROBE_TIMEOUT_MS)) {
                        ByeDpiController.DEFAULT_PORT
                    } else null
                    OperaProxyController.start(context, operaConfig, upstream)
                }
            }
        } else {
            val byeDpiPort = ByeDpiController.DEFAULT_PORT
            val byeDpiListening = isPortListening("127.0.0.1", byeDpiPort, PROBE_TIMEOUT_MS)
            if (!byeDpiListening && !isTesting) {
                delay(500)
                if (!isPortListening("127.0.0.1", byeDpiPort, PROBE_TIMEOUT_MS) && !isTesting) {
                    Log.w(TAG, "Watchdog ($source): ByeByeDPI on port $byeDpiPort is not responding after retry. Restarting...")
                    val antiDpiConfig = repository.antiDpiConfig.value
                    ByeDpiController.start(
                        strategy = antiDpiConfig.strategy,
                        instagramStrategy = antiDpiConfig.instagramStrategy,
                        separateProfiles = antiDpiConfig.separateProfiles,
                        port = byeDpiPort
                    )
                }
            }
        }

        if (tgConfig.enabled && (engine == TunnelEngine.BYEDPI || !OperaProxyController.isAlive())) {
            val tgListening = isPortListening("127.0.0.1", tgConfig.port, PROBE_TIMEOUT_MS)
            if (!tgListening && !isTesting) {
                Log.w(TAG, "Watchdog ($source): Transparent TG SOCKS5 on ${tgConfig.port} down. Restarting...")
                NativeTgProxy.setTransparentRunning(false)
                NativeTgProxy.startTransparentSocks(context, port = tgConfig.port)
            } else if (tgListening && !NativeTgProxy.isTransparentRunning.value) {
                NativeTgProxy.setTransparentRunning(true)
            }
        }
    }

    private fun isPortListening(host: String = "127.0.0.1", port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun registerNetworkCallback(context: Context) {
        try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()

            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Log.d(TAG, "Network became available, triggering watchdog check in 2000ms")
                    triggerCheck(delayMs = 2000L)
                }

                override fun onLost(network: Network) {
                    Log.d(TAG, "Network lost, triggering watchdog check in 2000ms")
                    triggerCheck(delayMs = 2000L)
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        Log.d(TAG, "Network validated, triggering check in 1500ms")
                        triggerCheck(delayMs = 1500L)
                    }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register NetworkCallback: ${e.message}")
        }
    }

    private fun registerScreenReceiver(context: Context) {
        try {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }

            val receiver = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, intent: Intent?) {
                    Log.d(TAG, "Screen ON / User present detected, checking services in 1000ms")
                    triggerCheck(delayMs = 1000L)
                }
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register screen BroadcastReceiver: ${e.message}")
        }
    }
}
