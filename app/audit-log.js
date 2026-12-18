const fs = require("node:fs");
const path = require("node:path");

const COLUMNS = Object.freeze([
  "timestamp",
  "tier",
  "action",
  "targetApp",
  "decision",
  "networkMode",
  "profile",
  "latencyMs",
]);

const MAX_FIELD_LENGTH = 256;

function sanitizeString(value, maxLen = MAX_FIELD_LENGTH) {
  if (typeof value !== "string") return null;
  let cleaned = value.replace(/[\r\n\0]+/g, " ").trim();
  if (!cleaned) return null;
  cleaned = cleaned
    .replace(/data:image\/[a-z0-9.+-]+;base64,[A-Za-z0-9+/=]+/gi, "[REDACTED]")
    .replace(
      /\b(?:sk-[A-Za-z0-9_-]{6,}|AIza[A-Za-z0-9_-]{8,}|AQ\.[A-Za-z0-9._-]{8,}|vck[_-][A-Za-z0-9_-]{6,})\b/g,
      "[REDACTED]",
    )
    .replace(/\bBearer\s+[A-Za-z0-9._-]{6,}/gi, "Bearer [REDACTED]")
    .replace(/[A-Za-z0-9+/]{128,}={0,2}/g, "[REDACTED]");
  if (cleaned.length > maxLen) cleaned = cleaned.slice(0, maxLen);
  return cleaned;
}

function sanitizeAction(value) {
  const cleaned = sanitizeString(value, 128);
  if (!cleaned) return null;
  if (/^type\s+(?!\{\{[a-z][a-z0-9_]{0,31}\}\}$).+$/i.test(cleaned))
    return "type [REDACTED]";
  return cleaned;
}

function normalizeTimestamp(value) {
  if (value instanceof Date && Number.isFinite(value.getTime()))
    return value.toISOString();
  if (typeof value === "string" || typeof value === "number") {
    const parsed = new Date(value);
    if (Number.isFinite(parsed.getTime())) return parsed.toISOString();
  }
  return new Date().toISOString();
}

function sanitizeEntry(entry = {}) {
  const source =
    entry && typeof entry === "object" && !Array.isArray(entry) ? entry : {};
  const latency =
    typeof source.latencyMs === "number" &&
    Number.isFinite(source.latencyMs) &&
    source.latencyMs >= 0
      ? Math.round(source.latencyMs)
      : null;

  return {
    timestamp: normalizeTimestamp(source.timestamp),
    tier: sanitizeString(source.tier, 64),
    action: sanitizeAction(source.action),
    targetApp: sanitizeString(source.targetApp, 128),
    decision: sanitizeString(source.decision, 64),
    networkMode: sanitizeString(source.networkMode, 64),
    profile: sanitizeString(source.profile, 64),
    latencyMs: latency,
  };
}

function escapeCsvCell(value) {
  if (value === null || value === undefined) return "";
  let text = String(value);
  if (/^[\t\r ]*[=+\-@]/.test(text) || /^[\t\r]/.test(text)) {
    text = "'" + text;
  }
  if (/[",\r\n]/.test(text)) {
    return '"' + text.replaceAll('"', '""') + '"';
  }
  return text;
}

function parseJsonLines(file) {
  if (!fs.existsSync(file)) return [];
  const raw = fs.readFileSync(file, "utf8");
  const rows = [];
  for (const line of raw.split(/\r?\n/)) {
    if (!line.trim()) continue;
    try {
      const parsed = JSON.parse(line);
      if (parsed && typeof parsed === "object" && !Array.isArray(parsed))
        rows.push(parsed);
    } catch {
      // Skip partial or malformed trailing line safely.
    }
  }
  return rows;
}

class AuditLog {
  /**
   * @param {{ file: string, maxBytes?: number }} options
   */
  constructor({ file, maxBytes = 5 * 1024 * 1024 } = {}) {
    if (typeof file !== "string" || !file.trim())
      throw Error("AuditLog requires a file path.");
    if (!Number.isFinite(maxBytes) || maxBytes <= 0)
      throw Error("AuditLog maxBytes must be a positive number.");
    this.file = file;
    this.maxBytes = maxBytes;
  }

  /**
   * Appends a strictly redacted metadata audit record with mode 0o600 and rotates if needed.
   * @param {object} entry
   * @returns {object}
   */
  record(entry) {
    const sanitized = sanitizeEntry(entry);
    const line = JSON.stringify(sanitized) + "\n";
    const lineBytes = Buffer.byteLength(line, "utf8");

    fs.mkdirSync(path.dirname(this.file), { recursive: true, mode: 0o700 });

    if (fs.existsSync(this.file)) {
      const currentSize = fs.statSync(this.file).size;
      if (currentSize > 0 && currentSize + lineBytes > this.maxBytes) {
        this.#rotate();
      }
    }

    fs.appendFileSync(this.file, line, { encoding: "utf8", mode: 0o600 });
    if (process.platform !== "win32") fs.chmodSync(this.file, 0o600);
    return sanitized;
  }

  /**
   * Returns the newest audit entries (most recent first).
   * @param {number} [limit=100]
   * @returns {object[]}
   */
  recent(limit = 100) {
    const count = Number.isInteger(limit) ? limit : Math.floor(Number(limit));
    if (!Number.isFinite(count) || count <= 0) return [];
    const rotated = parseJsonLines(`${this.file}.1`);
    const current = parseJsonLines(this.file);
    const combined = [...rotated, ...current];
    return combined.slice(-count).reverse();
  }

  /**
   * Exports recent audit entries as RFC 4180 CSV with formula injection protection.
   * @param {number} [limit=500]
   * @returns {string}
   */
  exportCsv(limit = 500) {
    const entries = this.recent(limit);
    const header = COLUMNS.join(",");
    const rows = entries.map((entry) =>
      COLUMNS.map((col) => escapeCsvCell(entry[col])).join(","),
    );
    return [header, ...rows].join("\r\n");
  }

  #rotate() {
    const backup = `${this.file}.1`;
    fs.renameSync(this.file, backup);
    if (process.platform !== "win32") fs.chmodSync(backup, 0o600);
  }
}

module.exports = { AuditLog, COLUMNS, sanitizeEntry, escapeCsvCell };
