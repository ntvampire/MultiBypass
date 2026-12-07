package com.multibypass.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multibypass.app.core.byedpi.ByeDpiController
import com.multibypass.app.core.byedpi.PresetStrategies
import com.multibypass.app.core.byedpi.StrategyTester
import com.multibypass.app.core.vpn.MultiBypassVpnService
import com.multibypass.app.data.model.AntiDpiGroupConfig
import com.multibypass.app.data.model.StrategyTestResult
import com.multibypass.app.data.model.VpnStatus
import com.multibypass.app.data.repository.SettingsRepository
import com.multibypass.app.ui.theme.AccentOrange
import com.multibypass.app.ui.theme.DarkBackground
import com.multibypass.app.ui.theme.DarkSurface
import com.multibypass.app.ui.theme.GreenPrimary
import com.multibypass.app.ui.theme.RedDanger
import com.multibypass.app.ui.theme.TextSecondary
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AntiDpiGroupScreen(
    onNavigateBack: () -> Unit,
    onNavigateToAutoStrategy: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = remember { SettingsRepository.getInstance(context) }
    val antiDpiConfig by repository.antiDpiConfig.collectAsState()
    val lastResults by repository.lastStrategyResults.collectAsState()
    val lastTimestamp by repository.lastStrategyTimestamp.collectAsState()
    val strategyTester = remember { StrategyTester.getInstance(context) }
    val isTesting by strategyTester.isTesting.collectAsState()

    val formattedDate = remember(lastTimestamp) {
        if (lastTimestamp > 0) {
            val sdf = java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault())
            sdf.format(java.util.Date(lastTimestamp))
        } else ""
    }

    BackHandler(onBack = onNavigateBack)

    var newDomainInput by remember { mutableStateOf("") }
    var strategyInput by remember(antiDpiConfig.strategy) { mutableStateOf(antiDpiConfig.strategy) }
    var igStrategyInput by remember(antiDpiConfig.instagramStrategy) { mutableStateOf(antiDpiConfig.instagramStrategy) }
    val hasStrategyChanges = strategyInput.trim() != antiDpiConfig.strategy.trim() ||
        igStrategyInput.trim() != antiDpiConfig.instagramStrategy.trim()
    var showStrategyDialog by remember { mutableStateOf(false) }
    var presetTargetIsInstagram by remember { mutableStateOf(false) }

    var presetStrategies by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(showStrategyDialog) {
        if (showStrategyDialog) {
            presetStrategies = PresetStrategies.loadStrategies(context)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Десинхронизация TCP", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Назад")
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
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(modifier = Modifier.height(12.dp))

            // Strategy Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = DarkSurface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text("YouTube, Discord и общие сервисы:", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(4.dp))
                    OutlinedTextField(
                        value = strategyInput,
                        onValueChange = { strategyInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        singleLine = true
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Text("Instagram и Meta (без disorder):", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Spacer(modifier = Modifier.height(4.dp))
                    OutlinedTextField(
                        value = igStrategyInput,
                        onValueChange = { igStrategyInput = it },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        singleLine = true
                    )

                    if (hasStrategyChanges) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Button(
                            onClick = {
                                val newCfg = antiDpiConfig.copy(
                                    strategy = strategyInput.trim().ifBlank { antiDpiConfig.strategy },
                                    instagramStrategy = igStrategyInput.trim().ifBlank { antiDpiConfig.instagramStrategy }
                                )
                                repository.updateAntiDpiConfig(newCfg)
                                if (MultiBypassVpnService.vpnStatus.value == VpnStatus.CONNECTED) {
                                    scope.launch {
                                        ByeDpiController.start(
                                            strategy = newCfg.strategy,
                                            instagramStrategy = newCfg.instagramStrategy,
                                            separateProfiles = newCfg.separateProfiles
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = GreenPrimary)
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Применить стратегии")
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                presetTargetIsInstagram = false
                                showStrategyDialog = true
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Text("Пресеты YT", fontSize = 12.sp, maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = {
                                presetTargetIsInstagram = true
                                showStrategyDialog = true
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                        ) {
                            Text("Пресеты IG", fontSize = 12.sp, maxLines = 1, softWrap = false)
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = onNavigateToAutoStrategy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = AccentOrange)
                    ) {
                        Icon(Icons.Default.AutoMode, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Автоподбор стратегий", fontSize = 13.sp, maxLines = 1, softWrap = false)
                    }

                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = "💡 Используются раздельные профили десинхронизации: фейк-пакеты для YouTube/Discord и деликатный сплит без disorder для Instagram Stories.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }

            if (isTesting) {
                Spacer(modifier = Modifier.height(14.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = DarkSurface)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = AccentOrange,
                                    strokeWidth = 2.5.dp
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "Идет автоподбор в фоне...",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2
                                )
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            TextButton(
                                onClick = onNavigateToAutoStrategy,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    text = "Открыть",
                                    color = AccentOrange,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Процесс продолжается даже при выключенном экране. Вы можете продолжить пользоваться телефоном.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                }
            } else if (lastResults.isNotEmpty()) {
                Spacer(modifier = Modifier.height(14.dp))
                val best = lastResults.filter { it.isWorking }.minWithOrNull(
                    compareByDescending<StrategyTestResult> { it.successfulSitesCount }.thenBy { it.latencyMs }
                )

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = DarkSurface)
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Результаты автоподбора",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                                if (formattedDate.isNotEmpty()) {
                                    Text(
                                        text = "Проверено: $formattedDate",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TextSecondary
                                    )
                                }
                            }
                            TextButton(onClick = onNavigateToAutoStrategy) {
                                Text("Все пресеты (${lastResults.size})", color = AccentOrange)
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        if (best != null) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = DarkBackground,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Лучший пресет: ${best.latencyMs} мс",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = GreenPrimary
                                        )
                                        Text(
                                            text = "${best.successfulSitesCount}/${best.testedSitesCount} сервисов",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = GreenPrimary
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = best.strategy,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )

                                    if (best.workingServices.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            best.workingServices.forEach { sName ->
                                                val shortName = formatServiceName(sName)
                                                val sLat = best.serviceLatencies[sName]?.let { " ${it}мс" } ?: ""
                                                Surface(
                                                    shape = RoundedCornerShape(6.dp),
                                                    color = GreenPrimary.copy(alpha = 0.15f)
                                                ) {
                                                    Text(
                                                        text = "$shortName$sLat",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = GreenPrimary,
                                                        fontSize = 11.sp,
                                                        fontWeight = FontWeight.SemiBold,
                                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            val isCurrentStrategy = antiDpiConfig.strategy == best.strategy

                            Button(
                                onClick = {
                                    repository.updateAntiDpiConfig(antiDpiConfig.copy(strategy = best.strategy))
                                    if (MultiBypassVpnService.vpnStatus.value == VpnStatus.CONNECTED) {
                                        scope.launch {
                                            ByeDpiController.start(
                                                strategy = best.strategy,
                                                instagramStrategy = antiDpiConfig.instagramStrategy,
                                                separateProfiles = antiDpiConfig.separateProfiles
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isCurrentStrategy) DarkBackground else GreenPrimary
                                ),
                                enabled = !isCurrentStrategy
                            ) {
                                Icon(
                                    if (isCurrentStrategy) Icons.Default.Check else Icons.Default.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = if (isCurrentStrategy) TextSecondary else Color.White
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isCurrentStrategy) "Активна лучшая стратегия" else "Применить лучшую стратегию",
                                    color = if (isCurrentStrategy) TextSecondary else Color.White
                                )
                            }
                        } else {
                            Text(
                                text = "Ни одна стратегия не показала доступность при последней проверке.",
                                style = MaterialTheme.typography.bodySmall,
                                color = RedDanger
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = onNavigateToAutoStrategy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Повторить проверку")
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Domains list
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Адреса и домены (${antiDpiConfig.domains.size}):",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                TextButton(
                    onClick = {
                        repository.updateAntiDpiConfig(antiDpiConfig.copy(domains = AntiDpiGroupConfig().domains))
                        ByeDpiController.ensureHostsFile(context)
                        com.multibypass.app.core.smarthosts.SmartHostsDnsRelay.clearAntiDpiCache()
                        if (MultiBypassVpnService.vpnStatus.value == VpnStatus.CONNECTED) {
                            scope.launch {
                                ByeDpiController.start(
                                    strategy = antiDpiConfig.strategy,
                                    instagramStrategy = antiDpiConfig.instagramStrategy,
                                    separateProfiles = antiDpiConfig.separateProfiles
                                )
                            }
                        }
                    }
                ) {
                    Text("Сброс")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newDomainInput,
                    onValueChange = { newDomainInput = it },
                    placeholder = { Text("Добавить домен (напр. youtube.com)") },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true
                )
                Spacer(modifier = Modifier.width(8.dp))
                IconButton(
                    onClick = {
                        val trimmed = newDomainInput.trim().lowercase()
                        if (trimmed.isNotBlank() && !antiDpiConfig.domains.contains(trimmed)) {
                            repository.updateAntiDpiConfig(antiDpiConfig.copy(domains = antiDpiConfig.domains + trimmed))
                            ByeDpiController.ensureHostsFile(context)
                            com.multibypass.app.core.smarthosts.SmartHostsDnsRelay.clearAntiDpiCache()
                            if (MultiBypassVpnService.vpnStatus.value == VpnStatus.CONNECTED) {
                                scope.launch {
                                    ByeDpiController.start(
                                        strategy = antiDpiConfig.strategy,
                                        instagramStrategy = antiDpiConfig.instagramStrategy,
                                        separateProfiles = antiDpiConfig.separateProfiles
                                    )
                                }
                            }
                            newDomainInput = ""
                        }
                    },
                    modifier = Modifier.size(50.dp)
                ) {
                    Icon(Icons.Default.AddCircle, contentDescription = "Добавить", tint = AccentOrange, modifier = Modifier.size(36.dp))
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            antiDpiConfig.domains.forEach { domain ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp),
                    shape = RoundedCornerShape(10.dp),
                    colors = CardDefaults.cardColors(containerColor = DarkSurface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(domain, style = MaterialTheme.typography.bodyMedium)
                        IconButton(
                            onClick = {
                                repository.updateAntiDpiConfig(antiDpiConfig.copy(domains = antiDpiConfig.domains - domain))
                                ByeDpiController.ensureHostsFile(context)
                                com.multibypass.app.core.smarthosts.SmartHostsDnsRelay.clearAntiDpiCache()
                                if (MultiBypassVpnService.vpnStatus.value == VpnStatus.CONNECTED) {
                                    scope.launch {
                                        ByeDpiController.start(
                                            strategy = antiDpiConfig.strategy,
                                            instagramStrategy = antiDpiConfig.instagramStrategy,
                                            separateProfiles = antiDpiConfig.separateProfiles
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Удалить", tint = TextSecondary)
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(30.dp))
        }
    }

    // Strategy Picker Dialog
    if (showStrategyDialog) {
        val targetTitle = if (presetTargetIsInstagram) "Пресет для Instagram / Meta" else "Пресет для YouTube / Discord"
        AlertDialog(
            onDismissRequest = { showStrategyDialog = false },
            title = { Text(targetTitle) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    presetStrategies.forEach { strat ->
                        Text(
                            text = strat,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val newCfg = if (presetTargetIsInstagram) {
                                        antiDpiConfig.copy(instagramStrategy = strat)
                                    } else {
                                        antiDpiConfig.copy(strategy = strat)
                                    }
                                    repository.updateAntiDpiConfig(newCfg)
                                    if (MultiBypassVpnService.vpnStatus.value == VpnStatus.CONNECTED) {
                                        scope.launch {
                                            ByeDpiController.start(
                                                strategy = newCfg.strategy,
                                                instagramStrategy = newCfg.instagramStrategy,
                                                separateProfiles = newCfg.separateProfiles
                                            )
                                        }
                                    }
                                    showStrategyDialog = false
                                }
                                .padding(vertical = 10.dp)
                        )
                        HorizontalDivider(color = DarkSurface)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showStrategyDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }
}

private fun formatServiceName(name: String): String = when (name.trim().lowercase()) {
    "youtube", "yt" -> "YT"
    "youtube video", "ytv" -> "YTV"
    "instagram", "ig" -> "IG"
    "facebook", "fb" -> "FB"
    else -> name
}
