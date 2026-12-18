package app.loft.android.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LatencyPacerTest {
    @Test
    fun phaseLabelsProgressSmoothlyAcrossOccupiedTimeThresholds() {
        assertEquals("Even kijken…", LatencyPacer.phaseLabel(0L))
        assertEquals("Scherm lezen…", LatencyPacer.phaseLabel(450L))
        assertEquals("Actie plannen…", LatencyPacer.phaseLabel(1_200L))
        assertEquals("Bijna klaar…", LatencyPacer.phaseLabel(2_600L))
        assertEquals("Nog een tel…", LatencyPacer.phaseLabel(5_000L))
        assertEquals("Vervolgstap 2/3…", LatencyPacer.phaseLabel(200L, round = 2, maxRounds = 3))
    }

    @Test
    fun captureMaxEdgeBalancesSpeedAndDetail() {
        assertEquals(768, LatencyPacer.captureMaxEdge(isDeep = false))
        assertEquals(1_024, LatencyPacer.captureMaxEdge(isDeep = true))
    }

    @Test
    fun spokenFillerRespectsDelayMuteAndSingleShotGuards() {
        assertFalse(LatencyPacer.shouldSpeakFiller(elapsedMs = 400L, alreadySpoken = false, isMuted = false))
        assertTrue(LatencyPacer.shouldSpeakFiller(elapsedMs = 1_100L, alreadySpoken = false, isMuted = false))
        assertFalse(LatencyPacer.shouldSpeakFiller(elapsedMs = 2_000L, alreadySpoken = true, isMuted = false))
        assertFalse(LatencyPacer.shouldSpeakFiller(elapsedMs = 2_000L, alreadySpoken = false, isMuted = true))
        assertFalse(LatencyPacer.shouldSpeakFiller(elapsedMs = 2_000L, alreadySpoken = false, isMuted = false, round = 2))
        assertTrue(LatencyPacer.pickFiller(-1) in LatencyPacer.THINKING_FILLERS_NL)
    }
}
