const { test } = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const {
  LEVELS,
  createLogger,
  configureLogger,
  configureErrorJournal,
  recordError,
  readRecentErrors,
  redact,
  sanitizeUrl,
} = require("../app/logger");

test("redact masks API keys, bearer tokens, query params, media URLs, and nested secret keys", () => {
  const circular = { label: "ok" };
  circular.self = circular;

  const hugeImage = "data:image/jpeg;base64," + "A".repeat(400);
  const sanitized = redact({
    apiKey: "AIzaSyExampleKey1234567890",
    token: "AQ.AbC1234567890xyz",
    authorization: "Bearer secret-jwt-token-value",
    nested: {
      geminiUrl:
        "https://generativelanguage.googleapis.com/v1/models?key=AIzaSyExampleKey1234567890&alt=sse",
      openAiText: "Used sk-proj-abcdef1234567890 and Bearer mysecret999",
      frame: hugeImage,
      password: "super-secret-password",
    },
    err: new Error(
      "Failed at ?api_key=my_secret_value with sk-or-v1-1234567890",
    ),
    circular,
  });

  assert.equal(sanitized.apiKey, "[REDACTED]");
  assert.equal(sanitized.token, "[REDACTED]");
  assert.equal(sanitized.authorization, "[REDACTED]");
  assert.equal(sanitized.nested.password, "[REDACTED]");
  assert.equal(
    sanitized.nested.geminiUrl,
    "https://generativelanguage.googleapis.com/v1/models?key=[REDACTED]&alt=sse",
  );
  assert.doesNotMatch(sanitized.nested.openAiText, /sk-proj-|mysecret999/);
  assert.match(sanitized.nested.frame, /^\[data:image\/jpeg \d+ chars\]$/);
  assert.doesNotMatch(sanitized.err.message, /my_secret_value|sk-or-v1/);
  assert.equal(sanitized.circular.self, "[Circular]");
});

test("sanitizeUrl removes credentials, secret query params, and secret hex path segments", () => {
  assert.equal(
    sanitizeUrl(
      "wss://user:pass@generativelanguage.googleapis.com/ws/live?key=AIzaSecret12345&model=gemini-4",
    ),
    "wss://generativelanguage.googleapis.com/ws/live?key=REDACTED&model=gemini-4",
  );
  assert.equal(
    sanitizeUrl("http://127.0.0.1:8178/0123456789abcdef0123456789abcdef"),
    "http://127.0.0.1:8178/[secret]",
  );
});

test("createLogger respects threshold levels, child scopes, and custom sink", (t) => {
  const entries = [];
  t.after(() => configureLogger({ level: "silent", sink: null, file: null }));
  configureLogger({ level: "warn", sink: (entry) => entries.push(entry) });

  const log = createLogger("main").child("ipc");
  log.debug("ignored debug");
  log.info("ignored info");
  log.warn("warning hit", { apiKey: "AIzaSecret1234567890", step: 2 });
  log.error("error hit", { code: 500 });

  assert.equal(entries.length, 2);
  assert.equal(entries[0].scope, "main:ipc");
  assert.equal(entries[0].level, "warn");
  assert.equal(entries[0].meta.apiKey, "[REDACTED]");
  assert.equal(entries[0].meta.step, 2);
  assert.match(entries[0].line, /\[WARN\] \[main:ipc\] warning hit/);
  assert.equal(entries[1].level, "error");
  assert(LEVELS.debug < LEVELS.info && LEVELS.warn < LEVELS.error);
});

test("configureLogger writes 0600 logs and rotates when exceeding maxBytes", (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "loft-log-test-"));
  const file = path.join(dir, "loft.log");
  t.after(() => {
    configureLogger({ level: "silent", sink: null, file: null });
    fs.rmSync(dir, { recursive: true, force: true });
  });

  configureLogger({
    level: "info",
    file,
    maxBytes: 1024,
    sink: () => {},
  });
  const log = createLogger("rotate");
  for (let i = 0; i < 40; i++) {
    log.info("Line " + i + " " + "x".repeat(40));
  }

  assert.equal(fs.existsSync(file), true);
  assert.equal(fs.existsSync(path.join(dir, "loft.prev.log")), true);
  if (process.platform !== "win32") {
    assert.equal(fs.statSync(file).mode & 0o777, 0o600);
  }
});

test("recordError persists redacted JSONL entries and reads them back", (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "loft-err-test-"));
  const errorFile = path.join(dir, "loft-errors.jsonl");
  t.after(() => {
    configureErrorJournal(null);
    fs.rmSync(dir, { recursive: true, force: true });
  });

  configureErrorJournal(errorFile);
  recordError(
    "gemini-live",
    "recoverable_tool_error",
    Error("Failed with AIzaSecretKey123456789"),
    {
      apiKey: "sk-should-redact",
      action: "open",
    },
  );

  const rows = readRecentErrors(10);
  assert.equal(rows.length, 1);
  assert.equal(rows[0].scope, "gemini-live");
  assert.equal(rows[0].kind, "recoverable_tool_error");
  assert.equal(rows[0].error.message.includes("AIzaSecretKey123456789"), false);
  assert.equal(rows[0].meta.apiKey, "[REDACTED]");
  assert.equal(rows[0].meta.action, "open");
});
