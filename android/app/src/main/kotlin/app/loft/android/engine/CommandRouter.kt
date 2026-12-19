package app.loft.android.engine

import app.loft.android.core.GlobalNavAction
import app.loft.android.core.LoftStep
import app.loft.android.service.UiNode
import app.loft.android.service.UiSnapshot
import app.loft.android.service.UiTreeFilter

/**
 * Spoken session control signals handled locally without touching the network or LLM.
 */
enum class ControlSignal {
    USER_TAKEOVER,
    RESUME_LOFT,
}

sealed interface VoiceSignal {
    data object Retry : VoiceSignal
    data object Continue : VoiceSignal
    data object Skip : VoiceSignal
    data class Remember(val text: String) : VoiceSignal
    data class Forget(val query: String) : VoiceSignal
    data object WhatDoYouKnow : VoiceSignal
}

/**
 * Result of routing a user command through Loft's 3-Tier Speed Engine.
 */
sealed interface RouteDecision {
    data class Control(val signal: ControlSignal) : RouteDecision

    data class Tier0(
        val steps: List<LoftStep>,
        val spokenReply: String,
    ) : RouteDecision

    data class Tier1(
        val step: LoftStep.ClickNode,
        val matchedNode: UiNode,
    ) : RouteDecision

    data class Tier2(val prompt: String) : RouteDecision
}

/**
 * Pure JVM 3-Tier command router:
 * - Control: immediate spoken handoff (user takeover / resume Loft)
 * - Tier 0 (<20 ms): local deterministic NL & EN navigation, scroll, app launch, and typing
 * - Tier 1 (<60 ms): local unambiguous UI-node click against the active Accessibility tree
 * - Tier 2: escalation to LLM / Vision when intent is ambiguous or requires reasoning
 */
object CommandRouter {
    private const val MAX_LABEL_LENGTH = 96
    private const val MAX_APP_QUERY_LENGTH = 48

