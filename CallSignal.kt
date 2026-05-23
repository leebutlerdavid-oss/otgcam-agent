package com.otgcam.agent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.jiangdg.ausbc.CameraClient
import com.jiangdg.ausbc.callback.ICameraStateCallBack
import com.jiangdg.ausbc.callback.ICaptureCallBack
import com.jiangdg.ausbc.camera.CameraUVC
import com.jiangdg.ausbc.camera.bean.CameraRequest
import com.jiangdg.ausbc.widget.AspectRatioTextureView
import com.otgcam.agent.model.AppConfig
import com.otgcam.agent.model.CallSignal
import com.otgcam.agent.model.UploadResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.LinkedList
import java.util.Locale

/**
 * Core foreground service for the OTGCam Agent.
 *
 * Responsibilities:
 * - Keep the UVC camera open with the device screen off
 * - Handle earpiece-triggered capture, video, and call actions
 * - Upload captured media to Telegram with retry
 * - Manage the WebRTC call lifecycle (both outgoing and incoming)
 * - Provide Bluetooth SCO routing for live calls
 * - Vibrate on camera events and upload confirmations
 * - Broadcast status and log updates to the UI via LocalBroadcastManager
 */
class CameraService : LifecycleService() {

    // ── Camera ────────────────────────────────────────────────────────────────
    private var cameraClient: CameraClient? = null
    private var textureView: AspectRatioTextureView? = null
    private var windowManager: WindowManager? = null

    // ── System resources ──────────────────────────────────────────────────────
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioManager: AudioManager? = null
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bluetoothHeadset: BluetoothHeadset? = null

    // ── Logic components ──────────────────────────────────────────────────────
    private var telegramUploader: TelegramUploader? = null
    private var webRtcManager: WebRtcManager? = null
    private var callAutoAcceptor: CallAutoAcceptor? = null
    private var usbMonitor: UsbMonitor? = null

