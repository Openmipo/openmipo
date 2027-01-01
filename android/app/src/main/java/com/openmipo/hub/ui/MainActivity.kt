package com.openmipo.hub.ui

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.openmipo.hub.R
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.service.CloudActionOutcome
import com.openmipo.hub.service.EdgeWatcherService
import com.openmipo.hub.service.HubAppController
import com.openmipo.hub.service.WatcherState
import com.openmipo.hub.ui.components.MipoTopBar
import com.openmipo.hub.ui.theme.MipoBackdropBrush
import com.openmipo.hub.ui.theme.MipoPalette
import com.openmipo.hub.ui.theme.MipoTheme
import com.openmipo.hub.util.MipoLog
import kotlinx.coroutines.launch
import java.util.Locale

data class SystemReadiness(
    val isDefaultHomeLauncher: Boolean = false,
    val cameraGranted: Boolean = false,
    val notificationsGranted: Boolean = true,
    val fullScreenIntentGranted: Boolean = true,
    val batteryOptimizationIgnored: Boolean = false,
)

class MainActivity : ComponentActivity() {

    private var onPermissionChanged: (() -> Unit)? = null
    private var autoEnterGuardSignal = mutableIntStateOf(0)
    private var ignoreHomeAutoGuardUntilMs: Long = 0L

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onPermissionChanged?.invoke() }

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onPermissionChanged?.invoke() }

    private val homeRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        // Stay on PC Setup briefly after user confirms Home Role so they see the confirmation
        // instead of getting yanked into the black bedside clock mid-setup.
        ignoreHomeAutoGuardUntilMs = android.os.SystemClock.elapsedRealtime() + 4_000L
        onPermissionChanged?.invoke()
    }

    override fun attachBaseContext(newBase: Context) {
        val savedLang = try {
            newBase.getSharedPreferences("openmipo_hub_config", Context.MODE_PRIVATE)
                .getString("app_language", "")
                .orEmpty()
                .trim()
        } catch (_: Exception) {
            ""
        }
        if (savedLang.isNotBlank()) {
            val locale = Locale.forLanguageTag(savedLang)
            Locale.setDefault(locale)
            val cfg = Configuration(newBase.resources.configuration)
            cfg.setLocale(locale)
            super.attachBaseContext(newBase.createConfigurationContext(cfg))
        } else {
            super.attachBaseContext(newBase)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestNotificationPermissionIfNeeded()
        HubAppController.initOnAppCreate(applicationContext)
        val initialAutoGuard = shouldAutoEnterGuard(intent)
        if (initialAutoGuard) {
            MipoLog.i("MainActivity launched in auto-Guard mode (Home/Boot).")
        }

        setContent {
            MipoTheme {
                OpenMipoHubApp(
                    initialAutoEnterGuard = initialAutoGuard,
                    autoEnterGuardSignal = autoEnterGuardSignal.intValue,
                    readSystemReadiness = { snapshotSystemReadiness() },
                    onRegisterPermissionCallback = { cb -> onPermissionChanged = cb },
                    onRequestCameraPermission = { requestCameraPermission() },
                    onRequestNotificationPermission = { requestNotificationPermissionIfNeeded() },
                    onOpenBatterySettings = { openBatteryOptimizationSettings() },
                    onOpenFullScreenIntentSettings = { openFullScreenIntentSettings() },
                    onRequestDefaultHomeLauncher = { requestDefaultHomeLauncher() },
                    onOpenHomeLauncherSettings = { openHomeLauncherSettings() },
                    onLanguageChanged = { recreate() },
                    onUpdateWindowMode = { isBedsideClock, keepScreenOn ->
                        applyWindowMode(isBedsideClock, keepScreenOn)
                    },
                )
            }
        }
        applyWindowMode(isBedsideClock = initialAutoGuard, keepScreenOn = initialAutoGuard)
    }

    @Suppress("DEPRECATION")
    private fun applyWindowMode(isBedsideClock: Boolean, keepScreenOn: Boolean) {
        if (keepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (isBedsideClock) {
            window.statusBarColor = android.graphics.Color.BLACK
            window.navigationBarColor = android.graphics.Color.BLACK
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            window.statusBarColor = 0xFFFAF6F0.toInt()
            window.navigationBarColor = android.graphics.Color.WHITE
            controller.isAppearanceLightStatusBars = true
            controller.isAppearanceLightNavigationBars = true
            controller.show(WindowInsetsCompat.Type.statusBars())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (shouldAutoEnterGuard(intent)) {
            val nowMs = android.os.SystemClock.elapsedRealtime()
            if (nowMs < ignoreHomeAutoGuardUntilMs && !intent.getBooleanExtra(EXTRA_AUTO_ENTER_GUARD, false)) {
                MipoLog.i("Ignoring immediate CATEGORY_HOME bounce right after RoleManager confirmation.")
                onPermissionChanged?.invoke()
                return
            }
            MipoLog.i("MainActivity onNewIntent triggered auto-Guard mode.")
            autoEnterGuardSignal.intValue += 1
        }
    }

    private fun shouldAutoEnterGuard(intent: Intent?): Boolean {
        if (intent == null) return false
        return intent.getBooleanExtra(EXTRA_AUTO_ENTER_GUARD, false) ||
            intent.hasCategory(Intent.CATEGORY_HOME)
    }

    override fun onDestroy() {
        onPermissionChanged = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_AUTO_ENTER_GUARD = "com.openmipo.hub.EXTRA_AUTO_ENTER_GUARD"

        fun createGuardIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                putExtra(EXTRA_AUTO_ENTER_GUARD, true)
            }
    }

    private fun snapshotSystemReadiness(): SystemReadiness {
        val cameraGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        val notificationsGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val fullScreenGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = getSystemService(NotificationManager::class.java)
            nm?.canUseFullScreenIntent() ?: true
        } else {
            true
        }
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val batteryIgnored = pm.isIgnoringBatteryOptimizations(packageName)

        return SystemReadiness(
            isDefaultHomeLauncher = checkIsDefaultHomeLauncher(),
            cameraGranted = cameraGranted,
            notificationsGranted = notificationsGranted,
            fullScreenIntentGranted = fullScreenGranted,
            batteryOptimizationIgnored = batteryIgnored,
        )
    }

    private fun checkIsDefaultHomeLauncher(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                return rm.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolved = packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        return resolved?.activityInfo?.packageName == packageName
    }

    private fun requestDefaultHomeLauncher() {
        ignoreHomeAutoGuardUntilMs = android.os.SystemClock.elapsedRealtime() + 10_000L
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                try {
                    homeRoleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME))
                    return
                } catch (_: Exception) {
                    // Fall back to system Home settings below
                }
            }
        }
        openHomeLauncherSettings()
    }

    private fun openHomeLauncherSettings() {
        ignoreHomeAutoGuardUntilMs = android.os.SystemClock.elapsedRealtime() + 10_000L
        try {
            homeRoleLauncher.launch(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun requestCameraPermission() {
        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun openFullScreenIntentSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                Uri.fromParts("package", packageName, null),
            )
            try {
                startActivity(intent)
                return
            } catch (_: Exception) {
                // Fallback below
            }
        }
        startActivity(Intent(Settings.ACTION_SETTINGS))
    }

    private fun openBatteryOptimizationSettings() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val intent = if (!pm.isIgnoringBatteryOptimizations(packageName)) {
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:$packageName"),
            )
        } else {
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}

