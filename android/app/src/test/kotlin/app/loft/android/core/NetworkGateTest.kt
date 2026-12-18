package app.loft.android.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkGateTest {
    @Test
    fun airGappedAndLocalOnlyAllowOnlyLoopback() {
        for (mode in listOf(NetworkMode.AIR_GAPPED, NetworkMode.LOCAL_ONLY)) {
            assertTrue(NetworkGate.evaluate("http://127.0.0.1:8080/v1/chat", mode).allowed)
            assertTrue(NetworkGate.evaluate("http://localhost:11434/api/tags", mode).allowed)
            assertFalse(NetworkGate.evaluate("http://192.168.1.42:11434", mode).allowed)
            assertFalse(NetworkGate.evaluate("https://generativelanguage.googleapis.com", mode).allowed)
        }
    }

    @Test
    fun lanOnlyAllowsPrivateRangesAndRejectsPublicCloud() {
        assertTrue(NetworkGate.evaluate("http://192.168.1.50:11434/api/chat", NetworkMode.LAN_ONLY).allowed)
        assertTrue(NetworkGate.evaluate("http://10.0.0.5:8080/v1", NetworkMode.LAN_ONLY).allowed)
        assertTrue(NetworkGate.evaluate("http://172.16.4.2:8080/v1", NetworkMode.LAN_ONLY).allowed)
        assertFalse(NetworkGate.evaluate("http://172.32.0.1:8080", NetworkMode.LAN_ONLY).allowed)
        assertFalse(NetworkGate.evaluate("https://api.openai.com/v1/responses", NetworkMode.LAN_ONLY).allowed)
    }

    @Test
    fun googleUltraRestrictsNonGoogleHostsUnlessElevenLabsEnabled() {
        assertTrue(
            NetworkGate.evaluate(
                "wss://generativelanguage.googleapis.com/ws/BidiGenerateContent",
                NetworkMode.GOOGLE_ULTRA,
            ).allowed,
        )
        assertFalse(
            NetworkGate.evaluate(
                "https://api.openai.com/v1/responses",
                NetworkMode.GOOGLE_ULTRA,
            ).allowed,
        )
        assertFalse(
            NetworkGate.evaluate(
                "https://api.elevenlabs.io/v1/text-to-speech",
                NetworkMode.GOOGLE_ULTRA,
                allowElevenLabs = false,
            ).allowed,
        )
        assertTrue(
            NetworkGate.evaluate(
                "https://api.elevenlabs.io/v1/text-to-speech",
                NetworkMode.GOOGLE_ULTRA,
                allowElevenLabs = true,
            ).allowed,
        )
    }

    @Test
    fun rejectsCleartextExternalAndEmbeddedCredentials() {
        assertFalse(
            NetworkGate.evaluate(
                "http://generativelanguage.googleapis.com/v1beta",
                NetworkMode.FULL_CLOUD,
            ).allowed,
        )
        assertFalse(
            NetworkGate.evaluate(
                "https://user:pass@api.openai.com/v1",
                NetworkMode.FULL_CLOUD,
            ).allowed,
        )
        assertFalse(
            NetworkGate.evaluate(
                "https://evil.example.com/steal",
                NetworkMode.FULL_CLOUD,
            ).allowed,
        )
    }
}
