const test = require("node:test");
const assert = require("node:assert/strict");
const { setImmediate: tick } = require("node:timers/promises");
const { detectHardware, hardwareProfile } = require("../app/hardware");
const { ModelServer } = require("../app/on-device");
const {
  local,
  LocalCommands,
  withoutCommandPrefix,
  googleUrls,
  directTarget,
  isScreenQuestion,
  validate,
} = require("../app/commands");
const { chord } = require("../app/linux");
const { tryFastAction, normalizeLabel } = require("../app/fast-action");
const { Guard } = require("../app/controls/guard");
const { Access } = require("../app/controls/platform");
const {
  endpoint,
  studioModel,
  verifyOllama,
  clearLocalCache,
} = require("../app/local-services");
const LocalVision = require("../app/local-vision");
const {
  Speech,
  isLoud,
  defaultNoiseFloor,
  minNoiseFloor,
} = require("../app/speech");

const ok = (data) => ({
  ok: true,
  headers: new Headers({ "content-type": "application/json" }),
  json: async () => data,
});

function streamResponse(lines, contentType = "text/event-stream") {
  const encoder = new TextEncoder();
  const chunks = lines.map((line) => encoder.encode(line));
  let index = 0;
  return {
    ok: true,
    headers: new Headers({ "content-type": contentType }),
    body: {
      getReader() {
        return {
          async read() {
            if (index >= chunks.length) return { done: true, value: undefined };
            return { done: false, value: chunks[index++] };
          },
          async cancel() {},
          releaseLock() {},
        };
      },
    },
  };
}

test("detectHardware probes RAM, CPUs, platform, and optional nvidia-smi safely", () => {
  const gpu = detectHardware({
    totalmem: () => 16 * 2 ** 30,
    cpus: () => Array.from({ length: 12 }, () => ({})),
    platform: "linux",
    execFileSync: (bin, args, opts) => {
      assert.equal(bin, "nvidia-smi");
      assert.equal(opts.timeout, 800);
      assert.ok(args.includes("--query-gpu=memory.total"));
      return "4096\n";
    },
  });
  assert.deepEqual(gpu, {
    totalmemBytes: 16 * 2 ** 30,
    ramGB: 16,
    cpuCount: 12,
    threads: 6,
    platform: "linux",
    vramMB: 4096,
  });

  const noGpu = detectHardware({
    totalmem: () => 32 * 2 ** 30,
    cpus: () => Array.from({ length: 16 }, () => ({})),
    platform: "darwin",
    execFileSync: () => {
      throw Error("ENOENT");
    },
  });
  assert.equal(noGpu.vramMB, 0);
  assert.equal(noGpu.ramGB, 32);
  assert.equal(noGpu.threads, 8);
});

test("hardwareProfile selects compact-4gb, balanced-8gb, and workstation-16gb", () => {
  const compactGpu = hardwareProfile({ vramMB: 4096, ramGB: 16, cpuCount: 8 });
  assert.equal(compactGpu.id, "compact-4gb");
  assert.equal(compactGpu.maxImageEdge, 1024);
  assert.equal(compactGpu.jpegQuality, 0.72);
  assert.equal(compactGpu.ctxSize, 4096);
  assert.equal(compactGpu.gpuLayers, 20);
  assert.equal(compactGpu.threads, 4);
  assert.equal(compactGpu.recommendedOllama, "qwen3-vl:2b-instruct");

  const compactRam = hardwareProfile({ vramMB: 0, ramGB: 8, cpuCount: 4 });
  assert.equal(compactRam.id, "compact-4gb");

  const balancedGpu = hardwareProfile({
    vramMB: 8192,
    ramGB: 32,
    cpuCount: 12,
  });
  assert.equal(balancedGpu.id, "balanced-8gb");
  assert.equal(balancedGpu.maxImageEdge, 1280);
  assert.equal(balancedGpu.jpegQuality, 0.76);
  assert.equal(balancedGpu.ctxSize, 6144);
  assert.equal(balancedGpu.gpuLayers, 99);
  assert.equal(balancedGpu.recommendedOllama, "qwen3-vl:4b-instruct");

  const balancedRam = hardwareProfile({ vramMB: 0, ramGB: 16, cpuCount: 8 });
  assert.equal(balancedRam.id, "balanced-8gb");

  const workstation = hardwareProfile({
    vramMB: 16384,
    ramGB: 32,
    cpuCount: 16,
  });
  assert.equal(workstation.id, "workstation-16gb");
  assert.equal(workstation.maxImageEdge, 1440);
  assert.equal(workstation.jpegQuality, 0.78);
  assert.equal(workstation.ctxSize, 8192);
  assert.equal(workstation.gpuLayers, 99);
  assert.equal(workstation.recommendedOllama, "qwen3-vl:8b-instruct");

  const workstationUnified = hardwareProfile({
    vramMB: 0,
    ramGB: 32,
    cpuCount: 12,
  });
  assert.equal(workstationUnified.id, "workstation-16gb");
});

