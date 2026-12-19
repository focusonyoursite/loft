package app.loft.android.ui

import app.loft.android.core.ActionRisk
import app.loft.android.core.LoftPrefs
import app.loft.android.core.LoftStep
import app.loft.android.core.NetworkMode
import app.loft.android.service.ControlOwner
import app.loft.android.service.LoftIconMenuAction
import app.loft.android.service.OverlayBarCallbacks
import app.loft.android.service.OverlayBarController
import app.loft.android.service.OverlayPlacementStore
import app.loft.android.service.OverlayPosition
import app.loft.android.service.OverlayUiState
import app.loft.android.service.OwnerAccentRole
import app.loft.android.service.ServiceStatus
import app.loft.android.service.UndoAction
import app.loft.android.ui.theme.LoftAppTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayStateTest {
    @Test
    fun scaleClampingEnforcesRangeAndHandlesNaN() {
        assertEquals(0.75f, OverlayUiState.clampScale(0.10f), 0.0001f)
        assertEquals(0.75f, OverlayUiState.clampScale(-3.0f), 0.0001f)
        assertEquals(0.75f, OverlayUiState.clampScale(0.75f), 0.0001f)
        assertEquals(1.15f, OverlayUiState.clampScale(1.15f), 0.0001f)
        assertEquals(1.60f, OverlayUiState.clampScale(1.60f), 0.0001f)
        assertEquals(1.60f, OverlayUiState.clampScale(2.50f), 0.0001f)
        assertEquals(1.00f, OverlayUiState.clampScale(Float.NaN), 0.0001f)

        val state = OverlayUiState().withClampedScale(99f)
        assertEquals(1.60f, state.scale, 0.0001f)

        val observed = mutableListOf<Float>()
        val controller = OverlayBarController(
            callbacks = OverlayBarCallbacks(onScaleChanged = { observed.add(it) }),
        )
        controller.setScale(0.20f)
        assertEquals(0.75f, controller.state.value.scale, 0.0001f)

        controller.setScale(3.20f)
        assertEquals(1.60f, controller.state.value.scale, 0.0001f)

        controller.nudgeScale(0.25f)
        assertEquals(1.60f, controller.state.value.scale, 0.0001f)
        assertEquals(listOf(0.75f, 1.60f), observed)
    }

    @Test
    fun barLayoutMetricsClampWindowWidthAndPreventButtonCrushingAcrossScales() {
        val viewports = listOf(
            1080 to 3.0f, // 360dp narrow phone
            1440 to 3.5f, // 412dp Galaxy S23 Ultra
        )
        val scales = listOf(0.50f, 0.75f, 1.00f, 1.30f, 1.60f, 2.50f)

        for ((screenWidthPx, density) in viewports) {
            val maxAllowedWidth = screenWidthPx - (24f * density).roundToInt()
            for (scale in scales) {
                val m = OverlayUiState.computeBarLayoutMetrics(screenWidthPx, density, scale)
                assertTrue(
                    "Window width ${m.windowWidthPx} exceeded viewport cap $maxAllowedWidth at scale=$scale",
                    m.windowWidthPx <= maxAllowedWidth,
                )
                assertTrue(
                    "Badge size ${m.badgeSizePx} below minimum at scale=$scale",
                    m.badgeSizePx >= (26f * density).roundToInt(),
                )
                assertTrue(
                    "Icon button size ${m.iconButtonSizePx} below minimum at scale=$scale",
                    m.iconButtonSizePx >= (28f * density).roundToInt(),
                )
                val innerWidth = m.windowWidthPx - 2 * m.horizontalPaddingPx
                val fixedButtonsAndGaps = m.badgeSizePx + 3 * m.iconButtonSizePx + 5 * m.itemGapPx
                assertTrue(
                    "Fixed controls ($fixedButtonsAndGaps) must leave room inside $innerWidth at scale=$scale",
                    innerWidth - fixedButtonsAndGaps >= (100f * density).roundToInt(),
                )
            }
        }
    }

    @Test
    fun dragBoundsClampingKeepsOverlayInsideViewport() {
        val topLeft = OverlayUiState.clampPosition(
            xPx = -200,
            yPx = -50,
            screenWidthPx = 1080,
            screenHeightPx = 2340,
            barWidthPx = 480,
            barHeightPx = 120,
            marginPx = 16,
        )
        assertEquals(OverlayPosition(16, 16), topLeft)

        val bottomRight = OverlayUiState.clampPosition(
            xPx = 2000,
            yPx = 3000,
            screenWidthPx = 1080,
            screenHeightPx = 2340,
            barWidthPx = 480,
            barHeightPx = 120,
            marginPx = 16,
        )
        assertEquals(OverlayPosition(584, 2204), bottomRight)

        val inBounds = OverlayUiState().withClampedPosition(
            xPx = 240,
            yPx = 600,
            screenWidthPx = 1080,
            screenHeightPx = 2340,
            barWidthPx = 480,
            barHeightPx = 120,
            marginPx = 16,
        )
        assertEquals(OverlayPosition(240, 600), inBounds.position)

        // Bar wider/taller than viewport must clamp cleanly without throwing.
        val oversized = OverlayUiState.clampPosition(
            xPx = 500,
            yPx = 500,
            screenWidthPx = 300,
            screenHeightPx = 100,
            barWidthPx = 600,
            barHeightPx = 200,
            marginPx = 12,
        )
        assertEquals(OverlayPosition(12, 12), oversized)
    }

    @Test
    fun approvalTimeoutDefaultsToDenyNeverApprove() = runTest {
        val request = ApprovalRequest(
            id = "req-timeout",
            risk = ActionRisk.DESTRUCTIVE,
            steps = listOf(LoftStep.ClickNode("btn_pay", "Betaal €24,95")),
            targetLabels = listOf("Betaal €24,95"),
            timeoutMs = 50L,
        )
        val gate = ApprovalDecisionGate(request)

        val approved = gate.awaitDecision(timeoutMs = 50L)

        assertFalse(approved)
        assertTrue(gate.isResolved)
        assertEquals(ApprovalResolutionSource.TIMEOUT_DENY, gate.lastResolution)
    }

    @Test
    fun approvalRejectsSyntheticEventsAndAllowsOnlyGenuineUserClicks() = runTest {
        val request = ApprovalRequest(
            id = "req-synthetic",
            risk = ActionRisk.SENSITIVE,
            steps = listOf(LoftStep.ClickNode("btn_send", "Verzend bericht")),
            targetLabels = listOf("Verzend bericht"),
            timeoutMs = 100L,
        )

        // Synthetic approval must be rejected and timeout still denies.
        val syntheticGate = ApprovalDecisionGate(request)
        assertFalse(syntheticGate.approveByUserClick(isUserInitiated = false))
        assertFalse(syntheticGate.isResolved)
        assertEquals(ApprovalResolutionSource.SYNTHETIC_REJECTED, syntheticGate.lastResolution)
        assertFalse(syntheticGate.awaitDecision(timeoutMs = 40L))
        assertEquals(ApprovalResolutionSource.TIMEOUT_DENY, syntheticGate.lastResolution)

        // Explicit user deny resolves to false.
        val denyGate = ApprovalDecisionGate(request)
        assertTrue(denyGate.denyByUserClick())
        assertFalse(denyGate.awaitDecision(timeoutMs = 500L))
        assertEquals(ApprovalResolutionSource.USER_CLICK_DENY, denyGate.lastResolution)

        // Genuine user click resolves to true.
        val allowGate = ApprovalDecisionGate(request)
        assertTrue(allowGate.approveByUserClick(isUserInitiated = true))
        assertTrue(allowGate.awaitDecision(timeoutMs = 500L))
        assertEquals(ApprovalResolutionSource.USER_CLICK_ALLOW, allowGate.lastResolution)

        // Cancel resolves to false.
        val cancelGate = ApprovalDecisionGate(request)
        assertTrue(cancelGate.cancel("Gebruiker nam over"))
        assertFalse(cancelGate.awaitDecision(timeoutMs = 500L))
        assertEquals(ApprovalResolutionSource.CANCELLED_DENY, cancelGate.lastResolution)

        assertFalse(ApprovalRequest.requiresApproval(ActionRisk.SAFE))
        assertTrue(ApprovalRequest.requiresApproval(ActionRisk.SENSITIVE))
        assertTrue(ApprovalRequest.requiresApproval(ActionRisk.DESTRUCTIVE))

        val formatted = ApprovalFormatter.summarizeBatch(
            steps = listOf(LoftStep.TypeText("Sleutel AIzaSySecretKey123456789")),
            targetLabels = listOf("Verzend"),
        )
        assertFalse(formatted.contains("AIzaSySecretKey123456789"))
        assertTrue(formatted.contains("[REDACTED]"))
        assertTrue(formatted.contains("Verzend"))
    }

    @Test
    fun ownerBadgeTransitionsMatchLoftUserAndReadyStates() {
        val idle = OverlayUiState.ownerBadgeSpec(ControlOwner.IDLE)
        assertEquals("Klaar", idle.label)
        assertEquals(OwnerAccentRole.NEUTRAL, idle.accentRole)
        assertFalse(idle.isActive)

        val loft = OverlayUiState.ownerBadgeSpec(ControlOwner.LOFT)
        assertEquals("Loft", loft.label)
        assertEquals(OwnerAccentRole.EMERALD, loft.accentRole)
        assertTrue(loft.isActive)

        val user = OverlayUiState.ownerBadgeSpec(ControlOwner.USER_PAUSED)
        assertEquals("Jij", user.label)
        assertEquals(OwnerAccentRole.AMBER, user.accentRole)
        assertFalse(user.isActive)

        val controller = OverlayBarController()
        assertEquals("Vraag Loft…", controller.state.value.hudText)
        assertFalse(controller.state.value.isStopHighlighted)
        assertFalse(controller.state.value.hudExpanded)

        controller.updateFromServiceStatus(
            ServiceStatus(
                connected = true,
                owner = ControlOwner.IDLE,
                lastEvent = "AccessibilityService verbonden",
            ),
        )
        assertEquals("Vraag Loft…", controller.state.value.hudText)

        controller.updateFromServiceStatus(
            ServiceStatus(
                connected = true,
                owner = ControlOwner.IDLE,
                lastEvent = "Klaar voor opdracht",
            ),
        )
        assertEquals("Vraag Loft…", controller.state.value.hudText)

        controller.updateFromServiceStatus(
            ServiceStatus(
                connected = true,
                owner = ControlOwner.IDLE,
                lastEvent = "Gestopt · Stop-knop op balk",
            ),
        )
        assertEquals("Klaar", controller.state.value.ownerBadge.label)
        assertEquals("Vraag Loft…", controller.state.value.hudText)
        assertFalse(controller.state.value.isStopHighlighted)

        controller.toggleHud()
        assertTrue(controller.state.value.hudExpanded)
        controller.toggleTextInput(true)
        assertTrue(controller.state.value.textInputVisible)

        controller.updateFromServiceStatus(
            ServiceStatus(
                connected = true,
                owner = ControlOwner.LOFT,
                activePackage = "com.android.chrome",
                lastEvent = "Loft actief",
            ),
        )
        assertEquals("Loft", controller.state.value.ownerBadge.label)
        assertEquals(OwnerAccentRole.EMERALD, controller.state.value.ownerBadge.accentRole)
        assertEquals("com.android.chrome", controller.state.value.activePackage)
        assertTrue(controller.state.value.isStopHighlighted)

        controller.updateFromServiceStatus(
            ServiceStatus(
                connected = true,
                owner = ControlOwner.USER_PAUSED,
                lastEvent = "Gepauzeerd · Aanraking",
            ),
        )
        assertEquals("Jij", controller.state.value.ownerBadge.label)
        assertEquals(OwnerAccentRole.AMBER, controller.state.value.ownerBadge.accentRole)
        assertEquals("Gepauzeerd · Aanraking", controller.state.value.hudText)
        assertFalse(controller.state.value.isStopHighlighted)

        controller.updateState { it.copy(micActive = true) }
        assertTrue(controller.state.value.isStopHighlighted)

        controller.updateFromServiceStatus(
            ServiceStatus(
                connected = true,
                owner = ControlOwner.IDLE,
                isSecureWindow = true,
                lastEvent = "Beveiligd",
            ),
        )
        assertEquals("Klaar", controller.state.value.ownerBadge.label)
        assertEquals("Beveiligd scherm", controller.state.value.hudText)

        controller.showError("Fout met sleutel AIzaSyVerySecretToken12345")
        assertFalse(controller.state.value.errorMessage.orEmpty().contains("AIzaSyVerySecretToken12345"))
        assertTrue(controller.state.value.errorMessage.orEmpty().contains("[REDACTED]"))
    }

    @Test
    fun placementStorePersistsAndRestoresPositionAndScaleAcrossRestart() {
        val fakeStore = object : OverlayPlacementStore {
            override var overlayX: Int? = null
            override var overlayY: Int? = null
            override var overlayScale: Float = 1.0f
            override var overlayVisible: Boolean = true
        }

        val first = OverlayBarController(placementStore = fakeStore)
        first.setScale(1.30f)
        val moved = first.updatePosition(
            xPx = 180,
            yPx = 740,
            screenWidthPx = 1440,
            screenHeightPx = 3088,
            barWidthPx = 1200,
            barHeightPx = 180,
            marginPx = 24,
        )

        assertEquals(OverlayPosition(180, 740), moved)
        assertEquals(180, fakeStore.overlayX)
        assertEquals(740, fakeStore.overlayY)
        assertEquals(1.30f, fakeStore.overlayScale, 0.0001f)

        // Simulates hiding and showing the AccessibilityService overlay via Android shortcut.
        val restored = OverlayBarController(placementStore = fakeStore)
        assertEquals(OverlayPosition(180, 740), restored.state.value.position)
        assertEquals(1.30f, restored.state.value.scale, 0.0001f)

        // Out-of-range persisted scale is safely clamped on restore.
        fakeStore.overlayScale = 4.50f
        val clampedRestore = OverlayBarController(placementStore = fakeStore)
        assertEquals(1.60f, clampedRestore.state.value.scale, 0.0001f)
    }

    @Test
    fun visibilityTogglePersistsAndCollapsesInteractiveDrawersSafely() {
        val fakeStore = object : OverlayPlacementStore {
            override var overlayX: Int? = 120
            override var overlayY: Int? = 420
            override var overlayScale: Float = 1.15f
            override var overlayVisible: Boolean = true
        }

        val controller = OverlayBarController(placementStore = fakeStore)
        assertTrue(controller.state.value.isVisible)

        // Open input & HUD drawer, then hide bar via accessibility button toggle.
        controller.toggleTextInput(true)
        controller.toggleHud(true)
        assertTrue(controller.state.value.textInputVisible)
        assertTrue(controller.state.value.hudExpanded)

        val nowVisible = controller.toggleVisibility()
        assertFalse(nowVisible)
        assertFalse(controller.state.value.isVisible)
        assertFalse(controller.state.value.textInputVisible)
        assertFalse(controller.state.value.hudExpanded)
        assertFalse(fakeStore.overlayVisible)

        // Re-instantiating controller preserves hidden visibility + exact position & scale.
        val rebound = OverlayBarController(placementStore = fakeStore)
        assertFalse(rebound.state.value.isVisible)
        assertEquals(OverlayPosition(120, 420), rebound.state.value.position)
        assertEquals(1.15f, rebound.state.value.scale, 0.0001f)

        // Second tap on accessibility button shows the bar cleanly again.
        assertTrue(rebound.toggleVisibility())
        assertTrue(rebound.state.value.isVisible)
        assertTrue(fakeStore.overlayVisible)

        // Setting hidden then opening text input re-shows the bar cleanly.
        assertFalse(rebound.setVisible(false))
        rebound.toggleTextInput(true)
        assertTrue(rebound.state.value.isVisible)
        assertTrue(rebound.state.value.textInputVisible)
    }

    @Test
    fun wakewordIndicatorUpdatesIdlePromptWithoutOverridingActiveHud() {
        val controller = OverlayBarController()
        assertEquals("Vraag Loft…", controller.state.value.displayStatusText)

        controller.setWakewordListening(active = true, phrase = "Loft")
        assertTrue(controller.state.value.wakewordListening)
        assertEquals("Zeg \"Loft\"…", controller.state.value.displayStatusText)

        // Active status text takes precedence over idle wakeword prompt.
        controller.updateState { it.copy(hudText = "Denken…") }
        assertEquals("Denken…", controller.state.value.displayStatusText)

        // Returning to idle boilerplate restores wakeword prompt while listening is active.
        controller.updateFromServiceStatus(
            ServiceStatus(connected = true, owner = ControlOwner.IDLE, lastEvent = "Klaar"),
        )
        assertEquals("Zeg \"Loft\"…", controller.state.value.displayStatusText)

        // Turning wakeword off returns cleanly to Vraag Loft…
        controller.setWakewordListening(active = false)
        assertEquals("Vraag Loft…", controller.state.value.displayStatusText)
    }

    @Test
    fun pendingUndoPropagatesFromServiceStatusAndFormatsCountdownPill() {
        val undo = UndoAction(
            id = "undo-1",
            label = "Balk verborgen",
            expiresAtMs = 14_000L,
        )
        val controller = OverlayBarController()
        controller.updateFromServiceStatus(
            ServiceStatus(
                connected = true,
                owner = ControlOwner.IDLE,
                pendingUndo = undo,
            ),
        )
        assertEquals(undo, controller.state.value.pendingUndo)
        assertEquals("Ongedaan · 4s", OverlayUiState.formatUndoPillLabel(undo, nowMs = 10_000L))
        assertEquals("Ongedaan · 1s", OverlayUiState.formatUndoPillLabel(undo, nowMs = 13_800L))
        assertEquals("Ongedaan · 1s", OverlayUiState.formatUndoPillLabel(undo, nowMs = 20_000L))
    }

    @Test
    fun onboardingProfileDefaultsMatchExpectedCatalogIds() {
        assertEquals("google-ultra-auto", OnboardingDefaults.DEFAULT_PROFILE_ID)
        val byId = OnboardingDefaults.profiles.associateBy { it.id }
        assertEquals(6, byId.size)
        assertEquals(NetworkMode.GOOGLE_ULTRA, byId.getValue("google-ultra-auto").networkMode)
        assertEquals(NetworkMode.GOOGLE_ULTRA, byId.getValue("google-ultra-live").networkMode)
        assertEquals(NetworkMode.GOOGLE_ULTRA, byId.getValue("google-ultra-fast").networkMode)
        assertEquals(NetworkMode.GOOGLE_ULTRA, byId.getValue("google-ultra-deep").networkMode)
        assertEquals(NetworkMode.AIR_GAPPED, byId.getValue("local-private").networkMode)
        assertEquals(NetworkMode.LAN_ONLY, byId.getValue("lan-server").networkMode)
        assertFalse(byId.getValue("local-private").requiresGoogleKey)
        assertFalse(byId.getValue("lan-server").requiresGoogleKey)
        assertTrue(byId.getValue("google-ultra-auto").recommended)
    }

    @Test
    fun applyThemeNormalizesAllSixSubthemesAndRestoresFromPlacementStore() {
        val controller = OverlayBarController()
        assertEquals(LoftAppTheme.A2_BRAUN.id, controller.state.value.themeId)

        controller.applyTheme("a1_emerald")
        assertEquals("a1_emerald", controller.state.value.themeId)

        controller.applyTheme("A3_COBALT")
        assertEquals("a3_cobalt", controller.state.value.themeId)

        controller.applyTheme("a4_amber")
        assertEquals("a4_amber", controller.state.value.themeId)

        controller.applyTheme("a5_nothing")
        assertEquals("a5_nothing", controller.state.value.themeId)

        controller.applyTheme("a6_polar")
        assertEquals("a6_polar", controller.state.value.themeId)

        controller.applyTheme("invalid-theme")
        assertEquals(LoftAppTheme.A2_BRAUN.id, controller.state.value.themeId)

        val themedStore = object : OverlayPlacementStore {
            override var overlayX: Int? = null
            override var overlayY: Int? = null
            override var overlayScale: Float = 1.0f
            override var overlayVisible: Boolean = true
            override val appThemeId: String = "a6_polar"
        }
        val restored = OverlayBarController(placementStore = themedStore)
        assertEquals("a6_polar", restored.state.value.themeId)
    }

    @Test
    fun privacyPausedStateOverridesStatusClearsActiveInputsAndUpdatesIconSubmenu() {
        assertEquals(600L, OverlayUiState.ICON_LONG_PRESS_MS)
        assertEquals(100L, OverlayUiState.ICON_HOLD_TICK_MS)
        assertEquals("privacy_paused", LoftPrefs.KEY_PRIVACY_PAUSED)

        val activeMenu = OverlayUiState.iconMenuItems(privacyPaused = false)
        assertEquals(3, activeMenu.size)
        assertEquals(LoftIconMenuAction.PRIVACY_PAUSE, activeMenu[0].action)
        assertEquals("Privacy-pauze", activeMenu[0].title)
        assertEquals("Alles uit", activeMenu[0].subtitle)
        assertFalse(activeMenu[0].destructive)
        assertEquals(LoftIconMenuAction.QUIT_LOFT, activeMenu[1].action)
        assertEquals("Sluit Loft", activeMenu[1].title)
        assertEquals("Accessibility blijft aan", activeMenu[1].subtitle)
        assertTrue(activeMenu[1].destructive)
        assertEquals(LoftIconMenuAction.FULL_QUIT, activeMenu[2].action)
        assertEquals("Volledig afsluiten", activeMenu[2].title)
        assertEquals("Schakelt Accessibility uit", activeMenu[2].subtitle)
        assertTrue(activeMenu[2].destructive)

        val pausedMenu = OverlayUiState.iconMenuItems(privacyPaused = true)
        assertEquals(3, pausedMenu.size)
        assertEquals(LoftIconMenuAction.RESUME_LOFT, pausedMenu[0].action)
        assertEquals("Hervat Loft", pausedMenu[0].title)
        assertFalse(pausedMenu[0].destructive)
        assertEquals(LoftIconMenuAction.FULL_QUIT, pausedMenu[2].action)
        assertEquals(LoftIconMenuAction.QUIT_LOFT, pausedMenu[1].action)
        assertEquals("Accessibility blijft aan", pausedMenu[1].subtitle)
        assertTrue(pausedMenu[1].destructive)

        val controller = OverlayBarController()
        controller.setWakewordListening(active = true, phrase = "Loft")
        controller.updateState { it.copy(micActive = true, textInputVisible = true) }
        assertTrue(controller.state.value.isStopHighlighted)

        controller.setPrivacyPaused(true)
        val paused = controller.state.value
        assertTrue(paused.privacyPaused)
        assertFalse(paused.micActive)
        assertFalse(paused.wakewordListening)
        assertFalse(paused.textInputVisible)
        assertFalse(paused.isStopHighlighted)
        assertEquals(OverlayUiState.PRIVACY_PAUSED_STATUS_TEXT, paused.displayStatusText)
        assertEquals("Gepauzeerd · Alles uit", paused.displayStatusText)
        assertEquals("Uit", paused.ownerBadge.label)
        assertEquals(OwnerAccentRole.AMBER, paused.ownerBadge.accentRole)

        controller.setPrivacyPaused(false)
        val resumed = controller.state.value
        assertFalse(resumed.privacyPaused)
        assertEquals(OverlayUiState.IDLE_PROMPT_TEXT, resumed.displayStatusText)

        val pausedStore = object : OverlayPlacementStore {
            override var overlayX: Int? = null
            override var overlayY: Int? = null
            override var overlayScale: Float = 1.0f
            override var overlayVisible: Boolean = true
            override val privacyPaused: Boolean = true
        }
        val restored = OverlayBarController(placementStore = pausedStore)
        assertTrue(restored.state.value.privacyPaused)
        assertEquals("Gepauzeerd · Alles uit", restored.state.value.displayStatusText)
    }
}
