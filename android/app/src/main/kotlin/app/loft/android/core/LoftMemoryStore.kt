package app.loft.android.core

import app.loft.android.providers.ProviderJson
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One remembered fact. `deleted` marks an LWW tombstone that still propagates through sync. */
data class MemoryFact(
    val id: String,
    val text: String,
    val updatedAt: Long,
    val deleted: Boolean = false,
)

data class MemoryTurn(
    val id: String,
    val role: String,
    val text: String,
    val at: Long,
)

/** Last-write-wins scalar (active goal / last error). Blank text means "cleared". */
data class MemoryNote(
    val text: String,
    val updatedAt: Long,
)

/** One synced non-secret, non-device-specific preference (LWW by `updatedAt`). */
data class SyncedPref(
    val value: Any,
    val updatedAt: Long,
)

/**
 * Shared memory schema v1 (identical to Loft Desktop `loft-memory.json`).
 */
data class MemorySnapshot(
    val schemaVersion: Int = LoftMemoryStore.SCHEMA_VERSION,
    val deviceId: String = "",
    val updatedAt: Long = 0L,
    val activeGoal: MemoryNote? = null,
    val lastError: MemoryNote? = null,
    val facts: List<MemoryFact> = emptyList(),
    val recentTurns: List<MemoryTurn> = emptyList(),
    val sharedPrefs: Map<String, SyncedPref> = emptyMap(),
) {
    val liveFacts: List<MemoryFact>
        get() = facts.filter { !it.deleted }
}

/**
 * Persistent, secret-redacted assistant memory stored at `filesDir/loft-memory.json`
 * (explicitly excluded from Android backup / device transfer).
 *
 * - max [MAX_FACTS] live facts (older ones become LWW tombstones), max [MAX_TURNS] recent turns
 * - every text is passed through [LoftLog.sanitize] (API keys, bearer tokens, emails never stored)
 * - atomic `0600` write (temp file + rename)
 * - deterministic last-write-wins [merge] so two devices converge regardless of sync order
 *
 * The constructor loads any existing file; [load] can be called again to re-read it.
 */
