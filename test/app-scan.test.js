"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const {
  scanInstalledApps,
  formatAppsSummary,
  MAX_APPS,
} = require("../app/app-scan");

test("scanInstalledApps finds Windows known apps and Start Menu names without shells", () => {
  const env = {
    ProgramFiles: "C:\\Program Files",
    "ProgramFiles(x86)": "C:\\Program Files (x86)",
    LOCALAPPDATA: "C:\\Users\\u\\AppData\\Local",
    APPDATA: "C:\\Users\\u\\AppData\\Roaming",
    ProgramData: "C:\\ProgramData",
  };
  const res = scanInstalledApps({
    platform: "win32",
    env,
    exists: (p) =>
      p.includes("chrome.exe") || p.includes("Adobe Photoshop 2026"),
    readdir: () => [
      { name: "Obsidian.lnk", isDirectory: () => false },
      { name: "Uninstall Foo.lnk", isDirectory: () => false },
      { name: "Readme.lnk", isDirectory: () => false },
    ],
  });
  assert.equal(res.platform, "win32");
  assert.ok(res.apps.includes("Google Chrome"));
  assert.ok(res.apps.includes("Adobe Photoshop"));
  assert.ok(res.apps.includes("Obsidian"));
  assert.ok(!res.apps.some((a) => /Uninstall|Readme/i.test(a)));
  const summary = formatAppsSummary(res.apps);
  assert.ok(summary.startsWith("Installed apps on this device:"));
  assert.ok(summary.length <= 280);
});

test("scanInstalledApps parses Linux desktop files and respects MAX_APPS cap", () => {
  const files = Array.from(
    { length: MAX_APPS + 15 },
    (_, i) => `app${i}.desktop`,
  );
  const res = scanInstalledApps({
    platform: "linux",
    readdir: () => files,
    readFile: (p) =>
      `Name=Tool ${p.split("/").pop().replace(".desktop", "")}\n`,
  });
  assert.equal(res.apps.length, MAX_APPS);
});
