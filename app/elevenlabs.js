const crypto = require("node:crypto");
const ELEVENLABS_BASE = "https://api.elevenlabs.io/v1";
const unavailableModels = new Map();
const MAX_UNAVAILABLE_CACHE = 32;

function modelCacheKey(apiKey, model) {
  const hash = crypto
    .createHash("sha256")
    .update(String(apiKey))
    .digest("hex")
    .slice(0, 12);
  return `${hash}:${model}`;
}

function resetUnavailableModels() {
  unavailableModels.clear();
}
const DEFAULT_MODEL = "eleven_v4_turbo";
const FALLBACK_MODEL = "eleven_flash_v2_5";
const ALLOWED_MODELS = Object.freeze([
  "eleven_v4_turbo",
  "eleven_v4",
  "eleven_flash_v2_5",
  "eleven_multilingual_v2",
]);
const VOICE_ID_RE = /^[a-zA-Z0-9_-]{8,64}$/;
const MAX_SPEECH_CHARS = 1500;
const CUSTOM_CATEGORIES = new Set(["cloned", "professional", "generated"]);

const TRIVIAL_STATUSES = new Set([
  "done",
  "klaar",
  "listening…",
  "listening...",
  "listening",
  "luisteren…",
  "luisteren...",
  "luisteren",
  "marked",
  "working",
  "thinking",
  "thinking…",
  "paused",
  "gepauzeerd",
]);

function isKeyStoreUsable(storage) {
  return Boolean(
    storage?.isEncryptionAvailable?.() &&
    !(
      typeof storage.getSelectedStorageBackend === "function" &&
      storage.getSelectedStorageBackend() === "basic_text"
    ),
  );
}

function readElevenLabsKey(config = {}, storage = null, env = process.env) {
  const fromEnv =
    typeof env?.ELEVENLABS_API_KEY === "string"
      ? env.ELEVENLABS_API_KEY.trim()
      : "";
  if (fromEnv) return fromEnv;
  const encoded = config?.elevenLabsSecret;
  if (typeof encoded !== "string" || !encoded) return "";
  if (!isKeyStoreUsable(storage)) return "";
  try {
    return storage.decryptString(Buffer.from(encoded, "base64"));
  } catch {
    return "";
  }
}

function saveElevenLabsKey(
  config = {},
  rawKey = "",
  storage = null,
  env = process.env,
) {
  const next = { ...config };
  const key = typeof rawKey === "string" ? rawKey.trim() : "";
  if (!key) {
    delete next.elevenLabsSecret;
    return next;
  }
  const fromEnv =
    typeof env?.ELEVENLABS_API_KEY === "string"
      ? env.ELEVENLABS_API_KEY.trim()
      : "";
  if (fromEnv && fromEnv === key) {
    delete next.elevenLabsSecret;
    return next;
  }
  if (!isKeyStoreUsable(storage))
    throw Error("Unlock the system key store or set ELEVENLABS_API_KEY.");
  next.elevenLabsSecret = storage.encryptString(key).toString("base64");
  return next;
}

