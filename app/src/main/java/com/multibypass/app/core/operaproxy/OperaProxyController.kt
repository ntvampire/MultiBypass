package com.multibypass.app.core.operaproxy

import android.content.Context
import android.util.Log
import com.multibypass.app.data.model.OperaProxyConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Manages the native Go binary `liboperaproxy.so` (Alexey71/opera-proxy)
 * running in local SOCKS5 mode inside the application's native library directory.
 */
object OperaProxyController {
    private const val TAG = "OperaProxyController"
    private const val BINARY_NAME = "liboperaproxy.so"
    const val DEFAULT_PORT = 1081

    private const val DEFAULT_BYPASS_DOMAINS =
        "*.ru,*.su,*.xn--p1ai,localhost,127.*,10.*,192.168.*,172.16.*"

    private const val DEFAULT_BOOTSTRAP_DNS =
        "https://dns.google/dns-query,https://1.1.1.1/dns-query,tls://9.9.9.9:853"

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val lock = Mutex()
    @Volatile
    private var process: Process? = null
    private var logThread: Thread? = null

    fun resolveBinaryFile(context: Context): File {
        return File(context.applicationInfo.nativeLibraryDir, BINARY_NAME)
    }

    fun isBinaryAvailable(context: Context): Boolean {
        val file = resolveBinaryFile(context)
        return file.exists() && file.canExecute()
    }

    fun buildArgs(
        binaryPath: String,
        config: OperaProxyConfig,
        upstreamSocksPort: Int? = null
    ): List<String> {
        val args = mutableListOf(
            binaryPath,
            "-socks-mode",
            "-bind-address", "127.0.0.1:${config.port}",
            "-country", config.country.trim().uppercase().ifBlank { "EU" },
            "-server-selection", "fastest",
            "-bootstrap-dns", DEFAULT_BOOTSTRAP_DNS,
            "-proxy-bypass", DEFAULT_BYPASS_DOMAINS,
            "-init-retries", "3",
            "-init-retry-interval", "2s",
            "-verbosity", "30"
        )
        val cleanSni = config.fakeSni.trim()
        if (cleanSni.isNotEmpty()) {
            args.add("-fake-SNI")
            args.add(cleanSni)
        }
        if (upstreamSocksPort != null && upstreamSocksPort > 0) {
            args.add("-proxy")
            args.add("socks5://127.0.0.1:$upstreamSocksPort")
        }
        return args
    }

    suspend fun start(
        context: Context,
        config: OperaProxyConfig,
        upstreamSocksPort: Int? = null
    ): Boolean = lock.withLock {
        stopLocked()

        val binary = resolveBinaryFile(context)
        if (!binary.exists()) {
            val msg = "Бинарный файл $BINARY_NAME не найден в APK"
            Log.e(TAG, "$msg: ${binary.absolutePath}")
            _lastError.value = msg
            _isRunning.value = false
            return false
        }

        if (!binary.canExecute()) {
            try {
                binary.setExecutable(true)
            } catch (e: Exception) {
                Log.w(TAG, "Failed to chmod +x on $BINARY_NAME: ${e.message}")
            }
        }

        return try {
            val args = buildArgs(binary.absolutePath, config, upstreamSocksPort)
            Log.i(TAG, "Starting Opera Proxy: ${args.drop(1).joinToString(" ")}")

            val pb = ProcessBuilder(args)
                .directory(context.filesDir)
                .redirectErrorStream(true)
            val proc = pb.start()
            process = proc
            _lastError.value = null

            logThread = Thread({
                try {
                    proc.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            Log.d(TAG, "[opera-proxy] $line")
                            if (line.contains("ERROR", ignoreCase = true) ||
                                line.contains("FATAL", ignoreCase = true)
                            ) {
                                _lastError.value = line.take(180)
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    _isRunning.value = false
                }
            }, "OperaProxyLogger").apply {
                isDaemon = true
                start()
            }

            // Wait up to 8 seconds for Opera Proxy SOCKS5 port to bind
            var ready = false
            for (attempt in 1..40) {
                if (!isProcessAlive(proc)) {
                    val code = try { proc.exitValue() } catch (_: Exception) { -1 }
                    Log.e(TAG, "opera-proxy exited prematurely with code $code")
                    _lastError.value = _lastError.value ?: "Процесс opera-proxy завершился (код $code)"
                    break
                }
                if (isPortOpen("127.0.0.1", config.port, 150)) {
                    ready = true
                    break
                }
                delay(200L)
            }

            _isRunning.value = ready
            if (ready) {
                Log.i(TAG, "Opera Proxy listening cleanly on 127.0.0.1:${config.port}")
            } else {
                Log.w(TAG, "Opera Proxy did not open 127.0.0.1:${config.port} in time")
                stopLocked()
            }
            ready
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start Opera Proxy: ${e.message}", e)
            _lastError.value = e.message
            stopLocked()
            false
        }
    }

    suspend fun stop() {
        lock.withLock {
            stopLocked()
        }
    }

    fun stopSync() {
        stopLocked()
    }

    fun isAlive(): Boolean {
        return isProcessAlive(process) && _isRunning.value
    }

    private fun stopLocked() {
        val proc = process
        process = null
        _isRunning.value = false
        if (proc != null) {
            try {
                proc.destroy()
                for (i in 1..10) {
                    if (!isProcessAlive(proc)) break
                    Thread.sleep(50L)
                }
                if (isProcessAlive(proc)) {
                    proc.destroyForcibly()
                }
            } catch (e: Exception) {
                Log.w(TAG, "Error stopping opera-proxy: ${e.message}")
            }
        }
        try {
            logThread?.interrupt()
        } catch (_: Exception) {}
        logThread = null
    }

    private fun isProcessAlive(proc: Process?): Boolean {
        if (proc == null) return false
        return try {
            proc.exitValue()
            false
        } catch (_: IllegalThreadStateException) {
            true
        }
    }

    private suspend fun isPortOpen(host: String, port: Int, timeoutMs: Int): Boolean =
        withContext(Dispatchers.IO) {
            try {
                Socket().use { s ->
                    s.connect(InetSocketAddress(host, port), timeoutMs)
                    true
                }
            } catch (_: Exception) {
                false
            }
        }
}
