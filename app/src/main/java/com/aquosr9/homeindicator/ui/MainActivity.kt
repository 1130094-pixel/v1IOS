package com.aquosr9.homeindicator.ui

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import com.aquosr9.homeindicator.R
import com.aquosr9.homeindicator.data.IndicatorStateStore
import com.aquosr9.homeindicator.service.HomeIndicatorService
import kotlin.math.roundToInt

/**
 * 極簡原生控制介面（零第三方框架依賴）：
 * 點擊「啟動」時依序檢查懸浮權限與即時背景取色授權，達成與正版 iOS 一致的隨背景透明變化效果。
 */
class MainActivity : Activity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnStart: Button
    private lateinit var btnStop: Button

    private var pendingStartAfterOverlayPermission = false

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshState()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.setDecorFitsSystemWindows(false)
        setContentView(R.layout.activity_main)

        applySystemBarInsets(findViewById(R.id.rootContainer))

        tvStatus = findViewById(R.id.tvStatus)
        btnStart = findViewById(R.id.btnStart)
        btnStop = findViewById(R.id.btnStop)

        btnStart.setOnClickListener { handleStartClick() }
        btnStop.setOnClickListener { handleStopClick() }

        refreshState()
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(
            stateReceiver,
            IntentFilter(HomeIndicatorService.ACTION_STATE_CHANGED),
            Context.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        try {
            unregisterReceiver(stateReceiver)
        } catch (_: Exception) {
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        val hasOverlay = Settings.canDrawOverlays(this)

        if (pendingStartAfterOverlayPermission) {
            pendingStartAfterOverlayPermission = false
            if (hasOverlay) {
                requestBackdropProjectionPermission()
            } else {
                Toast.makeText(this, R.string.msg_permission_needed, Toast.LENGTH_SHORT).show()
            }
        } else if (IndicatorStateStore.isEnabled(this)) {
            if (!hasOverlay) {
                IndicatorStateStore.setEnabled(this, false)
                IndicatorStateStore.setLiveAdaptive(this, false)
                HomeIndicatorService.stop(this)
            }
        }

        refreshState()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MEDIA_PROJECTION) {
            if (!Settings.canDrawOverlays(this)) {
                refreshState()
                return
            }

            IndicatorStateStore.setEnabled(this, true)
            requestNotificationPermissionIfNeeded()

            if (resultCode == RESULT_OK && data != null) {
                HomeIndicatorService.startWithProjection(this, resultCode, data)
            } else {
                IndicatorStateStore.setLiveAdaptive(this, false)
                HomeIndicatorService.start(this)
                Toast.makeText(this, R.string.msg_fallback_mode_hint, Toast.LENGTH_SHORT).show()
            }
            refreshState()
        }
    }

    private fun handleStartClick() {
        if (!Settings.canDrawOverlays(this)) {
            pendingStartAfterOverlayPermission = true
            Toast.makeText(this, R.string.msg_grant_overlay_hint, Toast.LENGTH_SHORT).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }
        requestBackdropProjectionPermission()
    }

    @Suppress("DEPRECATION")
    private fun requestBackdropProjectionPermission() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
            IndicatorStateStore.setEnabled(this, true)
            HomeIndicatorService.start(this)
            requestNotificationPermissionIfNeeded()
            refreshState()
            return
        }

        // Android 14+ 直接指定預設全螢幕取樣設定，避免跳出「單一應用程式」選項造成混淆
        val captureIntent = manager.createScreenCaptureIntent(
            MediaProjectionConfig.createConfigForDefaultDisplay()
        )
        startActivityForResult(captureIntent, REQ_MEDIA_PROJECTION)
    }

    private fun handleStopClick() {
        pendingStartAfterOverlayPermission = false
        IndicatorStateStore.setEnabled(this, false)
        IndicatorStateStore.setLiveAdaptive(this, false)
        HomeIndicatorService.stop(this)
        refreshState()
    }

    private fun refreshState() {
        val isActive = IndicatorStateStore.isEnabled(this) && Settings.canDrawOverlays(this)
        val isLive = isActive && IndicatorStateStore.isLiveAdaptive(this)
        tvStatus.text = getString(
            when {
                isLive -> R.string.status_started_live
                isActive -> R.string.status_started_fallback
                else -> R.string.status_stopped
            }
        )
        // 若目前為一般模式，仍允許再按一次「啟動」來開啟即時背景取色
        btnStart.isEnabled = !isLive
        btnStop.isEnabled = isActive
    }

    private fun applySystemBarInsets(view: View) {
        val pad = (24 * resources.displayMetrics.density).roundToInt()
        view.setOnApplyWindowInsetsListener { target, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            target.setPadding(
                bars.left + pad,
                bars.top + pad,
                bars.right + pad,
                bars.bottom + pad
            )
            insets
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
        }
    }

    companion object {
        private const val REQ_NOTIFICATIONS = 1001
        private const val REQ_MEDIA_PROJECTION = 1002
    }
}
