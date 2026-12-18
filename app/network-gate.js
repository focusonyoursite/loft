const { createLogger } = require("./logger");

const log = createLogger("net-gate");
const SCOPES = ["loopback", "lan", "google", "cloud", "downloads", "updates"];

const GOOGLE_HOSTS =
  /(?:^|\.)(?:googleapis\.com|google\.com|gstatic\.com|google\.dev)$/i;
const UPDATE_HOSTS =
  /^(?:api\.github\.com|github\.com|objects\.githubusercontent\.com|release-assets\.githubusercontent\.com)$/i;
const DOWNLOAD_HOSTS =
  /(?:^|\.)(?:huggingface\.co|hf\.co|registry\.npmjs\.org)$/i;

const NETWORK_PROTOCOLS = new Set(["http:", "https:", "ws:", "wss:"]);
const RENDERER_LOCAL_PROTOCOLS = new Set([
  "file:",
  "data:",
  "blob:",
  "about:",
  "devtools:",
  "chrome-extension:",
]);

function stripHost(raw) {
  if (typeof raw !== "string") return "";
  let host = raw.trim().toLowerCase();
  if (!host) return "";
  if (host.startsWith("[")) {
    const end = host.indexOf("]");
    if (end === -1) return "";
    host = host.slice(1, end);
  } else if (/^[^:]+:\d+$/.test(host)) {
    host = host.slice(0, host.lastIndexOf(":"));
  }
  return host.replace(/\.$/, "");
}

function parseIpv4(host) {
  const match = /^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/.exec(host);
  if (!match) return null;
  const octets = match.slice(1).map(Number);
  if (octets.some((n) => n < 0 || n > 255)) return null;
  return octets;
}

function isLoopbackHost(host) {
  const normalized = stripHost(host);
  if (!normalized) return false;
  if (
    normalized === "localhost" ||
    normalized === "::1" ||
    normalized === "0:0:0:0:0:0:0:1" ||
    normalized === "::ffff:127.0.0.1"
  )
    return true;
  const ip = parseIpv4(normalized);
  return Boolean(ip && ip[0] === 127);
}

function isLanHost(host) {
  const normalized = stripHost(host);
  if (!normalized || isLoopbackHost(normalized)) return false;
  const ip = parseIpv4(normalized);
  if (ip) {
    const [a, b] = ip;
    return (
      a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168)
    );
  }
  return (
    /^(?:f[cd][0-9a-f]{2}|fe[89ab][0-9a-f]):/i.test(normalized) ||
    /^[a-z0-9-]+\.local$/i.test(normalized)
  );
}

function parseNetworkUrl(target) {
  if (target instanceof URL)
    return NETWORK_PROTOCOLS.has(target.protocol) && target.hostname
      ? target
      : null;
  if (typeof target !== "string") return null;
  const trimmed = target.trim();
  if (!trimmed) return null;
  const url = URL.parse(trimmed);
  if (!url || !NETWORK_PROTOCOLS.has(url.protocol) || !url.hostname)
    return null;
  return url;
}

function inferScope(target) {
  const url = parseNetworkUrl(target);
  if (!url) return "cloud";
  const host = stripHost(url.hostname);
  if (isLoopbackHost(host)) return "loopback";
  if (isLanHost(host)) return "lan";
  if (GOOGLE_HOSTS.test(host)) return "google";
  if (UPDATE_HOSTS.test(host)) return "updates";
  if (DOWNLOAD_HOSTS.test(host)) return "downloads";
  return "cloud";
}

function isGoogleActive(config = {}) {
  const provider = config.provider;
  const profile = String(config.profile || "");
  return (
    provider === "google" ||
    provider === "gemini" ||
    profile.startsWith("google-ultra")
  );
}

function isLanBaseUrl(baseUrl) {
  const url = parseNetworkUrl(baseUrl);
  return Boolean(url && isLanHost(url.hostname));
}

function hostMatchesAllowList(host, list) {
  if (!Array.isArray(list) || list.length === 0) return true;
  const normalized = stripHost(host);
  return list.some((entry) => stripHost(String(entry)) === normalized);
}

class NetworkGate {
  constructor(config = {}, policy = {}) {
    this.update(config, policy);
  }

  update(config = {}, policy = {}) {
    this.config = config && typeof config === "object" ? config : {};
    this.policy = policy && typeof policy === "object" ? policy : {};
    log.debug("Network gate updated", {
      airGapped: this.airGapped,
      provider: this.config.provider || "",
      profile: this.config.profile || "",
    });
  }

  get airGapped() {
    return Boolean(this.policy?.airGapped || this.config?.airGapped);
  }

