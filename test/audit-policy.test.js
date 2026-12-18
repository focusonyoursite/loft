const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");

const {
  DEFAULT_POLICY,
  loadPolicy,
  applyPolicyToConfig,
  isProviderAllowed,
} = require("../app/policy");
const { AuditLog } = require("../app/audit-log");
const { MacroRecorder, saveRecordedMacro } = require("../app/macro-recorder");
const {
  isWorkflow,
  managesWorkflows,
  workflow,
  listWorkflowEntries,
  saveWorkflowSteps,
} = require("../app/workflows");

function makeTempDir(t, prefix = "loft-test-") {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), prefix));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function makeWorkflowRunner(directory) {
  const actions = [];
  let frame = 0;
  const controller = new AbortController();
  const guard = {
    signal: controller.signal,
    read: async () => String(++frame),
    map: async () => [],
    access: { run: async (method) => method === "matches" },
    async observe(nextFrame) {
      this.observation = { frame: nextFrame, map: this.map() };
    },
  };
  const options = {
    directory,
    guard,
    async run(steps, resolveStep) {
      for (const step of steps) {
        const action = await resolveStep(step, async () => {});
        if (action) actions.push(action);
      }
    },
  };
  return {
    actions,
    guard,
    run: (text, voice = false) => workflow(text, { ...options, voice }),
  };
}

test("policy returns normalized defaults when loft.policy.json is missing", (t) => {
  const dir = makeTempDir(t, "policy-missing-");
  const policy = loadPolicy({
    paths: [path.join(dir, "loft.policy.json")],
    env: {},
  });
  assert.deepEqual(policy, DEFAULT_POLICY);
  assert.equal(policy.locked, false);
  assert.equal(policy.airGapped, false);
  assert.equal(policy.allowGoogle, true);
  assert.equal(policy.allowCloudProviders, true);
  assert.equal(policy.allowModelDownloads, true);
  assert.equal(policy.allowUpdateChecks, true);
  assert.deepEqual(policy.allowLanHosts, []);
  assert.equal(policy.requireApprovalMode, null);
});

test("airGapped policy forces lock and disables all cloud, downloads, and update checks", (t) => {
  const dir = makeTempDir(t, "policy-airgap-");
  const policyFile = path.join(dir, "loft.policy.json");
  fs.writeFileSync(
    policyFile,
    JSON.stringify({
      locked: false,
      airGapped: true,
      allowGoogle: true,
      allowCloudProviders: true,
      allowModelDownloads: true,
      allowUpdateChecks: true,
      allowLanHosts: ["LLM.Corp.Local", "  ", "bad host"],
      requireApprovalMode: "all",
    }),
  );

  const policy = loadPolicy({
    paths: [],
    env: { LOFT_POLICY_PATH: policyFile },
  });

  assert.equal(policy.locked, true);
  assert.equal(policy.airGapped, true);
  assert.equal(policy.allowGoogle, false);
  assert.equal(policy.allowCloudProviders, false);
  assert.equal(policy.allowModelDownloads, false);
  assert.equal(policy.allowUpdateChecks, false);
  assert.deepEqual(policy.allowLanHosts, ["llm.corp.local"]);
  assert.equal(policy.requireApprovalMode, "all");

  const effective = applyPolicyToConfig(
    {
      provider: "google",
      model: "gemini-4-neon",
      automaticUpdates: true,
      reviewMode: "never",
      locked: false,
      allowGoogle: true,
      allowUpdateChecks: true,
    },
    policy,
  );

  assert.equal(effective.provider, null);
  assert.equal(effective.model, null);
  assert.equal(effective.automaticUpdates, false);
  assert.equal(effective.reviewMode, "all");
  assert.equal(effective.locked, true);
  assert.equal(effective.airGapped, true);
  assert.equal(effective.allowGoogle, false);
  assert.equal(effective.allowCloudProviders, false);
  assert.equal(effective.allowModelDownloads, false);
  assert.equal(effective.allowUpdateChecks, false);

  assert.equal(isProviderAllowed("ollama", policy), true);
  assert.equal(isProviderAllowed("openai", policy), false);
  assert.equal(
    isProviderAllowed("custom", policy, "http://127.0.0.1:11434/v1"),
    true,
  );
  assert.equal(
    isProviderAllowed("custom", policy, "http://llm.corp.local:8080/v1"),
    true,
  );
  assert.equal(
    isProviderAllowed("custom", policy, "https://api.external.example/v1"),
    false,
  );
});

