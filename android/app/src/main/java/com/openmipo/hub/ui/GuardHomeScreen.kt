package com.openmipo.hub.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.openmipo.hub.R
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.service.WatcherUiState
import com.openmipo.hub.ui.components.MipoCard
import com.openmipo.hub.ui.components.MipoPill
import com.openmipo.hub.ui.theme.MipoBackdropBrush
import com.openmipo.hub.ui.theme.MipoHeroBrush
import com.openmipo.hub.ui.theme.MipoPalette
import java.io.File
import java.util.Locale

private class LocalPretendFallVideoContract(
    private val maxSeconds: Int = 25,
) : ActivityResultContracts.CaptureVideo() {
    override fun createIntent(context: Context, input: Uri): Intent =
        super.createIntent(context, input).apply {
            putExtra(MediaStore.EXTRA_DURATION_LIMIT, maxSeconds)
        }
}

/**
 * Tab 1 — Today ("今日") in Mipo's natural palette.
 * Includes the built-in Today at a Glance card and a purely local 25-second practice-fall sandbox
 * that never sends real alerts or pollutes care events. The 5-step journey is intentionally hidden for now.
 */
@Composable
fun GuardHomeScreen(
    uiState: WatcherUiState,
    config: WatcherConfig,
    hasCameraPermission: Boolean,
    onRequestCameraPermission: () -> Unit,
    onOpenBedsideClock: () -> Unit,
    onStartCare: () -> Unit,
    onPauseCare: () -> Unit,
    onOpenAddDevice: () -> Unit,
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    var showRecordGuide by remember { mutableStateOf(false) }
    var pendingRecordFile by remember { mutableStateOf<File?>(null) }
    var recordedVideoUri by remember { mutableStateOf<Uri?>(null) }
    var sandboxStatus by remember { mutableStateOf("") }

    val captureVideoLauncher = rememberLauncherForActivityResult(
        contract = LocalPretendFallVideoContract(25),
    ) { saved ->
        val f = pendingRecordFile
        if (saved && f != null && f.exists() && f.length() > 0L) {
            recordedVideoUri = Uri.fromFile(f)
            sandboxStatus = ""
        }
    }

    fun launchLocalPretendFallTest() {
        if (!hasCameraPermission) {
            onRequestCameraPermission()
            return
        }
        if (uiState.isRunning && config.useBuiltInCamera) {
            onPauseCare()
        }
        try {
            val outDir = File(context.cacheDir, "recorded_tests").apply { mkdirs() }
            val file = File(outDir, "mipo_test_${System.currentTimeMillis()}.mp4")
            pendingRecordFile = file
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            captureVideoLauncher.launch(uri)
        } catch (e: Exception) {
            sandboxStatus = "Unable to open camera recorder on this phone (${e.javaClass.simpleName})."
        }
    }

    if (showRecordGuide) {
        AlertDialog(
            onDismissRequest = { showRecordGuide = false },
            title = { Text(stringResource(R.string.selftest_cta_title)) },
            text = {
                Text(
                    text = stringResource(R.string.pretend_fall_guide),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showRecordGuide = false
                        launchLocalPretendFallTest()
                    },
                ) {
                    Text(stringResource(R.string.action_record_cta))
                }
            },
            dismissButton = {
                TextButton(onClick = { showRecordGuide = false }) {
                    Text(stringResource(R.string.btn_cancel))
                }
            },
        )
    }

    val pulse = rememberInfiniteTransition(label = "carePulse")
    val ringScale by pulse.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(tween(2200), RepeatMode.Reverse),
        label = "ringScale",
    )

    val activeViews = (if (config.useBuiltInCamera) 1 else 0) + config.activeRtspCameras().size
    val displayDays = maxOf(1, config.cloudActiveDays)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MipoBackdropBrush)
            .verticalScroll(scrollState)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Top minimal status row matching PM v2.0 prototype
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.weight(1f),
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = MipoPalette.InkPrimary,
                )
            }
            MipoPill(
                text = when {
                    uiState.isRunning -> "● " + stringResource(R.string.status_protecting, activeViews.coerceAtLeast(1))
                    activeViews == 0 -> "○ " + stringResource(R.string.status_clock_only)
                    else -> "○ " + stringResource(R.string.status_ready)
                },
                containerColor = if (uiState.isRunning) MipoPalette.SageSoft else MipoPalette.OatBlush,
                contentColor = if (uiState.isRunning) MipoPalette.SageDark else MipoPalette.OatBlushText,
            )
        }

        // Main "All Calm" hero card with Mipo patchwork bear
        MipoCard(
            modifier = Modifier.fillMaxWidth(),
            borderColor = MipoPalette.SageBorder.copy(alpha = 0.7f),
            shape = RoundedCornerShape(32.dp),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MipoHeroBrush)
                    .padding(horizontal = 22.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier.size(138.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(138.dp)
                            .clip(CircleShape)
                            .background(MipoPalette.SageSoft.copy(alpha = 0.35f)),
                    )
                    Box(
                        modifier = Modifier
                            .size(122.dp)
                            .scale(ringScale)
                            .clip(CircleShape)
                            .border(3.dp, MipoPalette.SageBorder, CircleShape)
                            .background(MipoPalette.HoneySoft),
                    )
                    Image(
                        painter = painterResource(id = R.drawable.mipo_bear_wave),
                        contentDescription = "Mipo",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(106.dp),
                    )
                }

                Text(
                    text = stringResource(R.string.care_card_all_clear, config.deviceId),
                    style = MaterialTheme.typography.titleLarge,
                    textAlign = TextAlign.Center,
                )

                Text(
                    text = stringResource(R.string.care_card_subtitle_days, displayDays),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    color = MipoPalette.InkMuted,
                )

                Button(
                    onClick = onOpenBedsideClock,
                    shape = RoundedCornerShape(18.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MipoPalette.SageAction,
                        contentColor = Color.White,
                    ),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    Text(
                        text = "🕰️  " + stringResource(R.string.btn_open_clock),
                        style = MaterialTheme.typography.titleSmall,
                        color = Color.White,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    TextButton(
                        onClick = {
                            when {
                                uiState.isRunning -> onPauseCare()
                                activeViews == 0 -> onOpenAddDevice()
                                else -> onStartCare()
                            }
                        },
                    ) {
                        Text(
                            text = when {
                                uiState.isRunning -> stringResource(R.string.btn_pause_care)
                                activeViews == 0 -> "+ " + stringResource(R.string.btn_add_camera_first)
                                else -> stringResource(R.string.btn_start_care)
                            },
                            color = if (activeViews == 0) MipoPalette.SageDark else MipoPalette.InkMuted,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
            }
        }

        // Built-in Daily Peace Pulse Card (Free from Day 1 — future-ready for daily rhythm sensors)
        MipoCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "☀️ " + stringResource(R.string.daily_pulse_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MipoPalette.InkPrimary,
                    )
                    MipoPill(
                        text = "🔥 " + stringResource(R.string.daily_pulse_streak, displayDays),
                        containerColor = MipoPalette.SageSoft,
                        contentColor = MipoPalette.SageDark,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MipoPalette.OatBackground)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = uiState.lastAlertSummary.ifBlank { stringResource(R.string.daily_pulse_calm) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MipoPalette.InkMuted,
                    )
                }
            }
        }

        // Purely local 25-second practice-fall sandbox (never alerts family or writes events)
        MipoCard(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(26.dp))
                .clickable { showRecordGuide = true },
            containerColor = MipoPalette.HoneySoft,
            borderColor = MipoPalette.HoneyBorder,
            shape = RoundedCornerShape(26.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(MipoPalette.CardWhite.copy(alpha = 0.72f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.mipo_bear_scan),
                        contentDescription = "Pretend fall test",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(50.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "🎬 " + stringResource(R.string.selftest_cta_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = MipoPalette.HoneyText,
                    )
                    Text(
                        text = stringResource(R.string.selftest_cta_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MipoPalette.HoneyText.copy(alpha = 0.85f),
                    )
                }
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MipoPalette.CardWhite.copy(alpha = 0.78f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "→",
                        style = MaterialTheme.typography.titleMedium,
                        color = MipoPalette.HoneyText,
                    )
                }
            }
        }

        // Inline local playback of freshly recorded 15–25s pretend-fall clip (100% local, zero alerts)
        if (sandboxStatus.isNotBlank() && recordedVideoUri == null) {
            Text(
                text = sandboxStatus,
                style = MaterialTheme.typography.bodySmall,
                color = MipoPalette.OrangeText,
            )
        }
        recordedVideoUri?.let { uri ->
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MipoPalette.CardWhite),
                border = BorderStroke(1.dp, MipoPalette.SageBorder),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("🎬 " + stringResource(R.string.selftest_cta_title), style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = { recordedVideoUri = null }) { Text(stringResource(R.string.btn_close)) }
                    }
                    VideoFallTestPlayer(
                        videoUri = uri,
                        videoLabel = stringResource(R.string.selftest_cta_title),
                        screening = config.screening,
                        exclusionZones = config.exclusionZones,
                        playbackSpeed = 1.0f,
                        isDemo = false,
                        onRunCompleted = { summary ->
                            sandboxStatus = if (summary.triggered) {
                                "Pretend fall spotted at ${String.format(Locale.US, "%.1f", summary.triggerAtSeconds ?: 0.0)}s! (Local test only — no alert sent)"
                            } else {
                                "Replay finished — no fall stayed down past ${config.screening.dwellSeconds.toInt()}s."
                            }
                        },
                        onClose = { recordedVideoUri = null },
                    )
                    if (sandboxStatus.isNotBlank()) {
                        Text(
                            text = sandboxStatus,
                            style = MaterialTheme.typography.bodySmall,
                            color = MipoPalette.SageDark,
                        )
                    }
                }
            }
        }

        Text(
            text = stringResource(R.string.safety_footer),
            style = MaterialTheme.typography.labelSmall,
            color = MipoPalette.InkMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
        )
        Spacer(modifier = Modifier.height(6.dp))
    }
}
