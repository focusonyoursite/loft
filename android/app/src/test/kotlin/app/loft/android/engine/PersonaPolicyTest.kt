package app.loft.android.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaPolicyTest {
    @Test
    fun defaultsAndDirectiveLockLanguageStyleAndMemory() {
        assertEquals(ReplyLanguage.NL, ReplyLanguage.fromId("unknown"))
        assertEquals(AddressStyle.INFORMAL, AddressStyle.fromId("unknown"))
        val directive = PersonaPolicy.buildDirective(
            language = ReplyLanguage.NL,
            addressStyle = AddressStyle.FORMAL,
            memoryBlock = "User prefers Braun theme",
        )
        assertTrue(directive.contains("Dutch") || directive.contains("Nederlands"))
        assertTrue(directive.contains("u"))
        assertTrue(directive.contains("Braun"))
    }

    @Test
    fun echoGateDropsMicWhileSpeakingAndDuringCooldown() {
        val gate = EchoGate(cooldownMs = 350L)
        assertFalse(gate.shouldDropMic(1000L))
        gate.setSpeaking(true, 1000L)
        assertTrue(gate.shouldDropMic(1050L))
        gate.setSpeaking(false, 2000L)
        assertTrue(gate.shouldDropMic(2200L))
        assertTrue(gate.shouldDropMic(2349L))
        assertFalse(gate.shouldDropMic(2351L))
    }

    @Test
    fun utteranceDeduperSuppressesRepeatedSentences() {
        val deduper = UtteranceDeduper()
        assertEquals("Ik open Chrome.", deduper.filter("Ik open Chrome."))
        assertEquals("", deduper.filter("Ik open Chrome."))
        assertEquals("Klaar.", deduper.filter("Klaar."))
    }
}
