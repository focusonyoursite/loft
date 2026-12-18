const fs = require("node:fs");
const path = require("node:path");
const { randomUUID } = require("node:crypto");

const VAR_NAME_RE = /^[A-Z][A-Z0-9_]{1,63}$/;

function isKeyStoreReady(storage) {
  if (!storage || typeof storage.isEncryptionAvailable !== "function")
    return false;
  if (!storage.isEncryptionAvailable()) return false;
  if (
    typeof storage.getSelectedStorageBackend === "function" &&
    storage.getSelectedStorageBackend() === "basic_text"
  )
    return false;
  return true;
}

function parseDotEnv(content) {
  const entries = Object.create(null);
  if (typeof content !== "string") return entries;
  for (const rawLine of content.split(/\r?\n/)) {
    const line = rawLine.trim();
    if (!line || line.startsWith("#")) continue;
    const eq = line.indexOf("=");
    if (eq <= 0) continue;
    const key = line.slice(0, eq).trim();
    if (!VAR_NAME_RE.test(key)) continue;
    let value = line.slice(eq + 1).trim();
    if (
      (value.startsWith('"') && value.endsWith('"') && value.length >= 2) ||
      (value.startsWith("'") && value.endsWith("'") && value.length >= 2)
    ) {
      value = value.slice(1, -1);
    }
    entries[key] = value;
  }
  return entries;
}

// Load .env files in priority order without overwriting existing values.
function loadDotEnv(files, targetEnv = {}) {
  const out = { ...targetEnv };
  for (const file of files) {
    if (!file || !fs.existsSync(file)) continue;
    let parsed;
    try {
      parsed = parseDotEnv(fs.readFileSync(file, "utf8"));
    } catch {
      continue;
    }
    for (const [key, value] of Object.entries(parsed)) {
      if (out[key] === undefined) out[key] = value;
    }
  }
  return out;
}

function saveDotEnvKey(file, varName, value) {
  if (!VAR_NAME_RE.test(varName))
    throw Error("Invalid environment variable name.");
  if (typeof value !== "string" || !value || /[\r\n\0]/.test(value))
    throw Error("Invalid API key value.");

  const dir = path.dirname(file);
  fs.mkdirSync(dir, { recursive: true });
  const existing = fs.existsSync(file) ? fs.readFileSync(file, "utf8") : "";
  const lines = existing ? existing.split(/\r?\n/) : [];
  let replaced = false;
  const nextLines = [];
  for (const line of lines) {
    const trimmed = line.trim();
    const eq = trimmed.indexOf("=");
    if (eq > 0 && !trimmed.startsWith("#")) {
      const k = trimmed.slice(0, eq).trim();
      if (k === varName) {
        if (!replaced) {
          nextLines.push(`${varName}=${value}`);
          replaced = true;
        }
        continue;
      }
    }
    nextLines.push(line);
  }
  if (!replaced) {
    while (nextLines.length && nextLines.at(-1) === "") nextLines.pop();
    nextLines.push(`${varName}=${value}`);
  }
  const output = nextLines.join("\n").replace(/\n*$/, "\n");
  const temp = `${file}.${randomUUID()}`;
  try {
    fs.writeFileSync(temp, output, { mode: 0o600, flag: "wx" });
    fs.renameSync(temp, file);
  } finally {
    fs.rmSync(temp, { force: true });
  }
}

module.exports = { isKeyStoreReady, parseDotEnv, loadDotEnv, saveDotEnvKey };
