package com.otgcam.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.view.KeyEvent

/**
 * Intercepts MEDIA_BUTTON broadcasts at the maximum possible priority (2147483647).
 *
 * This receiver handles media button events from both wired earphones (KEYCODE_HEADSETHOOK)
 * and Bluetooth headsets / AirPods (KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_MEDIA_PLAY).
 *
 * Only ACTION_UP events are forwarded to [HeadsetController] to prevent double-firing
 * caused by the key-down event that accompanies every press.  [abortBroadcast] is always
 * called so that no other component (e.g. the system media player) responds to the button.
 */
class HeadsetReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MEDIA_BUTTON) return

        val keyEvent: KeyEvent = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT) ?: return

        // Only process the key-up event to avoid firing twice per physical press
        if (keyEvent.action != KeyEvent.ACTION_UP) {
            abortBroadcast()
            return
        }

        val handledKeyCodes = setOf(
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY
        )

        if (keyEvent.keyCode in handledKeyCodes) {
            HeadsetController.handlePress(context)
            abortBroadcast()
        }
    }
}
