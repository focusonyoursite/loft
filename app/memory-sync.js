// Zero-cloud encrypted local LAN memory sync implementing @release-eng's #142 wire protocol:
// - Pairing: 1-time 6-digit code authenticates ephemeral P-256 ECDH -> HKDF-SHA256 shared key K
// - Sync: AES-256-GCM envelope with AAD + HMAC-SHA256 header + ±60s timestamp anti-replay
// - Discovery: UDP multicast beacon 239.255.76.70:47670 (private RFC1918 peers only)
// - Clean MemoryTransport base class so an optional E2E cloud relay can plug in later.

const crypto = require("node:crypto");
const dgram = require("node:dgram");
const http = require("node:http");
const os = require("node:os");
const { qrPath } = require("./qr");

const VIRTUAL_IFACE_RE =
  /vethernet|wsl|hyper-v|virtualbox|vmware|docker|br-|virbr|vbox|loopback|tailscale|zerotier/i;

function localLanIp() {
  try {
    const nets = os.networkInterfaces();
    const candidates = [];
    for (const [name, entries] of Object.entries(nets)) {
      const isVirtual = VIRTUAL_IFACE_RE.test(name);
      for (const entry of entries || []) {
        if (
          entry &&
          entry.family === "IPv4" &&
          !entry.internal &&
          isPrivateLanAddress(entry.address)
        ) {
          const rank =
            (isVirtual ? 10 : 0) +
            (entry.address.startsWith("192.168.")
              ? 0
              : entry.address.startsWith("10.")
                ? 1
                : 2);
          candidates.push({ address: entry.address, rank });
        }
      }
    }
    candidates.sort((a, b) => a.rank - b.rank);
    if (candidates.length) return candidates[0].address;
  } catch {}
  return "127.0.0.1";
}

function pairingUri(code, host, port) {
  if (!/^\d{6}$/.test(String(code || ""))) return null;
  if (!isPrivateLanAddress(host)) return null;
  const p = Number(port);
  if (!Number.isInteger(p) || p < 1 || p > 65535) return null;
  return `loft://pair?c=${code}&h=${host}&p=${p}`;
}

const BEACON_ADDR = "239.255.76.70";
const BEACON_PORT = 47670;
const BEACON_SVC = "_loft-sync._tcp";
const MAX_BODY_BYTES = 256 * 1024;
const TIMESTAMP_WINDOW_MS = 60 * 1000;
const PAIRING_TTL_MS = 120 * 1000;
const MAX_PAIR_ATTEMPTS = 3;
const MAX_PENDING_SESSIONS = 8;

function isPrivateLanAddress(address) {
  const ip = String(address || "").replace(/^::ffff:/i, "");
  if (ip === "127.0.0.1" || ip === "::1") return true;
  const parts = ip.split(".").map(Number);
  if (
    parts.length !== 4 ||
    parts.some((n) => !Number.isInteger(n) || n < 0 || n > 255)
  ) {
    return false;
  }
  const [a, b] = parts;
  return (
    a === 10 ||
    (a === 172 && b >= 16 && b <= 31) ||
    (a === 192 && b === 168) ||
    (a === 169 && b === 254)
  );
}

function hkdf32(ikm, salt, info) {
  return Buffer.from(
    crypto.hkdfSync(
      "sha256",
      Buffer.from(ikm),
      Buffer.from(salt || Buffer.alloc(0)),
      Buffer.from(info, "utf8"),
      32,
    ),
  );
}

function sha256Hex(buf) {
  return crypto.createHash("sha256").update(buf).digest("hex");
}

function hmacHex(key, msg) {
  return crypto.createHmac("sha256", key).update(msg).digest("hex");
}

function timingSafeHexEqual(a, b) {
  if (typeof a !== "string" || typeof b !== "string") return false;
  if (a.length !== b.length || a.length === 0) return false;
  try {
    return crypto.timingSafeEqual(Buffer.from(a, "hex"), Buffer.from(b, "hex"));
  } catch {
    return false;
  }
}

function deriveSyncSubkeys(sharedKeyHex) {
  const k = Buffer.from(sharedKeyHex, "hex");
  return {
    encKey: hkdf32(k, Buffer.alloc(0), "loft-sync v1 enc"),
    macKey: hkdf32(k, Buffer.alloc(0), "loft-sync v1 mac"),
  };
}

