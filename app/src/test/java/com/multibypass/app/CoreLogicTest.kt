package com.multibypass.app

import com.multibypass.app.core.byedpi.ByeDpiController
import com.multibypass.app.core.diagnostics.DiagnosticStatus
import com.multibypass.app.core.diagnostics.DiagnosticStepResult
import com.multibypass.app.core.diagnostics.DiagnosticsReport
import com.multibypass.app.core.lists.ListUpdateManager
import com.multibypass.app.core.operaproxy.OperaProxyController
import com.multibypass.app.core.smarthosts.SmartHostsManager
import com.multibypass.app.core.tgproxy.TelegramIpRanges
import com.multibypass.app.core.updater.AppUpdateManager
import com.multibypass.app.data.model.CORE_ANTIDPI_ROOT_DOMAINS
import com.multibypass.app.data.model.META_ANTIDPI_ROOT_DOMAINS
import com.multibypass.app.data.model.OperaProxyConfig
import com.multibypass.app.data.model.TelegramBypassConfig
import com.multibypass.app.data.model.TunnelEngine
import org.junit.Assert.*
import org.junit.Test

class CoreLogicTest {

    @Test
    fun testByeDpiSeparateProfilesUsesAutoNoneFlag() {
        val cmd = ByeDpiController.buildStartCommand(
            strategy = "-r1+s -d1+s -Z",
            instagramStrategy = "-r1+s -s1+s -Z",
            separateProfiles = true,
            port = 1080,
            useHosts = true,
            hostsPath = "/tmp/all.txt",
            metaHostsPath = "/tmp/meta.txt",
            generalHostsPath = "/tmp/general.txt"
        )
        assertTrue(cmd.contains("-A n --hosts \"/tmp/general.txt\""))
        val args = ByeDpiController.parseArgs(cmd)
        assertEquals("ciadpi", args[0])
        val autoIndex = args.indexOf("-A")
        assertTrue(autoIndex > 0)
        assertEquals("n", args[autoIndex + 1])
        assertEquals("--hosts", args[autoIndex + 2])
    }

    @Test
    fun testByeDpiSanitizesSniPlaceholder() {
        val cmd = ByeDpiController.buildStartCommand(
            strategy = "-o1 -n {sni} -a1",
            useHosts = false
        )
        assertFalse(cmd.contains("{sni}"))
        assertTrue(cmd.contains("www.google.com"))
    }

    @Test
    fun testAppUpdateVersionAndCleanReinstallDetection() {
        assertTrue(AppUpdateManager.isVersionNewer("v3.3.3", "3.3.2"))
        assertTrue(AppUpdateManager.isVersionNewer("v4.0.0", "3.3.3"))
        assertTrue(AppUpdateManager.isVersionNewer("v3.4.0", "3.4.0-beta.1"))
        assertFalse(AppUpdateManager.isVersionNewer("v3.3.2", "3.3.2"))
        assertFalse(AppUpdateManager.isVersionNewer("v3.3.1", "3.3.2"))

        assertFalse(AppUpdateManager.requiresCleanReinstallUpgrade("v3.3.3", "3.3.2", "Bug fixes"))
        assertTrue(AppUpdateManager.requiresCleanReinstallUpgrade("v4.0.0", "3.3.3", "Major release"))
        assertTrue(AppUpdateManager.requiresCleanReinstallUpgrade("v3.4.0", "3.3.3", "Important: [NEW_SIGNATURE] clean install"))
    }

    @Test
    fun testListUpdateSanitizationAndSha256() {
        val rawFallback = """
            # comment
            5.175.161.3 chatgpt.com 4pda.to apis.google.com suggestqueries.google.com
            5.175.161.40 youtube.com rr1---sn.googlevideo.com instagram.com sberbank.ru claude.ai
        """.trimIndent()

        val sanitized = ListUpdateManager.sanitizeSmartHostsContent(rawFallback)
        assertTrue(sanitized.contains("chatgpt.com"))
        assertTrue(sanitized.contains("claude.ai"))
        assertFalse(sanitized.contains("4pda"))
        assertFalse(sanitized.contains("apis.google.com"))
        assertFalse(sanitized.contains("suggestqueries.google.com"))
        assertFalse(sanitized.contains("youtube.com"))
        assertFalse(sanitized.contains("googlevideo.com"))
        assertFalse(sanitized.contains("instagram.com"))
        assertFalse(sanitized.contains("sberbank.ru"))

        val sample = "hello multibypass"
        val hash = ListUpdateManager.computeSha256(sample)
        assertTrue(ListUpdateManager.verifyChecksum(sample, hash))
        assertFalse(ListUpdateManager.verifyChecksum("tampered", hash))
        assertTrue(ListUpdateManager.verifyChecksum(sample, null))
    }

