package com.openmipo.hub.alert

import com.openmipo.hub.core.EscalationRecord
import com.openmipo.hub.core.EscalationStage
import com.openmipo.hub.core.EventResolution
import com.openmipo.hub.core.WatcherConfig
import com.openmipo.hub.storage.EscalationStore
import kotlinx.coroutines.delay

/**
 * Durable two-stage Pushover emergency escalation coordinator:
 * - Stage 1 (`priority=2`, `sound="pushover"`, `retry=120`, `expire=600`) to Primary Contact.
 * - Stage 2 (if unacked after `escalationWaitSeconds`): `priority=2`, `sound="siren"`,
 *   `retry=30`, `expire=1800` to Primary + optional Backup Contact.
 * - Sibling Receipt Auto-Cancel: once ANY receipt reports `acknowledged == 1`, cancels
 *   every other active receipt for that incident immediately.
 */
class PushoverEscalator(
    private val client: PushoverClient,
    private val escalationStore: EscalationStore,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val directTwilioClient: DirectTwilioClient? = null,
) {
    fun startEscalation(
        eventId: String,
        room: String,
        timestampIso: String,
        messageBody: String,
        collageJpeg: ByteArray?,
        collageRef: String?,
        config: WatcherConfig,
        title: String = "Mipo Home Alert — $room",
    ): EscalationRecord? {
        if (!config.isPushoverConfigured()) return null

        val stage1 = client.sendMessage(
            appToken = config.pushoverAppToken,
            userKey = config.pushoverPrimaryUserKey,
            title = title,
            message = messageBody,
            priority = 2,
            sound = "pushover",
            retry = 120,
            expire = 600,
            attachmentJpeg = collageJpeg,
        )
        if (!stage1.ok) return null

        val record = EscalationRecord(
            eventId = eventId,
            room = room,
            timestampIso = timestampIso,
            stage = EscalationStage.STAGE1,
            startedAtMs = clockMs(),
            stage1Receipt = stage1.receipt,
            escalationWaitSeconds = config.escalationWaitSeconds.coerceIn(30, 600),
            messageBody = messageBody,
            collageRef = collageRef,
        )
        escalationStore.upsertEscalation(record)
        return record
    }

    suspend fun monitorEscalation(
        initialRecord: EscalationRecord,
        config: WatcherConfig,
        loadCollage: (String?) -> ByteArray? = { null },
        maxPollCycles: Int = DEFAULT_MAX_POLL_CYCLES,
    ): EventResolution {
        var record = initialRecord
        var cycle = 0

        while (cycle < maxPollCycles && record.stage != EscalationStage.CLOSED) {
            cycle += 1
            val activeReceipts = collectActiveReceipts(record)

            // 1. Poll every active receipt; first ack cancels all sibling receipts
            var allExpired = activeReceipts.isNotEmpty()
            for (receipt in activeReceipts) {
                val status = client.checkReceipt(config.pushoverAppToken, receipt)
                if (!status.ok) {
                    allExpired = false
                    continue
                }
                if (status.acknowledged) {
                    activeReceipts.filter { it != receipt }.forEach { sibling ->
                        client.cancelReceipt(config.pushoverAppToken, sibling)
                    }
                    // Caregiver Claim / Handoff Sync: if Stage 2 alerted both Primary & Backup,
                    // send a quiet sync note to the other family member so they don't panic or rush.
                    if (record.stage2BackupReceipt.isNotBlank() && config.pushoverBackupUserKey.isNotBlank()) {
                        val claimedByBackup = receipt == record.stage2BackupReceipt
                        val claimerLabel = if (claimedByBackup) "Backup caregiver" else "Primary caregiver"
                        val otherUserKey = if (claimedByBackup) {
                            config.pushoverPrimaryUserKey
                        } else {
                            config.pushoverBackupUserKey
                        }
                        if (otherUserKey.isNotBlank()) {
                            client.sendMessage(
                                appToken = config.pushoverAppToken,
                                userKey = otherUserKey,
                                title = "Handled — ${config.deviceId} (${record.room})",
                                message = "Handled: $claimerLabel confirmed the alert for ${record.room} " +
                                    "and is checking in — no further action needed.",
                                priority = -1,
                            )
                        }
                    }
                    val latencySec = ((clockMs() - record.startedAtMs).coerceAtLeast(0L) / 1000L).toInt()
                    val resolution = if (record.stage == EscalationStage.STAGE1) {
                        EventResolution.STAGE1_ACKNOWLEDGED
                    } else {
                        EventResolution.STAGE2_ACKNOWLEDGED
                    }
                    escalationStore.closeEscalation(record.eventId, resolution, latencySec)
                    return resolution
                }
                if (!status.expired) {
                    allExpired = false
                }
            }

            // 2. Escalate to Stage 2 ONLY if wait elapsed, still unacked, and Option A upright recovery did NOT pause it
            val elapsedSec = (clockMs() - record.startedAtMs) / 1000L
            val stage2Suppressed = escalationStore.isStage2Suppressed(record.eventId)
            if (record.stage == EscalationStage.STAGE1 && elapsedSec >= record.escalationWaitSeconds && !stage2Suppressed) {
                val collageBytes = loadCollage(record.collageRef)
                val sirenBody = "[ESCALATED] Unacknowledged alert — ${record.messageBody}"
                val primary2 = client.sendMessage(
                    appToken = config.pushoverAppToken,
                    userKey = config.pushoverPrimaryUserKey,
                    title = "URGENT — Mipo Home (${record.room})",
                    message = sirenBody,
                    priority = 2,
                    sound = "siren",
                    retry = 30,
                    expire = 1800,
                    attachmentJpeg = collageBytes,
                )
                val backup2Receipt = if (config.pushoverBackupUserKey.isNotBlank()) {
                    client.sendMessage(
                        appToken = config.pushoverAppToken,
                        userKey = config.pushoverBackupUserKey,
                        title = "URGENT — Mipo Home (${record.room})",
                        message = sirenBody,
                        priority = 2,
                        sound = "siren",
                        retry = 30,
                        expire = 1800,
                        attachmentJpeg = collageBytes,
                    ).receipt
                } else {
                    ""
                }

                record = record.copy(
                    stage = EscalationStage.STAGE2,
                    stage2PrimaryReceipt = primary2.receipt,
                    stage2BackupReceipt = backup2Receipt,
                )
                escalationStore.upsertEscalation(record)
                // Slot C direct-from-phone custom Twilio wake-up call (if user configured own Twilio)
                if (directTwilioClient != null && config.isCustomTwilioConfigured()) {
                    directTwilioClient.placeVoiceCall(
                        accountSid = config.customTwilioAccountSid,
                        authToken = config.customTwilioAuthToken,
                        fromNumber = config.customTwilioFromNumber,
                        toNumber = config.customTwilioToNumber,
                        spokenMessage = "Urgent care alert from Mipo Home. A possible fall was noticed at " +
                            "${config.deviceId} in ${record.room}, and no one has confirmed yet. " +
                            "Please check your phone and check on your loved one right away.",
                    )
                }
                allExpired = false
            }

            if (record.stage == EscalationStage.STAGE2 && allExpired) {
                escalationStore.closeEscalation(record.eventId, EventResolution.EXPIRED_UNACKNOWLEDGED, null)
                return EventResolution.EXPIRED_UNACKNOWLEDGED
            }

            if (cycle < maxPollCycles && pollIntervalMs > 0L) {
                delay(pollIntervalMs)
            }
        }

        escalationStore.closeEscalation(record.eventId, EventResolution.EXPIRED_UNACKNOWLEDGED, null)
        return EventResolution.EXPIRED_UNACKNOWLEDGED
    }

    fun sendRecoveryFollowUp(
        config: WatcherConfig,
        room: String,
        originalTimeLabel: String = "",
        recoveryPhotoJpeg: ByteArray? = null,
    ): PushoverSendResult {
        val refText = if (originalTimeLabel.isNotBlank()) " (re: $originalTimeLabel alert)" else ""
        return client.sendMessage(
            appToken = config.pushoverAppToken,
            userKey = config.pushoverPrimaryUserKey,
            title = "Mipo Home — Person Upright Again$refText",
            message = "Update from $room$refText: person appears upright/seated again. " +
                "Urgent siren escalation has been PAUSED. Please still tap Acknowledge on the earlier alert or check in if needed.",
            priority = -1,
            attachmentJpeg = recoveryPhotoJpeg,
        )
    }

    fun sendTestAlert(config: WatcherConfig): PushoverSendResult =
        client.sendMessage(
            appToken = config.pushoverAppToken,
            userKey = config.pushoverPrimaryUserKey,
            title = "Mipo Home — Test Notification",
            message = "Silent-mode test from ${config.deviceId}. Pushover connection is working.",
            priority = 0,
        )

    fun sendWeeklyDigest(config: WatcherConfig, htmlBody: String): PushoverSendResult =
        client.sendMessage(
            appToken = config.pushoverAppToken,
            userKey = config.pushoverPrimaryUserKey,
            title = "Mipo Home — Everything OK Digest",
            message = htmlBody,
            priority = -1,
            html = true,
        )

    private fun collectActiveReceipts(record: EscalationRecord): List<String> =
        listOf(record.stage1Receipt, record.stage2PrimaryReceipt, record.stage2BackupReceipt)
            .filter { it.isNotBlank() }
            .distinct()

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS = 15_000L
        const val DEFAULT_MAX_POLL_CYCLES = 140
    }
}
