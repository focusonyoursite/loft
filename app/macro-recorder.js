const { local, maxSteps, validate } = require("./commands");
const {
  compile,
  normalizeWorkflowName,
  saveWorkflowSteps,
} = require("./workflows");

const FIELD_PATTERN = /^[a-z][a-z0-9_]{0,31}$/i;
const PLACEHOLDER_PATTERN = /^\{\{([a-z][a-z0-9_]{0,31})\}\}$/i;

function assertSafeLabel(raw) {
  if (typeof raw !== "string")
    throw Error("Expected a control name up to 96 characters.");
  const label = raw.trim();
  if (!label || label.length > 96 || /[\r\n\0]/.test(label))
    throw Error("Expected a control name up to 96 characters.");
  if (/[{}]/.test(label) && !PLACEHOLDER_PATTERN.test(label))
    throw Error("Use a separate input such as type {{query}}.");
  return label;
}

function validateUrl(raw) {
  if (typeof raw !== "string" || !raw.trim() || raw.length > 2048)
    throw Error("Expected a valid http or https URL.");
  let parsed;
  try {
    parsed = new URL(raw.trim());
  } catch {
    throw Error("Expected a valid http or https URL.");
  }
  if (parsed.protocol !== "https:" && parsed.protocol !== "http:")
    throw Error("Only http and https URLs are allowed.");
  if (parsed.username || parsed.password)
    throw Error("URL credentials are not allowed in macros.");
  return parsed.href;
}

function stepToLines(step) {
  switch (step.action) {
    case "open":
      return [`open ${step.text}`];
    case "open_url":
      return [
        "open browser",
        "address bar",
        `type {{${step.field}}}`,
        "press enter",
      ];
    case "click":
      return [step.text ? `click ${step.text}` : "click"];
    case "wait for":
      return [`wait for ${step.text}`];
    case "wait":
      return ["wait"];
    case "press":
      return [`press ${step.text}`];
    case "scroll":
      return [
        step.dy < 0
          ? `scroll up ${Math.abs(step.dy)}`
          : `scroll down ${step.dy}`,
      ];
    case "type":
      return [`type {{${step.field}}}`];
    default:
      throw Error("Unsupported macro step.");
  }
}

class MacroRecorder {
  constructor() {
    this.recording = false;
    this.name = "";
    this.steps = [];
  }

  /**
   * Starts a new macro recording session and validates the normalized name.
   * @param {string} name
   * @returns {string}
   */
  start(name) {
    this.name = normalizeWorkflowName(name);
    this.steps = [];
    this.recording = true;
    return this.name;
  }

  /**
   * Converts and stores a structured or string desktop step without persisting raw typed text.
   * @param {object|string} step
   * @returns {object}
   */
  recordStep(step) {
    if (!this.recording) throw Error("Macro recorder is not active.");
    const normalized = this.#normalizeStep(step);
    const nextLines = [...this.toWorkflowLines(), ...stepToLines(normalized)];
    if (nextLines.length > maxSteps)
      throw Error("Expected 1–" + maxSteps + " workflow steps.");
    this.steps.push(normalized);
    return { ...normalized };
  }

  /**
   * Removes a recorded step by zero-based index.
   * @param {number} index
   * @returns {object[]}
   */
  removeStep(index) {
    if (!Number.isInteger(index) || index < 0 || index >= this.steps.length)
      throw RangeError("Invalid step index.");
    this.steps.splice(index, 1);
    return this.listSteps();
  }

  /**
   * Returns a shallow-cloned list of recorded steps.
   * @returns {object[]}
   */
  listSteps() {
    return this.steps.map((step) => ({ ...step }));
  }

  /**
   * Ends the active recording session and returns the recorded summary.
   * @returns {{ name: string, steps: object[], lines: string[] }}
   */
  stop() {
    this.recording = false;
    return {
      name: this.name,
      steps: this.listSteps(),
      lines: this.toWorkflowLines(),
    };
  }

  /**
   * Converts recorded steps into compilable workflow command lines.
   * @returns {string[]}
   */
  toWorkflowLines() {
    const lines = this.steps.flatMap(stepToLines);
    if (lines.length) compile(lines);
    return lines;
  }

