package app.loft.android.core

import android.content.Context
import android.net.wifi.WifiManager
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.URL
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class SyncState {
    DISABLED,
    UNPAIRED,
    PAIRING,
    IDLE,
    SYNCING,
    ERROR,
    BLOCKED,
}

data class SyncStatus(
    val state: SyncState = SyncState.UNPAIRED,
    val message: String = "Niet gekoppeld",
    val peerName: String? = null,
    val lastSyncAt: Long? = null,
    val pairingCode: String? = null,
)

data class PairingPayload(
    val code: String,
    val host: String,
    val port: Int,
)

data class DiscoveredPeer(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val pairingOpen: Boolean,
    val seenAtMs: Long,
)

interface MemoryTransport {
    fun start()
    fun stop()
    suspend fun syncNow(): SyncStatus
    suspend fun pair(code: String, host: String? = null, port: Int? = null): SyncStatus
    fun status(): StateFlow<SyncStatus>
}

/**
 * Pure-crypto helper matching Desktop `app/memory-sync.js` byte-for-byte:
 * - Ephemeral P-256 ECDH with 65-byte uncompressed point encoding
 * - RFC 5869 HKDF-SHA256
 * - AES-256-GCM envelope with AAD + 12-byte IV + 16-byte tag
 * - HMAC-SHA256 request/response signatures with ±60s replay protection
 */
object MemorySyncCrypto {
    const val BEACON_ADDR = "239.255.76.70"
    const val BEACON_PORT = 47670
    const val BEACON_SVC = "_loft-sync._tcp"
    const val TIMESTAMP_WINDOW_MS = 60_000L
    const val MAX_BODY_BYTES = 256 * 1024

    fun parsePairingUri(raw: String?): PairingPayload? {
        if (raw.isNullOrBlank()) return null
        val uri = try {
            java.net.URI(raw.trim())
        } catch (_: Throwable) {
            return null
        }
        if (!"loft".equals(uri.scheme, ignoreCase = true)) return null
        if (!"pair".equals(uri.host, ignoreCase = true)) return null
        val params = (uri.rawQuery ?: return null)
            .split("&")
            .mapNotNull { part ->
                val idx = part.indexOf('=')
                if (idx <= 0) null else part.substring(0, idx) to part.substring(idx + 1)
            }
            .toMap()
        val code = params["c"] ?: return null
        if (code.length != 6 || !code.all { it in '0'..'9' }) return null
        val host = params["h"] ?: return null
        if (!isPrivateLanAddress(host)) return null
        val port = params["p"]?.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return PairingPayload(code = code, host = host, port = port)
    }

    private val rng = SecureRandom()

    fun randomBytes(length: Int): ByteArray = ByteArray(length).also { rng.nextBytes(it) }

    fun toHex(bytes: ByteArray): String {
        val out = CharArray(bytes.size * 2)
        val hex = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(out)
    }

