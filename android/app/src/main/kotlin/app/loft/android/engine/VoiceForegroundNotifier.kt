package app.loft.android.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.loft.android.MainActivity
import app.loft.android.R
import app.loft.android.core.LoftLog
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Manages the quiet low-importance microphone foreground service notification required on
 * Android 12–17 so `LoftAccessibilityService` can access the microphone from the background.
 */
class VoiceForegroundNotifier {
    private val lock = Any()
    private val foregroundActive = AtomicBoolean(false)

    @Volatile
    private var lastContentText: String? = null

    val isForegroundActive: Boolean
        get() = foregroundActive.get()

    /**
     * Promotes [service] to a `FOREGROUND_SERVICE_TYPE_MICROPHONE` foreground service with a
     * quiet ongoing notification. Skips redundant updates when already active with identical text.
     * Returns `false` safely if Android blocks foreground promotion.
     */
    fun start(service: Service, contentText: String): Boolean {
        val normalizedText = contentText.trim().ifBlank { DEFAULT_CONTENT_TEXT }
        synchronized(lock) {
            if (foregroundActive.get() && lastContentText == normalizedText) {
                return true
            }
            return try {
                ensureChannel(service)
                val notification = buildNotification(service, normalizedText)
                ServiceCompat.startForeground(
                    service,
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                )
                lastContentText = normalizedText
                if (foregroundActive.compareAndSet(false, true)) {
                    LoftLog.info(TAG, "Microphone foreground service started")
                } else {
                    LoftLog.trace(TAG, "Microphone foreground notification updated")
                }
                true
            } catch (t: Throwable) {
                LoftLog.warn(
                    TAG,
                    "Could not start microphone foreground service: ${t.javaClass.simpleName}: ${t.message}",
                )
                false
            }
        }
    }

    /**
     * Removes the foreground microphone notification when both active Mic capture and wakeword
     * listening are stopped.
     */
    fun stop(service: Service) {
        synchronized(lock) {
            lastContentText = null
            if (!foregroundActive.compareAndSet(true, false)) return
            try {
                ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
                LoftLog.info(TAG, "Microphone foreground service stopped")
            } catch (t: Throwable) {
                LoftLog.warn(
                    TAG,
                    "Could not stop microphone foreground service: ${t.javaClass.simpleName}: ${t.message}",
                )
            }
        }
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            CHANNEL_NAME,
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Rustige melding terwijl Loft luistert naar spraak of het wakeword."
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(context: Context, contentText: String) =
        NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_loft)
            .setContentTitle("Loft luistert")
            .setContentText(contentText.ifBlank { DEFAULT_CONTENT_TEXT })
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    },
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    companion object {
        private const val TAG = "voice-fgs"
        private const val DEFAULT_CONTENT_TEXT = "Spraakbediening actief"
        const val CHANNEL_ID = "loft_voice_channel"
        private const val CHANNEL_NAME = "Loft spraak"
        const val NOTIFICATION_ID = 4107
    }
}
