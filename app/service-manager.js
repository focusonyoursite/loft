const childProcess = require("node:child_process");
const { randomBytes } = require("node:crypto");
const fs = require("node:fs");
const { createServer } = require("node:net");
const path = require("node:path");
const { setTimeout: delay } = require("node:timers/promises");
const { createLogger, sanitizeUrl } = require("./logger");

const log = createLogger("service");

const defaultPorts = {
  whisper: 8178,
  ollama: 11434,
  studio: 8080,
  minicpm: 9060,
};

const secretKeys = new Set([
  "GEMINI_API_KEY",
  "OPENAI_API_KEY",
  "OPENROUTER_API_KEY",
  "DEEPSEEK_API_KEY",
  "AI_GATEWAY_API_KEY",
  "TRUSTEDROUTER_API_KEY",
  "LOFT_CUSTOM_API_KEY",
]);

function isPortAvailable(port, host = "127.0.0.1") {
  if (!Number.isInteger(port) || port < 1 || port > 65535)
    return Promise.resolve(false);
  return new Promise((resolve) => {
    const server = createServer();
    server.unref();
    server.once("error", () => resolve(false));
    server.listen(port, host, () => {
      server.close(() => resolve(true));
    });
  });
}

function ephemeralPort(host = "127.0.0.1") {
  return new Promise((resolve, reject) => {
    const server = createServer();
    server.unref();
    server.once("error", reject);
    server.listen(0, host, () => {
      const address = server.address();
      const port = typeof address === "object" && address ? address.port : 0;
      server.close(() => resolve(port));
    });
  });
}

async function findAvailablePort(
  preferredPort = 0,
  { host = "127.0.0.1", maxTries = 20 } = {},
) {
  if (Number.isInteger(preferredPort) && preferredPort > 0) {
    for (let offset = 0; offset < maxTries; offset++) {
      const candidate = preferredPort + offset;
      if (candidate > 65535) break;
      if (await isPortAvailable(candidate, host)) return candidate;
    }
  }
  return ephemeralPort(host);
}

function sanitizeChildEnv(env = process.env) {
  const clean = { ...env };
  for (const key of Object.keys(clean)) {
    if (secretKeys.has(key) || /^LOFT_.*(?:KEY|TOKEN|SECRET)$/i.test(key))
      delete clean[key];
  }
  return clean;
}

class ServiceManager {
  constructor({
    userDataDir = "",
    vendorDir = "",
    platform = process.platform,
    arch = process.arch,
    env = process.env,
    spawn = childProcess.spawn,
    existsSync = fs.existsSync,
    readdirSync = fs.readdirSync,
    findPort = findAvailablePort,
    request = (...args) => globalThis.fetch(...args),
    onEndpoint = null,
    timeout = 15000,
    whisperTimeout = 60000,
  } = {}) {
    Object.assign(this, {
      userDataDir,
      vendorDir,
      platform,
      arch,
      env,
      spawn,
      existsSync,
      readdirSync,
      findPort,
      request,
      onEndpoint,
      timeout,
      whisperTimeout,
    });
    this.children = new Map();
    this.urls = new Map();
    this.starting = new Map();
    this.closed = false;
  }

  preferredPort(service) {
    const upper = service.toUpperCase();
    const raw =
      this.env["LOFT_" + upper + "_PORT"] || String(defaultPorts[service] || 0);
    const parsed = Number(raw);
    return Number.isInteger(parsed) && parsed > 0 && parsed <= 65535
      ? parsed
      : defaultPorts[service] || 0;
  }

  findExecutable(names, extraDirs = []) {
    const sep = this.platform === "win32" ? ";" : ":";
    const pathDirs = String(this.env.PATH || this.env.Path || "")
      .split(sep)
      .filter(Boolean);
    for (const dir of [...pathDirs, ...extraDirs.filter(Boolean)]) {
      for (const name of names) {
        const candidate = path.join(dir, name);
        if (this.existsSync(candidate)) return candidate;
      }
    }
    return null;
  }

  findOllama() {
    if (this.env.OLLAMA_BIN && this.existsSync(this.env.OLLAMA_BIN))
      return this.env.OLLAMA_BIN;
    const names = this.platform === "win32" ? ["ollama.exe"] : ["ollama"];
    const extraDirs =
      this.platform === "win32"
        ? [
            this.env.LOCALAPPDATA
              ? path.join(this.env.LOCALAPPDATA, "Programs", "Ollama")
              : "",
            this.env.ProgramFiles
              ? path.join(this.env.ProgramFiles, "Ollama")
              : "",
          ]
        : this.platform === "darwin"
          ? [
              "/usr/local/bin",
              "/opt/homebrew/bin",
              "/Applications/Ollama.app/Contents/Resources",
            ]
          : ["/usr/local/bin", "/usr/bin"];
    return this.findExecutable(names, extraDirs);
  }

