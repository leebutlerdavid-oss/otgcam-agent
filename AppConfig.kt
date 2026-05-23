package com.otgcam.agent

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import android.content.Context
import com.otgcam.agent.model.CallSignal

/**
 * Listens for incoming call signals from the Receiver via Telegram long-polling
 * and handles them automatically — no user interaction required.
 *
 * Supported events:
 * - **call_request**: vibrate, create SDP answer, send "call_answer" signal back
 * - **call_end**: tear down WebRTC call
 * - **ice_candidate**: add remote ICE candidate to the peer connection
 *
 * @param uploader    Telegram API client used for polling and sending signals
 * @param rtcManager  WebRTC peer connection manager
 * @param context     Application context (used for vibration and broadcast)
 */
class CallAutoAcceptor(
    private val uploader: TelegramUploader,
    private val rtcManager: WebRtcManager,
    private val context: Context
) {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var pollingJob: Job? = null

    /**
     * Starts the Telegram long-poll loop in a background coroutine.
     * Safe to call multiple times — a running job is replaced cleanly.
     */
    fun startListening() {
        pollingJob?.cancel()
        pollingJob = scope.launch {
            uploader.pollForSignals { signal ->
                handleSignal(signal)
            }
        }
    }

    /**
     * Cancels the polling loop.  The in-flight getUpdates request will complete
     * its 30-second timeout window, then the loop exits cleanly.
     */
    fun stopListening() {
        pollingJob?.cancel()
        pollingJob = null
    }

    // ── Signal routing ────────────────────────────────────────────────────────

    private fun handleSignal(signal: CallSignal) {
        when (signal.event) {
            "call_request" -> acceptIncomingCall(signal)
            "call_answer"  -> applyRemoteAnswer(signal)
            "call_end"     -> terminateCall()
            "ice_candidate" -> addRemoteCandidate(signal)
        }
    }

    private fun acceptIncomingCall(signal: CallSignal) {
        VibrationHelper.vibrateIncomingCallAccepted(context)
        broadcastStatus(context, "Incoming call — auto-accepting...")

        val offerSdpJson = signal.sdp ?: run {
            broadcastStatus(context, "Incoming call ignored: missing SDP offer.")
            return
        }

        rtcManager.handleIncomingCall(offerSdpJson) { answerJson ->
            scope.launch {
                val sent = uploader.sendSignal(
                    CallSignal(
                        event = "call_answer",
                        sdp = answerJson
                    )
                )
                if (sent) {
                    broadcastStatus(context, "Live call active.")
                } else {
                    broadcastStatus(context, "Call answer send failed — call may not connect.")
                }
            }
        }
    }

    private fun applyRemoteAnswer(signal: CallSignal) {
        val answerSdpJson = signal.sdp ?: return
        rtcManager.handleAnswer(answerSdpJson)
        broadcastStatus(context, "Remote answer applied — call live.")
    }

    private fun terminateCall() {
        rtcManager.endCall()
        broadcastStatus(context, "Call ended by Receiver.")
    }

    private fun addRemoteCandidate(signal: CallSignal) {
        val candidateJson = signal.candidate ?: return
        rtcManager.addIceCandidate(candidateJson)
    }
}
