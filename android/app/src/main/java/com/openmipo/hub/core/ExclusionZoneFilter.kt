package com.openmipo.hub.core

data class ZoneFilteredDetections(
    val activeCandidates: List<PersonDetection>,
    val excludedRestDetections: List<PersonDetection>,
)

/**
 * Pure-Kotlin filter suppressing horizontal fall triggers inside caregiver-configured
 * sofa, recliner, or bed rest zones while preserving activity journal presence counts.
 */
object ExclusionZoneFilter {

    fun forSource(zones: List<ExclusionZone>, sourceId: String): List<ExclusionZone> =
        if (sourceId.isBlank()) zones else zones.filter { it.matchesSource(sourceId) }

    fun partition(
        detections: List<PersonDetection>,
        frameWidth: Int,
        frameHeight: Int,
        zones: List<ExclusionZone>,
        sourceId: String = "",
    ): ZoneFilteredDetections {
        val activeZones = forSource(zones, sourceId)
        if (detections.isEmpty() || activeZones.isEmpty() || frameWidth <= 0 || frameHeight <= 0) {
            return ZoneFilteredDetections(
                activeCandidates = detections,
                excludedRestDetections = emptyList(),
            )
        }

        val active = mutableListOf<PersonDetection>()
        val excluded = mutableListOf<PersonDetection>()
        val invW = 1.0f / frameWidth.toFloat()
        val invH = 1.0f / frameHeight.toFloat()

        for (det in detections) {
            val centroidX = ((det.x1 + det.x2) * 0.5f) * invW
            val centroidY = ((det.y1 + det.y2) * 0.5f) * invH
            val bottomCenterX = centroidX
            val bottomCenterY = (det.y2 * invH).coerceIn(0f, 1f)

            val inRestZone = activeZones.any { zone ->
                zone.containsNormalized(centroidX, centroidY) ||
                    zone.containsNormalized(bottomCenterX, bottomCenterY)
            }
            if (inRestZone) {
                excluded += det
            } else {
                active += det
            }
        }

        return ZoneFilteredDetections(
            activeCandidates = active,
            excludedRestDetections = excluded,
        )
    }
}
