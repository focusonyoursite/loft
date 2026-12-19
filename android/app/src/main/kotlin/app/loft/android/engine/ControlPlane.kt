package app.loft.android.engine

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Skydive-style control plane (pure Kotlin, zero Android imports):
 * - InstructionRevision: cancels stale in-flight plans even if screenshots match identically
 * - FrameAgeGate: per-action monotonic freshness check (1200ms action / 2500ms nav)
 * - ToolIdempotencyCache: call_id dedupe so retries never repeat side effects
 * - LatencyTracker: monotonic p50/p95/p99 per pipeline stage
 * - TransientEventRing: bounded ring buffer for brief toast/notification events
 * - FrameDiff: lightweight 16x9 luma fingerprint to skip unchanged frames
 */
enum class BatchFreshnessKind(val limitMs: Long) {
    ACTION(1_200L),
    NAV(2_500L),
}

data class FrameAgeCheck(
    val fresh: Boolean,
    val frameAgeMs: Long,
    val limitMs: Long,
    val kind: BatchFreshnessKind,
    val reason: String,
)

class InstructionRevision(initial: Long = 1L) {
    private val counter = AtomicLong(initial)

    val current: Long get() = counter.get()

    fun bump(): Long = counter.incrementAndGet()

    fun isCurrent(planRevision: Long): Boolean = planRevision == counter.get()
}

object FrameAgeGate {
    const val ACTION_MAX_AGE_MS = 1_200L
    const val NAV_MAX_AGE_MS = 2_500L

    private val NAV_ACTIONS = setOf("scroll", "swipe", "wait", "open_app", "global")

    fun classify(actionNames: List<String>): BatchFreshnessKind {
        if (actionNames.isEmpty()) return BatchFreshnessKind.ACTION
        return if (actionNames.all { it.lowercase() in NAV_ACTIONS }) {
            BatchFreshnessKind.NAV
        } else {
            BatchFreshnessKind.ACTION
        }
    }

    fun check(
        actionNames: List<String>,
        capturedAtNanos: Long,
        nowNanos: Long = System.nanoTime(),
    ): FrameAgeCheck {
        val kind = classify(actionNames)
        if (capturedAtNanos <= 0L) {
            return FrameAgeCheck(
                fresh = false,
                frameAgeMs = Long.MAX_VALUE,
                limitMs = kind.limitMs,
                kind = kind,
                reason = "missing_capture_timestamp",
            )
        }
        val ageMs = ((nowNanos - capturedAtNanos).coerceAtLeast(0L)) / 1_000_000L
        return FrameAgeCheck(
            fresh = ageMs <= kind.limitMs,
            frameAgeMs = ageMs,
            limitMs = kind.limitMs,
            kind = kind,
            reason = if (ageMs <= kind.limitMs) "ok" else "stale_frame",
        )
    }
}

data class CachedToolOutcome(
    val status: String,
    val summary: String,
    val completedAtMs: Long,
)

class ToolIdempotencyCache(
    private val maxEntries: Int = 128,
    private val ttlMs: Long = 5 * 60 * 1_000L,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val entries = LinkedHashMap<String, CachedToolOutcome>(32, 0.75f, true)

    @Synchronized
    fun get(key: String): CachedToolOutcome? {
        if (key.isBlank()) return null
        val entry = entries[key] ?: return null
        val now = clockMs()
        if (now - entry.completedAtMs > ttlMs) {
            entries.remove(key)
            return null
        }
        return entry
    }

    @Synchronized
    fun put(key: String, summary: String, status: String = "ok") {
        if (key.isBlank()) return
        val now = clockMs()
        entries[key] = CachedToolOutcome(status = status, summary = summary, completedAtMs = now)
        prune(now)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    private fun prune(now: Long) {
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (now - e.value.completedAtMs > ttlMs) {
                it.remove()
            }
        }
        while (entries.size > maxEntries) {
            val oldest = entries.keys.firstOrNull() ?: break
            entries.remove(oldest)
        }
    }
}

data class StagePercentiles(
    val count: Int,
    val p50Ms: Long,
    val p95Ms: Long,
    val p99Ms: Long,
)

data class ControlPlaneMetrics(
    val capture: StagePercentiles,
    val decision: StagePercentiles,
    val review: StagePercentiles,
    val dispatch: StagePercentiles,
    val confirm: StagePercentiles,
    val frameAgeAtDispatch: StagePercentiles,
    val staleRejects: Int,
    val revisionCancels: Int,
    val idempotencyHits: Int,
    val skippedUnchangedFrames: Int,
) {
    val compactChipText: String?
        get() {
            val p95 = decision.p95Ms.takeIf { it > 0L } ?: dispatch.p95Ms.takeIf { it > 0L } ?: return null
            val age = frameAgeAtDispatch.p95Ms
            return if (age > 0L) "p95 ${p95}ms · ${age}ms" else "p95 ${p95}ms"
        }
}

