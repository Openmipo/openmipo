package com.openmipo.hub.storage

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.openmipo.hub.core.ActivitySchemaExporter
import com.openmipo.hub.core.AiVerdict
import com.openmipo.hub.core.DailySummaryRecord
import com.openmipo.hub.core.EscalationRecord
import com.openmipo.hub.core.EscalationStage
import com.openmipo.hub.core.EventResolution
import com.openmipo.hub.core.ExclusionZone
import com.openmipo.hub.core.HourlyActivityRecord
import com.openmipo.hub.core.JournalEventRecord
import com.openmipo.hub.core.PersonDetection
import com.openmipo.hub.core.TriggerSource
import com.openmipo.hub.core.WatcherConfig
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Storage contract allowing [com.openmipo.hub.alert.PushoverEscalator] to be unit-tested
 * on the JVM with an in-memory fake store without requiring Android SQLite.
 */
interface EscalationStore {
    fun upsertEscalation(record: EscalationRecord)
    fun getOpenEscalations(): List<EscalationRecord>
    fun markStage2Suppressed(eventId: String, recoveryAtIso: String) {}
    fun isStage2Suppressed(eventId: String): Boolean = false
    fun closeEscalation(
        eventId: String,
        resolution: EventResolution,
        acknowledgedLatencySeconds: Int?,
    )
}

/**
 * Local WAL-mode SQLite journal storing active Pushover escalations, hourly activity buckets,
 * daily summaries, and notable events (~1 MB/year), strictly aligned to
 * `contracts/open_activity_schema_v1.json`.
 */
class MipoLocalDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION),
    EscalationStore {

    private val collageDir: File = File(context.applicationContext.filesDir, COLLAGE_DIR).apply { mkdirs() }
    private val sequencesDir: File = File(context.applicationContext.filesDir, SEQUENCES_DIR).apply { mkdirs() }

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS active_escalations (
                event_id TEXT PRIMARY KEY,
                room TEXT NOT NULL,
                timestamp_iso TEXT NOT NULL,
                stage TEXT NOT NULL,
                started_at_ms INTEGER NOT NULL,
                stage1_receipt TEXT NOT NULL,
                stage2_primary_receipt TEXT NOT NULL DEFAULT '',
                stage2_backup_receipt TEXT NOT NULL DEFAULT '',
                escalation_wait_seconds INTEGER NOT NULL,
                message_body TEXT NOT NULL,
                collage_ref TEXT,
                stage2_suppressed INTEGER NOT NULL DEFAULT 0,
                recovery_at_iso TEXT
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS hourly_activity (
                hour_start TEXT NOT NULL,
                room TEXT NOT NULL,
                active_minutes INTEGER NOT NULL DEFAULT 0,
                rest_zone_minutes INTEGER NOT NULL DEFAULT 0,
                visitor_multi_person_minutes INTEGER NOT NULL DEFAULT 0,
                frames_evaluated INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (hour_start, room)
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS daily_summary (
                date TEXT PRIMARY KEY,
                first_active_time TEXT,
                last_active_time TEXT,
                total_active_minutes INTEGER NOT NULL DEFAULT 0,
                total_visitor_minutes INTEGER NOT NULL DEFAULT 0,
                night_activity_minutes INTEGER NOT NULL DEFAULT 0,
                healthy_samples INTEGER NOT NULL DEFAULT 0,
                total_health_samples INTEGER NOT NULL DEFAULT 0,
                screened_candidates INTEGER NOT NULL DEFAULT 0,
                ai_filtered_false_positives INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS events (
                event_id TEXT PRIMARY KEY,
                timestamp TEXT NOT NULL,
                trigger_source TEXT NOT NULL,
                room TEXT NOT NULL,
                verification_order TEXT NOT NULL,
                ai_verdict TEXT NOT NULL,
                ai_confidence REAL,
                ai_reason TEXT,
                resolution TEXT NOT NULL,
                acknowledged_latency_seconds INTEGER,
                is_starred_for_doctor INTEGER NOT NULL DEFAULT 0,
                note TEXT,
                local_clip_ref TEXT
            )
            """.trimIndent(),
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        onCreate(db)
        if (oldVersion < 2) {
            try {
                db.execSQL("ALTER TABLE active_escalations ADD COLUMN stage2_suppressed INTEGER NOT NULL DEFAULT 0")
            } catch (_: Exception) {
                // Column may already exist
            }
            try {
                db.execSQL("ALTER TABLE active_escalations ADD COLUMN recovery_at_iso TEXT")
            } catch (_: Exception) {
                // Column may already exist
            }
        }
    }

    fun saveEventCollage(eventId: String, jpegBytes: ByteArray): String {
        collageDir.mkdirs()
        val safeId = eventId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(48).ifEmpty { "evt" }
        val file = File(collageDir, "$safeId.jpg")
        file.writeBytes(jpegBytes)
        pruneCollagesFifo()
        return file.name
    }

    fun readEventCollage(collageRef: String?): ByteArray? {
        if (collageRef.isNullOrBlank()) return null
        val file = File(collageDir, File(collageRef).name)
        return if (file.isFile) {
            try {
                file.readBytes().takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }

    private fun pruneCollagesFifo() {
        val files = collageDir.listFiles { f -> f.isFile && f.extension.equals("jpg", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        for (old in files.drop(MAX_COLLAGES)) {
            old.delete()
        }
    }

    private fun safeEventDirName(eventId: String): String =
        eventId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(48).ifEmpty { "evt" }

    fun saveSequenceFrame(
        eventId: String,
        frameIndex: Int,
        offsetSeconds: Double,
        jpegBytes: ByteArray,
    ): String? {
        if (jpegBytes.isEmpty()) return null
        return try {
            val dir = File(sequencesDir, safeEventDirName(eventId)).apply { mkdirs() }
            val filename = String.format(Locale.US, "%02d.jpg", frameIndex.coerceIn(0, 99))
            File(dir, filename).writeBytes(jpegBytes)
            val manifestFile = File(dir, SEQUENCE_MANIFEST_FILE)
            val arr = if (manifestFile.isFile) {
                runCatching { org.json.JSONArray(manifestFile.readText(Charsets.UTF_8)) }.getOrElse { org.json.JSONArray() }
            } else {
                org.json.JSONArray()
            }
            arr.put(
                org.json.JSONObject().apply {
                    put("file", filename)
                    put("offset_sec", kotlin.math.round(offsetSeconds * 10.0) / 10.0)
                },
            )
            manifestFile.writeText(arr.toString(), Charsets.UTF_8)
            pruneSequencesFifo()
            filename
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Saves YOLO bounding boxes, 17 COCO keypoints, active exclusion zones, and trigger metadata
     * into `event_sequences/<event_id>/pose_trace.json` alongside the JPEG sequence frames.
     * Automatically pruned FIFO with its parent sequence directory.
     */
    fun saveEventPoseTrace(
        eventId: String,
        timestampIso: String,
        room: String,
        cueReason: String,
        dwellSeconds: Double,
        frameWidth: Int,
        frameHeight: Int,
        exclusionZones: List<ExclusionZone>,
        detections: List<PersonDetection>,
    ) {
        try {
            val dir = File(sequencesDir, safeEventDirName(eventId)).apply { mkdirs() }
            val zonesArr = org.json.JSONArray()
            for (z in exclusionZones) {
                val nz = z.normalized()
                zonesArr.put(
                    org.json.JSONObject().apply {
                        put("id", nz.id)
                        put("label", nz.label)
                        put("x1", nz.x1.toDouble())
                        put("y1", nz.y1.toDouble())
                        put("x2", nz.x2.toDouble())
                        put("y2", nz.y2.toDouble())
                    },
                )
            }
            val detsArr = org.json.JSONArray()
            for (d in detections) {
                val kpsArr = org.json.JSONArray()
                for (kp in d.keypoints) {
                    kpsArr.put(
                        org.json.JSONArray().apply {
                            put(kotlin.math.round(kp.x * 10.0) / 10.0)
                            put(kotlin.math.round(kp.y * 10.0) / 10.0)
                            put(kotlin.math.round(kp.confidence * 1000.0) / 1000.0)
                        },
                    )
                }
                detsArr.put(
                    org.json.JSONObject().apply {
                        put("x1", kotlin.math.round(d.x1 * 10.0) / 10.0)
                        put("y1", kotlin.math.round(d.y1 * 10.0) / 10.0)
                        put("x2", kotlin.math.round(d.x2 * 10.0) / 10.0)
                        put("y2", kotlin.math.round(d.y2 * 10.0) / 10.0)
                        put("score", kotlin.math.round(d.confidence * 1000.0) / 1000.0)
                        put("aspect_ratio", kotlin.math.round(d.aspectRatio * 100.0) / 100.0)
                        put("keypoints", kpsArr)
                    },
                )
            }
            val trace = org.json.JSONObject().apply {
                put("event_id", eventId)
                put("timestamp", timestampIso)
                put("room", room)
                put("cue_reason", cueReason)
                put("dwell_sec", kotlin.math.round(dwellSeconds * 10.0) / 10.0)
                put("frame_width", frameWidth)
                put("frame_height", frameHeight)
                put("exclusion_zones", zonesArr)
                put("detections", detsArr)
            }
            File(dir, POSE_TRACE_FILE).writeText(trace.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
            // Non-critical diagnostic telemetry — never block alert delivery
        }
    }

    fun updateEventPoseTraceVerdict(
        eventId: String,
        aiVerdict: String,
        aiConfidence: Double?,
        aiReason: String?,
        resolution: String,
    ) {
        try {
            val file = File(File(sequencesDir, safeEventDirName(eventId)), POSE_TRACE_FILE)
            if (!file.isFile) return
            val obj = org.json.JSONObject(file.readText(Charsets.UTF_8))
            obj.put("ai_verdict", aiVerdict)
            if (aiConfidence != null) obj.put("ai_confidence", aiConfidence) else obj.put("ai_confidence", org.json.JSONObject.NULL)
            if (aiReason != null) obj.put("ai_reason", aiReason) else obj.put("ai_reason", org.json.JSONObject.NULL)
            obj.put("resolution", resolution)
            file.writeText(obj.toString(), Charsets.UTF_8)
        } catch (_: Exception) {
            // Non-critical diagnostic telemetry
        }
    }

    fun countSequenceFrames(eventId: String): Int {
        val dir = File(sequencesDir, safeEventDirName(eventId))
        if (!dir.isDirectory) return 0
        return dir.listFiles { f -> f.isFile && SEQUENCE_FRAME_REGEX.matches(f.name) }?.size ?: 0
    }

    fun readSequenceManifestJson(eventId: String): String? {
        val dir = File(sequencesDir, safeEventDirName(eventId))
        if (!dir.isDirectory) return null
        val manifestFile = File(dir, SEQUENCE_MANIFEST_FILE)
        val rawArr = if (manifestFile.isFile) {
            runCatching { org.json.JSONArray(manifestFile.readText(Charsets.UTF_8)) }.getOrNull()
        } else {
            null
        }
        val outArr = org.json.JSONArray()
        if (rawArr != null && rawArr.length() > 0) {
            for (i in 0 until rawArr.length()) {
                val obj = rawArr.optJSONObject(i) ?: continue
                val fname = obj.optString("file", "")
                if (!SEQUENCE_FRAME_REGEX.matches(fname) || !File(dir, fname).isFile) continue
                outArr.put(
                    org.json.JSONObject().apply {
                        put("url", "/api/events/$eventId/sequence/$fname")
                        put("offset_sec", obj.optDouble("offset_sec", 0.0))
                    },
                )
            }
        } else {
            val files = dir.listFiles { f -> f.isFile && SEQUENCE_FRAME_REGEX.matches(f.name) }
                ?.sortedBy { it.name }
                ?: emptyList()
            for (f in files) {
                outArr.put(
                    org.json.JSONObject().apply {
                        put("url", "/api/events/$eventId/sequence/${f.name}")
                        put("offset_sec", 0.0)
                    },
                )
            }
        }
        if (outArr.length() == 0) return null
        return org.json.JSONObject()
            .put("event_id", eventId)
            .put("frames", outArr)
            .toString()
    }

    fun readSequenceFrame(eventId: String, filename: String): ByteArray? {
        val cleanName = File(filename).name
        if (!SEQUENCE_FRAME_REGEX.matches(cleanName)) return null
        val file = File(File(sequencesDir, safeEventDirName(eventId)), cleanName)
        return if (file.isFile) {
            try {
                file.readBytes().takeIf { it.isNotEmpty() }
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
    }

    private fun deleteEventSequence(eventId: String) {
        val dir = File(sequencesDir, safeEventDirName(eventId))
        if (dir.isDirectory) {
            runCatching { dir.deleteRecursively() }
        }
    }

    private fun pruneSequencesFifo() {
        val dirs = sequencesDir.listFiles { f -> f.isDirectory }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        for (oldDir in dirs.drop(MAX_SEQUENCES)) {
            runCatching { oldDir.deleteRecursively() }
        }
    }

    @Synchronized
    fun recordActivityMinute(
        hourStartIso: String,
        dateKey: String,
        hhMm: String,
        room: String,
        hadActivePerson: Boolean,
        hadRestZone: Boolean,
        hadMultiPerson: Boolean,
        isNightHour: Boolean,
        framesEvaluated: Int,
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.execSQL(
                """
                INSERT INTO hourly_activity(hour_start, room, active_minutes, rest_zone_minutes, visitor_multi_person_minutes, frames_evaluated)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT(hour_start, room) DO UPDATE SET
                    active_minutes = MIN(60, active_minutes + excluded.active_minutes),
                    rest_zone_minutes = MIN(60, rest_zone_minutes + excluded.rest_zone_minutes),
                    visitor_multi_person_minutes = MIN(60, visitor_multi_person_minutes + excluded.visitor_multi_person_minutes),
                    frames_evaluated = frames_evaluated + excluded.frames_evaluated
                """.trimIndent(),
                arrayOf<Any>(
                    hourStartIso,
                    room.take(32),
                    if (hadActivePerson) 1 else 0,
                    if (hadRestZone) 1 else 0,
                    if (hadMultiPerson) 1 else 0,
                    framesEvaluated.coerceAtLeast(0),
                ),
            )

            ensureDailyRow(db, dateKey)
            if (hadActivePerson) {
                db.execSQL(
                    """
                    UPDATE daily_summary SET
                        first_active_time = CASE WHEN first_active_time IS NULL THEN ? ELSE first_active_time END,
                        last_active_time = ?,
                        total_active_minutes = MIN(1440, total_active_minutes + 1),
                        total_visitor_minutes = MIN(1440, total_visitor_minutes + ?),
                        night_activity_minutes = MIN(720, night_activity_minutes + ?)
                    WHERE date = ?
                    """.trimIndent(),
                    arrayOf<Any>(
                        hhMm,
                        hhMm,
                        if (hadMultiPerson) 1 else 0,
                        if (isNightHour) 1 else 0,
                        dateKey,
                    ),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun recordDailyHealthSample(dateKey: String, isHealthy: Boolean) {
        val db = writableDatabase
        ensureDailyRow(db, dateKey)
        db.execSQL(
            """
            UPDATE daily_summary SET
                healthy_samples = healthy_samples + ?,
                total_health_samples = total_health_samples + 1
            WHERE date = ?
            """.trimIndent(),
            arrayOf<Any>(if (isHealthy) 1 else 0, dateKey),
        )
    }

    @Synchronized
    fun incrementDailyScreened(dateKey: String) {
        val db = writableDatabase
        ensureDailyRow(db, dateKey)
        db.execSQL(
            "UPDATE daily_summary SET screened_candidates = screened_candidates + 1 WHERE date = ?",
            arrayOf(dateKey),
        )
    }

    @Synchronized
    fun incrementDailyAiFiltered(dateKey: String) {
        val db = writableDatabase
        ensureDailyRow(db, dateKey)
        db.execSQL(
            "UPDATE daily_summary SET ai_filtered_false_positives = ai_filtered_false_positives + 1 WHERE date = ?",
            arrayOf(dateKey),
        )
    }

    @Synchronized
    fun upsertEvent(event: JournalEventRecord) {
        val cv = ContentValues().apply {
            put("event_id", event.eventId.take(64))
            put("timestamp", event.timestamp)
            put("trigger_source", event.triggerSource.name)
            put("room", event.room.take(32))
            put("verification_order", event.verificationOrder)
            put("ai_verdict", event.aiVerdict.name)
            if (event.aiConfidence != null) put("ai_confidence", event.aiConfidence) else putNull("ai_confidence")
            if (event.aiReason != null) put("ai_reason", event.aiReason.take(280)) else putNull("ai_reason")
            put("resolution", event.resolution.name)
            if (event.acknowledgedLatencySeconds != null) {
                put("acknowledged_latency_seconds", event.acknowledgedLatencySeconds)
            } else {
                putNull("acknowledged_latency_seconds")
            }
            put("is_starred_for_doctor", if (event.isStarredForDoctor) 1 else 0)
            if (event.note != null) put("note", event.note.take(500)) else putNull("note")
            if (event.localClipRef != null) put("local_clip_ref", event.localClipRef) else putNull("local_clip_ref")
        }
        writableDatabase.insertWithOnConflict("events", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    fun updateEventResolution(
        eventId: String,
        resolution: EventResolution,
        acknowledgedLatencySeconds: Int?,
    ) {
        val cv = ContentValues().apply {
            put("resolution", resolution.name)
            if (acknowledgedLatencySeconds != null) {
                put("acknowledged_latency_seconds", acknowledgedLatencySeconds.coerceAtLeast(0))
            }
        }
        writableDatabase.update("events", cv, "event_id = ?", arrayOf(eventId))
    }

    @Synchronized
    fun deleteEvent(eventId: String): Boolean {
        val existing = getEventById(eventId) ?: return false
        existing.localClipRef?.let { ref ->
            runCatching { File(collageDir, File(ref).name).delete() }
        }
        deleteEventSequence(eventId)
        writableDatabase.delete("active_escalations", "event_id = ?", arrayOf(eventId))
        val rows = writableDatabase.delete("events", "event_id = ?", arrayOf(eventId))
        return rows > 0
    }

    @Synchronized
    fun clearAllEvents(): Int {
        val all = recentEvents(limit = 200)
        for (evt in all) {
            evt.localClipRef?.let { ref ->
                runCatching { File(collageDir, File(ref).name).delete() }
            }
            deleteEventSequence(evt.eventId)
        }
        sequencesDir.listFiles()?.forEach { runCatching { it.deleteRecursively() } }
        writableDatabase.delete("active_escalations", null, null)
        return writableDatabase.delete("events", null, null)
    }

    @Synchronized
    fun recentEvents(limit: Int = 20): List<JournalEventRecord> {
        val out = mutableListOf<JournalEventRecord>()
        readableDatabase.rawQuery(
            "SELECT * FROM events ORDER BY timestamp DESC LIMIT ?",
            arrayOf(limit.coerceIn(1, 200).toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out += JournalEventRecord(
                    eventId = c.getString(c.getColumnIndexOrThrow("event_id")),
                    timestamp = c.getString(c.getColumnIndexOrThrow("timestamp")),
                    triggerSource = enumOrDefault(
                        c.getString(c.getColumnIndexOrThrow("trigger_source")),
                        TriggerSource.VISION_DWELL,
                    ),
                    room = c.getString(c.getColumnIndexOrThrow("room")),
                    verificationOrder = c.getString(c.getColumnIndexOrThrow("verification_order")),
                    aiVerdict = enumOrDefault(
                        c.getString(c.getColumnIndexOrThrow("ai_verdict")),
                        AiVerdict.SKIPPED,
                    ),
                    aiConfidence = c.getColumnIndexOrThrow("ai_confidence").let { if (c.isNull(it)) null else c.getDouble(it) },
                    aiReason = c.getColumnIndexOrThrow("ai_reason").let { if (c.isNull(it)) null else c.getString(it) },
                    resolution = enumOrDefault(
                        c.getString(c.getColumnIndexOrThrow("resolution")),
                        EventResolution.EXPIRED_UNACKNOWLEDGED,
                    ),
                    acknowledgedLatencySeconds = c.getColumnIndexOrThrow("acknowledged_latency_seconds").let {
                        if (c.isNull(it)) null else c.getInt(it)
                    },
                    isStarredForDoctor = c.getInt(c.getColumnIndexOrThrow("is_starred_for_doctor")) == 1,
                    note = c.getColumnIndexOrThrow("note").let { if (c.isNull(it)) null else c.getString(it) },
                    localClipRef = c.getColumnIndexOrThrow("local_clip_ref").let { if (c.isNull(it)) null else c.getString(it) },
                )
            }
        }
        return out
    }

    @Synchronized
    override fun upsertEscalation(record: EscalationRecord) {
        val cv = ContentValues().apply {
            put("event_id", record.eventId)
            put("room", record.room)
            put("timestamp_iso", record.timestampIso)
            put("stage", record.stage.name)
            put("started_at_ms", record.startedAtMs)
            put("stage1_receipt", record.stage1Receipt)
            put("stage2_primary_receipt", record.stage2PrimaryReceipt)
            put("stage2_backup_receipt", record.stage2BackupReceipt)
            put("escalation_wait_seconds", record.escalationWaitSeconds)
            put("message_body", record.messageBody)
            if (record.collageRef != null) put("collage_ref", record.collageRef) else putNull("collage_ref")
        }
        writableDatabase.insertWithOnConflict("active_escalations", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    @Synchronized
    override fun getOpenEscalations(): List<EscalationRecord> {
        val out = mutableListOf<EscalationRecord>()
        readableDatabase.rawQuery(
            "SELECT * FROM active_escalations WHERE stage != ? ORDER BY started_at_ms ASC",
            arrayOf(EscalationStage.CLOSED.name),
        ).use { c ->
            while (c.moveToNext()) {
                out += EscalationRecord(
                    eventId = c.getString(c.getColumnIndexOrThrow("event_id")),
                    room = c.getString(c.getColumnIndexOrThrow("room")),
                    timestampIso = c.getString(c.getColumnIndexOrThrow("timestamp_iso")),
                    stage = enumOrDefault(c.getString(c.getColumnIndexOrThrow("stage")), EscalationStage.STAGE1),
                    startedAtMs = c.getLong(c.getColumnIndexOrThrow("started_at_ms")),
                    stage1Receipt = c.getString(c.getColumnIndexOrThrow("stage1_receipt")),
                    stage2PrimaryReceipt = c.getString(c.getColumnIndexOrThrow("stage2_primary_receipt")),
                    stage2BackupReceipt = c.getString(c.getColumnIndexOrThrow("stage2_backup_receipt")),
                    escalationWaitSeconds = c.getInt(c.getColumnIndexOrThrow("escalation_wait_seconds")),
                    messageBody = c.getString(c.getColumnIndexOrThrow("message_body")),
                    collageRef = c.getColumnIndexOrThrow("collage_ref").let { if (c.isNull(it)) null else c.getString(it) },
                )
            }
        }
        return out
    }

    @Synchronized
    override fun markStage2Suppressed(eventId: String, recoveryAtIso: String) {
        val cv = ContentValues().apply {
            put("stage2_suppressed", 1)
            put("recovery_at_iso", recoveryAtIso)
        }
        writableDatabase.update("active_escalations", cv, "event_id = ?", arrayOf(eventId))
    }

    @Synchronized
    override fun isStage2Suppressed(eventId: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT stage2_suppressed FROM active_escalations WHERE event_id = ?",
            arrayOf(eventId),
        ).use { c ->
            return if (c.moveToFirst()) c.getInt(0) == 1 else false
        }
    }

    @Synchronized
    fun getOpenEscalationIds(): Set<String> {
        val ids = mutableSetOf<String>()
        readableDatabase.rawQuery(
            "SELECT event_id FROM active_escalations WHERE stage != ?",
            arrayOf(EscalationStage.CLOSED.name),
        ).use { c ->
            while (c.moveToNext()) {
                ids += c.getString(0)
            }
        }
        return ids
    }

    @Synchronized
    fun hasOpenEscalationForRoom(roomLabel: String): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM active_escalations WHERE stage != ? AND lower(room) = lower(?) LIMIT 1",
            arrayOf(EscalationStage.CLOSED.name, roomLabel),
        ).use { c ->
            return c.moveToFirst()
        }
    }

    @Synchronized
    fun pruneStaleEscalations(maxAgeMs: Long = 3_600_000L): Int {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        val cv = ContentValues().apply { put("stage", EscalationStage.CLOSED.name) }
        return writableDatabase.update(
            "active_escalations",
            cv,
            "stage != ? AND started_at_ms < ?",
            arrayOf(EscalationStage.CLOSED.name, cutoff.toString()),
        )
    }

    @Synchronized
    fun setEventStarred(eventId: String, starred: Boolean): Boolean {
        val cv = ContentValues().apply {
            put("is_starred_for_doctor", if (starred) 1 else 0)
        }
        return writableDatabase.update("events", cv, "event_id = ?", arrayOf(eventId)) > 0
    }

    @Synchronized
    fun getEventById(eventId: String): JournalEventRecord? {
        readableDatabase.rawQuery(
            "SELECT * FROM events WHERE event_id = ? LIMIT 1",
            arrayOf(eventId),
        ).use { c ->
            if (!c.moveToFirst()) return null
            return JournalEventRecord(
                eventId = c.getString(c.getColumnIndexOrThrow("event_id")),
                timestamp = c.getString(c.getColumnIndexOrThrow("timestamp")),
                triggerSource = enumOrDefault(
                    c.getString(c.getColumnIndexOrThrow("trigger_source")),
                    TriggerSource.VISION_DWELL,
                ),
                room = c.getString(c.getColumnIndexOrThrow("room")),
                verificationOrder = c.getString(c.getColumnIndexOrThrow("verification_order")),
                aiVerdict = enumOrDefault(
                    c.getString(c.getColumnIndexOrThrow("ai_verdict")),
                    AiVerdict.SKIPPED,
                ),
                aiConfidence = c.getColumnIndexOrThrow("ai_confidence").let { if (c.isNull(it)) null else c.getDouble(it) },
                aiReason = c.getColumnIndexOrThrow("ai_reason").let { if (c.isNull(it)) null else c.getString(it) },
                resolution = enumOrDefault(
                    c.getString(c.getColumnIndexOrThrow("resolution")),
                    EventResolution.EXPIRED_UNACKNOWLEDGED,
                ),
                acknowledgedLatencySeconds = c.getColumnIndexOrThrow("acknowledged_latency_seconds").let {
                    if (c.isNull(it)) null else c.getInt(it)
                },
                isStarredForDoctor = c.getInt(c.getColumnIndexOrThrow("is_starred_for_doctor")) == 1,
                note = c.getColumnIndexOrThrow("note").let { if (c.isNull(it)) null else c.getString(it) },
                localClipRef = c.getColumnIndexOrThrow("local_clip_ref").let { if (c.isNull(it)) null else c.getString(it) },
            )
        }
    }

    @Synchronized
    override fun closeEscalation(
        eventId: String,
        resolution: EventResolution,
        acknowledgedLatencySeconds: Int?,
    ) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply { put("stage", EscalationStage.CLOSED.name) }
            db.update("active_escalations", cv, "event_id = ?", arrayOf(eventId))
            updateEventResolution(eventId, resolution, acknowledgedLatencySeconds)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun getHourlyActivity(maxRows: Int = 2160): List<HourlyActivityRecord> {
        val out = mutableListOf<HourlyActivityRecord>()
        readableDatabase.rawQuery(
            "SELECT * FROM hourly_activity ORDER BY hour_start DESC LIMIT ?",
            arrayOf(maxRows.coerceIn(1, 5000).toString()),
        ).use { c ->
            while (c.moveToNext()) {
                out += HourlyActivityRecord(
                    hourStart = c.getString(c.getColumnIndexOrThrow("hour_start")),
                    room = c.getString(c.getColumnIndexOrThrow("room")),
                    activeMinutes = c.getInt(c.getColumnIndexOrThrow("active_minutes")),
                    restZoneMinutes = c.getInt(c.getColumnIndexOrThrow("rest_zone_minutes")),
                    visitorMultiPersonMinutes = c.getInt(c.getColumnIndexOrThrow("visitor_multi_person_minutes")),
                    framesEvaluated = c.getInt(c.getColumnIndexOrThrow("frames_evaluated")),
                )
            }
        }
        return out.reversed()
    }

    @Synchronized
    fun getDailySummaries(maxDays: Int = 90): List<DailySummaryRecord> {
        val out = mutableListOf<DailySummaryRecord>()
        readableDatabase.rawQuery(
            "SELECT * FROM daily_summary ORDER BY date DESC LIMIT ?",
            arrayOf(maxDays.coerceIn(1, 365).toString()),
        ).use { c ->
            while (c.moveToNext()) {
                val healthy = c.getInt(c.getColumnIndexOrThrow("healthy_samples"))
                val total = c.getInt(c.getColumnIndexOrThrow("total_health_samples"))
                val ratio = if (total > 0) healthy.toDouble() / total.toDouble() else 1.0
                out += DailySummaryRecord(
                    date = c.getString(c.getColumnIndexOrThrow("date")),
                    firstActiveTime = c.getColumnIndexOrThrow("first_active_time").let { if (c.isNull(it)) null else c.getString(it) },
                    lastActiveTime = c.getColumnIndexOrThrow("last_active_time").let { if (c.isNull(it)) null else c.getString(it) },
                    totalActiveMinutes = c.getInt(c.getColumnIndexOrThrow("total_active_minutes")),
                    totalVisitorMinutes = c.getInt(c.getColumnIndexOrThrow("total_visitor_minutes")),
                    nightActivityMinutes = c.getInt(c.getColumnIndexOrThrow("night_activity_minutes")),
                    pipelineHealthyRatio = ratio.coerceIn(0.0, 1.0),
                    screenedCandidates = c.getInt(c.getColumnIndexOrThrow("screened_candidates")),
                    aiFilteredFalsePositives = c.getInt(c.getColumnIndexOrThrow("ai_filtered_false_positives")),
                )
            }
        }
        return out.reversed()
    }

    fun buildExportJson(config: WatcherConfig, appVersion: String): String {
        val modalities = buildList {
            if (config.useBuiltInCamera) add("BUILT_IN_CAMERA")
            if (config.activeRtspCameras().isNotEmpty()) add("RTSP_CAMERA")
            if (isEmpty()) add("BUILT_IN_CAMERA")
        }
        val isoFmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
        return ActivitySchemaExporter.exportJson(
            exportedAtIso = isoFmt.format(Date()),
            appVersion = appVersion,
            timezone = TimeZone.getDefault().id,
            operatingMode = config.operatingMode,
            householdLabel = config.deviceId.ifBlank { null },
            modalities = modalities,
            hourlyActivity = getHourlyActivity(),
            dailySummaries = getDailySummaries(),
            events = recentEvents(limit = 200),
        )
    }

    private fun ensureDailyRow(db: SQLiteDatabase, dateKey: String) {
        db.execSQL(
            "INSERT OR IGNORE INTO daily_summary(date) VALUES (?)",
            arrayOf(dateKey),
        )
    }

    private inline fun <reified T : Enum<T>> enumOrDefault(raw: String?, fallback: T): T {
        if (raw.isNullOrBlank()) return fallback
        return try {
            enumValueOf<T>(raw)
        } catch (_: IllegalArgumentException) {
            fallback
        }
    }

    companion object {
        private const val DB_NAME = "mipo_local_journal.db"
        private const val DB_VERSION = 2
        private const val COLLAGE_DIR = "event_collages"
        private const val MAX_COLLAGES = 20
        private const val SEQUENCES_DIR = "event_sequences"
        private const val SEQUENCE_MANIFEST_FILE = "manifest.json"
        private const val POSE_TRACE_FILE = "pose_trace.json"
        private const val MAX_SEQUENCES = 25
        private val SEQUENCE_FRAME_REGEX = Regex("^[0-9]{2}\\.jpg$")

        @Volatile
        private var instance: MipoLocalDatabase? = null

        fun getInstance(context: Context): MipoLocalDatabase =
            instance ?: synchronized(this) {
                instance ?: MipoLocalDatabase(context.applicationContext).also { instance = it }
            }
    }
}
