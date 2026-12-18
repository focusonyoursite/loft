const fs = require("node:fs");
const path = require("node:path");

const LEVELS = {
  debug: 10,
  info: 20,
  warn: 30,
  error: 40,
  silent: 99,
};

const SECRET_KEY_RE =
  /key|token|secret|password|authorization|cookie|credential/i;
const SENSITIVE_QUERY_KEYS = new Set([
  "key",
  "api_key",
  "token",
  "access_token",
]);

function defaultLevel() {
  if (process.env.LOFT_LOG_SILENT === "1") return "silent";
  const envLevel = String(process.env.LOFT_LOG_LEVEL || "")
    .trim()
    .toLowerCase();
  if (Object.hasOwn(LEVELS, envLevel)) return envLevel;
  if (process.env.NODE_TEST_CONTEXT) return "silent";
  return "debug";
}

const state = {
  level: defaultLevel(),
  file: null,
  maxBytes: 2 * 1024 * 1024,
  sink: null,
};

function redactString(input) {
  let out = String(input);
  out = out.replace(
    /data:((?:image|audio|video)\/[^;]+);base64,[A-Za-z0-9+/=]+/gi,
    (full, mime) => `[data:${mime} ${full.length} chars]`,
  );
  out = out.replace(/\bBearer\s+\S+/gi, "Bearer [REDACTED]");
  out = out.replace(
    /([?&](?:key|api_key|token|access_token)=)[^&\s]+/gi,
    "$1[REDACTED]",
  );
  out = out.replace(/\b(?:AIza|sk-)[A-Za-z0-9_-]{10,}\b/g, "[REDACTED]");
  out = out.replace(/\bAQ\.[A-Za-z0-9_-]{10,}\b/g, "[REDACTED]");
  if (out.length > 500) {
    out = `${out.slice(0, 500)}… (${out.length} chars)`;
  }
  return out;
}

function formatError(err, seen = new WeakSet()) {
  if (!err || typeof err !== "object") return redactString(err);
  if (seen.has(err)) return "[Circular]";
  seen.add(err);
  const out = {
    name: err.name || "Error",
    message: redactString(err.message || ""),
  };
  if (err.code !== undefined) out.code = redact(err.code, seen);
  if (err.status !== undefined) out.status = err.status;
  if (err.cause !== undefined) {
    out.cause =
      err.cause instanceof Error
        ? formatError(err.cause, seen)
        : redact(err.cause, seen);
  }
  if (typeof err.stack === "string") {
    out.stack = redactString(err.stack.split("\n").slice(0, 4).join(" | "));
  }
  return out;
}

function redact(value, seen = new WeakSet(), depth = 0) {
  if (value === null || value === undefined) return value;
  const type = typeof value;
  if (type === "string") return redactString(value);
  if (type === "number" || type === "boolean") return value;
  if (type === "bigint") return String(value);
  if (type === "function") return `[Function ${value.name || "anonymous"}]`;
  if (value instanceof Error) return formatError(value, seen);
  if (value instanceof URL) return sanitizeUrl(value.href);
  if (Buffer.isBuffer(value)) return `[Buffer ${value.length} bytes]`;
  if (type !== "object") return redactString(value);

  if (seen.has(value)) return "[Circular]";
  if (depth > 4) return "[Object]";
  seen.add(value);

  if (Array.isArray(value)) {
    return value.slice(0, 20).map((item) => redact(item, seen, depth + 1));
  }

  const out = {};
  for (const [k, v] of Object.entries(value)) {
    if (SECRET_KEY_RE.test(k)) {
      out[k] = v == null || v === "" ? v : "[REDACTED]";
    } else {
      out[k] = redact(v, seen, depth + 1);
    }
  }
  return out;
}

function sanitizeUrl(raw) {
  if (!raw || typeof raw !== "string") return "";
  try {
    const url = new URL(raw);
    url.username = "";
    url.password = "";
    for (const k of [...url.searchParams.keys()]) {
      if (SENSITIVE_QUERY_KEYS.has(k.toLowerCase())) {
        url.searchParams.set(k, "REDACTED");
      }
    }
    const cleanPath = url.pathname.replace(
      /\/[a-f0-9]{24,}(?=\/|$)/gi,
      "/[secret]",
    );
    return `${url.origin}${cleanPath}${url.search}`;
  } catch {
    return redactString(raw);
  }
}

function configureLogger(opts = {}) {
  if (Object.hasOwn(opts, "level")) {
    const lvl = String(opts.level || "")
      .trim()
      .toLowerCase();
    state.level = Object.hasOwn(LEVELS, lvl) ? lvl : defaultLevel();
  }
  if (Object.hasOwn(opts, "file")) {
    state.file = opts.file || null;
  }
  if (Object.hasOwn(opts, "maxBytes") && Number.isFinite(opts.maxBytes)) {
    state.maxBytes = Math.max(1024, opts.maxBytes);
  }
  if (Object.hasOwn(opts, "sink")) {
    state.sink = typeof opts.sink === "function" ? opts.sink : null;
  }
}

function appendToFile(line) {
  if (!state.file) return;
  try {
    const dir = path.dirname(state.file);
    fs.mkdirSync(dir, { recursive: true });
    try {
      const stat = fs.statSync(state.file);
      if (stat.size >= state.maxBytes) {
        const prev = state.file.replace(/\.log$/i, ".prev.log");
        const rotated = prev === state.file ? `${state.file}.prev` : prev;
        try {
          fs.rmSync(rotated, { force: true });
        } catch {}
        fs.renameSync(state.file, rotated);
      }
    } catch {}
    fs.appendFileSync(state.file, line + "\n", {
      encoding: "utf8",
      mode: 0o600,
    });
  } catch {}
}

function timestamp(date = new Date()) {
  const pad = (n, w = 2) => String(n).padStart(w, "0");
  return `${pad(date.getHours())}:${pad(date.getMinutes())}:${pad(date.getSeconds())}.${pad(date.getMilliseconds(), 3)}`;
}

function writeLog(levelName, scope, message, meta, localSink) {
  const threshold = LEVELS[state.level] ?? LEVELS.debug;
  const levelValue = LEVELS[levelName] ?? LEVELS.info;
  if (levelValue < threshold) return;

  const cleanMsg = redactString(message);
  let suffix = "";
  if (meta !== undefined) {
    try {
      suffix = " " + JSON.stringify(redact(meta));
    } catch {
      suffix = " [unserializable]";
    }
  }
  const line = `[${timestamp()}] [${levelName.toUpperCase()}] [${scope}] ${cleanMsg}${suffix}`;
  const targetSink = localSink || state.sink;
  if (targetSink) {
    targetSink({
      level: levelName,
      scope,
      message: cleanMsg,
      meta: redact(meta),
      line,
    });
  } else if (levelName === "error") {
    console.error(line);
  } else if (levelName === "warn") {
    console.warn(line);
  } else {
    console.log(line);
  }
  appendToFile(line);
}

function createLogger(scope = "app", options = {}) {
  const localSink = typeof options.sink === "function" ? options.sink : null;
  return {
    debug: (message, meta) =>
      writeLog("debug", scope, message, meta, localSink),
    info: (message, meta) => writeLog("info", scope, message, meta, localSink),
    warn: (message, meta) => writeLog("warn", scope, message, meta, localSink),
    error: (message, meta) =>
      writeLog("error", scope, message, meta, localSink),
    child: (sub) => createLogger(`${scope}:${sub}`, options),
  };
}

module.exports = {
  LEVELS,
  createLogger,
  configureLogger,
  redact,
  sanitizeUrl,
  formatError,
};