function encryptEnvelope(plaintextJson, encKey, aad) {
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv("aes-256-gcm", encKey, iv);
  cipher.setAAD(Buffer.from(aad, "utf8"));
  const enc = Buffer.concat([
    cipher.update(plaintextJson, "utf8"),
    cipher.final(),
    cipher.getAuthTag(),
  ]);
  return JSON.stringify({
    v: 1,
    iv: iv.toString("hex"),
    ct: enc.toString("hex"),
  });
}

function decryptEnvelope(envelopeJson, encKey, aad) {
  const env = JSON.parse(envelopeJson);
  if (
    !env ||
    env.v !== 1 ||
    typeof env.iv !== "string" ||
    typeof env.ct !== "string"
  ) {
    throw Error("Invalid sync envelope.");
  }
  const iv = Buffer.from(env.iv, "hex");
  const raw = Buffer.from(env.ct, "hex");
  if (iv.length !== 12 || raw.length < 16)
    throw Error("Malformed sync envelope.");
  const ct = raw.subarray(0, raw.length - 16);
  const tag = raw.subarray(raw.length - 16);
  const decipher = crypto.createDecipheriv("aes-256-gcm", encKey, iv);
  decipher.setAAD(Buffer.from(aad, "utf8"));
  decipher.setAuthTag(tag);
  return Buffer.concat([decipher.update(ct), decipher.final()]).toString(
    "utf8",
  );
}

function signMessage(macKey, ts, label, target, bodyBuf) {
  return hmacHex(macKey, `${ts}\n${label}\n${target}\n${sha256Hex(bodyBuf)}`);
}

function derivePairingSharedKey(
  zBuf,
  joinerId,
  hostId,
  joinerEpubHex,
  hostEpubHex,
  joinerNonceHex,
  hostNonceHex,
) {
  const transcript = `loft-pair-v1|${joinerId}|${hostId}|${joinerEpubHex}|${hostEpubHex}|${joinerNonceHex}|${hostNonceHex}`;
  const salt = crypto.createHash("sha256").update(transcript, "utf8").digest();
  const key = hkdf32(zBuf, salt, "loft-sync v1 key");
  return {
    keyHex: key.toString("hex"),
    transcriptHashHex: salt.toString("hex"),
  };
}

function computePairProof(code, role, transcriptHashHex, keyHex) {
  return hmacHex(
    Buffer.from(String(code), "ascii"),
    `${role}|${transcriptHashHex}|${keyHex}`,
  );
}

class MemoryTransport {
  start() {}
  stop() {}
  async syncNow() {
    return this.status();
  }
  async pair() {
    return this.status();
  }
  status() {
    return { state: "disabled", peerCount: 0 };
  }
}

class LanMemoryTransport extends MemoryTransport {
  constructor({
    store,
    deviceName = "Loft Desktop",
    getPeerKeys = () => ({}),
    savePeerKey = () => {},
    isAllowed = () => true,
    onStatus = () => {},
    beaconEnabled = true,
  }) {
    super();
    this.store = store;
    this.deviceName = deviceName;
    this.getPeerKeys = getPeerKeys;
    this.savePeerKey = savePeerKey;
    this.isAllowed = isAllowed;
    this.onStatus = onStatus;
    this.beaconEnabled = beaconEnabled;
    this.server = null;
    this.beaconSocket = null;
    this.beaconTimer = null;
    this.port = 0;
    this.pairingCode = null;
    this.pairingExpiresAt = 0;
    this.pairAttempts = 0;
    this.pendingSessions = new Map();
    this.peers = new Map();
    this.state = "unpaired";
    this.lastSyncAt = null;
  }

  status() {
    const keys = this.getPeerKeys() || {};
    const pairedCount = Object.keys(keys).length;
    const activeCode =
      this.pairingCode && Date.now() < this.pairingExpiresAt
        ? this.pairingCode
        : null;
    const host = this.port ? localLanIp() : null;
    const pairUri =
      activeCode && host && this.port
        ? pairingUri(activeCode, host, this.port)
        : null;
    let pairQr = null;
    if (pairUri) {
      try {
        pairQr = qrPath(pairUri, { margin: 2 });
      } catch {}
    }
    return {
      state: !this.isAllowed()
        ? "blocked"
        : activeCode
          ? "pairing"
          : pairedCount > 0
            ? this.state === "syncing"
              ? "syncing"
              : "idle"
            : "unpaired",
      peerCount: pairedCount,
      host,
      port: this.port,
      pairingCode: activeCode,
      pairUri,
      pairQr,
      lastSyncAt: this.lastSyncAt,
    };
  }

