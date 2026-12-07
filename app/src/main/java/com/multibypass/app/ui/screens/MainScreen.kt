package com.multibypass.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multibypass.app.core.operaproxy.OperaProxyController
import com.multibypass.app.core.smarthosts.SmartHostsManager
import com.multibypass.app.core.tgproxy.NativeTgProxy
import com.multibypass.app.core.updater.AppUpdateManager
import com.multibypass.app.core.updater.UpdateInfo
import com.multibypass.app.core.vpn.MultiBypassVpnService
import com.multibypass.app.data.model.TunnelEngine
import com.multibypass.app.data.model.VpnStatus
import com.multibypass.app.data.repository.SettingsRepository
import com.multibypass.app.ui.theme.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    onNavigateToAntiDpi: () -> Unit,
    onNavigateToAutoStrategy: () -> Unit = {},
    onNavigateToSettings: () -> Unit,
    onRequestVpnPermission: () -> Unit
) {
    val context = LocalContext.current
    val repository = remember { SettingsRepository.getInstance(context) }

    val vpnStatus by MultiBypassVpnService.vpnStatus.collectAsState()
    val isOperaRunning by OperaProxyController.isRunning.collectAsState()
    val operaError by OperaProxyController.lastError.collectAsState()
    val isTransparentTgRunning by NativeTgProxy.isTransparentRunning.collectAsState()
    val downloadProgress by AppUpdateManager.downloadProgress.collectAsState()

    val smartHostsConfig by repository.smartHostsConfig.collectAsState()
    val smartHostsCount by SmartHostsManager.domainCount.collectAsState()
    val antiDpiConfig by repository.antiDpiConfig.collectAsState()
    val tgConfig by repository.tgConfig.collectAsState()
    val tunnelEngine by repository.tunnelEngine.collectAsState()
    val operaConfig by repository.operaConfig.collectAsState()

    var showDiagnosticsDialog by remember { mutableStateOf(false) }
    var availableUpdate by remember { mutableStateOf<UpdateInfo?>(null) }
    var showUpdateDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val info = AppUpdateManager.checkForUpdates()
        if (info != null && info.isNewer) {
            availableUpdate = info
            showUpdateDialog = true
        }
    }

    val isConnected = vpnStatus == VpnStatus.CONNECTED
    val isConnecting = vpnStatus == VpnStatus.CONNECTING

    val buttonColor by animateColorAsState(
        targetValue = when {
            isConnected -> GreenPrimary
            isConnecting -> AccentOrange
            else -> CardBorder
        },
        label = "btn_color"
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.VpnLock,
                            contentDescription = null,
                            tint = GreenPrimary,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "MultiBypass",
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { showDiagnosticsDialog = true }) {
                        Icon(
                            Icons.Default.HealthAndSafety,
                            contentDescription = "Сетевой доктор",
                            tint = GreenPrimary
                        )
                    }
                    IconButton(onClick = onNavigateToSettings) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "Настройки",
                            tint = TextSecondary
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
            )
        },
        containerColor = DarkBackground
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(16.dp))

            availableUpdate?.let { info ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = DarkSurface),
                    border = BorderStroke(1.dp, if (info.requiresCleanReinstall) AccentOrange else AccentBlue)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = if (info.requiresCleanReinstall) {
                                "Доступна версия ${info.tagName} с новой подписью"
                            } else {
                                "Доступно обновление ${info.tagName}"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = if (info.requiresCleanReinstall) AccentOrange else AccentBlue
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (info.requiresCleanReinstall) {
                                "Актуальная версия требует переустановки начисто: удалите текущее приложение и установите новый APK."
                            } else {
                                "Нажмите, чтобы загрузить и установить актуальную сборку."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        if (downloadProgress != null) {
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { (downloadProgress ?: 0) / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Загрузка: $downloadProgress%",
                                style = MaterialTheme.typography.bodySmall,
                                color = AccentBlue
                            )
                        } else {
                            Spacer(modifier = Modifier.height(10.dp))
                            Button(
                                onClick = {
                                    if (info.requiresCleanReinstall) {
                                        val targetUrl = info.releaseHtmlUrl.ifBlank { info.downloadUrl }
                                        if (targetUrl.isNotBlank()) {
                                            try {
                                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                                            } catch (_: Exception) {}
                                        }
                                    } else {
                                        AppUpdateManager.downloadAndInstallApk(context, info.downloadUrl)
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (info.requiresCleanReinstall) AccentOrange else AccentBlue
                                )
                            ) {
                                Text(
                                    text = if (info.requiresCleanReinstall) "Скачать на GitHub" else "Обновить до ${info.tagName}",
                                    color = if (info.requiresCleanReinstall) Color.Black else Color.White,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }

            // Main Connect Button
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(180.dp)
                    .clip(CircleShape)
                    .background(buttonColor.copy(alpha = 0.12f))
                    .border(3.dp, buttonColor, CircleShape)
                    .clickable {
                        if (isConnected) {
                            MultiBypassVpnService.stop(context)
                        } else {
                            onRequestVpnPermission()
                        }
                    }
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.PowerSettingsNew,
                        contentDescription = "Подключить",
                        tint = buttonColor,
                        modifier = Modifier.size(56.dp)
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = when {
                            isConnected -> "ПОДКЛЮЧЕНО"
                            isConnecting -> "ПОДКЛЮЧЕНИЕ..."
                            else -> "ПОДКЛЮЧИТЬ"
                        },
                        color = buttonColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Status message
            Text(
                text = when {
                    isConnected -> "Обходы активны: DPI, Telegram и зарубежные сервисы"
                    isConnecting -> "Установка туннеля..."
                    else -> "Нажмите кнопку для активации обхода"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (isConnected) GreenPrimary else TextSecondary
            )

            Spacer(modifier = Modifier.height(20.dp))

            // Pillar 1: SmartHosts Geoblock Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = DarkSurface),
                border = CardDefaults.outlinedCardBorder().copy(brush = androidx.compose.ui.graphics.SolidColor(CardBorder))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Public, contentDescription = null, tint = AccentBlue)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Обход геоблока",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Switch(
                            checked = smartHostsConfig.enabled,
                            onCheckedChange = { isChecked ->
                                repository.updateSmartHostsConfig(smartHostsConfig.copy(enabled = isChecked))
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    if (smartHostsConfig.enabled) {
                        Text(
                            text = "ChatGPT, Claude, Gemini, Adobe, Canva и др.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = AccentBlue
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        val totalCount = if (smartHostsCount > 0) smartHostsCount else smartHostsConfig.domainCount
                        Text(
                            text = if (totalCount > 0) "$totalCount адресов" else "База подключена",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    } else {
                        Text(
                            text = "Отключен (зарубежные сервисы открываются напрямую)",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Pillar 2: Anti-DPI / Tunnel Engine Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = DarkSurface),
                border = CardDefaults.outlinedCardBorder().copy(brush = androidx.compose.ui.graphics.SolidColor(CardBorder))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = tunnelEngine == TunnelEngine.BYEDPI) { onNavigateToAntiDpi() },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Shield, contentDescription = null, tint = AccentOrange)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Обход DPI и туннель",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        if (tunnelEngine == TunnelEngine.BYEDPI) {
                            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = TextSecondary)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Switcher between ByeByeDPI and Opera Proxy
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isByeDpi = tunnelEngine == TunnelEngine.BYEDPI
                        Button(
                            onClick = {
                                if (!isByeDpi) {
                                    repository.setTunnelEngine(TunnelEngine.BYEDPI)
                                    if (vpnStatus == VpnStatus.CONNECTED) {
                                        MultiBypassVpnService.reconnect(context)
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isByeDpi) AccentOrange else DarkSurfaceVariant,
                                contentColor = if (isByeDpi) Color.Black else TextSecondary
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Text("ByeByeDPI", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }

                        val isOpera = tunnelEngine == TunnelEngine.OPERA_PROXY
                        Button(
                            onClick = {
                                if (!isOpera) {
                                    repository.setTunnelEngine(TunnelEngine.OPERA_PROXY)
                                    if (vpnStatus == VpnStatus.CONNECTED) {
                                        MultiBypassVpnService.reconnect(context)
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isOpera) AccentBlue else DarkSurfaceVariant,
                                contentColor = if (isOpera) Color.White else TextSecondary
                            ),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                        ) {
                            Text("Opera Proxy", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    if (tunnelEngine == TunnelEngine.BYEDPI) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onNavigateToAntiDpi() }
                        ) {
                            Text(
                                text = "Стратегия: ${antiDpiConfig.strategy}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = AccentOrange,
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "${antiDpiConfig.domains.size} адресов · Нажмите для настройки стратегий",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary
                            )
                        }
                    } else {
                        Text(
                            text = when {
                                vpnStatus != VpnStatus.CONNECTED -> "○ Готов к запуску (регион: ${operaConfig.country})"
                                isOperaRunning -> "● Активен (регион: ${operaConfig.country})"
                                !operaError.isNullOrBlank() -> "⚠ ${operaError}"
                                else -> "○ Запуск резервного канала..."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (isOperaRunning) GreenPrimary else if (!operaError.isNullOrBlank()) AccentOrange else TextSecondary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf("EU" to "Европа", "AS" to "Азия", "AM" to "Америка").forEach { (code, label) ->
                                val selected = operaConfig.country.equals(code, ignoreCase = true)
                                OutlinedButton(
                                    onClick = {
                                        if (!selected) {
                                            repository.updateOperaConfig(operaConfig.copy(country = code))
                                            if (vpnStatus == VpnStatus.CONNECTED) {
                                                MultiBypassVpnService.reconnect(context)
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, if (selected) AccentBlue else CardBorder),
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 6.dp)
                                ) {
                                    Text(
                                        text = "$code · $label",
                                        fontSize = 11.sp,
                                        color = if (selected) AccentBlue else TextSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "SNI:",
                                style = MaterialTheme.typography.bodySmall,
                                color = TextSecondary,
                                fontSize = 11.sp
                            )
                            listOf("" to "Стандарт", "cdn.yandex.net" to "yandex", "vk.com" to "vk.com").forEach { (sni, label) ->
                                val selected = operaConfig.fakeSni.equals(sni, ignoreCase = true)
                                OutlinedButton(
                                    onClick = {
                                        if (!selected) {
                                            repository.updateOperaConfig(operaConfig.copy(fakeSni = sni))
                                            if (vpnStatus == VpnStatus.CONNECTED) {
                                                MultiBypassVpnService.reconnect(context)
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, if (selected) GreenPrimary else CardBorder),
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.sp,
                                        color = if (selected) GreenPrimary else TextSecondary,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "SmartHosts (геоблок) и белый список РФ работают как раньше.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Transparent Telegram Card (zero-config inside VPN)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = DarkSurface),
                border = CardDefaults.outlinedCardBorder().copy(brush = androidx.compose.ui.graphics.SolidColor(CardBorder))
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Send, contentDescription = null, tint = GreenPrimary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "Telegram (прозрачный)",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Switch(
                            checked = tgConfig.enabled,
                            onCheckedChange = { isChecked ->
                                repository.updateTgConfig(tgConfig.copy(enabled = isChecked))
                                if (vpnStatus == VpnStatus.CONNECTED) {
                                    MultiBypassVpnService.reconnect(context)
                                }
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    val tgActive = tgConfig.enabled && vpnStatus == VpnStatus.CONNECTED &&
                        ((tunnelEngine == TunnelEngine.OPERA_PROXY && isOperaRunning) || isTransparentTgRunning)
                    Text(
                        text = when {
                            !tgConfig.enabled -> "○ Отключен (прямой выход)"
                            vpnStatus != VpnStatus.CONNECTED -> "● Включится автоматически с VPN"
                            tunnelEngine == TunnelEngine.OPERA_PROXY && isOperaRunning ->
                                "● Прозрачный режим через Opera Proxy (${operaConfig.country})"
                            isTransparentTgRunning -> "● Прозрачный WS-туннель активен"
                            else -> "○ Запуск прозрачного моста..."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (tgActive) GreenPrimary else TextSecondary
                    )

                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Трафик Telegram перехватывается внутри VPN напрямую — в самом приложении Telegram прокси больше не нужен.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary,
                        fontSize = 11.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }

    if (showDiagnosticsDialog) {
        com.multibypass.app.ui.components.DiagnosticsDialog(
            onDismissRequest = { showDiagnosticsDialog = false }
        )
    }

    if (showUpdateDialog && availableUpdate != null) {
        val info = availableUpdate!!
        AlertDialog(
            onDismissRequest = { showUpdateDialog = false },
            title = {
                Text(
                    if (info.requiresCleanReinstall) "Требуется переустановка (${info.tagName})"
                    else "Доступно обновление ${info.tagName}"
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (info.requiresCleanReinstall) {
                        Text(
                            text = "В версии ${info.tagName} обновлена подпись разработчика. Для перехода удалите текущую версию приложения и установите новый APK начисто.",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = AccentOrange
                        )
                    }
                    Text(info.releaseNotes, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showUpdateDialog = false
                        if (info.requiresCleanReinstall) {
                            val targetUrl = info.releaseHtmlUrl.ifBlank { info.downloadUrl }
                            if (targetUrl.isNotBlank()) {
                                try {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)))
                                } catch (_: Exception) {}
                            }
                        } else {
                            AppUpdateManager.downloadAndInstallApk(context, info.downloadUrl)
                        }
                    }
                ) {
                    Text(if (info.requiresCleanReinstall) "Открыть релиз" else "Скачать и установить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpdateDialog = false }) {
                    Text("Позже")
                }
            }
        )
    }
}
