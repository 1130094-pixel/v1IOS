package com.aquosr9.homeindicator.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.roundToInt

/**
 * 純視覺 iOS Home Indicator 橫向圓角長條（正版半透明背景自適應版）：
 * - 維持原本的橫向尺寸與全圓角膠囊外型
 * - 透過 8 段橫向 LinearGradient 模擬 iOS Vibrancy 半透明混色，讓底層背景自然透出
 * - 自動補償 WindowManager.LayoutParams.alpha（0.80f），在確保 100% 觸控穿透同時精準還原透明度
 */
class HomeIndicatorView(context: Context) : View(context) {

    companion object {
        const val SEGMENT_COUNT = 8
        private const val COLOR_ANIM_DURATION_MS = 200L
    }

    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isDither = true
    }

    private val pillRect = RectF()
    private var windowAlphaCompensation = 0.80f

    private val currentColors = IntArray(SEGMENT_COUNT)
    private val startColors = IntArray(SEGMENT_COUNT)
    private val targetColors = IntArray(SEGMENT_COUNT)
    private val nextColorsScratch = IntArray(SEGMENT_COUNT)

    private var colorAnimator: ValueAnimator? = null

    init {
        setBackgroundColor(Color.TRANSPARENT)
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        applyFallbackImmediately(isDarkBackground = true)
    }

    fun setWindowAlpha(windowAlpha: Float) {
        windowAlphaCompensation = windowAlpha.coerceIn(0.35f, 1.0f)
    }

    /**
     * 傳入導覽列正下方 8 個橫向區段的背景平均 RGB，
     * 依實測正版半透明曲線計算各段目標 ARGB 並平滑過渡。
     */
    fun updateFromBackdropColors(backdropSegmentColors: IntArray) {
        if (backdropSegmentColors.isEmpty()) return

        var changed = false
        for (i in 0 until SEGMENT_COUNT) {
            val mappedIdx = ((i.toFloat() / SEGMENT_COUNT) * backdropSegmentColors.size)
                .toInt()
                .coerceIn(0, backdropSegmentColors.lastIndex)
            val computed = computeGenuineTranslucentColor(backdropSegmentColors[mappedIdx])
            nextColorsScratch[i] = computed
            if (computed != targetColors[i]) {
                changed = true
            }
        }
        if (!changed) return

        animateToColors(nextColorsScratch)
    }

    /**
     * 未啟用即時螢幕取色時的降級模式：同樣呈現柔和半透明 iOS 質感，避免不自然的死白或死灰。
     */
    fun updateFallbackDarkMode(isDarkBackground: Boolean, animate: Boolean = true) {
        val fallbackColor = computeFallbackTranslucentColor(isDarkBackground)
        for (i in 0 until SEGMENT_COUNT) {
            nextColorsScratch[i] = fallbackColor
        }
        if (!animate) {
            applyUniformColorsImmediately(fallbackColor)
        } else {
            var changed = false
            for (i in 0 until SEGMENT_COUNT) {
                if (targetColors[i] != fallbackColor) {
                    changed = true
                    break
                }
            }
            if (changed) {
                animateToColors(nextColorsScratch)
            }
        }
    }

    private fun applyFallbackImmediately(isDarkBackground: Boolean) {
        applyUniformColorsImmediately(computeFallbackTranslucentColor(isDarkBackground))
    }

    private fun applyUniformColorsImmediately(color: Int) {
        colorAnimator?.cancel()
        for (i in 0 until SEGMENT_COUNT) {
            currentColors[i] = color
            startColors[i] = color
            targetColors[i] = color
        }
        updateShader()
        invalidate()
    }

    private fun animateToColors(nextTargets: IntArray) {
        System.arraycopy(currentColors, 0, startColors, 0, SEGMENT_COUNT)
        System.arraycopy(nextTargets, 0, targetColors, 0, SEGMENT_COUNT)

        colorAnimator?.cancel()
        colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = COLOR_ANIM_DURATION_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                for (i in 0 until SEGMENT_COUNT) {
                    currentColors[i] = blendArgb(startColors[i], targetColors[i], t)
                }
                updateShader()
                invalidate()
            }
            start()
        }
    }

    /**
     * 依據正版 iOS Home Indicator 實測的半透明自適應曲線計算前景 ARGB：
     * - 純黑背景 (L = 0.00)     -> 視覺透明度 ~0.46 的柔白（自然透氣，不刺眼）
     * - 深色背景 (L ≈ 0.28)     -> 視覺透明度 ~0.28 的半透明白（底層深藍等色彩清晰透出）
     * - 中等亮度 (L ≈ 0.50–0.65)-> 視覺透明度 ~0.14–0.18 的微透明柔白（柔和貼合畫面）
     * - 亮白背景 (L >= 0.68)    -> 切換為視覺透明度 ~0.13–0.24 的半透明深灰（純白上呈淡雅灰條）
     */
    private fun computeGenuineTranslucentColor(bgColor: Int): Int {
        val r = Color.red(bgColor) / 255f
        val g = Color.green(bgColor) / 255f
        val b = Color.blue(bgColor) / 255f
        val luma = 0.299f * r + 0.587f * g + 0.114f * b

        return if (luma < 0.68f) {
            // 深色至中亮度背景：半透明白疊加，越暗透明度越實、越亮越輕柔
            val t = (luma / 0.68f).coerceIn(0f, 1f)
            val visualAlpha = when {
                luma < 0.25f -> {
                    // 0.00 -> 0.46, 0.25 -> 0.30
                    0.46f - (luma / 0.25f) * 0.16f
                }
                else -> {
                    // 0.25 -> 0.30, 0.68 -> 0.13
                    val midT = ((luma - 0.25f) / 0.43f).coerceIn(0f, 1f)
                    0.30f - midT * 0.17f
                }
            }
            val compensatedAlpha = toCompensatedAlphaByte(visualAlpha)
            Color.argb(compensatedAlpha, 255, 255, 255)
        } else {
            // 亮色至純白背景：半透明深灰疊加，越接近純白對比越清晰
            val lightT = ((luma - 0.68f) / 0.32f).coerceIn(0f, 1f)
            val visualAlpha = 0.12f + lightT * 0.12f // 0.12 -> 0.24
            val compensatedAlpha = toCompensatedAlphaByte(visualAlpha)
            Color.argb(compensatedAlpha, 28, 28, 32)
        }
    }

    private fun computeFallbackTranslucentColor(isDarkBackground: Boolean): Int {
        return if (isDarkBackground) {
            Color.argb(toCompensatedAlphaByte(0.36f), 255, 255, 255)
        } else {
            Color.argb(toCompensatedAlphaByte(0.22f), 28, 28, 32)
        }
    }

    private fun toCompensatedAlphaByte(desiredVisualAlpha: Float): Int {
        val raw = (desiredVisualAlpha / windowAlphaCompensation).coerceIn(0.08f, 1.0f)
        return (raw * 255f).roundToInt().coerceIn(20, 255)
    }

    private fun updateShader() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        pillPaint.shader = LinearGradient(
            0f,
            h * 0.5f,
            w,
            h * 0.5f,
            currentColors.copyOf(),
            null,
            Shader.TileMode.CLAMP
        )
    }

    private fun blendArgb(from: Int, to: Int, ratio: Float): Int {
        val inv = 1f - ratio
        val a = (Color.alpha(from) * inv + Color.alpha(to) * ratio).roundToInt()
        val r = (Color.red(from) * inv + Color.red(to) * ratio).roundToInt()
        val g = (Color.green(from) * inv + Color.green(to) * ratio).roundToInt()
        val b = (Color.blue(from) * inv + Color.blue(to) * ratio).roundToInt()
        return Color.argb(a, r, g, b)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        pillRect.set(0f, 0f, w.toFloat(), h.toFloat())
        updateShader()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = h * 0.5f
        pillRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(pillRect, radius, radius, pillPaint)
    }

    override fun onDetachedFromWindow() {
        colorAnimator?.cancel()
        colorAnimator = null
        super.onDetachedFromWindow()
    }
}
