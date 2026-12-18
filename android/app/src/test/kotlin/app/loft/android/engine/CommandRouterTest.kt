package app.loft.android.engine

import android.speech.SpeechRecognizer
import app.loft.android.core.ActionGuard
import app.loft.android.core.GlobalNavAction
import app.loft.android.core.GuardOutcome
import app.loft.android.core.LoftPrefs
import app.loft.android.core.LoftStep
import app.loft.android.core.NetworkMode
import app.loft.android.core.SessionState
import app.loft.android.service.NormalizedBounds
import app.loft.android.service.ServiceBridge
import app.loft.android.service.UiNode
import app.loft.android.service.UiSnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandRouterTest {
    private fun node(
        id: String,
        text: String = "",
        contentDescription: String = "",
        clickable: Boolean = true,
        editable: Boolean = false,
    ) = UiNode(
        id = id,
        packageName = "com.example.app",
        className = "android.widget.Button",
        text = text,
        contentDescription = contentDescription,
        viewId = id,
        bounds = NormalizedBounds(100, 100, 400, 200),
        clickable = clickable,
        editable = editable,
        scrollable = false,
    )

    private val readySession = SessionState(
        epoch = 1L,
        userTookOver = false,
        isSecureWindow = false,
        activePackage = "com.example.app",
    )

    @Test
    fun routesSpokenControlHandoffsDeterministically() {
        val takeoverInputs = listOf(
            "stop",
            "Stop!",
            "pauze",
            "pauzeer",
            "pause",
            "ik neem het over",
            "Hey Loft, ik neem het over.",
            "Loft, stop alsjeblieft",
            "ik neem over",
        )
        for (input in takeoverInputs) {
            assertEquals(
                "Expected USER_TAKEOVER for '$input'",
                RouteDecision.Control(ControlSignal.USER_TAKEOVER),
                CommandRouter.route(input),
            )
        }

        val resumeInputs = listOf(
            "ga door",
            "doorgaan",
            "neem maar over",
            "loft neem over",
            "Hey Loft, neem maar over alsjeblieft",
            "Loft, ga door!",
            "resume",
            "continue",
        )
        for (input in resumeInputs) {
            assertEquals(
                "Expected RESUME_LOFT for '$input'",
                RouteDecision.Control(ControlSignal.RESUME_LOFT),
                CommandRouter.route(input),
            )
        }
    }

    @Test
    fun routesDutchAndEnglishNavigationCommandsInTier0() {
        val cases = listOf(
            "ga terug" to GlobalNavAction.BACK,
            "terug" to GlobalNavAction.BACK,
            "back" to GlobalNavAction.BACK,
            "home" to GlobalNavAction.HOME,
            "startscherm" to GlobalNavAction.HOME,
            "recente apps" to GlobalNavAction.RECENTS,
            "recents" to GlobalNavAction.RECENTS,
            "meldingen" to GlobalNavAction.NOTIFICATIONS,
            "notifications" to GlobalNavAction.NOTIFICATIONS,
        )

        for ((input, expectedAction) in cases) {
            val decision = CommandRouter.route(input)
            assertTrue("Expected Tier0 for '$input', got $decision", decision is RouteDecision.Tier0)
            val tier0 = decision as RouteDecision.Tier0
            assertEquals(listOf(LoftStep.GlobalNav(expectedAction)), tier0.steps)
            assertTrue(tier0.spokenReply.isNotBlank())
            assertTrue(ActionGuard.validateBatch(tier0.steps, readySession) is GuardOutcome.Approved)
        }
    }

    @Test
    fun routesScrollCommandsWithNormalizedSwipeCoordinates() {
        val downSwipe = LoftStep.Swipe(500, 760, 500, 260, 280L)
        for (input in listOf("scroll omlaag", "naar beneden", "scroll down")) {
            val decision = CommandRouter.route(input) as RouteDecision.Tier0
            assertEquals("Down swipe mismatch for '$input'", listOf(downSwipe), decision.steps)
            assertTrue(ActionGuard.validateBatch(decision.steps, readySession) is GuardOutcome.Approved)
        }

        val upSwipe = LoftStep.Swipe(500, 260, 500, 760, 280L)
        for (input in listOf("scroll omhoog", "naar boven", "scroll up")) {
            val decision = CommandRouter.route(input) as RouteDecision.Tier0
            assertEquals("Up swipe mismatch for '$input'", listOf(upSwipe), decision.steps)
            assertTrue(ActionGuard.validateBatch(decision.steps, readySession) is GuardOutcome.Approved)
        }
    }

    @Test
    fun routesAppLaunchAndEscalatesCompoundOpenInstructions() {
        val openSpotify = CommandRouter.route("open Spotify") as RouteDecision.Tier0
        assertEquals(listOf(LoftStep.OpenApp("Spotify")), openSpotify.steps)

        val openMaps = CommandRouter.route("Hey Loft, kun je Google Maps openen alsjeblieft?") as RouteDecision.Tier0
        assertEquals(listOf(LoftStep.OpenApp("Google Maps")), openMaps.steps)

        val openChrome = CommandRouter.route("please open the Chrome app") as RouteDecision.Tier0
        assertEquals(listOf(LoftStep.OpenApp("Chrome")), openChrome.steps)

        val openGmail = CommandRouter.route("open gmail") as RouteDecision.Tier0
        assertEquals(listOf(LoftStep.OpenApp("gmail")), openGmail.steps)

        val openYoutube = CommandRouter.route("open youtube") as RouteDecision.Tier0
        assertEquals(listOf(LoftStep.OpenApp("youtube")), openYoutube.steps)

        // Contextual / prepositional / >3-word "open ..." phrases must escalate to Tier 2.
        val contextualRequests = listOf(
            "open mail van snap car",
            "open email from Alice",
            "open bericht over factuur",
            "open link in Chrome",
            "open chat met Jan",
            "open Spotify en speel mijn favoriete playlist",
            "open een heel lang document",
        )
        for (phrase in contextualRequests) {
            val decision = CommandRouter.route(phrase)
            assertTrue("Expected Tier2 for '$phrase', got $decision", decision is RouteDecision.Tier2)
        }
    }

    @Test
    fun routesDirectTypingWhilePreservingCaseAndPunctuation() {
        val dutch = CommandRouter.route("typ Hallo wereld!") as RouteDecision.Tier0
        assertEquals(listOf(LoftStep.TypeText("Hallo wereld!")), dutch.steps)

        val english = CommandRouter.route("Hey Loft, please type hello@example.com") as RouteDecision.Tier0
        assertEquals(listOf(LoftStep.TypeText("hello@example.com")), english.steps)

        val blankType = CommandRouter.route("typ   ")
        assertTrue(blankType is RouteDecision.Tier2)
    }

    @Test
    fun stripsWakeAndPolitePrefixesAcrossChainedForms() {
        assertEquals("scroll omlaag", CommandRouter.stripPrefixes("hey loft, scroll omlaag"))
        assertEquals("ga terug", CommandRouter.stripPrefixes("Loft, kun je alsjeblieft ga terug"))
        assertEquals("open WhatsApp", CommandRouter.stripPrefixes("Please open WhatsApp"))
        assertEquals("terug", CommandRouter.stripPrefixes("alsjeblieft terug"))

        val routed = CommandRouter.route("Hey Loft, kun je naar beneden, alsjeblieft?")
        assertTrue(routed is RouteDecision.Tier0)
        assertEquals(
            listOf(LoftStep.Swipe(500, 760, 500, 260, 280L)),
            (routed as RouteDecision.Tier0).steps,
        )
    }

    @Test
    fun routesTier1UniqueNodeMatchAcrossDutchAndEnglishVerbs() {
        val nodes = listOf(
            node("btn_settings", text = "Instellingen"),
            node("btn_search", contentDescription = "Zoeken"),
            node("btn_profile", text = "Profile"),
        )

        val nlClick = CommandRouter.route("klik op instellingen", nodes)
        assertTrue(nlClick is RouteDecision.Tier1)
        nlClick as RouteDecision.Tier1
        assertEquals("btn_settings", nlClick.step.nodeId)
        assertEquals("Instellingen", nlClick.step.label)
        assertEquals("btn_settings", nlClick.matchedNode.id)
        assertTrue(ActionGuard.validateBatch(listOf(nlClick.step), readySession) is GuardOutcome.Approved)

        val nlTapWithArticle = CommandRouter.route("tik op de Zoeken", nodes) as RouteDecision.Tier1
        assertEquals("btn_search", nlTapWithArticle.step.nodeId)

        val enClick = CommandRouter.route("Hey Loft, click Profile please", nodes) as RouteDecision.Tier1
        assertEquals("btn_profile", enClick.step.nodeId)

        val snapshot = UiSnapshot(
            packageName = "com.example.app",
            isSecure = false,
            nodes = nodes,
            capturedAtMs = 1_000L,
        )
        val enTap = CommandRouter.route("tap on Profile", snapshot) as RouteDecision.Tier1
        assertEquals("btn_profile", enTap.step.nodeId)
    }

    @Test
    fun escalatesAmbiguousOrMissingTier1MatchesToTier2WithoutGuessing() {
        val nodes = listOf(
            node("send_1", text = "Verstuur"),
            node("send_2", text = "Verstuur"),
            node("btn_next", text = "Volgende"),
        )

        val ambiguous = CommandRouter.route("klik op Verstuur", nodes)
        assertEquals(RouteDecision.Tier2("klik op Verstuur"), ambiguous)

        val missing = CommandRouter.route("tap Archive", nodes)
        assertEquals(RouteDecision.Tier2("tap Archive"), missing)

        val emptyTree = CommandRouter.route("click Volgende", emptyList())
        assertEquals(RouteDecision.Tier2("click Volgende"), emptyTree)
    }

    @Test
    fun escalatesReasoningQuestionsAndFreeformRequestsToTier2() {
        val question = "Wat staat er op mijn scherm?"
        assertEquals(RouteDecision.Tier2(question), CommandRouter.route(question))

        val multiStep = "Stuur een bericht naar Jan dat ik 5 minuten later ben"
        assertEquals(RouteDecision.Tier2(multiStep), CommandRouter.route(multiStep))
    }

    @Test
    fun computesAudioRmsAccuratelyForSilenceSpeechAndEdgeValues() {
        assertEquals(0.0, AudioBridge.computeRms(ShortArray(0)), 0.0001)
        assertEquals(0.0, AudioBridge.computeRms(ShortArray(320) { 0 }), 0.0001)
        assertFalse(AudioBridge.isSpeech(ShortArray(320) { 100 }))

        val constant = ShortArray(320) { 1000 }
        assertEquals(1000.0, AudioBridge.computeRms(constant), 0.0001)
        assertTrue(AudioBridge.isSpeech(constant))

        // Full-scale Short.MIN_VALUE (-32768) must not overflow when squared.
        val fullScale = ShortArray(16) { Short.MIN_VALUE }
        assertEquals(32768.0, AudioBridge.computeRms(fullScale), 0.0001)

        // 20 ms at 16 kHz = 320 samples = 640 bytes little-endian round-trip.
        val frame = ShortArray(AudioBridge.CAPTURE_CHUNK_SAMPLES) { idx ->
            if (idx % 2 == 0) 2000 else -2000
        }
        val bytes = AudioBridge.shortsToLittleEndianBytes(frame)
        assertEquals(AudioBridge.CAPTURE_CHUNK_BYTES, bytes.size)
        assertEquals(2000.0, AudioBridge.computeRmsFromBytes(bytes), 0.0001)
        assertEquals(frame.toList(), AudioBridge.littleEndianBytesToShorts(bytes).toList())
    }

    @Test
    fun audioBridgeFailsGracefullyOnJvmWithoutPermissionOrAudioHardware() = runTest {
        val bridge = AudioBridge(context = null)
        assertFalse(bridge.hasRecordPermission())
        assertFalse(bridge.startCapture(this) {})
        assertFalse(bridge.isCapturing)
        bridge.release()
    }

    @Test
    fun wakewordEngineParsesCommandsBareTriggersAndIgnoresNonMatches() {
        assertEquals(
            WakewordMatch(triggered = true, command = "", wakeOnly = true),
            WakewordEngine.extractCommandAfterWakeword("Loft"),
        )
        assertEquals(
            WakewordMatch(triggered = true, command = "", wakeOnly = true),
            WakewordEngine.extractCommandAfterWakeword("  Hey Loft!  "),
        )
        assertEquals(
            WakewordMatch(triggered = true, command = "", wakeOnly = true),
            WakewordEngine.extractCommandAfterWakeword("hé loft,"),
        )
        assertEquals(
            WakewordMatch(triggered = true, command = "", wakeOnly = true),
            WakewordEngine.extractCommandAfterWakeword("Oké, Loft..."),
        )

        assertEquals(
            WakewordMatch(triggered = true, command = "scroll omlaag", wakeOnly = false),
            WakewordEngine.extractCommandAfterWakeword("Loft scroll omlaag"),
        )
        assertEquals(
            WakewordMatch(triggered = true, command = "open Spotify", wakeOnly = false),
            WakewordEngine.extractCommandAfterWakeword("hey loft, open Spotify"),
        )
        assertEquals(
            WakewordMatch(triggered = true, command = "ga terug", wakeOnly = false),
            WakewordEngine.extractCommandAfterWakeword("hé loft ga terug"),
        )
        assertEquals(
            WakewordMatch(triggered = true, command = "typ Hallo wereld!", wakeOnly = false),
            WakewordEngine.extractCommandAfterWakeword("oké loft: typ Hallo wereld!"),
        )

        // Non-matches must never false-trigger.
        assertFalse(WakewordEngine.extractCommandAfterWakeword("").triggered)
        assertFalse(WakewordEngine.extractCommandAfterWakeword("   ").triggered)
        assertFalse(WakewordEngine.extractCommandAfterWakeword("open Spotify").triggered)
        assertFalse(WakewordEngine.extractCommandAfterWakeword("ik woon in een loft").triggered)
        assertFalse(WakewordEngine.extractCommandAfterWakeword("lofty mountain").triggered)

        // Custom wakeword with regex metacharacters.
        assertEquals(
            WakewordMatch(triggered = true, command = "open Maps", wakeOnly = false),
            WakewordEngine.extractCommandAfterWakeword("Hey A.I., open Maps", wakeword = "A.I."),
        )

        // Candidate selector prefers a command match over a bare wake-only hypothesis.
        val picked = WakewordEngine.extractFromCandidates(
            listOf("loft", "Loft, ga terug"),
        )
        assertEquals(WakewordMatch(triggered = true, command = "ga terug", wakeOnly = false), picked)
    }

    @Test
    fun commandRouterStripsDutchAccentWakePrefixes() {
        val back = CommandRouter.route("hé loft, ga terug") as RouteDecision.Tier0
        assertEquals(listOf(LoftStep.GlobalNav(GlobalNavAction.BACK)), back.steps)

        val open = CommandRouter.route("Oké loft, open Spotify") as RouteDecision.Tier0
        assertEquals(listOf(LoftStep.OpenApp("Spotify")), open.steps)
    }

    @Test
    fun speechWakewordControllerBackoffGrowsExponentiallyAndCaps() {
        val noMatch1 = SpeechWakewordController.computeBackoffMs(1, SpeechRecognizer.ERROR_NO_MATCH)
        val noMatch2 = SpeechWakewordController.computeBackoffMs(2, SpeechRecognizer.ERROR_NO_MATCH)
        val noMatch3 = SpeechWakewordController.computeBackoffMs(3, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        val noMatchCap = SpeechWakewordController.computeBackoffMs(20, SpeechRecognizer.ERROR_NO_MATCH)

        assertTrue(noMatch1 >= 400L)
        assertTrue(noMatch2 > noMatch1)
        assertTrue(noMatch3 > noMatch2)
        assertEquals(8_000L, noMatchCap)

        val busy1 = SpeechWakewordController.computeBackoffMs(1, SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        val busyCap = SpeechWakewordController.computeBackoffMs(10, SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertTrue(busy1 >= 1_000L)
        assertEquals(10_000L, busyCap)
    }

    @Test
    fun speechBackendSelectionPrefersOnDeviceAndStopsAfterAllBackendsFail() {
        val first = SpeechWakewordController.chooseNextBackend(
            current = SpeechBackend.NONE,
            failed = emptySet(),
            onDeviceAvailable = true,
            systemAvailable = true,
        )
        assertEquals(SpeechBackend.ON_DEVICE, first)

        val failover = SpeechWakewordController.chooseNextBackend(
            current = SpeechBackend.ON_DEVICE,
            failed = setOf(SpeechBackend.ON_DEVICE),
            onDeviceAvailable = true,
            systemAvailable = true,
        )
        assertEquals(SpeechBackend.SYSTEM_DEFAULT, failover)

        val exhausted = SpeechWakewordController.chooseNextBackend(
            current = SpeechBackend.SYSTEM_DEFAULT,
            failed = setOf(SpeechBackend.ON_DEVICE, SpeechBackend.SYSTEM_DEFAULT),
            onDeviceAvailable = true,
            systemAvailable = true,
        )
        assertEquals(SpeechBackend.NONE, exhausted)

        assertEquals(
            "com.google.android.tts",
            SpeechWakewordController.parsePackageFromComponent(
                "com.google.android.tts/com.google.android.apps.speech.tts.googletts.service.GoogleTTSRecognitionService",
            ),
        )
        assertEquals(
            null,
            SpeechWakewordController.parsePackageFromComponent("   "),
        )
    }

    @Test
    fun audioBridgeEncodesValid16kMonoWavHeaderAndPayload() = runTest {
        val pcm = AudioBridge.shortsToLittleEndianBytes(ShortArray(320) { 1200 })
        val wav = AudioBridge.encodePcm16ToWav(pcm, sampleRateHz = 16_000, channels = 1)

        assertEquals(AudioBridge.WAV_HEADER_BYTES + pcm.size, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        assertEquals(pcm.toList(), wav.copyOfRange(AudioBridge.WAV_HEADER_BYTES, wav.size).toList())

        // On JVM without audio hardware, recordUtteranceWav returns null safely.
        val bridge = AudioBridge(context = null)
        assertEquals(null, bridge.recordUtteranceWav(maxDurationMs = 100L))
    }

    @Test
    fun onDeviceLocaleFallbackRetriesEnUsBeforeFailingOverToSystemDefault() {
        // nl-NL receiving ERROR_LANGUAGE_NOT_SUPPORTED (12) -> retry ON_DEVICE with en-US first.
        val retryLocale = SpeechWakewordController.chooseNextOnDeviceLocale(
            currentLocale = "nl-NL",
            triedLocales = setOf("nl-NL"),
            errorCode = SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
        )
        assertEquals(SpeechWakewordController.FALLBACK_ON_DEVICE_LOCALE, retryLocale)

        // nl-NL receiving ERROR_LANGUAGE_UNAVAILABLE (13) -> also retries ON_DEVICE with en-US.
        assertEquals(
            "en-US",
            SpeechWakewordController.chooseNextOnDeviceLocale(
                currentLocale = "nl-NL",
                triedLocales = setOf("nl-NL"),
                errorCode = SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            ),
        )

        // Once en-US has already been tried, return null so backend failover to SYSTEM_DEFAULT runs.
        assertEquals(
            null,
            SpeechWakewordController.chooseNextOnDeviceLocale(
                currentLocale = "en-US",
                triedLocales = setOf("nl-NL", "en-US"),
                errorCode = SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            ),
        )

        // Non-language errors (e.g. ERROR_NO_MATCH) must not trigger locale switching.
        assertEquals(
            null,
            SpeechWakewordController.chooseNextOnDeviceLocale(
                currentLocale = "nl-NL",
                triedLocales = emptySet(),
                errorCode = SpeechRecognizer.ERROR_NO_MATCH,
            ),
        )
    }

    @Test
    fun audioBridgeStopUtteranceEarlyStateAndAcceptancePolicy() = runTest {
        val bridge = AudioBridge(context = null)
        assertFalse(bridge.isRecordingUtterance)
        assertFalse(bridge.isStopUtteranceEarlyRequested)

        bridge.stopUtteranceEarly()
        assertTrue(bridge.isStopUtteranceEarlyRequested)

        // Starting a new capture or calling stopCapture cleanly resets the early-stop latch.
        assertEquals(null, bridge.recordUtteranceWav(maxDurationMs = 100L))
        assertFalse(bridge.isStopUtteranceEarlyRequested)
        assertFalse(bridge.isRecordingUtterance)

        bridge.stopUtteranceEarly()
        assertTrue(bridge.isStopUtteranceEarlyRequested)
        bridge.stopCapture()
        assertFalse(bridge.isStopUtteranceEarlyRequested)

        // Acceptance policy: early stop accepts >= 100ms PCM even below VAD minSpeechMs.
        assertTrue(AudioBridge.shouldAcceptUtterance(speechDetectedMs = 0L, minSpeechMs = 220L, totalElapsedMs = 120L, stoppedEarly = true))
        assertFalse(AudioBridge.shouldAcceptUtterance(speechDetectedMs = 0L, minSpeechMs = 220L, totalElapsedMs = 80L, stoppedEarly = true))
        assertFalse(AudioBridge.shouldAcceptUtterance(speechDetectedMs = 100L, minSpeechMs = 220L, totalElapsedMs = 500L, stoppedEarly = false))
        assertTrue(AudioBridge.shouldAcceptUtterance(speechDetectedMs = 240L, minSpeechMs = 220L, totalElapsedMs = 500L, stoppedEarly = false))
    }

    @Test
    fun classifiesComplexReasoningPromptsForAutoCarbonEscalation() {
        val complexPrompts = listOf(
            "Vergelijk deze twee verzekeringen op voor- en nadelen",
            "Vat dit artikel kort samen in drie punten",
            "Leg uit waarom deze Kotlin code crasht bij debug",
            "Open eerst de instellingen en zet dan wifi uit",
            "Compare the pricing plans and explain the difference between them",
            "Analyze this error log step by step",
            "Zoek het laatste bericht van Jan op en daarna stuur een vriendelijk antwoord dat ik iets later aankom omdat de trein vertraging heeft op station Zwolle.",
        )
        for (prompt in complexPrompts) {
            assertTrue("Expected complex=true for '$prompt'", CommandRouter.isComplexReasoningPrompt(prompt))
        }

        val simplePrompts = listOf(
            "",
            "   ",
            "Open WhatsApp",
            "Klik op de zoekknop",
            "Stuur hallo naar Jan",
            "Tap search bar",
            "Scroll omlaag",
        )
        for (prompt in simplePrompts) {
            assertFalse("Expected complex=false for '$prompt'", CommandRouter.isComplexReasoningPrompt(prompt))
        }
    }

    @Test
    fun speechOutputEngineRoutingRespectsOffTrivialNetworkGateAndKeyPresence() {
        assertEquals(
            TtsRouteAction.SKIP_OFF,
            SpeechOutputEngine.resolveRoute(
                text = "Het weer is zonnig",
                engine = LoftPrefs.TTS_OFF,
                networkMode = NetworkMode.GOOGLE_ULTRA,
                hasElevenLabsKey = true,
            ),
        )

        assertEquals(
            TtsRouteAction.SKIP_TRIVIAL_OR_EMPTY,
            SpeechOutputEngine.resolveRoute(
                text = "Klaar",
                engine = LoftPrefs.TTS_ANDROID,
                networkMode = NetworkMode.GOOGLE_ULTRA,
                hasElevenLabsKey = true,
            ),
        )

        // Android TTS works locally even in AIR_GAPPED mode.
        assertEquals(
            TtsRouteAction.USE_ANDROID_TTS,
            SpeechOutputEngine.resolveRoute(
                text = "Het bericht staat klaar.",
                engine = LoftPrefs.TTS_ANDROID,
                networkMode = NetworkMode.AIR_GAPPED,
                hasElevenLabsKey = false,
            ),
        )

        // ElevenLabs is strictly blocked by NetworkGate in AIR_GAPPED / LOCAL_ONLY / LAN_ONLY.
        for (blockedMode in listOf(NetworkMode.AIR_GAPPED, NetworkMode.LOCAL_ONLY, NetworkMode.LAN_ONLY)) {
            assertEquals(
                "Expected BLOCKED_NETWORK for $blockedMode",
                TtsRouteAction.BLOCKED_NETWORK,
                SpeechOutputEngine.resolveRoute(
                    text = "Het bericht staat klaar.",
                    engine = LoftPrefs.TTS_ELEVENLABS,
                    networkMode = blockedMode,
                    hasElevenLabsKey = true,
                ),
            )
        }

        // Missing ElevenLabs key does not silently fall back.
        assertEquals(
            TtsRouteAction.BLOCKED_MISSING_KEY,
            SpeechOutputEngine.resolveRoute(
                text = "Het bericht staat klaar.",
                engine = LoftPrefs.TTS_ELEVENLABS,
                networkMode = NetworkMode.GOOGLE_ULTRA,
                hasElevenLabsKey = false,
            ),
        )

        assertEquals(
            TtsRouteAction.USE_ELEVENLABS,
            SpeechOutputEngine.resolveRoute(
                text = "Het bericht staat klaar.",
                engine = LoftPrefs.TTS_ELEVENLABS,
                networkMode = NetworkMode.GOOGLE_ULTRA,
                hasElevenLabsKey = true,
            ),
        )

        // Spoken text strips URLs/markdown, redacts secrets, and bounds length.
        val prepared = SpeechOutputEngine.prepareSpokenText(
            "**Klaar!** Zie https://example.com?key=AIzaSySecretSpoken12345 " + "a".repeat(500),
        )
        assertFalse(prepared.contains("AIzaSySecretSpoken"))
        assertFalse(prepared.contains("https://"))
        assertTrue(prepared.length <= SpeechOutputEngine.MAX_SPOKEN_CHARS)

        val spans = SpeechOutputEngine.extractWordSpans("Ik verberg de balk.")
        assertEquals(listOf(0..1, 3..9, 11..12, 14..18), spans)
    }

    @Test
    fun audioBridgeNormalizesRmsToPerceptualLevelAndComputesAdaptiveThreshold() = runTest {
        assertEquals(0f, AudioBridge.normalizeRmsToLevel(0.0), 0.0001f)
        assertEquals(0f, AudioBridge.normalizeRmsToLevel(-50.0), 0.0001f)
        assertEquals(0f, AudioBridge.normalizeRmsToLevel(Double.NaN), 0.0001f)

        val quiet = AudioBridge.normalizeRmsToLevel(100.0)
        val softSpeech = AudioBridge.normalizeRmsToLevel(500.0)
        val normalSpeech = AudioBridge.normalizeRmsToLevel(2_000.0)
        val loudSpeech = AudioBridge.normalizeRmsToLevel(6_500.0)
        val peak = AudioBridge.normalizeRmsToLevel(32_768.0)

        assertTrue("Quiet room should stay low, got $quiet", quiet <= 0.15f)
        assertTrue("Soft speech should be >= 0.25, got $softSpeech", softSpeech >= 0.25f)
        assertTrue("Normal speech should exceed soft speech", normalSpeech > softSpeech)
        assertTrue("Loud speech should stay <= 0.95, got $loudSpeech", loudSpeech in 0.70f..0.95f)
        assertEquals(1f, peak, 0.0001f)

        // Adaptive VAD threshold stays at base in quiet room and climbs above noisy background.
        assertEquals(450.0, AudioBridge.computeAdaptiveThreshold(noiseFloorRms = 80.0, baseThreshold = 450.0), 0.01)
        val noisyThreshold = AudioBridge.computeAdaptiveThreshold(noiseFloorRms = 400.0, baseThreshold = 450.0)
        assertTrue("Expected noisy threshold >= 1000, got $noisyThreshold", noisyThreshold >= 1000.0)
        assertEquals(6_000.0, AudioBridge.computeAdaptiveThreshold(noiseFloorRms = 5_000.0), 0.01)

        // Silent VAD loop fails cleanly on JVM without hardware and resets state.
        val bridge = AudioBridge(context = null)
        assertFalse(bridge.startSilentWakewordLoop(scope = this, onSpeechDetected = {}))
        assertFalse(bridge.isSilentWakewordActive)
        bridge.stopSilentWakewordLoop()

        // Continuous wakeword safety cap stops infinite chime storms.
        assertTrue(SpeechWakewordController.shouldContinueWakewordAfterEmptyError(1))
        assertTrue(SpeechWakewordController.shouldContinueWakewordAfterEmptyError(7))
        assertFalse(SpeechWakewordController.shouldContinueWakewordAfterEmptyError(8))
    }

    @Test
    fun audioFxProcessorBoostsLoudnessWithoutOverflowAndAppliesBassTrebleReverb() {
        val sampleRate = 24_000
        // 1. Neutral settings return exact PCM copy.
        val midTone = ShortArray(2_400) { i ->
            (kotlin.math.sin(2.0 * kotlin.math.PI * 1000.0 * i / sampleRate) * 6_000.0).toInt().toShort()
        }
        val midBytes = AudioBridge.shortsToLittleEndianBytes(midTone)
        val neutral = AudioFxProcessor.processPcm16(
            midBytes,
            sampleRate,
            AudioFxSettings(volumePercent = 100, bassPercent = 0, trebleDb = 0, reverbPreset = 0),
        )
        assertEquals(midBytes.toList(), neutral.toList())

        // 2. Volume boost increases RMS loudness smoothly without clipping wraparound.
        val boosted160 = AudioFxProcessor.processPcm16(
            midBytes,
            sampleRate,
            AudioFxSettings(volumePercent = 160, bassPercent = 0, trebleDb = 0, reverbPreset = 0),
        )
        val boosted250 = AudioFxProcessor.processPcm16(
            midBytes,
            sampleRate,
            AudioFxSettings(volumePercent = 250, bassPercent = 0, trebleDb = 0, reverbPreset = 0),
        )
        val rmsBase = AudioBridge.computeRmsFromBytes(midBytes)
        val rms160 = AudioBridge.computeRmsFromBytes(boosted160)
        val rms250 = AudioBridge.computeRmsFromBytes(boosted250)
        assertTrue("Expected 160% RMS ($rms160) > 100% RMS ($rmsBase)", rms160 > rmsBase * 1.45)
        assertTrue("Expected 250% RMS ($rms250) > 160% RMS ($rms160)", rms250 > rms160 * 1.25)

        // Near full-scale signal at 250% must soft-clip without sign flip / overflow.
        val hotPositive = AudioBridge.shortsToLittleEndianBytes(ShortArray(64) { 28_000 })
        val hotOut = AudioBridge.littleEndianBytesToShorts(
            AudioFxProcessor.processPcm16(
                hotPositive,
                sampleRate,
                AudioFxSettings(volumePercent = 250, bassPercent = 0, trebleDb = 0, reverbPreset = 0),
            ),
        )
        assertTrue(hotOut.all { it > 25_000 && it <= 32_767 })

        // 3. Low-shelf Bass boosts 120 Hz energy.
        val lowTone = AudioBridge.shortsToLittleEndianBytes(
            ShortArray(2_400) { i ->
                (kotlin.math.sin(2.0 * kotlin.math.PI * 120.0 * i / sampleRate) * 5_000.0).toInt().toShort()
            },
        )
        val bassBoosted = AudioFxProcessor.processPcm16(
            lowTone,
            sampleRate,
            AudioFxSettings(volumePercent = 100, bassPercent = 80, trebleDb = 0, reverbPreset = 0),
        )
        assertTrue(AudioBridge.computeRmsFromBytes(bassBoosted) > AudioBridge.computeRmsFromBytes(lowTone) * 1.35)

        // 4. High-shelf Treble boosts +6 dB and cuts -6 dB at 5 kHz.
        val highTone = AudioBridge.shortsToLittleEndianBytes(
            ShortArray(2_400) { i ->
                (kotlin.math.sin(2.0 * kotlin.math.PI * 5_000.0 * i / sampleRate) * 5_000.0).toInt().toShort()
            },
        )
        val trebleUp = AudioFxProcessor.processPcm16(
            highTone,
            sampleRate,
            AudioFxSettings(volumePercent = 100, bassPercent = 0, trebleDb = 6, reverbPreset = 0),
        )
        val trebleDown = AudioFxProcessor.processPcm16(
            highTone,
            sampleRate,
            AudioFxSettings(volumePercent = 100, bassPercent = 0, trebleDb = -6, reverbPreset = 0),
        )
        val highBaseRms = AudioBridge.computeRmsFromBytes(highTone)
        assertTrue(AudioBridge.computeRmsFromBytes(trebleUp) > highBaseRms * 1.3)
        assertTrue(AudioBridge.computeRmsFromBytes(trebleDown) < highBaseRms * 0.85)

        // 5. Reverb presets produce deterministic non-zero tail after an impulse.
        val impulse = ShortArray(4_800) { idx -> if (idx in 0..24) 12_000 else 0 }
        val impulseBytes = AudioBridge.shortsToLittleEndianBytes(impulse)
        val dryTail = AudioBridge.computeRmsFromBytesRange(impulseBytes, 1_000, impulseBytes.size - 1_000)
        assertEquals(0.0, dryTail, 0.0001)

        val studioBytes = AudioFxProcessor.processPcm16(
            impulseBytes,
            sampleRate,
            AudioFxSettings(volumePercent = 100, bassPercent = 0, trebleDb = 0, reverbPreset = AudioFxSettings.REVERB_STUDIO),
        )
        val hallBytes = AudioFxProcessor.processPcm16(
            impulseBytes,
            sampleRate,
            AudioFxSettings(volumePercent = 100, bassPercent = 0, trebleDb = 0, reverbPreset = AudioFxSettings.REVERB_HALL),
        )
        val studioTailRms = AudioBridge.computeRmsFromBytesRange(studioBytes, 1_000, studioBytes.size - 1_000)
        val hallTailRms = AudioBridge.computeRmsFromBytesRange(hallBytes, 1_000, hallBytes.size - 1_000)
        assertTrue("Expected Studio reverb tail > 0, got $studioTailRms", studioTailRms > 10.0)
        assertTrue("Expected Hall reverb tail ($hallTailRms) > Studio ($studioTailRms)", hallTailRms > studioTailRms)

        // 6. SpeechOutputEngine resolves custom ElevenLabs Voice ID or falls back safely.
        assertEquals("JBFqnCBsd6RMkjVDRZzb", SpeechOutputEngine.resolveVoiceId("JBFqnCBsd6RMkjVDRZzb"))
        assertEquals(SpeechOutputEngine.DEFAULT_ELEVENLABS_VOICE_ID, SpeechOutputEngine.resolveVoiceId(""))
        assertEquals(SpeechOutputEngine.DEFAULT_ELEVENLABS_VOICE_ID, SpeechOutputEngine.resolveVoiceId("bad!"))
    }

    @Test
    fun feedbackEngineGeneratesGentleSmoothEarconsForAllKinds() {
        val sr = 24_000
        for (kind in FeedbackKind.entries) {
            val pcm = FeedbackEngine.generateEarconPcm16(kind, sampleRateHz = sr)
            assertTrue("Expected even byte length for $kind", pcm.size % 2 == 0)
            val durationMs = ((pcm.size / 2) * 1000L) / sr
            assertTrue("Expected $kind duration in 18..50ms, got ${durationMs}ms", durationMs in 18L..50L)

            val samples = AudioBridge.littleEndianBytesToShorts(pcm)
            val rms = AudioBridge.computeRms(samples)
            val peak = samples.maxOf { kotlin.math.abs(it.toInt()) }
            assertTrue("Expected non-zero RMS for $kind, got $rms", rms > 200.0)
            assertTrue("Expected gentle bounded peak <= 9000 for $kind, got $peak", peak <= 9_000)

            // Smooth raised-cosine envelope fades cleanly to 0 at start and end (zero click/pop).
            assertTrue("Expected clean start fade for $kind, got ${samples.first()}", kotlin.math.abs(samples.first().toInt()) <= 32)
            assertTrue("Expected clean end fade for $kind, got ${samples.last()}", kotlin.math.abs(samples.last().toInt()) <= 32)
        }
    }

    @Test
    fun serviceBridgeHandlesTraceSanitizationAndOptimisticUndoLifecycle() {
        var nowMs = 10_000L
        val originalClock = ServiceBridge.clockMs
        ServiceBridge.clockMs = { nowMs }
        try {
            ServiceBridge.clearUndo()
            ServiceBridge.updateTrace("gemini-4-neon · key=AIzaSySecretTrace123456")
            val trace = ServiceBridge.status.value.lastTrace
            assertTrue(trace.contains("gemini-4-neon"))
            assertFalse(trace.contains("AIzaSySecretTrace"))

            var undoCalls = 0
            ServiceBridge.offerUndo("Balk verborgen", ttlMs = 4_000L) { undoCalls++ }
            val offered = ServiceBridge.status.value.pendingUndo
            assertTrue(offered != null && offered.label == "Balk verborgen")
            assertEquals(14_000L, offered?.expiresAtMs)

            // Execute before expiry -> invokes once and clears.
            nowMs = 12_500L
            assertTrue(ServiceBridge.executeUndo())
            assertEquals(1, undoCalls)
            assertEquals(null, ServiceBridge.status.value.pendingUndo)
            assertFalse(ServiceBridge.executeUndo())

            // Expired undo must not invoke callback.
            ServiceBridge.offerUndo("Profiel gewijzigd", ttlMs = 4_000L) { undoCalls++ }
            nowMs = 20_000L
            assertFalse(ServiceBridge.executeUndo())
            assertEquals(1, undoCalls)
            assertEquals(null, ServiceBridge.status.value.pendingUndo)

            // clearUndo removes pending action cleanly.
            ServiceBridge.offerUndo("Actie", ttlMs = 4_000L) { undoCalls++ }
            ServiceBridge.clearUndo()
            assertEquals(null, ServiceBridge.status.value.pendingUndo)
            assertFalse(ServiceBridge.executeUndo())
            assertEquals(1, undoCalls)
        } finally {
            ServiceBridge.clearUndo()
            ServiceBridge.updateTrace("")
            ServiceBridge.clockMs = originalClock
        }
    }
}
