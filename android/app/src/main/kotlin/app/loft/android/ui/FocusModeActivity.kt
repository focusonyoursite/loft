package app.loft.android.ui

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.loft.android.core.LoftLog
import app.loft.android.core.LoftPrefs
import app.loft.android.service.ServiceBridge
import app.loft.android.ui.theme.LoftAppTheme
import app.loft.android.ui.theme.LoftTheme

/**
 * Full-screen immersive activity hosting Loft FocusMode (Portrait & Landscape desk-stand split).
 */
class FocusModeActivity : ComponentActivity() {
    private lateinit var prefs: LoftPrefs

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (FocusModeBridge.isMuted) {
            LoftLog.debug("focus", "FocusModeActivity blocked: muted/privacy-paused")
            finish()
            return
        }
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveSystemBars()

        prefs = LoftPrefs(applicationContext)
        FocusModeBridge.registerDismissHandler {
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    finish()
                }
            }
        }
        FocusModeBridge.applyPreferences(
            themeId = prefs.focusTheme,
            visualizerId = prefs.focusVisualizer,
            textStyleId = prefs.focusTextStyle,
            idleSec = prefs.focusIdleSec,
        )
        FocusModeBridge.setActive(true)
        LoftLog.info(
            "focus",
            "FocusMode opened (theme=${prefs.focusTheme}, vis=${prefs.focusVisualizer}, text=${prefs.focusTextStyle})",
        )

        setContent {
            val activeAppTheme = LoftAppTheme.fromId(prefs.appThemeId)
            LoftTheme(appTheme = activeAppTheme) {
                val focusState by FocusModeBridge.state.collectAsState()

                LaunchedEffect(focusState.isActive) {
                    if (!focusState.isActive && !isFinishing) {
                        finish()
                    }
                }

                FocusModeScreen(
                    state = focusState,
                    onUpdateStyle = { theme, visualizer, textStyle, idleSec ->
                        prefs.focusTheme = theme.id
                        prefs.focusVisualizer = visualizer.id
                        prefs.focusTextStyle = textStyle.id
                        prefs.focusIdleSec = idleSec
                        FocusModeBridge.applyPreferences(
                            themeId = theme.id,
                            visualizerId = visualizer.id,
                            textStyleId = textStyle.id,
                            idleSec = idleSec,
                        )
                        LoftLog.debug(
                            "focus",
                            "FocusMode style updated: theme=${theme.id} vis=${visualizer.id} text=${textStyle.id} idle=${idleSec}s",
                        )
                    },
                    onStopClick = {
                        ServiceBridge.stopActiveSession("Stop vanuit FocusMode")
                        FocusModeBridge.updateConversation(
                            speaker = FocusSpeaker.IDLE,
                            liveText = FocusModeUiState.DEFAULT_IDLE_TEXT,
                        )
                    },
                    onClose = {
                        FocusModeBridge.setActive(false)
                        finish()
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        ServiceBridge.setFocusModeOverlaySuppressed(true)
        applyImmersiveSystemBars()
    }

    override fun onPause() {
        ServiceBridge.setFocusModeOverlaySuppressed(false)
        super.onPause()
    }

    override fun onDestroy() {
        ServiceBridge.setFocusModeOverlaySuppressed(false)
        FocusModeBridge.registerDismissHandler(null)
        FocusModeBridge.setActive(false)
        super.onDestroy()
    }

    private fun applyImmersiveSystemBars() {
        try {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } catch (_: Throwable) {
            // Keep running cleanly if system bar controller is unavailable.
        }
    }
}