  #nextFieldName(base) {
    const used = new Set(
      this.steps.map((s) => s.field).filter((f) => typeof f === "string"),
    );
    if (!used.has(base)) return base;
    let suffix = 2;
    while (used.has(`${base}_${suffix}`)) suffix++;
    return `${base}_${suffix}`;
  }

  #normalizeStep(raw) {
    if (typeof raw === "string") {
      const text = raw.trim();
      if (!text || /[\r\n\0]/.test(text))
        throw Error("Expected a valid macro step.");
      if (/^wait$/i.test(text)) return { action: "wait" };
      const waitFor = /^wait\s+for\s+(.+)$/i.exec(text);
      if (waitFor)
        return { action: "wait for", text: assertSafeLabel(waitFor[1]) };
      if (/^click$/i.test(text)) return { action: "click" };
      const click = /^click\s+(.+)$/i.exec(text);
      if (click) return { action: "click", text: assertSafeLabel(click[1]) };
      const openUrl = /^open_url\s+(.+)$/i.exec(text);
      if (openUrl)
        return this.#normalizeStep({ action: "open_url", url: openUrl[1] });
      const typed = /^type\s+([\s\S]+)$/i.exec(text);
      if (typed) return this.#normalizeStep({ action: "type", text: typed[1] });
      const parsed = local(text, "auto");
      if (!parsed) throw Error("Unsupported macro step.");
      validate([parsed]);
      if (parsed.action === "open")
        return { action: "open", text: parsed.text };
      if (parsed.action === "press")
        return { action: "press", text: parsed.text };
      if (parsed.action === "scroll")
        return { action: "scroll", dy: parsed.dy };
      throw Error("Unsupported macro step.");
    }

    if (!raw || typeof raw !== "object" || Array.isArray(raw))
      throw Error("Expected a structured macro step.");

    const action =
      typeof raw.action === "string" ? raw.action.trim().toLowerCase() : "";

    if (action === "open") {
      const target = raw.text ?? raw.app ?? raw.name ?? "";
      if (typeof target !== "string" || !target.trim())
        throw Error("Unsupported app");
      const parsed = local(`open ${target.trim()}`, "auto");
      if (!parsed || parsed.action !== "open") throw Error("Unsupported app");
      validate([parsed]);
      return { action: "open", text: parsed.text };
    }

    if (action === "open_url") {
      validateUrl(raw.url ?? raw.text);
      const field =
        raw.field != null
          ? this.#validateField(raw.field)
          : this.#nextFieldName("url");
      return { action: "open_url", field };
    }

    if (action === "click") {
      const label = raw.label ?? raw.text;
      if (label == null || label === "") return { action: "click" };
      return { action: "click", text: assertSafeLabel(label) };
    }

    if (action === "wait for" || action === "wait_for") {
      return {
        action: "wait for",
        text: assertSafeLabel(raw.label ?? raw.text),
      };
    }

    if (action === "wait") return { action: "wait" };

    if (action === "press") {
      const chord = raw.text ?? raw.chord ?? raw.key ?? "";
      if (typeof chord !== "string" || !chord.trim())
        throw Error("Unsupported shortcut");
      const parsed = local(`press ${chord.trim()}`, "auto");
      if (!parsed || parsed.action !== "press")
        throw Error("Unsupported shortcut");
      validate([parsed]);
      return { action: "press", text: parsed.text };
    }

    if (action === "scroll") {
      let dy = raw.dy;
      if (dy == null && raw.direction) {
        const dir = String(raw.direction).trim().toLowerCase();
        const amount = raw.amount == null ? 600 : Number(raw.amount);
        if (
          !["up", "down"].includes(dir) ||
          !Number.isInteger(amount) ||
          amount <= 0
        )
          throw Error("Invalid scroll amount");
        dy = dir === "up" ? -amount : amount;
      }
      if (!Number.isInteger(dy) || dy === 0 || Math.abs(dy) > 3000)
        throw Error("Invalid scroll amount");
      return { action: "scroll", dy };
    }

    if (action === "type") {
      let field;
      if (raw.field != null) {
        field = this.#validateField(raw.field);
      } else if (typeof raw.text === "string") {
        const placeholder = PLACEHOLDER_PATTERN.exec(raw.text.trim());
        field = placeholder ? placeholder[1] : this.#nextFieldName("input");
      } else {
        field = this.#nextFieldName("input");
      }
      return { action: "type", field };
    }

    throw Error("Unsupported macro step.");
  }

  #validateField(field) {
    if (typeof field !== "string" || !FIELD_PATTERN.test(field.trim()))
      throw Error("Use a separate input such as type {{query}}.");
    return field.trim();
  }
}

/**
 * Atomically persists a recorded macro to workflows.json (0o600, temp file + rename).
 * @param {string} directory
 * @param {string} name
 * @param {string[]} lines
 * @param {{ overwrite?: boolean }} [options]
 */
function saveRecordedMacro(directory, name, lines, options) {
  return saveWorkflowSteps(directory, name, lines, options);
}

module.exports = { MacroRecorder, saveRecordedMacro };