  beginPairing(ttlMs = PAIRING_TTL_MS) {
    if (!this.isAllowed()) return null;
    this.pairingCode = String(crypto.randomInt(0, 1000000)).padStart(6, "0");
    this.pairingExpiresAt = Date.now() + ttlMs;
    this.pairAttempts = 0;
    this.pendingSessions.clear();
    this.onStatus(this.status());
    return this.pairingCode;
  }

  clearPairing() {
    this.pairingCode = null;
    this.pairingExpiresAt = 0;
    this.pendingSessions.clear();
    this.pairAttempts = 0;
    this.onStatus(this.status());
  }

  start() {
    if (this.server || !this.isAllowed()) return Promise.resolve();
    return new Promise((resolve) => {
      const server = http.createServer((req, res) => {
        this.handleRequest(req, res).catch(() => {
          if (!res.headersSent) res.writeHead(500);
          res.end();
        });
      });
      server.listen(0, "0.0.0.0", () => {
        this.server = server;
        this.port = server.address()?.port || 0;
        if (this.beaconEnabled) this.startBeacon();
        this.onStatus(this.status());
        resolve();
      });
      server.on("error", () => resolve());
    });
  }

  stop() {
    clearInterval(this.beaconTimer);
    this.beaconTimer = null;
    try {
      this.beaconSocket?.close();
    } catch {}
    this.beaconSocket = null;
    try {
      this.server?.close();
    } catch {}
    this.server = null;
    this.port = 0;
    this.clearPairing();
    this.onStatus(this.status());
  }

  startBeacon() {
    try {
      const sock = dgram.createSocket({ type: "udp4", reuseAddr: true });
      sock.on("error", () => {});
      sock.on("message", (msg, rinfo) => {
        if (!this.isAllowed() || !isPrivateLanAddress(rinfo.address)) return;
        try {
          const data = JSON.parse(msg.toString("utf8"));
          if (data?.svc !== BEACON_SVC || data?.v !== 1) return;
          if (!data.id || data.id === this.store.deviceId) return;
          if (
            !Number.isInteger(data.port) ||
            data.port <= 0 ||
            data.port > 65535
          )
            return;
          this.peers.set(data.id, {
            id: data.id,
            name: String(data.name || "Loft").slice(0, 64),
            host: rinfo.address,
            port: data.port,
            seenAt: Date.now(),
          });
        } catch {}
      });
      sock.bind(BEACON_PORT, () => {
        try {
          sock.addMembership(BEACON_ADDR);
        } catch {}
        this.sendBeacon();
      });
      this.beaconSocket = sock;
      this.beaconTimer = setInterval(() => this.sendBeacon(), 8000);
      this.beaconTimer.unref?.();
    } catch {}
  }

  sendBeacon() {
    if (!this.beaconSocket || !this.port || !this.isAllowed()) return;
    const payload = Buffer.from(
      JSON.stringify({
        svc: BEACON_SVC,
        v: 1,
        id: this.store.deviceId,
        name: this.deviceName,
        port: this.port,
        ...(this.pairingCode && Date.now() < this.pairingExpiresAt
          ? { pair: true }
          : {}),
      }),
    );
    try {
      this.beaconSocket.send(payload, BEACON_PORT, BEACON_ADDR);
    } catch {}
  }

  readBody(req) {
    return new Promise((resolve, reject) => {
      const chunks = [];
      let total = 0;
      req.on("data", (chunk) => {
        total += chunk.length;
        if (total > MAX_BODY_BYTES) {
          reject(Error("Body too large"));
          req.destroy();
          return;
        }
        chunks.push(chunk);
      });
      req.on("end", () => resolve(Buffer.concat(chunks)));
      req.on("error", reject);
    });
  }

