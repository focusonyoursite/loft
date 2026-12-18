const fs = require("node:fs");
const path = require("node:path");
const { randomUUID } = require("node:crypto");
const { setTimeout: delay } = require("node:timers/promises");
const {
  local,
  maxSteps,
  validate,
  withoutCommandPrefix,
} = require("./commands");
const { findLabel, hit } = require("./controls/map");

// Reserve these prefixes even on a typo in the arguments. Never forward a
// malformed definition or a missing workflow's inputs to the model.
const request = (text) => withoutCommandPrefix(text.trim());
const managesWorkflows = (text) =>
  /^(?:(?:save|delete)\s+workflow|list\s+workflows|(?:delete|verwijder)\s+macro|(?:list|toon|lijst)\s+macros)\b/i.test(
    request(text),
  );
const isWorkflow = (text) =>
  managesWorkflows(text) ||
  /^(?:run\s+(?:workflow|macro)|start\s+macro|voer\s+macro)\b/i.test(
    request(text),
  );

function json(text) {
  try {
    return JSON.parse(text);
  } catch {
    throw Error("Check the workflow JSON.");
  }
}

function compile(lines) {
  if (!Array.isArray(lines) || !lines.length || lines.length > maxSteps)
    throw Error("Expected 1–" + maxSteps + " workflow steps.");
  const fields = new Set();
  const steps = lines.map((line) => {
    if (typeof line !== "string" || line.length > 5000)
      throw Error("Expected a local command.");
    const command = line.trim();
    if (/^wait$/i.test(command)) return { action: "wait" };
    const target = /^(click|wait for|expect) (.+)$/i.exec(command);
    const step = target
      ? { action: target[1].toLowerCase(), text: target[2].trim() }
      : local(command, "auto");
    if (!step) throw Error("Unknown workflow step.");
    const field = /^\{\{([a-z][a-z0-9_]{0,31})\}\}$/i.exec(step.text || "");
    if (field && (target || step.action === "type")) {
      fields.add(field[1]);
      step.field = field[1];
    } else if (step.action === "type" || /[{}]/.test(line)) {
      throw Error("Use a separate input such as type {{query}}.");
    }
    if (!target) validate([step]);
    return step;
  });
  return { steps, fields: [...fields] };
}

function bind({ steps, fields }, argument, single) {
  const inputs = single
    ? fields.length === 1
      ? { [fields[0]]: single }
      : null
    : argument
      ? json(argument)
      : {};
  if (
    !inputs ||
    Array.isArray(inputs) ||
    typeof inputs !== "object" ||
    Object.keys(inputs).length !== fields.length ||
    fields.some(
      (k) =>
        !Object.hasOwn(inputs, k) ||
        typeof inputs[k] !== "string" ||
        !inputs[k].trim() ||
        inputs[k].length > 5000,
    )
  )
    throw Error(
      fields.length
        ? "Expected inputs · " + fields.join(", ")
        : "This workflow takes no inputs.",
    );
  // Parse commands first. Values can only fill their designated text field.
  return steps.map(({ field, ...step }) => {
    if (field) step.text = inputs[field];
    if (
      ["click", "wait for", "expect"].includes(step.action) &&
      step.text != null &&
      (!step.text.trim() || step.text.length > 96)
    )
      throw Error("Expected a control name up to 96 characters.");
    return step;
  });
}

function save(file, workflows) {
  const next = file + "." + randomUUID();
  try {
    fs.writeFileSync(next, JSON.stringify(workflows), {
      mode: 0o600,
      flag: "wx",
    });
    fs.renameSync(next, file);
  } finally {
    fs.rmSync(next, { force: true });
  }
}

// Check during a pause as well as at its boundaries. Keep the original
// deadline so checking a slower desktop doesn't extend every interval.
async function pause(ms, signal, check) {
  const until = performance.now() + ms;
  for (let left = ms; left > 0; left = until - performance.now()) {
    await delay(Math.min(left, 50), undefined, { signal });
    await check();
  }
}

// The desktop executor owns the input lock and the cursor baseline. It calls
// this resolver immediately before each step. Only concrete actions leave it.
async function replay(steps, { guard, run }) {
  const { signal } = guard;
  let expectedWindow;
  function sameWindow(items) {
    if (
      expectedWindow &&
      items.some((item) => item.target.window !== expectedWindow)
    )
      throw Error("The active window changed.");
  }
  await run(steps, async (step, check) => {
    signal.throwIfAborted();
    if (step.action === "wait") {
      await pause(400, signal, check);
      return;
    }
    const waiting = step.action === "wait for";
    const named = step.action === "click" && step.text;
    if (waiting || step.action === "expect") {
      const until = performance.now() + 4000;
      for (;;) {
        const items = await guard.map();
        signal.throwIfAborted();
        await check();
        sameWindow(items);
        const item = findLabel(items, { label: step.text });
        if (item) {
          if (!(await guard.access.run("matches", item.target)))
            throw Error("The workflow target changed.");
          signal.throwIfAborted();
          expectedWindow ??= item.target.window;
          return;
        }
        if (!waiting || performance.now() >= until)
          throw Error("Expected one matching control in the active window.");
        await pause(150, signal, check);
      }
    }
    if (step.action === "label") return step;
    const frame = await guard.read();
    signal.throwIfAborted();
    if (!frame) throw Error("No current screen. Paused.");
    await guard.observe(frame);
    signal.throwIfAborted();
    if (named || expectedWindow) {
      const items = await guard.observation.map;
      signal.throwIfAborted();
      sameWindow(items);
      if (expectedWindow && !items.length)
        throw Error("The active window changed.");
      expectedWindow = undefined;
      if (named) {
        const item = findLabel(items, { label: step.text });
        if (!item || hit(items, item.x, item.y) !== item)
          throw Error("Expected one matching control in the active window.");
        if (!(await guard.access.run("matches", item.target)))
          throw Error("The workflow target changed.");
        signal.throwIfAborted();
        return { action: "click", x: item.x, y: item.y };
      }
    }
    return step;
  });
  signal.throwIfAborted();
  return guard.unverified
    ? "No visible change. Workflow paused."
    : "Workflow complete";
}

