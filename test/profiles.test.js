const test = require("node:test");
const assert = require("node:assert/strict");
const { EventEmitter } = require("node:events");
const {
  PROFILES,
  getProfile,
  selectGoogleModel,
  matchProfileSwitch,
  activeProfileFromConfig,
  autoSwitchTarget,
} = require("../app/profiles");
const ai = require("../app/ai");
const { Google } = require("../app/openai");
const { google: googleWire } = require("../app/gemini-wire");
const { Gemini, ScreenStream } = require("../app/gemini");
const {
  takeProviderEnvironment,
  modelSettings,
  readKey,
  credentials,
} = require("../app/providers");

test("Google is first in ai.services and includes gemini-4-carbon in models and known", () => {
  assert.equal(ai.services[0].name, "Google");
  const ids = ai.services[0].models.map((m) => m.id);
  assert.ok(ids.includes("gemini-4-live"));
  assert.ok(ids.includes("gemini-4-neon"));
  assert.ok(ids.includes("gemini-4-carbon"));
  assert.equal(ai.modelName("gemini-4-carbon"), "Gemini 4 Carbon");
});

test("PROFILES defines Google-first entries and all supported provider profiles", () => {
  const keys = Object.keys(PROFILES);
  assert.equal(keys[0], "google-ultra-auto");
  for (const id of [
    "google-ultra-auto",
    "google-ultra-live",
    "google-ultra-fast",
    "google-ultra-deep",
    "local-private",
    "lan-server",
    "openai",
    "chatgpt",
    "openrouter",
    "vercel",
    "deepseek",
    "trustedrouter",
  ]) {
    assert.ok(getProfile(id), id);
  }
  assert.equal(getProfile("nonexistent"), null);
  assert.equal(getProfile(null), null);
});

test("selectGoogleModel routes auto prompts between Neon and Carbon and honors fixed profiles", () => {
  assert.equal(
    selectGoogleModel("Open Safari", "google-ultra-live"),
    "gemini-4-live",
  );
  assert.equal(
    selectGoogleModel("Analyze this report", "google-ultra-fast"),
    "gemini-4-neon",
  );
  assert.equal(
    selectGoogleModel("Click Save", "google-ultra-deep"),
    "gemini-4-carbon",
  );

  assert.equal(
    selectGoogleModel("Open Finder", "google-ultra-auto"),
    "gemini-4-neon",
  );
  assert.equal(
    selectGoogleModel("Klik op Opslaan", "google-ultra-auto"),
    "gemini-4-neon",
  );

  for (const prompt of [
    "Analyseer deze financiële tabel",
    "Vergelijk deze twee offertes",
    "Onderzoek waarom dit proces traag is",
    "Maak een samenvatting van het rapport",
    "Analyze the error log and explain why",
    "Compare the two spreadsheets",
    "Research the best option here",
    "Give me a deep breakdown",
    "x".repeat(300),
  ]) {
    assert.equal(
      selectGoogleModel(prompt, "google-ultra-auto"),
      "gemini-4-carbon",
      prompt,
    );
  }
});

test("matchProfileSwitch recognizes NL and EN switching commands without false positives", () => {
  for (const [input, expected] of [
    ["schakel naar lokaal", "local-private"],
    ["switch to local", "local-private"],
    ["gebruik gemini carbon", "google-ultra-deep"],
    ["gebruik gemini live", "google-ultra-live"],
    ["schakel naar google ultra", "google-ultra-auto"],
    ["gebruik gemini auto", "google-ultra-auto"],
    ["switch to google ultra fast", "google-ultra-fast"],
    ["schakel naar lan server", "lan-server"],
    ["use openai", "openai"],
    ["gebruik chatgpt", "chatgpt"],
    ["switch to openrouter", "openrouter"],
    ["gebruik vercel", "vercel"],
    ["use deepseek", "deepseek"],
    ["gebruik trustedrouter", "trustedrouter"],
  ]) {
    const match = matchProfileSwitch(input);
    assert.ok(match, input);
    assert.equal(match.profileId, expected, input);
  }

  for (const nonCommand of [
    "",
    null,
    "open the local folder",
    "wat is gemini carbon",
    "compare local and cloud models",
  ]) {
    assert.equal(matchProfileSwitch(nonCommand), null, String(nonCommand));
  }
});

