package com.openmipo.hub.core

import java.util.Locale

data class VisionModelSpec(
    val id: String = DEFAULT_MODEL_ID,
    val filename: String = DEFAULT_MODEL_FILENAME,
    val url: String = DEFAULT_MODEL_URL,
    val inputSize: Int = DEFAULT_INPUT_SIZE,
    val personClassId: Int = ScreeningConfig.PERSON_CLASS_ID,
    val confThreshold: Float = ScreeningConfig.DEFAULT_CONF_THRESHOLD,
    val iouThreshold: Float = DEFAULT_IOU_THRESHOLD,
    val keypointConfThreshold: Float = DEFAULT_KEYPOINT_CONF_THRESHOLD,
) {
    fun clamped(): VisionModelSpec = copy(
        id = id.trim().ifBlank { DEFAULT_MODEL_ID },
        filename = filename.trim().ifBlank { DEFAULT_MODEL_FILENAME },
        url = url.trim().ifBlank { DEFAULT_MODEL_URL },
        inputSize = inputSize.coerceIn(320, 1280),
        personClassId = personClassId.coerceAtLeast(0),
        confThreshold = confThreshold.coerceIn(0.10f, 0.95f),
        iouThreshold = iouThreshold.coerceIn(0.10f, 0.90f),
        keypointConfThreshold = keypointConfThreshold.coerceIn(0.10f, 0.90f),
    )

    companion object {
        const val DEFAULT_MODEL_ID = "yolo26n-pose"
        const val DEFAULT_MODEL_FILENAME = "yolo26n-pose.onnx"
        const val DEFAULT_MODEL_URL =
            "https://huggingface.co/onnx-community/yolo26n-pose-ONNX/resolve/main/onnx/model.onnx"
        const val DEFAULT_INPUT_SIZE = 640
        const val DEFAULT_IOU_THRESHOLD = 0.45f
        const val DEFAULT_KEYPOINT_CONF_THRESHOLD = 0.35f
    }
}

data class FallDetectionRules(
    val aspectRatioThreshold: Float = ScreeningConfig.DEFAULT_ASPECT_RATIO_THRESHOLD,
    val dwellSeconds: Double = ScreeningConfig.DEFAULT_DWELL_SECONDS,
    val dwellGraceSeconds: Double = ScreeningConfig.DEFAULT_DWELL_GRACE_SECONDS,
    val cooldownSeconds: Double = ScreeningConfig.DEFAULT_COOLDOWN_SECONDS,
    val heightDropRatio: Float = DEFAULT_HEIGHT_DROP_RATIO,
    val minCenterDropFraction: Float = DEFAULT_MIN_CENTER_DROP_FRACTION,
    val minSlumpAspectRatio: Float = DEFAULT_MIN_SLUMP_ASPECT_RATIO,
    val uprightMinHeightOverWidth: Float = DEFAULT_UPRIGHT_MIN_H_OVER_W,
    val baselineEmaAlpha: Float = DEFAULT_BASELINE_EMA_ALPHA,
) {
    fun clamped(): FallDetectionRules = copy(
        aspectRatioThreshold = aspectRatioThreshold.coerceIn(0.80f, 2.50f),
        dwellSeconds = dwellSeconds.coerceIn(0.5, 30.0),
        dwellGraceSeconds = dwellGraceSeconds.coerceIn(0.0, 10.0),
        cooldownSeconds = cooldownSeconds.coerceIn(5.0, 300.0),
        heightDropRatio = heightDropRatio.coerceIn(0.30f, 0.95f),
        minCenterDropFraction = minCenterDropFraction.coerceIn(0.01f, 0.50f),
        minSlumpAspectRatio = minSlumpAspectRatio.coerceIn(0.40f, 1.50f),
        uprightMinHeightOverWidth = uprightMinHeightOverWidth.coerceIn(1.05f, 3.00f),
        baselineEmaAlpha = baselineEmaAlpha.coerceIn(0.02f, 0.80f),
    )

    companion object {
        const val DEFAULT_HEIGHT_DROP_RATIO = 0.68f
        const val DEFAULT_MIN_CENTER_DROP_FRACTION = 0.06f
        const val DEFAULT_MIN_SLUMP_ASPECT_RATIO = 0.72f
        const val DEFAULT_UPRIGHT_MIN_H_OVER_W = 1.35f
        const val DEFAULT_BASELINE_EMA_ALPHA = 0.20f
    }
}

