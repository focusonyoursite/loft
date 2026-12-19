const {
  app,
  BrowserWindow,
  dialog,
  globalShortcut,
  Notification,
  ipcMain,
  screen,
  desktopCapturer,
  session,
  systemPreferences,
  safeStorage,
  clipboard,
  ClipboardItem,
  nativeImage,
  shell,
} = require("electron");
// The request must survive failed session detection. Exit before registering
// provider handlers or loading saved auto-listen preferences on any fallback.
const waylandOnly = process.env.LOFT_WAYLAND_LOCAL === "1";
const linux = process.platform === "linux";
const driver = linux ? require("./linux").linux() : require("./native");
const { wayland } = driver;
if (waylandOnly && !wayland) {
  console.error("LOFT_WAYLAND_LOCAL requires a niri or Sway Wayland session.");
  return app.exit(1);
}

const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { execFile } = require("node:child_process");
const { promisify } = require("node:util");
const { setTimeout: delay } = require("node:timers/promises");
const {
  languageCatalog,
  languageCode,
  languageInstructions,
  whisperLanguage,
} = require("./languages");
const {
  LocalCommands,
  folders,
  googleUrls,
  programs,
  validate,
} = require("./commands");
const { windowsApps, openWindowsApp } = require("./windows-apps");
const { scanInstalledApps, formatAppsSummary } = require("./app-scan");
const Live = require("./realtime");
const { Gemini } = require("./gemini");
const {
  DEFAULT_MODEL: ELEVENLABS_DEFAULT_MODEL,
  ALLOWED_MODELS: ELEVENLABS_ALLOWED_MODELS,
  readElevenLabsKey,
  saveElevenLabsKey,
  listVoices: listElevenLabsVoices,
  synthesize: synthesizeElevenLabs,
  shouldSpeak,
} = require("./elevenlabs");
const LocalVision = require("./local-vision");
const MiniCPM = require("./minicpm");
const { Vercel, CustomGateway, gatewayModels } = require("./vercel");
const { DeepSeek, deepseekModels } = require("./deepseek");
const {
  ready,
  discover,
  transcribe,
  endpoint,
  usePackagedWhisper,
  useServiceStarter,
  setServiceEndpoint,
  WhisperUnavailable,
} = require("./local-services");
const { ServiceManager } = require("./service-manager");
const { WhisperServer } = require("./whisper");
const { Subscription, Server } = require("./codex");
const { OpenRouter, OpenRouterText, catalog } = require("./openrouter");
const { OpenAI, Google } = require("./openai");
const { TrustedRouter, trustedRouterModels } = require("./trustedrouter");
const {
  takeProviderEnvironment,
  availableKey,
  modelSettings,
  credentials,
  readKey,
  saveConfig,
  codexModels,
  liveModels,
  slots,
} = require("./providers");
const { setOption } = require("./options");
const { checkKey, inspectServer } = require("./connections");
const { trouble, unanswered, unsure } = require("./trouble");
const { serviceName, modelName, isLive } = require("./ai");
const { Hotkey, labels } = require("./hotkey");
const { useConnectorFolder, installConnector } = require("./connector");
const codex = require("./codex");
const { OnDevice } = require("./on-device");
const { Setup } = require("./setup-window");
const { runSelfTest } = require("./self-test");
const {
  createLogger,
  configureLogger,
  configureErrorJournal,
  formatError,
} = require("./logger");

const log = createLogger("main");
const ipcLog = createLogger("ipc");
const turnLog = createLogger("turn");
const rendererLog = createLogger("renderer");

if (typeof process.on === "function") {
  process.on("unhandledRejection", (reason) => {
    log.error("Unhandled promise rejection", { error: formatError(reason) });
  });
}
const { Presence } = require("./presence");
const { normalizeBaseUrl } = require("./gateway-url");
const { Updates } = require("./updates");
const { permissions, requestMicrophone, OldAccess } = require("./permissions");
const { compact, clampScale, BarBounds } = require("./bar-bounds");
const {
  normalizeScope,
  matchesTabTitle,
  extractTabCore,
  isBrowserWindow,
  browserNameFrom,
  friendlyWindowLabel,
  computeDisplayMap,
  isPointInScope,
  isTypingInScope,
} = require("./scope");
const { parseSessionCommand, SessionControl } = require("./session-control");
const { createMemoryStore } = require("./memory-store");
const { LanMemoryTransport } = require("./memory-sync");
const { FileMemoryTransport } = require("./sync-file");
const { WebDavMemoryTransport } = require("./sync-webdav");
const { GoogleDriveMemoryTransport } = require("./sync-gdrive");
const { buildPersonaDirective } = require("./persona");
const { Speech } = require("./speech");
const { Visibility, watchActiveWindow } = require("./visibility");
const { Guard, needsReview } = require("./controls/guard");
const { Answer } = require("./controls/answer");
const { frontApp } = require("./controls/front");
const { Numbers, numberCommand } = require("./controls/numbers");
const { platformAccess } = require("./controls/platform");
const { pointTarget } = require("./controls/map");
const { closeLabelWorker } = require("./pointing");
const { isWorkflow, managesWorkflows, workflow } = require("./workflows");
const {
  approve,
  patchMatches,
  reviewing,
  reviewCount,
} = require("./controls/review");
const { paste } = require("./paste");
const { portalDisplay, portalSource } = require("./gnome");
const { createShare, primarySource } = require("./share");
const { Login, LOGIN_FLAG } = require("./login");
const {
  pointerMode,
  movedDuringAction,
  watchMovement,
  alignWindowsPointer,
  typeWindowsText,
} = require("./input-guard");
const {
  PRIVACY_PAUSE_MESSAGE,
  evaluatePhysicalTakeover,
  PrivacyPauseController,
} = require("./privacy-pause");
const { language, translate } = require("./i18n");
const {
  NetworkGate,
  isLoopbackHost,
  isLanHost,
  createGatedFetch,
  installSessionGate,
  networkStatus,
} = require("./network-gate");
const {
  PROFILES,
  getProfile,
  selectGoogleModel,
  matchProfileSwitch,
  activeProfileFromConfig,
  autoSwitchTarget,
} = require("./profiles");
const { tryFastAction } = require("./fast-action");
const { detectHardware, hardwareProfile } = require("./hardware");
const { loadPolicy, applyPolicyToConfig } = require("./policy");
const { AuditLog } = require("./audit-log");
const { MacroRecorder } = require("./macro-recorder");
const { listWorkflowEntries, saveWorkflowSteps } = require("./workflows");
const { isKeyStoreReady, loadDotEnv, saveDotEnvKey } = require("./env");
const allowedGoogleUrls = new Set(Object.values(googleUrls || {}));
let locale = "en";
const tr = (text, values) => translate(locale, text, values);
let visibility;
let policy = {
  locked: false,
  airGapped: false,
  allowGoogle: true,
  allowCloudProviders: true,
  allowModelDownloads: true,
  allowUpdateChecks: true,
  allowLanHosts: [],
  requireApprovalMode: null,
};
const networkGate = new NetworkGate({}, policy);
const gatedFetch = (scope) =>
  createGatedFetch(
    () => networkGate,
    scope,
    (...args) => globalThis.fetch(...args),
  );
let hardwareInfo = { ramGB: 8, cpuCount: 4, threads: 4, vramMB: 0 };
let hardware = hardwareProfile(hardwareInfo);
let auditLog = null;
const macroRecorder = new MacroRecorder();
let recentCommands = [];
const privacyPause = new PrivacyPauseController();
function quitLoft() {
  stop();
  cleanup();
  presence?.quit?.();
  app.quit();
}
function enterPrivacyPause() {
  if (privacyPause.active) {
    ui("privacyPause", true);
    emitTelemetry();
    presence?.refresh();
    return;
  }
  privacyPause.enter();
  turnLog.info("Privacy pause enabled — muting all inputs and sensors");
  try {
    memorySync?.stop();
  } catch {}
  for (const [id, resolveReq] of [...requests.entries()]) {
    requests.delete(id);
    resolveReq(null, tr(PRIVACY_PAUSE_MESSAGE));
  }
  stop();
  whisper?.close();
  ui("privacyPause", true);
  presence?.setToolTip(tr("Loft · Privacy pause"));
  presence?.refresh();
  emitTelemetry();
}
function resumePrivacyPause() {
  if (!privacyPause.active) return;
  privacyPause.resume();
  turnLog.info("Privacy pause cleared — ready for explicit user input");
  ui("privacyPause", false);
  presence?.setToolTip("Loft");
  presence?.refresh();
  emitTelemetry();
  preconnectActiveProvider();
}
function preconnectActiveProvider() {
  if (privacyPause.active) return;
  try {
    const mode = networkGate.status?.().mode;
    if (mode === "air-gapped" || mode === "local-only") return;
    const p = provider();
    const url =
      p === "google" || p === "gemini"
        ? "https://generativelanguage.googleapis.com"
        : p === "openrouter"
          ? "https://openrouter.ai"
          : p === "openai"
            ? "https://api.openai.com"
            : null;
    if (!url) return;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 3000);
    fetch(url, { method: "HEAD", signal: controller.signal })
      .catch(() => {})
      .finally(() => clearTimeout(timer));
  } catch {}
}
const effectiveConfig = () => applyPolicyToConfig(config, policy);
function syncGate() {
  networkGate.update(effectiveConfig(), policy);
}
const provider = () => {
  const eff = effectiveConfig();
  if (eff.provider) return eff.provider;
  const detected = availableKey(eff, providerEnv);
  if (detected) return detected;
  return eff.airGapped || policy.airGapped ? "ollama" : "google";
};
const activeModel = () =>
  modelSettings(effectiveConfig(), providerEnv)[provider()] || "";
let auth;
async function account(login) {
  auth?.close("Sign-in cancelled.");
  const client = (auth = new Server());
  try {
    const list = async () =>
      codexModels((await client.request("model/list")).data);
    if (await client.account()) return await list();
    if (!login) return [];
    const { authUrl, loginId } = await client.request("account/login/start", {
      type: "chatgpt",
    });
    const url = new URL(authUrl);
    if (url.origin !== "https://auth.openai.com")
      throw Error("Unexpected sign-in location.");
    await new Promise((resolve, reject) => {
      const timer = setTimeout(
        () => reject(Error("Sign-in timed out. Try again.")),
        180000,
      );
      client.onError = (message) => {
        clearTimeout(timer);
        reject(Error(message));
      };
      client.onEvent = ({ method, params }) => {
        if (method !== "account/login/completed" || params.loginId !== loginId)
          return;
        clearTimeout(timer);
        if (params.success) resolve(true);
        else reject(Error("Sign-in was cancelled."));
      };
      shell.openExternal(authUrl).catch((e) => {
        clearTimeout(timer);
        reject(e);
      });
    });
    return await list();
  } finally {
    client.close();
    if (auth === client) auth = null;
  }
}
const localOnlyMessage = "Try scroll, screenshot, open or label.";
function setupHandler(name, fn) {
  if (!waylandOnly) ipcMain.handle(name, fn);
}
const shortcuts = new LocalCommands();
// Keep overlay bounds and input transparency under XWayland. Hyprland handles
// actual input and capture, including native Wayland clients.
// GNOME does the same through its desktop portal.
const compositor = Boolean(driver.hypr || driver.gnome);
if (compositor) app.commandLine.appendSwitch("ozone-platform", "x11");
// Electron selects Wayland or X11 before running this file. Let the GNOME
// relaunch pass the original environment to Loft itself, once.
const relaunch =
  driver.gnome &&
  !process.argv.includes("--stop") &&
  !process.argv.some((arg) => arg.startsWith("--ozone-platform="));
const providerEnv = relaunch ? {} : takeProviderEnvironment(process.env);
const mac = process.platform === "darwin";
const sessionControl = new SessionControl();
let memoryStore = null;
let memorySync = null;
let memorySyncMode = "lan";
let syncSecretsLoaded = false;
const memoryPeerKeys = new Map();
let syncSecrets = {
  passphrase: "",
  webdavPassword: "",
  gdriveTokens: null,
};
function syncStateFile() {
  return configPath
    ? path.join(path.dirname(configPath), "loft-sync-peers.json")
    : null;
}
function loadSyncSecrets() {
  if (syncSecretsLoaded) return;
  syncSecretsLoaded = true;
  const file = syncStateFile();
  if (!file || !fs.existsSync(file)) return;
  try {
    const raw = JSON.parse(fs.readFileSync(file, "utf8"));
    let data = raw;
    if (raw && typeof raw.enc === "string" && isKeyStoreReady(keyStore)) {
      data = JSON.parse(keyStore.decryptString(Buffer.from(raw.enc, "base64")));
    }
    if (data && typeof data === "object") {
      if (data.peers && typeof data.peers === "object") {
        for (const [id, key] of Object.entries(data.peers)) {
          if (typeof key === "string" && key.length >= 32) {
            memoryPeerKeys.set(id, key);
          }
        }
      }
      if (typeof data.passphrase === "string") {
        syncSecrets.passphrase = data.passphrase;
      }
      if (typeof data.webdavPassword === "string") {
        syncSecrets.webdavPassword = data.webdavPassword;
      }
      if (data.gdriveTokens && typeof data.gdriveTokens === "object") {
        syncSecrets.gdriveTokens = data.gdriveTokens;
      }
    }
  } catch (err) {
    turnLog.warn("Could not load persisted sync state", {
      error: err?.message,
    });
  }
}
function saveSyncSecrets() {
  const file = syncStateFile();
  if (!file) return;
  const payload = JSON.stringify({
    peers: Object.fromEntries(memoryPeerKeys),
    passphrase: syncSecrets.passphrase || "",
    webdavPassword: syncSecrets.webdavPassword || "",
    gdriveTokens: syncSecrets.gdriveTokens || null,
  });
  try {
    const body = isKeyStoreReady(keyStore)
      ? JSON.stringify({
          enc: keyStore.encryptString(payload).toString("base64"),
        })
      : payload;
    const tmp = `${file}.${process.pid}.tmp`;
    fs.writeFileSync(tmp, body, { mode: 0o600 });
    fs.renameSync(tmp, file);
  } catch (err) {
    turnLog.warn("Could not persist sync state", { error: err?.message });
  }
}
function normalizeSyncMode(raw) {
  return ["off", "lan", "gdrive", "webdav", "file"].includes(raw) ? raw : "lan";
}
function syncAllowed() {
  if (privacyPause.active) return false;
  const m = networkGate.status?.().mode;
  return m !== "air-gapped" && m !== "local-only";
}
const SYNCABLE_CONFIG_KEYS = new Set([
  "replyLanguage",
  "addressStyle",
  "handsFree",
  "autoSwitch",
  "elevenLabsVoiceId",
  "elevenLabsVoiceName",
  "elevenLabsModel",
  "appThemeId",
]);
function applyMergedSharedPrefs(prefs) {
  if (!prefs || typeof prefs !== "object") return;
  let next = config;
  let changed = false;
  for (const [key, value] of Object.entries(prefs)) {
    if (!SYNCABLE_CONFIG_KEYS.has(key)) continue;
    if (next[key] === value) continue;
    next = { ...next, [key]: value };
    changed = true;
  }
  if (changed) {
    write(next);
    refreshSettings();
  }
}
function ensureMemoryStore() {
  if (!memoryStore) {
    const memFile = configPath
      ? path.join(path.dirname(configPath), "loft-memory.json")
      : null;
    memoryStore = createMemoryStore({
      file: memFile,
      logger: turnLog,
      onPrefsMerged: applyMergedSharedPrefs,
    });
  }
  return memoryStore;
}
function buildMemorySync(mode) {
  const store = ensureMemoryStore();
  if (mode === "off") return null;
  if (mode === "file") {
    return new FileMemoryTransport({
      store,
      targetPath: config.syncFilePath || "",
      getPassphrase: () => syncSecrets.passphrase,
      isAllowed: syncAllowed,
    });
  }
  if (mode === "webdav") {
    return new WebDavMemoryTransport({
      store,
      getConfig: () => ({
        url: config.syncWebDavUrl || "",
        username: config.syncWebDavUser || "",
        password: syncSecrets.webdavPassword || "",
      }),
      getPassphrase: () => syncSecrets.passphrase,
      isAllowed: syncAllowed,
    });
  }
  if (mode === "gdrive") {
    return new GoogleDriveMemoryTransport({
      store,
      getClientId: () => config.syncGdriveClientId || "",
      getTokens: () => syncSecrets.gdriveTokens,
      saveTokens: (tokens) => {
        syncSecrets.gdriveTokens = tokens;
        saveSyncSecrets();
      },
      getPassphrase: () => syncSecrets.passphrase,
      isAllowed: syncAllowed,
      openExternal: (url) => shell.openExternal(url),
    });
  }
  return new LanMemoryTransport({
    store,
    deviceName: os.hostname() || "Loft Desktop",
    getPeerKeys: () => Object.fromEntries(memoryPeerKeys),
    savePeerKey: (id, keyHex) => {
      memoryPeerKeys.set(id, keyHex);
      saveSyncSecrets();
    },
    isAllowed: syncAllowed,
  });
}
function ensureMemorySync() {
  loadSyncSecrets();
  const mode = normalizeSyncMode(config.syncMode || "lan");
  if (!memorySync || memorySyncMode !== mode) {
    memorySync?.stop?.();
    memorySyncMode = mode;
    memorySync = buildMemorySync(mode);
  }
  return memorySync;
}
function memorySyncStatus() {
  loadSyncSecrets();
  const mode = normalizeSyncMode(config.syncMode || "lan");
  const base = {
    mode,
    hasPassphrase: Boolean(syncSecrets.passphrase),
    syncFilePath: config.syncFilePath || "",
    syncWebDavUrl: config.syncWebDavUrl || "",
    syncWebDavUser: config.syncWebDavUser || "",
    syncWebDavHasPass: Boolean(syncSecrets.webdavPassword),
    syncGdriveClientId: config.syncGdriveClientId || "",
    syncGdriveSignedIn: Boolean(
      syncSecrets.gdriveTokens?.refreshToken ||
      syncSecrets.gdriveTokens?.accessToken,
    ),
  };
  if (mode === "off") {
    return { ...base, state: "off", peerCount: 0, port: 0, pairingCode: null };
  }
  const active = ensureMemorySync();
  const st = active
    ? active.status()
    : { state: "unpaired", peerCount: 0, port: 0, pairingCode: null };
  return { ...base, ...st, mode };
}
function currentPersona() {
  return {
    replyLanguage: config.replyLanguage || "nl",
    addressStyle: config.addressStyle || "informal",
    memoryBlock: ensureMemoryStore().formatForPrompt(1200),
  };
}
let lastLogicalBarSize = { ...compact },
  activeScope = { kind: "desktop" },
  lastExternalWindow = null,
  sessionDisplayId = null,
  supervisorSpeech = null,
  supervisorMode = null,
  speakingTts = false;
