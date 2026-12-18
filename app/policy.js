const fs = require("node:fs");
const path = require("node:path");

const DEFAULT_POLICY = Object.freeze({
  locked: false,
  airGapped: false,
  allowGoogle: true,
  allowCloudProviders: true,
  allowModelDownloads: true,
  allowUpdateChecks: true,
  allowLanHosts: Object.freeze([]),
  requireApprovalMode: null,
});

const VALID_APPROVAL_MODES = new Set(["matters", "clicks", "all"]);
const APPROVAL_RANK = Object.freeze({
  never: 0,
  matters: 1,
  clicks: 2,
  all: 3,
});

const CLOUD_PROVIDERS = new Set([
  "chatgpt",
  "openai",
  "api",
  "google",
  "gemini",
  "openrouter",
  "routerlive",
  "vercel",
  "deepseek",
  "trustedrouter",
]);

const GOOGLE_PROVIDERS = new Set(["google", "gemini", "routerlive"]);
const LOOPBACK_HOSTS = new Set(["localhost", "127.0.0.1", "::1", "[::1]"]);

function defaultPolicyPaths(env = process.env, platform = process.platform) {
  const candidates = [path.resolve(__dirname, "..", "loft.policy.json")];
  if (platform === "win32") {
    const programData = env.ProgramData || "C:\\ProgramData";
    candidates.push(path.join(programData, "Loft", "loft.policy.json"));
  } else if (platform === "darwin") {
    candidates.push(
      "/Library/Application Support/Loft/loft.policy.json",
      "/etc/loft/loft.policy.json",
    );
  } else {
    candidates.push("/etc/loft/loft.policy.json");
  }
  return candidates;
}

function normalizeLanHosts(value) {
  if (!Array.isArray(value)) return Object.freeze([]);
  const hosts = [];
  for (const item of value) {
    if (typeof item !== "string") continue;
    const host = item.trim().toLowerCase();
    if (!host || host.length > 255 || /[\s/\\?#\0]/.test(host)) continue;
    if (!hosts.includes(host)) hosts.push(host);
    if (hosts.length >= 64) break;
  }
  return Object.freeze(hosts);
}

function normalizePolicy(raw = {}) {
  if (!raw || typeof raw !== "object" || Array.isArray(raw))
    throw Error("Invalid loft.policy.json.");

  const airGapped = Boolean(raw.airGapped);
  const requireApprovalMode =
    raw.requireApprovalMode == null || raw.requireApprovalMode === ""
      ? null
      : String(raw.requireApprovalMode).trim().toLowerCase();

  if (
    requireApprovalMode !== null &&
    !VALID_APPROVAL_MODES.has(requireApprovalMode)
  ) {
    throw Error("Invalid requireApprovalMode in loft.policy.json.");
  }

  return Object.freeze({
    locked: airGapped ? true : Boolean(raw.locked),
    airGapped,
    allowGoogle: airGapped
      ? false
      : raw.allowGoogle === undefined
        ? true
        : Boolean(raw.allowGoogle),
    allowCloudProviders: airGapped
      ? false
      : raw.allowCloudProviders === undefined
        ? true
        : Boolean(raw.allowCloudProviders),
    allowModelDownloads: airGapped
      ? false
      : raw.allowModelDownloads === undefined
        ? true
        : Boolean(raw.allowModelDownloads),
    allowUpdateChecks: airGapped
      ? false
      : raw.allowUpdateChecks === undefined
        ? true
        : Boolean(raw.allowUpdateChecks),
    allowLanHosts: normalizeLanHosts(raw.allowLanHosts),
    requireApprovalMode,
  });
}

function customUrlHostname(rawUrl) {
  if (typeof rawUrl !== "string" || !rawUrl.trim()) return "";
  try {
    return new URL(rawUrl).hostname.toLowerCase();
  } catch {
    return "";
  }
}

/**
 * Checks whether a provider connection (and optional custom base URL) is permitted under the policy.
 * @param {string|null|undefined} provider
 * @param {object} policy
 * @param {string} [customBaseUrl]
 * @returns {boolean}
 */
function isProviderAllowed(provider, rawPolicy, customBaseUrl) {
  const policy = normalizePolicy(rawPolicy || DEFAULT_POLICY);
  if (!provider) return true;
  const id = String(provider).trim().toLowerCase();
  if (!policy.allowGoogle && GOOGLE_PROVIDERS.has(id)) return false;
  if (!policy.allowCloudProviders && CLOUD_PROVIDERS.has(id)) return false;
  if (id === "custom" && (policy.airGapped || !policy.allowCloudProviders)) {
    const host = customUrlHostname(customBaseUrl);
    if (!host) return false;
    if (LOOPBACK_HOSTS.has(host)) return true;
    return policy.allowLanHosts.includes(host);
  }
  return true;
}

/**
 * Loads optional loft.policy.json from env.LOFT_POLICY_PATH or standard locations.
 * @param {{ paths?: string[], env?: NodeJS.ProcessEnv }} [options]
 * @returns {Readonly<typeof DEFAULT_POLICY>}
 */
function loadPolicy({ paths, env = process.env } = {}) {
  const envPath =
    typeof env?.LOFT_POLICY_PATH === "string" && env.LOFT_POLICY_PATH.trim()
      ? env.LOFT_POLICY_PATH.trim()
      : null;
  const searchPaths = [
    ...(envPath ? [envPath] : []),
    ...(Array.isArray(paths) ? paths : defaultPolicyPaths(env)),
  ].filter(Boolean);

  for (const file of searchPaths) {
    if (!fs.existsSync(file)) continue;
    let parsed;
    try {
      parsed = JSON.parse(fs.readFileSync(file, "utf8"));
    } catch {
      throw Error("Invalid loft.policy.json.");
    }
    return normalizePolicy(parsed);
  }

  return DEFAULT_POLICY;
}

/**
 * Applies enterprise policy constraints over user/app config without allowing overrides.
 * Never silently switches providers when disabling a blocked provider.
 * @param {object} [config]
 * @param {object} [rawPolicy]
 * @returns {object}
 */
function applyPolicyToConfig(config = {}, rawPolicy = DEFAULT_POLICY) {
  const policy = normalizePolicy(rawPolicy || DEFAULT_POLICY);
  const next =
    config && typeof config === "object" && !Array.isArray(config)
      ? { ...config }
      : {};

  if (!policy.allowUpdateChecks) {
    next.automaticUpdates = false;
  }

  if (policy.requireApprovalMode) {
    const currentRank = APPROVAL_RANK[next.reviewMode] ?? -1;
    const requiredRank = APPROVAL_RANK[policy.requireApprovalMode];
    if (currentRank < requiredRank) {
      next.reviewMode = policy.requireApprovalMode;
    }
  }

  if (!isProviderAllowed(next.provider, policy, next.customBaseUrl)) {
    next.provider = null;
    next.model = null;
    if (next.customBaseUrl) next.customBaseUrl = null;
  }

  return {
    ...next,
    locked: policy.locked,
    airGapped: policy.airGapped,
    allowGoogle: policy.allowGoogle,
    allowCloudProviders: policy.allowCloudProviders,
    allowModelDownloads: policy.allowModelDownloads,
    allowUpdateChecks: policy.allowUpdateChecks,
    allowLanHosts: [...policy.allowLanHosts],
    requireApprovalMode: policy.requireApprovalMode,
  };
}

module.exports = {
  DEFAULT_POLICY,
  loadPolicy,
  normalizePolicy,
  applyPolicyToConfig,
  isProviderAllowed,
};