@Composable
private fun OpenMipoHubApp(
    initialAutoEnterGuard: Boolean,
    autoEnterGuardSignal: Int,
    readSystemReadiness: () -> SystemReadiness,
    onRegisterPermissionCallback: ((() -> Unit)?) -> Unit,
    onRequestCameraPermission: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenFullScreenIntentSettings: () -> Unit,
    onRequestDefaultHomeLauncher: () -> Unit,
    onOpenHomeLauncherSettings: () -> Unit,
    onLanguageChanged: () -> Unit,
    onUpdateWindowMode: (isBedsideClock: Boolean, keepScreenOn: Boolean) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var config by remember { mutableStateOf(HubAppController.loadConfig(context)) }
    var webAdminPin by remember { mutableStateOf(HubAppController.ensureWebAdminPin(context)) }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0=Today, 1=Devices, 2=Alerts, 3=Settings
    var showHomeDisplay by rememberSaveable { mutableStateOf(initialAutoEnterGuard) }
    var showLive17PtOverlay by rememberSaveable { mutableStateOf(false) }
    var livePreviewRtspCameraId by rememberSaveable { mutableStateOf<String?>(null) }
    var readiness by remember { mutableStateOf(readSystemReadiness()) }
    val uiState by WatcherState.state.collectAsStateWithLifecycle()

    LaunchedEffect(autoEnterGuardSignal) {
        if (autoEnterGuardSignal > 0) {
            showLive17PtOverlay = false
            showHomeDisplay = true
        }
    }

    // Only start background monitoring when user explicitly enabled at least one camera.
    // Never silently open the built-in phone camera!
    LaunchedEffect(showHomeDisplay) {
        if (showHomeDisplay && !uiState.isRunning && config.isReadyToMonitor()) {
            if (!config.useBuiltInCamera || readiness.cameraGranted) {
                MipoLog.i("Auto-starting EdgeWatcherService on entering bedside clock (${config.activeSourceSummary()}).")
                EdgeWatcherService.start(context)
            }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val refresh = {
            readiness = readSystemReadiness()
            config = HubAppController.loadConfig(context)
            webAdminPin = HubAppController.ensureWebAdminPin(context)
        }
        onRegisterPermissionCallback(refresh)
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            onRegisterPermissionCallback(null)
        }
    }

    val keepScreenOn = showHomeDisplay ||
        showLive17PtOverlay ||
        (uiState.isRunning && config.useBuiltInCamera)
    LaunchedEffect(showHomeDisplay, keepScreenOn) {
        onUpdateWindowMode(showHomeDisplay, keepScreenOn)
    }

    // Migrate any RTSP camera previously toggled off when per-camera pause switch existed
    LaunchedEffect(Unit) {
        if (config.rtspCameras.any { !it.enabled && it.rtspUrl.isNotBlank() }) {
            val reEnabled = config.rtspCameras.map { it.copy(enabled = true) }
            val updated = HubAppController.saveConfig(
                context,
                config.copy(
                    rtspCameras = reEnabled,
                    rtspUrl = reEnabled.firstOrNull()?.rtspUrl.orEmpty(),
                ),
            )
            config = updated
        }
    }

    val saveConfig: (WatcherConfig) -> Unit = { updated ->
        val prev = config
        val normalized = HubAppController.saveConfig(context, updated)
        val langChanged = normalized.appLanguage != prev.appLanguage
        val modeChanged = normalized.backendMode != prev.backendMode
        val sourcesChanged = normalized.useBuiltInCamera != prev.useBuiltInCamera ||
            normalized.cameraLensFacing != prev.cameraLensFacing ||
            normalized.rtspCameras != prev.rtspCameras
        config = normalized
        if (sourcesChanged) {
            if (!normalized.isReadyToMonitor()) {
                if (uiState.isRunning) {
                    MipoLog.i("All cameras removed/disabled; stopping EdgeWatcherService immediately.")
                    EdgeWatcherService.stop(context)
                }
            } else if (!normalized.useBuiltInCamera || readiness.cameraGranted) {
                if (uiState.isRunning) {
                    MipoLog.i("Camera sources updated while running; reloading EdgeWatcherService (${normalized.activeSourceSummary()}).")
                    EdgeWatcherService.restart(context)
                } else {
                    MipoLog.i("Camera connected/enabled; starting EdgeWatcherService automatically (${normalized.activeSourceSummary()}).")
                    EdgeWatcherService.start(context)
                }
            }
        } else if (modeChanged && uiState.isRunning) {
            MipoLog.i("Alert mode switched to ${normalized.backendMode}; reloading EdgeWatcherService.")
            EdgeWatcherService.restart(context)
        }
        if (langChanged) {
            onLanguageChanged()
        }
    }

    // Full-screen Bedside Clock (Always-On Companion)
    if (showHomeDisplay) {
        GuardScreen(
            config = config,
            onTriggerSos = {
                scope.launch {
                    HubAppController.dispatchManualSos(context, scope, config)
                }
            },
            onUnlockAdmin = { showHomeDisplay = false },
        )
        return
    }

    // Live 17-Point Skeleton Preview & Simulated Fall Alert Overlay
    if (showLive17PtOverlay) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MipoBackdropBrush),
        ) {
            MipoTopBar(
                title = stringResource(R.string.action_live_title),
                onBack = { showLive17PtOverlay = false },
            )
            LiveCameraTestScreen(
                config = config,
                watcherRunning = uiState.isRunning,
                hasCameraPermission = readiness.cameraGranted,
                initialRtspCameraId = livePreviewRtspCameraId,
                onRequestCameraPermission = onRequestCameraPermission,
                onStopWatcher = { EdgeWatcherService.stop(context) },
                onToggleLens = { lens -> saveConfig(config.copy(cameraLensFacing = lens)) },
            )
        }
        return
    }

    // Main 4-Tab Consumer Shell (今日 / 设备 / 提醒 / 设置)
    Scaffold(
        containerColor = MipoPalette.OatBackground,
        bottomBar = {
            Column {
                HorizontalDivider(color = MipoPalette.CardBorder)
                NavigationBar(
                    containerColor = MipoPalette.CardWhite,
                    tonalElevation = 0.dp,
                ) {
                val itemColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MipoPalette.SageDark,
                    selectedTextColor = MipoPalette.SageDark,
                    indicatorColor = MipoPalette.SageSoft,
                    unselectedIconColor = MipoPalette.InkMuted,
                    unselectedTextColor = MipoPalette.InkMuted,
                )
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = {
                        Image(
                            painter = painterResource(id = R.drawable.mipo_nav_icon),
                            contentDescription = "Mipo",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .size(28.dp)
                                .alpha(if (selectedTab == 0) 1f else 0.62f),
                        )
                    },
                    label = { Text(stringResource(R.string.nav_guard)) },
                    colors = itemColors,
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nav_devices),
                            contentDescription = stringResource(R.string.nav_devices),
                            modifier = Modifier.size(24.dp),
                        )
                    },
                    label = { Text(stringResource(R.string.nav_devices)) },
                    colors = itemColors,
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nav_alerts),
                            contentDescription = stringResource(R.string.nav_alerts),
                            modifier = Modifier.size(24.dp),
                        )
                    },
                    label = { Text(stringResource(R.string.nav_alerts)) },
                    colors = itemColors,
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = { selectedTab = 3 },
                    icon = {
                        Icon(
                            painter = painterResource(id = R.drawable.ic_nav_settings),
                            contentDescription = stringResource(R.string.nav_settings),
                            modifier = Modifier.size(24.dp),
                        )
                    },
                    label = { Text(stringResource(R.string.nav_settings)) },
                    colors = itemColors,
                )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (selectedTab) {
                0 -> GuardHomeScreen(
                    uiState = uiState,
                    config = config,
                    hasCameraPermission = readiness.cameraGranted,
                    onRequestCameraPermission = onRequestCameraPermission,
                    onOpenBedsideClock = {
                        showHomeDisplay = true
                        if (!uiState.isRunning && config.isReadyToMonitor()) {
                            if (config.useBuiltInCamera && !readiness.cameraGranted) {
                                onRequestCameraPermission()
                            } else {
                                EdgeWatcherService.start(context)
                            }
                        }
                    },
                    onStartCare = {
                        if (config.useBuiltInCamera && !readiness.cameraGranted) {
                            onRequestCameraPermission()
                        } else {
                            EdgeWatcherService.start(context)
                        }
                    },
                    onPauseCare = { EdgeWatcherService.stop(context) },
                    onOpenAddDevice = { selectedTab = 1 },
                )
                1 -> AddDeviceStudioScreen(
                    config = config,
                    watcherRunning = uiState.isRunning,
                    hasCameraPermission = readiness.cameraGranted,
                    onRequestCameraPermission = onRequestCameraPermission,
                    onOpenLive17PtPreview = { rtspCamId ->
                        livePreviewRtspCameraId = rtspCamId
                        showLive17PtOverlay = true
                    },
                    onSaveConfig = saveConfig,
                )
                2 -> AlertsScreen(
                    config = config,
                    cloudQuotaRemaining = uiState.cloudQuotaRemaining,
                    onActivateCloudEmail = { email ->
                        val res: CloudActionOutcome = HubAppController.registerCloudEmail(context, email)
                        config = res.updatedConfig
                        res.ok to res.message
                    },
                    onRefreshCloudStatus = {
                        val res: CloudActionOutcome = HubAppController.refreshCloudStatus(context)
                        config = res.updatedConfig
                        res.ok to res.message
                    },
                    onUpgradeCloudPlus = {
                        val res: CloudActionOutcome = HubAppController.requestCloudPlusUpgrade(context)
                        config = res.updatedConfig
                        if (!res.liveCheckoutUrl.isNullOrBlank()) {
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(res.liveCheckoutUrl)))
                            }
                        }
                        res.ok to res.message
                    },
                    onDeleteCloudAccount = {
                        val res: CloudActionOutcome = HubAppController.deleteCloudAccount(context)
                        config = res.updatedConfig
                        res.ok to res.message
                    },
                    onSaveConfig = saveConfig,
                    onOpenSettings = { selectedTab = 3 },
                )
                3 -> SettingsScreen(
                    config = config,
                    readiness = readiness,
                    webAdminPin = webAdminPin,
                    lanUrlProvider = { HubAppController.localLanUrl() },
                    qrLoginUrlProvider = { forceRotate -> HubAppController.localQrLoginUrl(forceRotate) },
                    onRequestDefaultHomeLauncher = onRequestDefaultHomeLauncher,
                    onOpenHomeLauncherSettings = onOpenHomeLauncherSettings,
                    onRequestCameraPermission = onRequestCameraPermission,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onOpenBatterySettings = onOpenBatterySettings,
                    onOpenFullScreenIntentSettings = onOpenFullScreenIntentSettings,
                    onSaveConfig = saveConfig,
                )
            }
        }
    }
}