let bar,
  overlay,
  presence,
  setup,
  hotkey,
  onDevice,
  serviceManager = null,
  live,
  voice = false,
  busy = false,
  paused = false,
  epoch = 0,
  previous,
  escapeTime = 0,
  escapeTimer,
  idleTimer,
  clearMarks,
  stopActiveWatch;
// A custom port means someone runs their own speech server.
let whisper = null;
const packagedPrograms = (name) =>
  app.isPackaged
    ? path.join(process.resourcesPath, name)
    : path.join(
        __dirname,
        "../vendor",
        name,
        (mac ? "mac" : "win") + "-" + process.arch,
      );
function packagedWhisper() {
  if (linux || process.env.LOFT_WHISPER_PORT) return;
  const server = new WhisperServer(packagedPrograms("whisper"));
  server.incomplete = !server.available();
  // From source, people may not have built it. An installed app always has it.
  if (server.incomplete && !app.isPackaged) return;
  whisper = server;
  usePackagedWhisper(server);
}
let config = {},
  configPath,
  shortcut,
  barReady = false,
  startedAtLogin = false;
const ui = (name, data) =>
  bar && !bar.isDestroyed() && bar.webContents.send("ui", name, data);
// What the menu says while something happens.
let doingNow = "";
const status = (text) => {
  doingNow = text;
  ui("status", text);
};
// Show how a request ended: “done”, “reply”, “paused”, “missed” or “notice”.
function end(kind, data) {
  turnLog.debug("Turn end event", {
    kind,
    title: kind === "notice" ? data?.title : undefined,
    text: kind === "notice" ? data?.text : data,
  });
  ui("end", {
    kind,
    ...(kind === "notice" ? { notice: data } : { text: data }),
  });
  // The practice in setup moves on when a request has worked.
  setup?.ended(kind);
}
// Messages reach us translated. Keep the original to tell what went wrong.
const originals = new Map();
const trace = (text, values) => {
  const out = tr(text, values);
  if (originals.size > 200) originals.clear();
  originals.set(out, text);
  return out;
};
// The request as it was typed or heard, so nobody has to repeat it.
let request = "",
  acted = false;
function problem(message) {
  const original = originals.get(message) || message;
  if (original === "Action cancelled") {
    if (!answered || answered.why === "stop") return;
    return end("notice", unanswered(answered.why, answered.effect, tr));
  }
  if (original === "Paused · You took control") {
    paused = true;
    return end("paused", tr("Paused. You took over."));
  }
  // There is nothing to carry on, set up or switch to in local-only mode.
  if (waylandOnly)
    return end("notice", {
      title: tr(
        original.startsWith("Paused · ") ? "Paused" : "That didn’t work",
      ),
      text: original.startsWith("Paused · ")
        ? tr(message).replace(/^[^·]+· /, "")
        : tr(message),
      right: { label: tr("OK"), act: "dismiss" },
    });
  if (original.startsWith("Paused · ") || original === "Cancelled")
    return end("notice", {
      title: tr("Paused"),
      text: tr(message).replace(/^[^·]+· /, ""),
      left: { label: tr("Stop"), act: "dismiss" },
      right: { label: tr("Carry on"), act: "carry" },
    });
  end(
    "notice",
    trouble(message, {
      original,
      connection: provider(),
      platform: process.platform,
      tr,
    }),
  );
}
const fallbackDisplay = {
  id: 0,
  bounds: { x: 0, y: 0, width: 1920, height: 1080 },
  workArea: { x: 0, y: 0, width: 1920, height: 1040 },
};
const primary = () => screen?.getPrimaryDisplay?.() || fallbackDisplay;
const allDisplays = () => {
  const list = screen?.getAllDisplays?.();
  return Array.isArray(list) && list.length ? list : [primary()];
};
const displayById = (id) =>
  id != null
    ? allDisplays().find((d) => String(d.id) === String(id)) || null
    : null;
const boundWindowDipRect = () => {
  if (!["window", "tab"].includes(activeScope?.kind) || !activeScope.hwnd)
    return null;
  const info = driver.windowInfo?.(activeScope.hwnd);
  if (!info?.rect) return null;
  if (process.platform === "win32" && screen?.screenToDipRect) {
    try {
      return screen.screenToDipRect(null, info.rect);
    } catch {}
  }
  return info.rect;
};
const pinnedHwnd = () =>
  config.dualMode &&
  ["window", "tab"].includes(activeScope?.kind) &&
  activeScope.hwnd
    ? activeScope.hwnd
    : null;
const targetDisplay = () => {
  if (activeScope?.kind === "display") {
    return displayById(activeScope.displayId) || primary();
  }
  if (activeScope?.kind === "window" || activeScope?.kind === "tab") {
    const dipRect = boundWindowDipRect();
    if (dipRect && screen?.getDisplayMatching) {
      try {
        return screen.getDisplayMatching(dipRect);
      } catch {}
    }
    return displayById(activeScope.displayId) || primary();
  }
  return primary();
};
// On GNOME the person picks which display to share.
const shared = () => {
  if (!driver.gnome) return targetDisplay();
  const display = portalDisplay(allDisplays(), driver.portal.bounds);
  if (!display) throw Error("Can't verify the display selected in GNOME.");
  return display;
};
const barScale = () => clampScale(config.barScale ?? 1);
const barBoundsOptions = () => ({
  allowTaskbar: config.allowTaskbarOverlay !== false,
  scale: barScale(),
});
function reassertTopmost(win) {
  if (!win || win.isDestroyed?.() || typeof win.setAlwaysOnTop !== "function")
    return;
  if (process.platform === "win32" || mac) {
    win.setAlwaysOnTop(true, "screen-saver", 1);
  }
}
let cachedEncryptionAvailable = null;
async function refreshEncryptionAvailable() {
  if (typeof safeStorage.isAsyncEncryptionAvailable === "function") {
    cachedEncryptionAvailable = await safeStorage.isAsyncEncryptionAvailable();
    return cachedEncryptionAvailable;
  }
  cachedEncryptionAvailable = Boolean(safeStorage.isEncryptionAvailable?.());
  return cachedEncryptionAvailable;
}
const keyStore = {
  isEncryptionAvailable: () =>
    cachedEncryptionAvailable !== null
      ? cachedEncryptionAvailable
      : Boolean(safeStorage.isEncryptionAvailable?.()),
  getSelectedStorageBackend: () => safeStorage.getSelectedStorageBackend?.(),
  encryptString: (text) => safeStorage.encryptString(text),
  decryptString: (buf) => safeStorage.decryptString(buf),
};
const apiKey = () => readKey(provider(), config, keyStore, providerEnv);
async function captureCleanFrame(token = epoch) {
  const needsPark = process.platform !== "win32";
  const parked = needsPark && !reviewing() && visibility?.park();
  if (parked) await delay(55);
  try {
    if (token !== epoch || reviewing()) return "";
    return await media("frame");
  } finally {
    if (parked && token === epoch && !reviewing()) visibility?.restore();
  }
}
const guard = new Guard({
  access: platformAccess(),
  bounds: () => {
    if (
      compositor ||
      (mac && !systemPreferences.isTrustedAccessibilityClient(false))
    )
      return null;
    const display = targetDisplay();
    if (mac) return display.bounds;
    if (linux && display.scaleFactor !== 1) return null;
    return linux
      ? display.bounds
      : screen.dipToScreenRect(null, display.bounds);
  },
  showLabel: mark,
  read: () => captureCleanFrame(),
  front: frontApp,
  pinnedWindow: pinnedHwnd,
  approve: async (proposal) => {
    let keyboard = false;
    const spoken = await canHearAnswer(proposal.signal);
    const allowed = await approve(proposal, tr, {
      locale,
      display: shared(),
      anchor: driver.gnome ? undefined : layout.anchor(),
      globalKeys: !driver.gnome,
      passphrase: config.voicePassphrase || "",
      listen: spoken && listenForAnswer,
      onEnd: (why, question) => {
        answered = { why, question, effect: proposal.kind };
        emitTelemetry();
      },
      onStop: () => stop(),
      onVisible: (visible) => {
        ui("review", visible);
        visibility.review(visible);
        emitTelemetry();
      },
      onShortcut: () => {
        keyboard = true;
      },
    });
    if (allowed && keyboard && driver.waitForApprovalRelease) {
      const origin = screen.getCursorScreenPoint();
      const window = driver.active();
      await driver.waitForApprovalRelease({
        signal: proposal.signal,
        interrupted: () =>
          bar.isDestroyed() ||
          bar.isFocused() ||
          !window ||
          driver.active() !== window ||
          movedDuringAction(
            config.pointerMode,
            origin,
            screen.getCursorScreenPoint(),
          ),
      });
    }
    // The click on Allow belongs to the review. Subsequent input still pauses.
    if (allowed && driver.gnome && !proposal.signal.aborted)
      await driver.reviewed();
    return allowed;
  },
  reviewMode,
  patchMatches,
});
// People who set up an earlier version keep the questions they chose then.
function reviewMode() {
  if (policy.requireApprovalMode) return policy.requireApprovalMode;
  return config.reviewMode || (config.onboarded ? "all" : "matters");
}
// The answer to a question is always recognized on this computer. Without a
// speech server here, people click or use the keys. It never goes to an AI.
let answer, answered;
async function canHearAnswer(signal) {
  if (!voice || !whisperLanguage(config.language)) return false;
  return Promise.race([
    ready("whisper", fetch, signal).then(
      () => true,
      () => false,
    ),
    delay(600).then(() => false),
  ]);
}
function listenForAnswer({ words, answer: reply, level }) {
  const language = languageCode(config.language);
  const heard = new Answer({
    rate: live?.rate || 24000,
    words,
    level,
    answer: reply,
    transcribe: (audio, signal) =>
      transcribe(audio, fetch, signal, language, tr),
  });
  answer = heard;
  return {
    close() {
      heard.close();
      if (answer === heard) answer = null;
    },
  };
}
const numbers = new Numbers({
  guard,
  size: () => targetDisplay().bounds,
  show: (points) => mark({ action: "numbers", points }),
  hide: clearOverlay,
  click: (step) => act([step]),
  expire: () => {
    if (!busy && !voice) globalShortcut.unregister("Escape");
    if (!busy) end("note", tr("Numbers hidden."));
  },
});
let numberedEpoch;
async function navigate(command) {
  shortcuts.reset();
  if (command === "show" && voice && !live?.speech?.recognize)
    return tr("Stop live sharing before showing numbers.");
  const token = (numberedEpoch = epoch);
  try {
    if (command === "show" || Number.isInteger(command)) visibility.park();
    return tr(await numbers.run(command));
  } finally {
    if (numberedEpoch === token) numberedEpoch = undefined;
  }
}
const permissionState = () =>
  permissions(
    process.platform,
    systemPreferences,
    driver.hypr,
    undefined,
    undefined,
    driver.gnome,
  );
const login = new Login({ app });
const updates = new Updates({
  tr,
  app,
  shell,
  Notification,
  request: gatedFetch("updates"),
  gate: {
    assertAllowed: (url, scope) => networkGate.assertAllowed(url, scope),
  },
  busy: () => busy || voice,
  beforeRestart: () => stop(),
  // The bar asks, so the answer is one of its two buttons.
  ask: async ({ title, text, action }) => {
    await show();
    confirmUpdate?.(false);
    return new Promise((resolve) => {
      confirmUpdate = resolve;
      end("notice", {
        title,
        text,
        ...(action && { left: { label: tr("Later"), act: "dismiss" } }),
        right: action
          ? { label: action, act: "update" }
          : { label: tr("OK"), act: "dismiss" },
      });
    });
  },
  progress: (text, percent) => {
    updateProgress = text;
    if (percent !== undefined)
      ui("update", { title: text, text: tr("You can keep working."), percent });
    refreshSettings();
  },
});
let updateProgress = "";
// Name GitHub before the first daily check. The bar shows this only when it
// has nothing else to say, so it comes back until someone answers.
function tellAboutUpdates() {
  if (
    waylandOnly ||
    !config.onboarded ||
    setup?.active ||
    policy.airGapped ||
    config.airGapped
  )
    return;
  if (!updates.shouldTell(config.automaticUpdates)) return;
  ui("offer", {
    title: tr("Loft checks for updates"),
    text: tr(
      "Once a day, it asks GitHub if there’s a new version. GitHub sees your internet address, but nothing you say or do.",
    ),
    left: { label: tr("Turn off"), act: "daily:off" },
    right: { label: tr("Keep on"), act: "daily:on" },
  });
}
async function checkForUpdates() {
  await updates.check();
}
function write(next) {
  const checked = applyPolicyToConfig(next, policy);
  fs.writeFileSync(configPath, JSON.stringify(checked), { mode: 0o600 });
  config = checked;
  syncGate();
}
// The text of a setting's window never decides more than that setting.
function change(name, value) {
  const next = setOption(config, name, value);
  if (policy.locked && name === "airGapped" && !value)
    throw Error("Air-gapped lock is enforced by policy.");
  // Sharing names is a choice for the current AI. Voice off means off.
  if (name === "voice" && !value) next.autoListen = false;
  if (name === "autoListen" && value && config.voice === false)
    throw Error("Turn on Voice first.");
  if (name === "airGapped" && value) {
    next.provider = "ollama";
    next.profile = "local-private";
    next.allowGoogle = false;
    next.allowCloudProviders = false;
    next.allowModelDownloads = false;
    next.allowUpdateChecks = false;
    next.automaticUpdates = false;
  }
  write(next);
  if (SYNCABLE_CONFIG_KEYS.has(name)) {
    ensureMemoryStore().setPref(name, value);
  }
  if (name === "language") locale = language(next.language || app.getLocale());
  if (name === "automaticUpdates") updates.schedule(value);
  if (name === "show") applyPresence();
  if (name === "barScale" || name === "allowTaskbarOverlay") applyBarScale();
  // These shape a session, so the next request starts a new one.
  if (
    [
      "language",
      "preferences",
      "speed",
      "localVoice",
      "voice",
      "airGapped",
      "profile",
    ].includes(name)
  )
    stop();
  refreshSettings();
  emitTelemetry();
  return settings();
}
function settings() {
  if (waylandOnly)
    return {
      wayland: true,
      locale,
      platform: process.platform,
      language: languageCode(config.language),
      languages: languageCatalog(),
    };
  // A broken autostart path must not stop the rest of Settings from loading.
  const loginStatus = login.status();
  const connection = provider();
  const eff = effectiveConfig();
  const activeProfile = activeProfileFromConfig(eff);
  const netStatus = networkStatus(eff, policy);
  return {
    version: app.getVersion(),
    packaged: app.isPackaged,
    automaticUpdates: eff.automaticUpdates === true,
    updateProgress,
    provider: connection,
    profile: activeProfile.id,
    activeProfile,
    profiles: Object.values(PROFILES),
    network: netStatus,
    policy,
    hardware,
    hardwareInfo,
    airGapped: !!netStatus.locked || !!eff.airGapped,
    allowGoogle: eff.allowGoogle !== false && !policy.airGapped,
    allowCloudProviders: eff.allowCloudProviders !== false && !policy.airGapped,
    allowModelDownloads: eff.allowModelDownloads !== false && !policy.airGapped,
    allowUpdateChecks: eff.allowUpdateChecks === true && !policy.airGapped,
    allowLanHosts: !!eff.allowLanHosts && !policy.airGapped,
    barScale: barScale(),
    allowTaskbarOverlay: config.allowTaskbarOverlay !== false,
    dualMode: !!config.dualMode,
    showProcessHud: config.showProcessHud === true,
    voicePassphrase: config.voicePassphrase || "",
    macroRecording: macroRecorder.recording
      ? { name: macroRecorder.name, count: macroRecorder.listSteps().length }
      : null,
    configured: configured(),
    model: modelSettings(eff, providerEnv)[connection] || chosen,
    models: modelSettings(eff, providerEnv),
    locale,
    keyStoreAvailable: isKeyStoreReady(keyStore),
    credentials: credentials(config, providerEnv),
    customBaseUrl: config.customBaseUrl || "",
    // Who turns speech into text: this computer or the AI itself.
    hears: hearsDirectly() ? "ai" : "here",
    language: languageCode(config.language),
    languages: languageCatalog(),
    replyLanguage: config.replyLanguage || "nl",
    addressStyle: config.addressStyle || "informal",
    handsFree: config.handsFree !== false,
    autoSwitch: Boolean(config.autoSwitch),
    memorySync: memorySyncStatus(),
    preferences: config.preferences || "",
    slow: !!config.slow,
    reviewMode: reviewMode(),
    shareControls: config.shareControls === true,
    // Only these desktops can name their buttons.
    controlNames: !driver.hypr && !driver.gnome,
    pointerMode: pointerMode(config.pointerMode),
    speed: config.speed || "",
    shortcut,
    shortcutKeys: labels(shortcut),
    shortcutFixed: !!driver.gnome,
    show: config.show || "both",
    startAtLogin: loginStatus.enabled,
    startAtLoginAvailable: loginStatus.available,
    startAtLoginError: loginStatus.error,
    startedAtLogin,
    voice: config.voice !== false,
    autoListen: !!config.autoListen,
    speechOutput: config.speechOutput || "auto",
    elevenLabs: {
      saved: !!config.elevenLabsSecret,
      env: !!providerEnv.ELEVENLABS_API_KEY,
      voiceId: config.elevenLabsVoiceId || "",
      voiceName: config.elevenLabsVoiceName || "",
      model: config.elevenLabsModel || ELEVENLABS_DEFAULT_MODEL,
    },
    packagedVoice: !!whisper,
    onboarded: !!config.onboarded,
    setupStep: config.setupStep || "",
    platform: process.platform,
    hypr: !!driver.hypr,
    gnome: !!driver.gnome,
    permissions: permissionState(),
  };
}
function hearsDirectly() {
  const id = provider();
  return (
    isLive(id) ||
    (id === "openrouter" && !!config.routerAudio) ||
    (id === "chatgpt" && !config.localVoice)
  );
}
function refreshSettings() {
  if (waylandOnly) return;
  const data = settings();
  ui("prefs", data);
  setup?.send("prefs", data);
}
// Handlers answer only Loft's own bar and setup window, never a frame
// inside them.
const ours = (event) =>
  setup?.owns(event) ||
  (bar &&
    !bar.isDestroyed() &&
    event.sender === bar.webContents &&
    event.senderFrame === bar.webContents.mainFrame);
