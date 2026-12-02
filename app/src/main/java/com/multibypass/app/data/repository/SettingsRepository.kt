package com.multibypass.app.data.repository

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.multibypass.app.data.model.AntiDpiGroupConfig
import com.multibypass.app.data.model.SmartHostsConfig
import com.multibypass.app.data.model.StrategyTestResult
import com.multibypass.app.data.model.TelegramProxyConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class SettingsRepository(private val context: Context) {

    companion object {
        private const val PREFS_NAME = "multibypass_prefs"
        private const val KEY_SMARTHOSTS_CONFIG = "key_smarthosts_config"
        private const val KEY_ANTIDPI_CONFIG = "key_antidpi_config"
        private const val KEY_TG_CONFIG = "key_tg_config"
        private const val KEY_TG_SECRET = "key_tg_secret"
        private const val KEY_BOOT_AUTOSTART = "key_boot_autostart"
        private const val KEY_WATCHDOG_ENABLED = "key_watchdog_enabled"
        private const val KEY_ROUTED_APPS = "key_routed_apps"
        private const val KEY_ROUTE_ALL_APPS = "key_route_all_apps"
        private const val KEY_DOMAINS_VERSION = "key_domains_version"
        private const val CURRENT_DOMAINS_VERSION = 16
        private const val KEY_LAST_STRATEGY_RESULTS = "key_last_strategy_results"
        private const val KEY_LAST_STRATEGY_TIMESTAMP = "key_last_strategy_timestamp"

        @Volatile
        private var INSTANCE: SettingsRepository? = null

        fun getInstance(context: Context): SettingsRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SettingsRepository(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    private val _smartHostsConfig = MutableStateFlow(loadSmartHostsConfig())
    val smartHostsConfig: StateFlow<SmartHostsConfig> = _smartHostsConfig.asStateFlow()

    private val _antiDpiConfig = MutableStateFlow(loadAntiDpiConfig())
    val antiDpiConfig: StateFlow<AntiDpiGroupConfig> = _antiDpiConfig.asStateFlow()

    private val _tgConfig = MutableStateFlow(loadTgConfig())
    val tgConfig: StateFlow<TelegramProxyConfig> = _tgConfig.asStateFlow()

    private val _bootAutoStart = MutableStateFlow(prefs.getBoolean(KEY_BOOT_AUTOSTART, false))
    val bootAutoStart: StateFlow<Boolean> = _bootAutoStart.asStateFlow()

    private val _watchdogEnabled = MutableStateFlow(true)
    val watchdogEnabled: StateFlow<Boolean> = _watchdogEnabled.asStateFlow()

    private val _routedApps = MutableStateFlow(loadRoutedApps())
    val routedApps: StateFlow<List<String>> = _routedApps.asStateFlow()

    private val _routeAllApps = MutableStateFlow(prefs.getBoolean(KEY_ROUTE_ALL_APPS, false))
    val routeAllApps: StateFlow<Boolean> = _routeAllApps.asStateFlow()

    private val _lastStrategyResults = MutableStateFlow(loadLastStrategyResults())
    val lastStrategyResults: StateFlow<List<StrategyTestResult>> = _lastStrategyResults.asStateFlow()

    private val _lastStrategyTimestamp = MutableStateFlow(prefs.getLong(KEY_LAST_STRATEGY_TIMESTAMP, 0L))
    val lastStrategyTimestamp: StateFlow<Long> = _lastStrategyTimestamp.asStateFlow()

    init {
        // Enforce watchdog always enabled
        prefs.edit().putBoolean(KEY_WATCHDOG_ENABLED, true).apply()

        val domainVer = prefs.getInt(KEY_DOMAINS_VERSION, 0)
        if (domainVer < CURRENT_DOMAINS_VERSION) {
            val defaultAntiDpi = AntiDpiGroupConfig()
            val currentAntiDpi = _antiDpiConfig.value
            val mergedAntiDpiDomains = (defaultAntiDpi.domains + currentAntiDpi.domains).distinct()
            val isLegacyOrBroken = currentAntiDpi.strategy == "-f -1 -e 1 -q 1" ||
                currentAntiDpi.strategy == "-o1 -r-5+se -a1" ||
                currentAntiDpi.strategy == "-s1 -f-1 -t5 -a1" ||
                currentAntiDpi.strategy.isBlank() ||
                currentAntiDpi.strategy.contains("{sni}") ||
                currentAntiDpi.strategy.startsWith("--tlsrec 1+s --disorder 1") ||
                currentAntiDpi.strategy.startsWith("-f -1 -t") ||
                currentAntiDpi.strategy.contains("-d1 -s1+s -d3+s")
            val rawStrategy = if (isLegacyOrBroken) {
                defaultAntiDpi.strategy
            } else {
                currentAntiDpi.strategy
            }
            val rawInstagramStrategy = if (
                currentAntiDpi.instagramStrategy.isBlank() ||
                currentAntiDpi.instagramStrategy == "-s2 -a1"
            ) {
                defaultAntiDpi.instagramStrategy
            } else {
                currentAntiDpi.instagramStrategy
            }
            // Strip any legacy QUIC flags from saved strategy
            val cleanedStrategy = rawStrategy
                .replace("--block-quic", "")
                .replace("-J", "")
                .trim()
                .replace(Regex("\\s+"), " ")

            val newAntiDpi = currentAntiDpi.copy(
                domains = mergedAntiDpiDomains,
                strategy = cleanedStrategy,
                instagramStrategy = rawInstagramStrategy
            )
            updateAntiDpiConfig(newAntiDpi)

            val currentRouted = _routedApps.value.toMutableList()
            if (currentRouted.contains("com.google.android.gms")) {
                currentRouted.remove("com.google.android.gms")
                updateRoutedApps(currentRouted.distinct())
            }

            if (domainVer < 15) {
                // By default route only recommended apps instead of all apps
                _routeAllApps.value = false
                prefs.edit().putBoolean(KEY_ROUTE_ALL_APPS, false).apply()
            }

            // Invalidate legacy cached list files so updated bundled presets and lists take immediate effect
            try {
                java.io.File(context.filesDir, "strategies.txt").takeIf { it.exists() }?.delete()
                java.io.File(context.filesDir, "proxytest_strategies.list").takeIf { it.exists() }?.delete()
                java.io.File(context.filesDir, "smart-no-crutch.hosts").takeIf { it.exists() }?.delete()
                java.io.File(context.filesDir, "domains_antidpi.txt").takeIf { it.exists() }?.delete()
                java.io.File(context.filesDir, "domains_antidpi_clean.txt").takeIf { it.exists() }?.delete()
            } catch (_: Exception) {}

            prefs.edit().putInt(KEY_DOMAINS_VERSION, CURRENT_DOMAINS_VERSION).apply()
        }
    }

    fun updateRoutedApps(apps: List<String>) {
        _routedApps.value = apps
        prefs.edit().putString(KEY_ROUTED_APPS, gson.toJson(apps)).apply()
        _antiDpiConfig.value = _antiDpiConfig.value.copy(appPackages = apps)
        prefs.edit().putString(KEY_ANTIDPI_CONFIG, gson.toJson(_antiDpiConfig.value)).apply()
    }

    fun setRouteAllApps(enabled: Boolean) {
        _routeAllApps.value = enabled
        prefs.edit().putBoolean(KEY_ROUTE_ALL_APPS, enabled).apply()
    }

    fun updateSmartHostsConfig(config: SmartHostsConfig) {
        _smartHostsConfig.value = config
        prefs.edit().putString(KEY_SMARTHOSTS_CONFIG, gson.toJson(config)).apply()
    }

    fun updateAntiDpiConfig(config: AntiDpiGroupConfig) {
        _antiDpiConfig.value = config
        prefs.edit().putString(KEY_ANTIDPI_CONFIG, gson.toJson(config)).apply()
    }

    fun updateTgConfig(config: TelegramProxyConfig) {
        val wasEnabled = _tgConfig.value.enabled
        _tgConfig.value = config
        prefs.edit()
            .putString(KEY_TG_CONFIG, gson.toJson(config))
            .putString(KEY_TG_SECRET, config.secret)
            .apply()

        // Если обход выключен пользователем, гарантированно останавливаем сервис прокси
        if (wasEnabled && !config.enabled) {
            com.multibypass.app.core.tgproxy.TelegramProxyService.stop(context)
        }
    }

    fun isTelegramTransparentActive(): Boolean {
        return _tgConfig.value.enabled
    }

    fun setBootAutoStart(enabled: Boolean) {
        _bootAutoStart.value = enabled
        prefs.edit().putBoolean(KEY_BOOT_AUTOSTART, enabled).apply()
    }

    fun setWatchdogEnabled(enabled: Boolean) {
        _watchdogEnabled.value = true
        prefs.edit().putBoolean(KEY_WATCHDOG_ENABLED, true).apply()
    }

    fun saveStrategyTestResults(results: List<StrategyTestResult>) {
        val now = System.currentTimeMillis()
        _lastStrategyResults.value = results
        _lastStrategyTimestamp.value = now
        prefs.edit()
            .putString(KEY_LAST_STRATEGY_RESULTS, gson.toJson(results))
            .putLong(KEY_LAST_STRATEGY_TIMESTAMP, now)
            .apply()
    }

    private fun loadLastStrategyResults(): List<StrategyTestResult> {
        val json = prefs.getString(KEY_LAST_STRATEGY_RESULTS, null) ?: return emptyList()
        return try {
            val type = object : com.google.gson.reflect.TypeToken<List<StrategyTestResult>>() {}.type
            gson.fromJson(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadRoutedApps(): List<String> {
        val json = prefs.getString(KEY_ROUTED_APPS, null)
        if (json != null) {
            return try {
                val type = object : com.google.gson.reflect.TypeToken<List<String>>() {}.type
                gson.fromJson(json, type) ?: emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        }
        val legacy = loadAntiDpiConfig().appPackages.distinct()
        if (legacy.isNotEmpty()) {
            return legacy
        }
        return autoDetectPopularApps()
    }

    private fun autoDetectPopularApps(): List<String> {
        return try {
            val pm = context.packageManager
            val installed = pm.getInstalledApplications(0)
                .map { it.packageName }
                .toSet()
            val detected = com.multibypass.app.data.model.POPULAR_PACKAGES.filter { installed.contains(it) }
            if (detected.isNotEmpty()) {
                prefs.edit().putString(KEY_ROUTED_APPS, gson.toJson(detected)).apply()
            }
            detected
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadSmartHostsConfig(): SmartHostsConfig {
        val json = prefs.getString(KEY_SMARTHOSTS_CONFIG, null) ?: return SmartHostsConfig()
        return try {
            gson.fromJson(json, SmartHostsConfig::class.java) ?: SmartHostsConfig()
        } catch (_: Exception) {
            SmartHostsConfig()
        }
    }

    private fun loadAntiDpiConfig(): AntiDpiGroupConfig {
        val json = prefs.getString(KEY_ANTIDPI_CONFIG, null) ?: return AntiDpiGroupConfig()
        return try {
            val parsed = gson.fromJson(json, AntiDpiGroupConfig::class.java) ?: AntiDpiGroupConfig()
            val defaultCfg = AntiDpiGroupConfig()
            parsed.copy(
                strategy = if (parsed.strategy.isBlank()) defaultCfg.strategy else parsed.strategy,
                instagramStrategy = if (parsed.instagramStrategy.isNullOrBlank()) defaultCfg.instagramStrategy else parsed.instagramStrategy
            )
        } catch (_: Exception) {
            AntiDpiGroupConfig()
        }
    }

    private fun loadTgConfig(): TelegramProxyConfig {
        val savedSecret = prefs.getString(KEY_TG_SECRET, null)
        val json = prefs.getString(KEY_TG_CONFIG, null)
        var config: TelegramProxyConfig? = null

        if (json != null) {
            try {
                config = gson.fromJson(json, TelegramProxyConfig::class.java)
            } catch (_: Exception) {}
        }

        val secretCandidate = config?.secret ?: savedSecret
        val isCandidateValid = secretCandidate != null &&
                secretCandidate.length == 32 &&
                secretCandidate.all { it in "0123456789abcdefABCDEF" } &&
                secretCandidate != "00000000000000000000000000000000"

        val finalSecret = if (isCandidateValid && secretCandidate != null) {
            secretCandidate
        } else {
            generateRandomHexSecret()
        }

        val finalConfig = (config ?: TelegramProxyConfig()).copy(secret = finalSecret)

        if (json == null || savedSecret == null || !isCandidateValid) {
            prefs.edit()
                .putString(KEY_TG_CONFIG, gson.toJson(finalConfig))
                .putString(KEY_TG_SECRET, finalSecret)
                .apply()
        }

        return finalConfig
    }

    private fun generateRandomHexSecret(): String {
        val bytes = ByteArray(16)
        java.security.SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}

