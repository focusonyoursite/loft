"use strict";

// Shared-folder MemoryTransport (OneDrive, Dropbox, iCloud Drive, Proton Drive, Syncthing).
// Uses atomic temp+rename writes and optional client-side AES-256-GCM encryption.
const fs = require("node:fs");
const path = require("node:path");
const { MemoryTransport } = require("./memory-sync");
const {
  encodePayload,
  decodePayload,
  MAX_ENVELOPE_BYTES,
} = require("./sync-crypto");

const SYNC_FILENAME = "loft-memory-sync.json";

class FileMemoryTransport extends MemoryTransport {
  constructor({
    store,
    targetPath = "",
    getPassphrase = () => "",
    isAllowed = () => true,
    onStatus = () => {},
  } = {}) {
    super();
    this.store = store;
    this.targetPath = String(targetPath || "");
    this.getPassphrase = getPassphrase;
    this.isAllowed = isAllowed;
    this.onStatus = onStatus;
    this.timer = null;
    this.state = "idle";
    this.lastSyncAt = null;
    this.lastError = null;
  }

  resolvedFile() {
    if (!this.targetPath) return "";
    try {
      const stat = fs.statSync(this.targetPath);
      if (stat.isDirectory()) return path.join(this.targetPath, SYNC_FILENAME);
      return this.targetPath;
    } catch {
      return this.targetPath.endsWith(".json")
        ? this.targetPath
        : path.join(this.targetPath, SYNC_FILENAME);
    }
  }

  status() {
    const file = this.resolvedFile();
    return {
      mode: "file",
      state: !this.isAllowed()
        ? "blocked"
        : !file
          ? "unconfigured"
          : this.lastError
            ? "error"
            : this.state,
      target: file,
      encrypted: Boolean(this.getPassphrase()),
      lastSyncAt: this.lastSyncAt,
      lastError: this.lastError,
      peerCount: file ? 1 : 0,
    };
  }

  start() {
    if (this.timer || !this.isAllowed() || !this.resolvedFile()) return;
    this.syncNow().catch(() => {});
    this.timer = setInterval(() => {
      if (this.isAllowed() && this.resolvedFile()) {
        this.syncNow().catch(() => {});
      }
    }, 30_000);
    this.timer.unref?.();
  }

  stop() {
    if (this.timer) {
      clearInterval(this.timer);
      this.timer = null;
    }
  }

  async syncNow() {
    if (!this.isAllowed()) {
      this.lastError = null;
      return this.status();
    }
    const file = this.resolvedFile();
    if (!file) {
      this.lastError = "Choose a sync folder or file.";
      return this.status();
    }
    this.state = "syncing";
    this.onStatus(this.status());
    try {
      const passphrase = this.getPassphrase() || "";
      if (fs.existsSync(file)) {
        const stat = fs.statSync(file);
        if (stat.size > MAX_ENVELOPE_BYTES) {
          throw new Error("Sync file exceeds 512 KB limit.");
        }
        const raw = fs.readFileSync(file, "utf8");
        if (raw.trim()) {
          const decoded = decodePayload(raw, passphrase);
          this.store.merge(JSON.parse(decoded));
        }
      }
      const dir = path.dirname(file);
      fs.mkdirSync(dir, { recursive: true });
      const payload = encodePayload(
        JSON.stringify(this.store.exportSnapshot()),
        passphrase,
      );
      const tmp = `${file}.${process.pid}.tmp`;
      fs.writeFileSync(tmp, payload, { mode: 0o600 });
      fs.renameSync(tmp, file);
      this.state = "idle";
      this.lastError = null;
      this.lastSyncAt = Date.now();
    } catch (err) {
      this.state = "error";
      this.lastError = err?.message || "Folder sync failed.";
    }
    this.onStatus(this.status());
    return this.status();
  }
}

module.exports = { FileMemoryTransport, SYNC_FILENAME };
