const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");

const root = path.join(__dirname, "..");
const IGNORE_DIRS = new Set([
  ".git",
  ".gradle",
  "node_modules",
  "dist",
  "build",
  "vendor",
]);
const TEXT_EXTENSIONS = new Set([
  ".js",
  ".cjs",
  ".mjs",
  ".json",
  ".md",
  ".html",
  ".css",
  ".svg",
  ".xml",
  ".txt",
  ".yml",
  ".yaml",
  ".py",
  ".sh",
  ".ps1",
  ".bat",
  ".lua",
  ".cmake",
  ".cpp",
  ".plist",
]);
const TEXT_BASENAMES = new Set(["LICENSE", ".npmrc"]);
const FORBIDDEN = new RegExp(["open", "sky"].join("\\s*"), "i");

function walk(dir, results = []) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (IGNORE_DIRS.has(entry.name)) continue;
    const full = path.join(dir, entry.name);
    const rel = path.relative(root, full).replaceAll("\\", "/");
    results.push({ full, rel, name: entry.name, isDir: entry.isDirectory() });
    if (entry.isDirectory()) walk(full, results);
  }
  return results;
}

test("no files, folders, code, docs, or assets contain the legacy brand name", () => {
  const entries = walk(root);
  const badNames = [];
  const badContents = [];

  for (const entry of entries) {
    if (FORBIDDEN.test(entry.name)) badNames.push(entry.rel);
    if (entry.isDir) continue;
    const ext = path.extname(entry.name).toLowerCase();
    if (!TEXT_EXTENSIONS.has(ext) && !TEXT_BASENAMES.has(entry.name)) continue;
    if (entry.rel === "test/brand.test.js") continue;
    const text = fs.readFileSync(entry.full, "utf8");
    const match = FORBIDDEN.exec(text);
    if (match) badContents.push(`${entry.rel}: matched "${match[0]}"`);
  }

  assert.deepEqual(
    badNames,
    [],
    `Found legacy brand in paths: ${badNames.join(", ")}`,
  );
  assert.deepEqual(
    badContents,
    [],
    `Found legacy brand in file contents:\n${badContents.join("\n")}`,
  );
});