  async handleRequest(req, res) {
    if (!this.isAllowed()) {
      res.writeHead(403);
      return res.end();
    }
    if (!isPrivateLanAddress(req.socket?.remoteAddress)) {
      res.writeHead(403);
      return res.end();
    }
    const urlPath = (req.url || "/").split("?")[0];
    const bodyBuf = await this.readBody(req);

    if (req.method === "POST" && urlPath === "/pair/1") {
      if (!this.pairingCode || Date.now() >= this.pairingExpiresAt) {
        res.writeHead(403);
        return res.end();
      }
      if (this.pendingSessions.size >= MAX_PENDING_SESSIONS) {
        res.writeHead(429);
        return res.end();
      }
      const msg = JSON.parse(bodyBuf.toString("utf8"));
      if (msg?.v !== 1 || !msg.id || !msg.epub || !msg.nonce) {
        res.writeHead(400);
        return res.end();
      }
      const ecdh = crypto.createECDH("prime256v1");
      const hostEpub = ecdh.generateKeys();
      const hostNonce = crypto.randomBytes(16);
      const z = ecdh.computeSecret(Buffer.from(msg.epub, "hex"));
      const { keyHex, transcriptHashHex } = derivePairingSharedKey(
        z,
        msg.id,
        this.store.deviceId,
        msg.epub,
        hostEpub.toString("hex"),
        msg.nonce,
        hostNonce.toString("hex"),
      );
      const session = crypto.randomBytes(16).toString("hex");
      this.pendingSessions.set(session, {
        joinerId: msg.id,
        keyHex,
        transcriptHashHex,
        expiresAt: Date.now() + 30000,
      });
      res.writeHead(200, { "Content-Type": "application/json" });
      return res.end(
        JSON.stringify({
          v: 1,
          id: this.store.deviceId,
          name: this.deviceName,
          epub: hostEpub.toString("hex"),
          nonce: hostNonce.toString("hex"),
          session,
        }),
      );
    }

    if (req.method === "POST" && urlPath === "/pair/2") {
      if (!this.pairingCode || Date.now() >= this.pairingExpiresAt) {
        res.writeHead(403);
        return res.end();
      }
      const msg = JSON.parse(bodyBuf.toString("utf8"));
      const sess = this.pendingSessions.get(msg?.session);
      if (!sess || Date.now() > sess.expiresAt) {
        res.writeHead(404);
        return res.end();
      }
      const expected = computePairProof(
        this.pairingCode,
        "joiner",
        sess.transcriptHashHex,
        sess.keyHex,
      );
      if (!timingSafeHexEqual(msg.proof, expected)) {
        this.pairAttempts += 1;
        this.pendingSessions.delete(msg.session);
        if (this.pairAttempts >= MAX_PAIR_ATTEMPTS) this.clearPairing();
        res.writeHead(403);
        return res.end();
      }
      const hostProof = computePairProof(
        this.pairingCode,
        "host",
        sess.transcriptHashHex,
        sess.keyHex,
      );
      this.savePeerKey(sess.joinerId, sess.keyHex);
      this.clearPairing();
      res.writeHead(200, { "Content-Type": "application/json" });
      return res.end(JSON.stringify({ proof: hostProof }));
    }

    if (
      urlPath === "/sync" &&
      (req.method === "GET" || req.method === "POST")
    ) {
      const peerId = String(req.headers["x-loft-id"] || "");
      const ts = String(req.headers["x-loft-ts"] || "");
      const sig = String(req.headers["x-loft-sig"] || "");
      const tsNum = Number(ts);
      if (
        !peerId ||
        !Number.isFinite(tsNum) ||
        Math.abs(Date.now() - tsNum) > TIMESTAMP_WINDOW_MS
      ) {
        res.writeHead(401);
        return res.end();
      }
      const keyHex = (this.getPeerKeys() || {})[peerId];
      if (!keyHex) {
        res.writeHead(403);
        return res.end();
      }
      const { encKey, macKey } = deriveSyncSubkeys(keyHex);
      const expectedSig = signMessage(macKey, ts, req.method, "/sync", bodyBuf);
      if (!timingSafeHexEqual(sig, expectedSig)) {
        res.writeHead(403);
        return res.end();
      }
      if (req.method === "POST") {
        const plain = decryptEnvelope(
          bodyBuf.toString("utf8"),
          encKey,
          `${ts}\nPOST\n/sync`,
        );
        this.store.merge(JSON.parse(plain));
      }
      const outPlain = JSON.stringify(this.store.exportSnapshot());
      const outBody = Buffer.from(
        encryptEnvelope(outPlain, encKey, `${ts}\nRES\n200`),
        "utf8",
      );
      const outSig = signMessage(macKey, ts, "RES", "200", outBody);
      this.lastSyncAt = Date.now();
      res.writeHead(200, {
        "Content-Type": "application/json",
        "X-Loft-Ts": ts,
        "X-Loft-Sig": outSig,
      });
      return res.end(outBody);
    }

    res.writeHead(404);
    res.end();
  }