test("ModelServer applies hardware profile flags while preserving defaults", () => {
  const defaultArgs = new ModelServer("programs", "models").args(9, "/secret");
  assert.equal(defaultArgs[defaultArgs.indexOf("--ctx-size") + 1], "8192");
  assert.ok(!defaultArgs.includes("--flash-attn"));
  assert.ok(!defaultArgs.includes("--n-gpu-layers"));
  assert.ok(!defaultArgs.includes("--threads"));

  const profile = hardwareProfile({ vramMB: 4096, ramGB: 16, cpuCount: 8 });
  const profiledArgs = new ModelServer("programs", "models", { profile }).args(
    9,
    "/secret",
  );
  assert.equal(profiledArgs[profiledArgs.indexOf("--ctx-size") + 1], "4096");
  assert.equal(profiledArgs[profiledArgs.indexOf("--n-gpu-layers") + 1], "20");
  assert.ok(profiledArgs.includes("--flash-attn"));
  assert.equal(profiledArgs[profiledArgs.indexOf("--threads") + 1], "4");
  assert.ok(profiledArgs.includes("--offline"));
});

test("withoutCommandPrefix strips Loft and Dutch politeness prefixes", () => {
  assert.equal(withoutCommandPrefix("Hey Loft, open Chrome"), "open Chrome");
  assert.equal(withoutCommandPrefix("loft, scroll omlaag"), "scroll omlaag");
  assert.equal(
    withoutCommandPrefix("Hey Loft, kun je alsjeblieft open Chrome"),
    "open Chrome",
  );
  assert.equal(withoutCommandPrefix("Wil je venster links"), "venster links");
  assert.equal(withoutCommandPrefix("Alsjeblieft, kopieer"), "kopieer");
});

