package com.openmipo.hub.alert

import com.openmipo.hub.cloud.CloudAlertResult
import com.openmipo.hub.cloud.MipoCloudClient
import com.openmipo.hub.core.AiVerdict
import com.openmipo.hub.core.AlertDispatchOutcome
import com.openmipo.hub.core.AlertEventInput
import com.openmipo.hub.core.AlertMessageFormatter
import com.openmipo.hub.core.ByokFallbackCooldown
import com.openmipo.hub.core.EventResolution
import com.openmipo.hub.core.HybridAlertRouter
import com.openmipo.hub.core.JournalEventRecord
import com.openmipo.hub.core.LocalizedAlertTemplates
import com.openmipo.hub.core.MipoRulesConfig
import com.openmipo.hub.core.OpenAiResponseParser
import com.openmipo.hub.core.SlotAChoice
import com.openmipo.hub.core.TriggerSource
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.storage.FalsePositiveStore
import com.openmipo.hub.storage.MipoLocalDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

interface AlertBackend {
    suspend fun dispatchAlert(input: AlertEventInput, config: WatcherConfig): AlertDispatchOutcome
}

/**
 * Local-only backend used when neither Easy Cloud nor custom alert channels are configured.
 * Zero network traffic; records events and compact collages locally for journal export.
 */
class LocalTestOnlyBackend(
    private val db: MipoLocalDatabase,
) : AlertBackend {
    override suspend fun dispatchAlert(
        input: AlertEventInput,
        config: WatcherConfig,
    ): AlertDispatchOutcome = withContext(Dispatchers.IO) {
        val collageRef = input.collageJpeg?.takeIf { it.isNotEmpty() }?.let {
            db.saveEventCollage(input.eventId, it)
        }
        val roomSlug = OpenAiResponseParser.sanitizeRoomSlug(input.room)
        val override = input.prolongedDownOverride
        val note = if (override != null) "PROLONGED_DOWN_OVERRIDE" else null
        val reason = if (override != null) {
            "Extended down-time safety check (${override.downDurationSeconds}s): initial review said '${override.priorAiReason ?: "not a fall"}'"
        } else {
            "Local journal only (no alert channel configured)"
        }
        db.upsertEvent(
            JournalEventRecord(
                eventId = input.eventId,
                timestamp = input.timestampIso,
                triggerSource = input.triggerSource,
                room = roomSlug,
                verificationOrder = if (override != null) "AI_FIRST" else "BYPASSED",
                aiVerdict = if (override != null) AiVerdict.FILTERED_FALSE_POSITIVE else AiVerdict.SKIPPED,
                aiConfidence = override?.priorAiConfidence,
                aiReason = reason,
                resolution = EventResolution.SILENT_FILTERED,
                note = note,
                localClipRef = collageRef,
            ),
        )
        AlertDispatchOutcome(
            eventId = input.eventId,
            aiVerdict = if (override != null) AiVerdict.FILTERED_FALSE_POSITIVE else AiVerdict.SKIPPED,
            aiConfidence = override?.priorAiConfidence,
            aiReason = reason,
            resolution = EventResolution.SILENT_FILTERED,
            pushoverDispatched = false,
            summary = "Saved locally (${input.room}) — turn on Easy Cloud or custom alerts in Setup.",
        )
    }
}

/**
 * Unified 3-Slot Hybrid Alert Backend (Milestone 1.3 + 1.5A):
 * - Slot A (Vision AI): Custom OpenAI-compatible key -> automatic half-quota Cloud safety net
 *   if broken/expired; OR Easy Cloud zero-retention AI; OR direct skip.
 * - Slot B (Primary Alerts): Pushover (direct) and/or Easy Cloud Email (with inline 3-frame JPEG) in parallel.
 * - Slot C (Voice Escalation): Direct-from-phone Twilio on Stage 2 OR Easy Cloud voice escalation.
 */
