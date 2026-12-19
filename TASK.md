# TASK.md — Zero-Friction Multi-Provider Memory Sync

## 1. Goal & Out of Scope
- **Goal:** Fix persistent LAN auto-sync (Desktop + Android reconnect without re-pairing) and add pluggable zero-dependency sync providers behind the existing `MemoryTransport` contract: `lan`, `gdrive` (Google Drive `appDataFolder`, BYOK OAuth PKCE), `webdav` (Nextcloud/ownCloud/Synology/HTTPS WebDAV), `file` (shared folder for OneDrive/Dropbox/iCloud/Syncthing), and `off`.
- **Out of Scope:** No hosted Loft relay server, no hardcoded OAuth client secrets, no new npm or Gradle dependencies, no `usesCleartextTraffic` relaxation, and no silent fallback from local/private modes to cloud providers.

## 2. Interfaces & Types
- **Shared E2E Encrypted Blob (`loft-sync-envelope-v1`):**
  - `{ v: 1, alg: "AES-256-GCM", kdf: "PBKDF2-SHA256", iter: 200000, salt: "<hex>", iv: "<hex>", tag: "<hex>", ct: "<hex>" }`
  - Used identically by Desktop (`app/sync-crypto.js`) and Android (`SyncCryptoEnvelope.kt`) for `gdrive`, `webdav`, and `file`.
- **Desktop Transports (extend `MemoryTransport`):**
  - `app/sync-crypto.js` — `encryptSnapshot(json, passphrase)`, `decryptSnapshot(envelope, passphrase)`.
  - `app/sync-file.js` — `FileMemoryTransport({ store, filePath, passphrase, isAllowed })`.
  - `app/sync-webdav.js` — `WebDavMemoryTransport({ store, url, username, password, passphrase, isAllowed })`.
  - `app/sync-gdrive.js` — `GoogleDriveMemoryTransport({ store, clientId, tokenStore, passphrase, isAllowed })` with `drive.appdata` v3 REST + loopback PKCE.
- **Desktop Persistence (`app/main.js`):**
  - Persist `memoryPeerKeys` via `safeStorage` (fallback `0600` JSON when unavailable) and auto-start `LanMemoryTransport` when paired peers exist (or selected sync provider is active and allowed).
- **Android Persistence & Transports:**
  - `MemorySyncManager.kt`: persist last-known `host:port` per peer for firewall-proof auto-reconnect without UDP multicast beacons.
  - `SyncCryptoEnvelope.kt`: byte-for-byte compatible PBKDF2-SHA256 + AES-256-GCM helper.
  - `CloudSyncTransports.kt`: `WebDavMemoryTransport`, `GoogleDriveMemoryTransport`, `FileMemoryTransport` (SAF URI).
  - `ProviderSettingsSheet.kt`: compact sync-mode selector (`Uit | Wi-Fi | Google Drive | WebDAV | Map`) with mode-specific status, E2E passphrase, and immediate `Sync nu` feedback.

## 3. Slices
- [x] Step 1: Persistent LAN sync fixes on Desktop (`main.js` peer store + auto-start) and Android (persisted `host:port` fallback + immediate connect sync).
- [x] Step 2: Shared cross-platform E2E crypto helper (`app/sync-crypto.js` + `SyncCryptoEnvelope.kt`) with matching vector tests.
- [x] Step 3: Desktop pluggable transports (`sync-file.js`, `sync-webdav.js`, `sync-gdrive.js`) + `main.js` mode routing + `settings.js` compact UI & `i18n.js`.
- [x] Step 4: Android pluggable transports (`CloudSyncTransports.kt`) + `LoftPrefs` sync settings + `ProviderSettingsSheet.kt` UI + `MainActivity.kt` SAF picker.
- [x] Step 5: Unit tests, `npm run check`, `smoke`, `./win.sh --sync`, Android unit tests/APK build, and USB deploy.
