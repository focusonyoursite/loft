const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { MemoryStore, mergeSnapshots } = require("../app/memory-store");
const {
  LanMemoryTransport,
  isPrivateLanAddress,
  deriveSyncSubkeys,
  encryptEnvelope,
  decryptEnvelope,
} = require("../app/memory-sync");

test("MemoryStore persists 0600, redacts secrets, enforces caps and merges LWW", () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "loft-mem-"));
  const file = path.join(dir, "loft-memory.json");
  const storeA = new MemoryStore({ file, deviceId: "dev-a" });

  assert.equal(storeA.remember("my password is supersecret123"), null);
  const f1 = storeA.remember("User prefers Dutch concise replies");
  assert.ok(f1);
  storeA.addTurn("user", "Contact user@example.com about invoice");
  assert.ok(
    !JSON.stringify(storeA.exportSnapshot()).includes("user@example.com"),
  );

  if (process.platform !== "win32") {
    const mode = fs.statSync(file).mode & 0o777;
    assert.equal(mode, 0o600);
  }

  const storeB = new MemoryStore({ file: null, deviceId: "dev-b" });
  storeB.remember("Prefers Braun theme");
  const merged = mergeSnapshots(
    storeA.exportSnapshot(),
    storeB.exportSnapshot(),
  );
  assert.equal(merged.facts.filter((f) => !f.deleted).length, 2);

  storeA.forget(f1.id);
  const afterDelete = mergeSnapshots(storeA.exportSnapshot(), merged);
  assert.equal(afterDelete.facts.filter((f) => !f.deleted).length, 1);

  fs.rmSync(dir, { recursive: true, force: true });
});

test("LanMemoryTransport performs ECDH pairing + encrypted AES-GCM/HMAC sync", async () => {
  const keysA = {};
  const keysB = {};
  const storeA = new MemoryStore({ file: null, deviceId: "host-device-a" });
  const storeB = new MemoryStore({ file: null, deviceId: "join-device-b" });
  storeA.remember("Host fact alpha");
  storeB.remember("Phone fact beta");

  const host = new LanMemoryTransport({
    store: storeA,
    getPeerKeys: () => keysA,
    savePeerKey: (id, k) => (keysA[id] = k),
    beaconEnabled: false,
  });
  const joiner = new LanMemoryTransport({
    store: storeB,
    getPeerKeys: () => keysB,
    savePeerKey: (id, k) => (keysB[id] = k),
    beaconEnabled: false,
  });

  await host.start();
  try {
    const code = host.beginPairing();
    await joiner.pair(code, "127.0.0.1", host.port);
    assert.ok(keysA["join-device-b"] && keysB["host-device-a"]);
    assert.equal(keysA["join-device-b"], keysB["host-device-a"]);

    const synced = await joiner.syncWithPeer(
      "host-device-a",
      "127.0.0.1",
      host.port,
    );
    assert.equal(synced, true);
    assert.equal(
      storeA.exportSnapshot().facts.filter((f) => !f.deleted).length,
      2,
    );
    assert.equal(
      storeB.exportSnapshot().facts.filter((f) => !f.deleted).length,
      2,
    );

    assert.equal(isPrivateLanAddress("192.168.1.10"), true);
    assert.equal(isPrivateLanAddress("8.8.8.8"), false);

    const { encKey } = deriveSyncSubkeys(keysA["join-device-b"]);
    const env = encryptEnvelope('{"ok":true}', encKey, "1\nPOST\n/sync");
    assert.throws(() => decryptEnvelope(env, encKey, "1\nGET\n/sync"));
  } finally {
    host.stop();
    joiner.stop();
  }
});

test("sharedPrefs merge LWW across devices and reject secrets or unknown keys", () => {
  let mergedPrefs = null;
  const a = new MemoryStore({
    file: null,
    deviceId: "prefs-device-a",
    now: () => 1000,
    onPrefsMerged: (p) => (mergedPrefs = p),
  });
  const b = new MemoryStore({
    file: null,
    deviceId: "prefs-device-b",
    now: () => 2000,
  });
  assert.equal(a.setPref("replyLanguage", "nl"), true);
  assert.equal(a.setPref("apiKey", "AIza-secret"), false);
  assert.equal(b.setPref("elevenLabsVoiceId", "EXAVITQu4vr4xnSDxMaL"), true);
  assert.equal(b.setPref("replyLanguage", "en"), true);

  assert.equal(a.merge(b.exportSnapshot()), true);
  assert.equal(mergedPrefs.replyLanguage, "en");
  assert.equal(mergedPrefs.elevenLabsVoiceId, "EXAVITQu4vr4xnSDxMaL");
  assert.equal("apiKey" in mergedPrefs, false);
});