class SelfManagedBackend(
    private val db: MipoLocalDatabase,
    private val falsePositiveStore: FalsePositiveStore,
    private val verifier: OpenAiVisionVerifier,
    private val escalator: PushoverEscalator,
    private val escalationScope: CoroutineScope,
    private val rules: MipoRulesConfig = MipoRulesConfig(),
    private val cloudClient: MipoCloudClient = MipoCloudClient(),
    private val onCustomKeySafetyNetTriggered: (String) -> Unit = {},
    private val onCloudQuotaUpdated: (Int, Int, String) -> Unit = { _, _, _ -> },
) : AlertBackend {

    override suspend fun dispatchAlert(
        input: AlertEventInput,
        config: WatcherConfig,
    ): AlertDispatchOutcome = withContext(Dispatchers.IO) {
        val collageRef = input.collageJpeg?.takeIf { it.isNotEmpty() }?.let {
            db.saveEventCollage(input.eventId, it)
        }
        val roomSlug = OpenAiResponseParser.sanitizeRoomSlug(input.room)
        val plan = HybridAlertRouter.plan(config)
        val effectiveTemplates = LocalizedAlertTemplates.forLanguage(config.resolvedAlertLanguage(), rules.alerts)
        val override = input.prolongedDownOverride

        // 1. Prolonged-Down Safety Override bypasses a second AI call and escalates across all configured Slot B channels
        if (override != null) {
            val formatted = AlertMessageFormatter.formatProlongedDownOverride(
                templates = effectiveTemplates,
                home = config.deviceId,
                room = input.room,
                cues = input.cues,
                downDurationSeconds = override.downDurationSeconds,
                priorAiConfidence = override.priorAiConfidence,
                priorAiReason = override.priorAiReason,
            )
            val journalReason = "Extended down-time safety check (${override.downDurationSeconds}s): " +
                "initial review said '${override.priorAiReason ?: "not a fall"}'"
            var cloudEmailSent = false
            if (plan.slotB.sendCloudEmail) {
                val cloudRes = cloudClient.sendAlert(
                    baseUrl = config.cloudBaseUrl,
                    deviceToken = config.cloudDeviceToken,
                    eventId = input.eventId,
                    room = input.room,
                    cues = input.cues,
                    collageJpeg = input.collageJpeg,
                    timestampIso = input.timestampIso,
                    triggerSource = input.triggerSource.name,
                    skipAiVerification = true,
                    sendEmail = true,
                    prolongedDownOverride = override,
                    language = config.resolvedAlertLanguage(),
                )
                if (cloudRes.ok) {
                    cloudEmailSent = cloudRes.emailDispatched
                    onCloudQuotaUpdated(cloudRes.quotaRemaining, cloudRes.voiceQuotaRemaining, cloudRes.tier)
                }
            }
            val initialResolution = if (plan.slotB.sendPushover) {
                EventResolution.EXPIRED_UNACKNOWLEDGED
            } else if (cloudEmailSent) {
                EventResolution.CLOUD_EMAIL_SENT
            } else {
                EventResolution.SILENT_FILTERED
            }
            db.upsertEvent(
                JournalEventRecord(
                    eventId = input.eventId,
                    timestamp = input.timestampIso,
                    triggerSource = input.triggerSource,
                    room = roomSlug,
                    verificationOrder = "AI_FIRST",
                    aiVerdict = AiVerdict.FILTERED_FALSE_POSITIVE,
                    aiConfidence = override.priorAiConfidence,
                    aiReason = journalReason.take(280),
                    resolution = initialResolution,
                    note = "PROLONGED_DOWN_OVERRIDE",
                    localClipRef = collageRef,
                ),
            )
            return@withContext sendPushoverAndCombine(
                input = input,
                config = config,
                title = formatted.title,
                messageBody = formatted.body,
                collageRef = collageRef,
                verdict = AiVerdict.FILTERED_FALSE_POSITIVE,
                confidence = override.priorAiConfidence,
                reason = journalReason.take(280),
                cloudEmailAlreadySent = cloudEmailSent,
                usedSafetyNet = false,
                summaryPrefix = "Extended down-time safety check (${override.downDurationSeconds}s)",
            )
        }

        // 2. Slot A: Vision AI verification (Custom Key -> broken-key Cloud safety net, OR Cloud AI, OR Skip)
        var verdict = AiVerdict.SKIPPED
        var confidence: Double? = null
        var reason: String? = null
        var verificationOrder = "BYPASSED"
        var cloudResult: CloudAlertResult? = null
        var usedSafetyNet = false

        if (!input.skipAiVerification) {
            when (plan.slotA) {
                SlotAChoice.CUSTOM_AI -> {
                    verificationOrder = "AI_FIRST"
                    val customRes = verifier.verify(
                        baseUrl = config.aiBaseUrl,
                        model = config.aiModel,
                        apiKey = config.aiApiKey,
                        collageJpeg = input.collageJpeg,
                        roomLabel = input.room,
                        cues = input.cues,
                        falsePositiveRefs = falsePositiveStore.loadReferenceJpegs(),
                        failOpen = config.aiFailOpen,
                        maxTokens = rules.safety.aiMaxTokens,
                        responseLanguage = config.resolvedAlertLanguage(),
                    )
                    if (plan.canFallbackCustomAiToCloud &&
                        HybridAlertRouter.shouldFallbackCustomAiToCloud(customRes, config)
                    ) {
                        val fbRes = cloudClient.sendAlert(
                            baseUrl = config.cloudBaseUrl,
                            deviceToken = config.cloudDeviceToken,
                            eventId = input.eventId,
                            room = input.room,
                            cues = input.cues,
                            collageJpeg = input.collageJpeg,
                            skipAiVerification = false,
                            sendEmail = plan.slotB.sendCloudEmail,
                            isByokFallback = true,
                            byokFallbackSlot = "ai",
                            language = config.resolvedAlertLanguage(),
                        )
                        if (fbRes.ok) {
                            cloudResult = fbRes
                            usedSafetyNet = true
                            verdict = fbRes.aiVerdict
                            confidence = fbRes.aiConfidence
                            reason = fbRes.aiReason
                            onCloudQuotaUpdated(fbRes.quotaRemaining, fbRes.voiceQuotaRemaining, fbRes.tier)
                            onCustomKeySafetyNetTriggered(ByokFallbackCooldown.calmNoticeText("photo review"))
                        } else {
                            verdict = customRes.verdict
                            confidence = customRes.confidence
                            reason = customRes.reason
                        }
                    } else {
                        verdict = customRes.verdict
                        confidence = customRes.confidence
                        reason = customRes.reason
                    }
                }
                SlotAChoice.CLOUD_AI -> {
                    verificationOrder = "AI_FIRST"
                    val cRes = cloudClient.sendAlert(
                        baseUrl = config.cloudBaseUrl,
                        deviceToken = config.cloudDeviceToken,
                        eventId = input.eventId,
                        room = input.room,
                        cues = input.cues,
                        collageJpeg = input.collageJpeg,
                        timestampIso = input.timestampIso,
                        triggerSource = input.triggerSource.name,
                        skipAiVerification = false,
                        sendEmail = plan.slotB.sendCloudEmail,
                        language = config.resolvedAlertLanguage(),
                    )
                    if (cRes.ok) {
                        cloudResult = cRes
                        verdict = cRes.aiVerdict
                        confidence = cRes.aiConfidence
                        reason = cRes.aiReason
                        onCloudQuotaUpdated(cRes.quotaRemaining, cRes.voiceQuotaRemaining, cRes.tier)
                    } else {
                        verdict = AiVerdict.UNAVAILABLE_FAIL_OPEN
                        reason = cRes.message.ifBlank { "Automatic photo review could not connect in time." }
                    }
                }
                SlotAChoice.SKIP -> {
                    verdict = AiVerdict.SKIPPED
                }
            }
        }

        // 3. If Vision AI filtered it out as false positive, log silently (caller arms ProlongedDownTracker)
        if (verdict == AiVerdict.FILTERED_FALSE_POSITIVE) {
            val dateKey = input.timestampIso.take(10)
            db.incrementDailyAiFiltered(dateKey)
            db.upsertEvent(
                JournalEventRecord(
                    eventId = input.eventId,
                    timestamp = input.timestampIso,
                    triggerSource = input.triggerSource,
                    room = roomSlug,
                    verificationOrder = verificationOrder,
                    aiVerdict = verdict,
                    aiConfidence = confidence,
                    aiReason = reason,
                    resolution = EventResolution.SILENT_FILTERED,
                    localClipRef = collageRef,
                ),
            )
            return@withContext AlertDispatchOutcome(
                eventId = input.eventId,
                aiVerdict = verdict,
                aiConfidence = confidence,
                aiReason = reason,
                resolution = EventResolution.SILENT_FILTERED,
                pushoverDispatched = false,
                cloudEmailDispatched = false,
                usedCustomKeySafetyNet = usedSafetyNet,
                summary = "Filtered quietly (${reason ?: "not a fall"})",
            )
        }

        // 4. Slot B (Cloud Email side): if Easy Cloud email is active and hasn't already sent during Slot A
        var cloudEmailSent = cloudResult?.emailDispatched == true
        if (plan.slotB.sendCloudEmail && cloudResult == null) {
            val emailRes = cloudClient.sendAlert(
                baseUrl = config.cloudBaseUrl,
                deviceToken = config.cloudDeviceToken,
                eventId = input.eventId,
                room = input.room,
                cues = input.cues,
                collageJpeg = input.collageJpeg,
                timestampIso = input.timestampIso,
                triggerSource = input.triggerSource.name,
                skipAiVerification = true,
                sendEmail = true,
            )
            if (emailRes.ok) {
                cloudEmailSent = emailRes.emailDispatched
                onCloudQuotaUpdated(emailRes.quotaRemaining, emailRes.voiceQuotaRemaining, emailRes.tier)
            }
        }

        // 5. Render warm, plain-language caregiver copy in the household's chosen language
        val formatted = when {
            input.triggerSource == TriggerSource.MANUAL_SOS -> AlertMessageFormatter.formatManualSos(
                templates = effectiveTemplates,
                home = config.deviceId,
                room = input.room,
            )
            verdict == AiVerdict.CONFIRMED_SUSPECTED_FALL -> AlertMessageFormatter.formatAiConfirmed(
                templates = effectiveTemplates,
                home = config.deviceId,
                room = input.room,
                cues = input.cues,
                aiConfidence = confidence,
                aiReason = reason,
            )
            verdict == AiVerdict.UNAVAILABLE_FAIL_OPEN -> AlertMessageFormatter.formatAiFailOpen(
                templates = effectiveTemplates,
                home = config.deviceId,
                room = input.room,
                cues = input.cues,
                aiReason = reason,
            )
            else -> AlertMessageFormatter.formatDirectNoAi(
                templates = effectiveTemplates,
                home = config.deviceId,
                room = input.room,
                cues = input.cues,
            )
        }

        val initialResolution = when {
            plan.slotB.sendPushover -> EventResolution.EXPIRED_UNACKNOWLEDGED
            cloudEmailSent -> EventResolution.CLOUD_EMAIL_SENT
            else -> EventResolution.SILENT_FILTERED
        }
        db.upsertEvent(
            JournalEventRecord(
                eventId = input.eventId,
                timestamp = input.timestampIso,
                triggerSource = input.triggerSource,
                room = roomSlug,
                verificationOrder = verificationOrder,
                aiVerdict = verdict,
                aiConfidence = confidence,
                aiReason = reason,
                resolution = initialResolution,
                note = if (usedSafetyNet) "CUSTOM_KEY_SAFETY_NET" else null,
                localClipRef = collageRef,
            ),
        )

        sendPushoverAndCombine(
            input = input,
            config = config,
            title = formatted.title,
            messageBody = formatted.body,
            collageRef = collageRef,
            verdict = verdict,
            confidence = confidence,
            reason = reason,
            cloudEmailAlreadySent = cloudEmailSent,
            usedSafetyNet = usedSafetyNet,
            summaryPrefix = if (usedSafetyNet) "Backup protection alert sent" else "Care alert sent",
        )
    }

    private fun sendPushoverAndCombine(
        input: AlertEventInput,
        config: WatcherConfig,
        title: String,
        messageBody: String,
        collageRef: String?,
        verdict: AiVerdict,
        confidence: Double?,
        reason: String?,
        cloudEmailAlreadySent: Boolean,
        usedSafetyNet: Boolean,
        summaryPrefix: String,
    ): AlertDispatchOutcome {
        val record = if (config.isPureLocalModeSelected() && config.isPushoverConfigured()) {
            escalator.startEscalation(
                eventId = input.eventId,
                room = input.room,
                timestampIso = input.timestampIso,
                messageBody = messageBody,
                collageJpeg = input.collageJpeg,
                collageRef = collageRef,
                config = config,
                title = title,
            )
        } else {
            null
        }

        if (record != null) {
            escalationScope.launch(Dispatchers.IO) {
                escalator.monitorEscalation(
                    initialRecord = record,
                    config = config,
                    loadCollage = { ref -> db.readEventCollage(ref) },
                )
            }
        }

        val pushoverSent = record != null
        val resolution = when {
            pushoverSent -> EventResolution.EXPIRED_UNACKNOWLEDGED
            cloudEmailAlreadySent -> EventResolution.CLOUD_EMAIL_SENT
            else -> EventResolution.SILENT_FILTERED
        }
        val channels = buildList {
            if (pushoverSent) add("Pushover")
            if (cloudEmailAlreadySent) add("Mipo Cloud Email")
        }
        val summary = if (channels.isNotEmpty()) {
            "$summaryPrefix (${input.room}) via ${channels.joinToString(" + ")}"
        } else {
            "Logged locally (${input.room}) — no alert channel active"
        }

        return AlertDispatchOutcome(
            eventId = input.eventId,
            aiVerdict = verdict,
            aiConfidence = confidence,
            aiReason = reason,
            resolution = resolution,
            pushoverDispatched = pushoverSent,
            cloudEmailDispatched = cloudEmailAlreadySent,
            usedCustomKeySafetyNet = usedSafetyNet,
            summary = summary,
        )
    }
}

object AlertBackendFactory {
    fun create(
        config: WatcherConfig,
        db: MipoLocalDatabase,
        falsePositiveStore: FalsePositiveStore,
        verifier: OpenAiVisionVerifier,
        escalator: PushoverEscalator,
        escalationScope: CoroutineScope,
        rules: MipoRulesConfig = MipoRulesConfig(),
        cloudClient: MipoCloudClient = MipoCloudClient(),
        onCustomKeySafetyNetTriggered: (String) -> Unit = {},
        onCloudQuotaUpdated: (Int, Int, String) -> Unit = { _, _, _ -> },
    ): AlertBackend = if (config.isSelfManagedReady()) {
        SelfManagedBackend(
            db = db,
            falsePositiveStore = falsePositiveStore,
            verifier = verifier,
            escalator = escalator,
            escalationScope = escalationScope,
            rules = rules,
            cloudClient = cloudClient,
            onCustomKeySafetyNetTriggered = onCustomKeySafetyNetTriggered,
            onCloudQuotaUpdated = onCloudQuotaUpdated,
        )
    } else {
        LocalTestOnlyBackend(db)
    }
}
