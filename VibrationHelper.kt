package com.otgcam.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/**
 * Automatically restarts [CameraService] after a device reboot if the service
 * was running when the device was last powered off.
 *
 * The "service_running" preference is written by [CameraService] on start and stop.
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_SERVICE_RUNNING, false)) {
            ContextCompat.startForegroundService(
                context,
                Intent(context, CameraService::class.java).apply {
                    action = CameraService.ACTION_START
                }
            )
        }
    }

    companion object {
        private const val PREFS_NAME = "otgcam_prefs"
        private const val KEY_SERVICE_RUNNING = "service_running"
    }
}
