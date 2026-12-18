const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");

const root = path.join(__dirname, "..");
const readApp = (rel) => fs.readFileSync(path.join(root, "app", rel), "utf8");

function parseAllowlist(preloadSource, method) {
  const re = new RegExp(
    method +
      String.raw`\s*:\s*\([^)]*\)\s*=>\s*\{[\s\S]*?\[([\s\S]*?)\]\.includes\(name\)`,
  );
  const match = re.exec(preloadSource);
  assert.ok(match, `Could not find ${method} allowlist in preload`);
  return new Set([...match[1].matchAll(/["']([^"']+)["']/g)].map((m) => m[1]));
}

function collectRendererCalls(files, kind) {
  const calls = new Set();
  const re = new RegExp(String.raw`\bsky\.${kind}\(\s*["']([^"']+)["']`, "g");
  for (const file of files) {
    const src = readApp(file);
    for (const m of src.matchAll(re)) calls.add(m[1]);
  }
  return calls;
}

test("bar and settings IPC calls match app/preload.js allowlist and main handlers", () => {
  const preload = readApp("preload.js");
  const main = readApp("main.js");
  const allowedInvoke = parseAllowlist(preload, "invoke");
  const allowedSend = parseAllowlist(preload, "send");

  const usedInvoke = collectRendererCalls(["bar.js", "settings.js"], "invoke");
  const usedSend = collectRendererCalls(["bar.js", "settings.js"], "send");

  for (const ch of usedInvoke) {
    assert.ok(
      allowedInvoke.has(ch),
      `bar/settings invoke("${ch}") missing from app/preload.js`,
    );
    const hasHandler =
      main.includes(`handle("${ch}"`) ||
      main.includes(`ipcMain.handle("${ch}"`);
    assert.ok(hasHandler, `Missing main handler for invoke("${ch}")`);
  }

  for (const ch of usedSend) {
    assert.ok(
      allowedSend.has(ch),
      `bar/settings send("${ch}") missing from app/preload.js`,
    );
    const hasListener = main.includes(`ipcMain.on("${ch}"`);
    assert.ok(hasListener, `Missing main listener for send("${ch}")`);
  }
});

test("setup, coach, and helper IPC calls match app/setup-preload.js and handlers", () => {
  const preload = readApp("setup-preload.js");
  const main = readApp("main.js");
  const setupWin = readApp("setup-window.js");
  const allowedInvoke = parseAllowlist(preload, "invoke");
  const allowedSend = parseAllowlist(preload, "send");

  const usedInvoke = collectRendererCalls(
    ["setup.js", "coach.js", "helper.js"],
    "invoke",
  );
  const usedSend = collectRendererCalls(
    ["setup.js", "coach.js", "helper.js"],
    "send",
  );

  for (const ch of usedInvoke) {
    assert.ok(
      allowedInvoke.has(ch),
      `setup invoke("${ch}") missing from app/setup-preload.js`,
    );
    const hasHandler =
      main.includes(`handle("${ch}"`) ||
      main.includes(`ipcMain.handle("${ch}"`);
    assert.ok(hasHandler, `Missing main handler for setup invoke("${ch}")`);
  }

  for (const ch of usedSend) {
    assert.ok(
      allowedSend.has(ch),
      `setup send("${ch}") missing from app/setup-preload.js`,
    );
    const hasListener =
      setupWin.includes(`on("${ch}"`) || main.includes(`ipcMain.on("${ch}"`);
    assert.ok(hasListener, `Missing listener for setup send("${ch}")`);
  }
});
