const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const {
  PRIVACY_PAUSE_MESSAGE,
  ICON_LONG_PRESS_MS,
  ICON_DRAG_THRESHOLD_PX,
  evaluatePhysicalTakeover,
  PrivacyPauseController,
} = require("../app/privacy-pause");
const { shouldAutoReconnect } = require("../app/gemini");
const { entries } = require("../app/presence");
const { typeWindowsText } = require("../app/input-guard");

test("PrivacyPauseController hard-blocks inputs, capture, and live reconnect until explicit resume", () => {
  const events = [];
  const controller = new PrivacyPauseController({
    onEnter: () => events.push("enter"),
    onResume: () => events.push("resume"),
  });

  assert.equal(controller.active, false);
  assert.equal(controller.canRunInput(), true);
  assert.equal(controller.canCapture(), true);
  assert.equal(controller.canReconnectLive(), true);
  assert.doesNotThrow(() => controller.assertAllowed());

  controller.enter();
  assert.equal(controller.active, true);
  assert.equal(controller.canRunInput(), false);
  assert.equal(controller.canCapture(), false);
  assert.equal(controller.canReconnectLive(), false);
  assert.throws(() => controller.assertAllowed(), {
    message: PRIVACY_PAUSE_MESSAGE,
  });

  // Auto-reconnect must never fire while privacy-paused.
  assert.equal(
    shouldAutoReconnect("WebSocket closed", 0, 3, { privacyPaused: true }),
    false,
  );
  assert.equal(
    shouldAutoReconnect("Privacy pause · All sensors off", 0, 3),
    false,
  );
  assert.equal(shouldAutoReconnect("WebSocket closed", 0, 3), true);

  // Resume unlocks cleanly without double-firing.
  assert.equal(controller.resume(), true);
  assert.equal(controller.resume(), false);
  assert.equal(controller.active, false);
  assert.equal(controller.canRunInput(), true);
  assert.equal(controller.canCapture(), true);
  assert.equal(controller.canReconnectLive(), true);
  assert.deepEqual(events, ["enter", "resume"]);
});

test("physical takeover evaluation never auto-pauses while focus and target checks remain enforced", async () => {
  assert.deepEqual(evaluatePhysicalTakeover(true, { x: 400, y: 300 }), {
    takeover: false,
    moved: false,
    typing: false,
    barFocused: false,
  });

  // Focus/target window checks in input-guard remain strictly active.
  let activeWindow = 10n;
  const typed = [];
  const driver = {
    active: () => activeWindow,
    type: (ch) => typed.push(ch),
  };
  await assert.rejects(
    typeWindowsText(
      "abc",
      driver,
      () => {},
      async () => {
        activeWindow = 99n;
      },
      10n,
    ),
    /target changed/,
  );
  assert.deepEqual(typed, ["a"]);
});

test("tray menu reflects privacy pause, resume, and quit cleanly", () => {
  const tr = (text) => text;
  const activeMenu = entries({
    tr,
    keys: ["Ctrl", "Space"],
    busy: false,
    listening: false,
    privacyPaused: false,
    updates: true,
    settings: true,
  })
    .filter((item) => !item.line)
    .map((item) => item.id);
  assert.ok(activeMenu.includes("privacyPause"));
  assert.ok(activeMenu.includes("listen"));
  assert.ok(activeMenu.includes("quit"));

  const pausedMenu = entries({
    tr,
    keys: ["Ctrl", "Space"],
    busy: false,
    listening: undefined,
    privacyPaused: true,
    updates: true,
    settings: true,
  })
    .filter((item) => !item.line)
    .map((item) => item.id);
  assert.ok(pausedMenu.includes("resumePrivacy"));
  assert.ok(!pausedMenu.includes("listen"));
  assert.ok(pausedMenu.includes("quit"));
});

test("desktop icon menu constants and settings cleanup match requirements", () => {
  assert.equal(ICON_LONG_PRESS_MS, 2000);
  assert.equal(ICON_DRAG_THRESHOLD_PX, 6);
  const settingsSrc = fs.readFileSync(
    path.join(__dirname, "../app/settings.js"),
    "utf8",
  );
  assert.ok(!settingsSrc.includes("Pause when I move the mouse"));
  const barCss = fs.readFileSync(
    path.join(__dirname, "../app/bar.css"),
    "utf8",
  );
  assert.match(barCss, /#command img\s*\{[^}]*-webkit-app-region:\s*no-drag/);
});
