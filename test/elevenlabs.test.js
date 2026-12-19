const test = require("node:test");
const assert = require("node:assert/strict");
const {
  DEFAULT_MODEL,
  FALLBACK_MODEL,
  ALLOWED_MODELS,
  cleanForSpeech,
  shouldSpeak,
  readElevenLabsKey,
  saveElevenLabsKey,
  listVoices,
  listModels,
  synthesize,
  resetUnavailableModels,
} = require("../app/elevenlabs");
const { NetworkGate, createGatedFetch } = require("../app/network-gate");

function mockKeyStore(available = true, backend = "kwallet6") {
  return {
    isEncryptionAvailable: () => available,
    getSelectedStorageBackend: () => backend,
    encryptString: (text) => Buffer.from("enc:" + text, "utf8"),
    decryptString: (buf) => {
      const s = buf.toString("utf8");
      if (!s.startsWith("enc:")) throw Error("bad");
      return s.slice(4);
    },
  };
}

test("cleanForSpeech and shouldSpeak format text and ignore status labels", () => {
  assert.equal(
    cleanForSpeech("Check [Google](https://google.com) and *scroll* `down`."),
    "Check Google and scroll down.",
  );
  assert.equal(
    cleanForSpeech("Open https://example.com right now"),
    "Open right now",
  );
  assert.equal(shouldSpeak("Done"), false);
  assert.equal(shouldSpeak("Klaar"), false);
  assert.equal(shouldSpeak("Luisteren…"), false);
  assert.equal(shouldSpeak("Paused · You took control"), false);
  assert.equal(shouldSpeak("Marked · Play"), false);
  assert.equal(shouldSpeak("Ik heb het voor je opgezocht."), true);
});

test("saveElevenLabsKey and readElevenLabsKey protect credentials with safeStorage or env", () => {
  const store = mockKeyStore(true);
  const next = saveElevenLabsKey({}, "xi-secret-12345", store, {});
  assert.ok(next.elevenLabsSecret);
  assert.notEqual(next.elevenLabsSecret, "xi-secret-12345");
  assert.equal(readElevenLabsKey(next, store, {}), "xi-secret-12345");

  // Corrupted or wrong-store ciphertext returns empty instead of throwing.
  assert.equal(
    readElevenLabsKey({ elevenLabsSecret: "bm9wZQ==" }, store, {}),
    "",
  );

  // Environment variable wins cleanly without persisting plaintext.
  const fromEnv = saveElevenLabsKey(next, "xi-env-key", store, {
    ELEVENLABS_API_KEY: "xi-env-key",
  });
  assert.equal(fromEnv.elevenLabsSecret, undefined);
  assert.equal(
    readElevenLabsKey(fromEnv, store, { ELEVENLABS_API_KEY: "xi-env-key" }),
    "xi-env-key",
  );

  // Refuses saving if system key store is unavailable / basic_text.
  assert.throws(
    () => saveElevenLabsKey({}, "xi-abc", mockKeyStore(false), {}),
    /ELEVENLABS_API_KEY/,
  );
  assert.throws(
    () => saveElevenLabsKey({}, "xi-abc", mockKeyStore(true, "basic_text"), {}),
    /ELEVENLABS_API_KEY/,
  );

  // Removal deletes saved secret.
  const cleared = saveElevenLabsKey(next, "", store, {});
  assert.equal(cleared.elevenLabsSecret, undefined);
});

test("listVoices sorts Pro custom voices first, skips invalid IDs, and masks 401 errors", async () => {
  const voices = await listVoices("xi-test-key", async (url, opts) => {
    assert.equal(url, "https://api.elevenlabs.io/v1/voices");
    assert.equal(opts.headers["xi-api-key"], "xi-test-key");
    assert.equal(opts.redirect, "error");
    return Response.json({
      voices: [
        { voice_id: "premade12345", name: "Rachel", category: "premade" },
        { voice_id: "bad id!", name: "Invalid", category: "cloned" },
        {
          voice_id: "cloned123456",
          name: "My Pro Voice",
          category: "cloned",
          labels: { accent: "dutch" },
        },
        {
          voice_id: "prof98765432",
          name: "Studio Host",
          category: "professional",
        },
      ],
    });
  });
  assert.deepEqual(
    voices.map((v) => v.name),
    ["My Pro Voice", "Studio Host", "Rachel"],
  );

  await assert.rejects(
    listVoices(
      "xi-secret-leak-check",
      async () => new Response("bad key xi-secret-leak-check", { status: 401 }),
    ),
    (err) =>
      err.message === "ElevenLabs didn’t accept this key." &&
      !err.message.includes("xi-secret-leak-check"),
  );
});

