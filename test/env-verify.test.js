const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const {
  isKeyStoreReady,
  parseDotEnv,
  loadDotEnv,
  saveDotEnvKey,
} = require("../app/env");

test("isKeyStoreReady rejects missing storage, disabled encryption, and basic_text Linux fallback", () => {
  assert.equal(isKeyStoreReady(null), false);
  assert.equal(isKeyStoreReady({ isEncryptionAvailable: () => false }), false);
  assert.equal(
    isKeyStoreReady({
      isEncryptionAvailable: () => true,
      getSelectedStorageBackend: () => "basic_text",
    }),
    false,
  );
  assert.equal(
    isKeyStoreReady({
      isEncryptionAvailable: () => true,
      getSelectedStorageBackend: () => "gnome_libsecret",
    }),
    true,
  );
});

test("loadDotEnv reads files in priority order without overwriting existing keys", (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "loft-env-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const first = path.join(dir, "user.env");
  const second = path.join(dir, "repo.env");
  fs.writeFileSync(
    first,
    '# comment\nGEMINI_API_KEY="AIzaFirst"\nOTHER_VAR=one\n',
  );
  fs.writeFileSync(
    second,
    "GEMINI_API_KEY=AIzaSecond\nOPENAI_API_KEY='sk-second'\n",
  );

  const loaded = loadDotEnv([first, second], { OTHER_VAR: "preset" });
  assert.equal(loaded.GEMINI_API_KEY, "AIzaFirst");
  assert.equal(loaded.OTHER_VAR, "preset");
  assert.equal(loaded.OPENAI_API_KEY, "sk-second");
  assert.deepEqual(
    { ...parseDotEnv("bad_name=1\nGOOD_NAME=val\n") },
    {
      GOOD_NAME: "val",
    },
  );
});

test("saveDotEnvKey writes atomically with mode 0600, updates in place, and rejects injection", (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "loft-save-env-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const file = path.join(dir, "nested", ".env");

  saveDotEnvKey(file, "GEMINI_API_KEY", "AIzaInitialKeyValue123456");
  const stat = fs.statSync(file);
  assert.equal(stat.mode & 0o777, 0o600);
  assert.equal(
    fs.readFileSync(file, "utf8"),
    "GEMINI_API_KEY=AIzaInitialKeyValue123456\n",
  );

  saveDotEnvKey(file, "OTHER_KEY", "abc");
  saveDotEnvKey(file, "GEMINI_API_KEY", "AIzaUpdatedKeyValue7890");
  assert.equal(
    fs.readFileSync(file, "utf8"),
    "GEMINI_API_KEY=AIzaUpdatedKeyValue7890\nOTHER_KEY=abc\n",
  );

  assert.throws(() => saveDotEnvKey(file, "bad-name", "abc"), /Invalid/);
  assert.throws(
    () => saveDotEnvKey(file, "GEMINI_API_KEY", "AIza\nINJECT=1"),
    /Invalid/,
  );
});