  isAllowed(target, scope) {
    const url = parseNetworkUrl(target);
    if (!url) return false;
    const host = stripHost(url.hostname);

    // Loopback (127.0.0.1, ::1, localhost) is always allowed.
    if (isLoopbackHost(host)) {
      return !scope || SCOPES.includes(scope);
    }

    // Air-gapped lock blocks all non-loopback network requests.
    if (this.airGapped) return false;

    const effectiveScope = scope || inferScope(url);
    switch (effectiveScope) {
      case "loopback":
        return false;
      case "lan": {
        if (!isLanHost(host)) return false;
        if (this.policy?.allowLanHosts === false) return false;
        const optIn = Boolean(
          this.policy?.allowLanHosts === true ||
          this.config?.allowLanHosts === true ||
          (this.config?.provider === "custom" &&
            isLanBaseUrl(this.config?.customBaseUrl)),
        );
        if (!optIn) return false;
        const allowList =
          this.policy?.allowedLanHosts ?? this.config?.allowedLanHosts;
        return hostMatchesAllowList(host, allowList);
      }
      case "google": {
        if (!GOOGLE_HOSTS.test(host)) return false;
        if (this.policy?.allowGoogle === false) return false;
        return Boolean(
          this.policy?.allowGoogle === true ||
          this.config?.allowGoogle === true ||
          isGoogleActive(this.config),
        );
      }
      case "cloud": {
        if (this.policy?.allowCloudProviders === false) return false;
        return Boolean(
          this.policy?.allowCloudProviders === true ||
          this.config?.allowCloudProviders === true,
        );
      }
      case "downloads": {
        if (this.policy?.allowModelDownloads === false) return false;
        const optIn = Boolean(
          this.policy?.allowModelDownloads === true ||
          this.config?.allowModelDownloads === true,
        );
        if (!optIn) return false;
        return hostMatchesAllowList(host, this.policy?.allowedDownloadHosts);
      }
      case "updates": {
        if (this.policy?.allowUpdateChecks === false) return false;
        const optIn = Boolean(
          this.policy?.allowUpdateChecks === true ||
          this.config?.allowUpdateChecks === true ||
          this.config?.updateChecks === true,
        );
        if (!optIn) return false;
        return hostMatchesAllowList(host, this.policy?.allowedUpdateHosts);
      }
      default:
        return false;
    }
  }

  assertAllowed(target, scope) {
    if (this.isAllowed(target, scope)) return true;
    const url = parseNetworkUrl(target);
    const host = url ? stripHost(url.hostname) : "invalid-target";
    const effectiveScope = scope || (url ? inferScope(url) : "unknown");
    const reason = this.airGapped
      ? "air-gapped lock"
      : `${effectiveScope} scope disabled`;
    // Never include query strings or credentials in error messages.
    log.warn("Network request blocked by policy", {
      scope: effectiveScope,
      host,
      reason,
    });
    const error = new Error(
      `Network request to ${host} blocked by policy (${reason}).`,
    );
    error.code = "NETWORK_BLOCKED";
    error.scope = effectiveScope;
    throw error;
  }
}

function resolveGate(gateOrGetter) {
  if (typeof gateOrGetter === "function") return gateOrGetter();
  return gateOrGetter;
}

function createGatedFetch(gate, scope, baseFetch = fetch) {
  return async function gatedFetch(input, init) {
    const activeGate = resolveGate(gate) || new NetworkGate();
    const url = typeof input === "string" ? input : input?.url;
    activeGate.assertAllowed(url, scope);
    return baseFetch(input, init);
  };
}

function installSessionGate(session, getGate) {
  const onBeforeRequest = session?.webRequest?.onBeforeRequest;
  if (typeof onBeforeRequest !== "function") return false;
  onBeforeRequest.call(session.webRequest, (details, callback) => {
    const rawUrl = details?.url || "";
    const parsed = URL.parse(rawUrl);
    if (parsed && RENDERER_LOCAL_PROTOCOLS.has(parsed.protocol)) {
      callback({ cancel: false });
      return;
    }
    const activeGate = resolveGate(getGate) || new NetworkGate();
    const allowed = activeGate.isAllowed(rawUrl);
    callback({ cancel: !allowed });
  });
  return true;
}

function networkStatus(config = {}, policy = {}) {
  const cfg = config && typeof config === "object" ? config : {};
  const pol = policy && typeof policy === "object" ? policy : {};
  const locked = Boolean(pol.airGapped);

  if (locked || cfg.airGapped) {
    return { mode: "air-gapped", label: "Air-gapped", locked };
  }

  const provider = cfg.provider || "";
  const profile = String(cfg.profile || "");
  const localProviders = new Set(["ollama", "here", "studio", "minicpm"]);
  const cloudProviders = new Set([
    "openai",
    "api",
    "chatgpt",
    "openrouter",
    "routerlive",
    "vercel",
    "deepseek",
    "trustedrouter",
  ]);

  if (
    provider === "lan-server" ||
    profile === "lan-server" ||
    (provider === "custom" && isLanBaseUrl(cfg.customBaseUrl))
  ) {
    return { mode: "lan", label: "LAN Server", locked: false };
  }

  if (
    localProviders.has(provider) ||
    profile === "local-private" ||
    (provider === "custom" &&
      Boolean(parseNetworkUrl(cfg.customBaseUrl)) &&
      isLoopbackHost(parseNetworkUrl(cfg.customBaseUrl).hostname))
  ) {
    return { mode: "local-only", label: "100% Local", locked: false };
  }

  if (isGoogleActive(cfg)) {
    return { mode: "google-ultra", label: "Google AI Ultra", locked: false };
  }

  if (
    cloudProviders.has(provider) ||
    (provider === "custom" && Boolean(cfg.customBaseUrl)) ||
    cfg.allowCloudProviders ||
    pol.allowCloudProviders
  ) {
    return { mode: "external", label: "External Cloud", locked: false };
  }

  if (cfg.allowGoogle || pol.allowGoogle) {
    return { mode: "google-ultra", label: "Google AI Ultra", locked: false };
  }

  if (cfg.allowLanHosts || pol.allowLanHosts) {
    return { mode: "lan", label: "LAN Server", locked: false };
  }

  return { mode: "local-only", label: "100% Local", locked: false };
}

module.exports = {
  SCOPES,
  NetworkGate,
  isLoopbackHost,
  isLanHost,
  inferScope,
  createGatedFetch,
  installSessionGate,
  networkStatus,
};
