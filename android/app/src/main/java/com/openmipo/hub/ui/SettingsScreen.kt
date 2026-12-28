package com.openmipo.hub.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.openmipo.hub.R
import com.openmipo.hub.core.BackendMode
import com.openmipo.hub.core.EmailValidator
import com.openmipo.hub.core.QrCodeEncoder
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.ui.components.MipoCard
import com.openmipo.hub.ui.components.MipoPill
import com.openmipo.hub.ui.theme.MipoBackdropBrush
import com.openmipo.hub.ui.theme.MipoHeroBrush
import com.openmipo.hub.ui.theme.MipoPalette
import kotlinx.coroutines.launch

/**
 * Settings — QR handoff to the LAN Web Admin (:8080) plus essential phone settings
 * (default Home clock app, home name, SOS visibility, app language, permissions).
 */

@Composable
fun SettingsScreen(
    config: WatcherConfig,
    readiness: SystemReadiness,
    webAdminPin: String,
    lanUrlProvider: () -> String,
    qrLoginUrlProvider: (Boolean) -> String,
    onRequestDefaultHomeLauncher: () -> Unit,
    onOpenHomeLauncherSettings: () -> Unit,
    onRequestCameraPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenFullScreenIntentSettings: () -> Unit,
    onSaveConfig: (WatcherConfig) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    var revealPin by remember { mutableStateOf(false) }
    var qrVersion by remember { mutableIntStateOf(0) }
    var homeName by remember(config.deviceId) { mutableStateOf(config.deviceId) }
    var languageMenuExpanded by remember { mutableStateOf(false) }
    var savedBanner by remember { mutableStateOf("") }
    val qrLoginUrl = remember(qrVersion) { qrLoginUrlProvider(qrVersion > 0) }
    val qrMatrix = remember(qrLoginUrl) {
        runCatching { QrCodeEncoder.encode(qrLoginUrl) }.getOrNull()
    }

    val missingPermissions = listOfNotNull(
        if (!readiness.cameraGranted) Triple(stringResource(R.string.perm_camera), stringResource(R.string.perm_grant), onRequestCameraPermission) else null,
        if (!readiness.notificationsGranted) Triple(stringResource(R.string.perm_notifications), stringResource(R.string.perm_allow), onRequestNotificationPermission) else null,
        if (!readiness.fullScreenIntentGranted) Triple(stringResource(R.string.perm_full_screen), stringResource(R.string.perm_enable), onOpenFullScreenIntentSettings) else null,
        if (!readiness.batteryOptimizationIgnored) Triple(stringResource(R.string.perm_battery), stringResource(R.string.perm_allow), onOpenBatterySettings) else null,
    )

    val languageOptions = listOf(
        "" to stringResource(R.string.lang_system),
        "en" to "English",
        "zh" to "简体中文",
    )
    val selectedLangLabel = languageOptions.firstOrNull { it.first == config.appLanguage }?.second
        ?: stringResource(R.string.lang_system)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MipoBackdropBrush)
            .verticalScroll(scrollState)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.nav_settings),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.ExtraBold,
            color = MipoPalette.InkPrimary,
        )

        // QR & Browser Management Hero Card (Primary Phone Scan OR Desktop Browser)
        MipoCard(
            shape = RoundedCornerShape(32.dp),
            borderColor = MipoPalette.SageBorder.copy(alpha = 0.7f),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MipoHeroBrush)
                    .padding(horizontal = 22.dp, vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(MipoPalette.HoneySoft)
                            .border(2.dp, MipoPalette.SageBorder, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.mipo_bear_relieved),
                            contentDescription = stringResource(R.string.nav_settings),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(38.dp),
                        )
                    }
                    Text(
                        text = stringResource(R.string.pc_setup_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MipoPalette.InkPrimary,
                    )
                }
                Text(
                    text = stringResource(R.string.pc_setup_desc),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    color = MipoPalette.InkMuted,
                )

                // Scannable LAN QR Code (Pure-Kotlin ISO/IEC 18004, crisp quiet zone)
                if (qrMatrix != null) {
                    Box(
                        modifier = Modifier
                            .size(196.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.White)
                            .border(2.dp, MipoPalette.SageBorder, RoundedCornerShape(20.dp))
                            .padding(14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val quiet = 2
                            val totalModules = qrMatrix.size + quiet * 2
                            val cell = minOf(size.width, size.height) / totalModules.toFloat()
                            val offsetX = (size.width - cell * totalModules) / 2f
                            val offsetY = (size.height - cell * totalModules) / 2f
                            for (r in 0 until qrMatrix.size) {
                                for (c in 0 until qrMatrix.size) {
                                    if (qrMatrix.isDark(r, c)) {
                                        drawRect(
                                            color = Color(0xFF1F1C19),
                                            topLeft = Offset(
                                                x = offsetX + (c + quiet) * cell,
                                                y = offsetY + (r + quiet) * cell,
                                            ),
                                            size = Size(cell + 0.5f, cell + 0.5f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.qr_auto_login_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MipoPalette.SageDark,
                    )
                    TextButton(
                        onClick = { qrVersion += 1 },
                        modifier = Modifier.align(Alignment.End),
                    ) {
                        Text("↻ " + stringResource(R.string.qr_refresh_btn), color = MipoPalette.SageDark)
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(MipoPalette.DustyBlueSoft)
                        .padding(vertical = 10.dp, horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = lanUrlProvider(),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.titleSmall,
                        color = MipoPalette.DustyBlueDark,
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MipoPalette.OatBackground)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = stringResource(R.string.pc_pin_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = MipoPalette.InkMuted,
                        )
                        Text(
                            text = if (revealPin) webAdminPin else "••••••",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    TextButton(onClick = { revealPin = !revealPin }) {
                        Text(
                            text = if (revealPin) stringResource(R.string.btn_hide) else stringResource(R.string.btn_reveal),
                            color = MipoPalette.SageDark,
                        )
                    }
                }
            }
        }

        // Essential Local Phone Settings (Launcher, Home Name, Companion Clock SOS, Dropdown Language)
        MipoCard(
            shape = RoundedCornerShape(28.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "⚙️ " + stringResource(R.string.phone_quick_title),
                    style = MaterialTheme.typography.titleSmall,
                )

                // Default Home Clock Launcher One-Tap Confirmation (plus easy switch-back)
                if (readiness.isDefaultHomeLauncher) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MipoPalette.SageSoft)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "✓ " + stringResource(R.string.launcher_active),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MipoPalette.SageDark,
                        )
                        OutlinedButton(
                            onClick = onOpenHomeLauncherSettings,
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.btn_switch_launcher),
                                style = MaterialTheme.typography.labelMedium,
                                color = MipoPalette.SageDark,
                            )
                        }
                    }
                } else {
                    Button(
                        onClick = onRequestDefaultHomeLauncher,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = MipoPalette.SagePrimary),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "🕰️ " + stringResource(R.string.btn_confirm_launcher),
                            color = Color.White,
                        )
                    }
                }

                // Home Name (retained on both phone and Web Admin)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = homeName,
                        onValueChange = { homeName = it },
                        label = { Text(stringResource(R.string.home_name_label)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        onClick = {
                            val clean = homeName.trim().ifBlank { WatcherConfig.DEFAULT_HUB_NAME }
                            onSaveConfig(config.copy(deviceId = clean))
                            savedBanner = clean
                        },
                        shape = RoundedCornerShape(14.dp),
                    ) {
                        Text(stringResource(R.string.btn_save))
                    }
                }

                // Companion Clock SOS toggle (retained on both phone and Web Admin)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.toggle_sos),
                        style = MaterialTheme.typography.bodySmall,
                        color = MipoPalette.InkPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(
                        checked = config.showSosButtonOnGuardScreen,
                        onCheckedChange = { onSaveConfig(config.copy(showSosButtonOnGuardScreen = it)) },
                    )
                }

                HorizontalDivider(color = MipoPalette.CardBorder)

                // Compact Dropdown Language Selector (Follow Phone + 9 Languages)
                Box(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MipoPalette.OatBackground)
                            .border(1.dp, MipoPalette.CardBorder, RoundedCornerShape(14.dp))
                            .clickable { languageMenuExpanded = true }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "🌐 " + stringResource(R.string.language_label),
                                style = MaterialTheme.typography.labelSmall,
                                color = MipoPalette.InkMuted,
                            )
                            Text(
                                text = selectedLangLabel,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MipoPalette.InkPrimary,
                            )
                        }
                        Text(
                            text = "▾",
                            style = MaterialTheme.typography.titleMedium,
                            color = MipoPalette.SageDark,
                        )
                    }

                    DropdownMenu(
                        expanded = languageMenuExpanded,
                        onDismissRequest = { languageMenuExpanded = false },
                        modifier = Modifier.background(MipoPalette.CardWhite),
                    ) {
                        for ((code, label) in languageOptions) {
                            val isSelected = config.appLanguage == code
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (isSelected) "✓  $label" else label,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) MipoPalette.SageDark else MipoPalette.InkPrimary,
                                    )
                                },
                                onClick = {
                                    languageMenuExpanded = false
                                    if (config.appLanguage != code) {
                                        onSaveConfig(config.copy(appLanguage = code, alertLanguage = code))
                                        savedBanner = label
                                    }
                                },
                            )
                        }
                    }
                }

                if (savedBanner.isNotBlank()) {
                    Text(
                        text = stringResource(R.string.home_name_saved, savedBanner),
                        style = MaterialTheme.typography.labelMedium,
                        color = MipoPalette.SageDark,
                    )
                }
            }
        }

        // Only surface missing permissions if any remain (zero clutter once Ready!)
        if (missingPermissions.isNotEmpty()) {
            MipoCard(
                shape = RoundedCornerShape(24.dp),
                containerColor = MipoPalette.OrangeSoft,
                borderColor = MipoPalette.OrangeFlower.copy(alpha = 0.4f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.perm_needed_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MipoPalette.OrangeText,
                    )
                    for ((label, cta, action) in missingPermissions) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(text = label, style = MaterialTheme.typography.bodySmall, color = MipoPalette.InkPrimary)
                            OutlinedButton(onClick = action) { Text(cta) }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}
