const PROFILES = {
  "google-ultra-auto": {
    id: "google-ultra-auto",
    name: "Google AI Ultra · Auto",
    provider: "google",
    model: "gemini-4-neon",
    deepModel: "gemini-4-carbon",
    voice: "local-whisper",
    scope: "google",
    live: false,
    local: false,
    description:
      "Routes fast actions to Gemini 4 Neon and complex analysis to Gemini 4 Carbon.",
  },
  "google-ultra-live": {
    id: "google-ultra-live",
    name: "Google AI Ultra · Live",
    provider: "gemini",
    model: "gemini-4-live",
    voice: "live",
    scope: "google",
    live: true,
    local: false,
    description: "Real-time audio and screen conversation with Gemini 4 Live.",
  },
  "google-ultra-fast": {
    id: "google-ultra-fast",
    name: "Google AI Ultra · Fast",
    provider: "google",
    model: "gemini-4-neon",
    voice: "local-whisper",
    scope: "google",
    live: false,
    local: false,
    description: "Low-latency Gemini 4 Neon with local Whisper voice.",
  },
  "google-ultra-deep": {
    id: "google-ultra-deep",
    name: "Google AI Ultra · Deep",
    provider: "google",
    model: "gemini-4-carbon",
    voice: "local-whisper",
    scope: "google",
    live: false,
    local: false,
    description: "Deep reasoning with Gemini 4 Carbon and local Whisper voice.",
  },
  "local-private": {
    id: "local-private",
    name: "100% Local",
    provider: "ollama",
    alternateProviders: ["here", "studio", "minicpm"],
    model: "qwen3-vl:2b-instruct",
    voice: "local-whisper",
    scope: "loopback",
    live: false,
    local: true,
    description: "Runs completely on this computer with zero external traffic.",
  },
  "lan-server": {
    id: "lan-server",
    name: "LAN Server",
    provider: "custom",
    model: "",
    voice: "local-whisper",
    scope: "lan",
    live: false,
    local: false,
    description: "Connects to an OpenAI-compatible server on your own network.",
  },
  openai: {
    id: "openai",
    name: "OpenAI",
    provider: "openai",
    model: "gpt-6.1-terra",
    voice: "local-whisper",
    scope: "cloud",
    live: false,
    local: false,
    description: "OpenAI Responses API with local Whisper voice.",
  },
  chatgpt: {
    id: "chatgpt",
    name: "ChatGPT",
    provider: "chatgpt",
    model: "",
    voice: "local-whisper",
    scope: "cloud",
    live: false,
    local: false,
    description: "Uses your ChatGPT subscription via Codex.",
  },
  openrouter: {
    id: "openrouter",
    name: "OpenRouter",
    provider: "openrouter",
    model: "openai/gpt-6.1-terra",
    voice: "local-whisper",
    scope: "cloud",
    live: false,
    local: false,
    description: "Routes requests through OpenRouter.",
  },
  vercel: {
    id: "vercel",
    name: "Vercel AI Gateway",
    provider: "vercel",
    model: "openai/gpt-6.1-terra",
    voice: "local-whisper",
    scope: "cloud",
    live: false,
    local: false,
    description: "Routes requests through Vercel AI Gateway.",
  },
  deepseek: {
    id: "deepseek",
    name: "DeepSeek",
    provider: "deepseek",
    model: "deepseek-flash",
    voice: "local-whisper",
    scope: "cloud",
    live: false,
    local: false,
    description: "Uses DeepSeek API with local Whisper voice.",
  },
  trustedrouter: {
    id: "trustedrouter",
    name: "TrustedRouter",
    provider: "trustedrouter",
    model: "anthropic/claude-haiku-5.5",
    voice: "local-whisper",
    scope: "cloud",
    live: false,
    local: false,
    description: "Uses TrustedRouter API with local Whisper voice.",
  },
};

const COMPLEX_PROMPT_PATTERN =
  /\b(?:analyseer|analyseren|analyse|vergelijk|vergelijken|onderzoek|onderzoeken|samenvatting|vat\s+samen|diep(?:gaand)?|uitgebreid|verklaar|redeneer|evalueer|beoordeel|architectuur|analyze|analyse|compare|research|summary|summarize|deep|thorough|detailed|reason|evaluate|architecture|carbon)\b/i;

function getProfile(id) {
  if (typeof id !== "string" || !Object.hasOwn(PROFILES, id)) return null;
  return PROFILES[id];
}

function selectGoogleModel(text, profileId = "google-ultra-auto") {
  if (profileId === "google-ultra-live") return "gemini-4-live";
  if (profileId === "google-ultra-fast") return "gemini-4-neon";
  if (profileId === "google-ultra-deep") return "gemini-4-carbon";
  if (profileId === "google-ultra-auto" || !profileId) {
    const prompt = typeof text === "string" ? text.trim() : "";
    if (!prompt) return "gemini-4-neon";
    if (prompt.length > 280 || COMPLEX_PROMPT_PATTERN.test(prompt)) {
      return "gemini-4-carbon";
    }
    return "gemini-4-neon";
  }
  return getProfile(profileId)?.model || "gemini-4-neon";
}

