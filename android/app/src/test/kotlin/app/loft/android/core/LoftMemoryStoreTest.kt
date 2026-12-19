package app.loft.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LoftMemoryStoreTest {
    @Test
    fun remembersFactsRedactsSecretsAndMergesAcrossDevices() {
        var now = 1000L
        val storeA = LoftMemoryStore(file = null, deviceId = "android-dev-1", clock = { now })
        val storeB = LoftMemoryStore(file = null, deviceId = "desktop-dev-2", clock = { now })

        assertNull(storeA.remember("my password is supersecret"))
        val fact = storeA.remember("User prefers Dutch concise replies")
        assertTrue(fact != null)
        storeA.addTurn("user", "Email me at foo@bar.com")
        assertTrue(!storeA.exportJson().contains("foo@bar.com"))

        now = 2000L
        storeB.remember("Prefers Braun orange theme")
        val changed = storeA.merge(storeB.exportSnapshot())
        assertTrue(changed)
        assertEquals(2, storeA.factCount)

        now = 3000L
        storeA.forget(fact!!.id)
        storeB.merge(storeA.exportSnapshot())
        assertEquals(1, storeB.factCount)
    }

    @Test
    fun sharedPrefsMergeLwwAndRejectSecretsOrUnknownKeys() {
        var now = 1000L
        val a = LoftMemoryStore(file = null, deviceId = "android-a", clock = { now })
        val b = LoftMemoryStore(file = null, deviceId = "android-b", clock = { now })
        assertTrue(a.setPref("replyLanguage", "nl"))
        assertTrue(!a.setPref("apiKey", "AIza-secret"))
        now = 2000L
        assertTrue(b.setPref("replyLanguage", "en"))
        assertTrue(b.setPref("elevenLabsVoiceId", "EXAVITQu4vr4xnSDxMaL"))
        assertTrue(a.merge(b.exportSnapshot()))
        assertEquals("en", a.snapshot.value.sharedPrefs["replyLanguage"]?.value)
        assertEquals("EXAVITQu4vr4xnSDxMaL", a.snapshot.value.sharedPrefs["elevenLabsVoiceId"]?.value)
        assertTrue("apiKey" !in a.snapshot.value.sharedPrefs)
    }
}