function cleanForSpeech(text) {
  if (typeof text !== "string") return "";
  const cleaned = text
    .replace(/\[([^\]]+)\]\((https?:\/\/[^\s)]+)\)/g, "$1")
    .replace(/https?:\/\/\S+/g, "")
    .replace(/^\s*[-*+>#]+\s+/gm, "")
    .replace(/[`*_~]+/g, "")
    .replace(/\s+/g, " ")
    .trim();
  if (!cleaned) return "";
  return cleaned.length > MAX_SPEECH_CHARS
    ? cleaned.slice(0, MAX_SPEECH_CHARS).trim()
    : cleaned;
}

function shouldSpeak(text) {
  const clean = cleanForSpeech(text);
  if (!clean) return false;
  const lower = clean.toLowerCase();
  if (TRIVIAL_STATUSES.has(lower)) return false;
  if (lower.startsWith("paused · ") || lower.startsWith("gepauzeerd"))
    return false;
  if (lower.startsWith("marked · ")) return false;
  return true;
}

function mapHttpError(status, fallback) {
  if (status === 401 || status === 403)
    return Error("ElevenLabs didn’t accept this key.");
  if (status === 429)
    return Error("ElevenLabs rate limit reached. Try again shortly.");
  return Error(fallback);
}

function buildSignal(signal, timeoutMs) {
  const timer = AbortSignal.timeout(timeoutMs);
  return signal ? AbortSignal.any([signal, timer]) : timer;
}

async function listVoices(apiKey, request = fetch, signal = null) {
  const key = typeof apiKey === "string" ? apiKey.trim() : "";
  if (!key) throw Error("Add your ElevenLabs API key first.");
  const res = await request(ELEVENLABS_BASE + "/voices", {
    method: "GET",
    headers: {
      "xi-api-key": key,
      Accept: "application/json",
    },
    redirect: "error",
    signal: buildSignal(signal, 15000),
  });
  if (!res.ok)
    throw mapHttpError(res.status, "ElevenLabs couldn’t load voices.");
  const payload = await res.json().catch(() => null);
  const raw = Array.isArray(payload?.voices) ? payload.voices : [];
  const voices = raw
    .filter(
      (v) =>
        v &&
        typeof v.voice_id === "string" &&
        VOICE_ID_RE.test(v.voice_id) &&
        typeof v.name === "string" &&
        v.name.trim(),
    )
    .map((v) => ({
      id: v.voice_id,
      name: v.name.trim().slice(0, 120),
      category:
        typeof v.category === "string"
          ? v.category.trim().toLowerCase()
          : "premade",
      accent:
        typeof v.labels?.accent === "string" ? v.labels.accent.trim() : "",
    }));
  voices.sort((a, b) => {
    const aCustom = CUSTOM_CATEGORIES.has(a.category) ? 0 : 1;
    const bCustom = CUSTOM_CATEGORIES.has(b.category) ? 0 : 1;
    if (aCustom !== bCustom) return aCustom - bCustom;
    return a.name.localeCompare(b.name);
  });
  return voices;
}

async function listModels(apiKey, request = fetch, signal = null) {
  const key = typeof apiKey === "string" ? apiKey.trim() : "";
  if (!key) throw Error("Add your ElevenLabs API key first.");
  const res = await request(ELEVENLABS_BASE + "/models", {
    method: "GET",
    headers: {
      "xi-api-key": key,
      Accept: "application/json",
    },
    redirect: "error",
    signal: buildSignal(signal, 15000),
  });
  if (!res.ok)
    throw mapHttpError(res.status, "ElevenLabs couldn’t load models.");
  const payload = await res.json().catch(() => null);
  const raw = Array.isArray(payload) ? payload : [];
  return raw
    .filter(
      (m) =>
        m &&
        typeof m.model_id === "string" &&
        m.model_id.trim() &&
        m.can_do_text_to_speech !== false,
    )
    .map((m) => ({
      id: m.model_id.trim(),
      name:
        typeof m.name === "string" && m.name.trim()
          ? m.name.trim().slice(0, 120)
          : m.model_id.trim(),
    }));
}

async function synthesize(
  { apiKey, voiceId, text, model = DEFAULT_MODEL },
  request = fetch,
  signal = null,
) {
  const key = typeof apiKey === "string" ? apiKey.trim() : "";
  if (!key) throw Error("Add your ElevenLabs API key first.");
  if (typeof voiceId !== "string" || !VOICE_ID_RE.test(voiceId))
    throw Error("Choose an ElevenLabs voice first.");
  if (!ALLOWED_MODELS.includes(model))
    throw Error("Choose a supported ElevenLabs model.");
  const clean = cleanForSpeech(text);
  if (!clean) throw Error("Nothing to speak.");
  const startedAt = Date.now();
  const postSpeech = (modelId) =>
    request(
      `${ELEVENLABS_BASE}/text-to-speech/${encodeURIComponent(voiceId)}?output_format=mp3_44100_128&optimize_streaming_latency=3`,
      {
        method: "POST",
        headers: {
          "xi-api-key": key,
          "Content-Type": "application/json",
          Accept: "audio/mpeg",
        },
        body: JSON.stringify({
          text: clean,
          model_id: modelId,
        }),
        redirect: "error",
        signal: buildSignal(signal, 20000),
      },
    );
  let activeModel = model;
  let fallbackUsed = false;
  const cacheKey = modelCacheKey(key, model);
  if (model !== FALLBACK_MODEL && unavailableModels.has(cacheKey)) {
    activeModel = FALLBACK_MODEL;
    fallbackUsed = true;
  }
  let res = await postSpeech(activeModel);
  if (
    !res.ok &&
    [400, 404, 422].includes(res.status) &&
    activeModel !== FALLBACK_MODEL
  ) {
    if (unavailableModels.size >= MAX_UNAVAILABLE_CACHE) {
      unavailableModels.clear();
    }
    unavailableModels.set(cacheKey, Date.now());
    activeModel = FALLBACK_MODEL;
    fallbackUsed = true;
    res = await postSpeech(activeModel);
  }
  if (!res.ok)
    throw mapHttpError(res.status, "ElevenLabs couldn’t generate speech.");
  const audio = Buffer.from(await res.arrayBuffer());
  if (!audio.length) throw Error("ElevenLabs returned empty audio.");
  return {
    data: audio.toString("base64"),
    mime: "audio/mpeg",
    ms: Date.now() - startedAt,
    model: activeModel,
    fallbackUsed,
  };
}

module.exports = {
  ELEVENLABS_BASE,
  DEFAULT_MODEL,
  FALLBACK_MODEL,
  ALLOWED_MODELS,
  resetUnavailableModels,
  cleanForSpeech,
  shouldSpeak,
  readElevenLabsKey,
  saveElevenLabsKey,
  listVoices,
  listModels,
  synthesize,
};
