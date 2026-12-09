package com.aquosr9.homeindicator.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.os.IBinder
import android.provider.Settings
import com.aquosr9.homeindicator.R
import com.aquosr9.homeindicator.data.IndicatorStateStore
import com.aquosr9.homeindicator.overlay.LandscapeOverlayController
import com.aquosr9.homeindicator.ui.MainActivity

/**
 * 超輕量前景服務（相容 Android 14 / 15 / 16）：
 * - 一般啟動時以 specialUse 執行；獲得螢幕取色授權後升級為 specialUse|mediaProjection
 * - 僅於橫向時掛載懸浮條與背景取樣，直向時 0 繪圖記憶體與 0 取樣耗電
 */
class HomeIndicatorService : Service() {

    private lateinit var controller: LandscapeOverlayController

    override fun onCreate() {
        super.onCreate()
        controller = LandscapeOverlayController(
            context = this,
            onLiveAdaptiveChanged = { live ->
                updateNotification(live)
                sendBroadcast(Intent(ACTION_STATE_CHANGED).setPackage(packageName))
            }
        )
        ensureNotificationChannel()
        startForeground(
            NOTIFICATION_ID,
            buildNotification(isLiveAdaptive = false),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP || !Settings.canDrawOverlays(this)) {
            controller.stopMonitoring()
            IndicatorStateStore.setLiveAdaptive(this, false)
            stopSelf()
            return START_NOT_STICKY
        }

        if (intent?.action == ACTION_START_WITH_PROJECTION) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            val resultData = intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            if (resultCode == Activity.RESULT_OK && resultData != null) {
                attachProjectionSafely(resultCode, resultData)
            }
        }

        controller.startMonitoring()
        return START_STICKY
    }

    private fun attachProjectionSafely(resultCode: Int, resultData: Intent) {
        try {
            // Android 14+ 必須在呼叫 getMediaProjection() 前將前景服務型別包含 mediaProjection
            startForeground(
                NOTIFICATION_ID,
                buildNotification(isLiveAdaptive = true),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
            val projectionManager = getSystemService(MediaProjectionManager::class.java)
            val projection = projectionManager?.getMediaProjection(resultCode, resultData)
            if (projection != null) {
                controller.attachMediaProjection(projection)
            } else {
                downgradeToSpecialUseOnly()
            }
        } catch (_: Exception) {
            downgradeToSpecialUseOnly()
        }
    }

    private fun downgradeToSpecialUseOnly() {
        IndicatorStateStore.setLiveAdaptive(this, false)
        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(isLiveAdaptive = false),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        controller.stopMonitoring()
        IndicatorStateStore.setLiveAdaptive(this, false)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun updateNotification(isLiveAdaptive: Boolean) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(isLiveAdaptive))
    }

    private fun buildNotification(isLiveAdaptive: Boolean): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val textRes = if (isLiveAdaptive) {
            R.string.notification_text_live
        } else {
            R.string.notification_text
        }

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_pill)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(textRes))
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "aquos_r9_home_indicator_channel"
        private const val NOTIFICATION_ID = 9001

        private const val ACTION_START = "com.aquosr9.homeindicator.action.START"
        private const val ACTION_START_WITH_PROJECTION =
            "com.aquosr9.homeindicator.action.START_WITH_PROJECTION"
        private const val ACTION_STOP = "com.aquosr9.homeindicator.action.STOP"
        const val ACTION_STATE_CHANGED = "com.aquosr9.homeindicator.action.STATE_CHANGED"

        private const val EXTRA_RESULT_CODE = "extra_result_code"
        private const val EXTRA_RESULT_DATA = "extra_result_data"

        fun start(context: Context) {
            val appCtx = context.applicationContext
            if (!Settings.canDrawOverlays(appCtx)) return
            val intent = Intent(appCtx, HomeIndicatorService::class.java).setAction(ACTION_START)
            try {
                appCtx.startForegroundService(intent)
            } catch (_: Exception) {
            }
        }

        fun startWithProjection(context: Context, resultCode: Int, resultData: Intent) {
            val appCtx = context.applicationContext
            if (!Settings.canDrawOverlays(appCtx)) return
            val intent = Intent(appCtx, HomeIndicatorService::class.java)
                .setAction(ACTION_START_WITH_PROJECTION)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, resultData)
            try {
                appCtx.startForegroundService(intent)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            val appCtx = context.applicationContext
            appCtx.stopService(Intent(appCtx, HomeIndicatorService::class.java))
        }
    }
}
