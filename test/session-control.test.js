const test = require("node:test");
const assert = require("node:assert/strict");
const {
  parseSessionCommand,
  SessionControl,
} = require("../app/session-control");

test("parseSessionCommand distinguishes takeover, handback, scope and dual commands without false positives", () => {
  assert.deepEqual(parseSessionCommand("Ik neem over"), { type: "takeover" });
  assert.deepEqual(parseSessionCommand("Pauzeer!"), { type: "takeover" });
  assert.deepEqual(parseSessionCommand("Loft neem over"), { type: "handback" });
  assert.deepEqual(parseSessionCommand("Ga verder"), { type: "handback" });
  assert.deepEqual(parseSessionCommand("Jouw beurt"), { type: "handback" });
  assert.deepEqual(parseSessionCommand("Bind aan dit venster"), {
    type: "bindWindow",
  });
  assert.deepEqual(parseSessionCommand("Bind aan deze tab"), {
    type: "bindTab",
  });
  assert.deepEqual(parseSessionCommand("Bind aan dit scherm"), {
    type: "bindDisplay",
  });
  assert.deepEqual(parseSessionCommand("Ontkoppel"), { type: "unbindScope" });
  assert.deepEqual(parseSessionCommand("Dual modus aan"), {
    type: "dualMode",
    enabled: true,
  });
  assert.deepEqual(parseSessionCommand("Dual modus uit"), {
    type: "dualMode",
    enabled: false,
  });

  // Regular commands must pass through untouched (null).
  assert.equal(parseSessionCommand("Open Chrome en zoek naar het weer"), null);
  assert.equal(parseSessionCommand("Pauzeer de YouTube video alvast"), null);
  assert.equal(parseSessionCommand("Klik op doorgaan"), null);
});

test("SessionControl manages owner transitions, bounded guidance queue and telemetry snapshots", () => {
  const ctrl = new SessionControl();
  assert.equal(ctrl.owner, "user");
  ctrl.setState({ owner: "system", phase: "working" });
  assert.equal(ctrl.owner, "system");
  assert.equal(ctrl.phase, "working");

  assert.equal(ctrl.enqueueGuidance("a"), false);
  ctrl.enqueueGuidance("eerste aanwijzing");
  ctrl.enqueueGuidance("tweede aanwijzing");
  ctrl.enqueueGuidance("derde aanwijzing");
  ctrl.enqueueGuidance("vierde aanwijzing");
  assert.equal(ctrl.guidanceQueue.length, 3);
  assert.equal(ctrl.shiftGuidance(), "tweede aanwijzing");

  const snap = ctrl.snapshot({
    dualMode: true,
    scope: { kind: "window", processName: "chrome" },
    ai: "Gemini 4 Neon",
    stt: "Whisper :8178",
    tts: "ElevenLabs v4 Turbo",
    step: "Klikken…",
    scale: 1.25,
  });
  assert.equal(snap.owner, "system");
  assert.equal(snap.dualMode, true);
  assert.equal(snap.scope.badge, "chrome");
  assert.equal(snap.queuedCount, 2);
  assert.equal(snap.scale, 1.25);
});