test("activeProfileFromConfig resolves active profile and enforces air-gapped fallback", () => {
  assert.equal(activeProfileFromConfig({}).id, "google-ultra-auto");
  assert.equal(
    activeProfileFromConfig({ airGapped: true, provider: "google" }).id,
    "local-private",
  );
  assert.equal(
    activeProfileFromConfig({ provider: "gemini" }).id,
    "google-ultra-live",
  );
  assert.equal(
    activeProfileFromConfig({
      provider: "google",
      models: { google: "gemini-4-carbon" },
    }).id,
    "google-ultra-deep",
  );
  assert.equal(
    activeProfileFromConfig({ provider: "ollama" }).id,
    "local-private",
  );
  assert.equal(
    activeProfileFromConfig({ provider: "custom" }).id,
    "lan-server",
  );
  assert.equal(activeProfileFromConfig({ provider: "openai" }).id, "openai");
});

test("Google client uses carbon reasoning effort and supports per-turn dynamic routing", async () => {
  const carbon = new Google("key", {
    model: "gemini-4-carbon",
    preferences: "",
  });
  const neon = new Google("key", { model: "gemini-4-neon", preferences: "" });
  assert.deepEqual(carbon.options(), { reasoning_effort: "medium" });
  assert.deepEqual(neon.options(), { reasoning_effort: "low" });

  const bodies = [];
  const auto = new Google(
    "synthetic",
    {
      model: "gemini-4-neon",
      profile: "google-ultra-auto",
      preferences: "",
      arm() {},
      cancel() {},
      status() {},
      frame: async () => "data:image/jpeg;base64,AA==",
      act: async () => "Executed",
      error: assert.fail,
      done() {},
    },
    async (_url, init) => {
      bodies.push(JSON.parse(init.body));
      return new Response(
        'data: {"choices":[{"index":0,"delta":{"role":"assistant","content":"OK"},"finish_reason":"stop"}]}\n\ndata: [DONE]\n\n',
        { headers: { "Content-Type": "text/event-stream" } },
      );
    },
  );

  await auto.ask("Analyseer deze pagina");
  await auto.ask("Klik op verzenden");
  await auto.ask({ text: "Korte vraag", model: "gemini-4-carbon" });

  assert.equal(bodies[0].model, "gemini-4-carbon");
  assert.equal(bodies[0].reasoning_effort, "medium");
  assert.equal(bodies[1].model, "gemini-4-neon");
  assert.equal(bodies[1].reasoning_effort, "low");
  assert.equal(bodies[2].model, "gemini-4-carbon");
  assert.equal(bodies[2].reasoning_effort, "medium");
});

test("Gemini wire uses 420ms silenceDurationMs and ScreenStream/idle auto-pause behave cleanly", async (t) => {
  const wire = googleWire("key", "gemini-4-live", "");
  assert.equal(
    wire.setup().setup.realtimeInputConfig.automaticActivityDetection
      .silenceDurationMs,
    420,
  );

  const sent = [];
  let frameData = "data:image/jpeg;base64,AAA=";
  const stream = new ScreenStream(
    async () => frameData,
    (data) => sent.push(data),
    assert.fail,
    { frameInterval: 750, maxFrameInterval: 1500 },
  );
  await stream.update();
  assert.equal(sent.length, 1);
  assert.equal(stream.currentInterval, 750);
  await stream.update();
  assert.equal(sent.length, 1);
  assert.ok(stream.currentInterval > 750 && stream.currentInterval <= 1500);
  stream.close();

  t.mock.timers.enable({ apis: ["setTimeout"] });
  class Socket extends EventEmitter {
    readyState = 1;
    send() {}
    close() {
      this.readyState = 3;
    }
  }
  let idled = 0;
  const bot = new Gemini(
    "google-test",
    {
      provider: "gemini",
      model: "gemini-4-live",
      preferences: "",
      idlePauseMs: 5000,
      onIdle: () => idled++,
      frame: async () => frameData,
      arm() {},
      cancel() {},
      status() {},
      done() {},
      error: assert.fail,
      act: async () => "Executed",
    },
    Socket,
  );
  const ready = bot.voiceReady();
  bot.ws.emit("open");
  bot.ws.emit("message", Buffer.from(JSON.stringify({ setupComplete: {} })));
  await ready;
  bot.audio(Buffer.alloc(640));
  assert.equal(bot.streaming, true);
  t.mock.timers.tick(5000);
  assert.equal(idled, 1);
  assert.equal(bot.streaming, false);
  bot.close();
});

