package com.otgcam.agent

import android.content.Context
import android.content.Intent
import androidx.localbroadcastmanager.content.LocalBroadcastManager

/** LocalBroadcast action: status text update (shown in status card). */
const val ACTION_STATUS_UPDATE = "com.otgcam.agent.STATUS_UPDATE"

/** LocalBroadcast action: log line added (shown in scrollable log view). */
const val ACTION_LOG_UPDATE = "com.otgcam.agent.LOG_UPDATE"

/** Extra key: human-readable message string. */
const val EXTRA_MESSAGE = "message"

/**
 * Emits [message] as both a status update and a log line via [LocalBroadcastManager].
 * Safe to call from any thread.
 */
fun broadcastStatus(context: Context, message: String) {
    val lbm = LocalBroadcastManager.getInstance(context.applicationContext)
    lbm.sendBroadcast(Intent(ACTION_STATUS_UPDATE).putExtra(EXTRA_MESSAGE, message))
    lbm.sendBroadcast(Intent(ACTION_LOG_UPDATE).putExtra(EXTRA_MESSAGE, message))
}