class LatencyTracker(private val windowSize: Int = 200) {
    private val stages = HashMap<String, ArrayDeque<Long>>()
    private val staleRejects = AtomicInteger(0)
    private val revisionCancels = AtomicInteger(0)
    private val idempotencyHits = AtomicInteger(0)
    private val skippedFrames = AtomicInteger(0)

    @Synchronized
    fun record(stage: String, ms: Long) {
        if (stage.isBlank() || ms < 0L) return
        val q = stages.getOrPut(stage) { ArrayDeque() }
        q.addLast(ms)
        while (q.size > windowSize) q.removeFirst()
    }

    fun recordStaleReject() { staleRejects.incrementAndGet() }
    fun recordRevisionCancel() { revisionCancels.incrementAndGet() }
    fun recordIdempotencyHit() { idempotencyHits.incrementAndGet() }
    fun recordSkippedFrame() { skippedFrames.incrementAndGet() }

    @Synchronized
    fun stageStats(stage: String): StagePercentiles {
        val values = stages[stage]?.toList().orEmpty()
        if (values.isEmpty()) return StagePercentiles(0, 0L, 0L, 0L)
        val sorted = values.sorted()
        return StagePercentiles(
            count = sorted.size,
            p50Ms = pickPercentile(sorted, 50),
            p95Ms = pickPercentile(sorted, 95),
            p99Ms = pickPercentile(sorted, 99),
        )
    }

    fun summary(): ControlPlaneMetrics = ControlPlaneMetrics(
        capture = stageStats("capture"),
        decision = stageStats("decision"),
        review = stageStats("review"),
        dispatch = stageStats("dispatch"),
        confirm = stageStats("confirm"),
        frameAgeAtDispatch = stageStats("frameAgeAtDispatch"),
        staleRejects = staleRejects.get(),
        revisionCancels = revisionCancels.get(),
        idempotencyHits = idempotencyHits.get(),
        skippedUnchangedFrames = skippedFrames.get(),
    )

    companion object {
        fun pickPercentile(sorted: List<Long>, p: Int): Long {
            if (sorted.isEmpty()) return 0L
            val rank = ceil((p / 100.0) * sorted.size).toInt() - 1
            return sorted[rank.coerceIn(0, sorted.lastIndex)]
        }
    }
}

data class TransientUiEvent(
    val kind: String,
    val text: String,
    val atMs: Long,
)

class TransientEventRing(private val maxEntries: Int = 16) {
    private val ring = ArrayDeque<TransientUiEvent>(maxEntries)

    @Synchronized
    fun push(kind: String, text: String, atMs: Long = System.nanoTime() / 1_000_000L) {
        val clean = text.trim().take(240)
        if (clean.isEmpty()) return
        ring.addLast(TransientUiEvent(kind = kind.ifBlank { "event" }, text = clean, atMs = atMs))
        while (ring.size > maxEntries) ring.removeFirst()
    }

    @Synchronized
    fun recent(limit: Int = 5): List<TransientUiEvent> =
        ring.takeLast(limit.coerceAtLeast(1))

    @Synchronized
    fun clear() {
        ring.clear()
    }
}

/**
 * Pure-Kotlin 16x9 luma difference detector for skipping unchanged screenshots/frames
 * without retaining full bitmaps in memory.
 */
object FrameDiff {
    const val GRID_W = 16
    const val GRID_H = 9
    const val SIGNATURE_SIZE = GRID_W * GRID_H
    const val DEFAULT_MEAN_ABS_THRESHOLD = 3.0

    fun computeSignatureFromArgb(pixels: IntArray, width: Int, height: Int): IntArray {
        val sig = IntArray(SIGNATURE_SIZE)
        if (width <= 0 || height <= 0 || pixels.isEmpty()) return sig
        for (gy in 0 until GRID_H) {
            val py = ((gy + 0.5) * height / GRID_H).toInt().coerceIn(0, height - 1)
            val rowOffset = py * width
            for (gx in 0 until GRID_W) {
                val px = ((gx + 0.5) * width / GRID_W).toInt().coerceIn(0, width - 1)
                val idx = rowOffset + px
                if (idx in pixels.indices) {
                    val argb = pixels[idx]
                    val r = (argb ushr 16) and 0xFF
                    val g = (argb ushr 8) and 0xFF
                    val b = argb and 0xFF
                    sig[gy * GRID_W + gx] = ((r * 3) + (g * 6) + b) / 10
                }
            }
        }
        return sig
    }

    fun meanAbsDiff(a: IntArray?, b: IntArray?): Double {
        if (a == null || b == null || a.size != b.size || a.isEmpty()) return Double.MAX_VALUE
        var total = 0L
        for (i in a.indices) {
            total += abs(a[i] - b[i])
        }
        return total.toDouble() / a.size.toDouble()
    }

    fun hasChanged(
        previous: IntArray?,
        current: IntArray?,
        threshold: Double = DEFAULT_MEAN_ABS_THRESHOLD,
    ): Boolean = meanAbsDiff(previous, current) >= threshold
}
