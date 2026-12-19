"use strict";

// Zero-dependency WebDAV MemoryTransport for Nextcloud, ownCloud, Synology NAS,
// Hetzner Storage Box, Fastmail, or any HTTPS WebDAV folder (no Google required).
const http = require("node:http");
const https = require("node:https");
const { MemoryTransport, isPrivateLanAddress } = require("./memory-sync");
const {
  encodePayload,
  decodePayload,
  MAX_ENVELOPE_BYTES,
} = require("./sync-crypto");

const DEFAULT_SYNC_FILE = "loft-memory-sync.json";

function normalizeWebDavUrl(raw) {
  const s = String(raw || "").trim();
  if (!s) return "";
  const parsed = new URL(s);
  if (parsed.protocol === "http:" && !isPrivateLanAddress(parsed.hostname)) {
    throw new Error("WebDAV requires https:// outside your local network.");
  }
  if (parsed.protocol !== "https:" && parsed.protocol !== "http:") {
    throw new Error("Unsupported WebDAV URL protocol.");
  }
  if (!parsed.pathname.endsWith(".json")) {
    parsed.pathname =
      parsed.pathname.replace(/\/+$/, "") + "/" + DEFAULT_SYNC_FILE;
  }
  return parsed.toString();
}

function webDavRequest(method, urlString, { headers = {}, body = null } = {}) {
  return new Promise((resolve, reject) => {
    const parsed = new URL(urlString);
    const mod = parsed.protocol === "https:" ? https : http;
    const req = mod.request(
      parsed,
      {
        method,
        headers: {
          ...headers,
          ...(body !== null
            ? { "Content-Length": Buffer.byteLength(body) }
            : {}),
        },
        timeout: 12_000,
      },
      (res) => {
        const chunks = [];
        let total = 0;
        res.on("data", (chunk) => {
          total += chunk.length;
          if (total > MAX_ENVELOPE_BYTES) {
            req.destroy(new Error("WebDAV response exceeds 512 KB limit."));
            return;
          }
          chunks.push(chunk);
        });
        res.on("end", () => {
          resolve({
            status: res.statusCode || 0,
            body: Buffer.concat(chunks).toString("utf8"),
          });
        });
      },
    );
    req.on("timeout", () =>
      req.destroy(new Error("WebDAV request timed out.")),
    );
    req.on("error", reject);
    if (body !== null) req.write(body);
    req.end();
  });
}

class WebDavMemoryTransport extends MemoryTransport {
  constructor({
    store,
    getConfig = () => ({}),
    getPassphrase = () => "",
    isAllowed = () => true,
    onStatus = () => {},
    request = webDavRequest,
  } = {}) {
    super();
    this.store = store;
    this.getConfig = getConfig;
    this.getPassphrase = getPassphrase;
    this.isAllowed = isAllowed;
    this.onStatus = onStatus;
    this.request = request;
    this.timer = null;
    this.state = "idle";
    this.lastSyncAt = null;
    this.lastError = null;
  }

  status() {
    const cfg = this.getConfig() || {};
    const configured = Boolean(String(cfg.url || "").trim());
    return {
      mode: "webdav",
      state: !this.isAllowed()
        ? "blocked"
        : !configured
          ? "unconfigured"
          : this.lastError
            ? "error"
            : this.state,
      url: String(cfg.url || ""),
      username: String(cfg.username || ""),
      encrypted: Boolean(this.getPassphrase()),
      lastSyncAt: this.lastSyncAt,
      lastError: this.lastError,
      peerCount: configured ? 1 : 0,
    };
  }

  start() {
    const cfg = this.getConfig() || {};
    if (this.timer || !this.isAllowed() || !cfg.url) return;
    this.syncNow().catch(() => {});
    this.timer = setInterval(() => {
      if (this.isAllowed() && this.getConfig()?.url) {
        this.syncNow().catch(() => {});
      }
    }, 60_000);
    this.timer.unref?.();
  }

  stop() {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }

  authHeaders(cfg) {
    if (!cfg.username && !cfg.password) return {};
    const token = Buffer.from(
      `${cfg.username || ""}:${cfg.password || ""}`,
      "utf8",
    ).toString("base64");
    return { Authorization: `Basic ${token}` };
  }

  async syncNow() {
    if (!this.isAllowed()) return this.status();
    const cfg = this.getConfig() || {};
    let targetUrl;
    try {
      targetUrl = normalizeWebDavUrl(cfg.url);
    } catch (err) {
      this.state = "error";
      this.lastError = err.message;
      return this.status();
    }
    if (!targetUrl) {
      this.lastError = "Configure a WebDAV URL.";
      return this.status();
    }
    this.state = "syncing";
    this.onStatus(this.status());
    try {
      const headers = this.authHeaders(cfg);
      const passphrase = this.getPassphrase() || "";
      const getRes = await this.request("GET", targetUrl, { headers });
      if (getRes.status === 200 && getRes.body.trim()) {
        const decoded = decodePayload(getRes.body, passphrase);
        this.store.merge(JSON.parse(decoded));
      } else if (getRes.status !== 404 && getRes.status !== 200) {
        throw new Error(`WebDAV GET failed (${getRes.status}).`);
      }
      const payload = encodePayload(
        JSON.stringify(this.store.exportSnapshot()),
        passphrase,
      );
      const putRes = await this.request("PUT", targetUrl, {
        headers: { ...headers, "Content-Type": "application/json" },
        body: payload,
      });
      if (putRes.status < 200 || putRes.status >= 300) {
        throw new Error(`WebDAV PUT failed (${putRes.status}).`);
      }
      this.state = "idle";
      this.lastError = null;
      this.lastSyncAt = Date.now();
    } catch (err) {
      this.state = "error";
      this.lastError = err?.message || "WebDAV sync failed.";
    }
    this.onStatus(this.status());
    return this.status();
  }
}

module.exports = {
  WebDavMemoryTransport,
  normalizeWebDavUrl,
  DEFAULT_SYNC_FILE,
};
