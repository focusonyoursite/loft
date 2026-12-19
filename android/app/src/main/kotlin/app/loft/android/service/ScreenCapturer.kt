package app.loft.android.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.view.Display
import app.loft.android.core.LoftLog
import app.loft.android.engine.FrameDiff
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine

sealed interface CaptureResult {
    data class Success(
        val jpegBytes: ByteArray,
        val width: Int,
        val height: Int,
        val capturedAtNanos: Long = System.nanoTime(),
        val frameSignature: IntArray? = null,
    ) : CaptureResult

    data class Unchanged(val capturedAtNanos: Long) : CaptureResult
    data object BlockedSecure : CaptureResult
    data class RateLimited(val retryAfterMs: Long) : CaptureResult
    data class Failed(val reason: String) : CaptureResult
}

/**
 * Wraps `AccessibilityService.takeScreenshot()` (API 30+) with strict 1 fps rate pacing,
 * immediate `FLAG_SECURE` blocking, and background-thread bitmap copy/scale/JPEG compression
 * so 1 fps Gemini Live capture never blocks the Android main UI thread.
 */
class ScreenCapturer(
    private val minIntervalMs: Long = 1000L,
    private val jpegQuality: Int = 75,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val processingExecutor: Executor = Dispatchers.Default.asExecutor(),
) {
    private val lastCaptureMs = AtomicLong(0L)
    private val lastSignature = AtomicReference<IntArray?>(null)

    fun resetDiff() {
        lastSignature.set(null)
    }

    suspend fun capture(
        service: AccessibilityService,
        isSecureWindow: Boolean,
        maxEdge: Int = 1024,
        skipUnchanged: Boolean = false,
        diffThreshold: Double = FrameDiff.DEFAULT_MEAN_ABS_THRESHOLD,
    ): CaptureResult {
        if (isSecureWindow) {
            LoftLog.warn("capture", "Refused screenshot: active window is FLAG_SECURE")
            return CaptureResult.BlockedSecure
        }

        val now = clockMs()
        val prev = lastCaptureMs.get()
        val elapsed = now - prev
        if (prev > 0L && elapsed < minIntervalMs) {
            return CaptureResult.RateLimited(minIntervalMs - elapsed)
        }
        if (!lastCaptureMs.compareAndSet(prev, now)) {
            return CaptureResult.RateLimited(minIntervalMs)
        }

        return suspendCancellableCoroutine { cont ->
            try {
                service.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    processingExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                            var hardwareBitmap: Bitmap? = null
                            var softwareBitmap: Bitmap? = null
                            var scaledBitmap: Bitmap? = null
                            try {
                                if (!cont.isActive) return
                                hardwareBitmap = Bitmap.wrapHardwareBuffer(
                                    screenshot.hardwareBuffer,
                                    screenshot.colorSpace,
                                )
                                if (hardwareBitmap == null) {
                                    if (cont.isActive) cont.resume(CaptureResult.Failed("Null hardware bitmap"))
                                    return
                                }
                                softwareBitmap = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false)
                                if (softwareBitmap == null) {
                                    if (cont.isActive) cont.resume(CaptureResult.Failed("Failed to copy bitmap"))
                                    return
                                }
                                val srcW = softwareBitmap.width
                                val srcH = softwareBitmap.height
                                val maxDim = max(srcW, srcH)
                                val targetBitmap = if (maxEdge > 0 && maxDim > maxEdge) {
                                    val scale = maxEdge.toFloat() / maxDim.toFloat()
                                    val dstW = max(1, (srcW * scale).roundToInt())
                                    val dstH = max(1, (srcH * scale).roundToInt())
                                    Bitmap.createScaledBitmap(softwareBitmap, dstW, dstH, true).also {
                                        scaledBitmap = it
                                    }
                                } else {
                                    softwareBitmap
                                }

                                val capturedAtNanos = System.nanoTime()
                                val dstW = targetBitmap.width
                                val dstH = targetBitmap.height
                                val pxCount = dstW * dstH
                                val pixels = if (pxCount > 0 && pxCount <= 2_000_000) {
                                    IntArray(pxCount).also { targetBitmap.getPixels(it, 0, dstW, 0, 0, dstW, dstH) }
                                } else {
                                    null
                                }
                                val signature = pixels?.let { FrameDiff.computeSignatureFromArgb(it, dstW, dstH) }
                                if (skipUnchanged && signature != null && !FrameDiff.hasChanged(lastSignature.get(), signature, diffThreshold)) {
                                    LoftLog.trace("capture", "Skipped unchanged frame (${dstW}x${dstH})")
                                    if (cont.isActive) cont.resume(CaptureResult.Unchanged(capturedAtNanos))
                                    return
                                }
                                if (signature != null) {
                                    lastSignature.set(signature)
                                }

                                val out = ByteArrayOutputStream()
                                targetBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, out)
                                val bytes = out.toByteArray()
                                LoftLog.debug(
                                    "capture",
                                    "Captured ${dstW}x${dstH} (${bytes.size} B)",
                                )
                                if (cont.isActive) {
                                    cont.resume(CaptureResult.Success(bytes, dstW, dstH, capturedAtNanos, signature))
                                }
                            } catch (t: Throwable) {
                                LoftLog.error("capture", "Screenshot processing failed: ${t.message}")
                                if (cont.isActive) {
                                    cont.resume(CaptureResult.Failed(t.message ?: "Capture error"))
                                }
                            } finally {
                                scaledBitmap?.recycle()
                                softwareBitmap?.recycle()
                                hardwareBitmap?.recycle()
                                try {
                                    screenshot.hardwareBuffer.close()
                                } catch (_: Throwable) {
                                    // Ignore close errors during teardown.
                                }
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            LoftLog.warn("capture", "takeScreenshot failed with errorCode=$errorCode")
                            if (cont.isActive) {
                                cont.resume(CaptureResult.Failed("takeScreenshot errorCode=$errorCode"))
                            }
                        }
                    },
                )
            } catch (t: Throwable) {
                LoftLog.error("capture", "takeScreenshot invocation failed: ${t.message}")
                if (cont.isActive) {
                    cont.resume(CaptureResult.Failed(t.message ?: "takeScreenshot unavailable"))
                }
            }
        }
    }
}