  async pair(code, host, port) {
    if (!this.isAllowed()) return this.status();
    if (!isPrivateLanAddress(host)) throw Error("Peer must be on local LAN.");
    const ecdh = crypto.createECDH("prime256v1");
    const joinerEpub = ecdh.generateKeys();
    const joinerNonce = crypto.randomBytes(16);
    const step1Res = await fetch(`http://${host}:${port}/pair/1`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        v: 1,
        id: this.store.deviceId,
        name: this.deviceName,
        epub: joinerEpub.toString("hex"),
        nonce: joinerNonce.toString("hex"),
      }),
    });
    if (!step1Res.ok) throw Error(`Pairing rejected (HTTP ${step1Res.status})`);
    const step1 = await step1Res.json();
    const z = ecdh.computeSecret(Buffer.from(step1.epub, "hex"));
    const { keyHex, transcriptHashHex } = derivePairingSharedKey(
      z,
      this.store.deviceId,
      step1.id,
      joinerEpub.toString("hex"),
      step1.epub,
      joinerNonce.toString("hex"),
      step1.nonce,
    );
    const joinerProof = computePairProof(
      code,
      "joiner",
      transcriptHashHex,
      keyHex,
    );
    const step2Res = await fetch(`http://${host}:${port}/pair/2`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ session: step1.session, proof: joinerProof }),
    });
    if (!step2Res.ok)
      throw Error(`Pairing code rejected (HTTP ${step2Res.status})`);
    const step2 = await step2Res.json();
    const expectedHost = computePairProof(
      code,
      "host",
      transcriptHashHex,
      keyHex,
    );
    if (!timingSafeHexEqual(step2.proof, expectedHost)) {
      throw Error("Host proof verification failed.");
    }
    this.savePeerKey(step1.id, keyHex);
    this.peers.set(step1.id, { id: step1.id, host, port, seenAt: Date.now() });
    this.onStatus(this.status());
    return this.status();
  }

  async syncWithPeer(peerId, host, port) {
    if (!this.isAllowed() || !isPrivateLanAddress(host)) return false;
    const keyHex = (this.getPeerKeys() || {})[peerId];
    if (!keyHex) return false;
    const { encKey, macKey } = deriveSyncSubkeys(keyHex);
    const ts = String(Date.now());
    const plain = JSON.stringify(this.store.exportSnapshot());
    const body = Buffer.from(
      encryptEnvelope(plain, encKey, `${ts}\nPOST\n/sync`),
      "utf8",
    );
    const sig = signMessage(macKey, ts, "POST", "/sync", body);
    const res = await fetch(`http://${host}:${port}/sync`, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Loft-Id": this.store.deviceId,
        "X-Loft-Ts": ts,
        "X-Loft-Sig": sig,
      },
      body,
    });
    if (!res.ok) return false;
    const resBody = Buffer.from(await res.arrayBuffer());
    const resTs = String(res.headers.get("x-loft-ts") || "");
    const resSig = String(res.headers.get("x-loft-sig") || "");
    if (resTs !== ts) return false;
    const expected = signMessage(macKey, resTs, "RES", "200", resBody);
    if (!timingSafeHexEqual(resSig, expected)) return false;
    const dec = decryptEnvelope(
      resBody.toString("utf8"),
      encKey,
      `${resTs}\nRES\n200`,
    );
    this.store.merge(JSON.parse(dec));
    this.lastSyncAt = Date.now();
    this.onStatus(this.status());
    return true;
  }
}

module.exports = {
  BEACON_ADDR,
  BEACON_PORT,
  BEACON_SVC,
  MemoryTransport,
  LanMemoryTransport,
  isPrivateLanAddress,
  pairingUri,
  deriveSyncSubkeys,
  encryptEnvelope,
  decryptEnvelope,
  signMessage,
};
