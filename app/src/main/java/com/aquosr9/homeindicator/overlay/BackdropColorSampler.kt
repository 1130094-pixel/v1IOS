package com.aquosr9.homeindicator.overlay

import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import com.aquosr9.homeindicator.util.DisplayAdapter
import kotlin.math.max
import kotlin.math.min

/**
 * 低耗電即時背景亮度取樣器（Android 14 / 15 / 16 相容）：
 * - 縮小至 1/4 解析度擷取，記憶體與 CPU 負擔極低
 * - 僅在橫向螢幕時啟用取樣；轉回直向時自動 detach Surface，取樣耗電為 0
 * - 專門取樣導覽列「緊鄰上方與下方」的背景列，完全避開導覽列自身像素，避免閃爍與自我干擾
 */
class BackdropColorSampler(
    private val mediaProjection: MediaProjection,
    private val onColorsSampled: (IntArray) -> Unit,
    private val onProjectionStopped: () -> Unit
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val workerThread = HandlerThread("BackdropSamplerThread").apply { start() }
    private val workerHandler = Handler(workerThread.looper)

    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null

    @Volatile
    private var isReleased = false

    @Volatile
    private var isPaused = true

    @Volatile
    private var lastSampleTimeMs = 0L

    @Volatile
    private var currentGeometry: DisplayAdapter.PillGeometry? = null

    private var activeCapW = 0
    private var activeCapH = 0

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (!isReleased) {
                releaseInternal(stopProjection = false)
                mainHandler.post { onProjectionStopped() }
            }
        }
    }

    init {
        // Android 14+ 規定在建立 VirtualDisplay 前必須先註冊 MediaProjection.Callback
        mediaProjection.registerCallback(projectionCallback, workerHandler)
    }

    fun updateLandscapeCapture(
        metrics: DisplayAdapter.ScreenMetrics,
        geometry: DisplayAdapter.PillGeometry
    ) {
        if (isReleased) return
        currentGeometry = geometry

        val capW = max(16, metrics.widthPx / SCALE_FACTOR)
        val capH = max(16, metrics.heightPx / SCALE_FACTOR)
        val scaledDpi = max(80, metrics.densityDpi / SCALE_FACTOR)

        workerHandler.post {
            if (isReleased) return@post
            isPaused = false

            val sizeChanged = (capW != activeCapW || capH != activeCapH)
            if (imageReader == null || sizeChanged) {
                virtualDisplay?.setSurface(null)
                imageReader?.close()
                imageReader = createImageReader(capW, capH)
                activeCapW = capW
                activeCapH = capH
            }

            val surface = imageReader?.surface ?: return@post
            val existingDisplay = virtualDisplay
            if (existingDisplay == null) {
                try {
                    virtualDisplay = mediaProjection.createVirtualDisplay(
                        "AquosR9BackdropSampler",
                        capW,
                        capH,
                        scaledDpi,
                        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                        surface,
                        null,
                        workerHandler
                    )
                } catch (_: Exception) {
                    releaseInternal(stopProjection = true)
                    mainHandler.post { onProjectionStopped() }
                }
            } else {
                try {
                    if (sizeChanged) {
                        existingDisplay.resize(capW, capH, scaledDpi)
                    }
                    existingDisplay.setSurface(surface)
                } catch (_: Exception) {
                    releaseInternal(stopProjection = true)
                    mainHandler.post { onProjectionStopped() }
                }
            }
        }
    }

    /**
     * 直向隱藏導覽列時暫停 Surface 輸出，不消耗背景繪圖與取樣資源，同時保留 MediaProjection 權限。
     */
    fun pauseCapture() {
        if (isReleased) return
        workerHandler.post {
            if (isReleased) return@post
            isPaused = true
            try {
                virtualDisplay?.setSurface(null)
            } catch (_: Exception) {
            }
            imageReader?.close()
            imageReader = null
        }
    }

    fun release() {
        releaseInternal(stopProjection = true)
    }

    private fun releaseInternal(stopProjection: Boolean) {
        if (isReleased) return
        isReleased = true
        isPaused = true

        workerHandler.post {
            try {
                virtualDisplay?.setSurface(null)
                virtualDisplay?.release()
            } catch (_: Exception) {
            } finally {
                virtualDisplay = null
            }

            try {
                imageReader?.close()
            } catch (_: Exception) {
            } finally {
                imageReader = null
            }

            try {
                mediaProjection.unregisterCallback(projectionCallback)
            } catch (_: Exception) {
            }

            if (stopProjection) {
                try {
                    mediaProjection.stop()
                } catch (_: Exception) {
                }
            }

            workerThread.quitSafely()
        }
    }

    private fun createImageReader(capW: Int, capH: Int): ImageReader {
        return ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2).apply {
            setOnImageAvailableListener({ reader ->
                val image = try {
                    reader.acquireLatestImage()
                } catch (_: Exception) {
                    null
                } ?: return@setOnImageAvailableListener

                try {
                    if (isReleased || isPaused) return@setOnImageAvailableListener
                    val now = System.currentTimeMillis()
                    if (now - lastSampleTimeMs < MIN_SAMPLE_INTERVAL_MS) {
                        return@setOnImageAvailableListener
                    }
                    lastSampleTimeMs = now

                    val geometry = currentGeometry ?: return@setOnImageAvailableListener
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val maxOffset = buffer.limit() - 4
                    if (maxOffset <= 0 || pixelStride <= 0) return@setOnImageAvailableListener

                    val pillWidthScaled = (geometry.widthPx / SCALE_FACTOR).coerceIn(8, capW)
                    val startX = ((capW - pillWidthScaled) / 2).coerceAtLeast(0)

                    // 取樣導覽列「緊鄰上方」與「緊鄰下方」的兩條背景列，避開導覽列本體避免自我回饋閃爍
                    val pillBottomFromBottom = geometry.bottomMarginPx / SCALE_FACTOR
                    val pillHeightScaled = max(1, geometry.heightPx / SCALE_FACTOR)
                    val aboveY = (capH - pillBottomFromBottom - pillHeightScaled - 3).coerceIn(0, capH - 1)
                    val belowY = (capH - max(0, pillBottomFromBottom - 2) - 1).coerceIn(0, capH - 1)

                    val segments = HomeIndicatorView.SEGMENT_COUNT
                    val segWidth = max(1, pillWidthScaled / segments)
                    val result = IntArray(segments)

                    for (s in 0 until segments) {
                        val x0 = startX + s * segWidth
                        val x1 = min(capW - 1, x0 + segWidth - 1)
                        var rSum = 0L
                        var gSum = 0L
                        var bSum = 0L
                        var count = 0

                        var x = x0
                        while (x <= x1) {
                            val offAbove = aboveY * rowStride + x * pixelStride
                            if (offAbove in 0..maxOffset) {
                                rSum += buffer.get(offAbove).toInt() and 0xFF
                                gSum += buffer.get(offAbove + 1).toInt() and 0xFF
                                bSum += buffer.get(offAbove + 2).toInt() and 0xFF
                                count++
                            }
                            if (belowY != aboveY) {
                                val offBelow = belowY * rowStride + x * pixelStride
                                if (offBelow in 0..maxOffset) {
                                    rSum += buffer.get(offBelow).toInt() and 0xFF
                                    gSum += buffer.get(offBelow + 1).toInt() and 0xFF
                                    bSum += buffer.get(offBelow + 2).toInt() and 0xFF
                                    count++
                                }
                            }
                            x += 2
                        }

                        result[s] = if (count > 0) {
                            Color.rgb(
                                (rSum / count).toInt(),
                                (gSum / count).toInt(),
                                (bSum / count).toInt()
                            )
                        } else {
                            Color.BLACK
                        }
                    }

                    mainHandler.post {
                        if (!isReleased && !isPaused) {
                            onColorsSampled(result)
                        }
                    }
                } finally {
                    image.close()
                }
            }, workerHandler)
        }
    }

    companion object {
        private const val SCALE_FACTOR = 4
        private const val MIN_SAMPLE_INTERVAL_MS = 200L
    }
}
