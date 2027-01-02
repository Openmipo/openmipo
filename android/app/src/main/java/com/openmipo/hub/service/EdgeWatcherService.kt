package com.openmipo.hub.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Size
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import com.openmipo.hub.BuildConfig
import com.openmipo.hub.R
import com.openmipo.hub.alert.AlertBackendFactory
import com.openmipo.hub.alert.DirectTwilioClient
import com.openmipo.hub.alert.OpenAiVisionVerifier
import com.openmipo.hub.alert.PushoverClient
import com.openmipo.hub.alert.PushoverEscalator
import com.openmipo.hub.cloud.HeartbeatClient
import com.openmipo.hub.cloud.MipoCloudClient
import com.openmipo.hub.core.AlertEventInput
import com.openmipo.hub.core.AiVerdict
import com.openmipo.hub.core.AnonymousTelemetryPayload
import com.openmipo.hub.core.BurstFrameBuffer
import com.openmipo.hub.core.ByokFallbackCooldown
import com.openmipo.hub.core.CameraLensFacing
import com.openmipo.hub.core.DailyTelemetryBuilder
import com.openmipo.hub.core.DedupDecision
import com.openmipo.hub.core.DigestHtmlFormatter
import com.openmipo.hub.core.DigestSchedule
import com.openmipo.hub.core.DigestScheduleEvaluator
import com.openmipo.hub.core.DwellTracker
import com.openmipo.hub.core.ExclusionZoneFilter
import com.openmipo.hub.core.FrameDiffGate
import com.openmipo.hub.core.HardwareAutoCalibrator
import com.openmipo.hub.core.IncidentDeduplicator
import com.openmipo.hub.core.LocalizedAlertTemplates
import com.openmipo.hub.core.MipoRulesConfig
import com.openmipo.hub.core.MultiCueFallDetector
import com.openmipo.hub.core.OpenAiResponseParser
import com.openmipo.hub.core.OrientationMapper
import com.openmipo.hub.core.PipelineHealthGate
import com.openmipo.hub.core.PipelineHealthStatus
import com.openmipo.hub.core.ProlongedDownOverrideContext
import com.openmipo.hub.core.ProlongedDownTracker
import com.openmipo.hub.core.ScreeningConfig
import com.openmipo.hub.core.StandUpRecoveryTracker
import com.openmipo.hub.core.TriggerSource
import com.openmipo.hub.core.UrlMasker
import com.openmipo.hub.core.VideoSourceType
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.core.YoloOnnxParser
import com.openmipo.hub.server.WebAdminServerHost
import com.openmipo.hub.storage.FalsePositiveStore
import com.openmipo.hub.storage.MipoLocalDatabase
import com.openmipo.hub.storage.PromptConfigRepository
import com.openmipo.hub.storage.RulesConfigRepository
import com.openmipo.hub.storage.SecureConfigStore
import com.openmipo.hub.ui.MainActivity
import com.openmipo.hub.util.MipoLog
import com.openmipo.hub.vision.CameraXFrameSource
import com.openmipo.hub.vision.CanvasCollageRenderer
import com.openmipo.hub.vision.CapturedFrame
import com.openmipo.hub.vision.Media3RtspSource
import com.openmipo.hub.vision.OnnxModelManager
import com.openmipo.hub.vision.OnnxPersonDetector
import com.openmipo.hub.vision.VideoFrameSource
import com.openmipo.hub.vision.YuvFrameProcessor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/**
 * 24/7 Foreground Service turning a spare Android phone or tablet into an OpenMipo Safety Hub:
 * VideoFrameSource (with luma-first static skip on CameraX) -> ONNX YOLOv10n (explicit XNNPACK +
 * silent hardware auto-calibration) -> ExclusionZoneFilter -> DwellTracker -> 3-frame local burst
 * + Health-Gated Heartbeat ping + battery thermal protection.
 */