function readWorkflows(file) {
  const workflows = fs.existsSync(file)
    ? json(fs.readFileSync(file, "utf8"))
    : {};
  if (!workflows || typeof workflows !== "object" || Array.isArray(workflows))
    throw Error("Check the saved workflows.");
  return workflows;
}

function normalizeWorkflowName(words) {
  if (typeof words !== "string")
    throw Error("Use a short workflow name with letters, numbers or hyphens.");
  const name = words
    .trim()
    .replace(/[.?!。]+$/u, "")
    .trim()
    .toLowerCase()
    .replace(/\s+/g, "-");
  if (!/^[a-z][a-z0-9-]{0,47}$/.test(name))
    throw Error("Use a short workflow name with letters, numbers or hyphens.");
  return name;
}

function parseCommand(line) {
  const wfMatch =
    /^(save|delete|run)\s+workflow\s+([a-z][a-z0-9 -]*?)(?: (?:with (.+)|([\[{].*)))?$/i.exec(
      line,
    );
  if (wfMatch) {
    return {
      verb: wfMatch[1].toLowerCase(),
      words: wfMatch[2],
      single: wfMatch[3],
      argument: wfMatch[4],
    };
  }
  const macroMatch =
    /^(start|run|delete|verwijder)\s+macro\s+([a-z][a-z0-9 -]*?)(?:\s+(?:(?:with|met)\s+(.+)|([\[{].*)))?$/i.exec(
      line,
    );
  if (macroMatch) {
    const rawVerb = macroMatch[1].toLowerCase();
    const verb =
      rawVerb === "start"
        ? "run"
        : rawVerb === "verwijder"
          ? "delete"
          : rawVerb;
    return {
      verb,
      words: macroMatch[2],
      single: macroMatch[3],
      argument: macroMatch[4],
    };
  }
  const nlRunMatch =
    /^voer\s+macro\s+([a-z][a-z0-9 -]*?)\s+uit(?:\s+(?:(?:with|met)\s+(.+)|([\[{].*)))?$/i.exec(
      line,
    );
  if (nlRunMatch) {
    return {
      verb: "run",
      words: nlRunMatch[1],
      single: nlRunMatch[2],
      argument: nlRunMatch[3],
    };
  }
  return null;
}

function listWorkflowEntries(directory) {
  const file = path.join(directory, "workflows.json");
  if (!fs.existsSync(file)) return [];
  const workflows = readWorkflows(file);
  return Object.keys(workflows)
    .sort()
    .map((name) => {
      const steps = Array.isArray(workflows[name]) ? [...workflows[name]] : [];
      let fields = [];
      try {
        fields = compile(steps).fields;
      } catch {
        fields = [];
      }
      return { name, steps, fields };
    });
}

function saveWorkflowSteps(
  directory,
  rawName,
  lines,
  { overwrite = false } = {},
) {
  const name = normalizeWorkflowName(rawName);
  const { fields } = compile(lines);
  fs.mkdirSync(directory, { recursive: true, mode: 0o700 });
  const file = path.join(directory, "workflows.json");
  const workflows = readWorkflows(file);
  if (!overwrite && Object.hasOwn(workflows, name))
    throw Error("This workflow already exists.");
  const normalizedLines = lines.map((line) => line.trim());
  workflows[name] = normalizedLines;
  save(file, workflows);
  return { name, steps: [...normalizedLines], fields };
}

async function workflow(text, options) {
  const { directory, voice } = options;
  const line = voice
    ? request(text)
        .replace(/[.?!。]+$/u, "")
        .trimEnd()
    : request(text);
  const file = path.join(directory, "workflows.json");
  const workflows = readWorkflows(file);
  if (
    /^(?:list\s+workflows|(?:list|toon|lijst)\s+macros)(?:,?\s+(?:please|alsjeblieft))?$/i.test(
      line,
    )
  )
    return Object.keys(workflows).sort().join(", ") || "No saved workflows";
  const parsed = parseCommand(line);
  if (!parsed) throw Error("Check the workflow name and arguments.");
  const { verb, words, single, argument } = parsed;
  if (voice && verb !== "run")
    throw Error("Type changes to saved workflows in the bar.");
  const name = normalizeWorkflowName(words);
  const exists = Object.hasOwn(workflows, name);
  if (verb === "save") {
    if (exists) throw Error("This workflow already exists.");
    const lines = json(argument);
    const { fields } = compile(lines);
    workflows[name] = lines;
    save(file, workflows);
    return "Saved " + [name, ...fields].join(" · ");
  }
  if (!exists) throw Error("Workflow not found.");
  if (verb === "delete") {
    if (single || argument) throw Error("Specify only a workflow name.");
    delete workflows[name];
    save(file, workflows);
    return "Deleted " + name;
  }
  return replay(bind(compile(workflows[name]), argument, single), options);
}

module.exports = {
  isWorkflow,
  managesWorkflows,
  workflow,
  listWorkflowEntries,
  saveWorkflowSteps,
  normalizeWorkflowName,
  compile,
};