data class PoseFallRules(
    val enabled: Boolean = true,
    val torsoFallAngleDeg: Float = DEFAULT_TORSO_FALL_ANGLE_DEG,
    val uprightMaxTorsoTiltDeg: Float = DEFAULT_UPRIGHT_MAX_TORSO_TILT_DEG,
    val closeUpUpperBodySuppress: Boolean = true,
    val edgePartialBodySuppress: Boolean = true,
    val edgeMarginRatio: Float = DEFAULT_EDGE_MARGIN_RATIO,
    val edgePartialMinKeypoints: Int = DEFAULT_EDGE_PARTIAL_MIN_KEYPOINTS,
    val bottomShallowMaxHeightRatio: Float = DEFAULT_BOTTOM_SHALLOW_MAX_HEIGHT_RATIO,
    val wallSlumpMinTorsoTiltDeg: Float = DEFAULT_WALL_SLUMP_MIN_TORSO_TILT_DEG,
    val wallSlumpHipAnkleSpanRatio: Float = DEFAULT_WALL_SLUMP_HIP_ANKLE_SPAN_RATIO,
    val wallSlumpHeightDropRatio: Float = DEFAULT_WALL_SLUMP_HEIGHT_DROP_RATIO,
    val seatedChairMinTorsoVerticalRatio: Float = DEFAULT_SEATED_CHAIR_MIN_TORSO_VERTICAL_RATIO,
    val axialFallTorsoSpanRatio: Float = DEFAULT_AXIAL_FALL_TORSO_SPAN_RATIO,
) {
    fun clamped(): PoseFallRules = copy(
        torsoFallAngleDeg = torsoFallAngleDeg.coerceIn(30f, 85f),
        uprightMaxTorsoTiltDeg = uprightMaxTorsoTiltDeg.coerceIn(10f, 50f),
        edgeMarginRatio = edgeMarginRatio.coerceIn(0.01f, 0.15f),
        edgePartialMinKeypoints = edgePartialMinKeypoints.coerceIn(2, 10),
        bottomShallowMaxHeightRatio = bottomShallowMaxHeightRatio.coerceIn(0.05f, 0.40f),
        wallSlumpMinTorsoTiltDeg = wallSlumpMinTorsoTiltDeg.coerceIn(15f, 65f),
        wallSlumpHipAnkleSpanRatio = wallSlumpHipAnkleSpanRatio.coerceIn(0.10f, 0.60f),
        wallSlumpHeightDropRatio = wallSlumpHeightDropRatio.coerceIn(0.30f, 0.80f),
        seatedChairMinTorsoVerticalRatio = seatedChairMinTorsoVerticalRatio.coerceIn(0.20f, 1.50f),
        axialFallTorsoSpanRatio = axialFallTorsoSpanRatio.coerceIn(0.05f, 0.80f),
    )

    companion object {
        const val DEFAULT_TORSO_FALL_ANGLE_DEG = 52.0f
        const val DEFAULT_UPRIGHT_MAX_TORSO_TILT_DEG = 32.0f
        const val DEFAULT_EDGE_MARGIN_RATIO = 0.05f
        const val DEFAULT_EDGE_PARTIAL_MIN_KEYPOINTS = 5
        const val DEFAULT_BOTTOM_SHALLOW_MAX_HEIGHT_RATIO = 0.22f
        const val DEFAULT_WALL_SLUMP_MIN_TORSO_TILT_DEG = 35.0f
        const val DEFAULT_WALL_SLUMP_HIP_ANKLE_SPAN_RATIO = 0.25f
        const val DEFAULT_WALL_SLUMP_HEIGHT_DROP_RATIO = 0.55f
        const val DEFAULT_SEATED_CHAIR_MIN_TORSO_VERTICAL_RATIO = 0.45f
        const val DEFAULT_AXIAL_FALL_TORSO_SPAN_RATIO = 0.28f
    }
}

data class SafetyOverrideRules(
    val prolongedDownOverrideEnabled: Boolean = true,
    val prolongedDownOverrideSeconds: Double = DEFAULT_PROLONGED_DOWN_OVERRIDE_SECONDS,
    val overrideSkipWeakCueAiConf: Double = DEFAULT_OVERRIDE_SKIP_WEAK_CUE_AI_CONF,
    val aiMaxTokens: Int = DEFAULT_AI_MAX_TOKENS,
    val recoveryRequiredConsecutiveFrames: Int = DEFAULT_RECOVERY_CONSECUTIVE_FRAMES,
    val recoveryMinSpanSeconds: Double = DEFAULT_RECOVERY_MIN_SPAN_SECONDS,
    val recoveryMinUprightHeightOverWidth: Float = DEFAULT_RECOVERY_MIN_UPRIGHT_H_OVER_W,
) {
    fun clamped(): SafetyOverrideRules = copy(
        prolongedDownOverrideSeconds = prolongedDownOverrideSeconds.coerceIn(120.0, 180.0),
        overrideSkipWeakCueAiConf = overrideSkipWeakCueAiConf.coerceIn(0.50, 1.00),
        aiMaxTokens = aiMaxTokens.coerceIn(256, 8192),
        recoveryRequiredConsecutiveFrames = recoveryRequiredConsecutiveFrames.coerceIn(3, 12),
        recoveryMinSpanSeconds = recoveryMinSpanSeconds.coerceIn(1.5, 15.0),
        recoveryMinUprightHeightOverWidth = recoveryMinUprightHeightOverWidth.coerceIn(1.05f, 2.50f),
    )

    companion object {
        const val DEFAULT_PROLONGED_DOWN_OVERRIDE_SECONDS = 150.0
        const val DEFAULT_OVERRIDE_SKIP_WEAK_CUE_AI_CONF = 0.85
        const val DEFAULT_AI_MAX_TOKENS = 3072
        const val DEFAULT_RECOVERY_CONSECUTIVE_FRAMES = 4
        const val DEFAULT_RECOVERY_MIN_SPAN_SECONDS = 3.0
        const val DEFAULT_RECOVERY_MIN_UPRIGHT_H_OVER_W = 1.25f
    }
}

