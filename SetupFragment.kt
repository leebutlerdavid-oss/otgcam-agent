package com.otgcam.agent

import android.Manifest
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.fragment.app.commit
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.otgcam.agent.ui.LogAdapter
import com.otgcam.agent.ui.SetupFragment

/**
 * Entry point for the OTGCam Agent.
 *
 * On first launch (setup not complete) the [fragment_container] FrameLayout is made
 * VISIBLE and [SetupFragment] is placed inside it, covering the main status UI.
 * After setup, [fragment_container] is GONE and the main UI is fully interactive.
 *
 * The main screen exposes:
 * - Live status card (camera state, last capture, last upload result)
 * - Scrollable log ([LogAdapter]), auto-scrolls to newest entry
 * - Start / Stop service buttons
 * - Clear Log button
 */
class MainActivity : AppCompatActivity() {

    // ── Views ─────────────────────────────────────────────────────────────────
    private lateinit var tvStatus: TextView
    private lateinit var tvCameraState: TextView
    private lateinit var tvLastCapture: TextView
    private lateinit var tvLastUpload: TextView
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button
    private lateinit var btnClearLog: Button
    private lateinit var rvLog: RecyclerView
    private lateinit var fragmentContainer: View
    private lateinit var mainContent: View
    private lateinit var logAdapter: LogAdapter

