package app.loft.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionGuardTest {
    private val readyState = SessionState(
        epoch = 3L,
        userTookOver = false,
        isSecureWindow = false,
        activePackage = "com.android.chrome",
    )

    @Test
    fun validatesValidBatchAndRejectsOversizedOrOutOfRange() {
        val valid = listOf(
            LoftStep.Tap(500, 500),
            LoftStep.Swipe(500, 800, 500, 200, 350L),
            LoftStep.TypeText("weer in Drachten"),
        )
        assertTrue(ActionGuard.validateBatch(valid, readyState) is GuardOutcome.Approved)

        val tooMany = List(9) { LoftStep.Tap(100, 100) }
        assertTrue(ActionGuard.validateBatch(tooMany, readyState) is GuardOutcome.Rejected)

        val badCoord = listOf(LoftStep.Tap(1001, 200))
        assertTrue(ActionGuard.validateBatch(badCoord, readyState) is GuardOutcome.Rejected)

        val badCtrl = listOf(LoftStep.TypeText("hello\u0007world"))
        assertTrue(ActionGuard.validateBatch(badCtrl, readyState) is GuardOutcome.Rejected)
    }

    @Test
    fun blocksSecureWindowsAndUserTakeover() {
        val secure = readyState.copy(isSecureWindow = true)
        assertTrue(ActionGuard.validateBatch(listOf(LoftStep.Tap(500, 500)), secure) is GuardOutcome.Rejected)

        val taken = readyState.copy(userTookOver = true)
        assertTrue(ActionGuard.validateBatch(listOf(LoftStep.Tap(500, 500)), taken) is GuardOutcome.Rejected)
    }

    @Test
    fun recheckRejectsPackageSwitchExceptForNavigationOrOpenApp() {
        val switched = readyState.copy(activePackage = "com.whatsapp")
        assertTrue(
            ActionGuard.recheckBeforeStep(3L, "com.android.chrome", LoftStep.Tap(10, 10), switched)
                is GuardOutcome.Rejected,
        )
        assertTrue(
            ActionGuard.recheckBeforeStep(
                3L,
                "com.android.chrome",
                LoftStep.GlobalNav(GlobalNavAction.HOME),
                switched,
            ) is GuardOutcome.Approved,
        )
        assertTrue(
            ActionGuard.recheckBeforeStep(
                4L,
                "com.android.chrome",
                LoftStep.Tap(10, 10),
                readyState,
            ) is GuardOutcome.Rejected,
        )
    }

    @Test
    fun classifiesRiskAcrossDutchAndEnglishLabels() {
        assertEquals(
            ActionRisk.DESTRUCTIVE,
            ActionGuard.classifyRisk(listOf(LoftStep.ClickNode("btn_pay", "Betaal €24,95"))),
        )
        assertEquals(
            ActionRisk.DESTRUCTIVE,
            ActionGuard.classifyRisk(listOf(LoftStep.ClickNode("btn_del", "Verwijder bericht"))),
        )
        assertEquals(
            ActionRisk.SENSITIVE,
            ActionGuard.classifyRisk(listOf(LoftStep.ClickNode("btn_send", "Verzend"))),
        )
        assertEquals(
            ActionRisk.SAFE,
            ActionGuard.classifyRisk(listOf(LoftStep.ClickNode("btn_next", "Volgende"))),
        )
    }
}