data class AlertCopyTemplates(
    val fallConfirmedTitle: String = DEFAULT_FALL_CONFIRMED_TITLE,
    val fallConfirmedBody: String = DEFAULT_FALL_CONFIRMED_BODY,
    val fallProlongedOverrideTitle: String = DEFAULT_FALL_PROLONGED_OVERRIDE_TITLE,
    val fallProlongedOverrideBody: String = DEFAULT_FALL_PROLONGED_OVERRIDE_BODY,
    val fallFailOpenTitle: String = DEFAULT_FALL_FAIL_OPEN_TITLE,
    val fallFailOpenBody: String = DEFAULT_FALL_FAIL_OPEN_BODY,
    val fallDirectTitle: String = DEFAULT_FALL_DIRECT_TITLE,
    val fallDirectBody: String = DEFAULT_FALL_DIRECT_BODY,
    val manualSosTitle: String = DEFAULT_MANUAL_SOS_TITLE,
    val manualSosBody: String = DEFAULT_MANUAL_SOS_BODY,
) {
    companion object {
        const val DEFAULT_FALL_CONFIRMED_TITLE = "Mipo Home Alert — {room}"
        const val DEFAULT_FALL_CONFIRMED_BODY =
            "Home: {home} · Room: {room}\n" +
                "AI Review: Suspected Fall ({ai_confidence}): \"{ai_reason}\"\n" +
                "Cues: {cues}. Please check the 3 attached snapshots.\n" +
                "Auxiliary alert — not a medical device."

        const val DEFAULT_FALL_PROLONGED_OVERRIDE_TITLE = "Mipo Home Safety Check — {room}"
        const val DEFAULT_FALL_PROLONGED_OVERRIDE_BODY =
            "Home: {home} · Room: {room}\n" +
                "AI Review: Initially Dismissed ({ai_confidence}: \"{ai_reason}\") — Safety Override.\n" +
                "However, Mipo saw the person remain down outside the sofa/bed zone for over {down_duration_minutes} min without getting back up. " +
                "Because AI can occasionally misread a real fall, we sent these 3 fresh snapshots out of caution so you can check with your own eyes. " +
                "(Tip: if this is a normal resting spot, you can mark it as a Rest Exclusion Zone in Settings.)\n" +
                "Auxiliary alert — not a medical device."

        const val DEFAULT_FALL_FAIL_OPEN_TITLE = "Mipo Home Safety Alert — {room}"
        const val DEFAULT_FALL_FAIL_OPEN_BODY =
            "Home: {home} · Room: {room}\n" +
                "AI Review: AI Unavailable — Sent Safely ({ai_reason}).\n" +
                "AI review could not be reached in time, so we sent these 3 snapshots immediately to stay safe. Cues: {cues}.\n" +
                "Auxiliary alert — not a medical device."

        const val DEFAULT_FALL_DIRECT_TITLE = "Mipo Home Alert — {room}"
        const val DEFAULT_FALL_DIRECT_BODY =
            "Home: {home} · Room: {room}\n" +
                "Direct alert (AI review not configured). Cues: {cues}. Please check the 3 attached snapshots.\n" +
                "Auxiliary alert — not a medical device."

        const val DEFAULT_MANUAL_SOS_TITLE = "Mipo Home SOS — {room}"
        const val DEFAULT_MANUAL_SOS_BODY =
            "Home: {home} · Room: {room}\n" +
                "Manual SOS button was pressed on the hub. Please check in right away.\n" +
                "Auxiliary alert — not a medical device."
    }
}