test("Tier 0 NL+EN commands cover scroll, apps, shortcuts, typing, and follow-ups", () => {
  let now = 0;
  const commands = new LocalCommands(() => now);
  for (const [input, expected] of [
    ["scroll omlaag", { action: "scroll", dy: 600 }],
    ["scroll naar beneden", { action: "scroll", dy: 600 }],
    ["naar beneden", { action: "scroll", dy: 600 }],
    ["scroll omhoog", { action: "scroll", dy: -600 }],
    ["scroll naar boven", { action: "scroll", dy: -600 }],
    ["naar boven", { action: "scroll", dy: -600 }],
    [
      "Hey Loft, kun je rekenmachine openen, alsjeblieft?",
      { action: "open", text: "calculator" },
    ],
    ["open bestanden", { action: "open", text: "files" }],
    ["open de verkenner", { action: "open", text: "files" }],
    ["open notities", { action: "open", text: "notes" }],
    ["open instellingen", { action: "open", text: "settings" }],
    ["open agenda", { action: "open", text: "calendar" }],
    ["open muziek", { action: "open", text: "music" }],
    ["typ Hallo wereld!", { action: "type", text: "Hallo wereld!" }],
  ]) {
    const step = commands.match(input, "nl");
    assert.deepEqual(step, expected, input);
    validate([step]);
  }
  assert.equal(local("typ   "), undefined);

  const down = commands.match("scroll omlaag", "nl");
  commands.completed(down);
  now += 5000;
  assert.deepEqual(commands.match("iets verder", "nl"), {
    action: "scroll",
    dy: 200,
  });
  commands.completed(down);
  assert.deepEqual(commands.match("nog iets verder", "nl"), {
    action: "scroll",
    dy: 200,
  });

  for (const [input, text] of [
    ["venster links", "meta+left"],
    ["snap left", "meta+left"],
    ["venster rechts", "meta+right"],
    ["snap right", "meta+right"],
    ["maximaliseer", "meta+up"],
    ["maximize", "meta+up"],
    ["kopieer", "primary+c"],
    ["copy", "primary+c"],
    ["plak", "primary+v"],
    ["paste", "primary+v"],
    ["alles selecteren", "primary+a"],
    ["ongedaan maken", "primary+z"],
    ["undo", "primary+z"],
    ["opnieuw", "primary+shift+z"],
    ["redo", "primary+shift+z"],
    ["sluit tab", "primary+w"],
    ["close tab", "primary+w"],
    ["nieuwe tab", "primary+t"],
    ["ververs", "primary+r"],
    ["refresh", "primary+r"],
    ["wissel venster", "alt+tab"],
    ["switch window", "alt+tab"],
  ]) {
    const step = local(input, "nl", "linux");
    assert.deepEqual(step, { action: "press", text }, input);
    validate([step]);
    chord(step.text);
  }
  assert.deepEqual(local("wissel venster", "nl", "darwin"), {
    action: "press",
    text: "primary+tab",
  });
  for (const name of ["vscode", "word", "excel", "teams"]) {
    assert.deepEqual(local("open " + name, "nl", "win32"), {
      action: "open",
      text: name,
    });
  }
});

test("Google AI Ultra allowlisted URLs are validated strictly and reject arbitrary URLs", () => {
  for (const [key, url] of Object.entries(googleUrls)) {
    const step = local("open " + key);
    assert.deepEqual(step, { action: "open_url", text: key, url });
    validate([step]);
  }
  for (const input of [
    "open https://evil.com",
    "open http://127.0.0.1:8080",
    "open the gemini folder",
  ]) {
    assert.equal(local(input), undefined, input);
  }
  for (const bad of [
    { action: "open_url", text: "https://evil.com" },
    { action: "open_url", text: "gemini", url: "https://evil.com" },
    { action: "open_url", text: "__proto__" },
  ]) {
    assert.throws(() => validate([bad]), /Unsupported URL/);
  }
  assert.deepEqual(
    validate([{ action: "open", text: "Gmail", effect: "none" }]),
    [
      {
        action: "open_url",
        text: "gmail",
        url: "https://mail.google.com",
        effect: "none",
      },
    ],
  );
  assert.deepEqual(
    validate([{ action: "open", text: "kladblok", effect: "none" }]),
    [{ action: "open", text: "notepad", effect: "none" }],
  );
  assert.deepEqual(
    validate([{ action: "open", text: "bureaublad", effect: "none" }]),
    [{ action: "open", text: "desktop", effect: "none" }],
  );
});

