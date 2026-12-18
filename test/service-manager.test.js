const { test } = require("node:test");
const assert = require("node:assert/strict");
const { EventEmitter } = require("node:events");
const fs = require("node:fs");
const net = require("node:net");
const os = require("node:os");
const path = require("node:path");
const {
  findAvailablePort,
  isPortAvailable,
  sanitizeChildEnv,
  ServiceManager,
} = require("../app/service-manager");
const {
  clearServiceEndpoints,
  discover,
  endpoint,
  ready,
  transcribe,
  useServiceStarter,
  verifyOllama,
} = require("../app/local-services");

const wav = "data:audio/wav;base64,UklGRg==";

function listenOnPort(port = 0) {
  return new Promise((resolve, reject) => {
    const server = net.createServer();
    server.once("error", reject);
    server.listen(port, "127.0.0.1", () => resolve(server));
  });
}

function closeServer(server) {
  return new Promise((resolve) => server.close(() => resolve()));
}

function ok(data) {
  return {
    ok: true,
    json: async () => data,
    arrayBuffer: async () => new ArrayBuffer(0),
  };
}

test("findAvailablePort uses free preferred port, skips occupied TCP ports, and falls back to ephemeral port", async (t) => {
  const occupied = await listenOnPort(0);
  t.after(() => closeServer(occupied));
  const { port: p1 } = occupied.address();

  const free = await findAvailablePort(p1 + 1);
  assert.equal(await isPortAvailable(p1), false);
  assert.equal(free, p1 + 1);

  const skipped = await findAvailablePort(p1);
  assert.notEqual(skipped, p1);
  assert.equal(await isPortAvailable(skipped), true);

  const second = await listenOnPort(0);
  t.after(() => closeServer(second));
  const { port: p2 } = second.address();
  const ephemeral = await findAvailablePort(p2, { maxTries: 1 });
  assert.notEqual(ephemeral, p2);
  assert(ephemeral > 0);
});

test("sanitizeChildEnv strips provider secrets while preserving non-secret env vars", () => {
  const clean = sanitizeChildEnv({
    PATH: "/usr/bin",
    GEMINI_API_KEY: "AIzaSecret",
    OPENAI_API_KEY: "sk-proj-secret",
    OPENROUTER_API_KEY: "sk-or-secret",
    DEEPSEEK_API_KEY: "ds-secret",
    AI_GATEWAY_API_KEY: "vc-secret",
    TRUSTEDROUTER_API_KEY: "tr-secret",
    LOFT_CUSTOM_API_KEY: "gw-secret",
    LOFT_TEST_TOKEN: "tok-secret",
    LOFT_CUSTOM_SECRET: "sec",
  });
  assert.equal(clean.PATH, "/usr/bin");
  for (const key of [
    "GEMINI_API_KEY",
    "OPENAI_API_KEY",
    "OPENROUTER_API_KEY",
    "DEEPSEEK_API_KEY",
    "AI_GATEWAY_API_KEY",
    "TRUSTEDROUTER_API_KEY",
    "LOFT_CUSTOM_API_KEY",
    "LOFT_TEST_TOKEN",
    "LOFT_CUSTOM_SECRET",
  ]) {
    assert.equal(Object.hasOwn(clean, key), false, key);
  }
});

test("ServiceManager reuses already-running Ollama without spawning", async (t) => {
  t.after(() => {
    useServiceStarter(null);
    clearServiceEndpoints();
  });
  const occupied = await listenOnPort(0);
  t.after(() => closeServer(occupied));
  const busyPort = occupied.address().port;

  let spawned = 0;
  const manager = new ServiceManager({
    env: { LOFT_OLLAMA_PORT: String(busyPort), PATH: "/bin" },
    existsSync: () => true,
    spawn: () => {
      spawned++;
      throw Error("Should not spawn");
    },
    request: async (url) => {
      if (url === `http://127.0.0.1:${busyPort}/api/tags`)
        return ok({ models: [{ name: "qwen3-vl:2b-instruct" }] });
      throw Error("Unexpected URL " + url);
    },
  });
  t.after(() => manager.close());

  const url = await manager.ensure("ollama");
  assert.equal(url, `http://127.0.0.1:${busyPort}`);
  assert.equal(spawned, 0);
});