class EdgeWatcherService : LifecycleService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val inferenceDispatcher = Dispatchers.Default.limitedParallelism(1)

    private data class QueuedFrame(
        val sourceId: String,
        val frame: CapturedFrame,
        val generation: Long,
    )

    private data class PostSequenceCapture(
        val eventId: String,
        val anchorSec: Double,
        var nextIndex: Int,
        var remaining: Int,
        var lastCaptureSec: Double,
    )

    private data class SourcePipelineState(
        val label: String,
        val isBuiltIn: Boolean,
        val frameDiffGate: FrameDiffGate,
        val multiCueDetector: MultiCueFallDetector = MultiCueFallDetector(),
        val dwellTracker: DwellTracker,
        val burstBuffer: BurstFrameBuffer,
        val recoveryTracker: StandUpRecoveryTracker = StandUpRecoveryTracker(
            confThreshold = 0.35f,
            requiredConsecutiveFrames = 4,
            minRecoverySpanSeconds = 3.0,
        ),
        val prolongedDownTracker: ProlongedDownTracker = ProlongedDownTracker(),
        val deduplicator: IncidentDeduplicator = IncidentDeduplicator(),
        @Volatile var currentDwellSec: Double = 0.0,
        var dwellStartedAtMonotonicSec: Double? = null,
        var lastCandidateMonotonicSec: Double = -9999.0,
        var lastSnapshotCacheMs: Long = 0L,
        var recoveryWindowUntilSec: Double = -1.0,
        var recoveryAlertDispatched: Boolean = false,
        var activeRecoveryEventId: String? = null,
        var activeRecoveryEventTimeLabel: String = "",
        var activePostSequence: PostSequenceCapture? = null,
        var currentMinuteKey: String = "",
        var minHadActive: Boolean = false,
        var minHadRest: Boolean = false,
        var minHadMultiPerson: Boolean = false,
        var minFramesEvaluated: Int = 0,
    )

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private val activeSources = mutableListOf<VideoFrameSource>()
    private val sourceStates = mutableMapOf<String, SourcePipelineState>()
    private var detector: OnnxPersonDetector? = null
    private val heartbeatClient = HeartbeatClient()
    private val cloudClient = MipoCloudClient()
    private val directTwilioClient = DirectTwilioClient()
    private val healthGate = PipelineHealthGate()
    private lateinit var thermalGuard: BatteryThermalGuard
    private lateinit var localDb: MipoLocalDatabase
    private lateinit var falsePositiveStore: FalsePositiveStore
    private lateinit var pushoverEscalator: PushoverEscalator
    private lateinit var visionVerifier: OpenAiVisionVerifier
    private val pushoverClient = PushoverClient()

    private var activeConfig: WatcherConfig = WatcherConfig()
    @Volatile
    private var activeRules: MipoRulesConfig = MipoRulesConfig()
    private var heartbeatJob: Job? = null
    private var thermalJob: Job? = null
    private var digestJob: Job? = null
    private var telemetryJob: Job? = null
    private var pipelineStartupJob: Job? = null
    private val pipelineGeneration = AtomicLong(0L)
    private val frameQueueLock = Any()
    private val pendingFrames = ArrayDeque<QueuedFrame>()
    private var frameQueueWorkerActive = false

    @Volatile
    private var lastEvaluatedFrameMonotonicSec: Double? = null

    @Volatile
    private var thermalPausedSinceMonotonicSec: Double? = null

    private var lastThermalState: ThermalState = ThermalState.NORMAL
    private var lastNotificationUpdateMs: Long = 0L
    private var lastNotificationText: String = ""
    private var lastTelemetryLogMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        thermalGuard = BatteryThermalGuard(this)
        localDb = MipoLocalDatabase.getInstance(this)
        falsePositiveStore = FalsePositiveStore(this)
        visionVerifier = OpenAiVisionVerifier(systemPromptProvider = { PromptConfigRepository(this).load() })
        pushoverEscalator = PushoverEscalator(pushoverClient, localDb, directTwilioClient = directTwilioClient)
        ensureNotificationChannel()
        // Never run Keystore / EncryptedSharedPreferences IPC on the main thread (prevents cold-boot ANR).
        serviceScope.launch(Dispatchers.IO) {
            val store = SecureConfigStore(applicationContext)
            val lastHb = store.loadLastHeartbeat()
            WatcherState.hydrateHeartbeat(lastHb.at, lastHb.ok, lastHb.detail)
            val savedCfg = store.loadConfig()
            WatcherState.update {
                it.copy(
                    byokFallbackNotice = store.loadByokFallbackNotice(),
                    cloudTier = savedCfg.cloudTier,
                    cloudActiveDays = savedCfg.cloudActiveDays,
                    cloudQuotaRemaining = savedCfg.cloudMonthlyAiRemaining,
                    cloudQuotaResetAt = savedCfg.cloudQuotaResetAt,
                )
            }
            WebAdminServerHost.ensureStarted(applicationContext)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            WatcherState.appendLog("Stop requested by user.")
            stopMonitoringAndSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_RESTART) {
            MipoLog.i("EdgeWatcherService restart requested via Web Admin / config reload.")
            WatcherState.appendLog("Restarting with updated configuration...")
        } else if (WatcherState.state.value.isRunning && (pipelineStartupJob?.isActive == true || detector != null)) {
            MipoLog.d("EdgeWatcherService already starting/running; skipping duplicate ACTION_START.")
            return START_STICKY
        }

        // Immediately satisfy Android FGS startForeground() contract with zero Keystore IPC on main thread.
        val hasCamPerm = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA,
        ) == PackageManager.PERMISSION_GRANTED
        startForegroundCompat(
            "Starting Mipo Home...",
            if (hasCamPerm) VideoSourceType.BUILT_IN_CAMERA else VideoSourceType.RTSP,
        )
        val bootGen = pipelineGeneration.incrementAndGet()
        serviceScope.launch(Dispatchers.IO) {
            // Dodge peak GMS/Play/Keymaster cold-boot CPU contention right after reboot.
            if (SystemClock.elapsedRealtime() < COLD_BOOT_STAGGER_WINDOW_MS) {
                MipoLog.i("Cold boot detected; deferring heavy pipeline startup briefly for smooth Clock UI.")
                delay(COLD_BOOT_STAGGER_DELAY_MS)
            }
            if (pipelineGeneration.get() != bootGen || !isActive) return@launch

            val config = SecureConfigStore(applicationContext).loadConfig()
            if (!config.isReadyToMonitor()) {
                val missing = config.missingRequiredFields().joinToString(", ")
                WatcherState.appendLog("Cannot start: missing required config ($missing).")
                WatcherState.resetStopped()
                ServiceCompat.stopForeground(this@EdgeWatcherService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }

            if (config.useBuiltInCamera &&
                ContextCompat.checkSelfPermission(this@EdgeWatcherService, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED
            ) {
                WatcherState.appendLog("Cannot start built-in camera: CAMERA permission not granted.")
                WatcherState.resetStopped()
                ServiceCompat.stopForeground(this@EdgeWatcherService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return@launch
            }

            val fgsSourceType = if (config.requiresCameraFgs()) {
                VideoSourceType.BUILT_IN_CAMERA
            } else {
                VideoSourceType.RTSP
            }
            if (fgsSourceType == VideoSourceType.RTSP && hasCamPerm) {
                // Re-align FGS type to specialUse when only external RTSP cameras are active.
                startForegroundCompat("Starting Mipo Home...", VideoSourceType.RTSP)
            }
            startPipeline(config)
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    override fun onDestroy() {
        teardownPipeline()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startPipeline(initialConfig: WatcherConfig) {
        teardownPipeline()
        activeConfig = initialConfig
        sourceStates.clear()
        WebAdminServerHost.clearSnapshots()
        lastEvaluatedFrameMonotonicSec = null
        thermalPausedSinceMonotonicSec = null
        lastTelemetryLogMs = 0L
        WebAdminServerHost.serviceStartedAtMs = System.currentTimeMillis()
        localDb.pruneStaleEscalations()

        acquireLocks()
        val sourceSummary = initialConfig.activeSourceSummary()
        WatcherState.update {
            it.copy(
                isRunning = true,
                sourceStatus = "Initializing model...",
                transportLabel = sourceSummary,
                modelStatus = "Loading...",
                pipelineHealthStatus = PipelineHealthStatus.CAMERA_STALLED,
                effectiveFps = initialConfig.screening.sampleFps,
            )
        }
        Log.i(TAG, "Starting Mipo Home name=${initialConfig.deviceId}, sources=$sourceSummary")
        WatcherState.appendLog("Starting Mipo Home (${initialConfig.deviceId}): $sourceSummary")

        startThermalMonitor()
        startHeartbeatLoop(initialConfig)
        startDigestLoop(initialConfig)
        startTelemetryLoop(initialConfig)
        resumeOpenEscalations(initialConfig)

        val startGen = pipelineGeneration.incrementAndGet()
        pipelineStartupJob = serviceScope.launch {
            var localDetector: OnnxPersonDetector? = null
            try {
                val rules = RulesConfigRepository(applicationContext).load()
                activeRules = rules
                MipoLog.i(
                    "Rules loaded: model=${rules.model.id} (${rules.model.filename}) " +
                        "pose=${rules.pose.enabled} override=${rules.safety.prolongedDownOverrideEnabled} " +
                        "(${rules.safety.prolongedDownOverrideSeconds}s) aiMaxTokens=${rules.safety.aiMaxTokens}",
                )
                val modelManager = OnnxModelManager(applicationContext, rules.model)
                val modelFile = modelManager.ensureModelReady { msg ->
                    WatcherState.update { it.copy(modelStatus = msg) }
                    WatcherState.appendLog(msg)
                }
                if (pipelineGeneration.get() != startGen || !isActive) return@launch
                val loadedDetector = OnnxPersonDetector(
                    modelFile = modelFile,
                    modelSpec = rules.model,
                    requestNnapi = false,
                )
                localDetector = loadedDetector
                if (pipelineGeneration.get() != startGen || !isActive) {
                    loadedDetector.close()
                    return@launch
                }
                detector = loadedDetector
                val backendLabel = loadedDetector.backendLabel

                // Silent background hardware auto-calibration on first start or model upgrade
                var effectiveConfig = activeConfig
                if (!effectiveConfig.calibrationCompleted || effectiveConfig.calibratedModelId != rules.model.id) {
                    WatcherState.update { it.copy(modelStatus = "Calibrating · $backendLabel...") }
                    val bench = loadedDetector.runSelfTest(runs = 3)
                    val profile = HardwareAutoCalibrator.chooseProfile(bench.averageMs)
                    val updatedScreening = effectiveConfig.screening.copy(sampleFps = profile.recommendedFps).clamped()
                    effectiveConfig = effectiveConfig.copy(
                        calibrationCompleted = true,
                        calibratedModelId = rules.model.id,
                        calibratedBackend = backendLabel,
                        calibratedAvgMs = bench.averageMs,
                        calibratedWidth = profile.targetWidth,
                        calibratedHeight = profile.targetHeight,
                        screening = updatedScreening,
                    )
                    activeConfig = effectiveConfig
                    SecureConfigStore(applicationContext).saveConfig(effectiveConfig)
                    val calMsg = "Auto-calibrated (${rules.model.id}): $backendLabel · avg ${bench.averageMs}ms -> " +
                        "${profile.tierLabel} (${profile.recommendedFps} FPS, ${profile.targetWidth}x${profile.targetHeight})"
                    Log.i(TAG, calMsg)
                    WatcherState.appendLog(calMsg)
                }

                if (pipelineGeneration.get() != startGen || !isActive) {
                    return@launch
                }

                WatcherState.update {
                    it.copy(
                        modelStatus = "Ready · $backendLabel",
                        effectiveFps = effectiveConfig.screening.sampleFps,
                    )
                }
                WatcherState.appendLog("Loaded ${rules.model.filename} using $backendLabel")

                val intervalMs = computeFrameIntervalMs(effectiveConfig.screening.sampleFps, lastThermalState)
                val screening = effectiveConfig.screening

                fun newSourceState(label: String, isBuiltIn: Boolean) = SourcePipelineState(
                    label = label,
                    isBuiltIn = isBuiltIn,
                    frameDiffGate = FrameDiffGate(
                        threshold = screening.frameDiffThreshold,
                        maxSkipSeconds = screening.frameDiffMaxSkipSeconds,
                    ),
                    multiCueDetector = MultiCueFallDetector(rules),
                    dwellTracker = DwellTracker(graceSeconds = screening.dwellGraceSeconds),
                    burstBuffer = BurstFrameBuffer(
                        burstFrames = screening.burstFrames,
                        burstIntervalSeconds = screening.burstIntervalSeconds,
                    ),
                    recoveryTracker = StandUpRecoveryTracker(
                        confThreshold = 0.35f,
                        minUprightRatio = rules.safety.recoveryMinUprightHeightOverWidth,
                        requiredConsecutiveFrames = rules.safety.recoveryRequiredConsecutiveFrames,
                        minRecoverySpanSeconds = rules.safety.recoveryMinSpanSeconds,
                        poseRules = rules.pose,
                        keypointConfThreshold = rules.model.keypointConfThreshold,
                    ),
                    prolongedDownTracker = ProlongedDownTracker(
                        overrideSeconds = rules.safety.prolongedDownOverrideSeconds,
                        recoveryTracker = StandUpRecoveryTracker(
                            confThreshold = 0.35f,
                            minUprightRatio = rules.safety.recoveryMinUprightHeightOverWidth,
                            requiredConsecutiveFrames = rules.safety.recoveryRequiredConsecutiveFrames,
                            minRecoverySpanSeconds = rules.safety.recoveryMinSpanSeconds,
                            poseRules = rules.pose,
                            keypointConfThreshold = rules.model.keypointConfThreshold,
                        ),
                    ),
                )

                val plannedSources = mutableListOf<Pair<String, VideoFrameSource>>()
                if (effectiveConfig.useBuiltInCamera) {
                    val sourceId = "built_in"
                    val lensLabel = if (effectiveConfig.cameraLensFacing == CameraLensFacing.FRONT) "Front" else "Back"
                    val st = newSourceState("Built-in ($lensLabel)", isBuiltIn = true)
                    sourceStates[sourceId] = st
                    val camSource = CameraXFrameSource(
                        context = applicationContext,
                        lifecycleOwner = this@EdgeWatcherService,
                        lensFacing = effectiveConfig.cameraLensFacing,
                        targetResolution = Size(effectiveConfig.calibratedWidth, effectiveConfig.calibratedHeight),
                        frameDiffGate = if (screening.frameDiffEnabled) st.frameDiffGate else null,
                        shouldForceInference = {
                            st.currentDwellSec > 0.0 ||
                                st.prolongedDownTracker.isArmed() ||
                                lastThermalState == ThermalState.PAUSED ||
                                WebAdminServerHost.hasRecentLiveViewerRequest()
                        },
                        onFrameSkippedByDiff = {
                            if (lastThermalState != ThermalState.PAUSED) {
                                lastEvaluatedFrameMonotonicSec = SystemClock.elapsedRealtime() / 1000.0
                                WatcherState.update {
                                    it.copy(
                                        framesSkippedByDiff = it.framesSkippedByDiff + 1L,
                                        pipelineHealthStatus = PipelineHealthStatus.OK,
                                    )
                                }
                            }
                        },
                        onOrientationChanged = { newRot ->
                            serviceScope.launch(inferenceDispatcher) {
                                st.dwellTracker.reset()
                                st.dwellStartedAtMonotonicSec = null
                                st.currentDwellSec = 0.0
                                st.multiCueDetector.reset()
                                st.prolongedDownTracker.reset()
                                st.burstBuffer.clear()
                                st.frameDiffGate.reset()
                                MipoLog.i(
                                    "[${st.label}] Reset dwell/baseline/burst after rotation to ${OrientationMapper.describeRotation(newRot)}",
                                )
                            }
                        },
                    )
                    plannedSources += sourceId to camSource
                }

                for (rtspCam in effectiveConfig.activeRtspCameras()) {
                    val sourceId = "rtsp_${rtspCam.id}"
                    sourceStates[sourceId] = newSourceState(rtspCam.name, isBuiltIn = false)
                    val rtspSource = Media3RtspSource(
                        context = applicationContext,
                        rtspUrl = rtspCam.rtspUrl,
                    )
                    plannedSources += sourceId to rtspSource
                }

                for ((sourceId, source) in plannedSources) {
                    val st = sourceStates[sourceId] ?: continue
                    activeSources += source
                    if (!st.isBuiltIn) {
                        registerActiveRtspSource(sourceId, source, intervalMs)
                    }
                    source.start(
                        minFrameIntervalMs = intervalMs,
                        onFrame = { frame -> onIncomingFrame(sourceId, frame) },
                        onStatus = { status, transportLabel ->
                            val activeLabel = effectiveConfig.activeSourceSummary()
                            WatcherState.update {
                                it.copy(sourceStatus = status, transportLabel = if (plannedSources.size > 1) activeLabel else transportLabel)
                            }
                            WatcherState.appendLog("[${st.label}] $status")
                            val notifText = if (plannedSources.size > 1) {
                                "$activeLabel Live · ${effectiveConfig.deviceId}"
                            } else {
                                "$status · ${effectiveConfig.deviceId}"
                            }
                            updateNotification(notifText)
                        },
                        onError = { err ->
                            Log.w(TAG, "[${st.label}] Source error: $err")
                            WatcherState.update { it.copy(sourceStatus = err) }
                            WatcherState.appendLog("[${st.label}] $err")
                            updateNotification("Reconnecting · ${effectiveConfig.deviceId}")
                        },
                    )
                }
            } catch (e: Exception) {
                if (pipelineGeneration.get() != startGen) {
                    localDetector?.close()
                    return@launch
                }
                val msg = "Startup failed: ${e.message ?: e.javaClass.simpleName}"
                Log.e(TAG, msg, e)
                WatcherState.update { it.copy(modelStatus = "Error", sourceStatus = msg) }
                WatcherState.appendLog(msg)
                stopMonitoringAndSelf()
            }
        }
    }

    private fun onIncomingFrame(sourceId: String, frame: CapturedFrame) {
        // Fan out a cloned preview frame to LiveCameraTestScreen when attached (single-stream reuse)
        dispatchPreviewTapIfAttached(sourceId, frame)

        val generation = pipelineGeneration.get()
        var startWorker = false
        synchronized(frameQueueLock) {
            // Latest-wins mailbox per source: never let a slow/contended source starve others
            // or build an unbounded Bitmap backlog. Each source keeps at most one queued frame.
            val iterator = pendingFrames.iterator()
            while (iterator.hasNext()) {
                val queued = iterator.next()
                if (queued.sourceId == sourceId) {
                    iterator.remove()
                    queued.frame.bitmap.recycle()
                }
            }
            while (pendingFrames.size >= MAX_PENDING_FRAMES) {
                pendingFrames.removeFirst().frame.bitmap.recycle()
            }
            pendingFrames.addLast(QueuedFrame(sourceId, frame, generation))
            if (!frameQueueWorkerActive) {
                frameQueueWorkerActive = true
                startWorker = true
            }
        }
        if (startWorker) {
            serviceScope.launch(inferenceDispatcher) {
                drainFrameQueue()
            }
        }
    }

    /**
     * Single-consumer inference queue. ONNX Runtime session/scratch buffers are intentionally
     * shared serially; adding more inference threads would only contend on the same session.
     * Per-source latest-frame coalescing keeps multiple RTSP feeds fair without frame loss bursts.
     */
    private suspend fun drainFrameQueue() {
        while (true) {
            val task = synchronized(frameQueueLock) {
                if (pendingFrames.isEmpty()) {
                    frameQueueWorkerActive = false
                    null
                } else {
                    pendingFrames.removeFirst()
                }
            } ?: return
            try {
                if (task.generation == pipelineGeneration.get()) {
                    processSingleFrame(task.sourceId, task.frame)
                }
            } catch (e: Exception) {
                WatcherState.appendLog("Frame processing error: ${e.javaClass.simpleName}")
            } finally {
                task.frame.bitmap.recycle()
            }
        }
    }

    private fun clearPendingFrames() {
        synchronized(frameQueueLock) {
            pendingFrames.forEach { it.frame.bitmap.recycle() }
            pendingFrames.clear()
        }
    }

    private fun processSingleFrame(sourceId: String, frame: CapturedFrame) {
        val currentDetector = detector ?: return
        val st = sourceStates[sourceId] ?: return
        val cfg = activeConfig
        val screening = cfg.screening
        val nowSec = SystemClock.elapsedRealtime() / 1000.0

        if (lastThermalState == ThermalState.PAUSED) {
            return
        }

        lastEvaluatedFrameMonotonicSec = nowSec

        st.burstBuffer.maybeAdd(nowSec) {
            YuvFrameProcessor.encodeJpeg(frame.bitmap)
        }

        // Capture up to 10 post-event frames (1 FPS) for the 25-frame Web Admin action replay
        st.activePostSequence?.let { seq ->
            if (seq.remaining > 0 && (nowSec - seq.lastCaptureSec) >= BurstFrameBuffer.DEFAULT_EVENT_CAPTURE_INTERVAL_SECONDS) {
                val frameIdx = seq.nextIndex
                val offsetSec = nowSec - seq.anchorSec
                val postJpeg = YuvFrameProcessor.encodeJpeg(frame.bitmap)
                seq.nextIndex += 1
                seq.remaining -= 1
                seq.lastCaptureSec = nowSec
                if (seq.remaining <= 0) {
                    st.activePostSequence = null
                }
                serviceScope.launch(Dispatchers.IO) {
                    localDb.saveSequenceFrame(seq.eventId, frameIdx, offsetSec, postJpeg)
                }
            }
        }

        // CameraX already runs luma-first FrameDiffGate before YUV->RGB decode/rotation;
        // run FrameDiffGate here for RTSP streams.
        if (!st.isBuiltIn && screening.frameDiffEnabled) {
            val shouldRun = st.frameDiffGate.shouldRunInference(
                lumaSample = frame.lumaSample,
                nowSeconds = nowSec,
                forceRun = st.currentDwellSec > 0.0 ||
                    st.prolongedDownTracker.isArmed() ||
                    WebAdminServerHost.hasRecentLiveViewerRequest(),
            )
            if (!shouldRun) {
                WatcherState.update {
                    it.copy(
                        framesSkippedByDiff = it.framesSkippedByDiff + 1L,
                        pipelineHealthStatus = PipelineHealthStatus.OK,
                    )
                }
                return
            }
        }

        val outcome = currentDetector.detect(frame.bitmap, screening.confThreshold)
        val partitioned = ExclusionZoneFilter.partition(
            detections = outcome.detections,
            frameWidth = frame.width,
            frameHeight = frame.height,
            zones = cfg.exclusionZones,
            sourceId = sourceId,
        )
        val cueOutcome = st.multiCueDetector.evaluate(
            detections = partitioned.activeCandidates,
            aspectRatioThreshold = screening.aspectRatioThreshold,
            confThreshold = screening.confThreshold,
            frameWidth = frame.width,
            frameHeight = frame.height,
            nowSeconds = nowSec,
        )
        val dwell = st.dwellTracker.update(cueOutcome.isFallCandidate, nowSec)
        st.deduplicator.observeFrame(cueOutcome.isFallCandidate, nowSec)
        if (dwell > 0.0 && st.dwellStartedAtMonotonicSec == null) {
            st.dwellStartedAtMonotonicSec = nowSec
        } else if (dwell == 0.0) {
            st.dwellStartedAtMonotonicSec = null
        }
        st.currentDwellSec = dwell

        // Cache latest live frame JPEG per camera source for LAN Web Admin.
        // While the live view is open the viewer-activity gate above forces fresh frames;
        // a sub-second throttle gives the 2s browser refresh a new, sharper frame each time.
        val nowWallMs = SystemClock.elapsedRealtime()
        if ((nowWallMs - st.lastSnapshotCacheMs) >= SNAPSHOT_CACHE_MIN_INTERVAL_MS) {
            st.lastSnapshotCacheMs = nowWallMs
            try {
                val rawJpeg = YuvFrameProcessor.encodeJpeg(
                    frame.bitmap,
                    maxWidth = ScreeningConfig.SNAPSHOT_JPEG_MAX_WIDTH,
                )
                val annotated = YuvFrameProcessor.drawDetectionsOverlay(
                    source = frame.bitmap,
                    detections = outcome.detections,
                    fallCandidates = cueOutcome.candidateDetections.toSet(),
                    cueReason = cueOutcome.reason,
                    excludedDetections = partitioned.excludedRestDetections.toSet(),
                    keypointConfThreshold = activeRules.model.keypointConfThreshold,
                )
                val overlayJpeg = try {
                    YuvFrameProcessor.encodeJpeg(
                        annotated,
                        maxWidth = ScreeningConfig.SNAPSHOT_JPEG_MAX_WIDTH,
                    )
                } finally {
                    if (!annotated.isRecycled) annotated.recycle()
                }
                WebAdminServerHost.putSnapshot(
                    sourceId = sourceId,
                    label = st.label,
                    isBuiltIn = st.isBuiltIn,
                    rawJpeg = rawJpeg,
                    overlayJpeg = overlayJpeg,
                )
            } catch (e: Exception) {
                MipoLog.d("Snapshot cache error: ${e.javaClass.simpleName}")
            }
        }
        val maxDwellAcrossSources = sourceStates.values.maxOfOrNull { it.currentDwellSec } ?: dwell

        // Accumulate per-minute activity metrics in memory; flush once per minute off inference thread
        val nowDate = Date()
        val minuteKey = SimpleDateFormat("yyyy-MM-dd'T'HH:mm", Locale.US).format(nowDate)
        if (st.currentMinuteKey.isNotEmpty() && st.currentMinuteKey != minuteKey) {
            val prevHadActive = st.minHadActive
            val prevHadRest = st.minHadRest
            val prevHadMulti = st.minHadMultiPerson
            val prevFrames = st.minFramesEvaluated
            val prevRoom = OpenAiResponseParser.sanitizeRoomSlug(st.label)
            val prevHourStart = "${st.currentMinuteKey.take(13)}:00:00" +
                SimpleDateFormat("XXX", Locale.US).format(nowDate)
            val prevDateKey = st.currentMinuteKey.take(10)
            val prevHhMm = st.currentMinuteKey.takeLast(5)
            val prevHourInt = st.currentMinuteKey.substring(11, 13).toIntOrNull() ?: 12
            val isNight = prevHourInt >= 22 || prevHourInt < 6
            st.minHadActive = false
            st.minHadRest = false
            st.minHadMultiPerson = false
            st.minFramesEvaluated = 0
            serviceScope.launch(Dispatchers.IO) {
                localDb.recordActivityMinute(
                    hourStartIso = prevHourStart,
                    dateKey = prevDateKey,
                    hhMm = prevHhMm,
                    room = prevRoom,
                    hadActivePerson = prevHadActive,
                    hadRestZone = prevHadRest,
                    hadMultiPerson = prevHadMulti,
                    isNightHour = isNight,
                    framesEvaluated = prevFrames,
                )
            }
        }
        st.currentMinuteKey = minuteKey
        st.minFramesEvaluated += 1
        if (outcome.detections.isNotEmpty()) st.minHadActive = true
        if (partitioned.excludedRestDetections.isNotEmpty()) st.minHadRest = true
        if (outcome.detections.size >= 2) st.minHadMultiPerson = true

        // Option A post-alert upright-recovery follow-up (NEVER triggers on empty/occluded frames)
        if (st.recoveryAlertDispatched && nowSec <= st.recoveryWindowUntilSec) {
            if (st.recoveryTracker.observeFrame(outcome.detections, nowSec)) {
                val origEventId = st.activeRecoveryEventId
                val origTimeLabel = st.activeRecoveryEventTimeLabel
                st.recoveryAlertDispatched = false
                st.activeRecoveryEventId = null
                st.activeRecoveryEventTimeLabel = ""
                st.recoveryTracker.reset()
                if (!origEventId.isNullOrBlank()) {
                    val recDate = Date()
                    val recIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(recDate)
                    val recStamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(recDate)
                    val rawFrameJpeg = YuvFrameProcessor.encodeJpeg(frame.bitmap)
                    val roomLabel = st.label
                    serviceScope.launch(Dispatchers.Default) {
                        localDb.markStage2Suppressed(origEventId, recIso)
                        val recoveryPhoto = CanvasCollageRenderer.renderSingleFrame(
                            jpegBytes = rawFrameJpeg,
                            headerText = "Mipo Home · $roomLabel · Upright $recStamp",
                            badgeText = "UPRIGHT AGAIN (re: $origTimeLabel)",
                        ).takeIf { it.isNotEmpty() }
                        if (cfg.isPureLocalModeSelected() && cfg.isPushoverConfigured()) {
                            val res = pushoverEscalator.sendRecoveryFollowUp(
                                config = cfg,
                                room = roomLabel,
                                originalTimeLabel = origTimeLabel,
                                recoveryPhotoJpeg = recoveryPhoto,
                            )
                            WatcherState.appendLog("[$roomLabel] Upright recovery (photo, siren paused): ${res.message}")
                        }
                    }
                }
            }
        } else if (st.recoveryAlertDispatched && nowSec > st.recoveryWindowUntilSec) {
            st.recoveryAlertDispatched = false
            st.activeRecoveryEventId = null
            st.activeRecoveryEventTimeLabel = ""
            st.recoveryTracker.reset()
        }

        WatcherState.update {
            it.copy(
                lastInferenceMs = outcome.inferenceMs,
                framesProcessed = it.framesProcessed + 1L,
                dwellSeconds = maxDwellAcrossSources,
                pipelineHealthStatus = PipelineHealthStatus.OK,
            )
        }

        // Prolonged-Down Safety Override (Long-Lie Fallback): if Vision AI initially dismissed
        // this incident as false positive, keep watching; occlusion NEVER resets timer.
        if (st.prolongedDownTracker.isArmed()) {
            val overrideTrigger = st.prolongedDownTracker.observeFrame(outcome.detections, nowSec)
            if (overrideTrigger != null && !localDb.hasOpenEscalationForRoom(st.label)) {
                val roomLabel = st.label
                val currentJpeg = YuvFrameProcessor.encodeJpeg(frame.bitmap)
                val labeledFrames = st.burstBuffer.selectEventFrames(
                    currentJpeg = currentJpeg,
                    nowSeconds = nowSec,
                    dwellStartSeconds = nowSec - overrideTrigger.downDurationSeconds,
                )
                val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(nowDate)
                val shortTimeLabel = SimpleDateFormat("HH:mm", Locale.US).format(nowDate)
                val timestampIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(nowDate)
                val eventId = "evt_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
                val rulesSnapshot = activeRules
                MipoLog.w(
                    "[$roomLabel] Prolonged-down safety override after ${overrideTrigger.downDurationSeconds}s " +
                        "(prior AI dismissed: '${overrideTrigger.priorAiReason ?: "not a fall"}') -> escalating with fresh 3-frame collage.",
                )
                serviceScope.launch(Dispatchers.Default) {
                    val alertLang = cfg.resolvedAlertLanguage()
                    val collage = CanvasCollageRenderer.render(
                        frames = labeledFrames.map { it.jpegBytes },
                        roomLabel = roomLabel,
                        timestampLabel = stamp,
                        frameLabels = labeledFrames.map { LocalizedAlertTemplates.localizeFrameLabel(it.label, alertLang) },
                    )
                    val backend = AlertBackendFactory.create(
                        config = cfg,
                        db = localDb,
                        falsePositiveStore = falsePositiveStore,
                        verifier = visionVerifier,
                        escalator = pushoverEscalator,
                        escalationScope = serviceScope,
                        rules = rulesSnapshot,
                        cloudClient = cloudClient,
                        onCustomKeySafetyNetTriggered = ::recordCustomKeySafetyNetNotice,
                        onCloudQuotaUpdated = ::updateCloudQuotaSnapshot,
                    )
                    val overrideResult = backend.dispatchAlert(
                        input = AlertEventInput(
                            eventId = eventId,
                            timestampIso = timestampIso,
                            triggerSource = TriggerSource.VISION_DWELL,
                            room = roomLabel,
                            cues = overrideTrigger.cues,
                            collageJpeg = collage.takeIf { it.isNotEmpty() },
                            skipAiVerification = true,
                            prolongedDownOverride = ProlongedDownOverrideContext(
                                downDurationSeconds = overrideTrigger.downDurationSeconds,
                                priorAiConfidence = overrideTrigger.priorAiConfidence,
                                priorAiReason = overrideTrigger.priorAiReason,
                            ),
                        ),
                        config = cfg,
                    )
                    if (overrideResult.anyAlertDispatched()) {
                        st.deduplicator.recordDispatched(nowSec, overrideResult.aiVerdict)
                        st.recoveryAlertDispatched = true
                        st.activeRecoveryEventId = eventId
                        st.activeRecoveryEventTimeLabel = shortTimeLabel
                        st.recoveryWindowUntilSec = nowSec + 300.0
                    }
                    WatcherState.appendLog("[$roomLabel] ${overrideResult.summary}")
                    WatcherState.update {
                        it.copy(
                            lastAlertSummary = overrideResult.summary,
                            activeEscalationCount = localDb.getOpenEscalations().size,
                            journalRevision = it.journalRevision + 1,
                        )
                    }
                }
            }
        }

        if (dwell >= screening.dwellSeconds &&
            !st.prolongedDownTracker.isArmed() &&
            (nowSec - st.lastCandidateMonotonicSec) >= screening.cooldownSeconds
        ) {
            val roomLabel = st.label
            val hasOpen = localDb.hasOpenEscalationForRoom(roomLabel)
            val dedupDecision = st.deduplicator.canTrigger(nowSec, hasOpen)
            if (dedupDecision != DedupDecision.ALLOW) {
                MipoLog.d("[$roomLabel] Alert suppressed by IncidentDeduplicator: $dedupDecision (dwell=${String.format(Locale.US, "%.1f", dwell)}s, open=$hasOpen)")
                st.dwellTracker.reset()
                st.dwellStartedAtMonotonicSec = null
                st.currentDwellSec = 0.0
                return
            }

            val incidentStartSec = st.dwellStartedAtMonotonicSec ?: (nowSec - dwell)
            val currentJpeg = YuvFrameProcessor.encodeJpeg(frame.bitmap)
            val labeledFrames = st.burstBuffer.selectEventFrames(
                currentJpeg = currentJpeg,
                nowSeconds = nowSec,
                dwellStartSeconds = st.dwellStartedAtMonotonicSec,
            )
            val preEventFrames = st.burstBuffer.selectPreEventFrames(
                currentJpeg = currentJpeg,
                nowSeconds = nowSec,
                windowSeconds = BurstFrameBuffer.DEFAULT_PRE_EVENT_WINDOW_SECONDS,
                maxFrames = BurstFrameBuffer.DEFAULT_PRE_EVENT_MAX_FRAMES,
            )
            st.lastCandidateMonotonicSec = nowSec
            st.dwellTracker.reset()
            st.dwellStartedAtMonotonicSec = null
            st.currentDwellSec = 0.0
            st.recoveryTracker.reset()
            val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(nowDate)
            val shortTimeLabel = SimpleDateFormat("HH:mm", Locale.US).format(nowDate)
            val timestampIso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(nowDate)
            val dateKey = timestampIso.take(10)
            val eventId = "evt_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
            val cueName = cueOutcome.reason.name
            val rulesSnapshot = activeRules
            val triggerFrameWidth = frame.width
            val triggerFrameHeight = frame.height
            val triggerZones = cfg.exclusionZones
            val triggerDetections = outcome.detections
            st.activePostSequence = PostSequenceCapture(
                eventId = eventId,
                anchorSec = nowSec,
                nextIndex = preEventFrames.size,
                remaining = BurstFrameBuffer.DEFAULT_POST_EVENT_MAX_FRAMES,
                lastCaptureSec = nowSec,
            )
            serviceScope.launch(Dispatchers.IO) {
                for ((idx, bf) in preEventFrames.withIndex()) {
                    localDb.saveSequenceFrame(eventId, idx, bf.timestampSeconds - nowSec, bf.jpegBytes)
                }
            }

            WatcherState.update {
                it.copy(
                    candidatesCount = it.candidatesCount + 1,
                    lastCandidateAt = stamp,
                    dwellSeconds = sourceStates.values.maxOfOrNull { s -> s.currentDwellSec } ?: 0.0,
                )
            }
            val msg = String.format(
                Locale.US,
                "[%s] Posture held %.1fs (%s) -> dispatching %d-frame cross-event alert (%s).",
                roomLabel,
                dwell,
                cueName,
                labeledFrames.size,
                labeledFrames.joinToString(" / ") { it.label },
            )
            Log.i(TAG, msg)
            WatcherState.appendLog(msg)

            serviceScope.launch(Dispatchers.Default) {
                localDb.saveEventPoseTrace(
                    eventId = eventId,
                    timestampIso = timestampIso,
                    room = roomLabel,
                    cueReason = cueName,
                    dwellSeconds = dwell,
                    frameWidth = triggerFrameWidth,
                    frameHeight = triggerFrameHeight,
                    exclusionZones = triggerZones,
                    detections = triggerDetections,
                )
                localDb.incrementDailyScreened(dateKey)
                val alertLang = cfg.resolvedAlertLanguage()
                val collage = CanvasCollageRenderer.render(
                    frames = labeledFrames.map { it.jpegBytes },
                    roomLabel = roomLabel,
                    timestampLabel = stamp,
                    frameLabels = labeledFrames.map { LocalizedAlertTemplates.localizeFrameLabel(it.label, alertLang) },
                )
                val backend = AlertBackendFactory.create(
                    config = cfg,
                    db = localDb,
                    falsePositiveStore = falsePositiveStore,
                    verifier = visionVerifier,
                    escalator = pushoverEscalator,
                    escalationScope = serviceScope,
                    rules = rulesSnapshot,
                    cloudClient = cloudClient,
                    onCustomKeySafetyNetTriggered = ::recordCustomKeySafetyNetNotice,
                    onCloudQuotaUpdated = ::updateCloudQuotaSnapshot,
                )
                val outcomeResult = backend.dispatchAlert(
                    input = AlertEventInput(
                        eventId = eventId,
                        timestampIso = timestampIso,
                        triggerSource = TriggerSource.VISION_DWELL,
                        room = roomLabel,
                        cues = listOf(cueName),
                        collageJpeg = collage.takeIf { it.isNotEmpty() },
                    ),
                    config = cfg,
                )
                localDb.updateEventPoseTraceVerdict(
                    eventId = eventId,
                    aiVerdict = outcomeResult.aiVerdict.name,
                    aiConfidence = outcomeResult.aiConfidence,
                    aiReason = outcomeResult.aiReason,
                    resolution = outcomeResult.resolution.name,
                )
                if (outcomeResult.anyAlertDispatched()) {
                    st.deduplicator.recordDispatched(nowSec, outcomeResult.aiVerdict)
                    st.recoveryAlertDispatched = true
                    st.activeRecoveryEventId = eventId
                    st.activeRecoveryEventTimeLabel = shortTimeLabel
                    st.recoveryWindowUntilSec = nowSec + 300.0
                } else if (outcomeResult.aiVerdict == AiVerdict.FILTERED_FALSE_POSITIVE &&
                    rulesSnapshot.safety.prolongedDownOverrideEnabled
                ) {
                    val shouldArmOverride = ProlongedDownTracker.shouldArmAfterAiDismissal(
                        cueReason = cueOutcome.reason,
                        aiConfidence = outcomeResult.aiConfidence,
                        skipWeakCueAiConf = rulesSnapshot.safety.overrideSkipWeakCueAiConf,
                    )
                    if (shouldArmOverride) {
                        st.prolongedDownTracker.armAfterAiDismissal(
                            downStartSeconds = incidentStartSec,
                            aiConfidence = outcomeResult.aiConfidence,
                            aiReason = outcomeResult.aiReason,
                            cues = listOf(cueName),
                        )
                        MipoLog.i(
                            "[$roomLabel] Armed ProlongedDownTracker (${rulesSnapshot.safety.prolongedDownOverrideSeconds.toInt()}s) after AI dismissal.",
                        )
                    } else {
                        MipoLog.i(
                            "[$roomLabel] Skipped ProlongedDownTracker for weak box-only cue ($cueName) dismissed by Cloud AI (conf=${outcomeResult.aiConfidence}).",
                        )
                    }
                } else {
                    MipoLog.d("[$roomLabel] Dispatch did not send Pushover (ai=${outcomeResult.aiVerdict}, res=${outcomeResult.resolution})")
                }
                WatcherState.appendLog("[$roomLabel] ${outcomeResult.summary}")
                WatcherState.update {
                    it.copy(
                        lastAlertSummary = outcomeResult.summary,
                        activeEscalationCount = localDb.getOpenEscalations().size,
                        journalRevision = it.journalRevision + 1,
                    )
                }
            }
        }
    }

    private fun startThermalMonitor() {
        thermalJob?.cancel()
        thermalJob = serviceScope.launch {
            while (isActive) {
                val snap = thermalGuard.sample()
                val prev = lastThermalState
                val nowMs = SystemClock.elapsedRealtime()
                val nowSec = nowMs / 1000.0
                lastThermalState = snap.thermalState

                if (snap.thermalState == ThermalState.PAUSED) {
                    if (thermalPausedSinceMonotonicSec == null) {
                        thermalPausedSinceMonotonicSec = nowSec
                    }
                } else {
                    thermalPausedSinceMonotonicSec = null
                }

                val health = healthGate.evaluate(
                    isRunning = true,
                    lastEvaluatedFrameAtSec = lastEvaluatedFrameMonotonicSec,
                    thermalPausedSinceSec = thermalPausedSinceMonotonicSec,
                    nowSeconds = nowSec,
                )
                val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                localDb.recordDailyHealthSample(todayKey, health.isHealthy)

                val effectiveFps = when (snap.thermalState) {
                    ThermalState.NORMAL -> activeConfig.screening.sampleFps
                    ThermalState.THROTTLED -> minOf(1.0, activeConfig.screening.sampleFps)
                    ThermalState.PAUSED -> 0.0
                }
                WatcherState.update {
                    it.copy(
                        batteryPercent = snap.percent,
                        isCharging = snap.isCharging,
                        batteryTempC = snap.temperatureCelsius,
                        thermalState = snap.thermalState,
                        pipelineHealthStatus = health.status,
                        effectiveFps = effectiveFps,
                    )
                }

                if (nowMs - lastTelemetryLogMs >= 60_000L) {
                    lastTelemetryLogMs = nowMs
                    val st = WatcherState.state.value
                    Log.i(
                        TAG,
                        String.format(
                            Locale.US,
                            "Telemetry: ep=%s fps=%.1f infer=%dms processed=%d skipped=%d batt=%d%% temp=%.1fC thermal=%s health=%s",
                            detector?.backendLabel ?: "none",
                            effectiveFps,
                            st.lastInferenceMs,
                            st.framesProcessed,
                            st.framesSkippedByDiff,
                            snap.percent,
                            snap.temperatureCelsius,
                            snap.thermalState.name,
                            health.status.name,
                        ),
                    )
                }

                if (snap.thermalState != prev) {
                    val tempStr = String.format(Locale.US, "%.1f°C", snap.temperatureCelsius)
                    when (snap.thermalState) {
                        ThermalState.PAUSED -> {
                            Log.w(TAG, "Thermal guard PAUSED inference ($tempStr >= 46°C)")
                            WatcherState.appendLog("Thermal guard PAUSED inference ($tempStr >= 46°C)")
                            WatcherState.update { it.copy(thermalPauseCountToday = it.thermalPauseCountToday + 1) }
                            updateNotification("Thermal pause ($tempStr) · cooling down")
                        }
                        ThermalState.THROTTLED -> {
                            Log.w(TAG, "Thermal guard THROTTLED to 1 FPS ($tempStr >= 42°C)")
                            WatcherState.appendLog("Thermal guard THROTTLED to 1 FPS ($tempStr >= 42°C)")
                            activeSources.forEach { it.updateFrameInterval(1000L) }
                            updateNotification("Throttled 1 FPS ($tempStr) · ${activeConfig.deviceId}")
                        }
                        ThermalState.NORMAL -> {
                            Log.i(TAG, "Thermal guard resumed NORMAL ($tempStr < 40°C)")
                            WatcherState.appendLog("Thermal guard resumed NORMAL ($tempStr < 40°C)")
                            val targetInterval = computeFrameIntervalMs(activeConfig.screening.sampleFps, ThermalState.NORMAL)
                            activeSources.forEach { it.updateFrameInterval(targetInterval) }
                            updateNotification("Monitoring · ${activeConfig.deviceId}")
                        }
                    }
                }
                delay(15_000L)
            }
        }
    }

    private fun startHeartbeatLoop(config: WatcherConfig) {
        heartbeatJob?.cancel()
        if (config.isCloudModeSelected()) {
            if (!config.isCloudRegistered()) {
                MipoLog.i("Cloud check-in idle (waiting for Cloud Free email activation).")
                WatcherState.appendLog("Cloud check-in waiting for email activation.")
                return
            }
        } else if (!config.isHealthchecksConfigured()) {
            MipoLog.i("External check-in disabled (Pure Local Mode with no Healthchecks URL).")
            WatcherState.appendLog("External check-in disabled (not configured).")
            return
        }
        heartbeatJob = serviceScope.launch(Dispatchers.IO) {
            val store = SecureConfigStore(applicationContext)
            // Fast initial check-in: wait briefly for first evaluated frame (up to 15s total)
            delay(3_000L)
            var waitCount = 0
            while (isActive && lastEvaluatedFrameMonotonicSec == null && waitCount < 12) {
                delay(1_000L)
                waitCount += 1
            }
            while (isActive) {
                val nowSec = SystemClock.elapsedRealtime() / 1000.0
                val health = healthGate.evaluate(
                    isRunning = true,
                    lastEvaluatedFrameAtSec = lastEvaluatedFrameMonotonicSec,
                    thermalPausedSinceSec = thermalPausedSinceMonotonicSec,
                    nowSeconds = nowSec,
                )
                val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                localDb.recordDailyHealthSample(todayKey, health.isHealthy)
                val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())

                var okCombined = health.isHealthy
                val detailParts = mutableListOf<String>()
                val latestCfg = activeConfig

                if (latestCfg.isCloudModeSelected()) {
                    if (latestCfg.isCloudRegistered()) {
                        val uptimeSec = if (WebAdminServerHost.serviceStartedAtMs > 0L) {
                            ((System.currentTimeMillis() - WebAdminServerHost.serviceStartedAtMs) / 1000L).toInt().coerceAtLeast(0)
                        } else {
                            0
                        }
                        val cloudHb = cloudClient.sendHeartbeat(
                            baseUrl = latestCfg.cloudBaseUrl,
                            deviceToken = latestCfg.cloudDeviceToken,
                            pipelineHealthState = health.status.name,
                            localDate = todayKey,
                            healthyMinutesToday = if (health.isHealthy) uptimeSec / 60 else 0,
                            uptimeSeconds = uptimeSec,
                            appVersion = BuildConfig.VERSION_NAME,
                            language = latestCfg.resolvedAlertLanguage(),
                        )
                        if (cloudHb.ok) {
                            detailParts += "Mipo Cloud OK (${cloudHb.tier}, ${cloudHb.quotaRemaining} left)"
                            val updated = latestCfg.copy(
                                cloudEmailVerified = cloudHb.emailVerified,
                                cloudPhoneVerified = cloudHb.phoneVerified,
                                cloudTier = cloudHb.tier,
                                cloudActiveDays = cloudHb.activeDays,
                                cloudMonthlyAiRemaining = cloudHb.quotaRemaining,
                                cloudMonthlyVoiceRemaining = cloudHb.voiceQuotaRemaining,
                                cloudQuotaResetAt = cloudHb.quotaResetAt.ifBlank { latestCfg.cloudQuotaResetAt },
                            )
                            activeConfig = updated
                            store.saveConfig(updated)
                            WatcherState.update {
                                it.copy(
                                    cloudTier = cloudHb.tier,
                                    cloudActiveDays = cloudHb.activeDays,
                                    cloudQuotaRemaining = cloudHb.quotaRemaining,
                                    cloudQuotaResetAt = updated.cloudQuotaResetAt,
                                )
                            }
                        } else {
                            okCombined = false
                            detailParts += "Mipo Cloud ${cloudHb.message}"
                        }
                    }
                } else if (latestCfg.isHealthchecksConfigured()) {
                    val res = heartbeatClient.pingHealthchecks(
                        pingUrl = latestCfg.healthchecksUrl,
                        isHealthy = health.isHealthy,
                    )
                    okCombined = okCombined && res.ok
                    detailParts += if (res.ok) "Healthchecks OK" else "Healthchecks ${res.message}"
                }

                val detail = detailParts.joinToString(" · ").ifBlank { health.status.name }
                store.saveLastHeartbeat(stamp, okCombined, detail)
                WatcherState.update {
                    it.copy(
                        pipelineHealthStatus = health.status,
                        lastHeartbeatAt = stamp,
                        lastHeartbeatOk = okCombined,
                        lastHeartbeatDetail = detail,
                    )
                }
                if (okCombined) {
                    MipoLog.i("Health-gated heartbeat OK ($detail)")
                    WatcherState.appendLog("Health-gated heartbeat OK ($detail)")
                } else {
                    MipoLog.w("Heartbeat degraded/failed ($detail)")
                    WatcherState.appendLog("Heartbeat degraded/failed ($detail)")
                }
                delay(config.heartbeatIntervalSeconds * 1000L)
            }
        }
    }

    private fun startTelemetryLoop(config: WatcherConfig) {
        telemetryJob?.cancel()
        if (!config.isCloudModeSelected() || !config.telemetryOptIn) return
        telemetryJob = serviceScope.launch(Dispatchers.IO) {
            val store = SecureConfigStore(applicationContext)
            delay(5 * 60_000L)
            while (isActive) {
                val cfg = activeConfig
                if (!cfg.isCloudModeSelected() || !cfg.telemetryOptIn) break
                val cal = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
                val yesterdayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
                if (store.loadLastTelemetryDate() != yesterdayKey) {
                    val summary = localDb.getDailySummaries(maxDays = 7).firstOrNull { it.date == yesterdayKey }
                    val st = WatcherState.state.value
                    val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Build.SOC_MODEL.ifBlank { Build.HARDWARE }
                    } else {
                        Build.HARDWARE
                    }
                    val payloadJson = DailyTelemetryBuilder.buildJson(
                        AnonymousTelemetryPayload(
                            anonId = cfg.telemetryAnonId.ifBlank { "anon_local" },
                            date = yesterdayKey,
                            appVersion = BuildConfig.VERSION_NAME,
                            modelId = activeRules.model.id,
                            socModel = soc,
                            androidSdk = Build.VERSION.SDK_INT,
                            videoSourceType = cfg.videoSource.name,
                            avgInferenceMs = cfg.calibratedAvgMs.takeIf { it > 0L } ?: st.lastInferenceMs,
                            thermalPauseCount = st.thermalPauseCountToday,
                            screenedCandidates = summary?.screenedCandidates ?: 0,
                            aiFilteredFalsePositives = summary?.aiFilteredFalsePositives ?: 0,
                            pipelineHealthyRatio = summary?.pipelineHealthyRatio ?: 1.0,
                        ),
                    )
                    val res = cloudClient.sendDailyTelemetry(cfg.cloudBaseUrl, payloadJson)
                    if (res.ok) {
                        store.saveLastTelemetryDate(yesterdayKey)
                        MipoLog.d("Opt-in anonymous daily stats sent for $yesterdayKey")
                    }
                }
                delay(6 * 3600_000L)
            }
        }
    }

    private fun recordCustomKeySafetyNetNotice(notice: String) {
        val store = SecureConfigStore(applicationContext)
        val nowMs = System.currentTimeMillis()
        if (ByokFallbackCooldown.shouldShowReminder(store.loadByokFallbackLastNotifiedMs(), nowMs)) {
            store.recordByokFallbackNotice(nowMs, notice)
            WatcherState.update { it.copy(byokFallbackNotice = notice) }
        }
    }

    private fun updateCloudQuotaSnapshot(aiRemaining: Int, voiceRemaining: Int, tier: String) {
        val updated = activeConfig.copy(
            cloudTier = tier,
            cloudMonthlyAiRemaining = aiRemaining,
            cloudMonthlyVoiceRemaining = voiceRemaining,
        )
        activeConfig = updated
        SecureConfigStore(applicationContext).saveConfig(updated)
        WatcherState.update {
            it.copy(
                cloudTier = tier,
                cloudQuotaRemaining = aiRemaining,
            )
        }
    }

    private fun resumeOpenEscalations(config: WatcherConfig) {
        if (!config.isPureLocalModeSelected() || !config.isPushoverConfigured()) return
        serviceScope.launch(Dispatchers.IO) {
            val open = localDb.getOpenEscalations()
            WatcherState.update { it.copy(activeEscalationCount = open.size) }
            for (rec in open) {
                WatcherState.appendLog("Resuming open escalation ${rec.eventId} (${rec.stage.name})")
                launch {
                    pushoverEscalator.monitorEscalation(
                        initialRecord = rec,
                        config = config,
                        loadCollage = { ref -> localDb.readEventCollage(ref) },
                    )
                    WatcherState.update {
                        it.copy(
                            activeEscalationCount = localDb.getOpenEscalations().size,
                            journalRevision = it.journalRevision + 1,
                        )
                    }
                }
            }
        }
    }

    private fun startDigestLoop(config: WatcherConfig) {
        digestJob?.cancel()
        if (!config.isPureLocalModeSelected() || config.digestSchedule == DigestSchedule.OFF || !config.isPushoverConfigured()) {
            return
        }
        digestJob = serviceScope.launch(Dispatchers.IO) {
            val store = SecureConfigStore(applicationContext)
            delay(60_000L)
            while (isActive) {
                val cal = Calendar.getInstance()
                val periodKey = if (config.digestSchedule == DigestSchedule.WEEKLY) {
                    String.format(Locale.US, "%d-W%02d", cal.get(Calendar.YEAR), cal.get(Calendar.WEEK_OF_YEAR))
                } else {
                    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
                }
                val lastKey = store.loadLastDigestPeriodKey()
                val shouldSend = DigestScheduleEvaluator.shouldSendDigest(
                    schedule = config.digestSchedule,
                    digestHour = config.digestHour,
                    dayOfWeekSunday1To7 = cal.get(Calendar.DAY_OF_WEEK),
                    hourOfDay = cal.get(Calendar.HOUR_OF_DAY),
                    periodKey = periodKey,
                    lastSentPeriodKey = lastKey,
                )
                if (shouldSend) {
                    val days = localDb.getDailySummaries(maxDays = if (config.digestSchedule == DigestSchedule.WEEKLY) 7 else 1)
                    val totalActive = days.sumOf { it.totalActiveMinutes }
                    val healthyRatio = if (days.isNotEmpty()) days.map { it.pipelineHealthyRatio }.average() else 1.0
                    val screened = days.sumOf { it.screenedCandidates }
                    val filtered = days.sumOf { it.aiFilteredFalsePositives }
                    val st = WatcherState.state.value
                    val html = DigestHtmlFormatter.buildHtml(
                        homeName = config.deviceId,
                        periodLabel = periodKey,
                        totalActiveMinutes = totalActive,
                        healthyRatio = healthyRatio,
                        screenedCandidates = screened,
                        aiFilteredFalsePositives = filtered,
                        batteryPercent = st.batteryPercent,
                        batteryTempC = st.batteryTempC,
                    )
                    val res = pushoverEscalator.sendWeeklyDigest(config, html)
                    if (res.ok) {
                        store.saveLastDigestPeriodKey(periodKey)
                        WatcherState.appendLog("Everything OK digest sent ($periodKey)")
                    } else {
                        WatcherState.appendLog("Digest send failed: ${res.message}")
                    }
                }
                delay(30 * 60_000L)
            }
        }
    }

    private fun teardownPipeline() {
        pipelineGeneration.incrementAndGet()
        pipelineStartupJob?.cancel()
        pipelineStartupJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        digestJob?.cancel()
        digestJob = null
        telemetryJob?.cancel()
        telemetryJob = null
        thermalJob?.cancel()
        thermalJob = null

        activeSources.forEach { src ->
            try {
                src.stop()
            } catch (_: Exception) {
                // Best-effort teardown
            }
        }
        activeSources.clear()
        clearActiveRtspSources()
        sourceStates.clear()
        clearPendingFrames()

        detector?.close()
        detector = null

        releaseLocks()
        WatcherState.resetStopped()
    }

    private fun stopMonitoringAndSelf() {
        teardownPipeline()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireLocks() {
        releaseLocks()
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "OpenMipo:EdgeWatcher").apply {
            setReferenceCounted(false)
            acquire()
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm.createWifiLock(lockMode, "OpenMipo:EdgeWifi").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseLocks() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
        wifiLock?.let {
            if (it.isHeld) it.release()
        }
        wifiLock = null
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notification_channel_desc)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun startForegroundCompat(contentText: String, sourceType: VideoSourceType) {
        lastNotificationText = contentText
        lastNotificationUpdateMs = SystemClock.elapsedRealtime()
        val notification = buildNotification(contentText)
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            when (sourceType) {
                VideoSourceType.BUILT_IN_CAMERA -> ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                VideoSourceType.RTSP -> ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            }
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgType)
    }

    private fun updateNotification(contentText: String, force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        // Never swallow genuine state-transition updates (e.g. "Starting..." -> "Live").
        // Only throttle repeated identical updates.
        if (!force && contentText == lastNotificationText && (now - lastNotificationUpdateMs) < 2_000L) {
            return
        }
        lastNotificationText = contentText
        lastNotificationUpdateMs = now
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, EdgeWatcherService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun computeFrameIntervalMs(sampleFps: Double, thermal: ThermalState): Long {
        val fps = when (thermal) {
            ThermalState.THROTTLED -> minOf(1.0, sampleFps)
            else -> sampleFps
        }.coerceAtLeast(0.5)
        return (1000.0 / fps).toLong()
    }

    companion object {
        private const val TAG = "OpenMipo"
        private const val CHANNEL_ID = "openmipo_hub_monitor_channel"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "com.openmipo.hub.ACTION_START"
        private const val ACTION_RESTART = "com.openmipo.hub.ACTION_RESTART"
        private const val ACTION_STOP = "com.openmipo.hub.ACTION_STOP"
        private const val MAX_PENDING_FRAMES = 6
        private const val SNAPSHOT_CACHE_MIN_INTERVAL_MS = 800L
        private const val COLD_BOOT_STAGGER_WINDOW_MS = 25_000L
        private const val COLD_BOOT_STAGGER_DELAY_MS = 10_000L

        private data class ActiveRtspHandle(
            val source: VideoFrameSource,
            val baseIntervalMs: Long,
        )

        private class PreviewTap(
            val minIntervalMs: Long,
            val onFrame: (Bitmap, Int, Int) -> Unit,
        ) {
            val lastDeliveredAtMs = AtomicLong(0L)
        }

        private val activeRtspSourcesById = java.util.concurrent.ConcurrentHashMap<String, ActiveRtspHandle>()
        private val previewTapsById = java.util.concurrent.ConcurrentHashMap<String, PreviewTap>()

        private fun registerActiveRtspSource(sourceId: String, source: VideoFrameSource, baseIntervalMs: Long) {
            activeRtspSourcesById[sourceId] = ActiveRtspHandle(source, baseIntervalMs)
            previewTapsById[sourceId]?.let { tap ->
                source.updateFrameInterval(minOf(baseIntervalMs, tap.minIntervalMs))
            }
        }

        private fun clearActiveRtspSources() {
            activeRtspSourcesById.clear()
        }

        private fun dispatchPreviewTapIfAttached(sourceId: String, frame: CapturedFrame) {
            val tap = previewTapsById[sourceId] ?: return
            val nowMs = SystemClock.elapsedRealtime()
            val prevMs = tap.lastDeliveredAtMs.get()
            if (nowMs - prevMs < tap.minIntervalMs) return
            if (!tap.lastDeliveredAtMs.compareAndSet(prevMs, nowMs)) return
            val cloned = try {
                frame.bitmap.copy(Bitmap.Config.ARGB_8888, false)
            } catch (_: Exception) {
                null
            } ?: return
            try {
                tap.onFrame(cloned, frame.width, frame.height)
            } catch (_: Exception) {
                if (!cloned.isRecycled) cloned.recycle()
            }
        }

        fun hasActiveRtspSource(sourceId: String): Boolean =
            sourceId.isNotBlank() && activeRtspSourcesById.containsKey(sourceId)

        fun registerPreviewTap(
            sourceId: String,
            minIntervalMs: Long,
            onFrame: (Bitmap, Int, Int) -> Unit,
        ): () -> Unit {
            val tap = PreviewTap(minIntervalMs.coerceAtLeast(150L), onFrame)
            previewTapsById[sourceId] = tap
            activeRtspSourcesById[sourceId]?.let { handle ->
                handle.source.updateFrameInterval(minOf(handle.baseIntervalMs, tap.minIntervalMs))
            }
            return {
                previewTapsById.remove(sourceId, tap)
                activeRtspSourcesById[sourceId]?.let { handle ->
                    handle.source.updateFrameInterval(handle.baseIntervalMs)
                }
            }
        }

        fun start(context: Context) {
            val intent = Intent(context, EdgeWatcherService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(context, intent)
        }

        fun restart(context: Context) {
            val intent = Intent(context, EdgeWatcherService::class.java).setAction(ACTION_RESTART)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, EdgeWatcherService::class.java))
        }
    }
}
