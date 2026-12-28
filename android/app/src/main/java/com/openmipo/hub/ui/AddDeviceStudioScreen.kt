package com.openmipo.hub.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.openmipo.hub.R
import com.openmipo.hub.core.CameraLensFacing
import com.openmipo.hub.core.DiscoveredDeviceKind
import com.openmipo.hub.core.DiscoveredLanDevice
import com.openmipo.hub.core.LanDeviceDeduplicator
import com.openmipo.hub.core.RtspCameraConfig
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.service.PreviewVisionController
import com.openmipo.hub.ui.components.MipoPill
import com.openmipo.hub.ui.theme.MipoBackdropBrush
import com.openmipo.hub.ui.theme.MipoPalette
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Tab 2 — "家里设备 / Home Spaces & Devices":
 * Clean Apple-Home-style room cards + single deduplicated `+ Add a New Home Device` flow.
 * - External LAN cameras take top priority and automatically put the built-in trial lens to rest.
 * - Auto-discovery flags already-added devices (`✓ Added (<Room>)`) so duplicates cannot be added.
 * - Each camera card opens pure Live 17-Point Angle Check directly (no duplicate preview cards).
 */
@Composable
fun AddDeviceStudioScreen(
    config: WatcherConfig,
    watcherRunning: Boolean,
    hasCameraPermission: Boolean,
    onRequestCameraPermission: () -> Unit,
    onOpenLive17PtPreview: (rtspCameraId: String?) -> Unit,
    onSaveConfig: (WatcherConfig) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    var scanning by remember { mutableStateOf(false) }
    var scanCompleted by remember { mutableStateOf(false) }
    var discoveredDevices by remember { mutableStateOf<List<DiscoveredLanDevice>>(emptyList()) }
    var selectedDiscovered by remember { mutableStateOf<DiscoveredLanDevice?>(null) }
    var connectRoomName by remember { mutableStateOf("Living Room") }
    var connectUser by remember { mutableStateOf("") }
    var connectPass by remember { mutableStateOf("") }

    var showBuyGuide by remember { mutableStateOf(false) }
    var showBrandTriage by remember { mutableStateOf(false) }
    var selectedBrandGuide by remember { mutableStateOf<String?>(null) }
    var statusText by remember { mutableStateOf("") }
    var statusOk by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }

    fun runLanScan() {
        scanning = true
        scanCompleted = false
        statusText = ""
        scope.launch {
            try {
                val results = PreviewVisionController.discoverLanDevices(context, timeoutMs = 3_800L)
                discoveredDevices = results
                scanCompleted = true
                val newCount = results.count { LanDeviceDeduplicator.findExistingMatch(it, config.rtspCameras) == null }
                if (newCount == 0) {
                    showBrandTriage = true
                }
            } finally {
                scanning = false
            }
        }
    }

    // Connect Newly Discovered Camera Dialog (Only Room + Username + Password — zero IP/URL typing!)
    selectedDiscovered?.let { dev ->
        AlertDialog(
            onDismissRequest = { selectedDiscovered = null },
            title = { Text("Connect ${dev.displayName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Found on your Wi-Fi! Name the room and enter the camera account you set in the ${dev.brand} app.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        value = connectRoomName,
                        onValueChange = { connectRoomName = it },
                        label = { Text("Room Name (e.g. Living Room)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = connectUser,
                        onValueChange = { connectUser = it },
                        label = { Text("Camera Username") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = connectPass,
                        onValueChange = { connectPass = it },
                        label = { Text("Camera Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy,
                    onClick = {
                        val existing = LanDeviceDeduplicator.findExistingMatch(dev, config.rtspCameras)
                        if (existing != null) {
                            selectedDiscovered = null
                            statusOk = true
                            statusText = "Already added as ${existing.name}."
                            return@Button
                        }
                        busy = true
                        scope.launch {
                            try {
                                val resolvedUrl = PreviewVisionController.resolveRtspUrl(
                                    context = context,
                                    device = dev,
                                    username = connectUser,
                                    password = connectPass,
                                )
                                val newCam = RtspCameraConfig(
                                    id = UUID.randomUUID().toString().take(8),
                                    name = connectRoomName.trim().ifBlank { dev.displayName },
                                    rtspUrl = resolvedUrl,
                                    enabled = true,
                                    hardwareUuid = dev.hardwareUuid,
                                )
                                val updatedList = config.rtspCameras + newCam
                                onSaveConfig(
                                    config.copy(
                                        rtspCameras = updatedList,
                                        rtspUrl = updatedList.firstOrNull { it.enabled }?.rtspUrl.orEmpty(),
                                    ),
                                )
                                selectedDiscovered = null
                                connectUser = ""
                                connectPass = ""
                                statusOk = true
                                statusText = "Connected ${newCam.name}! Tap 17-Pt Angle Check to confirm the room view."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text("Connect")
                }
            },
            dismissButton = {
                TextButton(onClick = { selectedDiscovered = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    val hasEnabledExternalCamera = config.activeRtspCameras().isNotEmpty()
    val activeCount = (if (config.useBuiltInCamera && !hasEnabledExternalCamera) 1 else 0) + config.activeRtspCameras().size

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MipoBackdropBrush)
            .verticalScroll(scrollState)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.devices_header),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.ExtraBold,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 8.dp),
            )
            MipoPill(
                text = stringResource(R.string.devices_connected_count, activeCount),
                containerColor = MipoPalette.SageSoft,
                contentColor = MipoPalette.SageDark,
            )
        }

        // 1. Connected Home Room Cameras (Top Priority — no per-camera pause switch; Remove to disconnect)
        for (cam in config.rtspCameras) {
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MipoPalette.CardWhite),
                border = BorderStroke(1.dp, if (watcherRunning) MipoPalette.SageBorder else MipoPalette.CardBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(text = "📷 ${cam.name}", style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = if (watcherRunning) {
                                "● " + stringResource(R.string.cam_card_active)
                            } else {
                                "○ " + stringResource(R.string.cam_card_paused)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (watcherRunning) MipoPalette.SageDark else MipoPalette.InkMuted,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { onOpenLive17PtPreview(cam.id) },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("👁️ " + stringResource(R.string.btn_preview_17pt), color = MipoPalette.DustyBlueDark)
                        }
                        TextButton(
                            onClick = {
                                val remaining = config.rtspCameras.filterNot { it.id == cam.id }
                                onSaveConfig(
                                    config.copy(
                                        rtspCameras = remaining,
                                        rtspUrl = remaining.firstOrNull { it.enabled }?.rtspUrl.orEmpty(),
                                    ),
                                )
                            },
                        ) {
                            Text(stringResource(R.string.btn_remove), color = MipoPalette.AlertRed)
                        }
                    }
                }
            }
        }

        // 2. Built-in Phone Camera (Clearly positioned as Zero-Cost Trial Card; rests whenever an external camera is active!)
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = if (hasEnabledExternalCamera) MipoPalette.OatBackground else MipoPalette.CardWhite,
            ),
            border = BorderStroke(
                1.dp,
                if (config.useBuiltInCamera && !hasEnabledExternalCamera) MipoPalette.SageBorder else MipoPalette.CardBorder,
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "📱 " + stringResource(R.string.phone_cam_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = if (hasEnabledExternalCamera) MipoPalette.InkMuted else MipoPalette.InkPrimary,
                        )
                        Text(
                            text = when {
                                hasEnabledExternalCamera -> stringResource(R.string.phone_cam_blocked_desc)
                                !config.useBuiltInCamera -> stringResource(R.string.phone_cam_off_desc)
                                config.cameraLensFacing == CameraLensFacing.FRONT -> stringResource(R.string.phone_cam_front_desc)
                                else -> stringResource(R.string.phone_cam_back_desc)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MipoPalette.InkMuted,
                        )
                    }
                    Switch(
                        checked = config.useBuiltInCamera && !hasEnabledExternalCamera,
                        enabled = !hasEnabledExternalCamera,
                        onCheckedChange = { enabled ->
                            if (!hasEnabledExternalCamera) {
                                if (enabled && !hasCameraPermission) {
                                    onRequestCameraPermission()
                                }
                                onSaveConfig(config.copy(useBuiltInCamera = enabled))
                            }
                        },
                    )
                }
                if (config.useBuiltInCamera && !hasEnabledExternalCamera) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = config.cameraLensFacing == CameraLensFacing.FRONT,
                                onClick = {
                                    onSaveConfig(config.copy(useBuiltInCamera = true, cameraLensFacing = CameraLensFacing.FRONT))
                                },
                                label = { Text(stringResource(R.string.phone_cam_front_btn)) },
                            )
                            FilterChip(
                                selected = config.cameraLensFacing == CameraLensFacing.BACK,
                                onClick = {
                                    onSaveConfig(config.copy(useBuiltInCamera = true, cameraLensFacing = CameraLensFacing.BACK))
                                },
                                label = { Text(stringResource(R.string.phone_cam_back_btn)) },
                            )
                        }
                        OutlinedButton(
                            onClick = { onOpenLive17PtPreview(null) },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text("👁️ " + stringResource(R.string.btn_preview_17pt), color = MipoPalette.DustyBlueDark)
                        }
                    }
                }
            }
        }

        // 3. Single Unified "+ Add a New Home Device" Card (Deduplicated LAN Scan + Collapsible Guides)
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = MipoPalette.CardWhite),
            border = BorderStroke(1.dp, MipoPalette.SageBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "+ " + stringResource(R.string.zone_studio_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MipoPalette.InkPrimary,
                )

                // Auto-Discover Existing Home Cameras & Future Sensors
                Button(
                    enabled = !scanning,
                    onClick = { runLanScan() },
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MipoPalette.SageAction),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "📡 " + stringResource(R.string.action_discover_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = Color.White,
                            )
                            Text(
                                text = stringResource(R.string.action_discover_desc),
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.White.copy(alpha = 0.9f),
                            )
                        }
                        Text(
                            text = if (scanning) stringResource(R.string.action_scanning) else stringResource(R.string.action_scan),
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                }

                // Deduplicated Discovery Results: New devices first, already-added devices muted & locked!
                if (discoveredDevices.isNotEmpty()) {
                    val annotated = discoveredDevices
                        .map { dev -> dev to LanDeviceDeduplicator.findExistingMatch(dev, config.rtspCameras) }
                        .sortedBy { (_, existing) -> existing != null }
                    val newCount = annotated.count { it.second == null }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(MipoPalette.SageSoft)
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = if (newCount > 0) {
                                "Found ${annotated.size} device(s) on your Wi-Fi ($newCount new):"
                            } else {
                                "Found ${annotated.size} device(s) — all already connected:"
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MipoPalette.SageDark,
                        )
                        for ((dev, existingCam) in annotated) {
                            val isAdded = existingCam != null
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isAdded) MipoPalette.OatBackground else MipoPalette.CardWhite)
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    val icon = if (dev.kind == DiscoveredDeviceKind.ESPHOME_SENSOR) "🛡️" else "📷"
                                    Text(
                                        text = "$icon ${dev.displayName}",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isAdded) MipoPalette.InkMuted else MipoPalette.InkPrimary,
                                    )
                                    Text(
                                        text = "${dev.brand} · ${dev.ip}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MipoPalette.InkMuted,
                                    )
                                }
                                if (isAdded) {
                                    MipoPill(
                                        text = "✓ " + stringResource(R.string.badge_already_added, existingCam!!.name),
                                        containerColor = MipoPalette.SageSoft,
                                        contentColor = MipoPalette.SageDark,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                    )
                                } else {
                                    Button(
                                        onClick = {
                                            connectRoomName = dev.displayName
                                            selectedDiscovered = dev
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = MipoPalette.SageAction),
                                    ) {
                                        Text("Add", color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                } else if (scanCompleted) {
                    Text(
                        text = "No new local cameras replied yet. Pick your camera brand below for a quick 3-step guide:",
                        style = MaterialTheme.typography.bodySmall,
                        color = MipoPalette.OatBlushText,
                    )
                }

                // Brand Triage Guide (Collapsible unless scan found 0 new devices)
                if (showBrandTriage || scanCompleted) {
                    val brands = listOf("Tapo", "Reolink", "Wyze", "Eufy", "Ring / Nest / Blink")
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        brands.take(3).forEach { b ->
                            FilterChip(
                                selected = selectedBrandGuide == b,
                                onClick = { selectedBrandGuide = b },
                                label = { Text(b) },
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        brands.drop(3).forEach { b ->
                            FilterChip(
                                selected = selectedBrandGuide == b,
                                onClick = { selectedBrandGuide = b },
                                label = { Text(b) },
                            )
                        }
                    }
                    selectedBrandGuide?.let { brand ->
                        val guideMsg = when (brand) {
                            "Tapo" -> "In the Tapo app: Device Settings → Advanced Settings → Camera Account → turn ON and create a username & password. Then tap Scan above!"
                            "Reolink" -> "In the Reolink app: Settings → Network → Advanced → Server Settings → turn ON RTSP & ONVIF. Then tap Scan above!"
                            "Wyze" -> "Update your Wyze Cam v3/v4 to the latest official firmware, open Advanced Settings → enable RTSP, then tap Scan above."
                            "Eufy" -> "On supported plug-in Eufy Indoor Cams: Settings → Storage → NAS (RTSP) → turn ON. Battery Eufy models do not support local streaming."
                            else -> "Ring, Google Nest, Blink, and battery-only cameras lock video inside their own cloud, so Mipo cannot connect to them. Keep using this spare phone for free, or add a \$25 plug-in Tapo/Reolink camera anytime!"
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MipoPalette.HoneySoft),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(text = "$brand Quick Guide", style = MaterialTheme.typography.labelMedium, color = MipoPalette.HoneyText)
                                Text(text = guideMsg, style = MaterialTheme.typography.bodySmall, color = MipoPalette.InkPrimary)
                                if (brand != "Ring / Nest / Blink") {
                                    TextButton(onClick = { runLanScan() }) {
                                        Text("I turned it on — Scan Again", color = MipoPalette.SageDark, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }

                // Buying a New Camera? Collapsible 2 Easy Picks
                Card(
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MipoPalette.OatBlush),
                    border = BorderStroke(1.dp, MipoPalette.OatBlushBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showBuyGuide = !showBuyGuide },
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "🛒 " + stringResource(R.string.action_buy_guide_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MipoPalette.OatBlushText,
                        )
                        Text(
                            text = stringResource(R.string.action_buy_guide_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MipoPalette.OatBlushText,
                        )
                        if (showBuyGuide) {
                            Text(
                                text = stringResource(R.string.buy_guide_details),
                                style = MaterialTheme.typography.bodySmall,
                                color = MipoPalette.InkPrimary,
                            )
                        }
                    }
                }
            }
        }

        if (statusText.isNotBlank()) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (statusOk) MipoPalette.SageSoft else MipoPalette.AlertRedSoft,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (statusOk) MipoPalette.SageDark else Color(0xFF8B1D1D),
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
    }
}