  findModelFile(dir) {
    const preferred = path.join(dir, "ggml-base-q5_1.bin");
    if (this.existsSync(preferred)) return "ggml-base-q5_1.bin";
    try {
      const entries = this.readdirSync(dir);
      return (
        entries.find(
          (name) => name.startsWith("ggml-") && name.endsWith(".bin"),
        ) || null
      );
    } catch {
      return null;
    }
  }

  findWhisper() {
    const osTag =
      this.platform === "darwin"
        ? "mac"
        : this.platform === "win32"
          ? "win"
          : "linux";
    const target = osTag + "-" + this.arch;
    const candidateDirs = [
      this.vendorDir ? path.join(this.vendorDir, "whisper", target) : "",
      this.userDataDir ? path.join(this.userDataDir, "whisper") : "",
    ].filter(Boolean);
    const binaryName =
      this.platform === "win32" ? "whisper-server.exe" : "whisper-server";

    for (const dir of candidateDirs) {
      const bin = path.join(dir, binaryName);
      if (this.existsSync(bin)) {
        const modelFile = this.findModelFile(dir);
        if (modelFile) return { binary: bin, modelDir: dir, modelFile };
      }
    }

    const bin = this.findExecutable([binaryName]);
    if (bin) {
      for (const dir of candidateDirs) {
        const modelFile = this.findModelFile(dir);
        if (modelFile) return { binary: bin, modelDir: dir, modelFile };
      }
    }
    return null;
  }

  async healthy(service, url, request = this.request, signal) {
    if (!url) return false;
    try {
      const timeoutSignal = AbortSignal.timeout(2000);
      const combined = signal
        ? AbortSignal.any([signal, timeoutSignal])
        : timeoutSignal;
      const endpointPath = service === "ollama" ? "/api/tags" : "/health";
      const res = await request(url + endpointPath, {
        redirect: "error",
        signal: combined,
      });
      if (!res?.ok) return false;
      const data = await res.json().catch(() => null);
      if (service === "ollama") return Array.isArray(data?.models);
      return data?.status === "ok";
    } catch {
      return false;
    }
  }

  async ensure(service, { request = this.request, signal, currentUrl } = {}) {
    if (this.closed || !["ollama", "whisper"].includes(service)) return null;

    const cached = this.urls.get(service);
    if (cached && (await this.healthy(service, cached, request, signal)))
      return cached;
    if (cached && !this.children.has(service)) this.urls.delete(service);

    const probeUrl =
      currentUrl || "http://127.0.0.1:" + this.preferredPort(service);
    if (await this.healthy(service, probeUrl, request, signal)) {
      log.debug("Reusing running local service", {
        service,
        url: sanitizeUrl(probeUrl),
      });
      this.urls.set(service, probeUrl);
      this.onEndpoint?.(service, probeUrl);
      return probeUrl;
    }
    signal?.throwIfAborted();

    let pending = this.starting.get(service);
    if (!pending) {
      pending = this.startService(service, request, signal).finally(() => {
        if (this.starting.get(service) === pending)
          this.starting.delete(service);
      });
      this.starting.set(service, pending);
    }
    return pending;
  }

