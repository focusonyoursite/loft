const test = require("node:test");
const assert = require("node:assert/strict");
const {
  normalizeScope,
  stripTabBadge,
  extractTabCore,
  matchesTabTitle,
  isBrowserWindow,
  browserNameFrom,
  friendlyWindowLabel,
  computeDisplayMap,
  isPointInScope,
  isTypingInScope,
  describeScope,
} = require("../app/scope");

test("normalizeScope validates kinds and extracts clean tab cores", () => {
  assert.deepEqual(normalizeScope(null), { kind: "desktop" });
  assert.deepEqual(normalizeScope({ kind: "bogus" }), { kind: "desktop" });
  const tab = normalizeScope({
    kind: "tab",
    hwnd: 123456,
    pid: 99,
    processName: "chrome",
    title: "(3) YouTube - Lo-fi Radio - Google Chrome",
    displayId: 2,
  });
  assert.equal(tab.kind, "tab");
  assert.equal(tab.hwnd, "123456");
  assert.equal(tab.tabTitle, "YouTube - Lo-fi Radio");
  assert.equal(tab.displayId, "2");
});

test("tab matching ignores unread notification badges and catches tab switches", () => {
  assert.equal(stripTabBadge("(12) Inbox - Gmail"), "Inbox - Gmail");
  assert.equal(
    extractTabCore("(4) Inbox - user@example.com - Gmail - Google Chrome"),
    "Inbox - user@example.com - Gmail",
  );
  assert.equal(
    matchesTabTitle(
      "(5) Inbox - user@example.com - Gmail - Google Chrome",
      "Inbox - user@example.com - Gmail",
    ),
    true,
  );
  assert.equal(
    matchesTabTitle(
      "Settings - Extensions - Google Chrome",
      "Inbox - user@example.com - Gmail",
    ),
    false,
  );
});

test("Dual-Mode ignores mouse and keyboard activity outside bound scope", () => {
  const m1 = { x: 0, y: 0, width: 1920, height: 1080 };
  const winRect = { x: 100, y: 100, width: 800, height: 600 };
  const winScope = normalizeScope({
    kind: "window",
    hwnd: "4001",
    processName: "chrome",
    displayId: "1",
  });

  // Inside bound window -> interrupts; on Monitor 2 -> ignored in Dual-Mode.
  assert.equal(
    isPointInScope(
      { x: 250, y: 250 },
      {
        scope: winScope,
        dualMode: true,
        windowRect: winRect,
        displayBounds: m1,
      },
    ),
    true,
  );
  assert.equal(
    isPointInScope(
      { x: 2200, y: 300 },
      {
        scope: winScope,
        dualMode: true,
        windowRect: winRect,
        displayBounds: m1,
      },
    ),
    false,
  );
  assert.equal(
    isPointInScope(
      { x: 20, y: 20 },
      {
        scope: winScope,
        dualMode: true,
        windowRect: winRect,
        displayBounds: m1,
      },
    ),
    false,
  );

  // Desktop Dual-Mode still isolates Monitor 1 from Monitor 2.
  assert.equal(
    isPointInScope(
      { x: 2100, y: 400 },
      {
        scope: { kind: "desktop" },
        dualMode: true,
        sessionDisplayBounds: m1,
      },
    ),
    false,
  );
  // Strict single-control mode interrupts everywhere.
  assert.equal(
    isPointInScope(
      { x: 2100, y: 400 },
      {
        scope: winScope,
        dualMode: false,
        windowRect: winRect,
        displayBounds: m1,
      },
    ),
    true,
  );

  assert.equal(
    isTypingInScope({
      activeHwnd: "9999",
      activeDisplayId: "2",
      scope: winScope,
      dualMode: true,
      sessionDisplayId: "1",
    }),
    false,
  );
  assert.equal(
    isTypingInScope({
      activeHwnd: "4001",
      activeDisplayId: "1",
      scope: winScope,
      dualMode: true,
      sessionDisplayId: "1",
    }),
    true,
  );
});

test("describeScope formats compact badges", () => {
  const tr = (text, vals = {}) =>
    Object.entries(vals).reduce((s, [k, v]) => s.replace(`{${k}}`, v), text);
  assert.equal(describeScope({ kind: "desktop" }, tr).badge, "Desktop");
  assert.equal(
    describeScope({ kind: "display", displayLabel: "M2" }, tr).badge,
    "M2",
  );
  assert.equal(
    describeScope({ kind: "tab", tabTitle: "YouTube" }, tr).badge,
    "Tab · YouTube",
  );
  assert.equal(
    describeScope(
      {
        kind: "window",
        processName: "ApplicationFrameHost",
        title: "Instellingen",
      },
      tr,
    ).badge,
    "Instellingen",
  );
});

test("friendlyWindowLabel, browser detection and computeDisplayMap format real desktops cleanly", () => {
  assert.equal(
    friendlyWindowLabel({
      processName: "ApplicationFrameHost",
      title: "Instellingen",
    }),
    "Instellingen",
  );
  assert.equal(
    friendlyWindowLabel({ processName: "ApplicationFrameHost", title: "" }),
    "",
  );
  assert.equal(
    isBrowserWindow({ processName: "msedge", title: "Docs - Microsoft Edge" }),
    true,
  );
  assert.equal(
    browserNameFrom({ processName: "msedge", title: "Docs - Microsoft Edge" }),
    "Edge",
  );
  assert.equal(
    isBrowserWindow({ processName: "Code", title: "main.js - loft" }),
    false,
  );

  const map = computeDisplayMap(
    [
      { id: 10, bounds: { x: -1920, y: 0, width: 1920, height: 1080 } },
      { id: 20, bounds: { x: 0, y: 0, width: 1920, height: 1080 } },
      { id: 30, bounds: { x: 1920, y: 0, width: 1920, height: 1080 } },
    ],
    20,
  );
  assert.equal(map.length, 3);
  assert.equal(map[0].left, 0);
  assert.equal(map[1].primary, true);
  assert.equal(map[2].shortLabel, "M3");
  assert.ok(map[1].left > 30 && map[1].left < 40);
});