test("ServiceManager auto-starts Ollama on an alternate free port, coalesces, restarts on exit, and integrates with local-services", async (t) => {
  t.after(() => {
    useServiceStarter(null);
    clearServiceEndpoints();
  });
  const occupied = await listenOnPort(0);
  t.after(() => closeServer(occupied));
  const busyPort = occupied.address().port;

  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "loft-svc-ollama-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const ollamaBin = path.join(dir, "ollama");
  fs.writeFileSync(ollamaBin, "");

  const launches = [];
  const activeUrls = new Set();
  const manager = new ServiceManager({
    platform: "linux",
    env: {
      PATH: dir,
      GEMINI_API_KEY: "AIzaSecret",
      LOFT_OLLAMA_PORT: String(busyPort),
    },
    onEndpoint: (service, url) =>
      url
        ? require("../app/local-services").setServiceEndpoint(service, url)
        : require("../app/local-services").setServiceEndpoint(service, null),
    spawn: (binary, args, options) => {
      const child = new EventEmitter();
      child.stdin = Object.assign(new EventEmitter(), { end() {} });
      child.kill = () => {
        child.killed = true;
        activeUrls.delete("http://" + options.env.OLLAMA_HOST);
      };
      launches.push({ binary, args, options, child });
      activeUrls.add("http://" + options.env.OLLAMA_HOST);
      return child;
    },
    request: async (url, options = {}) => {
      const origin = new URL(url).origin;
      if (!activeUrls.has(origin)) throw new TypeError("fetch failed");
      if (url.endsWith("/api/tags"))
        return ok({ models: [{ name: "qwen3-vl:2b-instruct" }] });
      if (url.endsWith("/api/show")) {
        const body = JSON.parse(options.body);
        assert.equal(body.model, "qwen3-vl:2b-instruct");
        return ok({ capabilities: ["vision"] });
      }
      throw Error("Unexpected URL: " + url);
    },
  });
  t.after(() => manager.close());
  useServiceStarter((svc, opts) => manager.ensure(svc, opts));

  // Coalesce concurrent requests via ensure and local-services
  const [disc, urlA, urlB] = await Promise.all([
    discover("ollama", manager.request, false),
    manager.ensure("ollama"),
    manager.ensure("ollama"),
  ]);
  assert.equal(launches.length, 1);
  assert.equal(urlA, urlB);
  assert.notEqual(urlA, `http://127.0.0.1:${busyPort}`);
  assert.equal(launches[0].binary, ollamaBin);
  assert.deepEqual(launches[0].args, ["serve"]);
  assert.equal(launches[0].options.env.GEMINI_API_KEY, undefined);
  assert.equal(endpoint("ollama"), urlA);
  assert.deepEqual(disc.models, ["qwen3-vl:2b-instruct"]);

  await verifyOllama("qwen3-vl:2b-instruct", manager.request);

  // Simulate crash/exit -> transparent restart on next ensure
  activeUrls.clear();
  launches[0].child.emit("exit", 1);
  const restarted = await manager.ensure("ollama");
  assert.equal(launches.length, 2);
  assert.equal(endpoint("ollama"), restarted);

  manager.close();
  assert.equal(launches[1].child.killed, true);
  assert.equal(endpoint("ollama"), "http://127.0.0.1:11434");
});