test("synthesize encodes MP3 via NetworkGate and blocks under Air-Gapped lock", async () => {
  const requests = [];
  const audio = await synthesize(
    {
      apiKey: "xi-test-key",
      voiceId: "cloned123456",
      text: "Hallo wereld!",
    },
    async (url, opts) => {
      requests.push({ url, opts });
      assert.equal(
        url,
        "https://api.elevenlabs.io/v1/text-to-speech/cloned123456?output_format=mp3_44100_128&optimize_streaming_latency=3",
      );
      const body = JSON.parse(opts.body);
      assert.equal(body.model_id, DEFAULT_MODEL);
      assert.equal(body.text, "Hallo wereld!");
      return new Response(Buffer.from("MP3BYTES"), { status: 200 });
    },
  );
  assert.equal(audio.mime, "audio/mpeg");
  assert.equal(Buffer.from(audio.data, "base64").toString(), "MP3BYTES");
  assert.equal(requests.length, 1);

  const gate = new NetworkGate({ airGapped: true }, {});
  const gatedFetch = createGatedFetch(() => gate, "cloud", assert.fail);
  await assert.rejects(
    synthesize(
      { apiKey: "xi-test-key", voiceId: "cloned123456", text: "Blocked" },
      gatedFetch,
    ),
    (err) => err.code === "NETWORK_BLOCKED",
  );
});

test("DEFAULT_MODEL is eleven_v4_turbo, listModels filters TTS models, and synthesize falls back on 422", async () => {
  assert.equal(DEFAULT_MODEL, "eleven_v4_turbo");
  assert.deepEqual(ALLOWED_MODELS, [
    "eleven_v4_turbo",
    "eleven_v4",
    "eleven_flash_v2_5",
    "eleven_multilingual_v2",
  ]);

  const models = await listModels("xi-test-key", async (url, opts) => {
    assert.equal(url, "https://api.elevenlabs.io/v1/models");
    assert.equal(opts.headers["xi-api-key"], "xi-test-key");
    return Response.json([
      {
        model_id: "eleven_v4_turbo",
        name: "Eleven v4 Turbo",
        can_do_text_to_speech: true,
      },
      {
        model_id: "scribe_v1",
        name: "Scribe",
        can_do_text_to_speech: false,
      },
    ]);
  });
  assert.deepEqual(models, [
    { id: "eleven_v4_turbo", name: "Eleven v4 Turbo" },
  ]);

  const tried = [];
  const audio = await synthesize(
    {
      apiKey: "xi-test-key",
      voiceId: "cloned123456",
      text: "Test v4 fallback",
      model: "eleven_v4_turbo",
    },
    async (_url, opts) => {
      const body = JSON.parse(opts.body);
      tried.push(body.model_id);
      if (body.model_id === "eleven_v4_turbo")
        return new Response("unsupported", { status: 422 });
      return new Response(Buffer.from("FALLBACKMP3"), { status: 200 });
    },
  );
  assert.deepEqual(tried, ["eleven_v4_turbo", FALLBACK_MODEL]);
  assert.equal(audio.model, FALLBACK_MODEL);
  assert.equal(audio.fallbackUsed, true);

  // Auth errors never trigger a silent model fallback.
  await assert.rejects(
    synthesize(
      {
        apiKey: "xi-bad-key",
        voiceId: "cloned123456",
        text: "Blocked auth",
        model: "eleven_v4_turbo",
      },
      async () => new Response("unauthorized", { status: 401 }),
    ),
    /didn’t accept this key/,
  );
});

test("synthesize caches unavailable ElevenLabs models to skip duplicate failed roundtrips", async () => {
  resetUnavailableModels();
  const seen = [];
  const fakeFetch = async (_url, init) => {
    const body = JSON.parse(init.body);
    seen.push(body.model_id);
    if (body.model_id === "eleven_v4_turbo") {
      return new Response("not found", { status: 404 });
    }
    return new Response(Buffer.from([1, 2, 3]), { status: 200 });
  };
  const first = await synthesize(
    {
      apiKey: "xi-cache-test",
      voiceId: "cloned123456",
      text: "First call",
      model: "eleven_v4_turbo",
    },
    fakeFetch,
  );
  const second = await synthesize(
    {
      apiKey: "xi-cache-test",
      voiceId: "cloned123456",
      text: "Second call",
      model: "eleven_v4_turbo",
    },
    fakeFetch,
  );
  assert.equal(first.model, "eleven_flash_v2_5");
  assert.equal(first.fallbackUsed, true);
  assert.equal(second.model, "eleven_flash_v2_5");
  assert.equal(second.fallbackUsed, true);
  // First call tries v4_turbo then flash_v2_5; second call jumps straight to flash_v2_5!
  assert.deepEqual(seen, [
    "eleven_v4_turbo",
    "eleven_flash_v2_5",
    "eleven_flash_v2_5",
  ]);
  resetUnavailableModels();
});
