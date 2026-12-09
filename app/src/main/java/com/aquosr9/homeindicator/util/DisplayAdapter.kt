package com.aquosr9.homeindicator.util

import android.app.WallpaperColors
import android.app.WallpaperManager
import android.content.Context
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * SHARP AQUOS R9 專屬自動螢幕適配工具（支援 Android 14 / 15 / 16）：
 * - 維持原本的橫向尺寸比例與位置（寬度 24.53%、172–240dp、粗細 5.0dp、底部間距 8.0dp）
 * - 自動偵測當前螢幕方向（精準相容遊戲、影片與全螢幕橫向 App）
 * - 動態遵守 Android 14–16 觸控穿透安全透明度規範
 */
object DisplayAdapter {

    /**
     * 維持原本橫向 Home Indicator 比例（209pt / 852pt ≈ 24.53%）
     */
    private const val IPHONE_LANDSCAPE_WIDTH_RATIO = 0.2453f
    private const val MIN_LANDSCAPE_LENGTH_DP = 172.0f
    private const val MAX_LANDSCAPE_LENGTH_DP = 240.0f
    private const val IPHONE_THICKNESS_DP = 5.0f
    private const val IPHONE_BOTTOM_MARGIN_DP = 8.0f

    data class PillGeometry(
        val widthPx: Int,
        val heightPx: Int,
        val bottomMarginPx: Int
    )

    data class ScreenMetrics(
        val widthPx: Int,
        val heightPx: Int,
        val densityDpi: Int
    )

    fun getDefaultDisplay(context: Context): Display? {
        val displayManager = context.getSystemService(DisplayManager::class.java)
        return displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
    }

    fun getScreenMetrics(overlayContext: Context): ScreenMetrics {
        val windowManager = overlayContext.getSystemService(WindowManager::class.java)
        val bounds = windowManager.maximumWindowMetrics.bounds
        val dpi = overlayContext.resources.displayMetrics.densityDpi.coerceAtLeast(160)
        return ScreenMetrics(
            widthPx = bounds.width().coerceAtLeast(1),
            heightPx = bounds.height().coerceAtLeast(1),
            densityDpi = dpi
        )
    }

    /**
     * 判斷目前是否處於橫向螢幕。
     * 同時檢查 WindowMetrics 實際寬高與 Display 旋轉角度，確保遊戲／影片強制橫向時也能即時辨識。
     */
    fun isLandscapeNow(overlayContext: Context): Boolean {
        val windowManager = overlayContext.getSystemService(WindowManager::class.java)
        val bounds = windowManager.maximumWindowMetrics.bounds
        if (bounds.width() != bounds.height()) {
            return bounds.width() > bounds.height()
        }

        val rotation = getDefaultDisplay(overlayContext)?.rotation ?: Surface.ROTATION_0
        return rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
    }

    /**
     * 判斷 Display 旋轉角度與 WindowMetrics 邊界是否正處於旋轉過渡瞬間。
     */
    fun isRotationSettling(overlayContext: Context): Boolean {
        val windowManager = overlayContext.getSystemService(WindowManager::class.java)
        val bounds = windowManager.maximumWindowMetrics.bounds
        val rotation = getDefaultDisplay(overlayContext)?.rotation ?: return false
        val rotationSaysLandscape =
            rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270
        val boundsSaysLandscape = bounds.width() > bounds.height()
        return rotationSaysLandscape != boundsSaysLandscape
    }

    /**
     * 依原本的橫向比例與螢幕密度計算橫條尺寸與底部間距。
     */
    fun computeLandscapeGeometry(overlayContext: Context): PillGeometry {
        val windowManager = overlayContext.getSystemService(WindowManager::class.java)
        val bounds = windowManager.maximumWindowMetrics.bounds
        val landscapeWidthPx = max(bounds.width(), bounds.height())
        val density = overlayContext.resources.displayMetrics.density.coerceAtLeast(1.0f)

        val proportionalWidthPx = (landscapeWidthPx * IPHONE_LANDSCAPE_WIDTH_RATIO).roundToInt()
        val minWidthPx = (MIN_LANDSCAPE_LENGTH_DP * density).roundToInt()
        val maxWidthPx = (MAX_LANDSCAPE_LENGTH_DP * density).roundToInt()
        val widthPx = proportionalWidthPx.coerceIn(minWidthPx, maxWidthPx)

        val heightPx = (IPHONE_THICKNESS_DP * density).roundToInt().coerceAtLeast(4)
        val bottomMarginPx = (IPHONE_BOTTOM_MARGIN_DP * density).roundToInt().coerceAtLeast(6)

        return PillGeometry(
            widthPx = widthPx,
            heightPx = heightPx,
            bottomMarginPx = bottomMarginPx
        )
    }

    /**
     * 降級模式（未授權即時螢幕取色時）：依系統深淺色主題與桌布明暗判斷是否為深色背景。
     */
    fun isDarkBackgroundFallback(context: Context): Boolean {
        val nightMode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        return when (nightMode) {
            Configuration.UI_MODE_NIGHT_YES -> true
            Configuration.UI_MODE_NIGHT_NO -> false
            else -> isDarkFromWallpaper(context)
        }
    }

    private fun isDarkFromWallpaper(context: Context): Boolean {
        return try {
            val colors = WallpaperManager.getInstance(context)
                .getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
            val hints = colors?.colorHints ?: 0
            val supportsDarkText = (hints and WallpaperColors.HINT_SUPPORTS_DARK_TEXT) != 0
            !supportsDarkText
        } catch (_: Exception) {
            true
        }
    }

    /**
     * Android 14 / 15 / 16 觸控穿透安全透明度上限（Untrusted Touch Events）：
     * 當 FLAG_NOT_TOUCHABLE 懸浮視窗 alpha <= maximumObscuringOpacityForTouch（預設 0.80f），
     * 系統會 100% 放行底層所有觸控、返回與最近使用程式手勢。
     */
    fun getSafePassThroughAlpha(context: Context): Float {
        return try {
            val inputManager = context.getSystemService(InputManager::class.java)
            inputManager?.maximumObscuringOpacityForTouch?.coerceIn(0.5f, 0.85f) ?: 0.80f
        } catch (_: Exception) {
            0.80f
        }
    }
}
