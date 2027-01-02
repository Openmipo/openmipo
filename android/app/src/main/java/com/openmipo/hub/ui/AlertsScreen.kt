package com.openmipo.hub.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.openmipo.hub.R
import com.openmipo.hub.core.BackendMode
import com.openmipo.hub.core.EmailValidator
import com.openmipo.hub.core.PublicPlansSnapshot
import com.openmipo.hub.core.QuotaResetFormatter
import com.openmipo.hub.core.WatcherConfig
import java.util.Locale
import com.openmipo.hub.ui.components.MipoCard
import com.openmipo.hub.ui.components.MipoPill
import com.openmipo.hub.ui.theme.MipoBackdropBrush
import com.openmipo.hub.ui.theme.MipoPalette
import kotlinx.coroutines.launch

/**
 * Alerts — the one place to choose the family alert path:
 * Cloud (Cloud Free / Cloud Plus) or Direct (bring your own AI / alert services).
 * Detailed Direct-mode service configuration stays in the Web Admin.
 */
@Composable
fun AlertsScreen(
    config: WatcherConfig,
    cloudQuotaRemaining: Int = config.cloudMonthlyAiRemaining,
    cloudQuotaResetAt: String = config.cloudQuotaResetAt,
    onActivateCloudEmail: suspend (String) -> Pair<Boolean, String>,
    onRefreshCloudStatus: suspend () -> Pair<Boolean, String>,
    onUpgradeCloudPlus: suspend () -> Pair<Boolean, String>,
    onDeleteCloudAccount: suspend () -> Pair<Boolean, String>,
    onLoadPublicPlans: suspend () -> PublicPlansSnapshot? = { null },
    onSaveConfig: (WatcherConfig) -> Unit,
    onOpenSettings: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    var emailInput by remember(config.cloudEmail) { mutableStateOf(config.cloudEmail) }
    var showEmailEditor by remember(config.cloudEmailVerified, config.cloudDeviceToken) { mutableStateOf(false) }
    var pendingModeSwitch by remember { mutableStateOf<BackendMode?>(null) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var cloudBusy by remember { mutableStateOf(false) }
    var cloudStatusMsg by remember { mutableStateOf("") }
    var cloudStatusOk by remember { mutableStateOf(true) }
    var livePlans by remember(config.cloudBaseUrl) { mutableStateOf<PublicPlansSnapshot?>(null) }

    LaunchedEffect(config.backendMode, config.cloudBaseUrl) {
        if (config.isCloudModeSelected()) {
            livePlans = onLoadPublicPlans()
        } else {
            livePlans = null
        }
    }

    // Auto-sync verification status when the user returns after clicking the email link
    LaunchedEffect(config.backendMode, config.cloudDeviceToken, config.cloudEmailVerified) {
        if (config.isCloudModeSelected() && config.isCloudRegistered() && !config.cloudEmailVerified && !cloudBusy) {
            cloudBusy = true
            try {
                val (ok, msg) = onRefreshCloudStatus()
                if (ok) {
                    cloudStatusOk = true
                    cloudStatusMsg = msg
                }
            } finally {
                cloudBusy = false
            }
        }
    }

    pendingModeSwitch?.let { targetMode ->
        val switchingToLocal = targetMode == BackendMode.SELF_MANAGED
        val targetReady = if (switchingToLocal) config.hasAnyPureLocalChannel() else config.isCloudActive()
        val warningText = if (switchingToLocal) {
            if (!targetReady) {
                stringResource(R.string.mode_switch_direct_warning_unconfigured)
            } else {
                stringResource(R.string.mode_switch_direct_warning_ready)
            }
        } else {
            if (!targetReady) {
                stringResource(R.string.mode_switch_cloud_warning_unverified)
            } else {
                stringResource(R.string.mode_switch_cloud_warning_ready, config.cloudEmail)
            }
        }
        AlertDialog(
            onDismissRequest = { pendingModeSwitch = null },
            title = {
                Text(
                    text = if (switchingToLocal) {
                        stringResource(R.string.mode_switch_direct_title)
                    } else {
                        stringResource(R.string.mode_switch_cloud_title)
                    },
                    color = if (!targetReady) MipoPalette.AlertRedText else MipoPalette.InkPrimary,
                )
            },
            text = { Text(text = warningText, style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (!targetReady) MipoPalette.AlertRed else MipoPalette.SageAction,
                        contentColor = Color.White,
                    ),
                    onClick = {
                        pendingModeSwitch = null
                        cloudStatusMsg = ""
                        onSaveConfig(config.copy(backendMode = targetMode))
                    },
                ) {
                    Text(
                        if (switchingToLocal) stringResource(R.string.btn_switch_to_direct)
                        else stringResource(R.string.btn_switch_to_cloud)
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingModeSwitch = null }) {
                    Text(stringResource(R.string.btn_cancel))
                }
            },
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { if (!cloudBusy) showDeleteDialog = false },
            title = {
                Text(
                    text = stringResource(R.string.cloud_delete_account_title),
                    color = MipoPalette.AlertRedText,
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.cloud_delete_account_body),
                    style = MaterialTheme.typography.bodySmall,
                )
            },
            confirmButton = {
                Button(
                    enabled = !cloudBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MipoPalette.AlertRed,
                        contentColor = Color.White,
                    ),
                    onClick = {
                        showDeleteDialog = false
                        cloudBusy = true
                        scope.launch {
                            try {
                                val (ok, msg) = onDeleteCloudAccount()
                                cloudStatusOk = ok
                                cloudStatusMsg = msg
                            } finally {
                                cloudBusy = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.cloud_delete_account_confirm))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !cloudBusy,
                    onClick = { showDeleteDialog = false },
                ) {
                    Text(stringResource(R.string.cloud_delete_account_keep))
                }
            },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MipoBackdropBrush)
            .verticalScroll(scrollState)
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = stringResource(R.string.nav_alerts),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.ExtraBold,
            color = MipoPalette.InkPrimary,
        )
        Text(
            text = stringResource(R.string.mode_switch_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MipoPalette.InkMuted,
        )

        // Scheme A — Lightweight Two-Mode Switch & Cloud Free Email Activation + Cloud Plus Entry
        val isCloudMode = config.isCloudModeSelected()
        MipoCard(
            shape = RoundedCornerShape(28.dp),
            borderColor = if (isCloudMode) MipoPalette.SageBorder else MipoPalette.CardBorder,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "🔔 " + stringResource(R.string.alert_mode_title),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.weight(1f),
                    )
                    MipoPill(
                        text = when {
                            isCloudMode && config.isCloudActive() && config.isCloudPlus() -> "Cloud Plus"
                            isCloudMode && config.isCloudActive() -> "Cloud Free"
                            isCloudMode && config.isCloudRegistered() -> stringResource(R.string.cloud_pill_pending)
                            isCloudMode -> "Cloud Free"
                            else -> stringResource(R.string.mode_local_label)
                        },
                        containerColor = if (config.isSelfManagedReady()) MipoPalette.SageSoft else MipoPalette.HoneySoft,
                        contentColor = if (config.isSelfManagedReady()) MipoPalette.SageDark else MipoPalette.HoneyText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = isCloudMode,
                        onClick = {
                            if (!isCloudMode) {
                                pendingModeSwitch = BackendMode.FREE_BETA_CLOUD
                            }
                        },
                        label = { Text("☁️ " + stringResource(R.string.mode_cloud_label)) },
                    )
                    FilterChip(
                        selected = !isCloudMode,
                        onClick = {
                            if (isCloudMode) {
                                pendingModeSwitch = BackendMode.SELF_MANAGED
                            }
                        },
                        label = { Text("🏠 " + stringResource(R.string.mode_local_label)) },
                    )
                }

                if (isCloudMode) {
                    if (!config.isCloudActive()) {
                        Text(
                            text = stringResource(R.string.easy_email_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MipoPalette.InkMuted,
                        )
                    }

                    if (config.isCloudActive()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MipoPalette.SageSoft)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "✓ " + stringResource(
                                        R.string.easy_email_active,
                                        cloudQuotaRemaining,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Bold,
                                    color = MipoPalette.SageDark,
                                )
                                Text(
                                    text = config.cloudEmail,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MipoPalette.SageDark,
                                )
                                val isZh = config.appLanguage.startsWith("zh") ||
                                    (config.appLanguage.isBlank() && Locale.getDefault().language.startsWith("zh"))
                                val formattedReset = QuotaResetFormatter.formatLocal(cloudQuotaResetAt, isChinese = isZh)
                                Text(
                                    text = if (formattedReset.isNotBlank()) {
                                        stringResource(R.string.cloud_quota_next_reset, formattedReset)
                                    } else {
                                        stringResource(R.string.cloud_quota_reset_rule)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MipoPalette.SageDark.copy(alpha = 0.85f),
                                )
                            }
                            TextButton(
                                enabled = !cloudBusy,
                                onClick = {
                                    cloudBusy = true
                                    scope.launch {
                                        try {
                                            val (ok, msg) = onRefreshCloudStatus()
                                            cloudStatusOk = ok
                                            cloudStatusMsg = msg
                                        } finally {
                                            cloudBusy = false
                                        }
                                    }
                                },
                            ) {
                                Text("↻ " + stringResource(R.string.btn_refresh_status), color = MipoPalette.SageDark)
                            }
                        }
                        TextButton(
                            enabled = !cloudBusy,
                            onClick = { showDeleteDialog = true },
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(
                                text = stringResource(R.string.cloud_delete_account_btn),
                                style = MaterialTheme.typography.labelSmall,
                                color = MipoPalette.AlertRedText,
                            )
                        }
                    } else if (config.isCloudRegistered()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(MipoPalette.HoneySoft)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = "⏳ " + stringResource(R.string.easy_email_pending),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MipoPalette.HoneyText,
                            )
                            Text(
                                text = config.cloudEmail,
                                style = MaterialTheme.typography.labelSmall,
                                color = MipoPalette.HoneyText,
                            )
                            Button(
                                enabled = !cloudBusy,
                                onClick = {
                                    cloudBusy = true
                                    scope.launch {
                                        try {
                                            val (ok, msg) = onRefreshCloudStatus()
                                            cloudStatusOk = ok
                                            cloudStatusMsg = msg
                                        } finally {
                                            cloudBusy = false
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MipoPalette.SageAction,
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("✓ " + stringResource(R.string.btn_confirm_email_clicked))
                            }
                        }
                    }

                    val isAlreadyRegistered = config.isCloudRegistered()
                    if (!isAlreadyRegistered || showEmailEditor) {
                        val emailCheck = EmailValidator.validate(emailInput)
                        val showEmailError = emailInput.isNotBlank() && !emailCheck.valid
                        OutlinedTextField(
                            value = emailInput,
                            onValueChange = { emailInput = it },
                            label = { Text(stringResource(R.string.email_input_label)) },
                            isError = showEmailError,
                            supportingText = if (showEmailError) {
                                {
                                    Text(
                                        text = emailCheck.reason,
                                        color = MipoPalette.AlertRedText,
                                    )
                                }
                            } else {
                                null
                            },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        val isSameActiveEmail = config.isCloudActive() &&
                            emailInput.trim().equals(config.cloudEmail.trim(), ignoreCase = true)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                enabled = !cloudBusy && emailCheck.valid && !isSameActiveEmail,
                                onClick = {
                                    cloudBusy = true
                                    scope.launch {
                                        try {
                                            val (ok, msg) = onActivateCloudEmail(emailCheck.normalized)
                                            cloudStatusOk = ok
                                            cloudStatusMsg = msg
                                            if (ok) showEmailEditor = false
                                        } finally {
                                            cloudBusy = false
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MipoPalette.SageAction,
                                    contentColor = Color.White,
                                ),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(text = "✉️ " + stringResource(R.string.btn_activate_email))
                            }
                            if (isAlreadyRegistered) {
                                TextButton(onClick = { showEmailEditor = false }) {
                                    Text(stringResource(R.string.btn_cancel))
                                }
                            }
                        }
                    } else {
                        TextButton(
                            onClick = {
                                emailInput = config.cloudEmail
                                showEmailEditor = true
                            },
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(
                            text = if (config.isCloudActive()) {
                                stringResource(R.string.btn_change_email)
                            } else {
                                stringResource(R.string.btn_resend_change_email)
                            },
                                style = MaterialTheme.typography.labelSmall,
                                color = MipoPalette.InkMuted,
                            )
                        }
                    }

                    if (cloudStatusMsg.isNotBlank()) {
                        Text(
                            text = cloudStatusMsg,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (cloudStatusOk) MipoPalette.SageDark else MipoPalette.AlertRedText,
                        )
                    }

                    Text(
                        text = stringResource(R.string.cloud_consent_hint),
                        style = MaterialTheme.typography.labelSmall,
                        color = MipoPalette.InkMuted,
                    )

                    // Cloud Plus Upgrade Entry (dynamically reflects live gateway quotas, price & active promo)
                    val isZhUi = config.appLanguage.startsWith("zh") ||
                        (config.appLanguage.isBlank() && Locale.getDefault().language.startsWith("zh"))
                    val livePlusLabel = livePlans?.formatPlusSummary(isChinese = isZhUi)
                        ?: stringResource(R.string.cloud_plus_title)
                    val livePromoLine = livePlans?.formatPromoLine(isChinese = isZhUi).orEmpty()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MipoPalette.DustyBlueSoft)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (livePromoLine.isNotBlank()) {
                            MipoPill(
                                text = "✨ $livePromoLine",
                                containerColor = MipoPalette.HoneySoft,
                                contentColor = MipoPalette.HoneyText,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "✨ $livePlusLabel",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MipoPalette.DustyBlueDark,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                            )
                            OutlinedButton(
                                enabled = !cloudBusy,
                                onClick = {
                                    cloudBusy = true
                                    scope.launch {
                                        try {
                                            val (ok, msg) = onUpgradeCloudPlus()
                                            cloudStatusOk = ok
                                            cloudStatusMsg = msg
                                        } finally {
                                            cloudBusy = false
                                        }
                                    }
                                },
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.btn_cloud_plus),
                                    color = MipoPalette.DustyBlueDark,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                } else {
                    val hasLocalChannel = config.hasAnyPureLocalChannel()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (hasLocalChannel) MipoPalette.OatBackground else MipoPalette.AlertRedSoft)
                            .border(
                                width = 1.dp,
                                color = if (hasLocalChannel) MipoPalette.CardBorder else MipoPalette.AlertRed.copy(alpha = 0.5f),
                                shape = RoundedCornerShape(14.dp),
                            )
                            .padding(12.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = if (hasLocalChannel) {
                                    config.alertChannelSummary()
                                } else {
                                    stringResource(R.string.local_no_channel_warning)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Bold,
                                color = if (hasLocalChannel) MipoPalette.InkPrimary else MipoPalette.AlertRedText,
                            )
                            Text(
                                text = stringResource(R.string.pure_local_phone_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (hasLocalChannel) MipoPalette.InkMuted else MipoPalette.AlertRedText,
                            )
                            TextButton(onClick = onOpenSettings) {
                                Text(
                                    text = "→ " + stringResource(R.string.btn_open_settings_scan),
                                    color = MipoPalette.SageDark,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            if (!hasLocalChannel && config.isCloudActive()) {
                                Button(
                                    onClick = { onSaveConfig(config.copy(backendMode = BackendMode.FREE_BETA_CLOUD)) },
                                    shape = RoundedCornerShape(12.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MipoPalette.SageAction,
                                        contentColor = Color.White,
                                    ),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(stringResource(R.string.btn_switch_back_cloud_free))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