    // ── State ─────────────────────────────────────────────────────────────────
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val uploadRetryQueue = LinkedList<File>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val dateFormat = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
    private val dateFormatMs = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US)
    private var isRecordingVideo = false
    private var lastCaptureTimestamp: String = "—"
    private var lastUploadResult: String = "—"

    // ── Bluetooth SCO receiver ────────────────────────────────────────────────
    private val bluetoothScoReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            if (intent.action != BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)
            when (state) {
                BluetoothProfile.STATE_CONNECTED -> {
                    audioManager?.startBluetoothSco()
                    @Suppress("DEPRECATION")
                    audioManager?.isBluetoothScoOn = true
                    broadcastStatus(this@CameraService, "Bluetooth headset connected — SCO active.")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    audioManager?.stopBluetoothSco()
                    @Suppress("DEPRECATION")
                    audioManager?.isBluetoothScoOn = false
                    audioManager?.mode = AudioManager.MODE_NORMAL
                    broadcastStatus(this@CameraService, "Bluetooth headset disconnected.")
                }
            }
        }
    }

    // ── Service lifecycle ─────────────────────────────────────────────────────

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START              -> handleStart()
            ACTION_STOP               -> handleStop()
            ACTION_CAPTURE_PHOTO      -> capturePhoto()
            ACTION_CAPTURE_VIDEO      -> captureVideo(durationSeconds = 30)
            ACTION_TOGGLE_LIVE_AUDIO  -> toggleLiveCall()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        handleStop()
    }

    // ── Start sequence ────────────────────────────────────────────────────────

    /**
     * Starts all subsystems in the required order.
     * [startForeground] is the very first call to satisfy Android's timing requirement.
     */
    private fun handleStart() {
        // 1. Foreground notification — MUST be first
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification("Starting…"))

        // 2. Wake lock
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
        wakeLock?.acquire()

        // 3. Load config
        val config = loadConfig() ?: run {
            broadcastStatus(this, "Setup incomplete — open the app and enter credentials.")
            stopSelf()
            return
        }

        // 4. Telegram uploader
        telegramUploader = TelegramUploader(config)

        // 5. WebRTC
        webRtcManager = WebRtcManager(this, config).also { it.initialize() }

        // 6. Call auto-acceptor
        val uploader = telegramUploader ?: return
        val rtc = webRtcManager ?: return
        callAutoAcceptor = CallAutoAcceptor(uploader, rtc, this).also { it.startListening() }

        // 7. USB monitor
        usbMonitor = UsbMonitor(this).also { it.start() }

        // 8. Bluetooth SCO
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        setupBluetoothSco()

        // 9. Overlay surface for camera preview (1×1 px, not visible)
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        attachHiddenSurface()

        // 10. Open UVC camera
        openUVCCamera()

        // 11. Persist running state
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SERVICE_RUNNING, true).apply()

        // 12. Status
        broadcastStatus(this, "Service started. Waiting for UVC camera.")

        // 13. Drain any previously queued uploads
        serviceScope.launch { drainRetryQueue() }
    }

    // ── Stop sequence ─────────────────────────────────────────────────────────

    /** Tears down all subsystems cleanly. Safe to call multiple times. */
    private fun handleStop() {
        callAutoAcceptor?.stopListening()
        webRtcManager?.endCall()
        cameraClient?.closeCamera()
        cameraClient = null
        textureView?.let { windowManager?.removeView(it) }
        textureView = null
        usbMonitor?.stop()
        unregisterBtReceiver()
        audioManager?.stopBluetoothSco()
        audioManager?.mode = AudioManager.MODE_NORMAL
        wakeLock?.let { if (it.isHeld) it.release() }
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_SERVICE_RUNNING, false).apply()
        stopForeground(true)
        stopSelf()
    }

    // ── Hidden overlay surface ────────────────────────────────────────────────

    /**
     * Creates a 1×1 [AspectRatioTextureView] and attaches it to the WindowManager.
     * This is required by libausbc — the camera library needs a live SurfaceTexture.
     * On [SecurityException] (overlay permission missing), the view is not attached;
     * the camera will still open but preview frames may not be rendered.
     */
    private fun attachHiddenSurface() {
        textureView = AspectRatioTextureView(this)

        val overlayType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY
        }

        val params = WindowManager.LayoutParams(
            1, 1,
            overlayType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        )

        try {
            windowManager?.addView(textureView, params)
        } catch (e: SecurityException) {
            broadcastStatus(this, "Overlay permission missing — preview surface not attached.")
            textureView = null
        }
    }

    // ── UVC camera ────────────────────────────────────────────────────────────

    /**
     * Builds and opens the UVC camera client requesting 4K resolution.
     * libausbc negotiates down to the highest resolution the camera supports.
     */
    private fun openUVCCamera() {
        val view = textureView

        val cameraRequest = CameraRequest.Builder()
            .setPreviewWidth(3840)
            .setPreviewHeight(2160)
            .setMinimumFps(30)
            .setMaximumFps(60)
            .setRawPreviewData(false)
            .create()

        cameraClient = CameraClient.newBuilder(this)
            .setEnableGLES(true)
            .setRawImage(false)
            .setCameraStrategy(CameraUVC(this))
            .setCameraRequest(cameraRequest)
            .setDefaultCamera(false)
            .build()

        cameraClient?.openCamera(view, object : ICameraStateCallBack {
            override fun onCameraState(
                self: CameraClient,
                code: ICameraStateCallBack.State,
                msg: String?
            ) {
                when (code) {
                    ICameraStateCallBack.State.OPENED -> {
                        val resolution = msg ?: "unknown resolution"
                        broadcastStatus(this@CameraService, "UVC camera connected at $resolution")
                        updateNotification("UVC connected")
                        VibrationHelper.vibrateUvcEvent(this@CameraService)
                    }
                    ICameraStateCallBack.State.CLOSED -> {
                        broadcastStatus(this@CameraService, "UVC camera disconnected")
                        updateNotification("UVC disconnected")
                        VibrationHelper.vibrateUvcEvent(this@CameraService)
                    }
                    ICameraStateCallBack.State.ERROR -> {
                        broadcastStatus(this@CameraService, "Camera error: $msg")
                        updateNotification("Camera error")
                        cameraClient?.closeCamera()
                        mainHandler.postDelayed({ openUVCCamera() }, 3_000L)
                    }
                }
            }
        })
    }

    // ── Photo capture ─────────────────────────────────────────────────────────

    /**
     * Captures a single JPEG photo from the UVC camera.
     * Triggers vibration on capture and again on successful upload.
     */
    private fun capturePhoto() {
        val client = cameraClient ?: run {
            broadcastStatus(this, "Cannot capture: camera not connected")
            return
        }

        val dir = getExternalFilesDir("OTGCam/Photos") ?: filesDir.also {
            File(it, "OTGCam/Photos").mkdirs()
        }
        dir.mkdirs()
        val fileName = "photo_${dateFormatMs.format(Date())}.jpg"
        val outputPath = File(dir, fileName).absolutePath

        client.captureImage(object : ICaptureCallBack {
            override fun onBegin() {
                broadcastStatus(this@CameraService, "Capturing photo…")
            }

            override fun onComplete(savedPath: String?) {
                val path = savedPath ?: run {
                    broadcastStatus(this@CameraService, "Capture failed: no path returned")
                    return
                }
                val file = File(path)
                lastCaptureTimestamp = dateFormatMs.format(Date())
                VibrationHelper.vibrateCaptureConfirm(this@CameraService)
                broadcastStatus(this@CameraService, "Photo captured: ${file.name}")
                serviceScope.launch { uploadPhoto(file) }
            }

            override fun onError(error: String?) {
                broadcastStatus(this@CameraService, "Capture failed: $error")
            }
        }, outputPath)
    }

    // ── Video capture ─────────────────────────────────────────────────────────

    /**
     * Records a video from the UVC camera for [durationSeconds] seconds.
     * Stops recording automatically via a main-thread [Handler] delay.
     */
    private fun captureVideo(durationSeconds: Int = 30) {
        if (isRecordingVideo) {
            broadcastStatus(this, "Already recording — tap again when done")
            return
        }
        val client = cameraClient ?: run {
            broadcastStatus(this, "Cannot record: camera not connected")
            return
        }

        val dir = getExternalFilesDir("OTGCam/Videos") ?: filesDir.also {
            File(it, "OTGCam/Videos").mkdirs()
        }
        dir.mkdirs()
        val fileName = "video_${dateFormat.format(Date())}.mp4"
        val outputPath = File(dir, fileName).absolutePath

        client.captureVideoStart(object : ICaptureCallBack {
            override fun onBegin() {
                isRecordingVideo = true
                VibrationHelper.vibrateCaptureConfirm(this@CameraService)
                broadcastStatus(this@CameraService, "Recording video for ${durationSeconds}s…")
                // Auto-stop after duration
                mainHandler.postDelayed({
                    cameraClient?.captureVideoStop()
                }, durationSeconds * 1_000L)
            }

            override fun onComplete(savedPath: String?) {
                isRecordingVideo = false
                val path = savedPath ?: run {
                    broadcastStatus(this@CameraService, "Video recording failed: no path returned")
                    return
                }
                val file = File(path)
                lastCaptureTimestamp = dateFormat.format(Date())
                broadcastStatus(this@CameraService, "Video recorded: ${file.name}")
                serviceScope.launch { uploadVideo(file) }
            }

            override fun onError(error: String?) {
                isRecordingVideo = false
                broadcastStatus(this@CameraService, "Video recording failed: $error")
            }
        }, outputPath)
    }

    // ── Uploads ───────────────────────────────────────────────────────────────

    /**
     * Uploads a photo file to Telegram.  On failure, queues for retry.
     * Must be called from a coroutine on [Dispatchers.IO].
     */
    private suspend fun uploadPhoto(file: File) {
        val uploader = telegramUploader ?: return
        try {
            when (val result = uploader.uploadPhoto(file)) {
                is UploadResult.Success -> {
                    lastUploadResult = "Uploaded ${result.fileName}"
                    VibrationHelper.vibrateUploadSuccess(this)
                    broadcastStatus(this, "Uploaded: ${file.name}")
                    drainRetryQueue()
                }
                is UploadResult.Failure -> {
                    lastUploadResult = "Upload failed: ${result.reason}"
                    broadcastStatus(this, "Upload failed, queued for retry: ${result.reason}")
                    uploadRetryQueue.add(file)
                }
            }
        } catch (e: Exception) {
            broadcastStatus(this, "Upload exception: ${e.message}")
            uploadRetryQueue.add(file)
        }
    }

    /**
     * Uploads a video file to Telegram.  On failure, queues for retry.
     * Must be called from a coroutine on [Dispatchers.IO].
     */
    private suspend fun uploadVideo(file: File) {
        val uploader = telegramUploader ?: return
        try {
            when (val result = uploader.uploadVideo(file)) {
                is UploadResult.Success -> {
                    lastUploadResult = "Uploaded ${result.fileName}"
                    VibrationHelper.vibrateUploadSuccess(this)
                    broadcastStatus(this, "Uploaded: ${file.name}")
                    drainRetryQueue()
                }
                is UploadResult.Failure -> {
                    lastUploadResult = "Upload failed: ${result.reason}"
                    broadcastStatus(this, "Upload failed, queued for retry: ${result.reason}")
                    uploadRetryQueue.add(file)
                }
            }
        } catch (e: Exception) {
            broadcastStatus(this, "Upload exception: ${e.message}")
            uploadRetryQueue.add(file)
        }
    }

    /**
     * Attempts to upload all files in [uploadRetryQueue] in order.
     * Stops on the first failure to avoid thrashing on a bad connection.
     * Must be called from a coroutine on [Dispatchers.IO].
     */
    private suspend fun drainRetryQueue() {
        val uploader = telegramUploader ?: return
        while (uploadRetryQueue.isNotEmpty()) {
            val file = uploadRetryQueue.peek() ?: break
            val isPhoto = file.extension.equals("jpg", ignoreCase = true) ||
                    file.extension.equals("jpeg", ignoreCase = true)
            val result = try {
                if (isPhoto) uploader.uploadPhoto(file) else uploader.uploadVideo(file)
            } catch (e: Exception) {
                UploadResult.Failure(e.message ?: "Exception", file)
            }
            when (result) {
                is UploadResult.Success -> {
                    uploadRetryQueue.poll()
                    broadcastStatus(this, "Retry upload succeeded: ${file.name}")
                }
                is UploadResult.Failure -> {
                    // Stop draining — will retry after next successful upload
                    return
                }
            }
        }
    }

    // ── Live call toggle ──────────────────────────────────────────────────────

    /**
     * Called by 3-tap on earpiece.  Starts a live call if idle, ends it if active.
     */
    private fun toggleLiveCall() {
        val rtc = webRtcManager ?: return
        val uploader = telegramUploader ?: return

        rtc.toggleLiveCall { offerJson ->
            serviceScope.launch {
                if (rtc.isCallActive) {
                    audioManager?.mode = AudioManager.MODE_IN_COMMUNICATION
                    uploader.sendSignal(
                        CallSignal(event = "live_start", sdp = offerJson)
                    )
                    broadcastStatus(this@CameraService, "Live call started — offer sent.")
                }
            }
        }

        if (!rtc.isCallActive) {
            audioManager?.mode = AudioManager.MODE_NORMAL
            serviceScope.launch {
                uploader.sendSignal(CallSignal(event = "live_end"))
            }
            broadcastStatus(this, "Live call ended.")
        }
    }

    // ── Bluetooth SCO ─────────────────────────────────────────────────────────

    private fun setupBluetoothSco() {
        bluetoothAdapter = BluetoothAdapter.getDefaultAdapter() ?: return
        registerReceiver(
            bluetoothScoReceiver,
            IntentFilter(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED)
        )
        bluetoothAdapter?.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile == BluetoothProfile.HEADSET) {
                    bluetoothHeadset = proxy as BluetoothHeadset
                }
            }
            override fun onServiceDisconnected(profile: Int) {
                bluetoothHeadset = null
            }
        }, BluetoothProfile.HEADSET)
    }

    private fun unregisterBtReceiver() {
        try { unregisterReceiver(bluetoothScoReceiver) } catch (e: IllegalArgumentException) { /* not registered */ }
        bluetoothHeadset?.let { bluetoothAdapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) }
        bluetoothHeadset = null
    }

    // ── Notification ──────────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIF_CHANNEL_ID,
                "OTGCam Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "UVC camera streaming service"
                setSound(null, null)
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(status: String): Notification {
        val captureIntent = PendingIntent.getService(
            this, 0,
            Intent(this, CameraService::class.java).apply { action = ACTION_CAPTURE_PHOTO },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, NOTIF_CHANNEL_ID)
            .setContentTitle("OTGCam Agent")
            .setContentText(status)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setOngoing(true)
            .setSilent(true)
            .addAction(android.R.drawable.ic_menu_camera, "Capture Photo", captureIntent)
            .build()
    }

    private fun updateNotification(status: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(status))
    }

    // ── Config loading ────────────────────────────────────────────────────────

    /**
     * Loads [AppConfig] from [EncryptedSharedPreferences].
     * Returns null if any required field is missing.
     */
    private fun loadConfig(): AppConfig? {
        return try {
            val masterKey = MasterKey.Builder(this)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            val prefs = EncryptedSharedPreferences.create(
                this,
                ENCRYPTED_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
            val token  = prefs.getString(KEY_BOT_TOKEN, null)
            val chatId = prefs.getString(KEY_CHAT_ID, null)
            val agentId = prefs.getString(KEY_AGENT_ID, null)
            if (token.isNullOrEmpty() || chatId.isNullOrEmpty() || agentId.isNullOrEmpty()) {
                null
            } else {
                AppConfig(botToken = token, chatId = chatId, agentId = agentId)
            }
        } catch (e: Exception) {
            null
        }
    }

    // ── Constants ─────────────────────────────────────────────────────────────

    companion object {
        const val ACTION_START             = "com.otgcam.agent.action.START"
        const val ACTION_STOP              = "com.otgcam.agent.action.STOP"
        const val ACTION_CAPTURE_PHOTO     = "com.otgcam.agent.action.CAPTURE_PHOTO"
        const val ACTION_CAPTURE_VIDEO     = "com.otgcam.agent.action.CAPTURE_VIDEO"
        const val ACTION_TOGGLE_LIVE_AUDIO = "com.otgcam.agent.action.TOGGLE_LIVE_AUDIO"

        private const val NOTIF_ID          = 1001
        private const val NOTIF_CHANNEL_ID  = "otgcam_channel"
        private const val WAKE_LOCK_TAG     = "OTGCam::ServiceWakeLock"
        private const val PREFS_NAME        = "otgcam_prefs"
        private const val ENCRYPTED_PREFS_NAME = "otgcam_secure_prefs"
        const val KEY_SERVICE_RUNNING       = "service_running"
        const val KEY_BOT_TOKEN             = "bot_token"
        const val KEY_CHAT_ID               = "chat_id"
        const val KEY_AGENT_ID              = "agent_id"
    }
}
