const { test } = require("node:test");
const assert = require("node:assert/strict");
const { runSelfTest } = require("../app/self-test");

test("runSelfTest reports ok across AI, Whisper, desktop, and shortcut", async () => {
  const res = await runSelfTest({
    configured: true,
    voice: true,
    hearsDirectly: false,
    shortcutKeys: ["Ctrl", "Space"],
    checkAi: async () => ({
      model: "gemini-4-neon",
      label: "Google · gemini-4-neon",
    }),
    checkWhisper: async () => ({
      url: "http://127.0.0.1:8179/abc",
      port: "8179",
    }),
    checkDesktop: async () => ({
      status: "ok",
      detail: "1 display(s) · instant commands ready",
      badge: "Ready",
    }),
  });

  assert.equal(res.ok, true);
  assert.equal(res.checks.length, 4);
  assert.deepEqual(
    res.checks.map((c) => [c.id, c.status]),
    [
      ["ai", "ok"],
      ["voice", "ok"],
      ["desktop", "ok"],
      ["shortcut", "ok"],
    ],
  );
  assert.match(res.checks[0].detail, /Google · gemini-4-neon \(\d+ ms\)/);
  assert.equal(res.checks[0].badge, "Connected");
  assert.equal(res.checks[1].detail, "Local Whisper ready · port 8179");
  assert.equal(res.checks[3].badge, "Ctrl + Space");
});

test("runSelfTest marks muted voice as typing-only without failing", async () => {
  let whisperCalled = false;
  const res = await runSelfTest({
    configured: true,
    voice: false,
    shortcutKeys: [],
    checkAi: async () => ({ label: "Ollama · qwen3-vl:2b-instruct" }),
    checkWhisper: async () => {
      whisperCalled = true;
      return { port: "8178" };
    },
    checkDesktop: async () => ({ status: "ok" }),
  });

  assert.equal(whisperCalled, false);
  assert.equal(res.ok, true);
  assert.equal(res.checks[1].status, "muted");
  assert.equal(res.checks[1].badge, "Typing only");
  assert.equal(res.checks[3].status, "muted");
  assert.equal(res.checks[3].badge, "Tray");
});

test("runSelfTest uses live AI voice directly without touching Whisper", async () => {
  let whisperCalled = false;
  const res = await runSelfTest({
    configured: true,
    voice: true,
    hearsDirectly: true,
    liveLabel: "Google · gemini-4-live",
    shortcutKeys: ["Ctrl", "Space"],
    checkAi: async () => ({ label: "Google · gemini-4-live" }),
    checkWhisper: async () => {
      whisperCalled = true;
      return { port: "8178" };
    },
    checkDesktop: async () => ({ status: "ok" }),
  });

  assert.equal(whisperCalled, false);
  assert.equal(res.ok, true);
  assert.equal(res.checks[1].status, "ok");
  assert.equal(res.checks[1].detail, "Google · gemini-4-live");
});

test("runSelfTest surfaces warnings with actionable setup targets when checks fail", async () => {
  const res = await runSelfTest({
    configured: false,
    voice: true,
    hearsDirectly: false,
    shortcutKeys: ["Ctrl", "Space"],
    checkWhisper: async () => {
      throw Error("Whisper unavailable");
    },
    checkDesktop: async () => ({
      status: "warn",
      detail: "Turn on screen or input access",
      badge: "Action needed",
      action: "access",
    }),
  });

  assert.equal(res.ok, false);
  assert.equal(res.checks[0].status, "warn");
  assert.equal(res.checks[0].action, "welcome");
  assert.equal(res.checks[1].status, "warn");
  assert.equal(res.checks[1].badge, "Typing only");
  assert.equal(res.checks[2].status, "warn");
  assert.equal(res.checks[2].action, "access");
});
