package app.loft.android.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlPlaneTest {
    @Test
    fun instructionRevisionCancelsSupersededPlanEvenWhenScreenMatches() {
        val rev = InstructionRevision()
        val planRev = rev.current
        assertTrue(rev.isCurrent(planRev))
        rev.bump()
        assertFalse(rev.isCurrent(planRev))
        assertTrue(rev.isCurrent(rev.current))
    }

    @Test
    fun frameAgeGateEnforcesPerActionThresholds() {
        val t0 = 1_000_000_000L
        assertTrue(FrameAgeGate.check(listOf("tap"), t0, t0 + 1_200_000_000L).fresh)
        val staleTap = FrameAgeGate.check(listOf("tap"), t0, t0 + 1_201_000_000L)
        assertFalse(staleTap.fresh)
        assertEquals("stale_frame", staleTap.reason)

        assertTrue(FrameAgeGate.check(listOf("scroll"), t0, t0 + 2_400_000_000L).fresh)
        assertFalse(FrameAgeGate.check(listOf("scroll"), t0, t0 + 2_501_000_000L).fresh)
    }

    @Test
    fun idempotencyCacheDedupesAndExpires() {
        var now = 100L
        val cache = ToolIdempotencyCache(maxEntries = 2, ttlMs = 500L, clockMs = { now })
        cache.put("call_1", "executed")
        assertEquals("executed", cache.get("call_1")?.summary)
        now = 700L
        assertNull(cache.get("call_1"))
    }

    @Test
    fun latencyTrackerComputesExactPercentilesAndCompactChip() {
        val tracker = LatencyTracker(windowSize = 100)
        for (i in 1L..100L) tracker.record("decision", i)
        tracker.record("frameAgeAtDispatch", 180L)
        tracker.recordStaleReject()
        tracker.recordSkippedFrame()

        val summary = tracker.summary()
        assertEquals(50L, summary.decision.p50Ms)
        assertEquals(95L, summary.decision.p95Ms)
        assertEquals(99L, summary.decision.p99Ms)
        assertEquals(1, summary.staleRejects)
        assertEquals(1, summary.skippedUnchangedFrames)
        assertEquals("p95 95ms · 180ms", summary.compactChipText)
    }

    @Test
    fun frameDiffDetectsChangesAndTransientRingBoundsEntries() {
        val blank = IntArray(160 * 90) { 0xFF101010.toInt() }
        val same = IntArray(160 * 90) { 0xFF111111.toInt() }
        val changed = IntArray(160 * 90) { 0xFFEEEEEE.toInt() }
        val s1 = FrameDiff.computeSignatureFromArgb(blank, 160, 90)
        val s2 = FrameDiff.computeSignatureFromArgb(same, 160, 90)
        val s3 = FrameDiff.computeSignatureFromArgb(changed, 160, 90)
        assertFalse(FrameDiff.hasChanged(s1, s2))
        assertTrue(FrameDiff.hasChanged(s1, s3))

        val ring = TransientEventRing(maxEntries = 2)
        ring.push("toast", "First")
        ring.push("toast", "Second")
        ring.push("error", "Third")
        assertEquals(listOf("Second", "Third"), ring.recent(5).map { it.text })
    }
}