const SWITCH_VERBS =
  /^(?:schakel(?:\s+over)?\s+naar|wissel\s+naar|ga\s+naar|zet(?:\s+ai)?\s+op|gebruik|kies|switch(?:\s+profile)?\s+to|use|enable|activate)\s+(.+)$/i;

const TARGET_ALIASES = [
  [
    /^(?:lokaal|lokale\s+modus|alleen\s+lokaal|local|local\s+mode|local\s+private|100%\s+local|offline|ollama|on[- ]device)$/i,
    "local-private",
  ],
  [
    /^(?:lan|lan\s+server|eigen\s+server|thuisserver|custom\s+server)$/i,
    "lan-server",
  ],
  [
    /^(?:gemini\s+live|google\s+live|google\s+ultra\s+live|google\s+ai\s+ultra\s+live|live|live\s+modus|live\s+mode)$/i,
    "google-ultra-live",
  ],
  [
    /^(?:gemini\s+carbon|carbon|google\s+ultra\s+deep|google\s+ai\s+ultra\s+deep|deep|diep)$/i,
    "google-ultra-deep",
  ],
  [
    /^(?:gemini\s+neon|neon|google\s+ultra\s+fast|google\s+ai\s+ultra\s+fast|fast|snel)$/i,
    "google-ultra-fast",
  ],
  [
    /^(?:gemini\s+auto|google\s+ultra|google\s+ultra\s+auto|google\s+ai\s+ultra|google\s+ai\s+ultra\s+auto|google|auto)$/i,
    "google-ultra-auto",
  ],
  [/^(?:chatgpt|codex)$/i, "chatgpt"],
  [/^openai$/i, "openai"],
  [/^openrouter$/i, "openrouter"],
  [/^vercel(?:\s+ai\s+gateway)?$/i, "vercel"],
  [/^deepseek$/i, "deepseek"],
  [/^trusted\s*router$/i, "trustedrouter"],
];

function matchProfileSwitch(input) {
  if (typeof input !== "string") return null;
  const cleaned = input
    .trim()
    .toLowerCase()
    .replace(/[.!?]+$/g, "")
    .replace(/\s+/g, " ");
  if (!cleaned) return null;
  const verbMatch = SWITCH_VERBS.exec(cleaned);
  if (!verbMatch) return null;
  const target = verbMatch[1]
    .replace(/^(?:de|het|een|the|a|an)\s+/i, "")
    .replace(/\s+(?:profiel|profile|modus|mode)$/i, "")
    .trim();
  for (const [pattern, profileId] of TARGET_ALIASES) {
    if (pattern.test(target)) {
      return { profileId, profile: PROFILES[profileId] };
    }
  }
  return null;
}

function activeProfileFromConfig(config = {}) {
  const cfg = config && typeof config === "object" ? config : {};
  if (cfg.airGapped) return PROFILES["local-private"];

  const explicit = getProfile(cfg.profile);
  if (explicit) {
    if (
      !cfg.provider ||
      explicit.provider === cfg.provider ||
      explicit.alternateProviders?.includes(cfg.provider)
    ) {
      return explicit;
    }
  }

  switch (cfg.provider) {
    case "gemini":
      return PROFILES["google-ultra-live"];
    case "google": {
      const model = cfg.models?.google;
      if (model === "gemini-4-carbon") return PROFILES["google-ultra-deep"];
      return PROFILES["google-ultra-auto"];
    }
    case "ollama":
    case "here":
    case "studio":
    case "minicpm":
      return PROFILES["local-private"];
    case "custom":
      return PROFILES["lan-server"];
    case "openai":
    case "api":
      return PROFILES.openai;
    case "chatgpt":
      return PROFILES.chatgpt;
    case "openrouter":
    case "routerlive":
      return PROFILES.openrouter;
    case "vercel":
      return PROFILES.vercel;
    case "deepseek":
      return PROFILES.deepseek;
    case "trustedrouter":
      return PROFILES.trustedrouter;
    default:
      return PROFILES["google-ultra-auto"];
  }
}

const GOOGLE_SWITCHABLE = new Set([
  "google-ultra-live",
  "google-ultra-fast",
  "google-ultra-auto",
]);

function autoSwitchTarget(
  config,
  { hasAudio = false, airGapped = false } = {},
) {
  if (!config?.autoSwitch || airGapped || config.airGapped) return null;
  const active = activeProfileFromConfig(config).id;
  if (!GOOGLE_SWITCHABLE.has(active)) return null;
  const target = hasAudio ? "google-ultra-live" : "google-ultra-fast";
  return target === active ? null : target;
}

module.exports = {
  PROFILES,
  getProfile,
  selectGoogleModel,
  matchProfileSwitch,
  activeProfileFromConfig,
  autoSwitchTarget,
};
