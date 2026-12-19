package app.loft.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncCryptoEnvelopeTest {
    @Test
    fun encryptDecryptRoundTripsAndValidatesWebDavHttpsRule() {
        val salt = ByteArray(16) { 0x11 }
        val iv = ByteArray(12) { 0x22 }
        val env = SyncCryptoEnvelope.encrypt(
            plaintext = """{"hello":"loft"}""",
            passphrase = "correct-horse",
            iterations = 100_000,
            salt = salt,
            iv = iv,
        )
        assertTrue(SyncCryptoEnvelope.isEncryptedEnvelope(env))
        assertEquals("""{"hello":"loft"}""", SyncCryptoEnvelope.decrypt(env, "correct-horse"))
        assertFalse(SyncCryptoEnvelope.isEncryptedEnvelope("""{"facts":[]}"""))

        assertEquals(
            "https://cloud.example.com/dav/loft-memory-sync.json",
            normalizeWebDavEndpoint("https://cloud.example.com/dav/"),
        )
        assertEquals(
            "http://192.168.1.10:8080/dav/loft-memory-sync.json",
            normalizeWebDavEndpoint("http://192.168.1.10:8080/dav"),
        )
        var rejected = false
        try {
            normalizeWebDavEndpoint("http://example.com/dav")
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }
}
