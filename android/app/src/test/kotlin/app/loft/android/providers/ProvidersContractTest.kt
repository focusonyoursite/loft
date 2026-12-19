package app.loft.android.providers

import app.loft.android.core.GlobalNavAction
import app.loft.android.core.LoftLog
import app.loft.android.core.LoftStep
import app.loft.android.core.NetworkMode
import app.loft.android.core.SecretStore
import app.loft.android.engine.AudioBridge
import app.loft.android.engine.SpeechOutputEngine
import app.loft.android.engine.SpeechWakewordController
import app.loft.android.engine.TtsRouteAction
import app.loft.android.engine.VoiceForegroundNotifier
import app.loft.android.service.NormalizedBounds
import app.loft.android.service.UiNode
import app.loft.android.service.UiSnapshot
import java.io.IOException
import java.net.ConnectException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProvidersContractTest {

    // --- ProfileCatalog ---

    @Test
    fun profileCatalogDefaultIsGoogleUltraAutoWithNeonAndCarbon() {
        val defaultProfile = ProfileCatalog.default
        assertEquals("google-ultra-auto", defaultProfile.id)
        assertEquals("gemini-4-neon", defaultProfile.model)
        assertEquals("gemini-4-carbon", defaultProfile.deepModel)
        assertEquals(NetworkMode.GOOGLE_ULTRA, defaultProfile.networkMode)
        assertEquals("gemini-4-neon", ProfileCatalog.selectModel(defaultProfile, preferDeep = false))
        assertEquals("gemini-4-carbon", ProfileCatalog.selectModel(defaultProfile, preferDeep = true))
        assertEquals(defaultProfile, ProfileCatalog.resolve("non-existent-profile"))
    }

    @Test
    fun profileCatalogNetworkBoundariesMatchSpec() {
        val live = ProfileCatalog.byId("google-ultra-live")
        assertNotNull(live)
        assertEquals("gemini-4-live", live!!.model)
        assertTrue(live.supportsLiveAudio)
        assertEquals(NetworkMode.GOOGLE_ULTRA, live.networkMode)

        val fast = ProfileCatalog.byId("google-ultra-fast")!!
        assertEquals("gemini-4-neon", fast.model)
        assertEquals(NetworkMode.GOOGLE_ULTRA, fast.networkMode)

        val deep = ProfileCatalog.byId("google-ultra-deep")!!
        assertEquals("gemini-4-carbon", deep.model)
        assertEquals(NetworkMode.GOOGLE_ULTRA, deep.networkMode)

        val local = ProfileCatalog.byId("local-private")!!
        assertEquals(NetworkMode.AIR_GAPPED, local.networkMode)
        assertTrue(local.isLocalOnly)
        assertFalse(local.requiresApiKey)

        val lan = ProfileCatalog.byId("lan-server")!!
        assertEquals(NetworkMode.LAN_ONLY, lan.networkMode)

        for (cloudId in listOf("openai", "openrouter", "deepseek")) {
            val cloud = ProfileCatalog.byId(cloudId)
            assertNotNull("Missing profile $cloudId", cloud)
            assertEquals(NetworkMode.FULL_CLOUD, cloud!!.networkMode)
        }
    }

    @Test
    fun autoSwitchTargetStaysInsideGoogleAndNeverLeavesLocal() {
        assertEquals(null, ProfileCatalog.autoSwitchTarget("google-ultra-fast", autoSwitchEnabled = false, isLiveVoice = true))
        assertEquals("google-ultra-live", ProfileCatalog.autoSwitchTarget("google-ultra-fast", autoSwitchEnabled = true, isLiveVoice = true))
        assertEquals("google-ultra-fast", ProfileCatalog.autoSwitchTarget("google-ultra-live", autoSwitchEnabled = true, isLiveVoice = false))
        assertEquals(null, ProfileCatalog.autoSwitchTarget("google-ultra-live", autoSwitchEnabled = true, isLiveVoice = true))
        assertEquals(null, ProfileCatalog.autoSwitchTarget("local-private", autoSwitchEnabled = true, isLiveVoice = true))
        assertEquals(null, ProfileCatalog.autoSwitchTarget("lan-server", autoSwitchEnabled = true, isLiveVoice = false))
    }

    // --- GeminiLiveClient ---

    @Test
    fun geminiLiveBuildSetupPayloadProducesValidPureKotlinJson() {
        val json = GeminiLiveClient.buildSetupPayload(
            model = "gemini-4-live",
            systemPrompt = "Line 1\n\"Quoted\" instruction",
            resumptionHandle = "handle-123",
        )
        val root = ProviderJson.parseObject(json)
        assertNotNull("Setup payload must be valid JSON", root)

        val setup = ProviderJson.asObject(root!!["setup"])!!
        assertEquals("models/gemini-4-live", setup["model"])

        val genConfig = ProviderJson.asObject(setup["generationConfig"])!!
        assertEquals(listOf("AUDIO"), genConfig["responseModalities"])

        val sysParts = ProviderJson.asList(ProviderJson.asObject(setup["systemInstruction"])!!["parts"])!!
        val sysText = ProviderJson.asString(ProviderJson.asObject(sysParts.first())!!["text"])
        assertEquals("Line 1\n\"Quoted\" instruction", sysText)

        val resumption = ProviderJson.asObject(setup["sessionResumption"])!!
        assertEquals("handle-123", resumption["handle"])

        val tools = ProviderJson.asList(setup["tools"])!!
        val decls = ProviderJson.asList(ProviderJson.asObject(tools.first())!!["functionDeclarations"])!!
        val decl = ProviderJson.asObject(decls.first())!!
        assertEquals(GeminiLiveClient.TOOL_NAME, decl["name"])
        assertEquals("NON_BLOCKING", decl["behavior"])
    }

    @Test
    fun geminiLiveParseToolStepsHandlesAllStepTypesAndMalformedJson() {
        val toolCallJson = """
            {
              "toolCall": {
                "functionCalls": [
                  {
                    "id": "call-42",
                    "name": "device_control",
                    "args": {
                      "steps": [
                        {"action": "tap", "x": 120, "y": 340},
                        {"action": "double_tap", "x": 50, "y": 60},
                        {"action": "long_press", "x": 70, "y": 80},
                        {"action": "swipe", "x1": 500, "y1": 760, "x2": 500, "y2": 260, "durationMs": 280},
                        {"action": "type_text", "text": "Hallo Loft"},
                        {"action": "click_node", "nodeId": "btn_send", "label": "Verstuur"},
                        {"action": "global_nav", "nav": "BACK"},
                        {"action": "open_app", "query": "WhatsApp"},
                        {"action": "wait", "durationMs": 450}
                      ]
                    }
                  }
                ]
              }
            }
        """.trimIndent()

        val steps = GeminiLiveClient.parseToolSteps(toolCallJson)
        assertEquals(9, steps.size)
        assertEquals(LoftStep.Tap(120, 340), steps[0])
        assertEquals(LoftStep.DoubleTap(50, 60), steps[1])
        assertEquals(LoftStep.LongPress(70, 80), steps[2])
        assertEquals(LoftStep.Swipe(500, 760, 500, 260, 280L), steps[3])
        assertEquals(LoftStep.TypeText("Hallo Loft"), steps[4])
        assertEquals(LoftStep.ClickNode("btn_send", "Verstuur"), steps[5])
        assertEquals(LoftStep.GlobalNav(GlobalNavAction.BACK), steps[6])
        assertEquals(LoftStep.OpenApp("WhatsApp"), steps[7])
        assertEquals(LoftStep.Wait(450L), steps[8])

        assertTrue(GeminiLiveClient.parseToolSteps("{broken json").isEmpty())
        assertTrue(GeminiLiveClient.parseToolSteps("").isEmpty())
    }

    @Test
    fun geminiLiveConnectRejectsAirGappedAndLanOnlyBeforeOpeningSocket() {
        LoftLog.clear()
        val client = GeminiLiveClient()
        val dummyKey = "AIzaSyTestSecretKey1234567890"
        val noopListener = object : GeminiLiveClient.Listener {}

        for (blockedMode in listOf(NetworkMode.AIR_GAPPED, NetworkMode.LOCAL_ONLY, NetworkMode.LAN_ONLY)) {
            try {
                client.connect(
                    apiKey = dummyKey,
                    model = "gemini-4-live",
                    networkMode = blockedMode,
                    listener = noopListener,
                )
                fail("Expected SecurityException for GeminiLiveClient in $blockedMode")
            } catch (_: SecurityException) {
                // Expected
            }
        }

        // Verify the API key was never written to logs.
        val allLogs = LoftLog.snapshot(100).joinToString("\n") { it.format() }
        assertFalse("API key must never appear in LoftLog", allLogs.contains(dummyKey))
    }

    @Test
    fun geminiLiveAudioAndFramePayloadsEncodeValidBase64() {
        val pcm = byteArrayOf(1, 2, 3, 4)
        val audioPayload = GeminiLiveClient.buildAudioPayload(pcm)
        val audioObj = ProviderJson.parseObject(audioPayload)!!
        val audio = ProviderJson.asObject(ProviderJson.asObject(audioObj["realtimeInput"])!!["audio"])!!
        assertEquals("audio/pcm;rate=16000", audio["mimeType"])
        assertEquals("AQIDBA==", audio["data"])

        val framePayload = GeminiLiveClient.buildScreenFramePayload(byteArrayOf(9, 8, 7))
        val frameObj = ProviderJson.parseObject(framePayload)!!
        val video = ProviderJson.asObject(ProviderJson.asObject(frameObj["realtimeInput"])!!["video"])!!
        assertEquals("image/jpeg", video["mimeType"])
        assertEquals("CQgH", video["data"])
    }

    // --- ElevenLabsTtsClient ---

    @Test
    fun elevenLabsDefaultsAndAllowedModelsMatchDesktop() {
        assertEquals("eleven_v4_turbo", ElevenLabsTtsClient.DEFAULT_MODEL)
        assertEquals("eleven_flash_v2_5", ElevenLabsTtsClient.FALLBACK_MODEL)
        assertEquals(
            setOf("eleven_v4_turbo", "eleven_v4", "eleven_flash_v2_5", "eleven_multilingual_v2"),
            ElevenLabsTtsClient.ALLOWED_MODELS,
        )
        assertTrue(ElevenLabsTtsClient.shouldFallback(400, "eleven_v4_turbo"))
        assertTrue(ElevenLabsTtsClient.shouldFallback(404, "eleven_v4_turbo"))
        assertTrue(ElevenLabsTtsClient.shouldFallback(422, "eleven_v4_turbo"))
        assertFalse(ElevenLabsTtsClient.shouldFallback(401, "eleven_v4_turbo"))
        assertFalse(ElevenLabsTtsClient.shouldFallback(429, "eleven_v4_turbo"))
        assertFalse(ElevenLabsTtsClient.shouldFallback(404, "eleven_flash_v2_5"))
    }

    @Test
    fun elevenLabsFallsBackToFlashV25On400And404And422() = runBlocking {
        for (status in listOf(400, 404, 422)) {
            val capturedModels = ArrayList<String>()
            val expectedAudio = byteArrayOf(10, 20, 30, 40)
            val client = ElevenLabsTtsClient { req ->
                val body = ProviderJson.parseObject(req.body.orEmpty())!!
                val modelId = ProviderJson.asString(body["model_id"])!!
                capturedModels.add(modelId)
                if (capturedModels.size == 1) {
                    HttpExchangeResponse(status, """{"detail":"model unavailable"}""".toByteArray())
                } else {
                    HttpExchangeResponse(200, expectedAudio)
                }
            }

            val result = client.synthesize(
                apiKey = "sk-elevenlabs-test-key-123456",
                voiceId = "voice_12345678",
                text = "Hallo vanuit Loft",
                networkMode = NetworkMode.GOOGLE_ULTRA,
                model = ElevenLabsTtsClient.DEFAULT_MODEL,
            )

            assertEquals(listOf("eleven_v4_turbo", "eleven_flash_v2_5"), capturedModels)
            assertEquals("eleven_flash_v2_5", result.modelUsed)
            assertTrue(result.fallbackUsed)
            assertArrayEquals(expectedAudio, result.audioBytes)
        }
    }

    @Test
    fun elevenLabsEnforcesNetworkGate() = runBlocking {
        var transportCalled = false
        val client = ElevenLabsTtsClient {
            transportCalled = true
            HttpExchangeResponse(200, byteArrayOf(1, 2, 3))
        }

        for (blockedMode in listOf(NetworkMode.AIR_GAPPED, NetworkMode.LOCAL_ONLY, NetworkMode.LAN_ONLY)) {
            try {
                client.synthesize(
                    apiKey = "sk-elevenlabs-test-key-123456",
                    voiceId = "voice_12345678",
                    text = "Test",
                    networkMode = blockedMode,
                )
                fail("Expected SecurityException for ElevenLabs in $blockedMode")
            } catch (_: SecurityException) {
                // Expected
            }
        }

        // Also blocked in GOOGLE_ULTRA when allowElevenLabs = false
        try {
            client.synthesize(
                apiKey = "sk-elevenlabs-test-key-123456",
                voiceId = "voice_12345678",
                text = "Test",
                networkMode = NetworkMode.GOOGLE_ULTRA,
                allowElevenLabs = false,
            )
            fail("Expected SecurityException when allowElevenLabs=false")
        } catch (_: SecurityException) {
            // Expected
        }

        assertFalse("Transport must never be called when NetworkGate rejects", transportCalled)
    }

    @Test
    fun elevenLabsSpeechCleaningMatchesDesktopRules() {
        assertEquals("Open Loft", ElevenLabsTtsClient.cleanForSpeech("**Open** [Loft](https://example.com)"))
        assertFalse(ElevenLabsTtsClient.shouldSpeak("klaar"))
        assertFalse(ElevenLabsTtsClient.shouldSpeak("gepauzeerd · handmatig"))
        assertTrue(ElevenLabsTtsClient.shouldSpeak("De boodschap is verstuurd."))
    }

    // --- ChatCompletionsClient ---

    @Test
    fun chatCompletionsEndpointSelectionCoversAllProvidersAndLanNormalization() {
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
            ChatCompletionsClient.resolveEndpoint(ProfileCatalog.byId("google-ultra-auto")!!),
        )
        assertEquals(
            "https://api.openai.com/v1/chat/completions",
            ChatCompletionsClient.resolveEndpoint(ProfileCatalog.byId("openai")!!),
        )
        assertEquals(
            "https://openrouter.ai/api/v1/chat/completions",
            ChatCompletionsClient.resolveEndpoint(ProfileCatalog.byId("openrouter")!!),
        )
        assertEquals(
            "https://api.deepseek.com/v1/chat/completions",
            ChatCompletionsClient.resolveEndpoint(ProfileCatalog.byId("deepseek")!!),
        )
        assertEquals(
            "http://192.168.1.42:11434/v1/chat/completions",
            ChatCompletionsClient.resolveEndpoint(
                ProfileCatalog.byId("lan-server")!!,
                customBaseUrl = "http://192.168.1.42:11434",
            ),
        )
        assertEquals(
            "http://10.0.0.5:11434/v1/chat/completions",
            ChatCompletionsClient.resolveEndpoint(
                ProfileCatalog.byId("lan-server")!!,
                customBaseUrl = "10.0.0.5:11434/v1",
            ),
        )
    }

    @Test
    fun chatCompletionsEnforcesNetworkGateAndParsesResponse() = runBlocking {
        var transportCalled = false
        val blockedClient = ChatCompletionsClient {
            transportCalled = true
            HttpExchangeResponse(200, ByteArray(0))
        }

        // OpenAI must be blocked in GOOGLE_ULTRA mode
        try {
            blockedClient.complete(
                ChatRequest(
                    profile = ProfileCatalog.byId("openai")!!,
                    messages = listOf(ChatMessage("user", "Hi")),
                    apiKey = "sk-test-1234567890",
                    networkMode = NetworkMode.GOOGLE_ULTRA,
                ),
            )
            fail("Expected SecurityException for OpenAI in GOOGLE_ULTRA")
        } catch (_: SecurityException) {
            // Expected
        }

        // Google must be blocked in AIR_GAPPED mode
        try {
            blockedClient.complete(
                ChatRequest(
                    profile = ProfileCatalog.default,
                    messages = listOf(ChatMessage("user", "Hi")),
                    apiKey = "AIzaTestKey1234567890",
                    networkMode = NetworkMode.AIR_GAPPED,
                ),
            )
            fail("Expected SecurityException for Google in AIR_GAPPED")
        } catch (_: SecurityException) {
            // Expected
        }
        assertFalse(transportCalled)

        // Successful Google completion via fake transport
        var capturedRequest: HttpExchangeRequest? = null
        val okClient = ChatCompletionsClient { req ->
            capturedRequest = req
            HttpExchangeResponse(
                200,
                """
                {
                  "model": "gemini-4-neon",
                  "choices": [{"message": {"role": "assistant", "content": "Tik op Instellingen."}}],
                  "usage": {"total_tokens": 42}
                }
                """.trimIndent().toByteArray(),
            )
        }
        val response = okClient.complete(
            ChatRequest(
                profile = ProfileCatalog.default,
                messages = listOf(ChatMessage("user", "Open instellingen")),
                apiKey = "AIzaTestKey1234567890",
                networkMode = NetworkMode.GOOGLE_ULTRA,
            ),
        )
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", capturedRequest?.url)
        assertEquals("Bearer AIzaTestKey1234567890", capturedRequest?.headers?.get("Authorization"))
        assertEquals("Tik op Instellingen.", response.content)
        assertEquals("gemini-4-neon", response.model)
        assertEquals(42, response.totalTokens)
    }

    @Test
    fun verifyGoogleKeyUsesHeaderAndRespectsNetworkGate() = runBlocking {
        LoftLog.clear()
        val testKey = "AIzaSyVerifyHeaderSecret123456"
        var capturedRequest: HttpExchangeRequest? = null
        val client = ChatCompletionsClient { req ->
            capturedRequest = req
            HttpExchangeResponse(200, """{"models":[{"name":"models/gemini-4-neon"}]}""".toByteArray())
        }

        val ok = client.verifyGoogleKey(testKey, NetworkMode.GOOGLE_ULTRA)
        assertTrue(ok.isSuccess)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1", capturedRequest?.url)
        assertEquals(testKey, capturedRequest?.headers?.get("x-goog-api-key"))
        assertFalse("API key must not be in URL", capturedRequest!!.url.contains(testKey))

        val blocked = client.verifyGoogleKey(testKey, NetworkMode.AIR_GAPPED)
        assertTrue(blocked.isFailure)
        assertTrue(blocked.exceptionOrNull() is SecurityException)

        val allLogs = LoftLog.snapshot(100).joinToString("\n") { it.format() }
        assertFalse("API key must never appear in LoftLog", allLogs.contains(testKey))
    }

    // --- Tier2Executor ---

    private class FakeSecretStore(
        initial: Map<String, String> = emptyMap(),
    ) : SecretStore {
        private val keys = LinkedHashMap(initial)
        override fun saveKey(provider: String, key: String) {
            keys[provider] = key
        }
        override fun readKey(provider: String): String? = keys[provider]
        override fun deleteKey(provider: String) {
            keys.remove(provider)
        }
        override fun hasKey(provider: String): Boolean = !keys[provider].isNullOrBlank()
    }

    private fun sampleSnapshot(isSecure: Boolean = false): UiSnapshot = UiSnapshot(
        packageName = "com.example.mail",
        isSecure = isSecure,
        nodes = listOf(
            UiNode(
                id = "n1",
                packageName = "com.example.mail",
                className = "android.widget.Button",
                text = "Verstuur",
                contentDescription = "",
                viewId = "btn_send",
                bounds = NormalizedBounds(700, 800, 950, 920),
                clickable = true,
                editable = false,
                scrollable = false,
            ),
            UiNode(
                id = "n2",
                packageName = "com.example.mail",
                className = "android.widget.EditText",
                text = "Bericht",
                contentDescription = "",
                viewId = "input_body",
                bounds = NormalizedBounds(50, 400, 950, 700),
                clickable = true,
                editable = true,
                scrollable = false,
            ),
        ),
        capturedAtMs = 1_700_000_000_000L,
    )

    @Test
    fun tier2ParserHandlesCleanFencedProsePlainTextAndInvalidSteps() {
        // 1. Clean JSON with all step kinds
        val clean = """
            {
              "reply": "Ik voer het plan uit.",
              "steps": [
                {"action": "tap", "x": 100, "y": 200, "label": "Menu"},
                {"action": "double_tap", "x": 120, "y": 220},
                {"action": "long_press", "x": 140, "y": 240},
                {"action": "swipe", "x1": 500, "y1": 760, "x2": 500, "y2": 260, "durationMs": 280},
                {"action": "type", "text": "Hallo {wereld}"},
                {"action": "click_node", "nodeId": "n1", "label": "Verstuur"},
                {"action": "global", "nav": "HOME"},
                {"action": "open_app", "query": "Agenda"},
                {"action": "wait", "durationMs": 400}
              ]
            }
        """.trimIndent()
        val cleanResult = Tier2Executor.parseTier2ModelResponse(clean) as Tier2Result.ActionPlan
        assertEquals("Ik voer het plan uit.", cleanResult.spokenReply)
        assertEquals(9, cleanResult.steps.size)
        assertEquals(LoftStep.Tap(100, 200), cleanResult.steps[0])
        assertEquals(LoftStep.DoubleTap(120, 220), cleanResult.steps[1])
        assertEquals(LoftStep.LongPress(140, 240), cleanResult.steps[2])
        assertEquals(LoftStep.Swipe(500, 760, 500, 260, 280L), cleanResult.steps[3])
        assertEquals(LoftStep.TypeText("Hallo {wereld}"), cleanResult.steps[4])
        assertEquals(LoftStep.ClickNode("n1", "Verstuur"), cleanResult.steps[5])
        assertEquals(LoftStep.GlobalNav(GlobalNavAction.HOME), cleanResult.steps[6])
        assertEquals(LoftStep.OpenApp("Agenda"), cleanResult.steps[7])
        assertEquals(LoftStep.Wait(400L), cleanResult.steps[8])
        assertTrue(cleanResult.targetLabels.contains("Menu"))
        assertTrue(cleanResult.targetLabels.contains("Verstuur"))

        // 2. Markdown code-fenced JSON
        val fenced = "```json\n{\"reply\": \"Terug.\", \"steps\": [{\"action\": \"global\", \"nav\": \"BACK\"}]}\n```"
        val fencedResult = Tier2Executor.parseTier2ModelResponse(fenced) as Tier2Result.ActionPlan
        assertEquals("Terug.", fencedResult.spokenReply)
        assertEquals(listOf(LoftStep.GlobalNav(GlobalNavAction.BACK)), fencedResult.steps)

        // 3. Prose-wrapped JSON with stray braces in prose and string
        val proseWrapped = """
            Natuurlijk! Ik open de app voor je:
            {"reply": "Agenda geopend {ok}", "steps": [{"action": "open_app", "query": "Agenda"}]}
            Laat maar weten als ik nog iets kan doen.
        """.trimIndent()
        val proseResult = Tier2Executor.parseTier2ModelResponse(proseWrapped) as Tier2Result.ActionPlan
        assertEquals("Agenda geopend {ok}", proseResult.spokenReply)
        assertEquals(listOf(LoftStep.OpenApp("Agenda")), proseResult.steps)

        // 4. Plain text reply -> ReplyOnly
        val plain = Tier2Executor.parseTier2ModelResponse("Het is vandaag 19 graden in Drachten.")
        assertEquals(Tier2Result.ReplyOnly("Het is vandaag 19 graden in Drachten."), plain)

        // 5. Invalid/unknown/out-of-bounds steps skipped safely
        val mixed = """
            {
              "reply": "Alleen geldige stappen.",
              "steps": [
                {"action": "shell_exec", "cmd": "rm -rf /"},
                {"action": "tap", "x": 1500, "y": 500},
                {"action": "type", "text": ""},
                {"action": "global", "nav": "INVALID_KEY"},
                {"action": "tap", "x": 250, "y": 350}
              ]
            }
        """.trimIndent()
        val mixedResult = Tier2Executor.parseTier2ModelResponse(mixed) as Tier2Result.ActionPlan
        assertEquals(listOf(LoftStep.Tap(250, 350)), mixedResult.steps)
    }

    @Test
    fun tier2ExecutorBlocksAirGappedAndMissingKeyWithoutNetworkCalls() = runBlocking {
        var transportCalled = false
        val client = ChatCompletionsClient {
            transportCalled = true
            HttpExchangeResponse(200, ByteArray(0))
        }
        val executor = Tier2Executor(
            secretStore = FakeSecretStore(mapOf("google" to "AIzaSyTier2Secret12345678")),
            chatClient = client,
        )

        // AIR_GAPPED must block immediately without network call
        val airGapped = executor.execute(
            prompt = "Open mijn agenda",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.AIR_GAPPED,
            snapshot = sampleSnapshot(),
        )
        assertTrue(airGapped is Tier2Result.Blocked)
        val airBlocked = airGapped as Tier2Result.Blocked
        assertFalse(airBlocked.needsKey)
        assertTrue(airBlocked.userMessage.contains("100% privé-modus"))

        // Missing key returns Blocked(needsKey = true)
        val noKeyExecutor = Tier2Executor(
            secretStore = FakeSecretStore(),
            chatClient = client,
        )
        val missingKey = noKeyExecutor.execute(
            prompt = "Open mijn agenda",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = sampleSnapshot(),
        )
        assertTrue(missingKey is Tier2Result.Blocked)
        val keyBlocked = missingKey as Tier2Result.Blocked
        assertTrue(keyBlocked.needsKey)
        assertTrue(keyBlocked.userMessage.contains(ProfileCatalog.default.name))

        // Non-Google cloud profile blocked in GOOGLE_ULTRA mode
        val wrongMode = executor.execute(
            prompt = "Open mijn agenda",
            profile = ProfileCatalog.byId("openai")!!,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = sampleSnapshot(),
        )
        assertTrue(wrongMode is Tier2Result.Blocked)
        assertFalse((wrongMode as Tier2Result.Blocked).needsKey)

        assertFalse("Transport must never be called when Tier 2 is blocked", transportCalled)
    }

    @Test
    fun tier2ExecutorSendsMultimodalPayloadEnrichesTargetLabelsAndRespectsFlagSecure() = runBlocking {
        LoftLog.clear()
        val secretKey = "AIzaSyTier2LiveKey987654321"
        val capturedBodies = ArrayList<String>()
        val client = ChatCompletionsClient { req ->
            capturedBodies.add(req.body.orEmpty())
            HttpExchangeResponse(
                200,
                """
                {
                  "model": "gemini-4-neon",
                  "choices": [{
                    "message": {
                      "role": "assistant",
                      "content": "```json\n{\"reply\": \"Ik tik op Verstuur.\", \"steps\": [{\"action\": \"tap\", \"x\": 820, \"y\": 860}]}\n```"
                    }
                  }],
                  "usage": {"total_tokens": 99}
                }
                """.trimIndent().toByteArray(),
            )
        }
        val executor = Tier2Executor(
            secretStore = FakeSecretStore(mapOf("google" to secretKey)),
            chatClient = client,
        )

        // Normal snapshot includes base64 screenshot and enriches target label from bounds hit ("Verstuur")
        val result = executor.execute(
            prompt = "Verstuur dit bericht",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = sampleSnapshot(isSecure = false),
            screenshotBase64Jpeg = "AAECAw==",
        )
        assertTrue(result is Tier2Result.ActionPlan)
        val plan = result as Tier2Result.ActionPlan
        assertEquals(listOf(LoftStep.Tap(820, 860)), plan.steps)
        assertTrue("Expected snapshot node label 'Verstuur' in targetLabels", plan.targetLabels.contains("Verstuur"))
        assertTrue(capturedBodies[0].contains("data:image/jpeg;base64,AAECAw=="))

        // FLAG_SECURE strips screenshot before sending
        executor.execute(
            prompt = "Lees het scherm",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = sampleSnapshot(isSecure = true),
            screenshotBase64Jpeg = "SECRET_FRAME_BASE64",
        )
        assertFalse(
            "FLAG_SECURE must strip screenshot from Tier 2 request",
            capturedBodies[1].contains("SECRET_FRAME_BASE64"),
        )

        val allLogs = LoftLog.snapshot(100).joinToString("\n") { it.format() }
        assertFalse("API key must never appear in LoftLog", allLogs.contains(secretKey))
    }

    @Test
    fun tier2ExecutorSupportsMultimodalAudioBase64WavInputAndStillBlocksAirGapped() = runBlocking {
        var capturedBody: String? = null
        val client = ChatCompletionsClient { req ->
            capturedBody = req.body
            HttpExchangeResponse(
                200,
                """
                {
                  "model": "gemini-4-neon",
                  "choices": [{
                    "message": {
                      "role": "assistant",
                      "content": "{\"reply\": \"Instellingen worden geopend.\", \"steps\": [{\"action\": \"open_app\", \"query\": \"Instellingen\"}]}"
                    }
                  }]
                }
                """.trimIndent().toByteArray(),
            )
        }
        val executor = Tier2Executor(
            secretStore = FakeSecretStore(mapOf("google" to "AIzaSyAudioFallbackKey123456")),
            chatClient = client,
        )

        val result = executor.execute(
            prompt = "",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = sampleSnapshot(),
            audioBase64Wav = "UklGRg==",
        )
        assertTrue(result is Tier2Result.ActionPlan)
        val plan = result as Tier2Result.ActionPlan
        assertEquals(listOf(LoftStep.OpenApp("Instellingen")), plan.steps)

        val root = ProviderJson.parseObject(capturedBody.orEmpty())!!
        val messages = ProviderJson.asList(root["messages"])!!
        val userMessage = ProviderJson.asObject(messages.last())!!
        val contentParts = ProviderJson.asList(userMessage["content"])!!
        val audioPart = contentParts
            .mapNotNull { ProviderJson.asObject(it) }
            .firstOrNull { ProviderJson.asString(it["type"]) == "input_audio" }
        assertNotNull("Expected input_audio multimodal part", audioPart)
        val inputAudio = ProviderJson.asObject(audioPart!!["input_audio"])!!
        assertEquals("UklGRg==", inputAudio["data"])
        assertEquals("wav", inputAudio["format"])

        // AIR_GAPPED must still block audio voice turns with zero network traffic
        capturedBody = null
        val blocked = executor.execute(
            prompt = "",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.AIR_GAPPED,
            snapshot = sampleSnapshot(),
            audioBase64Wav = "UklGRg==",
        )
        assertTrue(blocked is Tier2Result.Blocked)
        assertEquals(null, capturedBody)
    }

    @Test
    fun tier2ExecutorReturnsFriendlyMessageWhenLocalLoopbackOllamaIsUnreachable() = runBlocking {
        val localProfile = ProfileCatalog.byId("local-private")!!

        // 1. Direct ConnectException on 127.0.0.1:11434
        val connectRefusedClient = ChatCompletionsClient {
            throw ConnectException("Failed to connect to /127.0.0.1:11434")
        }
        val executor1 = Tier2Executor(
            secretStore = FakeSecretStore(),
            chatClient = connectRefusedClient,
        )
        val result1 = executor1.execute(
            prompt = "Open instellingen",
            profile = localProfile,
            networkMode = NetworkMode.LOCAL_ONLY,
            snapshot = sampleSnapshot(),
        )
        assertEquals(
            Tier2Result.Error("Geen lokale Ollama-server op dit toestel. Kies 'Auto' of 'Live' voor Google AI."),
            result1,
        )

        // 2. Wrapped IOException with ECONNREFUSED message
        val econnrefusedClient = ChatCompletionsClient {
            throw IOException("socket error: ECONNREFUSED (Connection refused)")
        }
        val executor2 = Tier2Executor(
            secretStore = FakeSecretStore(),
            chatClient = econnrefusedClient,
        )
        val result2 = executor2.execute(
            prompt = "Open instellingen",
            profile = localProfile,
            networkMode = NetworkMode.LOCAL_ONLY,
            snapshot = sampleSnapshot(),
        )
        assertEquals(
            Tier2Result.Error("Geen lokale Ollama-server op dit toestel. Kies 'Auto' of 'Live' voor Google AI."),
            result2,
        )

        // 3. Non-loopback cloud endpoint ConnectException keeps generic AI error (not local Ollama message)
        val cloudExecutor = Tier2Executor(
            secretStore = FakeSecretStore(mapOf("google" to "AIzaSyCloudTimeout123456")),
            chatClient = connectRefusedClient,
        )
        val cloudResult = cloudExecutor.execute(
            prompt = "Open instellingen",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = sampleSnapshot(),
        )
        assertTrue(cloudResult is Tier2Result.Error)
        assertFalse((cloudResult as Tier2Result.Error).userMessage.contains("Ollama"))
    }

    @Test
    fun tier2ExecutorRoutesGoogleUltraAutoToCarbonForComplexPromptsAndRespectsOverride() = runBlocking {
        val requestedModels = ArrayList<String>()
        val client = ChatCompletionsClient { req ->
            val bodyObj = ProviderJson.parseObject(req.body.orEmpty())!!
            val model = ProviderJson.asString(bodyObj["model"])!!
            requestedModels.add(model)
            HttpExchangeResponse(
                200,
                """
                {
                  "model": "$model",
                  "choices": [{"message": {"role": "assistant", "content": "{\"reply\": \"Klaar.\", \"steps\": []}"}}]
                }
                """.trimIndent().toByteArray(),
            )
        }
        val executor = Tier2Executor(
            secretStore = FakeSecretStore(mapOf("google" to "AIzaSyAutoRoutingKey123456")),
            chatClient = client,
        )

        // 1. Short simple action stays on fast model (gemini-4-neon)
        executor.execute(
            prompt = "Open agenda",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = sampleSnapshot(),
        )
        // 2. Complex multi-step analytical prompt auto-escalates to deep model (gemini-4-carbon)
        executor.execute(
            prompt = "Vergelijk deze drie facturen stap voor stap, vat alle verschillen samen en bereken het totaalbedrag inclusief btw voor het kwartaaloverzicht.",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = sampleSnapshot(),
        )
        // 3. Explicit preferDeepModel = false overrides back to fast model
        executor.execute(
            prompt = "Vergelijk deze drie facturen stap voor stap en vat samen",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = sampleSnapshot(),
            preferDeepModel = false,
        )
        // 4. Explicit preferDeepModel = true forces deep model
        executor.execute(
            prompt = "Open agenda",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = sampleSnapshot(),
            preferDeepModel = true,
        )

        assertEquals(
            listOf("gemini-4-neon", "gemini-4-carbon", "gemini-4-neon", "gemini-4-carbon"),
            requestedModels,
        )
    }

    @Test
    fun tier2ExecutorUsesCustomLanBaseUrlAndEnforcesNetworkGate() = runBlocking {
        val capturedUrls = ArrayList<String>()
        val client = ChatCompletionsClient { req ->
            capturedUrls.add(req.url)
            HttpExchangeResponse(
                200,
                """
                {
                  "model": "qwen3-vl:2b-instruct",
                  "choices": [{"message": {"role": "assistant", "content": "{\"reply\": \"LAN OK.\", \"steps\": []}"}}]
                }
                """.trimIndent().toByteArray(),
            )
        }
        val executor = Tier2Executor(
            secretStore = FakeSecretStore(),
            chatClient = client,
        )
        val lanProfile = ProfileCatalog.byId("lan-server")!!

        // Valid RFC1918 LAN server succeeds in LAN_ONLY
        val lanResult = executor.execute(
            prompt = "Lees het scherm",
            profile = lanProfile,
            networkMode = NetworkMode.LAN_ONLY,
            snapshot = sampleSnapshot(),
            customBaseUrl = "http://192.168.2.55:11434",
        )
        assertEquals(Tier2Result.ReplyOnly("LAN OK."), lanResult)
        assertEquals(listOf("http://192.168.2.55:11434/v1/chat/completions"), capturedUrls)

        // Public host supplied as customBaseUrl in LAN_ONLY MUST be blocked by NetworkGate
        val blockedResult = executor.execute(
            prompt = "Lees het scherm",
            profile = lanProfile,
            networkMode = NetworkMode.LAN_ONLY,
            snapshot = sampleSnapshot(),
            customBaseUrl = "https://api.openai.com/v1/chat/completions",
        )
        assertTrue(blockedResult is Tier2Result.Blocked)
        assertEquals(1, capturedUrls.size)
    }

    @Test
    fun tier2ParserParsesContinueNeedsFollowUpFlag() {
        val followUpJson = """
            {"reply": "WhatsApp geopend, ik wacht op het scherm.", "continue": true, "steps": [{"action": "open_app", "query": "WhatsApp"}]}
        """.trimIndent()
        val planWithFollowUp = Tier2Executor.parseTier2ModelResponse(followUpJson) as Tier2Result.ActionPlan
        assertTrue(planWithFollowUp.needsFollowUp)

        val doneJson = """
            {"reply": "Klaar.", "continue": false, "steps": [{"action": "tap", "x": 400, "y": 400}]}
        """.trimIndent()
        val planDone = Tier2Executor.parseTier2ModelResponse(doneJson) as Tier2Result.ActionPlan
        assertFalse(planDone.needsFollowUp)

        val omittedJson = """
            {"reply": "Klaar.", "steps": [{"action": "tap", "x": 400, "y": 400}]}
        """.trimIndent()
        val planOmitted = Tier2Executor.parseTier2ModelResponse(omittedJson) as Tier2Result.ActionPlan
        assertFalse(planOmitted.needsFollowUp)
    }

    @Test
    fun profileCatalogExposesSingleSourceOfTruthEndpointConstants() {
        assertEquals(ProfileCatalog.GOOGLE_OPENAI_ENDPOINT, ChatCompletionsClient.GOOGLE_OPENAI_ENDPOINT)
        assertEquals(ProfileCatalog.GOOGLE_MODELS_VERIFY_URL, ChatCompletionsClient.GOOGLE_MODELS_VERIFY_URL)
        assertEquals(ProfileCatalog.OPENAI_ENDPOINT, ChatCompletionsClient.OPENAI_ENDPOINT)
        assertEquals(ProfileCatalog.OPENROUTER_ENDPOINT, ChatCompletionsClient.OPENROUTER_ENDPOINT)
        assertEquals(ProfileCatalog.DEEPSEEK_ENDPOINT, ChatCompletionsClient.DEEPSEEK_ENDPOINT)
        assertEquals(ProfileCatalog.LOCAL_OLLAMA_ENDPOINT, ChatCompletionsClient.LOCAL_OLLAMA_ENDPOINT)
        assertEquals(ProfileCatalog.LAN_DEFAULT_ENDPOINT, ProfileCatalog.byId("lan-server")!!.defaultEndpoint)
        assertEquals(ProfileCatalog.GOOGLE_LIVE_ENDPOINT, ProfileCatalog.byId("google-ultra-live")!!.defaultEndpoint)
    }

    @Test
    fun tier2ExecutorUsesRaisedMaxTokensLogsFinishReasonAndNeverLogsRawUiText() = runBlocking {
        LoftLog.clear()
        val capturedMaxTokens = ArrayList<Int>()
        val client = ChatCompletionsClient { req ->
            val bodyObj = ProviderJson.parseObject(req.body.orEmpty())!!
            capturedMaxTokens.add(ProviderJson.asInt(bodyObj["max_tokens"])!!)
            val model = ProviderJson.asString(bodyObj["model"])!!
            HttpExchangeResponse(
                200,
                """
                {
                  "model": "$model",
                  "choices": [{
                    "finish_reason": "stop",
                    "message": {"role": "assistant", "content": "{\"reply\": \"Klaar.\", \"steps\": []}"}
                  }],
                  "usage": {"total_tokens": 120}
                }
                """.trimIndent().toByteArray(),
            )
        }
        val executor = Tier2Executor(
            secretStore = FakeSecretStore(mapOf("google" to "AIzaSyTokenBudgetKey123456")),
            chatClient = client,
        )

        val sensitiveSubject = "SnappCar privéfactuur #99421"
        val sensitiveEmail = "jan.jansen@prive-domein.nl"
        val privateSnapshot = UiSnapshot(
            packageName = "com.google.android.gm",
            isSecure = false,
            nodes = listOf(
                UiNode(
                    id = "mail1",
                    packageName = "com.google.android.gm",
                    className = "android.widget.TextView",
                    text = sensitiveSubject,
                    contentDescription = sensitiveEmail,
                    viewId = "subject",
                    bounds = NormalizedBounds(40, 200, 960, 320),
                    clickable = true,
                    editable = false,
                    scrollable = false,
                ),
            ),
            capturedAtMs = 1_700_000_000_000L,
        )

        // Fast route -> 2048 max_tokens
        executor.execute(
            prompt = "Open mail van SnappCar",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = privateSnapshot,
        )
        // Deep route (Auto escalated) -> 4096 max_tokens
        executor.execute(
            prompt = "Vergelijk alle facturen stap voor stap en vat de verschillen samen",
            profile = ProfileCatalog.default,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = privateSnapshot,
        )
        // Explicit google-ultra-deep profile -> 4096 max_tokens
        executor.execute(
            prompt = "Korte vraag",
            profile = ProfileCatalog.byId("google-ultra-deep")!!,
            networkMode = NetworkMode.GOOGLE_ULTRA,
            snapshot = privateSnapshot,
        )

        assertEquals(listOf(2048, 4096, 4096), capturedMaxTokens)

        val allLogs = LoftLog.snapshot(200).joinToString("\n") { it.format() }
        assertTrue("Expected finishReason=stop in DEBUG logs", allLogs.contains("finishReason=stop"))
        assertTrue("Expected structural clickableCount in TRACE logs", allLogs.contains("clickableCount=1"))
        assertFalse("Raw UI text must never leak into LoftLog", allLogs.contains(sensitiveSubject))
        assertFalse("Raw UI email must never leak into LoftLog", allLogs.contains(sensitiveEmail))

        // Verify parseChatResponse preserves finishReason="length" when truncated
        val truncated = ChatCompletionsClient.parseChatResponse(
            """{"model":"gemini-4-neon","choices":[{"finish_reason":"length","message":{"role":"assistant","content":""}}]}""",
            fallbackModel = "gemini-4-neon",
            endpoint = ProfileCatalog.GOOGLE_OPENAI_ENDPOINT,
        )
        assertEquals("length", truncated.finishReason)
    }

    // --- Hard-Mute & Privacy Pause Contracts ---

    @Test
    fun geminiLiveHardMuteBlocksConnectAndSendsCleanlyWithoutExceptions() {
        LoftLog.clear()
        val client = GeminiLiveClient()
        val noopListener = object : GeminiLiveClient.Listener {}

        assertFalse(client.isMuted)
        client.hardMute("Privacy-pauze")
        assertTrue(client.isMuted)

        // While muted, connect must return cleanly without throwing or opening a socket.
        client.connect(
            apiKey = "AIzaSyMutedTestKey1234567890",
            model = "gemini-4-live",
            networkMode = NetworkMode.GOOGLE_ULTRA,
            listener = noopListener,
        )
        assertFalse(client.isConnected())
        assertFalse(client.sendAudioChunkPcm16(byteArrayOf(1, 2, 3, 4)))
        assertFalse(client.sendScreenFrameJpeg(byteArrayOf(5, 6, 7)))
        assertFalse(client.sendTextTurn("Hallo"))
        assertFalse(client.sendToolResponse("call-1", "ok"))

        // Idempotent second hardMute + clean unmute
        client.hardMute()
        assertTrue(client.isMuted)
        client.setMuted(false)
        assertFalse(client.isMuted)
    }

    @Test
    fun audioBridgeAndSpeechEnginesEnforceHardMuteGuards() = runBlocking {
        // 1. AudioBridge hard-mute rejects capture, silent VAD, utterance WAV, and playback cleanly
        val bridge = AudioBridge(context = null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var captureLevel = -1f
            var playbackLevel = -1f
            bridge.onCaptureAudioLevel = { captureLevel = it }
            bridge.onPlaybackAudioLevel = { playbackLevel = it }

            bridge.hardMute()
            assertTrue(bridge.isMuted)
            assertEquals(0f, captureLevel, 0.001f)
            assertEquals(0f, playbackLevel, 0.001f)
            assertFalse(bridge.startCapture(scope) {})
            assertFalse(bridge.startSilentWakewordLoop(scope, onSpeechDetected = {}))
            assertEquals(null, bridge.recordUtteranceWav())
            assertFalse(bridge.playPcm24k(byteArrayOf(1, 2, 3, 4)))

            bridge.setMuted(false)
            assertFalse(bridge.isMuted)
        } finally {
            bridge.release()
            scope.cancel()
        }

        // 2. SpeechWakewordController pure-JVM mute guards block starts and backoff restarts
        assertFalse(SpeechWakewordController.shouldAllowStart(muted = true, released = false))
        assertFalse(SpeechWakewordController.shouldAllowStart(muted = false, released = true))
        assertTrue(SpeechWakewordController.shouldAllowStart(muted = false, released = false))
        assertFalse(
            SpeechWakewordController.shouldScheduleRestart(
                muted = true,
                released = false,
                isWakewordMode = true,
                permissionBlocked = false,
            ),
        )
        assertTrue(
            SpeechWakewordController.shouldScheduleRestart(
                muted = false,
                released = false,
                isWakewordMode = true,
                permissionBlocked = false,
            ),
        )

        // 3. SpeechOutputEngine muted routing skips both Android TTS and ElevenLabs
        assertEquals(
            TtsRouteAction.SKIP_OFF,
            SpeechOutputEngine.resolveRoute(
                text = "Ik open WhatsApp.",
                engine = "android",
                networkMode = NetworkMode.GOOGLE_ULTRA,
                hasElevenLabsKey = true,
                muted = true,
            ),
        )
        assertEquals(
            TtsRouteAction.SKIP_OFF,
            SpeechOutputEngine.resolveRoute(
                text = "Ik open WhatsApp.",
                engine = "elevenlabs",
                networkMode = NetworkMode.GOOGLE_ULTRA,
                hasElevenLabsKey = true,
                muted = true,
            ),
        )

        // 4. VoiceForegroundNotifier mute latch state transitions
        val notifier = VoiceForegroundNotifier()
        assertFalse(notifier.isMuted)
        notifier.setMuted(true)
        assertTrue(notifier.isMuted)
        notifier.setMuted(false)
        assertFalse(notifier.isMuted)
    }
}