test("malformed policy or weak requireApprovalMode fails closed", (t) => {
  const dir = makeTempDir(t, "policy-invalid-");
  const badJson = path.join(dir, "bad.json");
  fs.writeFileSync(badJson, "{not json");
  assert.throws(
    () => loadPolicy({ paths: [badJson], env: {} }),
    /Invalid loft\.policy\.json/,
  );

  const weakMode = path.join(dir, "weak.json");
  fs.writeFileSync(weakMode, JSON.stringify({ requireApprovalMode: "never" }));
  assert.throws(
    () => loadPolicy({ paths: [weakMode], env: {} }),
    /requireApprovalMode/,
  );
});

test("applyPolicyToConfig preserves stricter existing reviewMode", () => {
  const effective = applyPolicyToConfig(
    { provider: "ollama", reviewMode: "all" },
    { requireApprovalMode: "matters" },
  );
  assert.equal(effective.provider, "ollama");
  assert.equal(effective.reviewMode, "all");
});

test("audit log redacts secrets, screenshots, and typed text and sets mode 0o600", (t) => {
  const dir = makeTempDir(t, "audit-redact-");
  const file = path.join(dir, "audit.jsonl");
  const log = new AuditLog({ file });

  const recorded = log.record({
    timestamp: "2026-12-17T10:00:00.000Z",
    tier: "local",
    action: "type super-secret-password",
    targetApp:
      "Notes sk-proj-1234567890abcdef AIzaSyDummyKey12345 vck_abcdef123456",
    decision: "allow",
    networkMode: "air-gapped",
    profile: "default",
    latencyMs: 14.7,
    text: "my password 123",
    frame: "data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAA",
    image: "AAAA".repeat(60),
    key: "sk-proj-secret",
    secret: "top-secret",
    token: "Bearer abcdefghij",
  });

  if (process.platform !== "win32") {
    assert.equal(fs.statSync(file).mode & 0o077, 0);
  }

  const raw = fs.readFileSync(file, "utf8");
  for (const leak of [
    "super-secret-password",
    "my password 123",
    "iVBORw0KGgo",
    "sk-proj-",
    "AIzaSyDummyKey",
    "vck_abcdef",
    "top-secret",
    "abcdefghij",
    "AAAA".repeat(40),
  ]) {
    assert(!raw.includes(leak), `Audit log leaked sensitive data: ${leak}`);
  }

  assert.equal(recorded.action, "type [REDACTED]");
  assert.equal(recorded.latencyMs, 15);
  assert.equal(recorded.text, undefined);
  assert.equal(recorded.frame, undefined);
  assert.equal(recorded.image, undefined);
  assert.equal(recorded.key, undefined);
  assert.equal(recorded.secret, undefined);
  assert.equal(recorded.token, undefined);
});

test("audit log rotates when exceeding maxBytes and exports formula-safe CSV", (t) => {
  const dir = makeTempDir(t, "audit-rotate-");
  const file = path.join(dir, "audit.jsonl");
  const log = new AuditLog({ file, maxBytes: 380 });

  log.record({
    timestamp: "2026-12-17T10:00:01.000Z",
    tier: "shortcut",
    action: "open",
    targetApp: "=CMD|'/C calc'!A0",
    decision: "allow",
    networkMode: "offline",
    profile: "+SUM(1,2)",
    latencyMs: 5,
  });
  log.record({
    timestamp: "2026-12-17T10:00:02.000Z",
    tier: "local",
    action: "-1+1",
    targetApp: '@SUM(A1), "Docs"',
    decision: "deny",
    networkMode: "offline",
    profile: "work",
    latencyMs: 12,
  });
  log.record({
    timestamp: "2026-12-17T10:00:03.000Z",
    tier: "local",
    action: "click",
    targetApp: "Browser",
    decision: "allow",
    networkMode: "air-gapped",
    profile: "work",
    latencyMs: 9,
  });

  assert.equal(fs.existsSync(`${file}.1`), true);
  if (process.platform !== "win32") {
    assert.equal(fs.statSync(`${file}.1`).mode & 0o077, 0);
  }

  const recent = log.recent(10);
  assert.equal(recent.length, 3);
  assert.equal(recent[0].action, "click");
  assert.equal(recent[2].action, "open");

  const csv = log.exportCsv(10);
  const rows = csv.split("\r\n");
  assert.equal(
    rows[0],
    "timestamp,tier,action,targetApp,decision,networkMode,profile,latencyMs",
  );
  assert.equal(rows.length, 4);
  assert(rows[2].includes("'-1+1"));
  assert(rows[2].includes('"\'@SUM(A1), ""Docs"""'));
  assert(rows[3].includes("'=CMD|'/C calc'!A0"));
  assert(rows[3].includes("'+SUM(1,2)"));
});