  async startService(service, request, signal) {
    const basePort = this.preferredPort(service);
    for (let attempt = 0; attempt < 3 && !this.closed; attempt++) {
      signal?.throwIfAborted();
      const wantedPort = attempt === 0 ? basePort : basePort + attempt + 1;
      const port = await this.findPort(wantedPort);
      if (port !== wantedPort) {
        log.info("Preferred port busy; selected alternate free port", {
          service,
          preferredPort: wantedPort,
          chosenPort: port,
        });
      }
      if (this.closed) return null;

      let binary, args, cwd, env, stdio, url;
      if (service === "ollama") {
        binary = this.findOllama();
        if (!binary) {
          log.warn("Ollama binary not found; cannot auto-start");
          return null;
        }
        args = ["serve"];
        env = {
          ...sanitizeChildEnv(this.env),
          OLLAMA_HOST: "127.0.0.1:" + port,
        };
        stdio = ["ignore", "ignore", "ignore"];
        url = "http://127.0.0.1:" + port;
      } else {
        const info = this.findWhisper();
        if (!info) {
          log.warn("Whisper binary or model not found; cannot auto-start");
          return null;
        }
        binary = info.binary;
        const secretPath = "/" + randomBytes(16).toString("hex");
        args = [
          "--host",
          "127.0.0.1",
          "--port",
          String(port),
          "--request-path",
          secretPath,
          "--model",
          info.modelFile,
        ];
        cwd = info.modelDir;
        env = sanitizeChildEnv(this.env);
        if (this.platform === "linux") {
          env.LD_LIBRARY_PATH = [info.modelDir, env.LD_LIBRARY_PATH]
            .filter(Boolean)
            .join(":");
        }
        stdio = ["pipe", "ignore", "ignore"];
        url = "http://127.0.0.1:" + port + secretPath;
      }

      const startedAt = Date.now();
      log.info("Starting local service", {
        service,
        binary: path.basename(binary),
        port,
        attempt: attempt + 1,
      });
      const launched = await this.launchChild(service, {
        binary,
        args,
        cwd,
        env,
        stdio,
        url,
        request,
        signal,
      });
      if (launched.ok) {
        log.info("Local service ready", {
          service,
          url: sanitizeUrl(url),
          ms: Date.now() - startedAt,
        });
        return url;
      }
      log.warn("Local service launch attempt failed", {
        service,
        port,
        attempt: attempt + 1,
        fatal: launched.fatal,
      });
      if (launched.fatal) return null;
    }
    return null;
  }

  async launchChild(
    service,
    { binary, args, cwd, env, stdio, url, request, signal },
  ) {
    let child;
    try {
      child = this.spawn(binary, args, {
        ...(cwd ? { cwd } : {}),
        env,
        windowsHide: true,
        stdio,
      });
    } catch {
      return { ok: false, fatal: false };
    }
    child.stdin?.on("error", () => {});

    const controller = new AbortController();
    const waitLimit =
      service === "whisper" ? this.whisperTimeout : this.timeout;
    const combinedSignal = signal
      ? AbortSignal.any([
          controller.signal,
          signal,
          AbortSignal.timeout(waitLimit),
        ])
      : AbortSignal.any([controller.signal, AbortSignal.timeout(waitLimit)]);

    let exitedEarly = false;
    let spawnError = false;
    const exitPromise = new Promise((_, reject) => {
      const fail = (err) => {
        exitedEarly = true;
        controller.abort(err);
        reject(err);
      };
      child.once("error", (err) => {
        spawnError = true;
        fail(err);
      });
      child.once("exit", (code) =>
        fail(Error(service + " exited with " + code)),
      );
    });
    exitPromise.catch(() => {});

    const poll = async () => {
      while (!combinedSignal.aborted && !this.closed && !exitedEarly) {
        if (await this.healthy(service, url, request, combinedSignal))
          return true;
        await delay(100, undefined, { signal: combinedSignal }).catch(() => {});
      }
      throw combinedSignal.reason || Error("Service did not become healthy.");
    };

    try {
      await Promise.race([exitPromise, poll()]);
    } catch (error) {
      controller.abort();
      try {
        child.stdin?.end();
      } catch {}
      try {
        child.kill();
      } catch {}
      const timedOut =
        error?.name === "TimeoutError" || signal?.aborted || this.closed;
      return { ok: false, fatal: Boolean(timedOut || spawnError) };
    }

    if (this.closed || exitedEarly) {
      try {
        child.stdin?.end();
      } catch {}
      try {
        child.kill();
      } catch {}
      return { ok: false, fatal: true };
    }

    this.children.set(service, child);
    this.urls.set(service, url);
    this.onEndpoint?.(service, url);
    child.once("exit", (code) => {
      if (this.children.get(service) === child) {
        log.warn("Local service exited unexpectedly", { service, code });
        this.children.delete(service);
        this.urls.delete(service);
        this.onEndpoint?.(service, null);
      }
    });
    return { ok: true, fatal: false };
  }

  close() {
    this.closed = true;
    for (const [service, child] of this.children.entries()) {
      log.info("Stopping local service", { service });
      try {
        child.stdin?.end();
      } catch {}
      try {
        child.kill();
      } catch {}
      this.onEndpoint?.(service, null);
    }
    this.children.clear();
    this.urls.clear();
    this.starting.clear();
  }
}

module.exports = {
  findAvailablePort,
  isPortAvailable,
  sanitizeChildEnv,
  ServiceManager,
};