test("directTarget and isScreenQuestion classify commands accurately", () => {
  assert.deepEqual(directTarget("klik op Verzenden"), {
    action: "click",
    label: "Verzenden",
  });
  assert.deepEqual(directTarget("Hey Loft, dubbelklik op de Map"), {
    action: "double_click",
    label: "Map",
  });
  assert.deepEqual(directTarget("rechtsklik op het Bestand!"), {
    action: "right_click",
    label: "Bestand",
  });
  assert.deepEqual(directTarget("Click the Save button."), {
    action: "click",
    label: "Save button",
  });
  assert.deepEqual(directTarget("double click Settings"), {
    action: "double_click",
    label: "Settings",
  });
  assert.deepEqual(directTarget("right click Export"), {
    action: "right_click",
    label: "Export",
  });
  assert.equal(directTarget("click"), null);
  assert.equal(directTarget("scroll down"), null);
  assert.equal(directTarget("klik op " + "a".repeat(97)), null);

  for (const q of [
    "Wat staat er op het scherm?",
    "wat staat hier",
    "Hoeveel items staan er",
    "waar staat de knop",
    "Lees de foutmelding",
    "Vat samen",
    "What is the total",
    "How many tabs are open",
    "Where is the export button",
    "Summarize this page",
    "Explain this error",
    "Is this done?",
  ]) {
    assert.equal(isScreenQuestion(q), true, q);
  }
  for (const cmd of [
    "Open Chrome",
    "Click Save",
    "Scroll down",
    "Go down a bit on this page",
    "Open the Share menu",
    "",
  ]) {
    assert.equal(isScreenQuestion(cmd), false, cmd);
  }
});

test("tryFastAction resolves unambiguous normalized labels and preserves Guard approval", async () => {
  const bounds = { x: 0, y: 0, width: 1000, height: 1000 };
  const makeControl = (id, name, role = "button", x = 100) => ({
    id,
    role,
    name,
    x,
    y: 200,
    width: 100,
    height: 40,
  });

  // Unambiguous match with diacritic stripping + Guard approval enforced.
  const approved = [];
  const acted = [];
  const guard = new Guard({
    bounds: () => bounds,
    access: new Access({
      snapshot: () => ({
        window: "w1",
        controls: [
          makeControl("c1", "Café"),
          makeControl("c2", "Cancel", "button", 300),
        ],
      }),
      matches: () => true,
      press: () => true,
    }),
    read: async () => "frame-1",
    patchMatches: (a, b) => a === b,
    approve: async (proposal) => {
      approved.push(proposal.step);
      return true;
    },
    showLabel: () => {},
    delay: async () => {},
    reviewMode: () => "all",
  });

  assert.equal(normalizeLabel("  Café  "), "cafe");
  const res = await tryFastAction("klik op cafe", {
    guard,
    language: "nl",
    act: async (steps) => {
      await guard.before(steps[0], async () => {});
      acted.push(steps);
      return "ok";
    },
  });
  assert.equal(res.action, "click");
  assert.equal(res.item.name, "Café");
  assert.equal(approved.length, 1);
  assert.equal(acted.length, 1);
  assert.equal(guard.observation.map[0].name, "Café");

  // Guard rejects sensitive Delete button when user declines approval.
  const sensitiveGuard = new Guard({
    bounds: () => bounds,
    access: new Access({
      snapshot: () => ({
        window: "w1",
        controls: [makeControl("c1", "Delete")],
      }),
      matches: () => true,
      press: () => assert.fail("should never press when denied"),
    }),
    read: async () => "frame-1",
    patchMatches: (a, b) => a === b,
    approve: async () => false,
    showLabel: () => {},
    delay: async () => {},
    reviewMode: () => "matters",
  });
  await assert.rejects(
    tryFastAction("click Delete", {
      guard: sensitiveGuard,
      act: async (steps) => sensitiveGuard.before(steps[0], async () => {}),
    }),
    /cancelled/,
  );

  // Ambiguous (>1 matches), 0 matches, and failed matches() fall back cleanly (null).
  for (const scenario of [
    {
      controls: [
        makeControl("c1", "Save", "button", 100),
        makeControl("c2", "Save", "button", 300),
      ],
      matches: true,
    },
    { controls: [makeControl("c1", "Other")], matches: true },
    { controls: [makeControl("c1", "Save")], matches: false },
  ]) {
    const g = new Guard({
      bounds: () => bounds,
      access: new Access({
        snapshot: () => ({ window: "w1", controls: scenario.controls }),
        matches: () => scenario.matches,
      }),
      read: async () => "frame-1",
      patchMatches: () => true,
      approve: async () => true,
      showLabel: () => {},
    });
    const out = await tryFastAction("click Save", {
      guard: g,
      act: async () => assert.fail("must not act on missing/ambiguous/stale"),
    });
    assert.equal(out, null);
  }
});

