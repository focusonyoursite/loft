package app.loft.android.core

data class SessionState(
    val epoch: Long,
    val userTookOver: Boolean,
    val isSecureWindow: Boolean,
    val activePackage: String,
)

sealed interface GuardOutcome {
    data object Approved : GuardOutcome
    data class Rejected(val reason: String) : GuardOutcome
}

/**
 * Validates full action batches before execution, rechecks live state between steps,
 * and classifies destructive/sensitive actions for explicit user approval.
 */
object ActionGuard {
    const val MAX_BATCH_STEPS = 8
    const val COORD_MIN = 0
    const val COORD_MAX = 1000
    const val MAX_TYPE_CHARS = 500
    const val MAX_WAIT_MS = 5000L
    const val MIN_SWIPE_MS = 50L
    const val MAX_SWIPE_MS = 3000L

    private val destructiveWords = listOf(
        "betaal",
        "pay",
        "koop",
        "buy",
        "verwijder",
        "delete",
        "wis",
        "remove",
        "bevestig bestelling",
        "transfer",
        "overmaken",
    )

    private val sensitiveWords = listOf(
        "verzend",
        "stuur",
        "send",
        "plaats",
        "post",
        "deel",
        "share",
    )

    fun validateBatch(steps: List<LoftStep>, state: SessionState): GuardOutcome {
        if (steps.isEmpty()) return GuardOutcome.Rejected("Batch cannot be empty.")
        if (steps.size > MAX_BATCH_STEPS) {
            return GuardOutcome.Rejected("Batch exceeds maximum of $MAX_BATCH_STEPS steps.")
        }
        if (state.userTookOver) {
            return GuardOutcome.Rejected("Paused: user took over.")
        }
        if (state.isSecureWindow) {
            return GuardOutcome.Rejected("Blocked: active window is marked FLAG_SECURE.")
        }

        for ((index, step) in steps.withIndex()) {
            val stepError = validateStep(step)
            if (stepError != null) {
                return GuardOutcome.Rejected("Step ${index + 1}: $stepError")
            }
        }
        return GuardOutcome.Approved
    }

    fun recheckBeforeStep(
        expectedEpoch: Long,
        expectedPackage: String?,
        step: LoftStep,
        state: SessionState,
    ): GuardOutcome {
        if (state.userTookOver) return GuardOutcome.Rejected("Paused: user took over.")
        if (state.epoch != expectedEpoch) return GuardOutcome.Rejected("Cancelled: session epoch changed.")
        if (state.isSecureWindow) return GuardOutcome.Rejected("Blocked: target window is FLAG_SECURE.")

        val allowsPackageSwitch = step is LoftStep.OpenApp || step is LoftStep.GlobalNav
        if (!allowsPackageSwitch && !expectedPackage.isNullOrBlank() && state.activePackage.isNotBlank()) {
            if (state.activePackage != expectedPackage) {
                return GuardOutcome.Rejected("Paused: foreground app changed to ${state.activePackage}.")
            }
        }
        return GuardOutcome.Approved
    }

    fun classifyRisk(steps: List<LoftStep>, targetLabels: List<String> = emptyList()): ActionRisk {
        val textPool = buildList {
            for (step in steps) {
                when (step) {
                    is LoftStep.ClickNode -> add(step.label)
                    is LoftStep.TypeText -> add(step.text)
                    is LoftStep.OpenApp -> add(step.query)
                    else -> Unit
                }
            }
            addAll(targetLabels)
        }.joinToString(" ").lowercase()

        if (destructiveWords.any { containsKeyword(textPool, it) }) {
            return ActionRisk.DESTRUCTIVE
        }
        if (sensitiveWords.any { containsKeyword(textPool, it) }) {
            return ActionRisk.SENSITIVE
        }
        return ActionRisk.SAFE
    }

    private fun validateStep(step: LoftStep): String? = when (step) {
        is LoftStep.Tap -> validatePoint(step.x, step.y)
        is LoftStep.DoubleTap -> validatePoint(step.x, step.y)
        is LoftStep.LongPress -> validatePoint(step.x, step.y)
        is LoftStep.Swipe -> {
            validatePoint(step.x1, step.y1)
                ?: validatePoint(step.x2, step.y2)
                ?: if (step.durationMs !in MIN_SWIPE_MS..MAX_SWIPE_MS) {
                    "Swipe duration must be between $MIN_SWIPE_MS and $MAX_SWIPE_MS ms."
                } else {
                    null
                }
        }
        is LoftStep.TypeText -> {
            when {
                step.text.isEmpty() -> "TypeText cannot be empty."
                step.text.length > MAX_TYPE_CHARS -> "TypeText exceeds $MAX_TYPE_CHARS characters."
                step.text.any { it.code in 0..31 && it != '\n' && it != '\t' } -> {
                    "TypeText contains disallowed control characters."
                }
                else -> null
            }
        }
        is LoftStep.ClickNode -> {
            if (step.nodeId.isBlank() && step.label.isBlank()) {
                "ClickNode requires nodeId or label."
            } else {
                null
            }
        }
        is LoftStep.OpenApp -> {
            if (step.query.isBlank()) "OpenApp requires app query." else null
        }
        is LoftStep.Wait -> {
            if (step.durationMs !in 1L..MAX_WAIT_MS) {
                "Wait duration must be between 1 and $MAX_WAIT_MS ms."
            } else {
                null
            }
        }
        is LoftStep.GlobalNav -> null
    }

    private fun validatePoint(x: Int, y: Int): String? {
        if (x !in COORD_MIN..COORD_MAX || y !in COORD_MIN..COORD_MAX) {
            return "Coordinates ($x, $y) outside normalized range $COORD_MIN..$COORD_MAX."
        }
        return null
    }

    private fun containsKeyword(haystack: String, word: String): Boolean {
        return Regex("""\b${Regex.escape(word)}\b""", RegexOption.IGNORE_CASE).containsMatchIn(haystack)
    }
}