    // ── Local broadcast receivers ─────────────────────────────────────────────
    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val msg = intent.getStringExtra(EXTRA_MESSAGE) ?: return
            tvStatus.text = msg
        }
    }

    private val logReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val msg = intent.getStringExtra(EXTRA_MESSAGE) ?: return
            logAdapter.addEntry(msg)
            rvLog.scrollToPosition(logAdapter.itemCount - 1)
        }
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bindViews()

        val setupComplete = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(SetupFragment.KEY_SETUP_COMPLETE, false)

        if (!setupComplete) {
            showSetupOverlay()
        } else {
            hideSetupOverlay()
            requestAllPermissions()
            requestOverlayPermissionIfNeeded()
            registerMediaButton()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isSetupComplete()) return
        val lbm = LocalBroadcastManager.getInstance(this)
        lbm.registerReceiver(statusReceiver, IntentFilter(ACTION_STATUS_UPDATE))
        lbm.registerReceiver(logReceiver, IntentFilter(ACTION_LOG_UPDATE))
        syncServiceButtonState()
    }

    override fun onPause() {
        super.onPause()
        val lbm = LocalBroadcastManager.getInstance(this)
        lbm.unregisterReceiver(statusReceiver)
        lbm.unregisterReceiver(logReceiver)
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterMediaButton()
    }

    // ── Navigation ────────────────────────────────────────────────────────────

    /**
     * Called by [SetupFragment] after credentials are saved successfully.
     * Hides the setup overlay and transitions to the live main screen.
     */
    fun showMainScreen() {
        hideSetupOverlay()
        requestAllPermissions()
        requestOverlayPermissionIfNeeded()
        registerMediaButton()
        syncServiceButtonState()
    }

    private fun showSetupOverlay() {
        fragmentContainer.visibility = View.VISIBLE
        supportFragmentManager.commit {
            replace(R.id.fragment_container, SetupFragment())
        }
    }

    private fun hideSetupOverlay() {
        fragmentContainer.visibility = View.GONE
    }

    // ── View binding ──────────────────────────────────────────────────────────

    private fun bindViews() {
        mainContent       = findViewById(R.id.main_content)
        fragmentContainer = findViewById(R.id.fragment_container)
        tvStatus          = findViewById(R.id.tv_status)
        tvCameraState     = findViewById(R.id.tv_camera_state)
        tvLastCapture     = findViewById(R.id.tv_last_capture)
        tvLastUpload      = findViewById(R.id.tv_last_upload)
        btnStart          = findViewById(R.id.btn_start_service)
        btnStop           = findViewById(R.id.btn_stop_service)
        btnClearLog       = findViewById(R.id.btn_clear_log)
        rvLog             = findViewById(R.id.rv_log)

        logAdapter = LogAdapter()
        rvLog.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        rvLog.adapter = logAdapter

        btnStart.setOnClickListener    { startCameraService() }
        btnStop.setOnClickListener     { stopCameraService() }
        btnClearLog.setOnClickListener { logAdapter.clearAll() }
    }

    // ── Service control ───────────────────────────────────────────────────────

    private fun startCameraService() {
        ContextCompat.startForegroundService(
            this,
            Intent(this, CameraService::class.java).apply { action = CameraService.ACTION_START }
        )
        btnStart.isEnabled = false
        btnStop.isEnabled  = true
        saveServiceRunning(true)
    }

    private fun stopCameraService() {
        startService(
            Intent(this, CameraService::class.java).apply { action = CameraService.ACTION_STOP }
        )
        btnStart.isEnabled = true
        btnStop.isEnabled  = false
        saveServiceRunning(false)
    }

    private fun syncServiceButtonState() {
        val running = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(CameraService.KEY_SERVICE_RUNNING, false)
        btnStart.isEnabled = !running
        btnStop.isEnabled  = running
    }

    private fun saveServiceRunning(running: Boolean) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(CameraService.KEY_SERVICE_RUNNING, running).apply()
    }

    // ── Permissions ───────────────────────────────────────────────────────────

    private fun requestAllPermissions() {
        val required = mutableListOf(
            Manifest.permission.CAMERA,
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_EXTERNAL_STORAGE
        ).apply {
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
                add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
        }
        val missing = required.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), REQUEST_PERMISSIONS)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_PERMISSIONS) return
        val denied = permissions.indices
            .filter { grantResults[it] != PackageManager.PERMISSION_GRANTED }
            .map { permissions[it] }
        if (denied.isNotEmpty()) showPermissionDeniedDialog(denied)
    }

    private fun showPermissionDeniedDialog(denied: List<String>) {
        val names = denied.joinToString("\n• ", prefix = "• ") { friendlyPermName(it) }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.permissions_required_title))
            .setMessage(getString(R.string.permissions_required_message, names))
            .setCancelable(false)
            .setPositiveButton(getString(R.string.retry)) { _, _ -> requestAllPermissions() }
            .setNegativeButton(getString(R.string.open_settings)) { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                })
            }
            .show()
    }

    private fun friendlyPermName(p: String) = when (p) {
        Manifest.permission.CAMERA                 -> "Camera"
        Manifest.permission.RECORD_AUDIO           -> "Microphone"
        Manifest.permission.READ_EXTERNAL_STORAGE  -> "Storage (read)"
        Manifest.permission.WRITE_EXTERNAL_STORAGE -> "Storage (write)"
        else                                       -> p.substringAfterLast('.')
    }

    private fun requestOverlayPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle(getString(R.string.overlay_permission_title))
                .setMessage(getString(R.string.overlay_permission_message))
                .setCancelable(false)
                .setPositiveButton(getString(R.string.grant)) { _, _ ->
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                        data = Uri.fromParts("package", packageName, null)
                    })
                }
                .show()
        }
    }

    // ── Media button registration ─────────────────────────────────────────────

    @Suppress("DEPRECATION")
    private fun registerMediaButton() {
        (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .registerMediaButtonEventReceiver(
                android.content.ComponentName(this, HeadsetReceiver::class.java)
            )
    }

    @Suppress("DEPRECATION")
    private fun unregisterMediaButton() {
        (getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .unregisterMediaButtonEventReceiver(
                android.content.ComponentName(this, HeadsetReceiver::class.java)
            )
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private fun isSetupComplete() =
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(SetupFragment.KEY_SETUP_COMPLETE, false)

    companion object {
        private const val PREFS_NAME        = "otgcam_prefs"
        private const val REQUEST_PERMISSIONS = 100
    }
}