function handle(name, fn) {
  setupHandler(name, async (event, ...args) => {
    if (!ours(event)) throw Error("Unknown window.");
    const started = Date.now();
    ipcLog.debug("IPC invoke", { channel: name });
    try {
      const result = await fn(...args);
      ipcLog.debug("IPC ok", { channel: name, ms: Date.now() - started });
      return result;
    } catch (error) {
      ipcLog.error("IPC failed", {
        channel: name,
        ms: Date.now() - started,
        error: formatError(error),
      });
      throw error;
    }
  });
}
handle("set", change);
handle("account", (login) => account(login === true));
handle("checkUpdates", checkForUpdates);
handle("startAtLogin", (enabled) => {
  if (typeof enabled !== "boolean") throw Error("Choose on or off.");
  login.set(enabled);
  refreshSettings();
  return settings();
});
handle("openLink", (address) => {
  const url = URL.parse(address);
  if (url?.protocol !== "https:" || url.username || url.password)
    throw Error("Loft only opens secure web addresses.");
  return shell.openExternal(url.href);
});
handle("openSetup", (step) => setup.open(step));
handle("openLog", async () => {
  const logFile = path.join(app.getPath("userData"), "loft.log");
  fs.mkdirSync(path.dirname(logFile), { recursive: true });
  if (!fs.existsSync(logFile)) fs.writeFileSync(logFile, "", { mode: 0o600 });
  await shell.openPath(logFile);
  return logFile;
});
// Setup reports where it is. Once somebody reaches the practice, Loft is
// ready to use, so closing the window there doesn't start it over next time.
const onboard = (next) => ({
  ...next,
  onboarded: true,
  reviewMode: next.reviewMode || reviewMode(),
});
function remember(step) {
  const next = setOption(config, "setupStep", step);
  write(["practice", "ready"].includes(step) ? onboard(next) : next);
  presence?.refresh();
}
handle("setup", async (action, value) => {
  if (action === "begin") return setup.begin();
  if (action === "card") return setup.card;
  if (action === "helperKind") return setup.kind;
  if (action === "helper" && ["ctl", "scr"].includes(value))
    return setup.showHelper(value);
  if (action === "listen") {
    if (!whisperLanguage(config.language)) throw Error("Typing only.");
    await ready("whisper");
    // Loading takes a moment. Never listen once they've left that screen.
    if (setup.step !== "voice") return;
    setup.startTrial();
    bar.showInactive();
    return ui("listen");
  }
  if (action === "quiet") return setup.stopTrial();
  if (action === "showBar") return show();
  if (action === "demo") {
    const t0 = performance.now();
    const hit = shortcuts.match(
      locale === "nl" ? "scroll omlaag" : "scroll down",
      config.language,
    );
    mark({
      action: "label",
      x: 500,
      y: 120,
      text: tr("Loft is working"),
    });
    return {
      ok: Boolean(hit),
      ms: Math.max(1, Math.round(performance.now() - t0)),
    };
  }
  if (action === "finish") {
    const next = onboard(config);
    delete next.setupStep;
    write(next);
    setup.close();
    refreshSettings();
    // They’ve read enough for now. Mention update checks next time.
    updates.later = true;
    return show();
  }
});
// ChatGPT's own sign-in program. People who already have one keep it.
handle("connector", async () => {
  try {
    return void codex.command();
  } catch {
    let last = 0;
    await installConnector({
      progress: (done, total) => {
        if (done < total && Date.now() - last < 150) return;
        last = Date.now();
        setup.send("connector", { done, total });
      },
    }).catch((error) => {
      throw Error(
        {
          space: "There isn’t enough free space for the ChatGPT connector.",
          changed:
            "The ChatGPT connector didn’t arrive intact, so Loft threw it away. Try again.",
        }[error.kind] ||
          "The ChatGPT connector couldn’t be downloaded. Check your internet connection.",
      );
    });
  }
});
handle("onDevice", (action) => {
  if (action === "download") onDevice.download();
  else if (action === "cancel") onDevice.cancel();
  return onDevice.state();
});
handle("shortcut", async (action, value) => {
  if (action === "record") hotkey.pause();
  else if (action === "cancel") hotkey.resume();
  else if (action === "change") {
    const result = await hotkey.change(value);
    if (result.value) {
      shortcut = result.value;
      write({ ...config, shortcut });
      refreshSettings();
    }
    return result.error ? { ...result, keys: labels(value) } : result;
  }
});
// Connect only after the service accepted the key. Until then, the AI that
// worked before stays in place.
handle("connect", async (choice) => {
  await refreshEncryptionAvailable();
  const { connection, model, key = "", address } = choice || {};
  if (typeof key !== "string" || typeof model !== "string")
    throw Error("Choose a model first.");
  const same = connection === provider() && config.provider;
  const prefs = {
    ...config,
    provider: connection,
    model,
    key:
      ["google", "gemini"].includes(connection) &&
      providerEnv.GEMINI_API_KEY &&
      key.trim() === providerEnv.GEMINI_API_KEY
        ? ""
        : key.trim(),
    baseUrl: address ?? config.customBaseUrl,
    preferences: config.preferences || "",
    reviewMode: reviewMode(),
    // A new AI never inherits permission to listen or to read names.
    autoListen: same ? config.autoListen : false,
    shareControls: same ? config.shareControls : false,
  };
  // Check the form first, so a key is only ever sent to its own service.
  const next = saveConfig(config, prefs, keyStore, providerEnv);
  const secret = readKey(connection, next, keyStore, providerEnv);
  const scope = ["google", "gemini"].includes(connection)
    ? "google"
    : connection === "custom"
      ? "lan"
      : "cloud";
  if (slots[connection] && connection !== "custom" && (prefs.key || !same)) {
    syncGate();
    const prevGateConfig = networkGate.config;
    networkGate.update({ ...next, provider: connection }, policy);
    try {
      await checkKey(connection, model, secret, gatedFetch(scope)).catch(
        async (error) => {
          if (
            ["google", "gemini"].includes(connection) &&
            /can’t use that model/i.test(error?.message || "")
          ) {
            const fallback = await pickGoogleModel(
              secret,
              {
                id:
                  connection === "gemini"
                    ? "google-ultra-live"
                    : "google-ultra-auto",
                live: connection === "gemini",
                provider: connection,
                model,
              },
              gatedFetch("google"),
            ).catch(() => null);
            if (fallback) {
              next.models = { ...(next.models || {}), [connection]: fallback };
              return;
            }
          }
          throw error.text ? Error(tr(error.text, error.values)) : error;
        },
      );
    } finally {
      networkGate.update(prevGateConfig, policy);
    }
  }
  // Speech stays here whenever Loft brings its own speech server.
  next.routerAudio =
    connection === "openrouter" &&
    !whisper &&
    !!routerList?.find((m) => m.id === model)?.audio;
  next.onboarded = !!config.onboarded;
  next.profile = activeProfileFromConfig(next).id;
  const before = reviewMode();
  write(next);
  chosen = "";
  stop();
  refreshSettings();
  // “Never ask” was a choice for the AI they had. Say that it ended.
  if (next.reviewMode !== before)
    end("notice", {
      title: tr("Loft asks again"),
      text: tr(
        "You switched AI, so it checks with you before anything that matters.",
      ),
      left: { label: tr("Change"), act: "settings", page: "ask" },
      right: { label: tr("OK"), act: "dismiss" },
    });
  return settings();
});
function switchProfile(id, extra = {}) {
  const prof = getProfile(id);
  if (!prof) throw Error("Unknown profile.");
  if ((policy.airGapped || config.airGapped) && !prof.local)
    throw Error("Air-gapped lock allows only local profiles.");
  if (prof.scope === "google" && policy.allowGoogle === false)
    throw Error("Google access is disabled by policy.");
  if (prof.scope === "cloud" && policy.allowCloudProviders === false)
    throw Error("External cloud providers are disabled by policy.");
  const next = {
    ...config,
    ...extra,
    profile: prof.id,
    provider: prof.provider,
    models: {
      ...(config.models || {}),
      ...(prof.model ? { [prof.provider]: prof.model } : {}),
    },
    ...(prof.scope === "google" ? { allowGoogle: true } : {}),
    ...(prof.scope === "cloud" ? { allowCloudProviders: true } : {}),
  };
  write(next);
  chosen = "";
  stop();
  refreshSettings();
  return settings();
}
handle("profiles", () => ({
  active: activeProfileFromConfig(effectiveConfig()),
  list: Object.values(PROFILES),
  network: networkStatus(effectiveConfig(), policy),
  policy,
}));
handle("switchProfile", (id) => switchProfile(id));
handle("hardware", () => ({ info: hardwareInfo, profile: hardware }));
handle("discoverLocal", async () => {
  const [ollama, studio, speech] = await Promise.all([
    discover("ollama", fetch, false),
    discover("studio", fetch, false),
    ready("whisper", fetch).then(
      () => true,
      () => false,
    ),
  ]);
  return { ollama, studio, speech, hardware };
});
async function pickGoogleModel(secret, prof, request) {
  const res = await request(
    "https://generativelanguage.googleapis.com/v1beta/models",
    {
      headers: { "x-goog-api-key": secret },
      redirect: "error",
      signal: AbortSignal.timeout(10000),
    },
  );
  if (!res.ok) return null;
  const data = await res.json().catch(() => null);
  const models = Array.isArray(data?.models) ? data.models : [];
  const ids = models
    .filter(
      (m) =>
        typeof m?.name === "string" &&
        Array.isArray(m.supportedGenerationMethods) &&
        (prof.live
          ? m.supportedGenerationMethods.includes("bidiGenerateContent")
          : m.supportedGenerationMethods.includes("generateContent")),
    )
    .map((m) => m.name.replace(/^models\//, ""))
    .filter(
      (id) =>
        /^gemini-/i.test(id) &&
        !/embedding|tts|imagen|aqa|robotics|computer-use/i.test(id),
    );
  if (!ids.length) return null;
  if (prof.live) return ids.find((id) => /live/i.test(id)) || ids[0];
  if (prof.id === "google-ultra-deep")
    return (
      ids.find((id) => /carbon|pro/i.test(id)) ||
      ids.find((id) => /flash|neon/i.test(id)) ||
      ids[0]
    );
  return (
    ids.find((id) => /neon|flash/i.test(id)) ||
    ids.find((id) => /pro|carbon/i.test(id)) ||
    ids[0]
  );
}
async function verifyGoogleKey(secret, prof) {
  let verifiedModel = prof.model;
  networkGate.update(
    applyPolicyToConfig({ ...config, allowGoogle: true }, policy),
    policy,
  );
  try {
    await checkKey(
      prof.provider,
      prof.model,
      secret,
      gatedFetch("google"),
    ).catch(async (error) => {
      if (/can’t use that model/i.test(error?.message || "")) {
        const fallback = await pickGoogleModel(
          secret,
          prof,
          gatedFetch("google"),
        ).catch(() => null);
        if (fallback) {
          verifiedModel = fallback;
          return;
        }
      }
      throw error.text ? Error(tr(error.text, error.values)) : error;
    });
  } finally {
    syncGate();
  }
  return verifiedModel;
}
handle(
  "verifyKey",
  async ({ profileId = "google-ultra-auto", key = "" } = {}) => {
    await refreshEncryptionAvailable();
    const cleanKey = typeof key === "string" ? key.trim() : "";
    const prof = getProfile(profileId) || PROFILES["google-ultra-auto"];
    const keyStoreAvailable = isKeyStoreReady(keyStore);
    if (!cleanKey) return { ok: false, error: "", keyStoreAvailable };
    if (policy.airGapped || config.airGapped || policy.allowGoogle === false) {
      return {
        ok: false,
        error: tr(
          "Google access is disabled. Enable it in Settings → Privacy.",
        ),
        keyStoreAvailable,
      };
    }
    if (!/^(?:AIza|AQ\.)/.test(cleanKey)) {
      return {
        ok: false,
        error: tr("Use a Gemini API key from Google AI Studio."),
        keyStoreAvailable,
      };
    }
    try {
      const model = await verifyGoogleKey(cleanKey, prof);
      return { ok: true, model, keyStoreAvailable };
    } catch (error) {
      return {
        ok: false,
        error: error?.message || tr("That didn’t work"),
        keyStoreAvailable,
      };
    }
  },
);
handle("selfTest", async () => {
  await refreshEncryptionAvailable();
  const id = provider();
  const currentSettings = settings();
  return runSelfTest({
    configured: configured(),
    voice: config.voice !== false,
    hearsDirectly: hearsDirectly(),
    liveLabel: tr("{service} · {model}", {
      service: serviceName(id),
      model: activeModel(),
    }),
    shortcutKeys: currentSettings.shortcutKeys,
    tr,
    checkAi: async () => {
      if (id === "google" || id === "gemini") {
        const secret = readKey(id, config, keyStore, providerEnv);
        if (!secret)
          throw Error(tr("Add a Google Gemini API key in Settings."));
        if (id === "google") {
          const prof =
            getProfile(config.profile) || PROFILES["google-ultra-auto"];
          const verified = await verifyGoogleKey(secret, prof);
          return {
            model: verified,
            label: serviceName(id) + " · " + verified,
          };
        }
        await checkKey("gemini", activeModel(), secret, gatedFetch("google"));
        return {
          model: activeModel(),
          label: serviceName(id) + " · " + activeModel(),
        };
      }
      if (id === "ollama") {
        const info = await discover("ollama", fetch, false);
        const picked = config.models?.ollama || info.models?.[0];
        if (!picked)
          throw Error(
            info.error || tr("Install a local vision model in Ollama."),
          );
        return { model: picked, label: "Ollama · " + picked };
      }
      if (id === "here") {
        const st = onDevice?.state();
        if (st?.state !== "ready")
          throw Error(tr("Local model is not downloaded yet."));
        return {
          model: "Qwen3-VL 2B",
          label: tr("On this computer") + " · Qwen3-VL 2B",
        };
      }
      if (id === "studio" || id === "minicpm") {
        const info = await discover(id, fetch, false);
        if (info.error) throw Error(info.error);
        return { label: serviceName(id) };
      }
      if (id === "chatgpt") {
        const list = await account(false);
        return {
          label:
            "ChatGPT · " + (activeModel() || list?.[0]?.id || tr("Signed in")),
        };
      }
      if (id === "custom") {
        const secret = readKey("custom", config, keyStore, providerEnv);
        await checkKey(
          "custom",
          activeModel(),
          secret,
          gatedFetch("lan"),
          config.customBaseUrl,
        );
        return { label: config.customBaseUrl || "LAN Server" };
      }
      const secret = readKey(id, config, safeStorage, providerEnv);
      if (!secret) throw Error(tr("Enter your API key."));
      await checkKey(id, activeModel(), secret, gatedFetch("cloud"));
      return {
        model: activeModel(),
        label: serviceName(id) + " · " + activeModel(),
      };
    },
    checkWhisper: async () => {
      const url = (await ready("whisper", fetch)) || endpoint("whisper");
      let port = "";
      try {
        port = new URL(url).port || "";
      } catch {}
      return { url, port };
    },
    checkDesktop: async () => {
      const hit = shortcuts.match(
        locale === "nl" ? "scroll omlaag" : "scroll down",
        config.language,
      );
      const perms = permissionState();
      const count = screen.getAllDisplays().length;
      const screenOk =
        perms.screen === "ready" ||
        (process.platform === "win32" && perms.screen === "test" && count > 0);
      if (!mac && perms.input === "ready" && screenOk && hit) {
        return {
          status: "ok",
          detail: tr("{count} display(s) · instant commands ready", { count }),
          badge: tr("Ready"),
        };
      }
      if (perms.input !== "ready" || !screenOk) {
        return {
          status: "warn",
          detail:
            perms.input === "help" && perms.detail
              ? tr(perms.detail)
              : tr("Turn on screen or input access"),
          badge: tr("Action needed"),
          action: "access",
        };
      }
      return {
        status: hit ? "ok" : "warn",
        detail: tr("{count} display(s) · instant commands ready", { count }),
        badge: tr("Ready"),
      };
    },
  });
});
handle("applyProfile", async (payload = {}) => {
  await refreshEncryptionAvailable();
  const {
    profileId = "google-ultra-auto",
    key = "",
    address = "",
    language: lang,
    voice: voiceOn,
    airGapped,
    allowUpdateChecks,
    saveToLocalEnv = false,
    finishSetup = true,
  } = payload;
  const prof = getProfile(profileId) || PROFILES["google-ultra-auto"];
  const next = {
    ...config,
    ...(lang ? { language: languageCode(lang) } : {}),
    ...(typeof voiceOn === "boolean" ? { voice: voiceOn } : {}),
    ...(typeof airGapped === "boolean" && !policy.locked ? { airGapped } : {}),
    ...(typeof allowUpdateChecks === "boolean" && !policy.locked
      ? { allowUpdateChecks, automaticUpdates: allowUpdateChecks }
      : {}),
  };
  let confirmedModel = prof.model || "";
  if (prof.local || next.airGapped) {
    next.profile = "local-private";
    next.provider = prof.provider === "here" ? "here" : "ollama";
    if (payload.model)
      next.models = { ...(next.models || {}), [next.provider]: payload.model };
    confirmedModel = next.models?.[next.provider] || "100% Local";
  } else if (prof.provider === "custom") {
    const saved = saveConfig(
      next,
      {
        ...next,
        provider: "custom",
        model: payload.model || next.model || "",
        key: typeof key === "string" ? key.trim() : "",
        baseUrl: address || next.customBaseUrl || "",
        preferences: next.preferences || "",
        reviewMode: reviewMode(),
      },
      keyStore,
      providerEnv,
    );
    Object.assign(next, saved, { profile: "lan-server", allowLanHosts: true });
    confirmedModel = next.models?.custom || "LAN Server";
  } else if (typeof key === "string" && key.trim()) {
    const cleanKey = key.trim();
    if (
      prof.scope === "google" &&
      saveToLocalEnv === true &&
      !isKeyStoreReady(keyStore)
    ) {
      if (!/^(?:AIza|AQ\.)/.test(cleanKey))
        throw Error(tr("Use a Gemini API key from Google AI Studio."));
      const verifiedModel = await verifyGoogleKey(cleanKey, prof);
      saveDotEnvKey(
        path.join(app.getPath("userData"), ".env"),
        "GEMINI_API_KEY",
        cleanKey,
      );
      providerEnv.GEMINI_API_KEY = cleanKey;
      next.provider = prof.provider;
      next.profile = prof.id;
      next.allowGoogle = true;
      next.reviewMode = next.reviewMode || reviewMode();
      next.models = {
        ...(next.models || {}),
        [prof.provider]: verifiedModel,
      };
      confirmedModel = verifiedModel;
    } else {
      const saved = saveConfig(
        next,
        {
          ...next,
          provider: prof.provider,
          model: prof.model,
          key: cleanKey,
          preferences: next.preferences || "",
          reviewMode: reviewMode(),
        },
        keyStore,
        providerEnv,
      );
      Object.assign(next, saved, {
        profile: prof.id,
        ...(prof.scope === "google"
          ? { allowGoogle: true }
          : { allowCloudProviders: true }),
      });
      const secret = readKey(prof.provider, next, keyStore, providerEnv);
      if (prof.scope === "google") {
        const verifiedModel = await verifyGoogleKey(secret, prof);
        next.models = {
          ...(next.models || {}),
          [prof.provider]: verifiedModel,
        };
        confirmedModel = verifiedModel;
      } else {
        networkGate.update(applyPolicyToConfig(next, policy), policy);
        try {
          await checkKey(
            prof.provider,
            prof.model,
            secret,
            gatedFetch("cloud"),
          ).catch((error) => {
            throw error.text ? Error(tr(error.text, error.values)) : error;
          });
        } finally {
          syncGate();
        }
      }
    }
  } else {
    next.profile = prof.id;
    next.provider = prof.provider;
    if (prof.model)
      next.models = { ...(next.models || {}), [prof.provider]: prof.model };
    if (prof.scope === "google") next.allowGoogle = true;
  }
  if (finishSetup) {
    next.onboarded = true;
    delete next.setupStep;
    updates.later = true;
  }
  write(next);
  if (next.language) locale = language(next.language);
  if (finishSetup && setup?.active) setup.close();
  refreshSettings();
  if (finishSetup) {
    await show();
    if (confirmedModel)
      finish(tr("Connected · {model}", { model: confirmedModel }), "done");
  }
  return settings();
});
handle("suggestions", (rawQuery = "") => {
  const q = typeof rawQuery === "string" ? rawQuery.trim().toLowerCase() : "";
  const isNl = locale === "nl";
  const items = [];
  const quick = [
    {
      id: "t0-gemini",
      title: isNl
        ? "Open Gemini (Deep Research)"
        : "Open Gemini (Deep Research)",
      command: "open gemini",
      category: "Google Ultra",
      latency: "<20 ms",
    },
    {
      id: "t0-notebooklm",
      title: "Open NotebookLM",
      command: "open notebooklm",
      category: "Google Ultra",
      latency: "<20 ms",
    },
    {
      id: "t0-aistudio",
      title: "Open Google AI Studio",
      command: "open ai studio",
      category: "Google Ultra",
      latency: "<20 ms",
    },
    {
      id: "t0-flow",
      title: "Open Google Flow",
      command: "open google flow",
      category: "Google Ultra",
      latency: "<20 ms",
    },
    {
      id: "t0-colab",
      title: "Open Google Colab",
      command: "open colab",
      category: "Google Ultra",
      latency: "<20 ms",
    },
    {
      id: "t0-scroll-down",
      title: isNl ? "Scroll omlaag" : "Scroll down",
      command: isNl ? "scroll omlaag" : "scroll down",
      category: isNl ? "Snel" : "Instant",
      latency: "<20 ms",
    },
    {
      id: "t0-snap-left",
      title: isNl ? "Venster links" : "Snap window left",
      command: isNl ? "venster links" : "snap left",
      category: isNl ? "Venster" : "Window",
      latency: "<20 ms",
    },
    {
      id: "t0-snap-right",
      title: isNl ? "Venster rechts" : "Snap window right",
      command: isNl ? "venster rechts" : "snap right",
      category: isNl ? "Venster" : "Window",
      latency: "<20 ms",
    },
    {
      id: "ctx-summarize",
      title: isNl ? "Vat actief venster samen" : "Summarize active window",
      command: isNl
        ? "Vat het actieve venster kort samen"
        : "Summarize the active window",
      category: isNl ? "Context" : "Context",
      latency: "AI",
    },
  ];
  for (const item of quick) items.push(item);
  try {
    for (const entry of listWorkflowEntries(app.getPath("userData"))) {
      items.push({
        id: "macro-" + entry.name,
        title: (isNl ? "Macro: " : "Macro: ") + entry.name,
        command: (isNl ? "start macro " : "run macro ") + entry.name,
        category: "Macro",
        latency: "UIA",
      });
    }
  } catch {}
  for (const cmd of recentCommands.slice(0, 5)) {
    items.push({
      id: "recent-" + cmd,
      title: cmd,
      command: cmd,
      category: isNl ? "Recent" : "Recent",
      latency: "",
    });
  }
  const active = activeProfileFromConfig(effectiveConfig());
  for (const prof of Object.values(PROFILES).slice(0, 6)) {
    if (prof.id === active.id) continue;
    items.push({
      id: "prof-" + prof.id,
      title: (isNl ? "Schakel naar " : "Switch to ") + prof.name,
      command: "__profile__:" + prof.id,
      category: isNl ? "Profiel" : "Profile",
      latency: prof.local ? "Local" : "Ultra",
    });
  }
  const filtered = q
    ? items.filter(
        (i) =>
          i.title.toLowerCase().includes(q) ||
          i.command.toLowerCase().includes(q) ||
          i.category.toLowerCase().includes(q),
      )
    : items;
  return filtered.slice(0, 6);
});
handle("auditLog", (limit = 50) => (auditLog ? auditLog.recent(limit) : []));
handle("elevenLabs", async (action, payload = {}) => {
  await refreshEncryptionAvailable();
  if (action === "saveKey") {
    const key = typeof payload?.key === "string" ? payload.key.trim() : "";
    if (!key) throw Error(tr("Enter your API key."));
    const voices = await listElevenLabsVoices(key, gatedFetch("cloud"));
    const next = saveElevenLabsKey(config, key, keyStore, providerEnv);
    if (!next.elevenLabsVoiceId && voices[0]) {
      next.elevenLabsVoiceId = voices[0].id;
      next.elevenLabsVoiceName = voices[0].name;
    }
    next.speechOutput = "elevenlabs";
    write(next);
    refreshSettings();
    return { settings: settings(), voices };
  }
  if (action === "removeKey") {
    stopSpeech();
    const next = saveElevenLabsKey(config, "", keyStore, providerEnv);
    if (!providerEnv.ELEVENLABS_API_KEY) {
      delete next.elevenLabsVoiceId;
      delete next.elevenLabsVoiceName;
      if (next.speechOutput === "elevenlabs") next.speechOutput = "auto";
    }
    write(next);
    refreshSettings();
    return { settings: settings() };
  }
  if (action === "voices") {
    const key = readElevenLabsKey(config, keyStore, providerEnv);
    if (!key) throw Error(tr("Add your ElevenLabs API key first."));
    const voices = await listElevenLabsVoices(key, gatedFetch("cloud"));
    return { voices };
  }
  if (action === "test") {
    const key = readElevenLabsKey(config, keyStore, providerEnv);
    if (!key) throw Error(tr("Add your ElevenLabs API key first."));
    const voiceId =
      typeof payload?.voiceId === "string" && payload.voiceId
        ? payload.voiceId
        : config.elevenLabsVoiceId;
    const model =
      typeof payload?.model === "string" &&
      ELEVENLABS_ALLOWED_MODELS.includes(payload.model)
        ? payload.model
        : config.elevenLabsModel || ELEVENLABS_DEFAULT_MODEL;
    stopSpeech();
    const { data, mime, ms } = await synthesizeElevenLabs(
      {
        apiKey: key,
        voiceId,
        model,
        text:
          locale === "nl"
            ? "Hallo, je hoort nu je ElevenLabs-stem in Loft."
            : "Hello, your ElevenLabs voice is working in Loft.",
      },
      gatedFetch("cloud"),
    );
    ui("speakAudio", { data, mime });
    return { ok: true, ms };
  }
  throw Error("Unsupported ElevenLabs action.");
});
handle("auditExport", () =>
  auditLog
    ? { csv: auditLog.exportCsv(500), count: auditLog.recent(500).length }
    : { csv: "", count: 0 },
);
handle("macro", (action, payload = {}) => {
  const dir = app.getPath("userData");
  if (action === "list") return listWorkflowEntries(dir);
  if (action === "start") {
    const name = macroRecorder.start(payload.name || "nieuwe-macro");
    refreshSettings();
    return { recording: true, name, steps: [] };
  }
  if (action === "record") {
    const step = macroRecorder.recordStep(payload.step);
    refreshSettings();
    return {
      recording: true,
      name: macroRecorder.name,
      step,
      steps: macroRecorder.listSteps(),
    };
  }
  if (action === "remove") {
    macroRecorder.removeStep(payload.index);
    refreshSettings();
    return {
      recording: true,
      name: macroRecorder.name,
      steps: macroRecorder.listSteps(),
    };
  }
  if (action === "stop") {
    const { name, lines } = macroRecorder.stop();
    if (payload.save !== false && lines.length) {
      saveWorkflowSteps(dir, name, lines, { overwrite: true });
    }
    refreshSettings();
    return { recording: false, name, lines };
  }
  throw Error("Unsupported macro action.");
});
handle("forgetKey", () => {
  const slot = slots[provider()];
  if (!slot) return settings();
  const next = { ...config, autoListen: false };
  delete next[slot];
  write(next);
  stop();
  refreshSettings();
  return settings();
});
async function listScopeTargets() {
  const prim = primary();
  const displays = allDisplays();
  const displayList = displays.map((d, i) => ({
    id: String(d.id),
    shortLabel: `M${i + 1}`,
    label: `M${i + 1}${d.id === prim.id ? " · " + tr("Primary") : ""}`,
    bounds: d.bounds,
    primary: d.id === prim.id,
  }));
  const displayMap = computeDisplayMap(displays, prim.id);
  const sources =
    typeof desktopCapturer?.getSources === "function"
      ? await Promise.race([
          desktopCapturer
            .getSources({
              types: ["window"],
              thumbnailSize: { width: 160, height: 96 },
              fetchWindowIcons: false,
            })
            .catch(() => []),
          delay(700).then(() => []),
        ])
      : [];
  const thumbByHwnd = new Map();
  for (const s of sources) {
    const hwnd = /^window:(\d+):/.exec(String(s.id || ""))?.[1];
    if (!hwnd || !s.thumbnail || s.thumbnail.isEmpty?.()) continue;
    thumbByHwnd.set(hwnd, s.thumbnail.toDataURL());
  }
  let rawWindows = driver.listWindows?.() || [];
  if (!rawWindows.length && sources.length) {
    rawWindows = sources
      .filter((s) => s.name && s.name !== "Loft" && !/^screen:/i.test(s.id))
      .slice(0, 20)
      .map((s) => ({
        hwnd: /^window:(\d+):/.exec(String(s.id || ""))?.[1] || s.id,
        pid: 0,
        processName: "",
        title: s.name,
        rect: null,
      }));
  }
  const tabs = [];
  const windows = [];
  for (const w of rawWindows) {
    if (!w?.title || w.title === "Loft") continue;
    const dipRect =
      w.rect && process.platform === "win32" && screen?.screenToDipRect
        ? screen.screenToDipRect(null, w.rect)
        : w.rect;
    const disp =
      dipRect && screen?.getDisplayMatching
        ? screen.getDisplayMatching(dipRect)
        : prim;
    const thumbnail = thumbByHwnd.get(String(w.hwnd)) || "";
    if (isBrowserWindow(w)) {
      const tabTitle = extractTabCore(w.title) || w.title;
      tabs.push({
        hwnd: String(w.hwnd),
        pid: w.pid || 0,
        processName: w.processName || "",
        browserName: browserNameFrom(w),
        title: w.title,
        tabTitle,
        displayId: String(disp.id),
        thumbnail,
      });
    } else {
      const label = friendlyWindowLabel(w) || w.processName || w.title;
      windows.push({
        hwnd: String(w.hwnd),
        pid: w.pid || 0,
        processName: w.processName || "",
        label,
        title: w.title,
        displayId: String(disp.id),
        thumbnail,
      });
    }
  }
  return {
    scope: activeScope,
    dualMode: !!config.dualMode,
    lastWindow: lastExternalWindow
      ? {
          hwnd: lastExternalWindow.hwnd,
          processName: lastExternalWindow.processName,
          label: friendlyWindowLabel(lastExternalWindow),
          title: lastExternalWindow.title,
        }
      : null,
    displays: displayList,
    displayMap,
    tabs,
    windows,
  };
}
handle("scope", async (action, payload = {}) => {
  if (action === "get") {
    return {
      scope: activeScope,
      dualMode: !!config.dualMode,
    };
  }
  if (action === "listDisplays" || action === "listTargets") {
    return listScopeTargets();
  }
  if (action === "bindDesktop") return applyScope({ kind: "desktop" });
  if (action === "bindDisplay") {
    const displays = allDisplays();
    const index = displays.findIndex(
      (d) => String(d.id) === String(payload?.displayId),
    );
    const chosen = index >= 0 ? displays[index] : targetDisplay();
    const label = `M${index >= 0 ? index + 1 : 1}`;
    return applyScope({
      kind: "display",
      displayId: String(chosen.id),
      displayLabel: label,
    });
  }
  if (action === "bindWindowById" || action === "bindTabById") {
    const kind = action === "bindTabById" ? "tab" : "window";
    const info = payload?.hwnd ? driver.windowInfo?.(payload.hwnd) : null;
    const title = info?.title || String(payload?.title || "").trim();
    const processName =
      info?.processName || String(payload?.processName || "").trim();
    if (!title && !processName)
      throw Error(tr("Click the target window first, then bind."));
    const dipRect =
      info?.rect && process.platform === "win32" && screen?.screenToDipRect
        ? screen.screenToDipRect(null, info.rect)
        : info?.rect;
    const disp =
      dipRect && screen?.getDisplayMatching
        ? screen.getDisplayMatching(dipRect)
        : displayById(payload?.displayId) || targetDisplay();
    return applyScope({
      kind,
      hwnd: info?.hwnd || String(payload?.hwnd || ""),
      pid: info?.pid || Number(payload?.pid) || 0,
      processName,
      title,
      tabTitle:
        kind === "tab"
          ? extractTabCore(title) || String(payload?.tabTitle || title)
          : undefined,
      displayId: String(disp.id),
    });
  }
  if (action === "bindActiveWindow" || action === "bindActiveTab") {
    const info = lastExternalWindow || driver.activeWindowInfo?.();
    if (!info || info.pid === process.pid)
      throw Error(tr("Click the target window first, then bind."));
    const disp =
      info.rect && screen?.getDisplayMatching
        ? screen.getDisplayMatching(
            process.platform === "win32" && screen.screenToDipRect
              ? screen.screenToDipRect(null, info.rect)
              : info.rect,
          )
        : targetDisplay();
    return applyScope({
      kind: action === "bindActiveTab" ? "tab" : "window",
      hwnd: info.hwnd,
      pid: info.pid,
      processName: info.processName,
      title: info.title,
      displayId: String(disp.id),
    });
  }
  if (action === "setDualMode") {
    change("dualMode", Boolean(payload?.enabled));
    return {
      scope: activeScope,
      dualMode: !!config.dualMode,
    };
  }
  throw Error("Unsupported scope action.");
});
handle("control", async (action) => {
  if (action === "privacyPause") {
    enterPrivacyPause();
    return {
      ...sessionControl.snapshot({
        dualMode: !!config.dualMode,
        scope: activeScope,
        tr,
      }),
      privacyPaused: privacyPause.active,
    };
  }
  if (action === "privacyResume") {
    resumePrivacyPause();
    return {
      ...sessionControl.snapshot({
        dualMode: !!config.dualMode,
        scope: activeScope,
        tr,
      }),
      privacyPaused: privacyPause.active,
    };
  }
  if (action === "takeover") {
    await handleSessionCommand({ type: "takeover" });
    return {
      ...sessionControl.snapshot({
        dualMode: !!config.dualMode,
        scope: activeScope,
        tr,
      }),
      privacyPaused: privacyPause.active,
    };
  }
  if (action === "handback") {
    if (privacyPause.active) {
      resumePrivacyPause();
    } else {
      await handleSessionCommand({ type: "handback" });
    }
    return {
      ...sessionControl.snapshot({
        dualMode: !!config.dualMode,
        scope: activeScope,
        tr,
      }),
      privacyPaused: privacyPause.active,
    };
  }
  if (action === "status") {
    syncOwnerState();
    return {
      ...sessionControl.snapshot({
        dualMode: !!config.dualMode,
        scope: activeScope,
        tr,
      }),
      privacyPaused: privacyPause.active,
    };
  }
  throw Error("Unsupported control action.");
});
function addressScope(address) {
  const u = URL.parse(String(address || ""));
  if (!u || !u.hostname) return "cloud";
  if (isLoopbackHost(u.hostname)) return "loopback";
  if (isLanHost(u.hostname)) return "lan";
  return "cloud";
}
handle("inspectServer", (address, key, name) => {
  const scope = addressScope(address);
  return inspectServer(
    address,
    typeof key === "string" && key ? key.trim() : readSavedServerKey(address),
    gatedFetch(scope),
    name,
  ).catch((error) => {
    throw error.text ? Error(tr(error.text, error.values)) : error;
  });
});
function isLoopbackOrLocalUrl(address) {
  const u = URL.parse(String(address || ""));
  return u ? isLoopbackHost(u.hostname) : false;
}
// A saved key belongs to one address and is never sent to another.
function readSavedServerKey(address) {
  const next = { ...config, customBaseUrl: normalizeBaseUrl(address) };
  return readKey("custom", next, keyStore, providerEnv) || "";
}
let routerList;
// Everything the current service offers, for people who want another model.
handle("models", async () => {
  const id = provider();
  const list = {
    openrouter: async () => (routerList = await catalog(gatedFetch("cloud"))),
    trustedrouter: trustedRouterModels,
    vercel: gatewayModels,
    deepseek: async () =>
      deepseekModels(
        readKey("deepseek", config, keyStore, providerEnv),
        gatedFetch("cloud"),
      ),
    chatgpt: () => account(false),
    ollama: async () =>
      (await discover("ollama", fetch, false)).models.map((id) => ({ id })),
    custom: async () =>
      (
        await inspectServer(
          config.customBaseUrl,
          readSavedServerKey(config.customBaseUrl),
          gatedFetch(addressScope(config.customBaseUrl)),
        )
      ).models.filter((m) => m.sees !== false),
  }[id];
  return list ? (await list()).map((m) => ({ id: m.id })) : [];
});
const openMicrophone = () =>
  shell.openExternal(
    "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone",
  );
const oldAccess =
  mac && app.isPackaged
    ? new OldAccess(path.join(process.resourcesPath, "../Info.plist"))
    : null;
handle("permissions", async (action) => {
  // Only for something that's off, and only after a press on its button.
  const off = { input: "allow", screen: "allow", mic: "settings" }[action];
  const cleared =
    off && oldAccess && permissionState()[action] === off
      ? await oldAccess.clear(action)
      : false;
  if (action === "input" && mac) {
    systemPreferences.isTrustedAccessibilityClient(true);
    if (!systemPreferences.isTrustedAccessibilityClient(false))
      shell.openExternal(
        "x-apple.systempreferences:com.apple.preference.security?Privacy_Accessibility",
      );
  }
  if (action === "input" && driver.gnome) await testSharing();
  if (action === "screen" && mac)
    shell.openExternal(
      "x-apple.systempreferences:com.apple.preference.security?Privacy_ScreenCapture",
    );
  // Ask with the system's own prompt. A “no” comes back as the new state.
  if (action === "askMic" && mac)
    await requestMicrophone(systemPreferences, null).catch(() => {});
  if (action === "mic" && mac)
    // With the old entry gone, macOS can ask again in its own window.
    await requestMicrophone(
      systemPreferences,
      cleared && permissionState().mic === "allow" ? null : openMicrophone,
    ).catch(() => {});
  if (action === "mic" && process.platform === "win32")
    shell.openExternal("ms-settings:privacy-microphone");
  if (action === "help" && linux)
    shell.openExternal(
      "https://github.com/focusonyoursite/loft/blob/main/docs/linux.md",
    );
  return permissionState();
});
// One check for everything. The picture is measured here and then dropped.
handle("testAccess", async () => {
  if (driver.gnome) await testSharing();
  const frame = await media("frame");
  const image = nativeImage.createFromDataURL(frame);
  if (image.isEmpty()) throw Error("Loft couldn’t see the screen.");
  if (!busy && !voice) ui("release");
  const state = permissionState();
  if (config.voice !== false && !hearsDirectly() && !linux)
    await ready("whisper");
  refreshSettings();
  return state;
});
const layout = new BarBounds();
function position(size) {
  if (!bar || bar.isDestroyed?.()) return;
  const scale = barScale();
  const bounds = bar.getBounds();
  const scaled = size
    ? {
        width: Math.round(size.width * scale),
        height: Math.round(size.height * scale),
      }
    : undefined;
  const next = layout.fit(screen, bounds, scaled, barBoundsOptions());
  if (Object.keys(next).some((key) => next[key] !== bounds[key]))
    bar.setBounds(next);
  // macOS draws the shadow from the shape of the window's contents.
  if (mac) bar.invalidateShadow();
}
function applyBarScale(scale = barScale(), logical = lastLogicalBarSize) {
  if (!bar || bar.isDestroyed?.()) return;
  const clamped = clampScale(scale);
  if (typeof bar.webContents?.setZoomFactor === "function")
    bar.webContents.setZoomFactor(clamped);
  const scaled = logical
    ? {
        width: Math.round(logical.width * clamped),
        height: Math.round(logical.height * clamped),
      }
    : undefined;
  const bounds = bar.getBounds();
  const next = layout.fit(screen, bounds, scaled, {
    allowTaskbar: config.allowTaskbarOverlay !== false,
    scale: clamped,
  });
  if (Object.keys(next).some((key) => next[key] !== bounds[key]))
    bar.setBounds(next);
  if (mac) bar.invalidateShadow();
  emitTelemetry(clamped);
}
function syncOwnerState() {
  const rev = reviewing();
  const owner =
    !privacyPause.active && !paused && (busy || rev || voice)
      ? "system"
      : "user";
  const phase = rev
    ? "reviewing"
    : privacyPause.active || paused
      ? "paused"
      : busy
        ? "working"
        : voice
          ? "listening"
          : "idle";
  sessionControl.setState({ owner, phase });
}
function activeSttLabel() {
  if (waylandOnly || config.voice === false) return "";
  if (hearsDirectly()) return "Gemini Live";
  if (whisper || serviceManager) {
    const url = endpoint?.("whisper") || "";
    const port = url ? /:(\d+)/.exec(url)?.[1] : "";
    return port ? `Whisper :${port}` : "Whisper";
  }
  return "";
}
function activeTtsLabel() {
  const out = activeSpeechOutput();
  if (out === "elevenlabs") {
    const model = config.elevenLabsModel || ELEVENLABS_DEFAULT_MODEL;
    if (model === "eleven_v4_turbo") return "Eleven v4 Turbo";
    if (model === "eleven_v4") return "Eleven v4";
    return model;
  }
  if (out === "gemini") return "Gemini Live";
  return "";
}
function emitTelemetry(scaleOverride) {
  if (waylandOnly || !bar || bar.isDestroyed?.()) return;
  syncOwnerState();
  let stt = activeSttLabel();
  let tts = speakingTts ? activeTtsLabel() || "ElevenLabs" : activeTtsLabel();
  if (stt && tts && stt === tts) {
    stt = tr("Live audio (in/out)");
    tts = "";
  }
  const snap = {
    ...sessionControl.snapshot({
      dualMode: !!config.dualMode,
      scope: activeScope,
      ai: modelName(activeModel()) || serviceName(provider()),
      stt,
      tts,
      step: doingNow || "",
      scale: scaleOverride ?? barScale(),
      tr,
    }),
    privacyPaused: privacyPause.active,
    perf: live?.metricsSummary?.() || null,
  };
  ui("telemetry", snap);
}
function applyScope(nextScope) {
  const beforeDisplay = targetDisplay()?.id;
  activeScope = normalizeScope(nextScope);
  const afterDisplay = targetDisplay()?.id;
  if (beforeDisplay !== afterDisplay) {
    sharing.end();
    ui("displayChanged");
  }
  emitTelemetry();
  return { scope: activeScope, dualMode: !!config.dualMode };
}
function resetSupervisorSpeech() {
  supervisorSpeech?.reset?.();
  supervisorSpeech = null;
  supervisorMode = null;
}
function ensureSupervisorSpeech(mode) {
  if (
    privacyPause.active ||
    waylandOnly ||
    config.voice === false ||
    !whisperLanguage(config.language)
  )
    return null;
  supervisorMode = mode;
  if (supervisorSpeech) return supervisorSpeech;
  const language = languageCode(config.language);
  const speech = new Speech(
    () => {},
    async (audio) => {
      if (!voice || reviewing()) return;
      const text = await transcribe(
        audio,
        fetch,
        undefined,
        language,
        tr,
      ).catch(() => "");
      if (!text || !text.trim() || supervisorSpeech !== speech) return;
      const cmd = parseSessionCommand(text);
      if (cmd) {
        await handleSessionCommand(cmd);
        return;
      }
      if (
        supervisorMode === "supervisor" &&
        busy &&
        !paused &&
        text.trim().length >= 2
      ) {
        if (sessionControl.enqueueGuidance(text)) {
          turnLog.info("Supervisor guidance queued", {
            chars: text.trim().length,
          });
          emitTelemetry();
        }
      }
    },
    undefined,
    live?.rate || 24000,
  );
  supervisorSpeech = speech;
  return speech;
}
async function handleSessionCommand(cmd) {
  if (!cmd) return false;
  if (privacyPause.active) return false;
  if (cmd.type === "takeover") {
    stopSpeech();
    live?.interrupt?.();
    finish(tr("Paused. You took over."), "paused");
    return true;
  }
  if (cmd.type === "handback") {
    paused = false;
    emitTelemetry();
    if (voice) {
      await release().catch(() => {});
      if (
        process.platform === "win32" &&
        bar &&
        !bar.isDestroyed() &&
        bar.isVisible() &&
        bar.isFocused()
      ) {
        bar.hide();
        if (!bar.isDestroyed()) bar.showInactive();
      }
      ui("listening");
    } else {
      ui("listen");
    }
    return true;
  }
  if (cmd.type === "bindWindow" || cmd.type === "bindTab") {
    const info = lastExternalWindow || driver.activeWindowInfo?.();
    if (!info || info.pid === process.pid) {
      end("note", tr("Click the target window first, then bind."));
      return true;
    }
    const disp =
      info.rect && screen?.getDisplayMatching
        ? screen.getDisplayMatching(
            process.platform === "win32" && screen.screenToDipRect
              ? screen.screenToDipRect(null, info.rect)
              : info.rect,
          )
        : targetDisplay();
    applyScope({
      kind: cmd.type === "bindTab" ? "tab" : "window",
      hwnd: info.hwnd,
      pid: info.pid,
      processName: info.processName,
      title: info.title,
      displayId: String(disp.id),
    });
    end(
      "note",
      tr("Bound to {target}", {
        target: info.title || info.processName || tr("Window"),
      }),
    );
    return true;
  }
  if (cmd.type === "bindDisplay") {
    const displays = allDisplays();
    const pt = screen?.getCursorScreenPoint?.() || { x: 0, y: 0 };
    const chosen = screen?.getDisplayNearestPoint?.(pt) || targetDisplay();
    const idx = displays.findIndex((d) => String(d.id) === String(chosen.id));
    const label = `M${idx >= 0 ? idx + 1 : 1}`;
    applyScope({
      kind: "display",
      displayId: String(chosen.id),
      displayLabel: label,
    });
    end("note", tr("Bound to {target}", { target: label }));
    return true;
  }
  if (cmd.type === "unbindScope") {
    applyScope({ kind: "desktop" });
    end("note", tr("Scope reset to all screens"));
    return true;
  }
  if (cmd.type === "dualMode") {
    change("dualMode", Boolean(cmd.enabled));
    end("note", tr(cmd.enabled ? "Dual Mode on" : "Dual Mode off"));
    return true;
  }
  return false;
}
// The icon, the shortcut and a second launch all lead here.
function open() {
  if (waylandOnly || config.onboarded) return show();
  if (setup.active) return setup.returnToWindow();
  return setup.open(config.setupStep || "welcome");
}
// What the menu says. Trouble comes first, with the way to fix it.
function presenceState() {
  const state = {
    tr,
    keys: labels(shortcut),
    busy: busy || reviewing(),
    listening:
      waylandOnly || config.voice === false || privacyPause.active
        ? undefined
        : voice,
    privacyPaused: privacyPause.active,
    updates: !waylandOnly,
    settings: !waylandOnly,
    text: tr("Ready"),
  };
  if (waylandOnly) return state;
  const off = (text, label, id) =>
    Object.assign(state, { kind: "warn", text: tr(text), fix: { id, label } });
  const { mic, input, screen } = permissionState();
  if (reviewing())
    Object.assign(state, { kind: "warn", text: tr("Waiting for you") });
  else if (privacyPause.active)
    Object.assign(state, { kind: "warn", text: tr(PRIVACY_PAUSE_MESSAGE) });
  else if (busy)
    Object.assign(state, { kind: "busy", text: doingNow || tr("Working") });
  else if (voice) Object.assign(state, { kind: "busy", text: tr("Listening") });
  else if (!config.onboarded)
    off("Setup isn’t finished", tr("Finish setup"), "setup");
  else if (config.voice !== false && ["settings", "restricted"].includes(mic)) {
    off("Microphone is off", tr("Turn on microphone"), "mic");
    state.listening = undefined;
  } else if (mac && (input !== "ready" || screen !== "ready"))
    off("Some access is off", tr("Turn on access"), "access");
  return state;
}
function applyPresence() {
  presence.apply(config.show || "both");
}
function choose(id) {
  if (id === "stop") return stop();
  if (id === "privacyPause") return enterPrivacyPause();
  if (id === "resumePrivacy") return resumePrivacyPause();
  if (id === "quit") return quitLoft();
  if (id === "updates") return checkForUpdates();
  if (id === "setup") return open();
  if (id === "access") return setup.open("access");
  if (id === "mic") return openMicrophone();
  if (id === "show") return open();
  show();
  if (id === "listen" && !privacyPause.active) ui("listen");
  if (id === "settings") ui("open", "main");
}
async function show() {
  if (!bar || bar.isDestroyed()) return;
  if (visibility) visibility.parked = false;
  if (!bar.isFocused()) {
    if (waylandOnly) {
      if (busy) stop();
      const { signal } = guard;
      const target = await wayland.target(signal).catch((error) => ({ error }));
      if (signal.aborted || bar.isDestroyed()) return;
      previous = target;
    } else previous = driver.active?.();
  }
  bar.show();
  bar.focus();
  ui("focus");
  if (waylandOnly && previous?.error) problem(previous.error.message);
  tellAboutUpdates();
}
// The bar stays above other windows, so it would cover GNOME's dialog.
async function share() {
  if (!driver.gnome) return;
  const token = epoch;
  if (!driver.ready() && bar.isVisible()) {
    visibility.parked = true;
    bar.hide();
  }
  try {
    await driver.open();
  } finally {
    // After Stop, the bar may be hidden for the next request instead.
    if (token === epoch) visibility.restore();
  }
}
// Checking the permission isn't a reason to keep sharing.
async function testSharing() {
  const token = epoch;
  try {
    await share();
    await capture();
  } finally {
    if (token === epoch) {
      if (!busy && !voice) driver.close();
      show();
    }
  }
}
async function release() {
  await share();
  if (!bar || bar.isDestroyed()) return;
  if (!bar.isFocused()) {
    if (driver.gnome) await driver.release();
    return;
  }
  if (driver.hypr) {
    await driver.release();
    return;
  }
  if (linux) {
    bar.hide();
    bar.showInactive();
    if (driver.gnome) await driver.release();
    return;
  }
  bar.blur();
  if (previous) driver.focus?.(previous);
}
function watchEscape() {
  if (!globalShortcut.isRegistered("Escape"))
    globalShortcut.register("Escape", () => {
      const now = Date.now();
      if (now - escapeTime < 1000) {
        stop();
        bar.hide();
      } else {
        stop();
        watchEscape();
        clearTimeout(escapeTimer);
        escapeTimer = setTimeout(() => {
          if (!busy && !voice && !numbers.active)
            globalShortcut.unregister("Escape");
        }, 1050);
        end("note", tr("Stopped. Press Esc again to hide."));
      }
      escapeTime = now;
    });
}
function clearOverlay() {
  clearTimeout(clearMarks);
  if (overlay && !overlay.isDestroyed()) {
    overlay.hide();
    overlay.webContents.send("clear");
  }
}
const sharing = createShare(async () => {
  const selected = driver.gnome && driver.portal.bounds;
  if (driver.gnome && !selected) return null;
  const sources = await desktopCapturer.getSources({
    types: ["screen"],
    thumbnailSize: { width: 0, height: 0 },
  });
  if (!driver.gnome)
    return primarySource(sources, targetDisplay().id, driver.primaryScreen);
  return selected === driver.portal.bounds
    ? portalSource(sources, allDisplays(), selected)
    : null;
});
function cancel() {
  // Whisper interrupts at speech onset, before we know the next command.
  guard.reset(numbers.active);
  disarm();
  epoch++;
  ui("cancel");
  if (!numbers.active) clearOverlay();
}
function stop(message = "") {
  if (message) turnLog.warn("Session stopped", { message });
  else turnLog.debug("Session stopped");
  numbers.clear();
  shortcuts.reset();
  sessionControl.clearGuidance();
  resetSupervisorSpeech();
  sessionDisplayId = null;
  clearTimeout(idleTimer);
  clearTimeout(escapeTimer);
  cancel();
  stopSpeech();
  sharing.end();
  live?.close();
  live = null;
  // Ends GNOME's screen sharing. Only a new command or voice session opens it.
  driver.close?.();
  // Release the OCR pool with the session; a new one is built on demand.
  closeLabelWorker();
  voice = busy = paused = false;
  doingNow = "";
  visibility?.restore();
  presence?.setToolTip("Loft");
  globalShortcut.unregister("Escape");
  ui("reset");
  emitTelemetry();
  if (message) problem(message);
}
function listeningTip() {
  return liveModels[provider()] || provider() === "minicpm"
    ? tr("Loft · Sharing screen and microphone")
    : tr("Loft · Listening");
}
let ttsController = null;
function stopSpeech() {
  if (ttsController) {
    ttsController.abort();
    ttsController = null;
  }
  ui("speakStop");
}
function activeSpeechOutput() {
  if (waylandOnly || config.voice === false) return "off";
  const mode = config.speechOutput || "auto";
  if (mode === "off") return "off";
  const eff = effectiveConfig();
  const elevenAllowed =
    !eff.airGapped &&
    eff.allowCloudProviders !== false &&
    !!readElevenLabsKey(config, keyStore, providerEnv) &&
    !!config.elevenLabsVoiceId;
  if (mode === "elevenlabs") return elevenAllowed ? "elevenlabs" : "off";
  const hasGemini = Boolean(liveModels[provider()]);
  if (mode === "gemini") return hasGemini ? "gemini" : "off";
  return elevenAllowed ? "elevenlabs" : hasGemini ? "gemini" : "off";
}
async function speakWithElevenLabs(text) {
  if (
    privacyPause.active ||
    activeSpeechOutput() !== "elevenlabs" ||
    !shouldSpeak(text)
  )
    return;
  const apiKey = readElevenLabsKey(config, keyStore, providerEnv);
  if (!apiKey || !config.elevenLabsVoiceId) return;
  ttsController?.abort();
  const controller = new AbortController();
  ttsController = controller;
  speakingTts = true;
  emitTelemetry();
  try {
    const requestedModel = config.elevenLabsModel || ELEVENLABS_DEFAULT_MODEL;
    const { data, mime, model, fallbackUsed } = await synthesizeElevenLabs(
      {
        apiKey,
        voiceId: config.elevenLabsVoiceId,
        text,
        model: requestedModel,
      },
      gatedFetch("cloud"),
      controller.signal,
    );
    if (fallbackUsed) {
      turnLog.warn("ElevenLabs model unavailable on account; used fallback", {
        requestedModel,
        fallbackModel: model,
      });
    }
    if (ttsController === controller && !controller.signal.aborted) {
      ui("speakAudio", { data, mime });
    }
  } catch (error) {
    if (!controller.signal.aborted) {
      turnLog.warn("ElevenLabs speech failed", {
        error: error?.message || String(error),
      });
    }
  } finally {
    if (ttsController === controller) ttsController = null;
    speakingTts = false;
    emitTelemetry();
  }
}
function finish(message, kind = "done") {
  turnLog.info("Session finished", { kind, message });
  if (guard.unverified || guard.unverifiedClick) {
    kind = "notice";
    message = unsure(tr);
  }
  guard.reset(numbers.active);
  visibility?.restore();
  presence?.setToolTip(voice ? listeningTip() : "Loft");
  disarm();
  busy = false;
  doingNow = "";
  paused = kind === "paused";
  if (paused) sessionControl.clearGuidance();
  if (message && !["paused"].includes(kind)) {
    try {
      ensureMemoryStore().addTurn(
        kind === "notice" ? "tool" : "assistant",
        String(message).slice(0, 300),
      );
      if (kind === "notice") {
        ensureMemoryStore().setLastError(String(message).slice(0, 200));
      }
    } catch {}
  }
  end(kind, message);
  if (["done", "reply"].includes(kind) && activeSpeechOutput() === "elevenlabs")
    void speakWithElevenLabs(message);
  ui("busy", false);
  emitTelemetry();
  if (!voice) {
    if (!numbers.active) globalShortcut.unregister("Escape");
    ui("release");
    clearTimeout(idleTimer);
    idleTimer = setTimeout(() => {
      live?.close();
      live = null;
    }, 90000);
  }
  if (["done", "reply"].includes(kind) && !paused) {
    const queued = sessionControl.shiftGuidance();
    if (queued) {
      emitTelemetry();
      setImmediate(() => {
        if (!busy && !paused) void run(queued);
      });
    }
  }
}
// Only monitor physical input while a model is deciding what to do.
const cursor = () =>
  compositor ? driver.cursor() : screen.getCursorScreenPoint();
let monitor;
function disarm() {
  clearInterval(monitor);
  monitor = null;
}
function isTakeoverBlocked() {
  // Explicit user decision: physical mouse/keyboard/bar focus never auto-pause Loft.
  // Only spoken stop/pause, Stop button, Esc, and Privacy Pause pause Loft;
  // focus and target window checks remain enforced before every action.
  return evaluatePhysicalTakeover();
}
function arm() {
  disarm();
  sessionDisplayId = targetDisplay().id;
}
let requestId = 0;
const requests = new Map();
ipcMain.on("result", (_, id, value, error) => requests.get(id)?.(value, error));
async function capture() {
  privacyPause.assertAllowed(tr);
  const output = await driver.monitor();
  const shot = await driver.screenshot(output.name);
  const img = driver.gnome
    ? nativeImage.createFromBitmap(shot.image, {
        width: shot.width,
        height: shot.height,
      })
    : nativeImage.createFromBuffer(shot);
  if (img.isEmpty()) throw Error("No screen image from the desktop.");
  return img;
}
async function media(kind, arg) {
  privacyPause.assertAllowed(tr);
  const isLocalModel = ["here", "ollama", "studio", "minicpm"].includes(
    provider(),
  );
  const maxEdge = isLocalModel ? hardware.maxImageEdge || 1024 : 1440;
  const quality = isLocalModel
    ? Math.round((hardware.jpegQuality || 0.72) * 100)
    : 78;
  if (driver.gnome && kind === "record") shared();
  if (compositor && kind !== "record") {
    let img = await capture();
    const { width, height } = img.getSize();
    if (kind === "crop") {
      const x = Math.floor((width * arg.x) / 1000),
        y = Math.floor((height * arg.y) / 1000);
      return img
        .crop({
          x,
          y,
          width: Math.max(1, Math.floor((width * arg.w) / 1000)),
          height: Math.max(1, Math.floor((height * arg.h) / 1000)),
        })
        .toDataURL();
    }
    if (Math.max(width, height) > maxEdge)
      img = img.resize(
        width >= height ? { width: maxEdge } : { height: maxEdge },
      );
    return "data:image/jpeg;base64," + img.toJPEG(quality).toString("base64");
  }
  return new Promise((resolve, reject) => {
    const id = ++requestId;
    const timer = setTimeout(
      () => requests.get(id)?.(null, "Screen capture timed out."),
      25000,
    );
    requests.set(id, (value, error) => {
      clearTimeout(timer);
      requests.delete(id);
      if (error) reject(Error(error));
      else resolve(value);
    });
    ui("media", {
      id,
      kind,
      arg,
      maxEdge,
      quality: quality / 100,
      fresh: driver.gnome && kind === "record",
    });
  });
}
function mark(s) {
  if (!overlay || overlay.isDestroyed()) return;
  if (!overlay.isVisible()) overlay.setBounds(shared().bounds);
  overlay.showInactive();
  overlay.webContents.send("mark", s);
  clearTimeout(clearMarks);
  if (s.action !== "numbers") clearMarks = setTimeout(clearOverlay, 7000);
}
async function openProgram(name) {
  if (folders.includes(name)) {
    const error = await shell.openPath(app.getPath(name));
    if (error) throw Error("Could not open the " + name + " folder.");
    return;
  }
  if (linux) return driver.launch(name);
  if (process.platform === "win32" && windowsApps.includes(name))
    return openWindowsApp(name);
  if (process.platform === "win32" && name === "chrome") {
    const winCandidates = [
      process.env.ProgramFiles &&
        path.join(
          process.env.ProgramFiles,
          "Google/Chrome/Application/chrome.exe",
        ),
      process.env["ProgramFiles(x86)"] &&
        path.join(
          process.env["ProgramFiles(x86)"],
          "Google/Chrome/Application/chrome.exe",
        ),
      process.env.LOCALAPPDATA &&
        path.join(
          process.env.LOCALAPPDATA,
          "Google/Chrome/Application/chrome.exe",
        ),
    ].filter(Boolean);
    const chromePath = winCandidates.find((p) => {
      try {
        return fs.statSync(p).isFile();
      } catch {
        return false;
      }
    });
    if (chromePath) {
      try {
        await new Promise((resolve, reject) => {
          const child = require("node:child_process").spawn(chromePath, [], {
            detached: true,
            stdio: "ignore",
            shell: false,
          });
          child.once("error", reject);
          child.once("spawn", () => {
            child.unref();
            resolve();
          });
        });
        return;
      } catch {
        throw Error("Could not open chrome. Check that it is installed.");
      }
    }
  }
  const target = programs[name][mac ? 0 : 1];
  try {
    if (mac) await promisify(execFile)("/usr/bin/open", ["-a", target]);
    else if (target.endsWith(".exe"))
      await new Promise((resolve, reject) => {
        const child = require("node:child_process").spawn(target, [], {
          detached: true,
          stdio: "ignore",
        });
        child.once("error", reject);
        child.once("spawn", () => {
          child.unref();
          resolve();
        });
      });
    else await shell.openExternal(target);
  } catch {
    throw Error("Could not open " + name + ". Check that it is installed.");
  }
}
async function openSafeUrl(url) {
  if (!allowedGoogleUrls.has(url))
    throw Error("Only allowlisted Google AI Ultra URLs can be opened.");
  await shell.openExternal(url);
}
// What the bar says while something happens. Never the words being typed.
function doing({ action, text }) {
  if (action === "open" || action === "open_url")
    return tr("Opening {name}", {
      name: text.replace(/^\w/, (c) => c.toUpperCase()),
    });
  return tr(
    {
      move: "Moving the mouse",
      click: "Clicking",
      double_click: "Clicking",
      right_click: "Clicking",
      type: "Typing",
      press: "Pressing keys",
      scroll: "Scrolling",
      copy_region: "Taking a screenshot",
      record: "Recording",
    }[action] || "Working",
  );
}
// Connections report these steps in English. Anything else is a reply that
// is still being written.
const steps = {
  "Transcribing locally…": "Working",
  "Looking…": "Looking at your screen",
  "Thinking…": "Thinking",
  "Thinking locally…": "Thinking",
  "Checking…": "Checking the result",
  "Connecting to ChatGPT…": "Connecting to ChatGPT",
};
function progress(text) {
  if (text === "Listening…") return ui("listening");
  if (Object.hasOwn(steps, text)) return status(tr(steps[text]));
  ui("answering", text);
}
let executing;
async function act(steps, localOnly = false) {
  validate(steps);
  if (!steps.every((s) => ["label", "line", "box", "wait"].includes(s.action)))
    acted = true;
  return runBatch(steps, localOnly);
}
// A workflow resolves names as the desktop changes. Keep ownership of the
// desktop and the expected pointer for the entire sequence, including waits.
async function runBatch(steps, localOnly, resolveStep) {
  if (executing === epoch || reviewing())
    throw Error("Paused · Another action is pending.");
  const token = (executing = epoch);
  try {
    return await execute(steps, localOnly, resolveStep);
  } finally {
    if (executing === token) executing = undefined;
  }
}
async function keyboardTarget(signal) {
  signal.throwIfAborted();
  let target;
  if (process.platform === "win32") target = driver.active();
  else if (driver.keyboardTarget) target = await driver.keyboardTarget(signal);
  else return null;
  signal.throwIfAborted();
  if (!target) throw Error(tr("Paused · The target changed. Ask again."));
  return target;
}
async function execute(steps, localOnly, resolveStep) {
  disarm();
  if (!localOnly) shortcuts.reset();
  const token = epoch;
  const { signal } = guard;
  const activeDisplay = targetDisplay();
  sessionDisplayId = activeDisplay.id;
  const bounds = compositor ? await driver.monitor() : activeDisplay.bounds;
  const mode = pointerMode(config.pointerMode);
  let last = await cursor(),
    result = "";
  const check = async (reviewed = false) => {
    if (token !== epoch) throw Error("Cancelled");
    privacyPause.assertAllowed(tr);
    const current = await cursor();
    if (reviewed) last = current;
    if (token !== epoch) throw Error("Cancelled");
    privacyPause.assertAllowed(tr);
    const moved = movedDuringAction(mode, last, current);
    const state = isTakeoverBlocked(moved, current);
    if (state.takeover) throw Error("Paused · You took control");
    return current;
  };
  for (const [index, step] of steps.entries()) {
    let s = step;
    if (resolveStep) {
      await check();
      s = await resolveStep(step, check);
      await check();
      if (!s) continue;
      validate([s]);
    }
    const a = s.action;
    if (token !== epoch) throw Error("Cancelled");
    if (
      activeScope?.kind === "tab" &&
      activeScope.hwnd &&
      !["label", "line", "box", "wait"].includes(a)
    ) {
      const info = driver.windowInfo?.(activeScope.hwnd);
      if (
        info &&
        (!info.visible ||
          info.minimized ||
          !matchesTabTitle(info.title, activeScope.tabTitle))
      ) {
        throw Error(
          tr("Paused · Bound tab is not active. Switch back to continue."),
        );
      }
    }
    const pointerInput = a.includes("click") || a === "scroll";
    let observed;
    if (!["label", "line", "box", "open", "record"].includes(a))
      observed = await check();
    status(doing(s));
    emitTelemetry();
    // Approval may move the pointer. Preserve the original destination for
    // model clicks that omitted a position. Explicit built-in commands keep
    // their existing behavior, including the local scroll shortcut.
    if (!localOnly && a.includes("click") && s.x == null) {
      const x = ((last.x - bounds.x) * 1000) / bounds.width,
        y = ((last.y - bounds.y) * 1000) / bounds.height;
      if (!(x >= 0 && y >= 0 && x < 1000 && y < 1000))
        throw Error("Pointer outside the target display.");
      s = { ...s, x, y };
    }
    // Bind each key step before review. An earlier click may legitimately
    // select a window, but approval must never transfer to another one.
    const dualActive = !!config.dualMode;
    const pinnedTargetHwnd =
      dualActive &&
      ["window", "tab"].includes(activeScope?.kind) &&
      activeScope.hwnd
        ? activeScope.hwnd
        : null;
    const target =
      a === "type" || a === "press" ? await keyboardTarget(signal) : null;
    const checkKeys = async () => {
      if (
        target &&
        process.platform !== "win32" &&
        (await keyboardTarget(signal)) !== target
      )
        throw Error(tr("Paused · The target changed. Ask again."));
      await check();
      if (
        !pinnedTargetHwnd &&
        process.platform === "win32" &&
        driver.active() !== target
      )
        throw Error(tr("Paused · The target changed. Ask again."));
    };
    const before = localOnly
      ? {}
      : await guard.before(s, check, { requireReview: !!resolveStep });
    if (token !== epoch) throw Error("Cancelled");
    const verify = async () => {
      if (localOnly) return;
      if (token !== epoch) throw Error("Cancelled");
      const feedback = await guard.after(s, index < steps.length - 1);
      if (feedback) result = [result, feedback].filter(Boolean).join(" ");
    };
    if (before.pressed) {
      await delay(55);
      await verify();
      if (guard.unverified) break;
      continue;
    }
    if (["label", "box", "line"].includes(a)) {
      mark(s);
      continue;
    }
    if (a === "copy_region") {
      const data = await media("crop", s);
      await check();
      const prefix = "data:image/png;base64,";
      if (!data.startsWith(prefix)) throw Error("Expected a PNG screenshot");
      const image = new Blob(
        [Buffer.from(data.slice(prefix.length), "base64")],
        {
          type: "image/png",
        },
      );
      await clipboard.write([new ClipboardItem({ "image/png": image })]);
      result = localOnly ? tr("Screenshot copied") : "Screenshot copied";
      continue;
    }
    if (a === "record") {
      ui("record", s.seconds);
      const data = await media("record", s.seconds);
      if (token !== epoch) return;
      const file = path.join(
        app.getPath("videos"),
        "Loft-" + Date.now() + ".webm",
      );
      await fs.promises.writeFile(file, Buffer.from(data));
      result = localOnly
        ? tr(mac ? "Saved to Movies" : "Saved to Videos")
        : "Saved " + path.basename(file);
      continue;
    }
    if (a === "open") {
      await openProgram(s.text);
      if (!localOnly) await delay(config.slow ? 220 : 35);
      await verify();
      if (guard.unverified) break;
      continue;
    }
    if (a === "open_url") {
      await openSafeUrl(s.url);
      if (!localOnly) await delay(config.slow ? 220 : 35);
      await verify();
      if (guard.unverified) break;
      continue;
    }
    if (a === "wait") {
      await delay(400);
      continue;
    }
    if (mac && !systemPreferences.isTrustedAccessibilityClient(false))
      throw Error("Allow Accessibility in Settings to control apps.");

    // In Dual Mode, if the user is working outside the bound scope, snapshot
    // cursor/focus right before physical input and restore them cleanly after.
    let savedCursor = null;
    let savedWin = null;
    let restoreNeeded = false;
    const needsPhysical =
      a === "move" || pointerInput || a === "press" || a === "type";
    if (dualActive && needsPhysical && process.platform === "win32") {
      const nowCursor = await cursor();
      const disp = targetDisplay();
      const sessionDisp = displayById(sessionDisplayId) || disp;
      const insidePointer = isPointInScope(nowCursor, {
        scope: activeScope,
        dualMode: true,
        displayBounds: disp?.bounds,
        windowRect: boundWindowDipRect(),
        sessionDisplayBounds: sessionDisp?.bounds,
      });
      const currentWin = driver.active?.();
      const currentToken = currentWin ? driver.hwndToken?.(currentWin) : "";
      if (
        !insidePointer ||
        (pinnedTargetHwnd && currentToken && currentToken !== pinnedTargetHwnd)
      ) {
        restoreNeeded = true;
        savedCursor = driver.cursorPhysical?.() || null;
        savedWin = currentWin || null;
        if (pinnedTargetHwnd && currentToken !== pinnedTargetHwnd) {
          driver.focus?.(pinnedTargetHwnd);
          await delay(20);
        }
      }
    }

    try {
      if (s.x != null && (a === "move" || pointerInput)) {
        const p = {
          x:
            bounds.x +
            Math.min(bounds.width - 1, Math.round((s.x * bounds.width) / 1000)),
          y:
            bounds.y +
            Math.min(
              bounds.height - 1,
              Math.round((s.y * bounds.height) / 1000),
            ),
        };
        const start = last;
        const frames = config.slow ? 16 : 1;
        for (let i = 1; i <= frames; i++) {
          await check();
          last = {
            x: Math.round(start.x + ((p.x - start.x) * i) / frames),
            y: Math.round(start.y + ((p.y - start.y) * i) / frames),
          };
          await driver.move(
            mac || compositor ? last : screen.dipToScreenPoint(last),
          );
          if (frames > 1) await delay(12);
        }
        if (a.includes("click")) await delay(15);
        if (
          a.includes("click") ||
          (a === "scroll" && process.platform === "win32")
        )
          observed = await check();
      }
      if (pointerInput) {
        if (visibility.park(last)) {
          await delay(35);
          observed = await check();
        }
        if (process.platform === "win32")
          alignWindowsPointer(last, observed, screen, driver.move, mode);
      }
      if (a.includes("click")) {
        if (!localOnly) {
          await guard.recheck(before, s);
          const current = await check();
          if (process.platform === "win32")
            alignWindowsPointer(last, current, screen, driver.move, mode);
        }
        await driver.click(
          last,
          a === "right_click" ? "right" : "left",
          a === "double_click" ? 2 : 1,
        );
      }
      if (a === "scroll") {
        await check();
        await driver.scroll(s.dy);
      }
      if (a === "press") {
        await checkKeys();
        // Otherwise our global stop shortcut intercepts Escape before it
        // reaches the active app (e.g. leaving a text box in Excalidraw).
        const sendEscape =
          s.text.trim().toLowerCase() === "escape" &&
          globalShortcut.isRegistered("Escape");
        if (sendEscape) globalShortcut.unregister("Escape");
        try {
          await driver.press(s.text, signal);
        } finally {
          if (sendEscape && token === epoch && (busy || voice)) watchEscape();
        }
      }
      if (a === "type" && driver.gnome && !(await driver.typable(s.text)))
        // Terminals paste from the selection, other apps from the clipboard.
        await paste(s.text, {
          places: [clipboard, clipboard.selection],
          ClipboardItem,
          signal,
          beforeSend: async () => {
            await delay(60);
            await checkKeys();
          },
          send: async () => {
            await driver.paste();
            await delay(250);
          },
        });
      else if (a === "type" && process.platform === "win32")
        await typeWindowsText(
          s.text,
          driver,
          check,
          (ms) => {
            if (!localOnly && token === epoch) live?.typingPause?.(ms);
            return delay(ms);
          },
          target,
        );
      else if (a === "type") {
        for (const chunk of linux && !driver.gnome
          ? [s.text]
          : s.text.match(/.{1,60}/gsu)) {
          await checkKeys();
          await driver.type(chunk, signal);
          await delay(12);
        }
      }
      if (a === "type") guard.wrote(s.text);
    } finally {
      if (restoreNeeded && savedCursor) {
        await delay(25);
        try {
          driver.move?.(savedCursor);
        } catch {}
        if (savedWin) {
          try {
            driver.focus?.(savedWin);
          } catch {}
        }
        last = await cursor();
      }
    }
    if (!localOnly) await delay(config.slow ? 250 : 30);
    await verify();
    if (guard.unverified) break;
  }
  return result;
}
// The model ChatGPT picked when nobody chose one.
let chosen = "";
function configured() {
  return Boolean(config.provider || availableKey(config, providerEnv));
}
function connect() {
  privacyPause.assertAllowed(tr);
  if (waylandOnly) throw Error(tr(localOnlyMessage));
  if (!configured())
    throw Error(
      tr(
        "Choose a connection in Settings and save before sharing your screen.",
      ),
    );
  clearTimeout(idleTimer);
  if (live) return live;
  const mode = provider();
  const eff = effectiveConfig();
  if (
    (policy.airGapped || eff.airGapped) &&
    !["here", "ollama", "studio", "minicpm"].includes(mode)
  ) {
    throw Error(
      tr("Air-gapped lock is enabled. Switch to 100% Local mode in Settings."),
    );
  }
  const scope = ["google", "gemini"].includes(mode)
    ? "google"
    : mode === "custom"
      ? isLoopbackOrLocalUrl(eff.customBaseUrl)
        ? "loopback"
        : "lan"
      : ["here", "ollama", "studio", "minicpm"].includes(mode)
        ? "loopback"
        : "cloud";
  if (
    scope === "google" &&
    (policy.allowGoogle === false || eff.allowGoogle === false)
  )
    throw Error(
      tr("Google access is disabled. Enable it in Settings → Privacy."),
    );
  if (
    scope === "cloud" &&
    (policy.allowCloudProviders === false || eff.allowCloudProviders === false)
  )
    throw Error(
      tr(
        "External cloud providers are disabled. Enable them in Settings → Privacy.",
      ),
    );
  if (scope === "lan" && !eff.allowLanHosts && !policy.allowLanHosts)
    throw Error(
      tr("LAN server access is disabled. Enable it in Settings → Privacy."),
    );
  const key = apiKey();
  if (slots[mode] && mode !== "custom" && !key)
    throw Error("Check your " + serviceName(mode) + " API key.");
  const Client = {
    chatgpt: Subscription,
    openai: OpenAI,
    google: Google,
    api: Live,
    gemini: Gemini,
    routerlive: Gemini,
    here: LocalVision,
    ollama: LocalVision,
    studio: LocalVision,
    minicpm: MiniCPM,
    openrouter: config.routerAudio ? OpenRouter : OpenRouterText,
    trustedrouter: TrustedRouter,
    vercel: Vercel,
    deepseek: DeepSeek,
    custom: CustomGateway,
  }[mode];
  function prepare() {
    if (!reviewing())
      presence?.setToolTip(voice ? listeningTip() : tr("Loft · Working"));
  }
  return (live = new Client(key, {
    prepare,
    canReconnect: () => privacyPause.canReconnectLive(),
    tr: trace,
    provider: mode,
    model: modelSettings(eff, providerEnv)[mode],
    profile: activeProfileFromConfig(eff).id,
    delta: (text) => ui("answering", text),
    audioOut: (data, rate) => {
      if (activeSpeechOutput() === "gemini") ui("audioChunk", { data, rate });
    },
    audioStop: stopSpeech,
    ...(mode === "custom" ? { baseUrl: eff.customBaseUrl } : {}),
    ...(mode === "here" ? { server: () => onDevice.start() } : {}),
    speed: config.speed,
    selected: (model) => {
      chosen = model;
      refreshSettings();
    },
    audioEnabled: !!config.routerAudio,
    localVoice: mode === "chatgpt" && !!config.localVoice,
    language: languageCode(config.language),
    persona: currentPersona(),
    preferences: [
      buildPersonaDirective(currentPersona()),
      languageInstructions(config.language),
      config.preferences,
    ]
      .filter(Boolean)
      .join("\n"),
    cancel,
    shortcuts,
    workflow: (text) => {
      request = text;
      acted = false;
      return isWorkflow(text) ? runWorkflow(text, true) : undefined;
    },
    observe: (frame, share = true) =>
      guard.observe(frame, share && config.shareControls === true),
    point: (text) => guard.point(text, config.language),
    partial: (text) => ui("partial", text),
    numbers: (text) => {
      const command = numberCommand(text, numbers.active, config.language);
      if (command !== undefined) return navigate(command);
      numbers.clear();
    },
    act: (steps, localOnly) =>
      act(steps, !!localOnly && !steps.some((s) => needsReview(s))),
    // After doing something, a few words are enough. An answer stays open.
    done: (message) =>
      message.startsWith("Paused · ")
        ? stop(message)
        : finish(
            tr(message),
            acted && message.length <= 48 && !/[\n?]/.test(message)
              ? "done"
              : "reply",
          ),
    missed: () => finish(tr("Didn’t catch that. Try again?"), "missed"),
    preview: () => visibility?.restore(),
    error: stop,
    status: (text) => {
      busy = true;
      ui("busy", true);
      watchEscape();
      progress(text);
    },
    frame: async (background = false) => {
      const token = epoch;
      if (token !== epoch || reviewing()) return "";
      const count = reviewCount();
      const cached = background !== true ? guard.takeFrame() : null;
      if (cached) return cached;
      const frame =
        background === true && process.platform !== "win32"
          ? await media("frame")
          : await captureCleanFrame(token);
      return token === epoch && count === reviewCount() && !reviewing()
        ? frame
        : "";
    },
    arm,
  }));
}
ipcMain.handle("settings", async () => {
  await refreshEncryptionAvailable();
  return settings();
});
ipcMain.handle("memorySync", async (e, action = "status", payload) => {
  const event = e;
  if (event.sender !== bar?.webContents) return null;
  loadSyncSecrets();
  if (action === "setMode") {
    const nextMode = normalizeSyncMode(payload?.mode || payload);
    config = { ...config, syncMode: nextMode };
    write(config);
    memorySync?.stop?.();
    memorySync = null;
    const sync = ensureMemorySync();
    if (sync && syncAllowed()) sync.start?.();
    return memorySyncStatus();
  }
  if (action === "configure" && payload && typeof payload === "object") {
    const patch = {};
    if (typeof payload.syncFilePath === "string") {
      patch.syncFilePath = payload.syncFilePath.trim();
    }
    if (typeof payload.syncWebDavUrl === "string") {
      patch.syncWebDavUrl = payload.syncWebDavUrl.trim();
    }
    if (typeof payload.syncWebDavUser === "string") {
      patch.syncWebDavUser = payload.syncWebDavUser.trim();
    }
    if (typeof payload.syncGdriveClientId === "string") {
      patch.syncGdriveClientId = payload.syncGdriveClientId.trim();
    }
    if (Object.keys(patch).length) {
      config = { ...config, ...patch };
      write(config);
    }
    if (typeof payload.passphrase === "string") {
      syncSecrets.passphrase = payload.passphrase;
      saveSyncSecrets();
    }
    if (typeof payload.webdavPassword === "string") {
      syncSecrets.webdavPassword = payload.webdavPassword;
      saveSyncSecrets();
    }
    memorySync?.stop?.();
    memorySync = null;
    const sync = ensureMemorySync();
    if (sync && syncAllowed()) sync.start?.();
    return memorySyncStatus();
  }
  if (action === "pickFile") {
    const res = await dialog?.showOpenDialog?.(bar, {
      properties: ["openDirectory", "createDirectory"],
    });
    const picked = res && !res.canceled && res.filePaths?.[0];
    if (picked) {
      config = { ...config, syncFilePath: picked };
      write(config);
      memorySync?.stop?.();
      memorySync = null;
      const sync = ensureMemorySync();
      if (sync && syncAllowed()) sync.start?.();
    }
    return memorySyncStatus();
  }
  if (action === "gdriveSignIn") {
    config = { ...config, syncMode: "gdrive" };
    write(config);
    const sync = ensureMemorySync();
    await sync.signIn();
    sync.start?.();
    return memorySyncStatus();
  }
  if (action === "gdriveSignOut") {
    ensureMemorySync()?.signOut?.();
    return memorySyncStatus();
  }
  if (action === "syncNow") {
    const sync = ensureMemorySync();
    if (sync?.syncNow) await sync.syncNow();
    return memorySyncStatus();
  }
  if (action === "unpair") {
    memoryPeerKeys.clear();
    saveSyncSecrets();
    memorySync?.clearPairing?.();
    return memorySyncStatus();
  }
  const sync = ensureMemorySync();
  if (action === "pair" && sync?.beginPairing) {
    await sync.start();
    const code = sync.beginPairing();
    turnLog.info("LAN memory pairing code generated", {
      port: sync.port,
      active: Boolean(code),
    });
    return memorySyncStatus();
  }
  if (action === "clearPairing") {
    sync?.clearPairing?.();
    return memorySyncStatus();
  }
  if (action === "clearMemory") {
    ensureMemoryStore().clear();
    return memorySyncStatus();
  }
  return memorySyncStatus();
});
ipcMain.handle("scanApps", async (event, { saveToMemory = false } = {}) => {
  if (event.sender !== bar?.webContents) return null;
  const result = scanInstalledApps();
  if (saveToMemory && result.apps.length) {
    ensureMemoryStore().remember(formatAppsSummary(result.apps));
  }
  return result;
});
const links = {
  openai: "https://platform.openai.com/api-keys",
  google: "https://aistudio.google.com/apikey",
  openrouter: "https://openrouter.ai/settings/keys",
  vercel:
    "https://vercel.com/d?to=%2F%5Bteam%5D%2F%7E%2Fai-gateway%2Fapi-keys&title=AI+Gateway+API+Keys",
  deepseek: "https://platform.deepseek.com/api_keys",
  trustedrouter: "https://trustedrouter.com/console/api-keys",
  voiceGuide: "https://github.com/focusonyoursite/loft/blob/main/docs/linux.md",
};
handle("getKey", (id) => {
  if (Object.hasOwn(links, id)) return shell.openExternal(links[id]);
});
ipcMain.on("resize", (event, width, height) => {
  if (
    !bar ||
    bar.isDestroyed() ||
    event.sender !== bar.webContents ||
    !Number.isFinite(width) ||
    !Number.isFinite(height)
  )
    return;
  lastLogicalBarSize = { width, height };
  position(lastLogicalBarSize);
});
ipcMain.on("drag", (event, dx, dy) => {
  if (
    !bar ||
    bar.isDestroyed() ||
    event.sender !== bar.webContents ||
    !Number.isFinite(dx) ||
    !Number.isFinite(dy)
  )
    return;
  const stepX = Math.max(-400, Math.min(400, Math.round(dx)));
  const stepY = Math.max(-400, Math.min(400, Math.round(dy)));
  if (!stepX && !stepY) return;
  const bounds = bar.getBounds();
  const next = layout.fit(
    screen,
    { ...bounds, x: bounds.x + stepX, y: bounds.y + stepY },
    undefined,
    barBoundsOptions(),
  );
  if (Object.keys(next).some((key) => next[key] !== bounds[key]))
    bar.setBounds(next);
  if (mac) bar.invalidateShadow();
});
ipcMain.on("setScale", (event, value) => {
  if (
    !bar ||
    bar.isDestroyed() ||
    event.sender !== bar.webContents ||
    !Number.isFinite(value)
  )
    return;
  applyBarScale(value);
});
ipcMain.on("stop", (event, reason) => {
  if (setup?.trial) return setup.failedTrial();
  if (event.sender === bar?.webContents && reason === "microphone")
    return stop("Voice stopped. Check your microphone and try again.");
  stop();
});
ipcMain.on("quit", (event) => {
  if (event.sender === bar?.webContents) quitLoft();
});
ipcMain.on("hide", () => {
  stop();
  if (!bar.isDestroyed()) bar.hide();
});
ipcMain.on("audio", (_, bytes) => {
  if (privacyPause.active) return;
  if (setup?.trial) return setup.audio(bytes);
  if (!voice) return;
  // While a question is open, nothing said reaches the AI.
  if (reviewing()) answer?.audio(bytes);
  else if (paused) {
    ensureSupervisorSpeech("control-only")?.push(Buffer.from(bytes));
  } else {
    live?.audio(bytes);
    if (busy) {
      ensureSupervisorSpeech(
        hearsDirectly() ? "control-only" : "supervisor",
      )?.push(Buffer.from(bytes));
    }
  }
});
ipcMain.handle("voice", async (event, automatic = false) => {
  if (event.sender !== bar?.webContents) return;
  // Trying the voice in setup uses the same microphone, and nothing else.
  if (setup?.trial) {
    if (mac) {
      const { trial } = setup;
      const allowed = await requestMicrophone(systemPreferences, null).then(
        () => true,
        () => false,
      );
      if (setup.trial !== trial) return;
      if (!allowed) return setup.failedTrial("microphone");
    }
    return { capture: false, rate: 16000 };
  }
  const requested = epoch;
  try {
    return await startListening(requested, automatic === true);
  } catch (error) {
    if (requested === epoch) stop(error.message);
  }
});
async function startListening(requested, automatic) {
  privacyPause.assertAllowed(tr);
  if (waylandOnly) throw Error(localOnlyMessage);
  if (config.voice === false) return;
  if (!configured()) {
    setup.open("ai");
    return;
  }
  if (!hearsDirectly() && !whisperLanguage(config.language))
    throw Error(
      "Loft can’t turn this language into text on this computer yet. Type instead, or choose another language.",
    );
  if (mac)
    await requestMicrophone(systemPreferences, null).catch((error) => {
      // Opening at login shouldn't greet anyone with a problem.
      if (automatic) return Promise.reject(Error("Cancelled"));
      throw error;
    });
  if (requested !== epoch) return;
  request = "";
  const client = connect();
  if (requested !== epoch) return;
  if (!client.speech?.recognize) numbers.clear();
  if (client.voiceReady) {
    watchEscape();
    busy = true;
    ui("busy", true);
    status(
      hearsDirectly()
        ? tr("Connecting to {service}", { service: serviceName(provider()) })
        : tr("Starting voice…"),
    );
    try {
      await client.voiceReady();
    } catch (error) {
      if (requested !== epoch) return;
      stop();
      if (!(error instanceof WhisperUnavailable)) throw error;
      end("notice", {
        title: tr("Voice couldn’t start"),
        text: tr(error.text, { url: endpoint("whisper") }),
        left: { label: tr("Type instead"), act: "dismiss" },
        right: { label: tr("Try again"), act: "listen" },
      });
      return;
    }
    busy = false;
  }
  if (requested !== epoch) return;
  const target = previous;
  try {
    await release();
  } catch (e) {
    // Stop closes the GNOME session that release() was waiting for.
    if (requested === epoch) throw e;
  }
  if (requested !== epoch) return;
  // Windows can leave the bar focused after blur and SetForegroundWindow.
  // Yield once before listening; a later refocus must still interrupt the turn.
  if (
    process.platform === "win32" &&
    !bar.isDestroyed() &&
    bar.isVisible() &&
    bar.isFocused()
  ) {
    bar.hide();
    if (requested !== epoch || bar.isDestroyed()) return;
    bar.showInactive();
    if (!target || bar.isFocused() || driver.active() !== target) {
      stop("Paused · Click the window you want to use, then try again.");
      return;
    }
  }
  voice = true;
  paused = false;
  ui("busy", false);
  emitTelemetry();
  presence?.setToolTip(listeningTip());
  watchEscape();
  return { capture: !compositor, rate: client.rate || 24000 };
}
// Prepare the local CLI during typing. No microphone, frames or prompt are sent.
ipcMain.on("warm", () => {
  if (
    privacyPause.active ||
    waylandOnly ||
    !configured() ||
    provider() !== "chatgpt" ||
    live ||
    busy ||
    voice
  )
    return;
  try {
    const candidate = connect();
    const report = candidate.error;
    candidate.error = (message) => {
      if (busy || voice) report(message);
      else if (live === candidate) {
        live = null;
      }
    };
    idleTimer = setTimeout(() => {
      if (live === candidate) {
        candidate.close();
        live = null;
      }
    }, 90000);
  } catch {
    // Reported when they send the request.
  }
});
function runWorkflow(input, voice, failed) {
  shortcuts.reset();
  numbers.clear();
  return workflow(input, {
    directory: app.getPath("userData"),
    voice,
    guard,
    run: (steps, resolveStep) => {
      // The bar can retain focus on Windows when no other window is open.
      // Pure labels use the same validated path as a direct overlay command.
      // Even one non-label step requires takeover checks from the start.
      if (steps.every((step) => step.action === "label")) return act(steps);
      return runBatch(steps, false, resolveStep);
    },
  }).catch((error) => {
    failed?.();
    return error.message;
  });
}
// Only direct bar submissions can run these commands. Never fall through
// to model requests, numbered controls or the normal desktop driver.
async function waylandCommand(event, input) {
  if (!bar?.isFocused() || event.sender !== bar.webContents) return;
  const step = shortcuts.match(input, config.language);
  if (!["scroll", "copy_region", "open", "label"].includes(step?.action))
    return end("note", tr(localOnlyMessage));
  cancel();
  const token = epoch;
  busy = true;
  ui("busy", true);
  emitTelemetry();
  try {
    validate([step]);
    if (step.action === "open" || step.action === "label") {
      bar.hide();
      if (step.action === "open") await openProgram(step.text);
      else mark(step);
    } else {
      if (previous?.error) throw previous.error;
      if (!previous) throw Error("Focus a window before opening Loft.");
      await wayland.send(step, previous, guard.signal, () => {
        if (!bar.isFocused() || !previous)
          throw Error("Paused · The target changed. Ask again.");
        bar.hide();
      });
    }
    if (token !== epoch) return;
    shortcuts.completed(step);
    finish(tr(step.action === "copy_region" ? "Screenshot copied" : "Done"));
  } catch (e) {
    if (token === epoch) stop(e.message);
  }
}
async function waitInputRelease(token) {
  const window = driver.active?.();
  await driver.waitForEnterRelease({
    signal: guard.signal,
    interrupted: () =>
      token !== epoch ||
      privacyPause.active ||
      bar?.isDestroyed() ||
      !window ||
      driver.active?.() !== window,
  });
}
ipcMain.on("command", (event, input) => {
  if (event.sender !== bar?.webContents || typeof input !== "string") return;
  if (!input.trim()) return;
  if (privacyPause.active) {
    end("paused", tr(PRIVACY_PAUSE_MESSAGE));
    return;
  }
  if (waylandOnly) return waylandCommand(event, input);
  request = input;
  return run(input);
});
// Buttons in the bar only name a step. They never carry a request or approve.
let confirmUpdate;
ipcMain.on("next", async (event, act) => {
  if (event.sender !== bar?.webContents || typeof act !== "string") return;
  const answer = confirmUpdate;
  confirmUpdate = null;
  answer?.(act === "update");
  if (waylandOnly) return;
  if (act === "daily:later") return void (updates.later = true);
  if (act === "daily:on" || act === "daily:off") {
    // An old message must not undo a choice made in Settings since.
    if (typeof config.automaticUpdates !== "boolean")
      change("automaticUpdates", act === "daily:on");
    return;
  }
  if (act.startsWith("setup:")) return setup.open(act.slice(6));
  if (act === "listen") {
    if (privacyPause.active) {
      end("paused", tr(PRIVACY_PAUSE_MESSAGE));
      return;
    }
    paused = false;
    return ui("listen");
  }
  if (act !== "retry" && act !== "carry") return;
  if (privacyPause.active) {
    end("paused", tr(PRIVACY_PAUSE_MESSAGE));
    return;
  }
  paused = false;
  // A live conversation has no words to repeat.
  if (!request) {
    if (voice) {
      await release();
      if (
        process.platform === "win32" &&
        !bar.isDestroyed() &&
        bar.isVisible() &&
        bar.isFocused()
      ) {
        bar.hide();
        if (!bar.isDestroyed()) bar.showInactive();
      }
      ui("listening");
    } else {
      ui("listen");
    }
    return;
  }
  const local =
    shortcuts.match(request, config.language) || isWorkflow(request);
  run(
    act === "retry" || local
      ? request
      : "Carry on with this request. Part of it may already be done, so look at the screen first: " +
          request,
  );
});
function recordAudit(tier, action, decision, startedAt) {
  if (!auditLog) return;
  try {
    const net = networkStatus(effectiveConfig(), policy);
    auditLog.record({
      tier,
      action,
      targetApp: frontApp()?.name || "",
      decision,
      networkMode: net.mode,
      profile: activeProfileFromConfig(effectiveConfig()).id,
      latencyMs: Math.round(performance.now() - startedAt),
    });
  } catch {}
}
function rememberRecent(input) {
  const clean = typeof input === "string" ? input.trim() : "";
  if (!clean || clean.length > 120) return;
  if (/\b(?:sk-|AIza|AQ\.|vck[_-])/i.test(clean)) return;
  recentCommands = [clean, ...recentCommands.filter((c) => c !== clean)].slice(
    0,
    12,
  );
}
ipcMain.on("switchProfile", (event, id) => {
  if (event.sender !== bar?.webContents || typeof id !== "string") return;
  try {
    switchProfile(id);
    finish(tr("Switched profile"), "note");
  } catch (e) {
    problem(e.message);
  }
});
ipcMain.on("clearRecent", (event) => {
  if (event.sender !== bar?.webContents) return;
  recentCommands = [];
});
async function run(input) {
  if (privacyPause.active) {
    end("paused", tr(PRIVACY_PAUSE_MESSAGE));
    return;
  }
  const startedAt = performance.now();
  acted = false;
  paused = false;
  stopSpeech();
  rememberRecent(input);
  turnLog.info("Command submitted", {
    chars: typeof input === "string" ? input.length : 0,
    provider: provider(),
    model: activeModel(),
  });
  const profileSwitchId = matchProfileSwitch(input);
  if (profileSwitchId) {
    try {
      const updated = switchProfile(profileSwitchId);
      recordAudit(
        "tier0",
        "switchProfile:" + profileSwitchId,
        "auto",
        startedAt,
      );
      finish(updated.activeProfile?.name || tr("Done"), "done");
    } catch (e) {
      problem(e.message);
    }
    return;
  }
  const sessionCmd = parseSessionCommand(input);
  if (sessionCmd) {
    await handleSessionCommand(sessionCmd);
    return;
  }
  const autoTarget = autoSwitchTarget(config, {
    hasAudio: Boolean(voice),
    airGapped: Boolean(policy.airGapped),
  });
  if (autoTarget) {
    try {
      const targetProf = getProfile(autoTarget);
      if (
        targetProf &&
        targetProf.scope === "google" &&
        policy.allowGoogle !== false
      ) {
        const next = {
          ...config,
          profile: targetProf.id,
          provider: targetProf.provider,
          models: {
            ...(config.models || {}),
            ...(targetProf.model
              ? { [targetProf.provider]: targetProf.model }
              : {}),
          },
          allowGoogle: true,
        };
        write(next);
        chosen = "";
      }
    } catch {}
  }
  const command = numberCommand(input, numbers.active, config.language);
  if (command === undefined) numbers.clear();
  const step =
    command === undefined
      ? shortcuts.match(input, config.language)
      : { action: "numbers", command };
  const target = !step && pointTarget(input, config.language);
  const saved = isWorkflow(input);
  // File operations stay local on GNOME. Replay still requests sharing.
  const localWorkflow = driver.gnome && saved && managesWorkflows(input);
  if (!saved && !step && !configured() && !target) {
    ui("draft", input);
    setup.open("ai");
    return;
  }
  if (live) live.interrupt();
  else cancel();
  watchEscape();
  clearTimeout(idleTimer);
  const token = epoch;
  busy = true;
  ui("busy", true);
  emitTelemetry();
  try {
    // Only grant a release window to Enter already held at submission.
    // A button submit or a later keypress must use the normal input guard.
    const enterHeld = driver.enterHeld?.();
    // Wayland has no local control map. Don't open GNOME's screen-sharing
    // dialog just to report that a number command has no matching control.
    if (!localWorkflow && (command === undefined || !compositor))
      await release();
    if (token !== epoch) return;
    if (enterHeld) {
      await waitInputRelease(token);
      if (token !== epoch) return;
    }

    if (saved) {
      turnLog.info("Dispatching tier", { tier: "macro" });
      await delay(20);
      if (token !== epoch) return;
      const { signal } = guard;
      let kind = "done";
      const result = await runWorkflow(input, false, () => (kind = "reply"));
      if (token !== epoch || signal.aborted) return;
      recordAudit(
        "macro",
        "workflow",
        result.startsWith("Paused · ") ? "paused" : "approved",
        startedAt,
      );
      // Taking over pauses a workflow like any other request.
      if (result.startsWith("Paused · ")) stop(result);
      else finish(tr(result), kind);
    } else if (step) {
      turnLog.info("Dispatching tier", { tier: "tier0", action: step.action });
      if (!["label", "open", "open_url", "record"].includes(step.action))
        await delay(20);
      if (token !== epoch) return;
      const result =
        step.action === "numbers"
          ? await navigate(step.command)
          : await act([step], true);
      if (token === epoch) {
        shortcuts.completed(step);
        recordAudit("tier0", step.action, "auto", startedAt);
        const done = tr("Done");
        // Advice about the numbers isn't a success. It goes in the bar.
        const note = step.action === "numbers" && result && result !== done;
        finish(result || done, note ? "note" : "done");
      }
    } else {
      if (target) {
        arm();
        status(tr("Looking at your screen"));
      }
      if (await guard.point(input, config.language)) {
        turnLog.info("Dispatching tier", { tier: "tier1-point" });
        recordAudit("tier1", "point", "auto", startedAt);
        if (token === epoch) finish(tr("Marked"));
        return;
      }
      if (!target && !compositor) {
        const fast = await tryFastAction(input, {
          guard,
          act: (steps) => act(steps, false),
          language: config.language,
          signal: guard.signal,
        });
        if (token !== epoch) return;
        if (fast) {
          turnLog.info("Dispatching tier", {
            tier: "tier1-fast",
            action: fast.action,
          });
          recordAudit("tier1", fast.action, "approved", startedAt);
          finish(fast.result || tr("Done"));
          return;
        }
      }
      if (token !== epoch) return;
      if (!configured()) {
        finish(tr("Couldn’t find that on your screen."), "reply");
        return;
      }
      const client = connect();
      const eff = effectiveConfig();
      const requestArg =
        provider() === "google" &&
        activeProfileFromConfig(eff).id === "google-ultra-auto"
          ? {
              text: input,
              model: selectGoogleModel(input, "google-ultra-auto"),
            }
          : input;
      turnLog.info("Dispatching tier", {
        tier: "tier2",
        provider: provider(),
        model:
          typeof requestArg === "object" ? requestArg.model : activeModel(),
      });
      const request = client.ask(requestArg);
      // Realtime starts its own epoch synchronously inside ask().
      const requestEpoch = epoch;
      await request.catch((e) => {
        turnLog.error("AI request failed", {
          provider: provider(),
          error: formatError(e),
        });
        if (requestEpoch === epoch) client.fail(e.message);
      });
      recordAudit("tier2", "ai:" + provider(), "completed", startedAt);
    }
  } catch (e) {
    turnLog.error("Command run exception", { error: formatError(e) });
    if (token === epoch) stop(e.message);
  }
}
function attachRendererLogs(win, label) {
  const rlog = rendererLog.child(label);
  win.webContents.on("console-message", (event) => {
    const lvl = event.level;
    const msg = event.message;
    const src = event.sourceId;
    const ln = event.lineNumber;
    const method =
      lvl === 3 || lvl === "error"
        ? "error"
        : lvl === 2 || lvl === "warning"
          ? "warn"
          : "info";
    rlog[method](msg, {
      source: src ? path.basename(src) : "",
      line: ln || 0,
    });
  });
  win.webContents.on("render-process-gone", (_, details) => {
    rlog.error("Renderer process gone", details);
  });
}
function windowFor(file, options) {
  const win = new BrowserWindow({
    frame: false,
    transparent: true,
    resizable: false,
    hasShadow: false,
    show: false,
    alwaysOnTop: true,
    skipTaskbar: true,
    webPreferences: {
      preload: path.join(__dirname, "preload.js"),
      sandbox: true,
      contextIsolation: true,
      backgroundThrottling: false,
    },
    ...options,
  });
  win.setAlwaysOnTop(true, "screen-saver", 1);
  win.setVisibleOnAllWorkspaces(true, { visibleOnFullScreen: true });
  win.webContents.setWindowOpenHandler(() => ({ action: "deny" }));
  win.webContents.on("will-navigate", (e) => e.preventDefault());
  attachRendererLogs(win, file);
  win.loadFile(path.join(__dirname, file + ".html"));
  return win;
}
function cleanup() {
  log.info("Shutting down Loft");
  resetSupervisorSpeech();
  sessionControl.clearGuidance();
  numbers.clear();
  guard.reset();
  epoch++;
  disarm();
  stopActiveWatch?.();
  stopActiveWatch = null;
  clearTimeout(idleTimer);
  clearTimeout(escapeTimer);
  clearTimeout(clearMarks);
  updates.schedule(false);
  driver.close?.();
  closeLabelWorker();
  live?.close();
  live = null;
  auth?.close();
  auth = null;
  whisper?.close();
  serviceManager?.close();
  serviceManager = null;
  useServiceStarter(null);
  onDevice?.close();
  setup?.close();
}
if (relaunch) {
  app.relaunch({
    // An AppImage unmounts its own executable when it exits.
    execPath: process.env.APPIMAGE || process.execPath,
    args: [...process.argv.slice(1), "--ozone-platform=x11"],
  });
  app.exit();
} else if (
  !app.requestSingleInstanceLock({ waylandOnly }) ||
  process.argv.includes("--stop")
)
  app.quit();
else
  app.whenReady().then(async () => {
    const logFile = path.join(app.getPath("userData"), "loft.log");
    const errorFile = path.join(app.getPath("userData"), "loft-errors.jsonl");
    configureLogger({ file: logFile });
    configureErrorJournal(errorFile);
    await refreshEncryptionAvailable();
    startedAtLogin = login.launchedAtLogin();
    locale = language(app.getPreferredSystemLanguages()[0] || app.getLocale());
    configPath = path.join(app.getPath("userData"), "preferences.json");
    const loadedEnv = loadDotEnv([
      path.join(app.getPath("userData"), ".env"),
      path.join(__dirname, "..", ".env"),
    ]);
    for (const [k, v] of Object.entries(takeProviderEnvironment(loadedEnv))) {
      if (providerEnv[k] === undefined) providerEnv[k] = v;
    }
    policy = loadPolicy();
    hardwareInfo = detectHardware();
    hardware = hardwareProfile(hardwareInfo);
    auditLog = new AuditLog({
      file: path.join(app.getPath("userData"), "audit.jsonl"),
    });
    if (driver.gnome) {
      const file = path.join(app.getPath("userData"), "gnome-session");
      driver.portal.token = {
        load: () => {
          try {
            return fs.readFileSync(file, "utf8");
          } catch {
            return null;
          }
        },
        save: (token) => fs.writeFileSync(file, token, { mode: 0o600 }),
      };
      // GNOME has its own stop button. Stop listening too, not just sharing.
      driver.portal.ended = (message) => {
        if (busy || voice) stop(message);
      };
    }
    if (fs.existsSync(configPath)) {
      try {
        const saved = JSON.parse(fs.readFileSync(configPath, "utf8"));
        if (saved && typeof saved === "object")
          config = waylandOnly ? { language: saved.language } : saved;
      } catch {
        console.warn("Could not read preferences. Using defaults.");
      }
    }
    config = applyPolicyToConfig(config, policy);
    log.info("Loft started", {
      version: app.getVersion(),
      platform: process.platform,
      arch: process.arch,
      electron: process.versions.electron,
      node: process.versions.node,
      profile: activeProfileFromConfig(config).id,
      provider: provider(),
      model: activeModel(),
      networkMode: networkStatus(config, policy).mode,
      hardware: hardware.id,
      logFile: path.join(app.getPath("userData"), "loft.log"),
    });
    syncGate();
    installSessionGate(session.defaultSession, () => networkGate);
    loadSyncSecrets();
    if (
      !waylandOnly &&
      syncAllowed() &&
      (memoryPeerKeys.size > 0 ||
        (config.syncMode &&
          config.syncMode !== "lan" &&
          config.syncMode !== "off"))
    ) {
      ensureMemorySync()?.start?.();
    }
    packagedWhisper();
    if (!waylandOnly && process.env.LOFT_NO_AUTOSTART !== "1") {
      serviceManager = new ServiceManager({
        userDataDir: app.getPath("userData"),
        vendorDir: path.join(__dirname, "../vendor"),
        onEndpoint: (service, url) => setServiceEndpoint(service, url),
      });
      useServiceStarter((service, opts) =>
        serviceManager.ensure(service, opts),
      );
      if (config.voice !== false && !hearsDirectly() && !whisper) {
        serviceManager.ensure("whisper").catch(() => {});
      }
    }
    useConnectorFolder(path.join(app.getPath("userData"), "connector"));
    // Voice works with every model here. Keep the choice of anyone who made one.
    if (whisper) config = { localVoice: true, ...config };
    session.defaultSession.setDisplayMediaRequestHandler((req, callback) => {
      if (waylandOnly || req.frame !== bar.webContents.mainFrame)
        return callback(null);
      sharing.answer(callback);
    });
    // GNOME forgets skipTaskbar when a window hides, then announces that it
    // “is ready” each time it returns. A toolbar never gets that notification.
    const type = driver.gnome ? { type: "toolbar" } : {};
    overlay = windowFor("overlay", {
      focusable: false,
      ...type,
      ...primary().bounds,
    });
    overlay.setIgnoreMouseEvents(true);
    bar = windowFor("bar", {
      ...compact,
      ...(mac ? { type: "panel" } : type),
    });
    if (
      process.platform === "win32" &&
      typeof bar.setContentProtection === "function"
    )
      bar.setContentProtection(true);
    visibility = new Visibility(bar);
    bar.on("blur", () => {
      if (waylandOnly) previous = undefined;
      reassertTopmost(bar);
    });
    bar.on("moved", () => {
      if (!bar || bar.isDestroyed?.()) return;
      layout.fit(screen, bar.getBounds(), undefined, barBoundsOptions());
    });
    bar.webContents.on("did-finish-load", () => {
      applyBarScale();
      emitTelemetry();
    });
    bar.setBounds(
      layout.place(
        primary().workArea,
        null,
        {
          width: Math.round(compact.width * barScale()),
          height: Math.round(compact.height * barScale()),
        },
        barBoundsOptions(),
      ),
    );
    if (process.platform === "win32")
      stopActiveWatch = watchActiveWindow(bar, () => {
        previous = driver.active();
        const info = driver.activeWindowInfo?.();
        if (info && info.pid !== process.pid) lastExternalWindow = info;
      });
    if (!waylandOnly) {
      onDevice = new OnDevice({
        programs: packagedPrograms("llama"),
        folder: path.join(app.getPath("userData"), "models"),
        request: gatedFetch("downloads"),
        profile: hardware,
        changed: (state) => setup?.send("onDevice", state),
      });
      setup = new Setup({
        permissions: permissionState,
        transcribe: (audio, signal) =>
          transcribe(audio, fetch, signal, languageCode(config.language), tr),
        isScroll: (text) =>
          shortcuts.match(text, config.language)?.action === "scroll",
        stopListening: () => {
          ui("reset");
          bar.hide();
        },
        showBar: show,
        remember,
      });
    }
    const toggle = () => {
      if (!bar.isVisible() && setup?.pressed()) return;
      if (bar.isVisible() && bar.isFocused()) {
        stop();
        bar.hide();
      } else {
        open();
      }
    };
    hotkey = new Hotkey(globalShortcut, toggle);
    // GNOME and the Wayland-only mode set their shortcut in the desktop.
    if (!driver.gnome && !waylandOnly)
      hotkey.start(config.shortcut).then((value) => {
        shortcut = value;
        refreshSettings();
        presence.refresh();
      });
    presence = new Presence({ state: presenceState, choose, open: show, tr });
    applyPresence();
    if (!waylandOnly) updates.schedule(config.automaticUpdates);
    // macOS activates the app on its first launch. That must not reveal a
    // login start; a later Dock click still opens the bar.
    app.on("activate", (_, visible) => {
      if (setup?.active) return visible ? undefined : setup.returnToWindow();
      if (!startedAtLogin || barReady) open();
    });
    app.on("second-instance", (_, argv, _cwd, data) => {
      if (argv.includes("--stop")) {
        stop();
        if (!bar.isDestroyed()) bar.hide();
      } else if (argv.includes("--settings") && !waylandOnly)
        choose("settings");
      else if (
        !argv.includes(LOGIN_FLAG) &&
        Boolean(data?.waylandOnly) === waylandOnly
      )
        open();
    });
    function displayChanged() {
      if (bar.isDestroyed()) return;
      if (busy || reviewing() || numbers.active || numberedEpoch === epoch)
        stop(tr("Display changed. Ask again."));
      position();
    }
    screen.on("display-metrics-changed", displayChanged);
    screen.on("display-removed", displayChanged);
    if (waylandOnly) screen.on("display-added", displayChanged);
    // A login launch waits in the tray; the shortcut and tray menu still work.
    bar.once("ready-to-show", () => {
      barReady = true;
      if (startedAtLogin) return;
      if (!waylandOnly && !config.onboarded)
        return setup.open(config.setupStep || "welcome");
      if (process.argv.includes("--settings") && !waylandOnly)
        return choose("settings");
      visibility.showOnReady(show, voice);
    });
    bar.on("closed", () => {
      cleanup();
      app.quit();
    });
  });
app.on("will-quit", () => {
  cleanup();
  globalShortcut.unregisterAll();
});