data class MipoRulesConfig(
    val schemaVersion: Int = 1,
    val model: VisionModelSpec = VisionModelSpec(),
    val detection: FallDetectionRules = FallDetectionRules(),
    val pose: PoseFallRules = PoseFallRules(),
    val safety: SafetyOverrideRules = SafetyOverrideRules(),
    val alerts: AlertCopyTemplates = AlertCopyTemplates(),
) {
    fun clamped(): MipoRulesConfig = copy(
        schemaVersion = schemaVersion.coerceAtLeast(1),
        model = model.clamped(),
        detection = detection.clamped(),
        pose = pose.clamped(),
        safety = safety.clamped(),
    )
}

data class RulesLoadOutcome(
    val config: MipoRulesConfig,
    val fellBackToDefault: Boolean,
    val errorMessage: String? = null,
)

/**
 * Dependency-free pure-Kotlin parser/serializer for Mipo Home declarative YAML & JSON rules.
 * Keeps offline Gradle builds fast and `core/` strictly free of `android.*` imports.
 */
object DeclarativeRulesParser {

    fun parse(rawText: String): Result<MipoRulesConfig> = runCatching {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("Rules configuration cannot be empty.")
        }
        val tree = if (trimmed.startsWith("{")) {
            JsonObjectParser(trimmed).parseRootObject()
        } else {
            parseYamlMapping(trimmed)
        }
        mapToConfig(tree).clamped()
    }

    /**
     * Safety-first parser that never throws: if user-edited YAML or JSON is malformed,
     * automatically falls back to [defaultRawText] (bundled factory YAML/JSON) or [MipoRulesConfig].
     */
    fun parseWithFallback(
        rawText: String,
        defaultRawText: String? = null,
    ): RulesLoadOutcome {
        val primary = parse(rawText)
        if (primary.isSuccess) {
            return RulesLoadOutcome(config = primary.getOrThrow(), fellBackToDefault = false)
        }
        val err = primary.exceptionOrNull()?.message ?: "Malformed YAML/JSON"
        val fallbackConfig = defaultRawText?.let { parse(it).getOrNull() } ?: MipoRulesConfig()
        return RulesLoadOutcome(
            config = fallbackConfig,
            fellBackToDefault = true,
            errorMessage = err,
        )
    }

    fun toYaml(config: MipoRulesConfig): String {
        val c = config.clamped()
        fun q(s: String): String = "\"" + s
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t") + "\""

        fun f(v: Float): String = String.format(Locale.US, "%.2f", v)
        fun d(v: Double): String = String.format(Locale.US, "%.1f", v)

        return buildString {
            append("schema_version: ").append(c.schemaVersion).append('\n')
            append('\n')
            append("model:\n")
            append("  id: ").append(c.model.id).append('\n')
            append("  filename: ").append(c.model.filename).append('\n')
            append("  url: ").append(q(c.model.url)).append('\n')
            append("  input_size: ").append(c.model.inputSize).append('\n')
            append("  person_class_id: ").append(c.model.personClassId).append('\n')
            append("  conf_threshold: ").append(f(c.model.confThreshold)).append('\n')
            append("  iou_threshold: ").append(f(c.model.iouThreshold)).append('\n')
            append("  keypoint_conf_threshold: ").append(f(c.model.keypointConfThreshold)).append('\n')
            append('\n')
            append("detection:\n")
            append("  aspect_ratio_threshold: ").append(f(c.detection.aspectRatioThreshold)).append('\n')
            append("  dwell_seconds: ").append(d(c.detection.dwellSeconds)).append('\n')
            append("  dwell_grace_seconds: ").append(d(c.detection.dwellGraceSeconds)).append('\n')
            append("  cooldown_seconds: ").append(d(c.detection.cooldownSeconds)).append('\n')
            append("  height_drop_ratio: ").append(f(c.detection.heightDropRatio)).append('\n')
            append("  min_center_drop_fraction: ").append(f(c.detection.minCenterDropFraction)).append('\n')
            append("  min_slump_aspect_ratio: ").append(f(c.detection.minSlumpAspectRatio)).append('\n')
            append("  upright_min_height_over_width: ").append(f(c.detection.uprightMinHeightOverWidth)).append('\n')
            append("  baseline_ema_alpha: ").append(f(c.detection.baselineEmaAlpha)).append('\n')
            append('\n')
            append("pose:\n")
            append("  enabled: ").append(c.pose.enabled).append('\n')
            append("  torso_fall_angle_deg: ").append(d(c.pose.torsoFallAngleDeg.toDouble())).append('\n')
            append("  upright_max_torso_tilt_deg: ").append(d(c.pose.uprightMaxTorsoTiltDeg.toDouble())).append('\n')
            append("  close_up_upper_body_suppress: ").append(c.pose.closeUpUpperBodySuppress).append('\n')
            append("  edge_partial_body_suppress: ").append(c.pose.edgePartialBodySuppress).append('\n')
            append("  edge_margin_ratio: ").append(f(c.pose.edgeMarginRatio)).append('\n')
            append("  edge_partial_min_keypoints: ").append(c.pose.edgePartialMinKeypoints).append('\n')
            append("  bottom_shallow_max_height_ratio: ").append(f(c.pose.bottomShallowMaxHeightRatio)).append('\n')
            append("  wall_slump_min_torso_tilt_deg: ").append(d(c.pose.wallSlumpMinTorsoTiltDeg.toDouble())).append('\n')
            append("  wall_slump_hip_ankle_span_ratio: ").append(f(c.pose.wallSlumpHipAnkleSpanRatio)).append('\n')
            append("  wall_slump_height_drop_ratio: ").append(f(c.pose.wallSlumpHeightDropRatio)).append('\n')
            append("  seated_chair_min_torso_vertical_ratio: ").append(f(c.pose.seatedChairMinTorsoVerticalRatio)).append('\n')
            append("  axial_fall_torso_span_ratio: ").append(f(c.pose.axialFallTorsoSpanRatio)).append('\n')
            append('\n')
            append("safety:\n")
            append("  prolonged_down_override_enabled: ").append(c.safety.prolongedDownOverrideEnabled).append('\n')
            append("  prolonged_down_override_seconds: ").append(d(c.safety.prolongedDownOverrideSeconds)).append('\n')
            append("  override_skip_weak_cue_ai_conf: ").append(f(c.safety.overrideSkipWeakCueAiConf.toFloat())).append('\n')
            append("  ai_max_tokens: ").append(c.safety.aiMaxTokens).append('\n')
            append("  recovery_required_consecutive_frames: ").append(c.safety.recoveryRequiredConsecutiveFrames).append('\n')
            append("  recovery_min_span_seconds: ").append(d(c.safety.recoveryMinSpanSeconds)).append('\n')
            append("  recovery_min_upright_height_over_width: ").append(f(c.safety.recoveryMinUprightHeightOverWidth)).append('\n')
            append('\n')
            append("alerts:\n")
            append("  fall_confirmed_title: ").append(q(c.alerts.fallConfirmedTitle)).append('\n')
            append("  fall_confirmed_body: ").append(q(c.alerts.fallConfirmedBody)).append('\n')
            append("  fall_prolonged_override_title: ").append(q(c.alerts.fallProlongedOverrideTitle)).append('\n')
            append("  fall_prolonged_override_body: ").append(q(c.alerts.fallProlongedOverrideBody)).append('\n')
            append("  fall_fail_open_title: ").append(q(c.alerts.fallFailOpenTitle)).append('\n')
            append("  fall_fail_open_body: ").append(q(c.alerts.fallFailOpenBody)).append('\n')
            append("  fall_direct_title: ").append(q(c.alerts.fallDirectTitle)).append('\n')
            append("  fall_direct_body: ").append(q(c.alerts.fallDirectBody)).append('\n')
            append("  manual_sos_title: ").append(q(c.alerts.manualSosTitle)).append('\n')
            append("  manual_sos_body: ").append(q(c.alerts.manualSosBody)).append('\n')
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun mapToConfig(root: Map<String, Any?>): MipoRulesConfig {
        val d = MipoRulesConfig()
        val schemaVersion = optInt(root, "schema_version", d.schemaVersion)

        val modelMap = root["model"] as? Map<String, Any?> ?: emptyMap()
        val model = VisionModelSpec(
            id = optString(modelMap, "id", d.model.id),
            filename = optString(modelMap, "filename", d.model.filename),
            url = optString(modelMap, "url", d.model.url),
            inputSize = optInt(modelMap, "input_size", d.model.inputSize),
            personClassId = optInt(modelMap, "person_class_id", d.model.personClassId),
            confThreshold = optDouble(modelMap, "conf_threshold", d.model.confThreshold.toDouble()).toFloat(),
            iouThreshold = optDouble(modelMap, "iou_threshold", d.model.iouThreshold.toDouble()).toFloat(),
            keypointConfThreshold = optDouble(modelMap, "keypoint_conf_threshold", d.model.keypointConfThreshold.toDouble()).toFloat(),
        )

        val detMap = root["detection"] as? Map<String, Any?> ?: emptyMap()
        val detection = FallDetectionRules(
            aspectRatioThreshold = optDouble(detMap, "aspect_ratio_threshold", d.detection.aspectRatioThreshold.toDouble()).toFloat(),
            dwellSeconds = optDouble(detMap, "dwell_seconds", d.detection.dwellSeconds),
            dwellGraceSeconds = optDouble(detMap, "dwell_grace_seconds", d.detection.dwellGraceSeconds),
            cooldownSeconds = optDouble(detMap, "cooldown_seconds", d.detection.cooldownSeconds),
            heightDropRatio = optDouble(detMap, "height_drop_ratio", d.detection.heightDropRatio.toDouble()).toFloat(),
            minCenterDropFraction = optDouble(detMap, "min_center_drop_fraction", d.detection.minCenterDropFraction.toDouble()).toFloat(),
            minSlumpAspectRatio = optDouble(detMap, "min_slump_aspect_ratio", d.detection.minSlumpAspectRatio.toDouble()).toFloat(),
            uprightMinHeightOverWidth = optDouble(detMap, "upright_min_height_over_width", d.detection.uprightMinHeightOverWidth.toDouble()).toFloat(),
            baselineEmaAlpha = optDouble(detMap, "baseline_ema_alpha", d.detection.baselineEmaAlpha.toDouble()).toFloat(),
        )

        val poseMap = root["pose"] as? Map<String, Any?> ?: emptyMap()
        val pose = PoseFallRules(
            enabled = optBool(poseMap, "enabled", d.pose.enabled),
            torsoFallAngleDeg = optDouble(poseMap, "torso_fall_angle_deg", d.pose.torsoFallAngleDeg.toDouble()).toFloat(),
            uprightMaxTorsoTiltDeg = optDouble(poseMap, "upright_max_torso_tilt_deg", d.pose.uprightMaxTorsoTiltDeg.toDouble()).toFloat(),
            closeUpUpperBodySuppress = optBool(poseMap, "close_up_upper_body_suppress", d.pose.closeUpUpperBodySuppress),
            edgePartialBodySuppress = optBool(poseMap, "edge_partial_body_suppress", d.pose.edgePartialBodySuppress),
            edgeMarginRatio = optDouble(poseMap, "edge_margin_ratio", d.pose.edgeMarginRatio.toDouble()).toFloat(),
            edgePartialMinKeypoints = optInt(poseMap, "edge_partial_min_keypoints", d.pose.edgePartialMinKeypoints),
            bottomShallowMaxHeightRatio = optDouble(poseMap, "bottom_shallow_max_height_ratio", d.pose.bottomShallowMaxHeightRatio.toDouble()).toFloat(),
            wallSlumpMinTorsoTiltDeg = optDouble(poseMap, "wall_slump_min_torso_tilt_deg", d.pose.wallSlumpMinTorsoTiltDeg.toDouble()).toFloat(),
            wallSlumpHipAnkleSpanRatio = optDouble(poseMap, "wall_slump_hip_ankle_span_ratio", d.pose.wallSlumpHipAnkleSpanRatio.toDouble()).toFloat(),
            wallSlumpHeightDropRatio = optDouble(poseMap, "wall_slump_height_drop_ratio", d.pose.wallSlumpHeightDropRatio.toDouble()).toFloat(),
            seatedChairMinTorsoVerticalRatio = optDouble(poseMap, "seated_chair_min_torso_vertical_ratio", d.pose.seatedChairMinTorsoVerticalRatio.toDouble()).toFloat(),
            axialFallTorsoSpanRatio = optDouble(poseMap, "axial_fall_torso_span_ratio", d.pose.axialFallTorsoSpanRatio.toDouble()).toFloat(),
        )

        val safetyMap = root["safety"] as? Map<String, Any?> ?: emptyMap()
        val safety = SafetyOverrideRules(
            prolongedDownOverrideEnabled = optBool(safetyMap, "prolonged_down_override_enabled", d.safety.prolongedDownOverrideEnabled),
            prolongedDownOverrideSeconds = optDouble(safetyMap, "prolonged_down_override_seconds", d.safety.prolongedDownOverrideSeconds),
            overrideSkipWeakCueAiConf = optDouble(safetyMap, "override_skip_weak_cue_ai_conf", d.safety.overrideSkipWeakCueAiConf),
            aiMaxTokens = optInt(safetyMap, "ai_max_tokens", d.safety.aiMaxTokens),
            recoveryRequiredConsecutiveFrames = optInt(safetyMap, "recovery_required_consecutive_frames", d.safety.recoveryRequiredConsecutiveFrames),
            recoveryMinSpanSeconds = optDouble(safetyMap, "recovery_min_span_seconds", d.safety.recoveryMinSpanSeconds),
            recoveryMinUprightHeightOverWidth = optDouble(safetyMap, "recovery_min_upright_height_over_width", d.safety.recoveryMinUprightHeightOverWidth.toDouble()).toFloat(),
        )

        val alertsMap = root["alerts"] as? Map<String, Any?> ?: emptyMap()
        val alerts = AlertCopyTemplates(
            fallConfirmedTitle = optString(alertsMap, "fall_confirmed_title", d.alerts.fallConfirmedTitle),
            fallConfirmedBody = optString(alertsMap, "fall_confirmed_body", d.alerts.fallConfirmedBody),
            fallProlongedOverrideTitle = optString(alertsMap, "fall_prolonged_override_title", d.alerts.fallProlongedOverrideTitle),
            fallProlongedOverrideBody = optString(alertsMap, "fall_prolonged_override_body", d.alerts.fallProlongedOverrideBody),
            fallFailOpenTitle = optString(alertsMap, "fall_fail_open_title", d.alerts.fallFailOpenTitle),
            fallFailOpenBody = optString(alertsMap, "fall_fail_open_body", d.alerts.fallFailOpenBody),
            fallDirectTitle = optString(alertsMap, "fall_direct_title", d.alerts.fallDirectTitle),
            fallDirectBody = optString(alertsMap, "fall_direct_body", d.alerts.fallDirectBody),
            manualSosTitle = optString(alertsMap, "manual_sos_title", d.alerts.manualSosTitle),
            manualSosBody = optString(alertsMap, "manual_sos_body", d.alerts.manualSosBody),
        )

        return MipoRulesConfig(
            schemaVersion = schemaVersion,
            model = model,
            detection = detection,
            pose = pose,
            safety = safety,
            alerts = alerts,
        )
    }

    private fun optString(map: Map<String, Any?>, key: String, fallback: String): String {
        if (!map.containsKey(key) || map[key] == null) return fallback
        return map[key].toString()
    }

    private fun optInt(map: Map<String, Any?>, key: String, fallback: Int): Int {
        if (!map.containsKey(key) || map[key] == null) return fallback
        val v = map[key]
        return when (v) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull()
                ?: v.trim().toDoubleOrNull()?.toInt()
                ?: throw IllegalArgumentException("Expected integer for '$key', got '$v'")
            else -> throw IllegalArgumentException("Expected integer for '$key', got '$v'")
        }
    }

    private fun optDouble(map: Map<String, Any?>, key: String, fallback: Double): Double {
        if (!map.containsKey(key) || map[key] == null) return fallback
        val v = map[key]
        return when (v) {
            is Number -> v.toDouble()
            is String -> v.trim().toDoubleOrNull()
                ?: throw IllegalArgumentException("Expected number for '$key', got '$v'")
            else -> throw IllegalArgumentException("Expected number for '$key', got '$v'")
        }
    }

    private fun optBool(map: Map<String, Any?>, key: String, fallback: Boolean): Boolean {
        if (!map.containsKey(key) || map[key] == null) return fallback
        return when (val v = map[key]) {
            is Boolean -> v
            is String -> when (v.trim().lowercase(Locale.US)) {
                "true", "yes", "on" -> true
                "false", "no", "off" -> false
                else -> throw IllegalArgumentException("Expected boolean for '$key', got '$v'")
            }
            else -> throw IllegalArgumentException("Expected boolean for '$key', got '$v'")
        }
    }

    private fun parseYamlMapping(raw: String): Map<String, Any?> {
        val root = linkedMapOf<String, Any?>()
        val stack = ArrayDeque<Pair<Int, MutableMap<String, Any?>>>()
        stack.addLast(-1 to root)

        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for ((idx, rawLine) in lines.withIndex()) {
            val lineNo = idx + 1
            val stripped = stripYamlComment(rawLine)
            if (stripped.isBlank()) continue
            val indent = stripped.takeWhile { it == ' ' }.length
            if (stripped.startsWith('\t')) {
                throw IllegalArgumentException("YAML tabs are not supported at line $lineNo; use spaces.")
            }
            val content = stripped.substring(indent).trimEnd()
            val colonIdx = findKeyValueColon(content)
            if (colonIdx <= 0) {
                throw IllegalArgumentException("Invalid YAML syntax at line $lineNo: '$content'")
            }
            val key = content.substring(0, colonIdx).trim().trim('"', '\'')
            val rawValue = content.substring(colonIdx + 1).trim()
            if (key.isEmpty()) {
                throw IllegalArgumentException("Empty YAML key at line $lineNo")
            }

            while (stack.size > 1 && indent <= stack.last().first) {
                stack.removeLast()
            }
            val currentMap = stack.last().second
            if (rawValue.isEmpty()) {
                val child = linkedMapOf<String, Any?>()
                currentMap[key] = child
                stack.addLast(indent to child)
            } else {
                currentMap[key] = parseYamlScalar(rawValue, lineNo)
            }
        }
        return root
    }

    private fun stripYamlComment(line: String): String {
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (ch == '\\' && inDouble && i + 1 < line.length) {
                i += 2
                continue
            }
            if (ch == '\'' && !inDouble) {
                inSingle = !inSingle
            } else if (ch == '"' && !inSingle) {
                inDouble = !inDouble
            } else if (ch == '#' && !inSingle && !inDouble) {
                if (i == 0 || line[i - 1].isWhitespace()) {
                    return line.substring(0, i)
                }
            }
            i += 1
        }
        return line
    }

    private fun findKeyValueColon(content: String): Int {
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < content.length) {
            val ch = content[i]
            if (ch == '\\' && inDouble && i + 1 < content.length) {
                i += 2
                continue
            }
            if (ch == '\'' && !inDouble) {
                inSingle = !inSingle
            } else if (ch == '"' && !inSingle) {
                inDouble = !inDouble
            } else if (ch == ':' && !inSingle && !inDouble) {
                if (i == content.length - 1 || content[i + 1].isWhitespace()) {
                    return i
                }
            }
            i += 1
        }
        return -1
    }

    private fun parseYamlScalar(raw: String, lineNo: Int): Any? {
        if (raw.startsWith('"')) {
            if (raw.length < 2 || !raw.endsWith('"')) {
                throw IllegalArgumentException("Unterminated double-quoted string at line $lineNo")
            }
            return unescapeDoubleQuoted(raw.substring(1, raw.length - 1))
        }
        if (raw.startsWith('\'')) {
            if (raw.length < 2 || !raw.endsWith('\'')) {
                throw IllegalArgumentException("Unterminated single-quoted string at line $lineNo")
            }
            return raw.substring(1, raw.length - 1).replace("''", "'")
        }
        return when (raw.lowercase(Locale.US)) {
            "null", "~" -> null
            "true" -> true
            "false" -> false
            else -> raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: raw
        }
    }

    private fun unescapeDoubleQuoted(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '\\' && i + 1 < raw.length) {
                when (val next = raw[i + 1]) {
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    else -> sb.append(next)
                }
                i += 2
            } else {
                sb.append(ch)
                i += 1
            }
        }
        return sb.toString()
    }

    /**
     * Minimal pure-Kotlin JSON object parser for editable rules JSON configs.
     */
    private class JsonObjectParser(private val src: String) {
        private var pos = 0

        fun parseRootObject(): Map<String, Any?> {
            val obj = parseObject()
            skipWs()
            if (pos != src.length) {
                throw IllegalArgumentException("Unexpected trailing JSON content at offset $pos")
            }
            return obj
        }

        fun parseObject(): Map<String, Any?> {
            skipWs()
            expect('{')
            val map = linkedMapOf<String, Any?>()
            skipWs()
            if (peek() == '}') {
                pos += 1
                return map
            }
            while (true) {
                skipWs()
                val key = parseString()
                skipWs()
                expect(':')
                skipWs()
                map[key] = parseValue()
                skipWs()
                when (peek()) {
                    ',' -> pos += 1
                    '}' -> {
                        pos += 1
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' in JSON at offset $pos")
                }
            }
        }

        private fun parseValue(): Any? {
            skipWs()
            return when (peek()) {
                '{' -> parseObject()
                '"' -> parseString()
                't' -> { expectLiteral("true"); true }
                'f' -> { expectLiteral("false"); false }
                'n' -> { expectLiteral("null"); null }
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected JSON token at offset $pos")
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos++]
                if (ch == '"') return sb.toString()
                if (ch == '\\') {
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated escape in JSON")
                    when (val esc = src[pos++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) throw IllegalArgumentException("Invalid unicode escape in JSON")
                            val code = src.substring(pos, pos + 4).toIntOrNull(16)
                                ?: throw IllegalArgumentException("Invalid unicode escape in JSON")
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> throw IllegalArgumentException("Invalid escape '\\$esc' in JSON")
                    }
                } else {
                    sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peek() == '-') pos += 1
            while (pos < src.length && src[pos].isDigit()) pos += 1
            var isFloat = false
            if (pos < src.length && src[pos] == '.') {
                isFloat = true
                pos += 1
                while (pos < src.length && src[pos].isDigit()) pos += 1
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloat = true
                pos += 1
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos += 1
                while (pos < src.length && src[pos].isDigit()) pos += 1
            }
            val token = src.substring(start, pos)
            return if (isFloat) {
                token.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid number '$token' in JSON")
            } else {
                token.toLongOrNull() ?: token.toDoubleOrNull()
                    ?: throw IllegalArgumentException("Invalid number '$token' in JSON")
            }
        }

        private fun expect(expected: Char) {
            if (pos >= src.length || src[pos] != expected) {
                throw IllegalArgumentException("Expected '$expected' in JSON at offset $pos")
            }
            pos += 1
        }

        private fun expectLiteral(lit: String) {
            if (!src.startsWith(lit, pos)) {
                throw IllegalArgumentException("Expected '$lit' in JSON at offset $pos")
            }
            pos += lit.length
        }

        private fun peek(): Char = if (pos < src.length) src[pos] else '\u0000'

        private fun skipWs() {
            while (pos < src.length && src[pos].isWhitespace()) pos += 1
        }
    }
}