    @Test
    fun testSharedDomainConstantsConsistency() {
        assertTrue(CORE_ANTIDPI_ROOT_DOMAINS.containsAll(META_ANTIDPI_ROOT_DOMAINS))
        assertTrue(CORE_ANTIDPI_ROOT_DOMAINS.contains("googlevideo.com"))
        assertTrue(CORE_ANTIDPI_ROOT_DOMAINS.contains("i.instagram.com"))
    }

    @Test
    fun testDiagnosticsReportPlainTextIncludesNetworkContext() {
        val report = DiagnosticsReport(
            steps = listOf(
                DiagnosticStepResult(
                    title = "YouTube (Анти-DPI)",
                    description = "Серверы отвечают",
                    status = DiagnosticStatus.SUCCESS,
                    latencyMs = 42L
                )
            ),
            allOk = true,
            appVersion = "4.1.0 (52)",
            networkType = "Мобильная сеть (LTE/5G)",
            upstreamDns = "8.8.8.8",
            antiDpiSummary = "YT='-s1 -f-1 -t5 -a1', Meta='-s2 -a1' (раздельные профили)",
            smartHostsSummary = "вкл (доменов в базе: 1180)",
            tgProxySummary = "вкл (127.0.0.1:1443)"
        )

        val text = report.toPlainText()
        assertTrue(text.contains("MultiBypass v4.1.0 (52)"))
        assertTrue(text.contains("Мобильная сеть (LTE/5G)"))
        assertTrue(text.contains("DNS сети: 8.8.8.8"))
        assertTrue(text.contains("Anti-DPI: YT='-s1 -f-1 -t5 -a1'"))
        assertTrue(text.contains("SmartHosts: вкл (доменов в базе: 1180)"))
        assertTrue(text.contains("Telegram Proxy: вкл (127.0.0.1:1443)"))
        assertTrue(text.contains("Задержка: 42 мс"))
    }

    @Test
    fun testTelegramIpRangesDetection() {
        assertTrue(TelegramIpRanges.isTelegramIp("149.154.167.51"))
        assertTrue(TelegramIpRanges.isTelegramIp("149.154.175.50"))
        assertTrue(TelegramIpRanges.isTelegramIp("91.108.56.130"))
        assertTrue(TelegramIpRanges.isTelegramIp("95.161.76.100"))
        assertTrue(TelegramIpRanges.isTelegramIp("185.76.151.10"))
        assertTrue(TelegramIpRanges.isTelegramIp("2001:67c:4e8:f002::a"))
        assertFalse(TelegramIpRanges.isTelegramIp("8.8.8.8"))
        assertFalse(TelegramIpRanges.isTelegramIp("1.1.1.1"))
        assertFalse(TelegramIpRanges.isTelegramIp("192.168.1.1"))
    }

    @Test
    fun testSmartHostsRelayIpPreservationLookup() {
        SmartHostsManager.clear()
        val count = SmartHostsManager.loadFromLines(
            listOf(
                "5.175.161.3 chatgpt.com openai.com",
                "194.87.10.20 gemini.google.com"
            )
        )
        assertEquals(3, count)
        assertTrue(SmartHostsManager.isSmartHostIp("5.175.161.3"))
        assertTrue(SmartHostsManager.isSmartHostIp("194.87.10.20"))
        assertFalse(SmartHostsManager.isSmartHostIp("149.154.167.51"))
        SmartHostsManager.clear()
        assertFalse(SmartHostsManager.isSmartHostIp("5.175.161.3"))
    }

    @Test
    fun testOperaProxyBuildArgsAndDefaults() {
        val cfg = OperaProxyConfig(country = "AS", port = 1081, fakeSni = "cdn.yandex.net")
        val args = OperaProxyController.buildArgs(
            binaryPath = "/data/app/liboperaproxy.so",
            config = cfg,
            upstreamSocksPort = 1080
        )
        assertEquals("/data/app/liboperaproxy.so", args.first())
        assertTrue(args.contains("-socks-mode"))
        assertTrue(args.contains("127.0.0.1:1081"))
        assertTrue(args.contains("AS"))
        assertTrue(args.contains("-fake-SNI"))
        assertTrue(args.contains("cdn.yandex.net"))
        assertTrue(args.contains("-proxy"))
        assertTrue(args.contains("socks5://127.0.0.1:1080"))
        assertTrue(args.contains("-proxy-bypass"))
        assertEquals(TunnelEngine.BYEDPI.name, TunnelEngine.BYEDPI.toString())
        assertEquals(1444, TelegramBypassConfig().port)
    }
}
