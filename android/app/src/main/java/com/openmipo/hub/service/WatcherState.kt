package com.openmipo.hub.service

import com.openmipo.hub.core.PipelineHealthStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class WatcherUiState(
    val isRunning: Boolean = false,
    val sourceStatus: String = "Stopped",
    val transportLabel: String = "N/A",
    val modelStatus: String = "Not loaded",
    val thermalState: ThermalState = ThermalState.NORMAL,
    val pipelineHealthStatus: PipelineHealthStatus = PipelineHealthStatus.STOPPED,
    val batteryPercent: Int = -1,
    val isCharging: Boolean = false,
    val batteryTempC: Float = 0f,
    val lastInferenceMs: Long = 0L,
    val effectiveFps: Double = 0.0,
    val framesProcessed: Long = 0L,
    val framesSkippedByDiff: Long = 0L,
    val dwellSeconds: Double = 0.0,
    val candidatesCount: Int = 0,
    val lastCandidateAt: String = "Never",
    val lastHeartbeatAt: String = "",
    val lastHeartbeatOk: Boolean? = null,
    val lastHeartbeatDetail: String = "",
    val lastAlertSummary: String = "",
    val activeEscalationCount: Int = 0,
    val journalRevision: Int = 0,
    val byokFallbackNotice: String = "",
    val cloudTier: String = "day1_free",
    val cloudActiveDays: Int = 0,
    val cloudQuotaRemaining: Int = 20,
    val cloudQuotaResetAt: String = "",
    val thermalPauseCountToday: Int = 0,
    val logs: List<String> = emptyList(),
)

/**
 * In-process observable state holder linking [EdgeWatcherService] and Compose screens.
 * Never stores secrets, passwords, API keys, or tokens.
 */
object WatcherState {
    private const val MAX_LOGS = 100
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _state = MutableStateFlow(WatcherUiState())
    val state: StateFlow<WatcherUiState> = _state.asStateFlow()

    fun update(transform: (WatcherUiState) -> WatcherUiState) {
        _state.update(transform)
    }

    fun appendLog(message: String) {
        val stamp = synchronized(timeFmt) { timeFmt.format(Date()) }
        val entry = "[$stamp] $message"
        _state.update { current ->
            val updated = (current.logs + entry).takeLast(MAX_LOGS)
            current.copy(logs = updated)
        }
    }

    fun hydrateHeartbeat(at: String, ok: Boolean?, detail: String) {
        _state.update { current ->
            if (current.lastHeartbeatAt.isBlank() && current.lastHeartbeatOk == null) {
                current.copy(
                    lastHeartbeatAt = at,
                    lastHeartbeatOk = ok,
                    lastHeartbeatDetail = detail,
                )
            } else {
                current
            }
        }
    }

    fun recordHeartbeat(at: String, ok: Boolean, detail: String) {
        _state.update { current ->
            current.copy(
                lastHeartbeatAt = at,
                lastHeartbeatOk = ok,
                lastHeartbeatDetail = detail,
            )
        }
    }

    fun resetStopped() {
        _state.update { current ->
            current.copy(
                isRunning = false,
                sourceStatus = "Stopped",
                transportLabel = "N/A",
                pipelineHealthStatus = PipelineHealthStatus.STOPPED,
                dwellSeconds = 0.0,
                effectiveFps = 0.0,
            )
        }
    }
}