class LoftMemoryStore(
    private val file: File?,
    deviceId: String? = null,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()
    private val initialDeviceId: String = deviceId?.trim()?.takeIf { it.isNotEmpty() } ?: generateDeviceId()
    private val _snapshot = MutableStateFlow(MemorySnapshot(deviceId = initialDeviceId))
    private var turnSeq = 0

    val snapshot: StateFlow<MemorySnapshot> = _snapshot.asStateFlow()

    val deviceId: String
        get() = _snapshot.value.deviceId

    val factCount: Int
        get() = _snapshot.value.liveFacts.size

    init {
        load()
    }

    fun activeFacts(): List<MemoryFact> =
        _snapshot.value.liveFacts.sortedWith(compareByDescending<MemoryFact> { it.updatedAt }.thenBy { it.id })

    /** Persist one non-secret, non-device-specific preference for LWW sync. */
    fun setPref(key: String, rawValue: Any): Boolean = synchronized(lock) {
        val value = validateSharedPref(key, rawValue) ?: return false
        val prev = _snapshot.value.sharedPrefs[key]
        if (prev != null && prev.value == value) return false
        val at = clock()
        val updated = _snapshot.value.sharedPrefs.toMutableMap()
        updated[key] = SyncedPref(value, at)
        _snapshot.value = _snapshot.value.copy(
            updatedAt = maxOf(_snapshot.value.updatedAt, at),
            sharedPrefs = updated,
        )
        persist(_snapshot.value)
        true
    }

    /** Apply synced non-secret preferences to Android [LoftPrefs] without touching secrets or device-local flags. */
    fun applySharedPrefsTo(prefs: LoftPrefs): Boolean = synchronized(lock) {
        var changed = false
        for ((key, entry) in _snapshot.value.sharedPrefs) {
            when (key) {
                "replyLanguage" -> (entry.value as? String)?.let {
                    if (prefs.replyLanguage != it) { prefs.replyLanguage = it; changed = true }
                }
                "addressStyle" -> (entry.value as? String)?.let {
                    if (prefs.addressStyle != it) { prefs.addressStyle = it; changed = true }
                }
                "handsFree" -> (entry.value as? Boolean)?.let {
                    if (prefs.handsFreeEnabled != it) { prefs.handsFreeEnabled = it; changed = true }
                }
                "autoSwitch" -> (entry.value as? Boolean)?.let {
                    if (prefs.autoSwitchMode != it) { prefs.autoSwitchMode = it; changed = true }
                }
                "elevenLabsVoiceId" -> (entry.value as? String)?.let {
                    if (prefs.elevenLabsVoiceId != it) { prefs.elevenLabsVoiceId = it; changed = true }
                }
                "appThemeId" -> (entry.value as? String)?.let {
                    if (prefs.appThemeId != it) { prefs.appThemeId = it; changed = true }
                }
            }
        }
        changed
    }

    /** Re-reads the memory file (no-op when missing or unreadable). Returns `true` if state changed. */
    fun load(): Boolean = synchronized(lock) {
        val source = file ?: return false
        if (!source.isFile) return false
        val parsed = try {
            parseSnapshot(source.readText(Charsets.UTF_8))
        } catch (t: Throwable) {
            LoftLog.warn(TAG, "Could not read memory file: ${t.javaClass.simpleName}")
            null
        } ?: return false
        val normalized = normalizeSnapshot(parsed).copy(
            deviceId = parsed.deviceId.ifBlank { initialDeviceId },
        )
        if (normalized == _snapshot.value) return false
        _snapshot.value = normalized
        true
    }

    fun remember(text: String): MemoryFact? {
        if (looksSensitive(text)) return null
        val clean = sanitizeText(text, MAX_FACT_CHARS)
        if (!hasMeaningfulContent(clean)) return null
        val now = clock()
        val fact = MemoryFact(id = factId(clean), text = clean, updatedAt = now)
        update { s ->
            val facts = s.facts.filter { it.id != fact.id } + fact
            s.copy(updatedAt = now, facts = capFacts(facts))
        }
        return fact
    }

    /** Tombstones every live fact whose id equals [queryOrId] or whose text contains it. */
    fun forget(queryOrId: String): Int {
        val query = queryOrId.trim()
        if (query.length < MIN_FORGET_QUERY_CHARS) return 0
        val needle = query.lowercase()
        val now = clock()
        var count = 0
        update { s ->
            val facts = s.facts.map { f ->
                if (!f.deleted && (f.id == query || f.text.lowercase().contains(needle))) {
                    count++
                    f.copy(deleted = true, updatedAt = now)
                } else {
                    f
                }
            }
            if (count == 0) s else s.copy(updatedAt = now, facts = capFacts(facts))
        }
        return count
    }

    fun addTurn(role: String, text: String) {
        val cleanRole = role.trim().lowercase()
        if (cleanRole !in ALLOWED_ROLES) return
        val clean = sanitizeText(text, MAX_TURN_CHARS)
        if (clean.isEmpty()) return
        val now = clock()
        update { s ->
            val seq = turnSeq++
            val turn = MemoryTurn(
                id = "$now-${s.deviceId.take(8)}-$seq",
                role = cleanRole,
                text = clean,
                at = now,
            )
            s.copy(updatedAt = now, recentTurns = capTurns(s.recentTurns + turn))
        }
    }

    fun setActiveGoal(text: String?) {
        val now = clock()
        update { s -> s.copy(updatedAt = now, activeGoal = noteFor(s.activeGoal, text, now, MAX_NOTE_CHARS)) }
    }

    fun setLastError(message: String?) {
        val now = clock()
        update { s -> s.copy(updatedAt = now, lastError = noteFor(s.lastError, message, now, MAX_NOTE_CHARS)) }
    }

    /** Wipes facts (as propagating tombstones), turns, goal and error. */
    fun clear() {
        val now = clock()
        update { s ->
            s.copy(
                updatedAt = now,
                activeGoal = noteFor(s.activeGoal, null, now, MAX_NOTE_CHARS),
                lastError = noteFor(s.lastError, null, now, MAX_NOTE_CHARS),
                facts = capFacts(s.facts.map { if (it.deleted) it else it.copy(deleted = true, updatedAt = now) }),
                recentTurns = emptyList(),
            )
        }
    }

    /** Compact, injection-safe context block for the system prompt (empty when nothing is stored). */
    fun formatForPrompt(maxChars: Int = DEFAULT_PROMPT_CHARS): String =
        formatSnapshotForPrompt(_snapshot.value, maxChars)

    fun exportSnapshot(): MemorySnapshot = _snapshot.value

    fun exportJson(): String = toJson(_snapshot.value)

    /** Parses [json] and merges it into local state. Returns `true` when local state changed. */
    fun importJson(json: String): Boolean {
        val remote = parseSnapshot(json) ?: return false
        return merge(remote)
    }

    /** Deterministic LWW merge of a remote snapshot. Returns `true` when local state changed. */
    fun merge(remote: MemorySnapshot): Boolean = synchronized(lock) {
        if (remote.schemaVersion != SCHEMA_VERSION) return false
        val before = _snapshot.value
        val merged = mergeSnapshots(before, normalizeSnapshot(remote))
        if (merged == before) return false
        _snapshot.value = merged
        persist(merged)
        true
    }

    private fun update(transform: (MemorySnapshot) -> MemorySnapshot) {
        synchronized(lock) {
            val before = _snapshot.value
            val after = transform(before)
            if (after != before) {
                _snapshot.value = after
                persist(after)
            }
        }
    }

    private fun persist(snapshot: MemorySnapshot) {
        val target = file ?: return
        try {
            target.parentFile?.mkdirs()
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.writeText(toJson(snapshot), Charsets.UTF_8)
            restrictToOwner(temp)
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Throwable) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            restrictToOwner(target)
        } catch (t: Throwable) {
            LoftLog.warn(TAG, "Could not persist memory file: ${t.javaClass.simpleName}")
        }
    }

    private fun restrictToOwner(f: File) {
        try {
            f.setReadable(false, false)
            f.setWritable(false, false)
            f.setExecutable(false, false)
            f.setReadable(true, true)
            f.setWritable(true, true)
        } catch (_: Throwable) {
            // Best effort; app-private storage is already sandboxed.
        }
    }

    companion object {
        private const val TAG = "memory"
        const val SCHEMA_VERSION = 1
        const val MAX_FACTS = 50
        const val MAX_TURNS = 20
        const val MAX_TOMBSTONES = 100
        const val MAX_FACT_CHARS = 280

        private val SENSITIVE_FACT_REGEX = Regex(
            """\b(?:password|passwd|wachtwoord|passphrase|pin(?:\s*code)?|api[_\s-]?key|secret|bearer|token|sk-[A-Za-z0-9_-]{8,}|AIza[A-Za-z0-9_-]{12,})\b""",
            RegexOption.IGNORE_CASE,
        )

        fun looksSensitive(text: String): Boolean = SENSITIVE_FACT_REGEX.containsMatchIn(text)
        const val MAX_TURN_CHARS = 400
        const val MAX_NOTE_CHARS = 280
        const val MIN_FORGET_QUERY_CHARS = 2
        const val DEFAULT_PROMPT_CHARS = 1_200
        private const val PROMPT_TURNS = 4
        private const val PROMPT_TURN_CHARS = 120

        private val ALLOWED_ROLES = setOf("user", "assistant")
        private val whitespace = Regex("""\s+""")
        private val controlChars = Regex("""[\u0000-\u001F\u007F]""")
        private val placeholders = Regex("""\[(?:REDACTED|EMAIL)]""")
        private val random = SecureRandom()

        fun generateDeviceId(): String {
            val bytes = ByteArray(8)
            random.nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /** Stable id shared with desktop: first 16 hex chars of sha256(trim + collapse-ws + lowercase). */
        fun factId(text: String): String {
            val normalized = text.trim().replace(whitespace, " ").lowercase()
            val digest = MessageDigest.getInstance("SHA-256").digest(normalized.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(16)
        }

        fun sanitizeText(text: String, maxChars: Int): String {
            return LoftLog.sanitize(text)
                .replace(controlChars, " ")
                .replace(whitespace, " ")
                .trim()
                .take(maxChars)
                .trim()
        }

        private fun hasMeaningfulContent(clean: String): Boolean =
            clean.replace(placeholders, "").trim().length >= 2

        private fun noteFor(current: MemoryNote?, text: String?, now: Long, maxChars: Int): MemoryNote? {
            val clean = text?.let { sanitizeText(it, maxChars) }.orEmpty()
            if (clean.isEmpty()) {
                // Only write a clearing tombstone when something was set before.
                return if (current == null || current.text.isEmpty()) current else MemoryNote("", now)
            }
            return MemoryNote(clean, now)
        }

        private fun capFacts(facts: List<MemoryFact>): List<MemoryFact> {
            val order = compareByDescending<MemoryFact> { it.updatedAt }.thenBy { it.id }
            val live = facts.filter { !it.deleted }.sortedWith(order)
            val keptLive = live.take(MAX_FACTS)
            val overflow = live.drop(MAX_FACTS).map { it.copy(deleted = true) }
            val tombstones = (facts.filter { it.deleted } + overflow).sortedWith(order).take(MAX_TOMBSTONES)
            return (keptLive + tombstones).sortedWith(order)
        }

        private fun capTurns(turns: List<MemoryTurn>): List<MemoryTurn> {
            return turns
                .distinctBy { it.id }
                .sortedWith(compareBy<MemoryTurn> { it.at }.thenBy { it.id })
                .takeLast(MAX_TURNS)
        }

        private fun normalizeSnapshot(s: MemorySnapshot): MemorySnapshot {
            val facts = s.facts.mapNotNull { f ->
                val text = sanitizeText(f.text, MAX_FACT_CHARS)
                val id = f.id.trim()
                if (id.isEmpty() || id.length > 64 || (text.isEmpty() && !f.deleted)) null
                else f.copy(id = id, text = text)
            }
            val turns = s.recentTurns.mapNotNull { t ->
                val role = t.role.trim().lowercase()
                val text = sanitizeText(t.text, MAX_TURN_CHARS)
                if (t.id.isBlank() || role !in ALLOWED_ROLES || text.isEmpty()) null
                else t.copy(role = role, text = text)
            }
            return s.copy(
                facts = capFacts(dedupeFacts(facts)),
                recentTurns = capTurns(turns),
                activeGoal = s.activeGoal?.let { it.copy(text = sanitizeText(it.text, MAX_NOTE_CHARS)) },
                lastError = s.lastError?.let { it.copy(text = sanitizeText(it.text, MAX_NOTE_CHARS)) },
            )
        }

        private fun dedupeFacts(facts: List<MemoryFact>): List<MemoryFact> =
            facts.groupBy { it.id }.values.map { group -> group.reduce(::pickFact) }

        private fun pickFact(a: MemoryFact, b: MemoryFact): MemoryFact = when {
            a.updatedAt != b.updatedAt -> if (a.updatedAt > b.updatedAt) a else b
            a.deleted != b.deleted -> if (a.deleted) a else b
            else -> if (a.text >= b.text) a else b
        }

        private fun pickNote(a: MemoryNote?, b: MemoryNote?): MemoryNote? = when {
            a == null -> b
            b == null -> a
            a.updatedAt != b.updatedAt -> if (a.updatedAt > b.updatedAt) a else b
            else -> if (a.text >= b.text) a else b
        }

        private val VOICE_ID_RE = Regex("^[a-zA-Z0-9_-]{8,64}$")
        private val REPLY_LANGS = setOf("nl", "en", "de", "fr", "auto")
        private val ADDRESS_STYLES = setOf("informal", "formal", "direct", "coach")
        private val ELEVEN_MODELS = setOf("eleven_v4_turbo", "eleven_v4", "eleven_flash_v2_5", "eleven_multilingual_v2")

        fun validateSharedPref(key: String, raw: Any?): Any? = when (key) {
            "replyLanguage" -> (raw as? String)?.takeIf { it in REPLY_LANGS }
            "addressStyle" -> (raw as? String)?.takeIf { it in ADDRESS_STYLES }
            "handsFree", "autoSwitch" -> raw as? Boolean
            "elevenLabsVoiceId" -> (raw as? String)?.takeIf { it.isEmpty() || VOICE_ID_RE.matches(it) }
            "elevenLabsVoiceName" -> (raw as? String)?.let { sanitizeText(it, 120) }
            "elevenLabsModel" -> (raw as? String)?.takeIf { it in ELEVEN_MODELS }
            "appThemeId" -> (raw as? String)?.takeIf { it in LoftPrefs.ALLOWED_APP_THEME_IDS }
            else -> null
        }

        private fun pickPref(a: SyncedPref?, b: SyncedPref?): SyncedPref? = when {
            a == null -> b
            b == null -> a
            a.updatedAt != b.updatedAt -> if (a.updatedAt > b.updatedAt) a else b
            else -> if (a.value.toString() >= b.value.toString()) a else b
        }

        /** Pure deterministic LWW merge (commutative: merge(a, b) == merge(b, a) except `deviceId`). */
        fun mergeSnapshots(local: MemorySnapshot, remote: MemorySnapshot): MemorySnapshot {
            val facts = capFacts(dedupeFacts(local.facts + remote.facts))
            val turns = capTurns(local.recentTurns + remote.recentTurns)
            val goal = pickNote(local.activeGoal, remote.activeGoal)
            val error = pickNote(local.lastError, remote.lastError)
            val mergedPrefs = LinkedHashMap<String, SyncedPref>()
            for (k in (local.sharedPrefs.keys + remote.sharedPrefs.keys)) {
                val picked = pickPref(local.sharedPrefs[k], remote.sharedPrefs[k])
                if (picked != null) mergedPrefs[k] = picked
            }
            val candidates = listOf(local.updatedAt, remote.updatedAt) +
                facts.map { it.updatedAt } +
                mergedPrefs.values.map { it.updatedAt } +
                listOfNotNull(goal?.updatedAt, error?.updatedAt)
            return MemorySnapshot(
                schemaVersion = SCHEMA_VERSION,
                deviceId = local.deviceId,
                updatedAt = candidates.max(),
                activeGoal = goal,
                lastError = error,
                facts = facts,
                recentTurns = turns,
                sharedPrefs = mergedPrefs,
            )
        }

        fun formatSnapshotForPrompt(s: MemorySnapshot, maxChars: Int = DEFAULT_PROMPT_CHARS): String {
            val budget = maxChars.coerceAtLeast(0)
            if (budget == 0) return ""
            val lines = ArrayList<String>()
            s.activeGoal?.takeIf { it.text.isNotEmpty() }?.let { lines.add("Active goal: ${it.text}") }
            s.lastError?.takeIf { it.text.isNotEmpty() }?.let { lines.add("Last error: ${it.text}") }
            s.liveFacts
                .sortedWith(compareByDescending<MemoryFact> { it.updatedAt }.thenBy { it.id })
                .forEach { lines.add("- ${it.text}") }
            s.recentTurns.takeLast(PROMPT_TURNS).forEach { t ->
                lines.add("Recent ${t.role}: ${t.text.take(PROMPT_TURN_CHARS)}")
            }
            val out = StringBuilder()
            for (line in lines) {
                val extra = line.length + if (out.isEmpty()) 0 else 1
                if (out.length + extra > budget) break
                if (out.isNotEmpty()) out.append('\n')
                out.append(line)
            }
            return out.toString()
        }

        fun toJson(s: MemorySnapshot): String {
            fun note(n: MemoryNote?): Map<String, Any?>? =
                n?.let { linkedMapOf("text" to it.text, "updatedAt" to it.updatedAt) }
            val root = linkedMapOf<String, Any?>(
                "schemaVersion" to s.schemaVersion,
                "deviceId" to s.deviceId,
                "updatedAt" to s.updatedAt,
                "activeGoal" to note(s.activeGoal),
                "lastError" to note(s.lastError),
                "facts" to s.facts.map { f ->
                    val m = linkedMapOf<String, Any?>("id" to f.id, "text" to f.text, "updatedAt" to f.updatedAt)
                    if (f.deleted) m["deleted"] = true
                    m
                },
                "recentTurns" to s.recentTurns.map { t ->
                    linkedMapOf<String, Any?>("id" to t.id, "role" to t.role, "text" to t.text, "at" to t.at)
                },
                "sharedPrefs" to s.sharedPrefs.entries.associate { (k, v) ->
                    k to linkedMapOf<String, Any?>("value" to v.value, "updatedAt" to v.updatedAt)
                },
            )
            return ProviderJson.stringify(root)
        }

        /** Tolerant parser (accepts string or `{text, updatedAt}` for goal / error). */
        fun parseSnapshot(json: String): MemorySnapshot? {
            val root = ProviderJson.parseObject(json) ?: return null
            val version = ProviderJson.asInt(root["schemaVersion"]) ?: return null
            val updatedAt = ProviderJson.asLong(root["updatedAt"]) ?: 0L

            fun parseNote(value: Any?): MemoryNote? {
                ProviderJson.asString(value)?.let { return MemoryNote(it, updatedAt) }
                val obj = ProviderJson.asObject(value) ?: return null
                val text = ProviderJson.asString(obj["text"]) ?: return null
                return MemoryNote(text, ProviderJson.asLong(obj["updatedAt"]) ?: updatedAt)
            }

            val facts = ProviderJson.asList(root["facts"]).orEmpty().mapNotNull { item ->
                val obj = ProviderJson.asObject(item) ?: return@mapNotNull null
                val id = ProviderJson.asString(obj["id"]) ?: return@mapNotNull null
                val text = ProviderJson.asString(obj["text"]) ?: ""
                MemoryFact(
                    id = id,
                    text = text,
                    updatedAt = ProviderJson.asLong(obj["updatedAt"]) ?: 0L,
                    deleted = ProviderJson.asBoolean(obj["deleted"]) == true,
                )
            }
            val turns = ProviderJson.asList(root["recentTurns"]).orEmpty().mapIndexedNotNull { index, item ->
                val obj = ProviderJson.asObject(item) ?: return@mapIndexedNotNull null
                val at = ProviderJson.asLong(obj["at"]) ?: 0L
                MemoryTurn(
                    id = ProviderJson.asString(obj["id"]) ?: "$at-$index",
                    role = ProviderJson.asString(obj["role"]) ?: return@mapIndexedNotNull null,
                    text = ProviderJson.asString(obj["text"]) ?: return@mapIndexedNotNull null,
                    at = at,
                )
            }
            val sharedPrefs = LinkedHashMap<String, SyncedPref>()
            ProviderJson.asObject(root["sharedPrefs"])?.forEach { (k, rawEntry) ->
                val obj = ProviderJson.asObject(rawEntry) ?: return@forEach
                val valid = validateSharedPref(k, obj["value"]) ?: return@forEach
                sharedPrefs[k] = SyncedPref(valid, ProviderJson.asLong(obj["updatedAt"]) ?: 0L)
            }
            return MemorySnapshot(
                schemaVersion = version,
                deviceId = ProviderJson.asString(root["deviceId"]).orEmpty(),
                updatedAt = updatedAt,
                activeGoal = parseNote(root["activeGoal"]),
                lastError = parseNote(root["lastError"]),
                facts = facts,
                recentTurns = turns,
                sharedPrefs = sharedPrefs,
            )
        }
    }
}
