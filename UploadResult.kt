package com.otgcam.agent

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Singleton that translates raw media-button presses into high-level capture commands.
 *
 * Tap counting uses a 600 ms debounce window from the first press.  After the window
 * expires, the accumulated count is mapped to a service action:
 *
 * | Taps | Action                          |
 * |------|---------------------------------|
 * | 1    | Capture photo                   |
 * | 2    | Capture 30-second video         |
 * | 3    | Toggle live audio/video call    |
 *
 * Only [KeyEvent.ACTION_UP] events are processed by [HeadsetReceiver], preventing
 * double-firing on long-press key-down events.
 */
object HeadsetController {

    private const val TAP_WINDOW_MS = 600L

    private var tapCount: Int = 0
    private val handler: Handler = Handler(Looper.getMainLooper())
    private var pendingRunnable: Runnable? = null

    /**
     * Call this from [HeadsetReceiver] each time a qualifying media button ACTION_UP
     * event is received.  Thread-safe via main-looper serialisation.
     */
    fun handlePress(context: Context) {
        tapCount++
        pendingRunnable?.let { handler.removeCallbacks(it) }

        val runnable = Runnable {
            val count = tapCount
            tapCount = 0
            when (count) {
                1 -> dispatchToService(context, CameraService.ACTION_CAPTURE_PHOTO)
                2 -> dispatchToService(context, CameraService.ACTION_CAPTURE_VIDEO)
                3 -> dispatchToService(context, CameraService.ACTION_TOGGLE_LIVE_AUDIO)
                // >3 taps: ignore
            }
        }
        pendingRunnable = runnable
        handler.postDelayed(runnable, TAP_WINDOW_MS)
    }

    /**
     * Sends [action] to [CameraService] as a foreground service start command.
     */
    private fun dispatchToService(context: Context, action: String) {
        val intent = Intent(context, CameraService::class.java).apply {
            this.action = action
        }
        ContextCompat.startForegroundService(context, intent)
    }
}