test("providers.js supports LOFT_* environment variables cleanly", () => {
  const env = {
    LOFT_CUSTOM_API_KEY: "loft-key",
    LOFT_CUSTOM_BASE_URL: "https://lan.example.com/v1/",
    LOFT_MODEL: "loft-model",
  };
  const settings = takeProviderEnvironment(env);
  const config = { customBaseUrl: "https://lan.example.com/v1" };
  assert.equal(modelSettings(config, settings).api, "loft-model");
  assert.equal(readKey("custom", config, null, settings), "loft-key");
  assert.equal(credentials(config, settings).custom.env, "LOFT_CUSTOM_API_KEY");
  assert.equal(env.LOFT_CUSTOM_API_KEY, undefined);
});

test("i18n resolves Dutch locales and translates UI and privacy notices", () => {
  const { language, translate } = require("../app/i18n");
  for (const locale of ["nl", "nl-NL", "nl-BE", "NL_nl"]) {
    assert.equal(language(locale), "nl");
  }
  assert.equal(translate("nl", "Start listening"), "Begin met luisteren");
  assert.match(
    translate(
      "nl",
      "Your voice and screen go to {service} until you stop. This can cost money.",
      { service: "Google" },
    ),
    /Google/,
  );
  assert.equal(
    translate("nl", "Loft {version} is available", { version: "1.0.0" }),
    "Loft 1.0.0 is beschikbaar",
  );
});

test("saveConfig succeeds when preferences is omitted (applyProfile regression)", () => {
  const { saveConfig, readKey } = require("../app/providers");
  const storage = {
    isEncryptionAvailable: () => true,
    encryptString: (s) => Buffer.from(s),
    decryptString: (b) => b.toString(),
  };
  const saved = saveConfig(
    {},
    { provider: "google", model: "gemini-4-neon", key: "AIza-test-key" },
    storage,
    {},
  );
  assert.equal(saved.provider, "google");
  assert.equal(saved.preferences, "");
  assert.equal(readKey("google", saved, storage, {}), "AIza-test-key");
});

test("autoSwitchTarget switches strictly within Google and never leaves Local or air-gapped", () => {
  assert.equal(
    autoSwitchTarget(
      { profile: "google-ultra-fast", autoSwitch: false },
      { hasAudio: true },
    ),
    null,
  );
  assert.equal(
    autoSwitchTarget(
      { profile: "google-ultra-fast", autoSwitch: true },
      { hasAudio: true },
    ),
    "google-ultra-live",
  );
  assert.equal(
    autoSwitchTarget(
      { profile: "google-ultra-live", autoSwitch: true },
      { hasAudio: false },
    ),
    "google-ultra-fast",
  );
  assert.equal(
    autoSwitchTarget(
      { profile: "google-ultra-live", autoSwitch: true },
      { hasAudio: true },
    ),
    null,
  );
  // Privacy lock: never switch from local/LAN/external or when air-gapped.
  assert.equal(
    autoSwitchTarget(
      { profile: "local-private", autoSwitch: true },
      { hasAudio: true },
    ),
    null,
  );
  assert.equal(
    autoSwitchTarget(
      { profile: "lan-server", autoSwitch: true },
      { hasAudio: false },
    ),
    null,
  );
  assert.equal(
    autoSwitchTarget(
      { profile: "google-ultra-fast", autoSwitch: true },
      { hasAudio: true, airGapped: true },
    ),
    null,
  );
});
