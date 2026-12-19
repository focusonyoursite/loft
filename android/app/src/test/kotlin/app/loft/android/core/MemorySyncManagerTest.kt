package app.loft.android.core

import java.security.interfaces.ECPublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemorySyncManagerTest {
    @Test
    fun ecdhPairingDerivesMatchingKeyAndEncryptedEnvelopeRoundTrips() {
        val joinerKp = MemorySyncCrypto.generateEphemeralKeyPair()
        val hostKp = MemorySyncCrypto.generateEphemeralKeyPair()
        val joinerEpub = MemorySyncCrypto.encodeUncompressedPoint(joinerKp.public as ECPublicKey)
        val hostEpub = MemorySyncCrypto.encodeUncompressedPoint(hostKp.public as ECPublicKey)
        assertEquals(65, joinerEpub.size)
        assertEquals(0x04.toByte(), joinerEpub[0])

        val zJoiner = MemorySyncCrypto.computeEcdhSecret(joinerKp.private, hostEpub)
        val zHost = MemorySyncCrypto.computeEcdhSecret(hostKp.private, joinerEpub)
        assertEquals(MemorySyncCrypto.toHex(zJoiner), MemorySyncCrypto.toHex(zHost))

        val n1 = MemorySyncCrypto.toHex(MemorySyncCrypto.randomBytes(16))
        val n2 = MemorySyncCrypto.toHex(MemorySyncCrypto.randomBytes(16))
        val d1 = MemorySyncCrypto.derivePairingSharedKey(
            zJoiner, "joiner-1", "host-1",
            MemorySyncCrypto.toHex(joinerEpub), MemorySyncCrypto.toHex(hostEpub), n1, n2,
        )
        val d2 = MemorySyncCrypto.derivePairingSharedKey(
            zHost, "joiner-1", "host-1",
            MemorySyncCrypto.toHex(joinerEpub), MemorySyncCrypto.toHex(hostEpub), n1, n2,
        )
        assertEquals(d1.keyHex, d2.keyHex)

        val pJoin = MemorySyncCrypto.computePairProof("123456", "joiner", d1.transcriptHashHex, d1.keyHex)
        assertTrue(MemorySyncCrypto.timingSafeHexEqual(pJoin, MemorySyncCrypto.computePairProof("123456", "joiner", d2.transcriptHashHex, d2.keyHex)))
        assertFalse(MemorySyncCrypto.timingSafeHexEqual(pJoin, MemorySyncCrypto.computePairProof("654321", "joiner", d2.transcriptHashHex, d2.keyHex)))

        val sub = MemorySyncCrypto.deriveSyncSubkeys(d1.keyHex)
        val env = MemorySyncCrypto.encryptEnvelope("{\"hello\":\"loft\"}", sub.encKey, "100\nPOST\n/sync")
        assertEquals("{\"hello\":\"loft\"}", MemorySyncCrypto.decryptEnvelope(env, sub.encKey, "100\nPOST\n/sync"))

        val sig = MemorySyncCrypto.signMessage(sub.macKey, "100", "POST", "/sync", env.toByteArray())
        assertTrue(MemorySyncCrypto.timingSafeHexEqual(sig, MemorySyncCrypto.signMessage(sub.macKey, "100", "POST", "/sync", env.toByteArray())))

        assertTrue(MemorySyncCrypto.isPrivateLanAddress("192.168.2.8"))
        assertTrue(MemorySyncCrypto.isPrivateLanAddress("10.0.0.5"))
        assertFalse(MemorySyncCrypto.isPrivateLanAddress("8.8.8.8"))
    }

    @Test
    fun parsePairingUriValidatesSchemeCodeHostAndPort() {
        val valid = MemorySyncCrypto.parsePairingUri("loft://pair?c=664124&h=192.168.178.42&p=50111")
        assertEquals(PairingPayload("664124", "192.168.178.42", 50111), valid)
        assertEquals(null, MemorySyncCrypto.parsePairingUri("https://pair?c=664124&h=192.168.1.2&p=50111"))
        assertEquals(null, MemorySyncCrypto.parsePairingUri("loft://pair?c=12345&h=192.168.1.2&p=50111"))
        assertEquals(null, MemorySyncCrypto.parsePairingUri("loft://pair?c=664124&h=8.8.8.8&p=50111"))
        assertEquals(null, MemorySyncCrypto.parsePairingUri("loft://pair?c=664124&h=192.168.1.2&p=0"))
    }
}
