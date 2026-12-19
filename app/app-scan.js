"use strict";

// Opt-in, read-only local installed-app scanner (zero shell, zero network).
// Produces a bounded list of app display names so the AI can know what tools
// exist on this machine and suggest better workflows — never grants execution.
const fs = require("node:fs");
const path = require("node:path");
const { cleanText } = require("./memory-store");

const MAX_APPS = 80;
const IGNORE_NAME_RE =
  /^(?:uninstall|readme|help|release notes|license|documentation|setup|installer|update|manual)\b/i;

function scanWindows({
  env = process.env,
  exists = fs.existsSync,
  readdir = fs.readdirSync,
} = {}) {
  const found = new Set();
  const known = [
    [
      "Google Chrome",
      [env.ProgramFiles, env["ProgramFiles(x86)"], env.LOCALAPPDATA],
      "Google/Chrome/Application/chrome.exe",
    ],
    [
      "Microsoft Edge",
      [env.ProgramFiles, env["ProgramFiles(x86)"]],
      "Microsoft/Edge/Application/msedge.exe",
    ],
    [
      "Firefox",
      [env.ProgramFiles, env["ProgramFiles(x86)"]],
      "Mozilla Firefox/firefox.exe",
    ],
    [
      "Brave",
      [env.ProgramFiles, env.LOCALAPPDATA],
      "BraveSoftware/Brave-Browser/Application/brave.exe",
    ],
    [
      "VS Code",
      [env.ProgramFiles, env.LOCALAPPDATA],
      "Microsoft VS Code/Code.exe",
    ],
    ["VS Code", [env.LOCALAPPDATA], "Programs/Microsoft VS Code/Code.exe"],
    [
      "Word",
      [env.ProgramFiles, env["ProgramFiles(x86)"]],
      "Microsoft Office/root/Office16/WINWORD.EXE",
    ],
    [
      "Excel",
      [env.ProgramFiles, env["ProgramFiles(x86)"]],
      "Microsoft Office/root/Office16/EXCEL.EXE",
    ],
    [
      "PowerPoint",
      [env.ProgramFiles, env["ProgramFiles(x86)"]],
      "Microsoft Office/root/Office16/POWERPNT.EXE",
    ],
    [
      "Outlook",
      [env.ProgramFiles, env["ProgramFiles(x86)"]],
      "Microsoft Office/root/Office16/OUTLOOK.EXE",
    ],
    ["Spotify", [env.APPDATA], "Spotify/Spotify.exe"],
    ["Obsidian", [env.LOCALAPPDATA], "Programs/obsidian/Obsidian.exe"],
    ["Slack", [env.LOCALAPPDATA], "slack/slack.exe"],
    ["Discord", [env.LOCALAPPDATA], "Discord/Update.exe"],
    [
      "Adobe Photoshop",
      [env.ProgramFiles],
      "Adobe/Adobe Photoshop 2025/Photoshop.exe",
    ],
    [
      "Adobe Photoshop",
      [env.ProgramFiles],
      "Adobe/Adobe Photoshop 2026/Photoshop.exe",
    ],
  ];
  for (const [label, roots, rel] of known) {
    for (const root of roots) {
      if (root && exists(path.win32.join(root, rel))) {
        found.add(label);
        break;
      }
    }
  }
  const menuDirs = [
    env.ProgramData &&
      path.win32.join(env.ProgramData, "Microsoft/Windows/Start Menu/Programs"),
    env.APPDATA &&
      path.win32.join(env.APPDATA, "Microsoft/Windows/Start Menu/Programs"),
  ].filter(Boolean);
  const walk = (dir, depth) => {
    if (depth > 2 || found.size >= MAX_APPS) return;
    let entries;
    try {
      entries = readdir(dir, { withFileTypes: true });
    } catch {
      return;
    }
    for (const entry of entries) {
      if (found.size >= MAX_APPS) break;
      if (entry.isDirectory()) {
        walk(path.win32.join(dir, entry.name), depth + 1);
      } else if (entry.name.toLowerCase().endsWith(".lnk")) {
        const clean = cleanText(entry.name.slice(0, -4), 60);
        if (clean && !IGNORE_NAME_RE.test(clean)) found.add(clean);
      }
    }
  };
  for (const dir of menuDirs) walk(dir, 0);
  return [...found].sort().slice(0, MAX_APPS);
}

function scanMac({ readdir = fs.readdirSync } = {}) {
  const found = new Set();
  for (const dir of ["/Applications", "/System/Applications"]) {
    try {
      for (const name of readdir(dir)) {
        if (found.size >= MAX_APPS) break;
        if (name.endsWith(".app")) {
          const clean = cleanText(name.slice(0, -4), 60);
          if (clean) found.add(clean);
        }
      }
    } catch {}
  }
  return [...found].sort().slice(0, MAX_APPS);
}

function scanLinux({
  readdir = fs.readdirSync,
  readFile = fs.readFileSync,
} = {}) {
  const found = new Set();
  const dirs = ["/usr/share/applications"];
  if (process.env.HOME) {
    dirs.push(path.join(process.env.HOME, ".local/share/applications"));
  }
  for (const dir of dirs) {
    let files;
    try {
      files = readdir(dir);
    } catch {
      continue;
    }
    for (const file of files) {
      if (found.size >= MAX_APPS) break;
      if (!file.endsWith(".desktop")) continue;
      try {
        const raw = readFile(path.join(dir, file), "utf8");
        if (/^NoDisplay\s*=\s*true/im.test(raw)) continue;
        const m = raw.match(/^Name\s*=\s*(.+)$/m);
        const clean = cleanText(m?.[1] || file.slice(0, -8), 60);
        if (clean && !IGNORE_NAME_RE.test(clean)) found.add(clean);
      } catch {}
    }
  }
  return [...found].sort().slice(0, MAX_APPS);
}

function scanInstalledApps({ platform = process.platform, ...deps } = {}) {
  const apps =
    platform === "win32"
      ? scanWindows(deps)
      : platform === "darwin"
        ? scanMac(deps)
        : scanLinux(deps);
  return { platform, scannedAt: Date.now(), count: apps.length, apps };
}

function formatAppsSummary(apps) {
  const list = (apps || []).slice(0, 25).join(", ");
  return cleanText(`Installed apps on this device: ${list}`, 280);
}

module.exports = { scanInstalledApps, formatAppsSummary, MAX_APPS };