test("local-services supports LOFT_*_PORT and 60s metadata TTL cache", async () => {
  assert.equal(
    endpoint("ollama", {
      LOFT_OLLAMA_PORT: "12345",
    }),
    "http://127.0.0.1:12345",
  );
  assert.equal(
    endpoint("ollama", { LOFT_OLLAMA_PORT: "11435" }),
    "http://127.0.0.1:11435",
  );
  assert.throws(
    () => endpoint("ollama", { LOFT_OLLAMA_PORT: "99999" }),
    /Invalid local port/,
  );

  clearLocalCache();
  let ollamaCalls = 0;
  let studioCalls = 0;
  const req = async (url) => {
    if (url.endsWith("/api/show")) {
      ollamaCalls++;
      return ok({ capabilities: ["vision"] });
    }
    if (url.endsWith("/v1/models")) {
      studioCalls++;
      return ok({
        data: [
          {
            id: "Qwen-VL",
            owned_by: "monstarx-studio",
            capabilities: { vision: true },
          },
        ],
      });
    }
    throw Error("unexpected");
  };

  await verifyOllama("qwen3-vl:2b-instruct", req);
  await verifyOllama("qwen3-vl:2b-instruct", req);
  assert.equal(ollamaCalls, 1);

  assert.equal(await studioModel(req), "Qwen-VL");
  assert.equal(await studioModel(req), "Qwen-VL");
  assert.equal(studioCalls, 1);

  clearLocalCache();
  await verifyOllama("qwen3-vl:2b-instruct", req);
  assert.equal(ollamaCalls, 2);
});

test("LocalVision streams SSE and NDJSON for dialogue/look and falls back to JSON", async () => {
  // SSE streaming for look() in "here" mode
  const sseChunks = [];
  const sseClient = new LocalVision(
    null,
    {
      provider: "here",
      model: "qwen3-vl-2b",
      preferences: "",
      server: async () => "http://127.0.0.1:1/secret",
      arm() {},
      cancel() {},
      status() {},
      frame: async () => "data:image/jpeg;base64,YWJj",
      act: async () => assert.fail("look must not act"),
      delta: (piece) => sseChunks.push(piece),
      done: (text) => sseChunks.push("DONE:" + text),
      error: (err) => assert.fail(err),
    },
    async (_url, opts) => {
      const body = JSON.parse(opts.body);
      assert.equal(body.stream, true);
      return streamResponse([
        'data: {"choices":[{"delta":{"content":"Het "}}]}\n\n',
        'data: {"choices":[{"delta":{"content":"werkt."},"finish_reason":"stop"}]}\n\n',
        "data: [DONE]\n\n",
      ]);
    },
  );
  await sseClient.ask("Wat staat er op het scherm?");
  assert.deepEqual(sseChunks, ["Het ", "werkt.", "DONE:Het werkt."]);

  // Ollama NDJSON streaming for dialogue
  const ndjsonChunks = [];
  const ndjsonClient = new LocalVision(
    null,
    {
      provider: "ollama",
      model: "qwen3-vl:2b-instruct",
      preferences: "",
      arm() {},
      cancel() {},
      status() {},
      frame: async () => assert.fail("dialogue needs no frame"),
      act: async () => {},
      delta: (piece) => ndjsonChunks.push(piece),
      done: (text) => ndjsonChunks.push("DONE:" + text),
      error: (err) => assert.fail(err),
    },
    async (url, opts) => {
      if (url.endsWith("/api/show")) return ok({ capabilities: ["vision"] });
      const body = JSON.parse(opts.body);
      assert.equal(body.stream, true);
      return streamResponse(
        [
          '{"message":{"content":"Hi "},"done":false}\n',
          '{"message":{"content":"there"},"done":true,"done_reason":"stop"}\n',
        ],
        "application/x-ndjson",
      );
    },
  );
  ndjsonClient.history = [
    { role: "user", content: "status?" },
    { role: "assistant", content: "Ready" },
  ];
  await ndjsonClient.ask("What did I just ask?");
  assert.deepEqual(ndjsonChunks, ["Hi ", "there", "DONE:Hi there"]);

  // JSON fallback when server replies with application/json despite stream: true
  const fallbackDone = [];
  const fallbackClient = new LocalVision(
    null,
    {
      provider: "here",
      model: "qwen3-vl-2b",
      preferences: "",
      server: async () => "http://127.0.0.1:1/secret",
      arm() {},
      cancel() {},
      status() {},
      frame: async () => "data:image/jpeg;base64,YWJj",
      act: async () => {},
      delta: () => {},
      done: (text) => fallbackDone.push(text),
      error: (err) => assert.fail(err),
    },
    async () =>
      ok({
        choices: [
          { finish_reason: "stop", message: { content: "Fallback OK" } },
        ],
      }),
  );
  await fallbackClient.ask("Explain this");
  assert.deepEqual(fallbackDone, ["Fallback OK"]);
});

