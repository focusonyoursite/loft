"use strict";

// Cross-platform E2E encryption envelope for file, WebDAV, and Google Drive sync.
// Matches Android `SyncCryptoEnvelope.kt` byte-for-byte.
const crypto = require("node:crypto");

const ENVELOPE_VERSION = 1;
const DEFAULT_ITERATIONS = 200_000;
const MIN_ITERATIONS = 100_000;
const MAX_ITERATIONS = 1_000_000;
const SALT_BYTES = 16;
const IV_BYTES = 12;
const KEY_BYTES = 32;
const MAX_ENVELOPE_BYTES = 512 * 1024;

function deriveKey(passphrase, salt, iterations = DEFAULT_ITERATIONS) {
  return crypto.pbkdf2Sync(
    Buffer.from(String(passphrase), "utf8"),
    salt,
    iterations,
    KEY_BYTES,
    "sha256",
  );
}

function encryptSnapshot(plaintext, passphrase, opts = {}) {
  if (!passphrase || String(passphrase).length < 6) {
    throw new Error("Sync passphrase must be at least 6 characters.");
  }
  const iterations = opts.iterations || DEFAULT_ITERATIONS;
  const salt = opts.salt
    ? Buffer.from(opts.salt)
    : crypto.randomBytes(SALT_BYTES);
  const iv = opts.iv ? Buffer.from(opts.iv) : crypto.randomBytes(IV_BYTES);
  const key = deriveKey(passphrase, salt, iterations);
  const cipher = crypto.createCipheriv("aes-256-gcm", key, iv);
  const ct = Buffer.concat([
    cipher.update(Buffer.from(String(plaintext), "utf8")),
    cipher.final(),
  ]);
  const tag = cipher.getAuthTag();
  return JSON.stringify({
    v: ENVELOPE_VERSION,
    alg: "AES-256-GCM",
    kdf: "PBKDF2-SHA256",
    iter: iterations,
    salt: salt.toString("hex"),
    iv: iv.toString("hex"),
    tag: tag.toString("hex"),
    ct: ct.toString("hex"),
  });
}

function isEncryptedEnvelope(raw) {
  if (typeof raw !== "string" || raw.length > MAX_ENVELOPE_BYTES) return false;
  try {
    const parsed = JSON.parse(raw);
    return (
      parsed &&
      parsed.v === ENVELOPE_VERSION &&
      parsed.alg === "AES-256-GCM" &&
      parsed.kdf === "PBKDF2-SHA256" &&
      typeof parsed.ct === "string"
    );
  } catch {
    return false;
  }
}

function decryptSnapshot(raw, passphrase) {
  if (typeof raw !== "string" || raw.length > MAX_ENVELOPE_BYTES) {
    throw new Error("Invalid sync envelope size.");
  }
  const env = JSON.parse(raw);
  if (
    !env ||
    env.v !== ENVELOPE_VERSION ||
    env.alg !== "AES-256-GCM" ||
    env.kdf !== "PBKDF2-SHA256"
  ) {
    throw new Error("Unsupported sync envelope format.");
  }
  const iter = Number(env.iter);
  if (
    !Number.isInteger(iter) ||
    iter < MIN_ITERATIONS ||
    iter > MAX_ITERATIONS
  ) {
    throw new Error("Invalid sync KDF iteration count.");
  }
  if (!passphrase) {
    throw new Error("Passphrase required to decrypt synced memory.");
  }
  const salt = Buffer.from(String(env.salt || ""), "hex");
  const iv = Buffer.from(String(env.iv || ""), "hex");
  const tag = Buffer.from(String(env.tag || ""), "hex");
  const ct = Buffer.from(String(env.ct || ""), "hex");
  if (
    salt.length !== SALT_BYTES ||
    iv.length !== IV_BYTES ||
    tag.length !== 16
  ) {
    throw new Error("Corrupted sync envelope parameters.");
  }
  const key = deriveKey(passphrase, salt, iter);
  const decipher = crypto.createDecipheriv("aes-256-gcm", key, iv);
  decipher.setAuthTag(tag);
  return Buffer.concat([decipher.update(ct), decipher.final()]).toString(
    "utf8",
  );
}

function encodePayload(json, passphrase) {
  return passphrase ? encryptSnapshot(json, passphrase) : String(json);
}

function decodePayload(raw, passphrase) {
  if (isEncryptedEnvelope(raw)) return decryptSnapshot(raw, passphrase);
  return String(raw);
}

module.exports = {
  ENVELOPE_VERSION,
  DEFAULT_ITERATIONS,
  MAX_ENVELOPE_BYTES,
  encryptSnapshot,
  decryptSnapshot,
  isEncryptedEnvelope,
  encodePayload,
  decodePayload,
};
