package com.openmipo.hub.storage

import android.content.Context
import java.io.File

data class FalsePositiveRef(
    val filename: String,
    val eventId: String,
    val savedAtMs: Long,
    val sizeBytes: Long,
)

data class FalsePositiveSaveResult(
    val file: File,
    val alreadyExisted: Boolean,
    val totalCount: Int,
)

/**
 * Local FIFO-capped store of up to [MAX_REFERENCES] user-curated false-positive reference collages.
 *
 * Key properties:
 * - Strictly user-initiated (never auto-learned from Cloud AI rejections).
 * - Deduplicated by deterministic `eventId` filename (`fp_<safeEventId>.jpg`) so clicking
 *   "Save as False Alarm" multiple times on the same event can NEVER store duplicate copies.
 */
class FalsePositiveStore(
    context: Context,
) {
    private val dir: File = File(context.applicationContext.filesDir, DIR_NAME).apply { mkdirs() }

    fun hasReference(eventId: String): Boolean {
        val safeId = sanitizeEventId(eventId)
        val deterministic = File(dir, "fp_$safeId.jpg")
        if (deterministic.isFile) return true
        return dir.listFiles { f -> f.isFile && f.name.endsWith("_$safeId.jpg") }?.isNotEmpty() == true
    }

    fun saveReference(eventId: String, jpegBytes: ByteArray): FalsePositiveSaveResult {
        dir.mkdirs()
        val safeId = sanitizeEventId(eventId)
        val target = File(dir, "fp_$safeId.jpg")
        if (hasReference(eventId)) {
            val existing = if (target.isFile) target else {
                dir.listFiles { f -> f.isFile && f.name.endsWith("_$safeId.jpg") }?.firstOrNull() ?: target
            }
            return FalsePositiveSaveResult(
                file = existing,
                alreadyExisted = true,
                totalCount = count(),
            )
        }
        target.writeBytes(jpegBytes)
        pruneFifo()
        return FalsePositiveSaveResult(
            file = target,
            alreadyExisted = false,
            totalCount = count(),
        )
    }

    fun listReferences(): List<FalsePositiveRef> {
        val files = dir.listFiles { f -> f.isFile && f.extension.equals("jpg", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: return emptyList()
        return files.map { f ->
            val evtId = f.nameWithoutExtension.removePrefix("fp_")
            FalsePositiveRef(
                filename = f.name,
                eventId = evtId,
                savedAtMs = f.lastModified(),
                sizeBytes = f.length(),
            )
        }
    }

    fun readReference(filename: String): ByteArray? {
        val clean = sanitizeFilename(filename) ?: return null
        val file = File(dir, clean)
        if (!file.isFile) return null
        return try {
            file.readBytes().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    fun deleteReference(filename: String): Boolean {
        val clean = sanitizeFilename(filename) ?: return false
        val file = File(dir, clean)
        return file.isFile && file.delete()
    }

    fun clearAll(): Int {
        val files = dir.listFiles { f -> f.isFile && f.extension.equals("jpg", ignoreCase = true) }
            ?: return 0
        var removed = 0
        for (f in files) {
            if (f.delete()) removed++
        }
        return removed
    }

    fun loadReferenceJpegs(maxCount: Int = MAX_REFERENCES): List<ByteArray> {
        val files = dir.listFiles { f -> f.isFile && f.extension.equals("jpg", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: return emptyList()
        return files.take(maxCount.coerceIn(0, MAX_REFERENCES))
            .mapNotNull { file ->
                try {
                    file.readBytes().takeIf { it.isNotEmpty() }
                } catch (_: Exception) {
                    null
                }
            }
    }

    fun count(): Int =
        dir.listFiles { f -> f.isFile && f.extension.equals("jpg", ignoreCase = true) }?.size ?: 0

    private fun sanitizeEventId(eventId: String): String =
        eventId.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(48).ifEmpty { "fp" }

    private fun sanitizeFilename(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.contains('/') || trimmed.contains('\\') || trimmed.contains("..")) {
            return null
        }
        return trimmed
    }

    private fun pruneFifo() {
        val files = dir.listFiles { f -> f.isFile && f.extension.equals("jpg", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        for (old in files.drop(MAX_REFERENCES)) {
            old.delete()
        }
    }

    companion object {
        private const val DIR_NAME = "false_positives"
        const val MAX_REFERENCES = 4
    }
}
