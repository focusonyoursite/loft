"use strict";

// Zero-dependency Google Drive `appDataFolder` MemoryTransport.
// Uses BYOK OAuth 2.0 loopback PKCE (no embedded client secret) and optional
// client-side AES-256-GCM encryption via app/sync-crypto.js.
const crypto = require("node:crypto");
const http = require("node:http");
const { MemoryTransport } = require("./memory-sync");
const {
  encodePayload,
  decodePayload,
  MAX_ENVELOPE_BYTES,
} = require("./sync-crypto");

const DRIVE_SCOPE = "https://www.googleapis.com/auth/drive.appdata";
const DRIVE_FILES_URL = "https://www.googleapis.com/drive/v3/files";
const DRIVE_UPLOAD_URL = "https://www.googleapis.com/upload/drive/v3/files";
const OAUTH_AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth";
const OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
const SYNC_FILENAME = "loft-memory-sync.json";

function base64Url(buf) {
  return Buffer.from(buf)
    .toString("base64")
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/g, "");
}

function createPkcePair() {
  const verifier = base64Url(crypto.randomBytes(32));
  const challenge = base64Url(
    crypto.createHash("sha256").update(verifier).digest(),
  );
  return { verifier, challenge };
}

class GoogleDriveMemoryTransport extends MemoryTransport {
  constructor({
    store,
    getClientId = () => "",
    getTokens = () => null,
    saveTokens = () => {},
    getPassphrase = () => "",
    isAllowed = () => true,
    onStatus = () => {},
    openExternal = async () => {},
    fetchImpl = globalThis.fetch,
  } = {}) {
    super();
    this.store = store;
    this.getClientId = getClientId;
    this.getTokens = getTokens;
    this.saveTokens = saveTokens;
    this.getPassphrase = getPassphrase;
    this.isAllowed = isAllowed;
    this.onStatus = onStatus;
    this.openExternal = openExternal;
    this.fetch = fetchImpl;
    this.timer = null;
    this.fileId = null;
    this.state = "idle";
    this.lastSyncAt = null;
    this.lastError = null;
  }

  status() {
    const clientId = String(this.getClientId() || "").trim();
    const tokens = this.getTokens();
    const signedIn = Boolean(tokens?.accessToken || tokens?.refreshToken);
    return {
      mode: "gdrive",
      state: !this.isAllowed()
        ? "blocked"
        : !clientId || !signedIn
          ? "unconfigured"
          : this.lastError
            ? "error"
            : this.state,
      clientIdConfigured: Boolean(clientId),
      signedIn,
      encrypted: Boolean(this.getPassphrase()),
      lastSyncAt: this.lastSyncAt,
      lastError: this.lastError,
      peerCount: signedIn ? 1 : 0,
    };
  }

