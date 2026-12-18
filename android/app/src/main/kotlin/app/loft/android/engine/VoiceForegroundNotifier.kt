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
    private val mutedFlag = AtomicBoolean(false)

    @Volatile
    private var lastContentText: String? = null

    val isForegroundActive: Boolean
        get() = foregroundActive.get()

    val isMuted: Boolean
        get() = mutedFlag.get()

    /**
     * Latches or clears the privacy hard-mute guard. When muted, any subsequent [start] call is
     * cleanly rejected; pass [context] to also tear down any running microphone foreground service
     * immediately.
     */
    fun setMuted(muted: Boolean, context: Context? = null) {
        if (muted) {
            mutedFlag.set(true)
            if (context != null) {
                hardMute(context)
            } else {
                LoftLog.debug(TAG, "VoiceForegroundNotifier muted")
            }
        } else {
            val wasMuted = mutedFlag.getAndSet(false)
            if (wasMuted) {
                LoftLog.debug(TAG, "VoiceForegroundNotifier unmuted")
            }
        }
    }

    /**
     * Idempotent hard-mute: latches mute, forces `STOP_FOREGROUND_REMOVE` if [context] is a
     * [Service], and cancels the notification so Android's green mic dot disappears immediately.
     */
    fun hardMute(context: Context) {
        mutedFlag.set(true)
        stopAll(context)
        LoftLog.debug(TAG, "VoiceForegroundNotifier hard-muted")
    }

    /**
     * Unconditionally stops the microphone foreground service (when [context] is a [Service])
     * and cancels the notification without modifying the mute latch.
     */
    fun stopAll(context: Context) {
        synchronized(lock) {
            lastContentText = null
            foregroundActive.set(false)
            if (context is Service) {
                try {
                    ServiceCompat.stopForeground(context, ServiceCompat.STOP_FOREGROUND_REMOVE)
                } catch (t: Throwable) {
                    LoftLog.warn(
                        TAG,
                        "Could not stop microphone foreground service: ${t.javaClass.simpleName}: ${t.message}",
                    )
                }
            }
            try {
                context.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
            } catch (_: Throwable) {
                // Ignore notification cancel errors during teardown.
            }
        }
    }

    /**
     * Promotes [service] to a `FOREGROUND_SERVICE_TYPE_MICROPHONE` foreground service with a
     * quiet ongoing notification. Skips redundant updates when already active with identical text.
     * Returns `false` safely if muted or if Android blocks foreground promotion.
     */
    fun start(service: Service, contentText: String): Boolean {
        if (mutedFlag.get()) {
            LoftLog.debug(TAG, "VoiceForegroundNotifier.start rejected: muted")
            return false
        }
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
