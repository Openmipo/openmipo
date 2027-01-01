package com.openmipo.hub.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.UserManager
import com.openmipo.hub.cloud.MipoCloudClient
import com.openmipo.hub.core.CloudEndpointPolicy
import com.openmipo.hub.BuildConfig
import com.openmipo.hub.storage.DirectBootHeartbeatStore
import com.openmipo.hub.util.MipoLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Direct Boot receiver triggered by `ACTION_LOCKED_BOOT_COMPLETED` when the phone has rebooted
 * and is still waiting at the lockscreen (FBE Before-First-Unlock).
 *
 * - Reads ONLY minimal heartbeat metadata from Device Encrypted (DE) storage via
 *   [DirectBootHeartbeatStore] (zero CE storage / Keystore / RTSP / SQLite access).
 * - Does NOT start any restricted foreground service (`camera`, `dataSync`, `mediaPlayback`, etc.)
 *   to remain compliant with Android 14/15 boot FGS rules.
 * - Sends a single `POST /v1/heartbeat` with `pipeline_health_state = "BOOT_RECOVERY_PENDING"`
 *   (with short retries while Wi-Fi reconnects after boot) so the gateway notifies the family
 *   that the hub simply restarted and needs a one-time unlock.
 */
class LockedBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_LOCKED_BOOT_COMPLETED) return
        val appCtx = context.applicationContext ?: context
        val userManager = appCtx.getSystemService(UserManager::class.java)
        if (userManager != null && userManager.isUserUnlocked) {
            MipoLog.d("LOCKED_BOOT_COMPLETED skipped (user already unlocked).")
            return
        }
        val pendingResult = goAsync()
        executor.execute {
            try {
                val meta = DirectBootHeartbeatStore(appCtx).load() ?: run {
                    MipoLog.d("LOCKED_BOOT_COMPLETED: no DE cloud heartbeat metadata configured.")
                    return@execute
                }
                val baseUrl = CloudEndpointPolicy.resolveEffectiveBaseUrl(
                    allowOverride = BuildConfig.ALLOW_CLOUD_URL_OVERRIDE,
                    buildConfigUrl = BuildConfig.CLOUD_BASE_URL,
                    urlExplicitlyOverridden = BuildConfig.CLOUD_URL_OVERRIDDEN,
                    savedUrl = meta.cloudBaseUrl,
                )
                val todayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                val client = MipoCloudClient()
                var sent = false
                for ((attempt, delayMs) in RETRY_DELAYS_MS.withIndex()) {
                    if (delayMs > 0L) {
                        Thread.sleep(delayMs)
                    }
                    val res = client.sendHeartbeat(
                        baseUrl = baseUrl,
                        deviceToken = meta.cloudDeviceToken,
                        pipelineHealthState = BOOT_RECOVERY_PENDING_STATE,
                        localDate = todayKey,
                        healthyMinutesToday = 0,
                        uptimeSeconds = 0,
                        appVersion = BuildConfig.VERSION_NAME,
                        language = meta.language,
                        timezone = meta.timezone,
                    )
                    if (res.ok) {
                        sent = true
                        MipoLog.i("LOCKED_BOOT_COMPLETED: sent BOOT_RECOVERY_PENDING heartbeat (attempt ${attempt + 1}).")
                        break
                    }
                    MipoLog.w(
                        "LOCKED_BOOT_COMPLETED heartbeat attempt ${attempt + 1} failed (${res.message}); retrying=${attempt < RETRY_DELAYS_MS.lastIndex}",
                    )
                }
                if (!sent) {
                    MipoLog.w("LOCKED_BOOT_COMPLETED: gave up after ${RETRY_DELAYS_MS.size} attempts.")
                }
            } catch (e: Exception) {
                MipoLog.w("LOCKED_BOOT_COMPLETED error: ${e.javaClass.simpleName}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val BOOT_RECOVERY_PENDING_STATE = "BOOT_RECOVERY_PENDING"
        private val RETRY_DELAYS_MS = longArrayOf(0L, 4_000L, 8_000L)
        private val executor = Executors.newSingleThreadExecutor()
    }
}