  start() {
    const tokens = this.getTokens();
    if (this.timer || !this.isAllowed() || !tokens?.refreshToken) return;
    this.syncNow().catch(() => {});
    this.timer = setInterval(() => {
      if (this.isAllowed() && this.getTokens()?.refreshToken) {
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

  async signIn() {
    if (!this.isAllowed()) throw new Error("Sync is paused.");
    const clientId = String(this.getClientId() || "").trim();
    if (!clientId) throw new Error("Enter a Google OAuth Client ID first.");
    const { verifier, challenge } = createPkcePair();
    const state = base64Url(crypto.randomBytes(16));

    const code = await new Promise((resolve, reject) => {
      const server = http.createServer((req, res) => {
        try {
          const url = new URL(req.url || "/", "http://127.0.0.1");
          if (url.pathname !== "/oauth2") {
            res.writeHead(404);
            res.end();
            return;
          }
          const returnedState = url.searchParams.get("state");
          const authCode = url.searchParams.get("code");
          const err = url.searchParams.get("error");
          res.writeHead(200, { "Content-Type": "text/plain; charset=utf-8" });
          res.end(
            authCode && returnedState === state
              ? "Loft is connected to Google Drive. You can close this tab."
              : "Google Drive sign-in cancelled.",
          );
          clearTimeout(timer);
          server.close();
          if (err || !authCode || returnedState !== state) {
            reject(new Error(err || "Invalid OAuth state."));
            return;
          }
          resolve({ authCode, redirectUri });
        } catch (e) {
          clearTimeout(timer);
          server.close();
          reject(e);
        }
      });
      const timer = setTimeout(() => {
        server.close();
        reject(new Error("Google sign-in timed out."));
      }, 120_000);
      let redirectUri = "";
      server.listen(0, "127.0.0.1", () => {
        const addr = server.address();
        redirectUri = `http://127.0.0.1:${addr.port}/oauth2`;
        const authUrl = new URL(OAUTH_AUTH_URL);
        authUrl.searchParams.set("client_id", clientId);
        authUrl.searchParams.set("redirect_uri", redirectUri);
        authUrl.searchParams.set("response_type", "code");
        authUrl.searchParams.set("scope", DRIVE_SCOPE);
        authUrl.searchParams.set("access_type", "offline");
        authUrl.searchParams.set("prompt", "consent");
        authUrl.searchParams.set("state", state);
        authUrl.searchParams.set("code_challenge", challenge);
        authUrl.searchParams.set("code_challenge_method", "S256");
        this.openExternal(authUrl.toString()).catch(reject);
      });
    });

    const tokenRes = await this.fetch(OAUTH_TOKEN_URL, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        client_id: clientId,
        code: code.authCode,
        code_verifier: verifier,
        grant_type: "authorization_code",
        redirect_uri: code.redirectUri,
      }),
    });
    if (!tokenRes.ok) {
      throw new Error(`Google token exchange failed (${tokenRes.status}).`);
    }
    const data = await tokenRes.json();
    const tokens = {
      accessToken: data.access_token || "",
      refreshToken: data.refresh_token || "",
      expiresAt: Date.now() + Number(data.expires_in || 3600) * 1000,
    };
    this.saveTokens(tokens);
    this.lastError = null;
    this.onStatus(this.status());
    return this.status();
  }

  signOut() {
    this.fileId = null;
    this.saveTokens(null);
    this.lastSyncAt = null;
    this.lastError = null;
    this.onStatus(this.status());
    return this.status();
  }

  async ensureAccessToken() {
    const tokens = this.getTokens();
    if (!tokens) throw new Error("Sign in to Google Drive first.");
    if (tokens.accessToken && tokens.expiresAt > Date.now() + 30_000) {
      return tokens.accessToken;
    }
    const clientId = String(this.getClientId() || "").trim();
    if (!tokens.refreshToken || !clientId) {
      throw new Error("Google Drive session expired. Sign in again.");
    }
    const res = await this.fetch(OAUTH_TOKEN_URL, {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({
        client_id: clientId,
        refresh_token: tokens.refreshToken,
        grant_type: "refresh_token",
      }),
    });
    if (!res.ok)
      throw new Error(`Google token refresh failed (${res.status}).`);
    const data = await res.json();
    const next = {
      accessToken: data.access_token || "",
      refreshToken: tokens.refreshToken,
      expiresAt: Date.now() + Number(data.expires_in || 3600) * 1000,
    };
    this.saveTokens(next);
    return next.accessToken;
  }

  async findFileId(token) {
    if (this.fileId) return this.fileId;
    const url = `${DRIVE_FILES_URL}?spaces=appDataFolder&fields=files(id,name)&q=${encodeURIComponent(`name='${SYNC_FILENAME}'`)}`;
    const res = await this.fetch(url, {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (!res.ok) throw new Error(`Drive list failed (${res.status}).`);
    const data = await res.json();
    const match = (data.files || []).find((f) => f.name === SYNC_FILENAME);
    this.fileId = match?.id || null;
    return this.fileId;
  }

  async syncNow() {
    if (!this.isAllowed()) return this.status();
    this.state = "syncing";
    this.onStatus(this.status());
    try {
      const token = await this.ensureAccessToken();
      const passphrase = this.getPassphrase() || "";
      const id = await this.findFileId(token);
      if (id) {
        const getRes = await this.fetch(`${DRIVE_FILES_URL}/${id}?alt=media`, {
          headers: { Authorization: `Bearer ${token}` },
        });
        if (getRes.ok) {
          const raw = await getRes.text();
          if (raw.length > MAX_ENVELOPE_BYTES) {
            throw new Error("Drive sync file exceeds 512 KB limit.");
          }
          if (raw.trim()) {
            const decoded = decodePayload(raw, passphrase);
            this.store.merge(JSON.parse(decoded));
          }
        }
      }
      const payload = encodePayload(
        JSON.stringify(this.store.exportSnapshot()),
        passphrase,
      );
      if (id) {
        const upRes = await this.fetch(
          `${DRIVE_UPLOAD_URL}/${id}?uploadType=media`,
          {
            method: "PATCH",
            headers: {
              Authorization: `Bearer ${token}`,
              "Content-Type": "application/json",
            },
            body: payload,
          },
        );
        if (!upRes.ok)
          throw new Error(`Drive upload failed (${upRes.status}).`);
      } else {
        const boundary = "loft-" + crypto.randomBytes(8).toString("hex");
        const meta = JSON.stringify({
          name: SYNC_FILENAME,
          parents: ["appDataFolder"],
        });
        const body =
          `--${boundary}\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n${meta}\r\n` +
          `--${boundary}\r\nContent-Type: application/json\r\n\r\n${payload}\r\n` +
          `--${boundary}--\r\n`;
        const upRes = await this.fetch(
          `${DRIVE_UPLOAD_URL}?uploadType=multipart&fields=id`,
          {
            method: "POST",
            headers: {
              Authorization: `Bearer ${token}`,
              "Content-Type": `multipart/related; boundary=${boundary}`,
            },
            body,
          },
        );
        if (!upRes.ok)
          throw new Error(`Drive create failed (${upRes.status}).`);
        const created = await upRes.json();
        this.fileId = created.id || null;
      }
      this.state = "idle";
      this.lastError = null;
      this.lastSyncAt = Date.now();
    } catch (err) {
      this.state = "error";
      this.lastError = err?.message || "Google Drive sync failed.";
    }
    this.onStatus(this.status());
    return this.status();
  }
}

module.exports = {
  GoogleDriveMemoryTransport,
  DRIVE_SCOPE,
  SYNC_FILENAME,
  createPkcePair,
};
