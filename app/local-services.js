const { whisperLanguage } = require("./languages");
const { translate } = require("./i18n");
const { createLogger, sanitizeUrl } = require("./logger");

const log = createLogger("local-services");
// The only configurable part of a local endpoint is its TCP port. Never follow
// redirects, send API credentials or route local requests through a hosted fallback.
const ports = { studio: 8080, whisper: 8178, minicpm: 9060, ollama: 11434 };
const runtimeEndpoints = new Map();
function setServiceEndpoint(name, url) {
  if (!Object.hasOwn(ports, name)) throw Error("Unknown local service.");
  if (!url) {
    runtimeEndpoints.delete(name);
    log.debug("Cleared runtime endpoint", { service: name });
    return;
  }
  const parsed = new URL(url);
  if (parsed.protocol !== "http:" || parsed.hostname !== "127.0.0.1")
    throw Error("Local service endpoint must stay on 127.0.0.1.");
  runtimeEndpoints.set(name, String(url).replace(/\/+$/, ""));
  log.debug("Updated runtime endpoint", {
    service: name,
    url: sanitizeUrl(url),
  });
}
function clearServiceEndpoints() {
  runtimeEndpoints.clear();
}
function endpoint(name, env) {
  if (!Object.hasOwn(ports, name)) throw Error("Unknown local service.");
  if (env === undefined && runtimeEndpoints.has(name))
    return runtimeEndpoints.get(name);
  const source = env || process.env;
  const upper = name.toUpperCase();
  const port = source["LOFT_" + upper + "_PORT"] || String(ports[name]);
  if (!/^[1-9]\d{0,4}$/.test(port) || Number(port) > 65535)
    throw Error("Invalid local port for " + name + ".");
  return "http://127.0.0.1:" + port;
}
const metadataCacheTtl = 60000;
let metadataCache = new WeakMap();
function clearLocalCache() {
  metadataCache = new WeakMap();
}
function cacheBucket(request) {
  if (typeof request !== "function") return null;
  let bucket = metadataCache.get(request);
  if (!bucket) {
    bucket = new Map();
    metadataCache.set(request, bucket);
  }
  return bucket;
}
// The speech server packaged with Loft. Without it, people run their own.
let packaged = null;
function usePackagedWhisper(server) {
  packaged = server;
}
let serviceStarter = null;
function useServiceStarter(fn) {
  serviceStarter = typeof fn === "function" ? fn : null;
}
class WhisperUnavailable extends Error {
  constructor(
    text = "The service at {url} did not report ready. Check the whisper-server port and model.",
  ) {
    super(translate("en", text, { url: endpoint("whisper") }));
    this.text = text;
  }
}
const probeTimeout = 3000;
async function get(service, path, request = fetch, signal, data) {
  const url = endpoint(service) + path;
  const res = await request(url, {
    ...(data
      ? {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify(data),
        }
      : {}),
    redirect: "error",
    signal: AbortSignal.any([
      AbortSignal.timeout(probeTimeout),
      ...(signal ? [signal] : []),
    ]),
  });
  if (!res.ok) {
    if (service === "whisper") throw new WhisperUnavailable();
    throw Error(service + " returned " + res.status);
  }
  return res.json();
}
function localModel(model) {
  return (
    typeof model === "string" &&
    /^[\w][\w.:/-]{0,159}$/.test(model) &&
    !/(?:^|[-:/.])cloud(?:$|[:/.-])/i.test(model)
  );
}
function studioId(id) {
  return (
    typeof id === "string" &&
    /^[\p{L}\p{N}][\p{L}\p{N} ._+:()/-]{0,159}$/u.test(id)
  );
}
async function studioModel(request = fetch, signal) {
  signal?.throwIfAborted();
  const key = "studio:" + endpoint("studio");
  const bucket = cacheBucket(request);
  const cached = bucket?.get(key);
  if (cached && cached.expires > Date.now()) return cached.value;

  const fail =
    "Load a vision model in MonstarX Studio and check its local API on " +
    endpoint("studio") +
    ".";
  const data = await get("studio", "/v1/models", request, signal).catch(() => {
    throw Error(fail);
  });
  const entry = Array.isArray(data?.data) ? data.data[0] : null;
  if (entry?.owned_by !== "monstarx-studio" || !studioId(entry.id))
    throw Error(fail);
  if (entry.capabilities?.vision === false)
    throw Error(
      "This Studio model can’t see the screen. For Qwen4, choose 10 GB Memory Saver or turn it off.",
    );
  bucket?.set(key, {
    value: entry.id,
    expires: Date.now() + metadataCacheTtl,
  });
  return entry.id;
}
async function verifyOllama(model, request = fetch, signal) {
  signal?.throwIfAborted();
  if (!localModel(model))
    throw Error("Choose a locally installed Ollama model.");
  const key = "ollama:" + endpoint("ollama") + ":" + model;
  const bucket = cacheBucket(request);
  const cached = bucket?.get(key);
  if (cached && cached.expires > Date.now()) return;

  const probe = () =>
    get("ollama", "/api/show", request, signal, {
      model,
    });
  let info;
  try {
    info = await probe();
  } catch {
    if (serviceStarter && !signal?.aborted) {
      const started = await serviceStarter("ollama", {
        request,
        signal,
        currentUrl: endpoint("ollama"),
      }).catch(() => null);
      if (started) info = await probe().catch(() => null);
    }
    if (!info)
      throw Error(
        "Start Ollama and install " + model + " before sending a screenshot.",
      );
  }
  if (info?.remote_host || info?.remote_model)
    throw Error("Ollama cloud models are disabled in local mode.");
  if (
    !Array.isArray(info?.capabilities) ||
    !info.capabilities.includes("vision")
  )
    throw Error("Choose an installed Ollama model with vision support.");
  bucket?.set("ollama:" + endpoint("ollama") + ":" + model, {
    value: true,
    expires: Date.now() + metadataCacheTtl,
  });
}
async function ready(name, request = fetch, signal) {
  if (name === "whisper" && packaged) {
    // Never look for another speech server when this installation is damaged.
    if (packaged.incomplete)
      throw new WhisperUnavailable(
        "Part of Loft’s voice is missing. Install Loft again to use it. You can still type.",
      );
    const url = await packaged.start().catch(() => {
      throw new WhisperUnavailable(
        "Voice couldn’t start. Try again, or reopen Loft. You can still type.",
      );
    });
    signal?.throwIfAborted();
    return url;
  }
  let health;
  try {
    health = await get(name, "/health", request, signal);
  } catch (error) {
    if (name !== "whisper") health = null;
    else {
      if (serviceStarter && !signal?.aborted) {
        const started = await serviceStarter("whisper", {
          request,
          signal,
          currentUrl: endpoint("whisper"),
        }).catch(() => null);
        if (started) return started;
      }
      signal?.throwIfAborted();
      if (error instanceof WhisperUnavailable) throw error;
      if (error instanceof SyntaxError) throw new WhisperUnavailable();
      throw new WhisperUnavailable(
        error.name === "TimeoutError"
          ? "whisper-server at {url} timed out. Wait for the model to load, then refresh."
          : "Cannot reach whisper-server at {url}. Start it on this computer. You can still type.",
      );
    }
  }
  if (name === "whisper") {
    if (health?.status === "ok") return endpoint("whisper");
    if (serviceStarter && !signal?.aborted) {
      const started = await serviceStarter("whisper", {
        request,
        signal,
        currentUrl: endpoint("whisper"),
      }).catch(() => null);
      if (started) return started;
    }
    throw new WhisperUnavailable();
  }
  if (
    health?.status !== "ok" ||
    (name === "minicpm" &&
      (health.engine !== "comni" || health.loft_local !== true))
  ) {
    throw Error(
      "Start Studio’s loopback-only MiniCPM server on " +
        endpoint(name) +
        " first. See the local setup guide.",
    );
  }
}
// Only probe metadata when someone asks for a local recommendation. Listing
// tags alone cannot tell us whether a model is installed and vision-capable.
async function localSetup(request = fetch) {
  const [ollama, studio, speech] = await Promise.all([
    discover("ollama", request, false),
    discover("studio", request, false),
    whisperReady(request),
  ]);
  const preferred = ["qwen3-vl:2b-instruct", "qwen3-vl:4b-instruct"];
  const tags = [
    ...new Set([
      ...preferred.filter((id) => ollama.models.includes(id)),
      ...ollama.models,
    ]),
  ];
  // Keep the original concurrency and time budget across all batches.
  const deadline = AbortSignal.timeout(probeTimeout);
  const batchSize = 4;
  let model;
  for (let i = 0; i < tags.length && !deadline.aborted; i += batchSize) {
    const batch = tags.slice(i, i + batchSize);
    const checked = await Promise.allSettled(
      batch.map((id) => verifyOllama(id, request, deadline)),
    );
    model = batch.find((_, i) => checked[i].status === "fulfilled");
    if (model) break;
  }
  return {
    speech,
    ollama: model || "",
    studio: studio.models[0] || "",
  };
}
function whisperReady(request) {
  return ready("whisper", request).then(
    () => true,
    () => false,
  );
}
async function discover(provider, request = fetch, checkSpeech = true) {
  if (!["ollama", "studio", "minicpm"].includes(provider))
    throw Error("Unknown local provider.");
  const speech = provider !== "minicpm" && checkSpeech && whisperReady(request);
  const result = { models: [], error: "" };
  try {
    if (provider === "studio") result.models = [await studioModel(request)];
    else if (provider === "ollama") {
      let list;
      try {
        list = await get("ollama", "/api/tags", request);
      } catch (err) {
        if (!serviceStarter) throw err;
        const started = await serviceStarter("ollama", {
          request,
          currentUrl: endpoint("ollama"),
        }).catch(() => null);
        if (!started) throw err;
        list = await get("ollama", "/api/tags", request);
      }
      const models = Array.isArray(list?.models) ? list.models : [];
      result.models = models
        .filter(
          (m) =>
            m &&
            typeof m === "object" &&
            localModel(m.name) &&
            !m.remote_host &&
            !m.remote_model,
        )
        .map((m) => m.name);
      if (!result.models.length)
        result.error = "Install a local vision model in Ollama.";
    } else await ready("minicpm", request);
  } catch (e) {
    result.error =
      provider === "ollama"
        ? "Start Ollama to list installed models."
        : e.message;
  }
  return {
    ...result,
    speech: provider === "minicpm" ? !result.error : await speech,
  };
}
// Short utterances in these scripts are prone to homophones and romanization.
// Use nouns only. An echoed hint must never be an executable command.
const vocabulary = {
  ar: "الحاسوب، الآلة الحاسبة، المتصفح، البريد، الإعدادات، التقويم.",
  hi: "डेस्कटॉप, कैलकुलेटर, ब्राउज़र, ईमेल, सेटिंग्स, कैलेंडर।",
  ja: "デスクトップ、電卓、ブラウザ、メール、設定、カレンダー。",
  ko: "데스크톱, 계산기, 브라우저, 메일, 설정, 달력.",
};
// A request that hit its own deadline, not a turn the person cancelled.
// The message reports the limit, so it can't drift from the timer.
function timeoutError(error, signal, ms, text, tr) {
  if (error?.name !== "TimeoutError" || signal?.aborted) return error;
  const values = { seconds: ms / 1000 };
  return Error(tr ? tr(text, values) : translate("en", text, values), {
    cause: error,
  });
}
const whisperTimeout = 30000;
async function transcribe(wav, request, signal, language, tr) {
  const token = whisperLanguage(language);
  if (!token)
    throw Error(
      "Whisper has no speech model for this language. Type a command or choose another connection.",
    );
  // Start the server before the time limit for this clip begins.
  const server = packaged;
  const url = server
    ? await ready("whisper", request, signal)
    : serviceStarter
      ? (await ready("whisper", request, signal)) || endpoint("whisper")
      : endpoint("whisper");
  const form = new FormData();
  form.append(
    "file",
    new Blob([Buffer.from(wav.split(",")[1], "base64")], { type: "audio/wav" }),
    "command.wav",
  );
  form.append("response_format", "json");
  form.append("temperature", "0");
  form.append("language", token);
  form.append("translate", "false");
  const hint = vocabulary[token];
  if (hint) form.append("prompt", hint);
  const requestSignal = AbortSignal.any([
    signal,
    AbortSignal.timeout(whisperTimeout),
  ]);
  const timeout = (error) =>
    timeoutError(
      error,
      signal,
      whisperTimeout,
      "Local Whisper took more than {seconds} seconds. Try a shorter command or a smaller Whisper model.",
      tr,
    );
  const startedAt = Date.now();
  const res = await request(url + "/inference", {
    method: "POST",
    body: form,
    redirect: "error",
    signal: requestSignal,
  }).catch((error) => {
    if (signal?.aborted) {
      log.debug("Whisper inference aborted");
    } else {
      log.warn("Whisper inference failed", {
        error: error?.message || String(error),
      });
    }
    if (error.message === "fetch failed")
      throw Error(
        server
          ? "Voice stopped unexpectedly. Try again."
          : "Local Whisper disconnected. Restart whisper-server and try again.",
      );
    throw timeout(error);
  });
  if (!res.ok)
    throw Error("Local speech recognition failed. Check whisper-server.");
  const data = await res.json().catch((error) => {
    if (requestSignal.aborted || error?.name === "TimeoutError")
      throw timeout(requestSignal.reason ?? error);
    throw Error("Local speech recognition failed. Check whisper-server.");
  });
  const text = data?.text;
  if (typeof text !== "string") throw Error("Missing local transcript.");
  log.debug("Whisper transcription completed", {
    ms: Date.now() - startedAt,
    language: token,
    chars: text.trim().length,
  });
  const trimmed = text
    .trim()
    .replace(/[.!?。]+$/u, "")
    .trim();
  if (hint && hint.replace(/[.。]+$/u, "") === trimmed) return "";
  return /^(?:\[.*\]|\(.*\)|♪.*|you|thank you|thanks for watching)$/i.test(
    trimmed,
  )
    ? ""
    : trimmed;
}
module.exports = {
  WhisperUnavailable,
  usePackagedWhisper,
  useServiceStarter,
  setServiceEndpoint,
  clearServiceEndpoints,
  studioId,
  endpoint,
  localModel,
  ready,
  discover,
  localSetup,
  studioModel,
  verifyOllama,
  clearLocalCache,
  transcribe,
  timeoutError,
};
