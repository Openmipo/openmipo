package com.openmipo.hub.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.openmipo.hub.R
import com.openmipo.hub.storage.SecureConfigStore
import com.openmipo.hub.ui.MainActivity
import com.openmipo.hub.util.MipoLog
import java.util.concurrent.Executors

/**
 * Restarts Mipo Home straight into the Companion Clock (`GuardScreen`) after device reboot.
 * - Uses `goAsync()` so Keystore / `SecureConfigStore` never blocks the main thread on cold boot.
 * - Deduplicates against `ROLE_HOME`: when Mipo is already the Default Home Launcher, the OS
 *   already starts `MainActivity` via `CATEGORY_HOME`, so we avoid a duplicate boot launch.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val appCtx = context.applicationContext
        val pendingResult = goAsync()
        bootExecutor.execute {
            try {
                if (isHoldingHomeRole(appCtx)) {
                    MipoLog.i("BOOT_COMPLETED skipped duplicate launch (already active ROLE_HOME launcher).")
                    return@execute
                }
                val config = SecureConfigStore(appCtx).loadConfig()
                MipoLog.i("BOOT_COMPLETED received: ready=${config.isReadyToMonitor()}, sources=${config.activeSourceSummary()}")
                if (!config.isReadyToMonitor()) return@execute

                try {
                    appCtx.startActivity(MainActivity.createGuardIntent(appCtx))
                    MipoLog.i("Boot recovery launched MainActivity into Companion Clock.")
                } catch (e: Exception) {
                    MipoLog.w("Boot direct clock launch blocked (${e.javaClass.simpleName}); posting resume alert.")
                    postBootResumeRequiredNotification(
                        appCtx,
                        "Power restored — tap to open Mipo Home Clock.",
                    )
                }
            } catch (e: Exception) {
                MipoLog.w("BOOT_COMPLETED error: ${e.javaClass.simpleName}")
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun isHoldingHomeRole(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = context.getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                return rm.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }
        return false
    }

    private fun postBootResumeRequiredNotification(context: Context, message: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                BOOT_ALERT_CHANNEL_ID,
                "Mipo Home Boot Recovery",
                NotificationManager.IMPORTANCE_HIGH,
            )
            nm.createNotificationChannel(channel)
        }

        val openIntent = PendingIntent.getActivity(
            context,
            0,
            MainActivity.createGuardIntent(context),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(context, BOOT_ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOngoing(true)
            .setAutoCancel(true)
            .setContentIntent(openIntent)
            .build()

        nm.notify(BOOT_NOTIFICATION_ID, notification)
    }

    companion object {
        private const val BOOT_ALERT_CHANNEL_ID = "openmipo_boot_recovery_channel"
        private const val BOOT_NOTIFICATION_ID = 1002
        private val bootExecutor = Executors.newSingleThreadExecutor()
    }
}