test("macro recorder validates names, safely converts steps, and saves atomically", async (t) => {
  const dir = makeTempDir(t, "macro-recorder-");
  const recorder = new MacroRecorder();

  assert.throws(() => recorder.recordStep("wait"), /not active/);
  assert.throws(() => recorder.start("../evil"), /short workflow name/);
  assert.throws(() => recorder.start("123-start"), /short workflow name/);

  assert.equal(recorder.start("Factuur Maken!"), "factuur-maken");

  assert.throws(
    () =>
      recorder.recordStep({ action: "open_url", url: "javascript:alert(1)" }),
    /http and https/,
  );
  assert.throws(
    () =>
      recorder.recordStep({
        action: "open_url",
        url: "https://user:pass@example.com",
      }),
    /credentials/,
  );

  recorder.recordStep({ action: "open", text: "Safari" });
  recorder.recordStep({ action: "open_url", url: "https://example.com" });
  recorder.recordStep({ action: "wait" });
  recorder.recordStep({ action: "type", text: "secret-password" });
  recorder.recordStep({ action: "press", chord: "cmd+s" });
  recorder.removeStep(2);

  assert.deepEqual(recorder.toWorkflowLines(), [
    "open browser",
    "open browser",
    "address bar",
    "type {{url}}",
    "press enter",
    "type {{input}}",
    "press primary+s",
  ]);

  const stopped = recorder.stop();
  assert.equal(stopped.name, "factuur-maken");
  assert.equal(stopped.lines.length, 7);

  const saved = saveRecordedMacro(dir, stopped.name, stopped.lines);
  assert.deepEqual(saved.fields, ["url", "input"]);

  const wfFile = path.join(dir, "workflows.json");
  assert(!fs.readFileSync(wfFile, "utf8").includes("secret-password"));
  if (process.platform !== "win32") {
    assert.equal(fs.statSync(wfFile).mode & 0o077, 0);
  }

  const entries = listWorkflowEntries(dir);
  assert.deepEqual(entries, [
    {
      name: "factuur-maken",
      steps: stopped.lines,
      fields: ["url", "input"],
    },
  ]);

  const { run, actions } = makeWorkflowRunner(dir);
  await run(
    'voer macro factuur maken uit {"url":"https://portal.example","input":"123"}',
  );
  assert.deepEqual(actions, [
    { action: "open", text: "browser" },
    { action: "open", text: "browser" },
    { action: "press", text: "primary+l" },
    { action: "type", text: "https://portal.example" },
    { action: "press", text: "enter" },
    { action: "type", text: "123" },
    { action: "press", text: "primary+s" },
  ]);
});

test("workflows supports Dutch and English macro triggers and voice restrictions", async (t) => {
  const dir = makeTempDir(t, "macro-nl-");
  const { run, actions, guard } = makeWorkflowRunner(dir);

  saveWorkflowSteps(dir, "zoek-rapport", [
    "wait for Reports",
    "click Reports",
    "type {{query}}",
    "scroll down 200",
  ]);

  guard.map = async () => [
    {
      name: "Reports",
      role: "button",
      left: 46,
      top: 30,
      w: 8,
      h: 20,
      x: 50,
      y: 40,
      target: { window: "main", control: { id: "1" } },
    },
  ];

  for (const phrase of [
    "toon macros",
    "lijst macros",
    "list macros",
    "start macro zoek-rapport met omzet",
    "voer macro zoek-rapport uit met omzet",
    "run macro zoek-rapport with omzet",
    "verwijder macro zoek-rapport",
    "delete macro zoek-rapport",
  ]) {
    assert.equal(isWorkflow(phrase), true, `Expected isWorkflow(${phrase})`);
  }

  assert.equal(managesWorkflows("toon macros"), true);
  assert.equal(managesWorkflows("lijst macros"), true);
  assert.equal(managesWorkflows("verwijder macro zoek-rapport"), true);
  assert.equal(managesWorkflows("start macro zoek-rapport"), false);

  assert.equal(await run("toon macros", true), "zoek-rapport");
  assert.equal(await run("lijst macros"), "zoek-rapport");
  assert.equal(await run("list macros"), "zoek-rapport");

  await run("start macro zoek rapport met Q4", true);
  await run("voer macro zoek rapport uit met Q1", true);
  await run("run macro zoek rapport with Q2", true);

  assert.deepEqual(
    actions.filter((a) => a.action === "type").map((a) => a.text),
    ["Q4", "Q1", "Q2"],
  );

  await assert.rejects(
    run("verwijder macro zoek-rapport", true),
    /Type changes/,
  );
  await assert.rejects(run("delete macro zoek-rapport", true), /Type changes/);
  assert.equal(
    await run("verwijder macro zoek-rapport"),
    "Deleted zoek-rapport",
  );
  assert.equal(await run("toon macros"), "No saved workflows");
});