    fun fromHex(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Odd hex length" }
        val out = ByteArray(hex.length / 2)
        for (i in out.indices) {
            val hi = Character.digit(hex[i * 2], 16)
            val lo = Character.digit(hex[i * 2 + 1], 16)
            require(hi >= 0 && lo >= 0) { "Invalid hex character" }
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    fun sha256Hex(bytes: ByteArray): String = toHex(sha256(bytes))

    fun hmacSha256(key: ByteArray, msg: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(msg)
    }

    fun hmacSha256Hex(key: ByteArray, msg: String): String =
        toHex(hmacSha256(key, msg.toByteArray(Charsets.UTF_8)))

    fun timingSafeHexEqual(a: String, b: String): Boolean {
        if (a.isEmpty() || a.length != b.length) return false
        return try {
            MessageDigest.isEqual(fromHex(a), fromHex(b))
        } catch (_: Throwable) {
            false
        }
    }

    /** RFC 5869 HKDF-SHA256 expanding to 32 bytes. */
    fun hkdf32(ikm: ByteArray, salt: ByteArray, info: String): ByteArray {
        val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
        val prk = hmacSha256(effectiveSalt, ikm)
        val infoBytes = info.toByteArray(Charsets.UTF_8)
        val expandInput = ByteArray(infoBytes.size + 1)
        System.arraycopy(infoBytes, 0, expandInput, 0, infoBytes.size)
        expandInput[infoBytes.size] = 0x01
        return hmacSha256(prk, expandInput).copyOf(32)
    }

    data class SyncSubkeys(val encKey: ByteArray, val macKey: ByteArray)

    fun deriveSyncSubkeys(sharedKeyHex: String): SyncSubkeys {
        val k = fromHex(sharedKeyHex)
        val empty = ByteArray(0)
        return SyncSubkeys(
            encKey = hkdf32(k, empty, "loft-sync v1 enc"),
            macKey = hkdf32(k, empty, "loft-sync v1 mac"),
        )
    }

    data class PairingKeyResult(val keyHex: String, val transcriptHashHex: String)

    fun derivePairingSharedKey(
        z: ByteArray,
        joinerId: String,
        hostId: String,
        joinerEpubHex: String,
        hostEpubHex: String,
        joinerNonceHex: String,
        hostNonceHex: String,
    ): PairingKeyResult {
        val transcript = "loft-pair-v1|$joinerId|$hostId|$joinerEpubHex|$hostEpubHex|$joinerNonceHex|$hostNonceHex"
        val salt = sha256(transcript.toByteArray(Charsets.UTF_8))
        val key = hkdf32(z, salt, "loft-sync v1 key")
        return PairingKeyResult(keyHex = toHex(key), transcriptHashHex = toHex(salt))
    }

    fun computePairProof(code: String, role: String, transcriptHashHex: String, keyHex: String): String =
        hmacSha256Hex(code.toByteArray(Charsets.US_ASCII), "$role|$transcriptHashHex|$keyHex")

    fun signMessage(macKey: ByteArray, ts: String, label: String, target: String, bodyBytes: ByteArray): String =
        hmacSha256Hex(macKey, "$ts\n$label\n$target\n${sha256Hex(bodyBytes)}")

    private fun p256Spec(): ECParameterSpec {
        val params = AlgorithmParameters.getInstance("EC")
        params.init(ECGenParameterSpec("secp256r1"))
        return params.getParameterSpec(ECParameterSpec::class.java)
    }

    private fun bigIntToFixed32(value: BigInteger): ByteArray {
        val raw = value.toByteArray()
        val out = ByteArray(32)
        if (raw.size <= 32) {
            System.arraycopy(raw, 0, out, 32 - raw.size, raw.size)
        } else {
            System.arraycopy(raw, raw.size - 32, out, 0, 32)
        }
        return out
    }

    fun encodeUncompressedPoint(pub: ECPublicKey): ByteArray {
        val x = bigIntToFixed32(pub.w.affineX)
        val y = bigIntToFixed32(pub.w.affineY)
        val out = ByteArray(65)
        out[0] = 0x04
        System.arraycopy(x, 0, out, 1, 32)
        System.arraycopy(y, 0, out, 33, 32)
        return out
    }

    fun decodeUncompressedPoint(bytes: ByteArray): ECPublicKey {
        require(bytes.size == 65 && bytes[0] == 0x04.toByte()) { "Invalid uncompressed P-256 point" }
        val x = BigInteger(1, bytes.copyOfRange(1, 33))
        val y = BigInteger(1, bytes.copyOfRange(33, 65))
        val spec = ECPublicKeySpec(ECPoint(x, y), p256Spec())
        return KeyFactory.getInstance("EC").generatePublic(spec) as ECPublicKey
    }

    fun generateEphemeralKeyPair(): java.security.KeyPair {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"), rng)
        return kpg.generateKeyPair()
    }

    fun computeEcdhSecret(privateKey: java.security.PrivateKey, peerPubBytes: ByteArray): ByteArray {
        val peerPub = decodeUncompressedPoint(peerPubBytes)
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(privateKey)
        ka.doPhase(peerPub, true)
        return ka.generateSecret()
    }

    fun encryptEnvelope(plaintextJson: String, encKey: ByteArray, aad: String): String {
        val iv = randomBytes(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(encKey, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        val ct = cipher.doFinal(plaintextJson.toByteArray(Charsets.UTF_8))
        return """{"v":1,"iv":"${toHex(iv)}","ct":"${toHex(ct)}"}"""
    }

    fun decryptEnvelope(envelopeJson: String, encKey: ByteArray, aad: String): String {
        val vMatch = Regex(""""v"\s*:\s*(\d+)""").find(envelopeJson)?.groupValues?.getOrNull(1)?.toIntOrNull()
        require(vMatch == 1) { "Invalid envelope version" }
        val ivHex = Regex(""""iv"\s*:\s*"([0-9a-fA-F]+)"""").find(envelopeJson)?.groupValues?.getOrNull(1)
            ?: throw IllegalArgumentException("Missing IV")
        val ctHex = Regex(""""ct"\s*:\s*"([0-9a-fA-F]+)"""").find(envelopeJson)?.groupValues?.getOrNull(1)
            ?: throw IllegalArgumentException("Missing ciphertext")
        val iv = fromHex(ivHex)
        val ct = fromHex(ctHex)
        require(iv.size == 12 && ct.size >= 16) { "Malformed sync envelope" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(encKey, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD(aad.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    fun isPrivateLanAddress(address: String?): Boolean {
        val ip = address?.trim()?.removePrefix("::ffff:")?.lowercase().orEmpty()
        if (ip == "127.0.0.1" || ip == "::1" || ip == "localhost") return true
        val parts = ip.split(".")
        if (parts.size != 4) return false
        val nums = parts.map { it.toIntOrNull() ?: return false }
        if (nums.any { it < 0 || it > 255 }) return false
        val (a, b) = nums
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254)
    }
}

/**
 * Automatic zero-cloud encrypted Wi-Fi memory sync client for Loft Android.
 * Discovers Desktop Loft peers via UDP multicast beacon `239.255.76.70:47670`,
 * pairs once with a 6-digit code authenticating ephemeral P-256 ECDH, and stores
 * per-peer shared keys exclusively inside [SecretStore] (never in loft-memory.json).
 */
class MemorySyncManager(
    context: Context,
    private val store: LoftMemoryStore,
    private val secretStore: SecretStore,
    private val networkModeProvider: () -> NetworkMode,
    private val mutedProvider: () -> Boolean,
    private val deviceName: String = android.os.Build.MODEL ?: "Loft Android",
) : MemoryTransport {
    private val appContext = context.applicationContext ?: context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow(SyncStatus())
    private val peers = java.util.concurrent.ConcurrentHashMap<String, DiscoveredPeer>()
    private var beaconJob: Job? = null
    private var autoSyncJob: Job? = null
    private var multicastLock: WifiManager.MulticastLock? = null

    val isPaired: Boolean
        get() = listPeerIds().isNotEmpty()

    override fun status(): StateFlow<SyncStatus> = _status.asStateFlow()

    private fun isAllowed(): Boolean {
        if (mutedProvider()) return false
        val mode = networkModeProvider()
        return mode != NetworkMode.AIR_GAPPED && mode != NetworkMode.LOCAL_ONLY
    }

    private fun listPeerIds(): List<String> =
        secretStore.readKey(KEY_PEER_INDEX)
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && !secretStore.readKey(peerKeyName(it)).isNullOrBlank() }
            .orEmpty()

    private fun savePeerKey(peerId: String, peerName: String, keyHex: String, host: String? = null, port: Int? = null) {
        secretStore.saveKey(peerKeyName(peerId), keyHex)
        val updated = (listPeerIds() + peerId).distinct().joinToString(",")
        secretStore.saveKey(KEY_PEER_INDEX, updated)
        secretStore.saveKey(peerNameKey(peerId), peerName.take(64))
        if (!host.isNullOrBlank() && port != null && port in 1..65535 && MemorySyncCrypto.isPrivateLanAddress(host)) {
            secretStore.saveKey(peerHostKey(peerId), host.trim())
            secretStore.saveKey(peerPortKey(peerId), port.toString())
        }
    }

    private fun hydratePersistedPeers() {
        for (id in listPeerIds()) {
            if (peers.containsKey(id)) continue
            val host = secretStore.readKey(peerHostKey(id))?.trim().orEmpty()
            val port = secretStore.readKey(peerPortKey(id))?.toIntOrNull() ?: 0
            if (host.isNotEmpty() && port in 1..65535 && MemorySyncCrypto.isPrivateLanAddress(host)) {
                val name = secretStore.readKey(peerNameKey(id))?.takeIf { it.isNotBlank() } ?: "Loft Desktop"
                peers[id] = DiscoveredPeer(id, name, host, port, false, System.currentTimeMillis())
            }
        }
    }

    fun unpair() {
        for (id in listPeerIds()) {
            secretStore.deleteKey(peerKeyName(id))
            secretStore.deleteKey(peerNameKey(id))
            secretStore.deleteKey(peerHostKey(id))
            secretStore.deleteKey(peerPortKey(id))
        }
        secretStore.deleteKey(KEY_PEER_INDEX)
        peers.clear()
        _status.value = SyncStatus(SyncState.UNPAIRED, "Niet gekoppeld")
    }

    override fun start() {
        if (!isAllowed()) {
            _status.value = SyncStatus(SyncState.BLOCKED, "Uit in Privacy-pauze / lokaal-modus")
            return
        }
        if (beaconJob?.isActive == true) return
        hydratePersistedPeers()
        _status.value = if (isPaired) {
            SyncStatus(SyncState.IDLE, "Klaar voor Wi-Fi sync")
        } else {
            SyncStatus(SyncState.UNPAIRED, "Niet gekoppeld")
        }

        beaconJob = scope.launch {
            runBeaconListener()
        }
        autoSyncJob = scope.launch {
            if (isAllowed() && isPaired && peers.isNotEmpty()) {
                syncNow()
            }
            while (isActive) {
                delay(AUTO_SYNC_INTERVAL_MS)
                if (isAllowed() && isPaired && peers.isNotEmpty()) {
                    syncNow()
                }
            }
        }
    }

    override fun stop() {
        beaconJob?.cancel()
        beaconJob = null
        autoSyncJob?.cancel()
        autoSyncJob = null
        releaseMulticastLock()
        _status.value = SyncStatus(
            if (isAllowed()) {
                if (isPaired) SyncState.IDLE else SyncState.UNPAIRED
            } else {
                SyncState.BLOCKED
            },
            if (isAllowed()) "Gestopt" else "Uit in Privacy-pauze",
        )
    }

    override suspend fun pair(code: String, host: String?, port: Int?): SyncStatus = withContext(Dispatchers.IO) {
        if (!isAllowed()) {
            return@withContext SyncStatus(SyncState.BLOCKED, "Sync geblokkeerd door Privacy-pauze of netwerkmodus")
                .also { _status.value = it }
        }
        val cleanCode = code.trim()
        if (!PAIR_CODE_REGEX.matches(cleanCode)) {
            return@withContext SyncStatus(SyncState.ERROR, "Vul een 6-cijferige koppelcode in.")
                .also { _status.value = it }
        }
        val targetPeer = if (!host.isNullOrBlank() && port != null && port in 1..65535) {
            DiscoveredPeer("manual", "Loft Desktop", host.trim(), port, true, System.currentTimeMillis())
        } else {
            peers.values
                .filter { it.pairingOpen }
                .maxByOrNull { it.seenAtMs }
                ?: peers.values.maxByOrNull { it.seenAtMs }
        }
        if (targetPeer == null) {
            return@withContext SyncStatus(SyncState.ERROR, "Geen Loft Desktop gevonden op Wi-Fi. Vul IP:poort in.")
                .also { _status.value = it }
        }
        if (!MemorySyncCrypto.isPrivateLanAddress(targetPeer.host)) {
            return@withContext SyncStatus(SyncState.BLOCKED, "Alleen lokaal Wi-Fi (RFC1918) toegestaan.")
                .also { _status.value = it }
        }

        _status.value = SyncStatus(SyncState.PAIRING, "Koppelen met ${targetPeer.name}…")
        try {
            val kp = MemorySyncCrypto.generateEphemeralKeyPair()
            val joinerEpubHex = MemorySyncCrypto.toHex(
                MemorySyncCrypto.encodeUncompressedPoint(kp.public as ECPublicKey),
            )
            val joinerNonceHex = MemorySyncCrypto.toHex(MemorySyncCrypto.randomBytes(16))
            val step1Req = JSONObject()
                .put("v", 1)
                .put("id", store.deviceId)
                .put("name", deviceName)
                .put("epub", joinerEpubHex)
                .put("nonce", joinerNonceHex)
                .toString()
            val (c1, b1) = httpPost("http://${targetPeer.host}:${targetPeer.port}/pair/1", step1Req, emptyMap())
            if (c1 !in 200..299) {
                return@withContext SyncStatus(SyncState.ERROR, "Koppelverzoek geweigerd (HTTP $c1)")
                    .also { _status.value = it }
            }
            val s1 = JSONObject(String(b1, Charsets.UTF_8))
            val hostId = s1.getString("id")
            val hostName = s1.optString("name", "Loft Desktop")
            val hostEpubHex = s1.getString("epub")
            val hostNonceHex = s1.getString("nonce")
            val session = s1.getString("session")

            val z = MemorySyncCrypto.computeEcdhSecret(kp.private, MemorySyncCrypto.fromHex(hostEpubHex))
            val derived = MemorySyncCrypto.derivePairingSharedKey(
                z,
                store.deviceId,
                hostId,
                joinerEpubHex,
                hostEpubHex,
                joinerNonceHex,
                hostNonceHex,
            )
            val joinerProof = MemorySyncCrypto.computePairProof(cleanCode, "joiner", derived.transcriptHashHex, derived.keyHex)
            val step2Req = JSONObject().put("session", session).put("proof", joinerProof).toString()
            val (c2, b2) = httpPost("http://${targetPeer.host}:${targetPeer.port}/pair/2", step2Req, emptyMap())
            if (c2 !in 200..299) {
                return@withContext SyncStatus(SyncState.ERROR, "Koppelcode onjuist of verlopen (HTTP $c2)")
                    .also { _status.value = it }
            }
            val hostProof = JSONObject(String(b2, Charsets.UTF_8)).getString("proof")
            val expectedHost = MemorySyncCrypto.computePairProof(cleanCode, "host", derived.transcriptHashHex, derived.keyHex)
            if (!MemorySyncCrypto.timingSafeHexEqual(hostProof, expectedHost)) {
                return@withContext SyncStatus(SyncState.ERROR, "Host-verificatie mislukt.")
                    .also { _status.value = it }
            }
            savePeerKey(hostId, hostName, derived.keyHex, targetPeer.host, targetPeer.port)
            peers[hostId] = targetPeer.copy(id = hostId, name = hostName)
            LoftLog.info(TAG, "Paired with LAN peer '$hostName' via ECDH P-256")
            SyncStatus(SyncState.IDLE, "Gekoppeld met $hostName", peerName = hostName)
                .also { _status.value = it }
        } catch (t: Throwable) {
            val safe = LoftLog.sanitize(t.message ?: t.javaClass.simpleName)
            LoftLog.warn(TAG, "LAN pairing failed: $safe")
            SyncStatus(SyncState.ERROR, "Koppelen mislukt: $safe").also { _status.value = it }
        }
    }

    override suspend fun syncNow(): SyncStatus = withContext(Dispatchers.IO) {
        if (!isAllowed()) {
            return@withContext SyncStatus(SyncState.BLOCKED, "Sync geblokkeerd").also { _status.value = it }
        }
        val ids = listPeerIds()
        if (ids.isEmpty()) {
            return@withContext SyncStatus(SyncState.UNPAIRED, "Niet gekoppeld").also { _status.value = it }
        }
        _status.value = _status.value.copy(state = SyncState.SYNCING, message = "Synchroniseren…")
        var syncedName: String? = null
        for (peerId in ids) {
            val peer = peers[peerId] ?: continue
            if (!MemorySyncCrypto.isPrivateLanAddress(peer.host)) continue
            val keyHex = secretStore.readKey(peerKeyName(peerId)) ?: continue
            try {
                if (syncWithPeer(peerId, peer.host, peer.port, keyHex)) {
                    syncedName = peer.name
                }
            } catch (t: Throwable) {
                LoftLog.debug(TAG, "Sync skipped for peer: ${t.javaClass.simpleName}")
            }
        }
        val result = if (syncedName != null) {
            SyncStatus(SyncState.IDLE, "Gesynchroniseerd met $syncedName", peerName = syncedName, lastSyncAt = System.currentTimeMillis())
        } else {
            SyncStatus(SyncState.IDLE, "Wachten op Wi-Fi peer…")
        }
        _status.value = result
        result
    }

    private fun syncWithPeer(peerId: String, host: String, port: Int, keyHex: String): Boolean {
        val subkeys = MemorySyncCrypto.deriveSyncSubkeys(keyHex)
        val ts = System.currentTimeMillis().toString()
        val plaintext = store.exportJson()
        val envelope = MemorySyncCrypto.encryptEnvelope(plaintext, subkeys.encKey, "$ts\nPOST\n/sync")
        val bodyBytes = envelope.toByteArray(Charsets.UTF_8)
        val sig = MemorySyncCrypto.signMessage(subkeys.macKey, ts, "POST", "/sync", bodyBytes)
        val (code, resBytes, resHeaders) = httpPostWithHeaders(
            "http://$host:$port/sync",
            bodyBytes,
            mapOf(
                "Content-Type" to "application/json",
                "X-Loft-Id" to store.deviceId,
                "X-Loft-Ts" to ts,
                "X-Loft-Sig" to sig,
            ),
        )
        if (code !in 200..299) return false
        val resTs = resHeaders["x-loft-ts"] ?: return false
        val resSig = resHeaders["x-loft-sig"] ?: return false
        if (resTs != ts) return false
        val expected = MemorySyncCrypto.signMessage(subkeys.macKey, resTs, "RES", "200", resBytes)
        if (!MemorySyncCrypto.timingSafeHexEqual(resSig, expected)) return false
        val decrypted = MemorySyncCrypto.decryptEnvelope(
            String(resBytes, Charsets.UTF_8),
            subkeys.encKey,
            "$resTs\nRES\n200",
        )
        store.importJson(decrypted)
        store.applySharedPrefsTo(LoftPrefs(appContext))
        LoftLog.info(TAG, "LAN memory sync succeeded with peer=$peerId")
        return true
    }

    private suspend fun runBeaconListener() {
        var socket: MulticastSocket? = null
        try {
            acquireMulticastLock()
            val group = InetAddress.getByName(MemorySyncCrypto.BEACON_ADDR)
            socket = MulticastSocket(MemorySyncCrypto.BEACON_PORT).apply {
                reuseAddress = true
                soTimeout = 4_000
                joinGroup(group)
            }
            val buf = ByteArray(1024)
            while (kotlinx.coroutines.currentCoroutineContext().let { true } && beaconJob?.isActive == true && isAllowed()) {
                try {
                    val pkt = DatagramPacket(buf, buf.size)
                    socket.receive(pkt)
                    val addr = pkt.address?.hostAddress ?: continue
                    if (!MemorySyncCrypto.isPrivateLanAddress(addr)) continue
                    val raw = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                    val json = JSONObject(raw)
                    if (json.optString("svc") != MemorySyncCrypto.BEACON_SVC || json.optInt("v") != 1) continue
                    val id = json.optString("id")
                    val port = json.optInt("port", -1)
                    if (id.isBlank() || id == store.deviceId || port !in 1..65535) continue
                    peers[id] = DiscoveredPeer(
                        id = id,
                        name = json.optString("name", "Loft Desktop").take(64),
                        host = addr,
                        port = port,
                        pairingOpen = json.optBoolean("pair", false),
                        seenAtMs = System.currentTimeMillis(),
                    )
                } catch (_: java.net.SocketTimeoutException) {
                    // Normal poll timeout.
                } catch (_: Throwable) {
                    delay(1_000L)
                }
            }
        } catch (t: Throwable) {
            LoftLog.debug(TAG, "Multicast beacon unavailable: ${t.javaClass.simpleName}")
        } finally {
            try {
                socket?.close()
            } catch (_: Throwable) {}
            releaseMulticastLock()
        }
    }

    private fun acquireMulticastLock() {
        try {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            if (multicastLock == null) {
                multicastLock = wm.createMulticastLock("loft-memory-sync").apply { setReferenceCounted(false) }
            }
            multicastLock?.acquire()
        } catch (_: Throwable) {}
    }

    private fun releaseMulticastLock() {
        try {
            multicastLock?.takeIf { it.isHeld }?.release()
        } catch (_: Throwable) {}
    }

    private fun httpPost(url: String, jsonBody: String, headers: Map<String, String>): Pair<Int, ByteArray> {
        val (code, bytes, _) = httpPostWithHeaders(url, jsonBody.toByteArray(Charsets.UTF_8), headers + ("Content-Type" to "application/json"))
        return code to bytes
    }

    private fun httpPostWithHeaders(
        url: String,
        body: ByteArray,
        headers: Map<String, String>,
    ): Triple<Int, ByteArray, Map<String, String>> =
        lanHttpPost(url, body, headers)

    private fun readBounded(stream: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n < 0) break
            total += n
            require(total <= MemorySyncCrypto.MAX_BODY_BYTES) { "Sync response exceeds 256KB" }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    companion object {
        private const val TAG = "memory-sync"
        private const val KEY_PEER_INDEX = "sync_peer_ids"
        private const val AUTO_SYNC_INTERVAL_MS = 30_000L
        private val PAIR_CODE_REGEX = Regex("""^\d{6}$""")

        private fun peerKeyName(peerId: String) = "sync_peer_key_$peerId"
        private fun peerNameKey(peerId: String) = "sync_peer_name_$peerId"
        private fun peerHostKey(peerId: String) = "sync_peer_host_$peerId"
        private fun peerPortKey(peerId: String) = "sync_peer_port_$peerId"

        /**
         * Raw loopback/RFC1918 HTTP/1.1 POST so encrypted LAN sync works while
         * `android:usesCleartextTraffic` stays strictly OFF for the entire app.
         */
        internal fun lanHttpPost(
            url: String,
            body: ByteArray,
            headers: Map<String, String>,
            connectTimeoutMs: Int = 5_000,
            readTimeoutMs: Int = 8_000,
        ): Triple<Int, ByteArray, Map<String, String>> {
            val parsed = URL(url)
            require(parsed.protocol.equals("http", ignoreCase = true)) {
                "LAN sync expects http:// on private network."
            }
            val host = parsed.host
            require(MemorySyncCrypto.isPrivateLanAddress(host)) {
                "Refusing non-LAN sync destination."
            }
            val port = if (parsed.port in 1..65535) parsed.port else 80
            val target = buildString {
                append(parsed.path.ifEmpty { "/" })
                if (!parsed.query.isNullOrEmpty()) append("?").append(parsed.query)
            }
            val socket = java.net.Socket()
            return try {
                socket.soTimeout = readTimeoutMs
                socket.connect(java.net.InetSocketAddress(host, port), connectTimeoutMs)
                val out = socket.getOutputStream()
                val reqHead = buildString {
                    append("POST ").append(target).append(" HTTP/1.1\r\n")
                    append("Host: ").append(host).append(":").append(port).append("\r\n")
                    append("Content-Length: ").append(body.size).append("\r\n")
                    append("Connection: close\r\n")
                    for ((k, v) in headers) {
                        if (k.equals("host", true) || k.equals("content-length", true) || k.equals("connection", true)) continue
                        append(k.replace("\r", "").replace("\n", "")).append(": ")
                        append(v.replace("\r", "").replace("\n", "")).append("\r\n")
                    }
                    append("\r\n")
                }
                out.write(reqHead.toByteArray(Charsets.ISO_8859_1))
                out.write(body)
                out.flush()

                val input = socket.getInputStream()
                val headerBuf = ByteArrayOutputStream()
                var matched = 0
                while (headerBuf.size() < 16 * 1024) {
                    val b = input.read()
                    if (b < 0) break
                    headerBuf.write(b)
                    matched = when {
                        matched == 0 && b == '\r'.code -> 1
                        matched == 1 && b == '\n'.code -> 2
                        matched == 2 && b == '\r'.code -> 3
                        matched == 3 && b == '\n'.code -> 4
                        b == '\r'.code -> 1
                        else -> 0
                    }
                    if (matched == 4) break
                }
                val headStr = headerBuf.toString(Charsets.ISO_8859_1.name())
                val lines = headStr.split("\r\n")
                val statusLine = lines.firstOrNull().orEmpty()
                val code = Regex("""HTTP/\d\.\d\s+(\d{3})""").find(statusLine)?.groupValues?.get(1)?.toIntOrNull()
                    ?: error("Invalid HTTP response from LAN peer.")
                val resHeaders = HashMap<String, String>()
                for (line in lines.drop(1)) {
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        resHeaders[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                    }
                }
                val rawBody = readBoundedRaw(input)
                val resBytes = if (resHeaders["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) {
                    decodeChunked(rawBody)
                } else {
                    rawBody
                }
                Triple(code, resBytes, resHeaders)
            } finally {
                try {
                    socket.close()
                } catch (_: Throwable) {}
            }
        }

        private fun readBoundedRaw(stream: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                total += n
                require(total <= MemorySyncCrypto.MAX_BODY_BYTES) { "Sync response exceeds 256KB" }
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        }

        private fun decodeChunked(raw: ByteArray): ByteArray {
            val out = ByteArrayOutputStream()
            var pos = 0
            while (pos < raw.size) {
                var end = pos
                while (end + 1 < raw.size && !(raw[end] == '\r'.code.toByte() && raw[end + 1] == '\n'.code.toByte())) {
                    end++
                }
                val sizeStr = String(raw, pos, end - pos, Charsets.ISO_8859_1).substringBefore(';').trim()
                val size = sizeStr.toIntOrNull(16) ?: break
                if (size == 0) break
                pos = end + 2
                val take = minOf(size, raw.size - pos)
                out.write(raw, pos, take)
                pos += take + 2
            }
            return out.toByteArray()
        }
    }
}
