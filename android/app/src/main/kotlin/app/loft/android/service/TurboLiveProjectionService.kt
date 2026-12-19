package app.loft.android.service

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.loft.android.R
import app.loft.android.core.LoftLog
import app.loft.android.engine.FrameDiff
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LiveFrameSlot(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val capturedAtNanos: Long,
)

/**
 * Opt-in "Turbo Live" MediaProjection stream (2-5 fps diff-gated JPEG, latest-frame-wins).
 * Never starts automatically; requires explicit per-session Android screen-cast consent.
 * Immediately stops and releases all buffers on Privacy Pause, Quit, Stop, or system revocation.
 */
class TurboLiveProjectionService : Service() {
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null
    private val lastFrameMs = AtomicLong(0L)
    private val lastSignature = AtomicReference<IntArray?>(null)
    private val projectionStopped = AtomicBoolean(false)

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            LoftLog.info(TAG, "MediaProjection stopped by system/user")
            stopProjectionAndSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action == ACTION_STOP) {
            stopProjectionAndSelf()
            return START_NOT_STICKY
        }
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(EXTRA_RESULT_DATA)
        }
        if (resultCode != Activity.RESULT_OK || resultData == null) {
            LoftLog.warn(TAG, "Turbo Live refused: missing consent token")
            stopProjectionAndSelf()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        val notification = buildNotification()
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                } else {
                    0
                },
            )
        } catch (t: Throwable) {
            LoftLog.error(TAG, "Failed to enter mediaProjection foreground: ${t.message}")
            stopProjectionAndSelf()
            return START_NOT_STICKY
        }

        startProjection(resultCode, resultData)
        return START_NOT_STICKY
    }

    private fun startProjection(resultCode: Int, resultData: Intent) {
        stopResourcesOnly()
        projectionStopped.set(false)
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as? MediaProjectionManager
            ?: run {
                stopProjectionAndSelf()
                return
            }
        val mp = mgr.getMediaProjection(resultCode, resultData)
            ?: run {
                stopProjectionAndSelf()
                return
            }
        projection = mp

        val metrics = resources.displayMetrics
        val srcW = metrics.widthPixels.coerceAtLeast(1)
        val srcH = metrics.heightPixels.coerceAtLeast(1)
        val scale = (MAX_EDGE_PX.toFloat() / max(srcW, srcH).toFloat()).coerceAtMost(1f)
        val dstW = max(1, (srcW * scale).roundToInt())
        val dstH = max(1, (srcH * scale).roundToInt())

        val thread = HandlerThread("loft-turbo-live").also { it.start() }
        val handler = Handler(thread.looper)
        captureThread = thread
        captureHandler = handler
        mp.registerCallback(projectionCallback, handler)

        val reader = ImageReader.newInstance(dstW, dstH, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r -> processLatestImage(r, dstW, dstH) }, handler)

        virtualDisplay = mp.createVirtualDisplay(
            "LoftTurboLive",
            dstW,
            dstH,
            metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            handler,
        )
        _active.value = true
        LoftLog.info(TAG, "Turbo Live MediaProjection started (${dstW}x${dstH}, minInterval=${MIN_INTERVAL_MS}ms)")
    }

    private fun processLatestImage(reader: ImageReader, width: Int, height: Int) {
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return

        var bitmap: Bitmap? = null
        try {
            if (projectionStopped.get()) return
            val nowMs = System.nanoTime() / 1_000_000L
            val prev = lastFrameMs.get()
            if (prev > 0L && nowMs - prev < MIN_INTERVAL_MS) return

            val plane = image.planes.firstOrNull() ?: return
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * width
            val bmpW = width + (rowPadding / pixelStride).coerceAtLeast(0)
            val fullBmp = Bitmap.createBitmap(bmpW, height, Bitmap.Config.ARGB_8888)
            fullBmp.copyPixelsFromBuffer(buffer)
            bitmap = if (bmpW != width) {
                Bitmap.createBitmap(fullBmp, 0, 0, width, height).also { fullBmp.recycle() }
            } else {
                fullBmp
            }

            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val sig = FrameDiff.computeSignatureFromArgb(pixels, width, height)
            if (!FrameDiff.hasChanged(lastSignature.get(), sig)) {
                return
            }
            lastSignature.set(sig)
            lastFrameMs.set(nowMs)

            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)
            val jpeg = out.toByteArray()
            val slot = LiveFrameSlot(
                jpegBytes = jpeg,
                width = width,
                height = height,
                capturedAtNanos = System.nanoTime(),
            )
            _latestFrame.value = slot
            onFrameListener?.invoke(slot)
        } catch (t: Throwable) {
            LoftLog.trace(TAG, "Turbo Live frame skipped: ${t.message}")
        } finally {
            bitmap?.recycle()
            try {
                image.close()
            } catch (_: Throwable) {
                // Ignore close errors.
            }
        }
    }

    private fun stopResourcesOnly() {
        projectionStopped.set(true)
        _active.value = false
        _latestFrame.value = null
        lastSignature.set(null)
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {}
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (_: Throwable) {}
        imageReader = null
        try {
            projection?.unregisterCallback(projectionCallback)
            projection?.stop()
        } catch (_: Throwable) {}
        projection = null
        try {
            captureThread?.quitSafely()
        } catch (_: Throwable) {}
        captureThread = null
        captureHandler = null
    }

    private fun stopProjectionAndSelf() {
        stopResourcesOnly()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopResourcesOnly()
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Loft Turbo Live",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
            description = "Actief alleen tijdens opt-in Turbo Live schermstream."
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_loft)
            .setContentTitle("Loft Turbo Live actief")
            .setContentText("Diff-gestuurde schermstream voor lage latency")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

    companion object {
        private const val TAG = "turbo-live"
        private const val CHANNEL_ID = "loft_turbo_live"
        private const val NOTIFICATION_ID = 4202
        const val ACTION_START = "app.loft.android.action.TURBO_LIVE_START"
        const val ACTION_STOP = "app.loft.android.action.TURBO_LIVE_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val MIN_INTERVAL_MS = 250L // up to 4 fps
        const val MAX_EDGE_PX = 768
        const val JPEG_QUALITY = 70

        private val _active = MutableStateFlow(false)
        val active: StateFlow<Boolean> = _active.asStateFlow()

        private val _latestFrame = MutableStateFlow<LiveFrameSlot?>(null)
        val latestFrame: StateFlow<LiveFrameSlot?> = _latestFrame.asStateFlow()

        @Volatile
        var onFrameListener: ((LiveFrameSlot) -> Unit)? = null

        fun start(context: Context, resultCode: Int, resultData: Intent) {
            val intent = Intent(context, TurboLiveProjectionService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, resultData)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            if (!_active.value && _latestFrame.value == null) return
            try {
                context.stopService(Intent(context, TurboLiveProjectionService::class.java))
            } catch (_: Throwable) {}
            _active.value = false
            _latestFrame.value = null
            onFrameListener = null
        }
    }
}
