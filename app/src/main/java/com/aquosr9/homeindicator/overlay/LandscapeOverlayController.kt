package com.aquosr9.homeindicator.overlay

import android.app.WallpaperManager
import android.content.ComponentCallbacks
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.WindowInsets
import android.view.WindowManager
import com.aquosr9.homeindicator.data.IndicatorStateStore
import com.aquosr9.homeindicator.util.DisplayAdapter

/**
 * 橫向專用懸浮橫條控制器（v2 即時背景透明自適應）：
 * 1. 手機直向時完全卸載 View 並暫停背景取樣（0 繪圖記憶體、0 取樣耗電）。
 * 2. 手機旋轉成橫向（含遊戲／影片強制橫向全螢幕）時即時顯示並啟用 8 段背景透明自適應。
 * 3. 尺寸與位置維持原本規格，不干擾螢幕方向，100% 不攔截觸控與手勢。
 */
class LandscapeOverlayController(
    context: Context,
    private val onLiveAdaptiveChanged: (Boolean) -> Unit
) {

    private val appContext = context.applicationContext
    private val displayManager = appContext.getSystemService(DisplayManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val overlayContext: Context = createOverlayWindowContext()
    private val windowManager: WindowManager =
        overlayContext.getSystemService(WindowManager::class.java)

    private var indicatorView: HomeIndicatorView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var backdropSampler: BackdropColorSampler? = null

    private var isMonitoring = false
    private var isViewAttached = false

    private val settleRecheckRunnable = Runnable {
        if (isMonitoring) {
            syncVisibilityAndAppearance()
        }
    }

    private val componentCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            if (isMonitoring) {
                syncVisibilityAndAppearance()
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onLowMemory() = Unit
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (!isMonitoring || displayId != Display.DEFAULT_DISPLAY) return
            syncVisibilityAndAppearance()
            if (DisplayAdapter.isRotationSettling(overlayContext)) {
                mainHandler.removeCallbacks(settleRecheckRunnable)
                mainHandler.postDelayed(settleRecheckRunnable, 80L)
            }
        }
    }

    private val wallpaperColorsListener =
        WallpaperManager.OnColorsChangedListener { _, _ ->
            if (isMonitoring && isViewAttached && backdropSampler == null) {
                updateFallbackAppearance(animate = true)
            }
        }

    fun attachMediaProjection(mediaProjection: MediaProjection) {
        backdropSampler?.release()
        backdropSampler = BackdropColorSampler(
            mediaProjection = mediaProjection,
            onColorsSampled = { segmentColors ->
                if (isMonitoring && isViewAttached) {
                    indicatorView?.updateFromBackdropColors(segmentColors)
                }
            },
            onProjectionStopped = {
                backdropSampler = null
                IndicatorStateStore.setLiveAdaptive(appContext, false)
                onLiveAdaptiveChanged(false)
                if (isMonitoring && isViewAttached) {
                    updateFallbackAppearance(animate = true)
                }
            }
        )
        IndicatorStateStore.setLiveAdaptive(appContext, true)
        onLiveAdaptiveChanged(true)

        if (isMonitoring) {
            syncVisibilityAndAppearance()
        }
    }

    fun hasLiveBackdropSampler(): Boolean = backdropSampler != null

    fun startMonitoring() {
        if (isMonitoring) {
            syncVisibilityAndAppearance()
            return
        }
        if (!Settings.canDrawOverlays(appContext)) return

        isMonitoring = true
        overlayContext.registerComponentCallbacks(componentCallbacks)
        displayManager?.registerDisplayListener(displayListener, mainHandler)
        try {
            WallpaperManager.getInstance(appContext)
                .addOnColorsChangedListener(wallpaperColorsListener, mainHandler)
        } catch (_: Exception) {
        }

        syncVisibilityAndAppearance()
    }

    fun stopMonitoring() {
        mainHandler.removeCallbacks(settleRecheckRunnable)
        if (isMonitoring) {
            isMonitoring = false
            try {
                overlayContext.unregisterComponentCallbacks(componentCallbacks)
            } catch (_: Exception) {
            }
            try {
                displayManager?.unregisterDisplayListener(displayListener)
            } catch (_: Exception) {
            }
            try {
                WallpaperManager.getInstance(appContext)
                    .removeOnColorsChangedListener(wallpaperColorsListener)
            } catch (_: Exception) {
            }
        }
        backdropSampler?.release()
        backdropSampler = null
        IndicatorStateStore.setLiveAdaptive(appContext, false)
        detachView()
    }

    private fun syncVisibilityAndAppearance() {
        if (!isMonitoring || !Settings.canDrawOverlays(appContext)) {
            backdropSampler?.pauseCapture()
            detachView()
            return
        }

        val isLandscape = DisplayAdapter.isLandscapeNow(overlayContext)
        if (isLandscape) {
            attachOrUpdateView()
        } else {
            // 直向螢幕：完全移除懸浮視窗並暫停背景取樣
            backdropSampler?.pauseCapture()
            detachView()
        }
    }

    private fun attachOrUpdateView() {
        val geometry = DisplayAdapter.computeLandscapeGeometry(overlayContext)
        val safeAlpha = DisplayAdapter.getSafePassThroughAlpha(appContext)
        val screenMetrics = DisplayAdapter.getScreenMetrics(overlayContext)

        if (!isViewAttached || indicatorView == null || layoutParams == null) {
            val view = HomeIndicatorView(overlayContext).apply {
                setWindowAlpha(safeAlpha)
                updateFallbackDarkMode(
                    isDarkBackground = DisplayAdapter.isDarkBackgroundFallback(overlayContext),
                    animate = false
                )
            }
            val params = buildLayoutParams(geometry, safeAlpha)
            try {
                windowManager.addView(view, params)
                indicatorView = view
                layoutParams = params
                isViewAttached = true
            } catch (_: Exception) {
                indicatorView = null
                layoutParams = null
                isViewAttached = false
                return
            }
        } else {
            val view = indicatorView ?: return
            val params = layoutParams ?: return
            view.setWindowAlpha(safeAlpha)

            val layoutChanged =
                params.width != geometry.widthPx ||
                    params.height != geometry.heightPx ||
                    params.y != geometry.bottomMarginPx ||
                    params.alpha != safeAlpha

            if (layoutChanged) {
                params.width = geometry.widthPx
                params.height = geometry.heightPx
                params.y = geometry.bottomMarginPx
                params.alpha = safeAlpha
                try {
                    windowManager.updateViewLayout(view, params)
                } catch (_: Exception) {
                    detachView()
                    attachOrUpdateView()
                    return
                }
            }
        }

        val sampler = backdropSampler
        if (sampler != null) {
            sampler.updateLandscapeCapture(screenMetrics, geometry)
        } else {
            updateFallbackAppearance(animate = true)
        }
    }

    private fun updateFallbackAppearance(animate: Boolean) {
        val isDark = DisplayAdapter.isDarkBackgroundFallback(overlayContext)
        indicatorView?.updateFallbackDarkMode(isDarkBackground = isDark, animate = animate)
    }

    private fun detachView() {
        if (!isViewAttached && indicatorView == null) return
        try {
            indicatorView?.let { windowManager.removeViewImmediate(it) }
        } catch (_: Exception) {
        } finally {
            indicatorView = null
            layoutParams = null
            isViewAttached = false
        }
    }

    private fun buildLayoutParams(
        geometry: DisplayAdapter.PillGeometry,
        safeAlpha: Float
    ): WindowManager.LayoutParams {
        return WindowManager.LayoutParams().apply {
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            format = PixelFormat.TRANSLUCENT
            flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            width = geometry.widthPx
            height = geometry.heightPx
            x = 0
            y = geometry.bottomMarginPx
            alpha = safeAlpha
            title = "AquosR9HomeIndicator"

            // 絕不強制或干擾其他 App 的螢幕方向
            screenOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

            // 完整相容遊戲、影片與全螢幕挖孔顯示區域
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
            fitInsetsSides = WindowInsets.Side.all()
            isFitInsetsIgnoringVisibility = true
        }
    }

    private fun createOverlayWindowContext(): Context {
        val defaultDisplay = DisplayAdapter.getDefaultDisplay(appContext)
        return if (defaultDisplay != null) {
            appContext.createWindowContext(
                defaultDisplay,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                null
            )
        } else {
            appContext
        }
    }
}