test("ServiceManager auto-starts Whisper on a free port, retries after early exit, and integrates with transcribe()", async (t) => {
  t.after(() => {
    useServiceStarter(null);
    clearServiceEndpoints();
  });
  const occupied = await listenOnPort(0);
  t.after(() => closeServer(occupied));
  const busyPort = occupied.address().port;

  const root = fs.mkdtempSync(path.join(os.tmpdir(), "loft-svc-whisper-"));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  const targetDir = path.join(root, "vendor", "whisper", "linux-x64");
  fs.mkdirSync(targetDir, { recursive: true });
  const binPath = path.join(targetDir, "whisper-server");
  const modelPath = path.join(targetDir, "ggml-base-q5_1.bin");
  fs.writeFileSync(binPath, "");
  fs.writeFileSync(modelPath, "fixture");

  const launches = [];
  let runningUrl = null;
  const manager = new ServiceManager({
    vendorDir: path.join(root, "vendor"),
    userDataDir: path.join(root, "user"),
    platform: "linux",
    arch: "x64",
    env: {
      PATH: "",
      OPENAI_API_KEY: "sk-proj-secret",
      LOFT_WHISPER_PORT: String(busyPort),
    },
    onEndpoint: (service, url) =>
      require("../app/local-services").setServiceEndpoint(service, url),
    spawn: (binary, args, options) => {
      const child = new EventEmitter();
      child.stdin = Object.assign(new EventEmitter(), { end() {} });
      child.kill = () => {
        child.killed = true;
        runningUrl = null;
      };
      const attempt = launches.length;
      const port = args[args.indexOf("--port") + 1];
      const reqPath = args[args.indexOf("--request-path") + 1];
      const fullUrl = `http://127.0.0.1:${port}${reqPath}`;
      launches.push({ binary, args, options, child, fullUrl });
      if (attempt === 0) {
        // First attempt simulates bind race / immediate exit -> retry picks a fresh port
        setImmediate(() => child.emit("exit", 1));
      } else {
        runningUrl = fullUrl;
      }
      return child;
    },
    request: async (url) => {
      if (!runningUrl || !url.startsWith(runningUrl))
        throw new TypeError("fetch failed");
      if (url.endsWith("/health")) return ok({ status: "ok" });
      if (url.endsWith("/inference")) return ok({ text: "Scroll down." });
      throw Error("Unexpected URL: " + url);
    },
  });
  t.after(() => manager.close());
  useServiceStarter((svc, opts) => manager.ensure(svc, opts));

  const transcript = await transcribe(
    wav,
    manager.request,
    new AbortController().signal,
    "en",
  );
  assert.equal(transcript, "Scroll down");
  assert.equal(launches.length, 2);
  assert.notEqual(
    launches[1].args[launches[1].args.indexOf("--port") + 1],
    String(busyPort),
  );
  assert.notEqual(
    launches[0].args[launches[0].args.indexOf("--port") + 1],
    launches[1].args[launches[1].args.indexOf("--port") + 1],
  );
  assert.equal(launches[1].options.cwd, targetDir);
  assert.equal(launches[1].options.env.OPENAI_API_KEY, undefined);
  assert.equal(endpoint("whisper"), runningUrl);
  assert.match(runningUrl, /^http:\/\/127\.0\.0\.1:\d+\/[a-f0-9]{32}$/);
  assert.equal(await ready("whisper", manager.request), runningUrl);
});

test("ServiceManager returns null when whisper binary or model is missing", async (t) => {
  const emptyRoot = fs.mkdtempSync(path.join(os.tmpdir(), "loft-svc-empty-"));
  t.after(() => fs.rmSync(emptyRoot, { recursive: true, force: true }));
  const manager = new ServiceManager({
    vendorDir: path.join(emptyRoot, "vendor"),
    userDataDir: path.join(emptyRoot, "user"),
    env: { PATH: "" },
    existsSync: () => false,
    request: async () => {
      throw Error("offline");
    },
  });
  t.after(() => manager.close());
  assert.equal(await manager.ensure("whisper"), null);
  assert.equal(await manager.ensure("ollama"), null);
});