    private val REMEMBER_REGEX = Regex(
        """^(?:loft\s+|hey\s+loft\s+)?(?:onthoud\s+dat|remember\s+that|onthoud|remember)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )
    private val FORGET_REGEX = Regex(
        """^(?:loft\s+|hey\s+loft\s+)?(?:vergeet\s+dat|vergeet|forget\s+that|forget)\s+(.+)$""",
        RegexOption.IGNORE_CASE,
    )

    fun matchVoiceSignal(rawInput: String): VoiceSignal? {
        val clean = rawInput.trim().replace(Regex("""\s+"""), " ")
        if (clean.isEmpty()) return null
        val lower = clean.lowercase().trimEnd('.', '!', '?')
        return when (lower) {
            "opnieuw", "probeer opnieuw", "nog een keer", "try again", "retry" -> VoiceSignal.Retry
            "verder", "ga verder", "doorgaan", "continue" -> VoiceSignal.Continue
            "sla over", "overslaan", "skip", "skip that" -> VoiceSignal.Skip
            "wat weet je nog", "wat heb je onthouden", "what do you remember" -> VoiceSignal.WhatDoYouKnow
            else -> {
                REMEMBER_REGEX.matchEntire(clean)?.groupValues?.getOrNull(1)?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { return VoiceSignal.Remember(it) }
                FORGET_REGEX.matchEntire(clean)?.groupValues?.getOrNull(1)?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { return VoiceSignal.Forget(it) }
                null
            }
        }
    }
    private const val MAX_APP_QUERY_WORDS = 3
    private const val COMPLEX_PROMPT_MIN_CHARS = 140
    private const val COMPLEX_PROMPT_MIN_WORDS = 24

    private val complexAnalyticalPattern = Regex(
        """\b(?:vergelijk\w*|analyseer\w*|analyse|vat\s+samen|samenvat\w*|leg\s+uit|uitleg|waarom|bereken\w*|beoordeel\w*|voor-?\s*en\s+nadelen|verschil\s+tussen|onderzoek\w*|strategie|architectuur|debug\w*|refactor\w*|code|compare\w*|analy[sz]e\w*|analysis|summari[sz]e\w*|summary|explain\w*|why|calculate\w*|evaluate\w*|review\w*|pros\s+and\s+cons|difference\s+between|research\w*|strategy|architecture)\b|\bvat\b.+\bsamen\b|\bleg\b.+\buit\b""",
        RegexOption.IGNORE_CASE,
    )
    private val multiStepPlanPattern = Regex(
        """\b(?:stap\s+voor\s+stap|step\s+by\s+step|en\s+daarna|vervolgens|and\s+then|after\s+that|followed\s+by)\b|\b(?:eerst\b.+\bdan|first\b.+\bthen)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val multiSentenceSplitPattern = Regex("""[.!?]+\s+""")

    private val leadingWakePrefix = Regex(
        """^(?:(?:hey|h[eé]|ok[eé]|okay|ok|hallo|hi)\s*,?\s+)?loft\s*[,:]?\s+""",
        RegexOption.IGNORE_CASE,
    )
    private val leadingModalPrefix = Regex(
        """^(?:(?:please|alsjeblieft),?\s+)?(?:(?:can|could)\s+you|(?:kun|wil)\s+je)\s+""",
        RegexOption.IGNORE_CASE,
    )
    private val leadingPolitePrefix = Regex("""^(?:please|alsjeblieft),?\s+""", RegexOption.IGNORE_CASE)
    private val trailingPoliteSuffix = Regex("""(?:\s*,\s*|\s+)(?:please|alsjeblieft)$""", RegexOption.IGNORE_CASE)
    private val trailingPunctuation = Regex("""[.!?]+$""")
    private val multiWhitespace = Regex("""\s+""")

    private val typePattern = Regex("""^(typ|type)[ \t]+([\s\S]+)$""", RegexOption.IGNORE_CASE)
    private val openPrefixPattern = Regex(
        """^open(?:\s+up)?(?:\s+(?:de|het|mijn|the|my))?\s+(.+?)(?:\s+app)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val openDutchSuffixPattern = Regex(
        """^(?:(?:de|het|mijn)\s+)?(.+?)(?:\s+app)?\s+openen$""",
        RegexOption.IGNORE_CASE,
    )
    private val compoundClausePattern = Regex(
        """\b(?:en|and|then|dan|om|van|in|over|met|op|uit|naar|bij|voor|from|about|with|inside|on|of|to|for|by)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val clickNodePatterns = listOf(
        Regex("""^(?:klik|tik)\s+op\s+(.+)$""", RegexOption.IGNORE_CASE),
        Regex("""^(?:click|tap)(?:\s+on)?\s+(.+)$""", RegexOption.IGNORE_CASE),
    )
    private val leadingArticlePattern = Regex("""^(?:de|het|the)\s+(.+)$""", RegexOption.IGNORE_CASE)

    private val takeoverPhrases = setOf(
        "stop",
        "stoppen",
        "pauze",
        "pauzeer",
        "pause",
        "ik neem het over",
        "ik neem over",
        "i take over",
        "i'll take over",
        "i will take over",
    )

    private val resumePhrases = setOf(
        "ga door",
        "doorgaan",
        "neem maar over",
        "neem over",
        "loft neem over",
        "loft neem maar over",
        "resume",
        "continue",
        "take over",
        "loft take over",
    )

    fun route(input: String, snapshot: UiSnapshot?): RouteDecision {
        return route(input, snapshot?.nodes.orEmpty())
    }

    fun route(input: String, nodes: List<UiNode> = emptyList()): RouteDecision {
        val rawTrimmed = input.trim()
        if (rawTrimmed.isEmpty()) {
            return RouteDecision.Tier2("")
        }

        // Check spoken control handoff before and after wake-prefix stripping
        // so "loft neem over" and "hey loft, stop!" both resolve deterministically.
        matchControl(normalizePhrase(rawTrimmed))?.let { return RouteDecision.Control(it) }

        val withoutPrefixes = stripPrefixes(rawTrimmed)
        val normalized = normalizePhrase(withoutPrefixes)
        matchControl(normalized)?.let { return RouteDecision.Control(it) }

        // Direct typing preserves exact user casing and trailing punctuation.
        matchDirectType(withoutPrefixes)?.let { return it }

        // Tier 0: Navigation & Scroll (NL & EN).
        matchNavigation(normalized)?.let { return it }
        matchScroll(normalized)?.let { return it }

        // Tier 0: Local app launch (using prefix-stripped text with preserved app casing).
        val cleanPreserved = cleanPreservedCase(withoutPrefixes)
        matchOpenApp(cleanPreserved)?.let { return it }

        // Tier 1: Unambiguous UI-node click via Accessibility tree.
        matchTier1Click(cleanPreserved, nodes)?.let { return it }

        // Tier 2: Escalate to LLM / Vision.
        return RouteDecision.Tier2(rawTrimmed)
    }

    /**
     * Pure JVM complexity classifier so `google-ultra-auto` escalates analytical, comparison,
     * summary, code/debug, multi-step, or long NL/EN prompts to `gemini-4-carbon`, while keeping
     * short everyday actions on fast `gemini-4-neon`.
     */
    fun isComplexReasoningPrompt(prompt: String): Boolean {
        val clean = prompt.trim().replace(multiWhitespace, " ")
        if (clean.isEmpty()) return false
        if (clean.length >= COMPLEX_PROMPT_MIN_CHARS) return true
        val wordCount = clean.split(' ').count { it.isNotEmpty() }
        if (wordCount >= COMPLEX_PROMPT_MIN_WORDS) return true
        if (complexAnalyticalPattern.containsMatchIn(clean)) return true
        if (multiStepPlanPattern.containsMatchIn(clean)) return true
        if (clean.length >= 60 && (clean.contains(';') || multiSentenceSplitPattern.findAll(clean).count() >= 2)) {
            return true
        }
        return false
    }

    /**
     * Strips optional wake words and polite/modal prefixes ("hey loft,", "loft,", "kun je",
     * "wil je", "can you", "could you", "alsjeblieft", "please") while preserving payload casing.
     */
    fun stripPrefixes(input: String): String {
        var current = input.trim()
        repeat(4) {
            val next = current
                .replace(leadingWakePrefix, "")
                .replace(leadingModalPrefix, "")
                .replace(leadingPolitePrefix, "")
                .trimStart()
            if (next == current) return current
            current = next
        }
        return current
    }

    private fun normalizePhrase(input: String): String {
        return cleanPreservedCase(input).lowercase()
    }

    private fun cleanPreservedCase(input: String): String {
        return input
            .trim()
            .replace(trailingPunctuation, "")
            .trim()
            .replace(trailingPoliteSuffix, "")
            .trim()
            .replace(trailingPunctuation, "")
            .trim()
            .replace(multiWhitespace, " ")
    }

    private fun matchControl(phrase: String): ControlSignal? {
        if (phrase in takeoverPhrases) return ControlSignal.USER_TAKEOVER
        if (phrase in resumePhrases) return ControlSignal.RESUME_LOFT
        return null
    }

    private fun matchDirectType(prefixStripped: String): RouteDecision.Tier0? {
        val match = typePattern.matchEntire(prefixStripped) ?: return null
        val verb = match.groupValues[1].lowercase()
        val payload = match.groupValues[2]
        if (payload.trim().isEmpty()) return null
        val reply = if (verb == "type") "Typed." else "Getypt."
        return RouteDecision.Tier0(
            steps = listOf(LoftStep.TypeText(payload)),
            spokenReply = reply,
        )
    }

    private fun matchNavigation(phrase: String): RouteDecision.Tier0? = when (phrase) {
        "ga terug", "terug" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.GlobalNav(GlobalNavAction.BACK)),
            spokenReply = "Terug.",
        )

        "back", "go back" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.GlobalNav(GlobalNavAction.BACK)),
            spokenReply = "Going back.",
        )

        "startscherm", "ga naar home", "ga naar startscherm" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.GlobalNav(GlobalNavAction.HOME)),
            spokenReply = "Naar startscherm.",
        )

        "home", "go home", "home screen" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.GlobalNav(GlobalNavAction.HOME)),
            spokenReply = "Going home.",
        )

        "recente apps", "open recente apps" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.GlobalNav(GlobalNavAction.RECENTS)),
            spokenReply = "Recente apps.",
        )

        "recents", "recent apps", "open recents" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.GlobalNav(GlobalNavAction.RECENTS)),
            spokenReply = "Opening recents.",
        )

        "meldingen", "toon meldingen", "open meldingen" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.GlobalNav(GlobalNavAction.NOTIFICATIONS)),
            spokenReply = "Meldingen.",
        )

        "notifications", "show notifications", "open notifications" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.GlobalNav(GlobalNavAction.NOTIFICATIONS)),
            spokenReply = "Opening notifications.",
        )

        else -> null
    }

    private fun matchScroll(phrase: String): RouteDecision.Tier0? = when (phrase) {
        "scroll omlaag", "naar beneden", "scroll naar beneden" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.Swipe(500, 760, 500, 260, 280L)),
            spokenReply = "Scroll omlaag.",
        )

        "scroll down" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.Swipe(500, 760, 500, 260, 280L)),
            spokenReply = "Scrolling down.",
        )

        "scroll omhoog", "naar boven", "scroll naar boven" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.Swipe(500, 260, 500, 760, 280L)),
            spokenReply = "Scroll omhoog.",
        )

        "scroll up" -> RouteDecision.Tier0(
            steps = listOf(LoftStep.Swipe(500, 260, 500, 760, 280L)),
            spokenReply = "Scrolling up.",
        )

        else -> null
    }

    private fun matchOpenApp(cleanPreserved: String): RouteDecision.Tier0? {
        val prefixMatch = openPrefixPattern.matchEntire(cleanPreserved)
        val suffixMatch = if (prefixMatch == null) openDutchSuffixPattern.matchEntire(cleanPreserved) else null
        val match = prefixMatch ?: suffixMatch ?: return null

        val query = match.groupValues[1].trim()
        if (query.isEmpty() || query.length > MAX_APP_QUERY_LENGTH) return null
        if (query.any { it.isISOControl() }) return null
        val words = query.split(' ').filter { it.isNotEmpty() }
        if (words.size > MAX_APP_QUERY_WORDS) return null
        if (compoundClausePattern.containsMatchIn(query)) return null

        return RouteDecision.Tier0(
            steps = listOf(LoftStep.OpenApp(query)),
            spokenReply = "Open $query.",
        )
    }

    private fun matchTier1Click(
        cleanPreserved: String,
        nodes: List<UiNode>,
    ): RouteDecision.Tier1? {
        if (nodes.isEmpty()) return null
        val rawLabel = extractClickTargetLabel(cleanPreserved) ?: return null

        val directMatch = UiTreeFilter.findUniqueMatch(nodes, rawLabel)
        val matched = directMatch ?: run {
            // Only retry without leading article ("de"/"het"/"the") when the raw label had zero hits,
            // so an ambiguous multi-match is never silently narrowed.
            val articleMatch = leadingArticlePattern.matchEntire(rawLabel)
            if (articleMatch != null && !hasAnyMatch(nodes, rawLabel)) {
                UiTreeFilter.findUniqueMatch(nodes, articleMatch.groupValues[1].trim())
            } else {
                null
            }
        } ?: return null

        val resolvedLabel = matched.text
            .ifBlank { matched.contentDescription }
            .ifBlank { rawLabel }

        return RouteDecision.Tier1(
            step = LoftStep.ClickNode(nodeId = matched.id, label = resolvedLabel),
            matchedNode = matched,
        )
    }

    private fun extractClickTargetLabel(cleanPreserved: String): String? {
        for (pattern in clickNodePatterns) {
            val match = pattern.matchEntire(cleanPreserved) ?: continue
            val label = match.groupValues[1].trim().replace(multiWhitespace, " ")
            if (label.isEmpty() || label.length > MAX_LABEL_LENGTH) return null
            if (label.any { it.isISOControl() }) return null
            return label
        }
        return null
    }

    private fun hasAnyMatch(nodes: List<UiNode>, query: String): Boolean {
        val needle = query.trim()
        if (needle.isEmpty()) return false
        return nodes.any { node ->
            node.text.contains(needle, ignoreCase = true) ||
                node.contentDescription.contains(needle, ignoreCase = true)
        }
    }
}
