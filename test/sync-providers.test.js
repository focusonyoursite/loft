"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { createMemoryStore } = require("../app/memory-store");
const {
  encryptSnapshot,
  decryptSnapshot,
  isEncryptedEnvelope,
} = require("../app/sync-crypto");
const { FileMemoryTransport } = require("../app/sync-file");
const {
  WebDavMemoryTransport,
  normalizeWebDavUrl,
} = require("../app/sync-webdav");
const {
  GoogleDriveMemoryTransport,
  createPkcePair,
} = require("../app/sync-gdrive");

test("sync-crypto round-trips deterministically and rejects wrong passphrase", () => {
  const salt = Buffer.alloc(16, 0x11);
  const iv = Buffer.alloc(12, 0x22);
  const env = encryptSnapshot('{"hello":"loft"}', "correct-horse", {
    salt,
    iv,
    iterations: 100_000,
  });
  assert.equal(isEncryptedEnvelope(env), true);
  assert.equal(decryptSnapshot(env, "correct-horse"), '{"hello":"loft"}');
  assert.throws(() => decryptSnapshot(env, "wrong-passphrase"));
  assert.throws(() => encryptSnapshot("x", "short"));
});

test("FileMemoryTransport merges encrypted snapshots atomically across two stores", async () => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "loft-fsync-"));
  const shared = path.join(dir, "loft-memory-sync.json");
  try {
    const a = createMemoryStore({ deviceId: "device-aaaa-1" });
    const b = createMemoryStore({ deviceId: "device-bbbb-2" });
    a.remember("User prefers Dutch.");
    b.remember("User likes concise replies.");
    const tA = new FileMemoryTransport({
      store: a,
      targetPath: shared,
      getPassphrase: () => "sync-secret-1",
    });
    const tB = new FileMemoryTransport({
      store: b,
      targetPath: shared,
      getPassphrase: () => "sync-secret-1",
    });
    await tA.syncNow();
    assert.equal(isEncryptedEnvelope(fs.readFileSync(shared, "utf8")), true);
    await tB.syncNow();
    await tA.syncNow();
    assert.equal(a.exportSnapshot().facts.length, 2);
    assert.equal(b.exportSnapshot().facts.length, 2);
  } finally {
    fs.rmSync(dir, { recursive: true, force: true });
  }
});

test("WebDavMemoryTransport enforces HTTPS outside LAN and merges remote snapshots", async () => {
  assert.throws(() => normalizeWebDavUrl("http://example.com/dav"));
  assert.equal(
    normalizeWebDavUrl("https://cloud.example.com/dav"),
    "https://cloud.example.com/dav/loft-memory-sync.json",
  );
  assert.equal(
    normalizeWebDavUrl("http://192.168.1.10:8080/dav"),
    "http://192.168.1.10:8080/dav/loft-memory-sync.json",
  );
  let remote = "";
  const storeA = createMemoryStore({ deviceId: "webdav-aaaa-1" });
  const storeB = createMemoryStore({ deviceId: "webdav-bbbb-2" });
  storeA.remember("Fact from laptop.");
  storeB.remember("Fact from phone.");
  const req = async (method, _url, { body }) => {
    if (method === "GET") return { status: remote ? 200 : 404, body: remote };
    remote = body;
    return { status: 204, body: "" };
  };
  const dA = new WebDavMemoryTransport({
    store: storeA,
    getConfig: () => ({
      url: "https://cloud.example.com/dav",
      username: "u",
      password: "p",
    }),
    getPassphrase: () => "dav-pass-123",
    request: req,
  });
  const dB = new WebDavMemoryTransport({
    store: storeB,
    getConfig: () => ({ url: "https://cloud.example.com/dav" }),
    getPassphrase: () => "dav-pass-123",
    request: req,
  });
  await dA.syncNow();
  assert.equal(isEncryptedEnvelope(remote), true);
  await dB.syncNow();
  await dA.syncNow();
  assert.equal(storeA.exportSnapshot().facts.length, 2);
  assert.equal(storeB.exportSnapshot().facts.length, 2);
});

test("GoogleDriveMemoryTransport uses appDataFolder and creates valid PKCE pair", async () => {
  const pkce = createPkcePair();
  assert.ok(pkce.verifier.length >= 43);
  assert.ok(pkce.challenge.length >= 43);
  let storedBody = "";
  let created = false;
  const fakeFetch = async (url, init = {}) => {
    if (url.includes("spaces=appDataFolder")) {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          files: created ? [{ id: "f1", name: "loft-memory-sync.json" }] : [],
        }),
      };
    }
    if (init.method === "POST") {
      created = true;
      storedBody = init.body;
      return { ok: true, status: 200, json: async () => ({ id: "f1" }) };
    }
    if (init.method === "PATCH") {
      storedBody = init.body;
      return { ok: true, status: 200, json: async () => ({ id: "f1" }) };
    }
    return { ok: true, status: 200, text: async () => storedBody };
  };
  const store = createMemoryStore({ deviceId: "gdrive-aaaa-1" });
  store.remember("Fact for Drive.");
  const gdrive = new GoogleDriveMemoryTransport({
    store,
    getClientId: () => "123.apps.googleusercontent.com",
    getTokens: () => ({
      accessToken: "tok",
      refreshToken: "ref",
      expiresAt: Date.now() + 600_000,
    }),
    getPassphrase: () => "drive-pass-12",
    fetchImpl: fakeFetch,
  });
  const st = await gdrive.syncNow();
  assert.equal(st.state, "idle");
  assert.equal(st.lastError, null);
  assert.ok(storedBody.includes("appDataFolder"));
  assert.ok(storedBody.includes("AES-256-GCM"));
});