test("LocalVision tracks lastFrameDigest and notes identical consecutive frames", async () => {
  const prompts = [];
  const replies = [
    { steps: [{ action: "scroll", dy: 300, effect: "none" }] },
    { answer: "Done" },
  ];
  const client = new LocalVision(
    null,
    {
      provider: "here",
      model: "qwen3-vl-2b",
      preferences: "",
      server: async () => "http://127.0.0.1:1/secret",
      arm() {},
      cancel() {},
      status() {},
      frame: async () => "data:image/jpeg;base64,SAME",
      act: async () => {},
      done() {},
      error: (err) => assert.fail(err),
    },
    async (_url, opts) => {
      const { messages } = JSON.parse(opts.body);
      prompts.push(messages.at(-1).content[1].text);
      return ok({
        choices: [
          {
            finish_reason: "stop",
            message: { content: JSON.stringify(replies.shift()) },
          },
        ],
      });
    },
  );
  await client.ask("Scroll the list");
  assert.equal(prompts.length, 2);
  assert.match(prompts[1], /unchanged from the previous frame/);
  assert.match(client.lastFrameDigest, /^[a-f0-9]{64}$/);
  client.close();
  assert.equal(client.lastFrameDigest, null);
});

test("Speech adapts noiseFloor via EMA with minNoiseFloor and uses 200ms local pause", async () => {
  const submitted = [];
  const speech = new Speech(
    () => {},
    (audio) => submitted.push(audio),
    undefined,
    16000,
  );
  assert.equal(speech.noiseFloor, defaultNoiseFloor);
  assert.equal(defaultNoiseFloor, 380 ** 2);
  assert.equal(minNoiseFloor, 260 ** 2);

  speech.useLocalTranscription(async () => "ok");
  assert.equal(speech.pauseBlocks, 10);

  // Feed quiet blocks (sample value 0) and confirm EMA decays to minNoiseFloor without going lower.
  const silent = Buffer.alloc(640);
  for (let i = 0; i < 40; i++) speech.push(silent);
  assert.ok(speech.noiseFloor >= minNoiseFloor);
  assert.ok(speech.noiseFloor < defaultNoiseFloor);

  // Default isLoud remains compatible with 380 ** 2 threshold.
  const belowDefault = Buffer.alloc(640);
  for (let i = 0; i < belowDefault.length; i += 2)
    belowDefault.writeInt16LE(300, i);
  assert.equal(isLoud(belowDefault), false);
  assert.equal(isLoud(belowDefault, minNoiseFloor), true);

  // 4 loud blocks followed by 10 silent blocks triggers submission at 200 ms.
  const loud = Buffer.alloc(640, 20);
  for (let i = 0; i < 4; i++) speech.push(loud);
  for (let i = 0; i < 9; i++) speech.push(silent);
  assert.equal(submitted.length, 0);
  speech.push(silent);
  await tick();
  assert.equal(submitted.length, 1);
});
