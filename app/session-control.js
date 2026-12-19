// Spoken control handoff, scope commands, mid-session supervisor guidance
// queueing, and compact bar telemetry snapshots.
const { describeScope } = require("./scope");

const normalize = (text) =>
  String(text || "")
    .normalize("NFKC")
    .toLowerCase()
    .replace(/[’']/g, "")
    .replace(/[^\p{L}\p{M}\p{N}\s]+/gu, " ")
    .replace(/\s+/g, " ")
    .trim();

const EXACT_COMMANDS = new Map([
  // User takes control (pauses Loft)
  ["ik neem over", { type: "takeover" }],
  ["neem over", { type: "takeover" }],
  ["pauzeer", { type: "takeover" }],
  ["pauze", { type: "takeover" }],
  ["mijn beurt", { type: "takeover" }],
  ["wacht even", { type: "takeover" }],
  ["stop", { type: "takeover" }],
  ["i take over", { type: "takeover" }],
  ["take over", { type: "takeover" }],
  ["pause", { type: "takeover" }],
  ["my turn", { type: "takeover" }],
  ["hold on", { type: "takeover" }],
  // System takes control back (resumes / starts listening)
  ["loft neem over", { type: "handback" }],
  ["ga verder", { type: "handback" }],
  ["hervat", { type: "handback" }],
  ["jouw beurt", { type: "handback" }],
  ["neem het over", { type: "handback" }],
  ["systeem actief", { type: "handback" }],
  ["carry on", { type: "handback" }],
  ["resume", { type: "handback" }],
  ["your turn", { type: "handback" }],
  ["loft take over", { type: "handback" }],
  ["continue", { type: "handback" }],
  // Recovery after a recoverable problem: try again, or skip the step.
  ["opnieuw", { type: "retry" }],
  ["probeer opnieuw", { type: "retry" }],
  ["probeer het opnieuw", { type: "retry" }],
  ["nog een keer", { type: "retry" }],
  ["try again", { type: "retry" }],
  ["retry", { type: "retry" }],
  ["sla over", { type: "skip" }],
  ["overslaan", { type: "skip" }],
  ["skip", { type: "skip" }],
  ["skip it", { type: "skip" }],
  // Memory
  ["wat weet je nog", { type: "recall" }],
  ["wat onthoud je", { type: "recall" }],
  ["what do you remember", { type: "recall" }],
  ["what do you know about me", { type: "recall" }],
  // Scope binding
  ["bind aan dit venster", { type: "bindWindow" }],
  ["koppel aan dit venster", { type: "bindWindow" }],
  ["bind venster", { type: "bindWindow" }],
  ["lock to this window", { type: "bindWindow" }],
  ["bind to this window", { type: "bindWindow" }],
  ["bind window", { type: "bindWindow" }],
  ["bind aan deze tab", { type: "bindTab" }],
  ["koppel aan deze tab", { type: "bindTab" }],
  ["bind tab", { type: "bindTab" }],
  ["lock to this tab", { type: "bindTab" }],
  ["bind to this tab", { type: "bindTab" }],
  ["bind aan dit scherm", { type: "bindDisplay" }],
  ["koppel aan dit scherm", { type: "bindDisplay" }],
  ["bind scherm", { type: "bindDisplay" }],
  ["lock to this screen", { type: "bindDisplay" }],
  ["bind to this display", { type: "bindDisplay" }],
  ["ontkoppel", { type: "unbindScope" }],
  ["vrijgeven", { type: "unbindScope" }],
  ["hele scherm", { type: "unbindScope" }],
  ["hele desktop", { type: "unbindScope" }],
  ["unbind", { type: "unbindScope" }],
  ["full screen", { type: "unbindScope" }],
  ["reset scope", { type: "unbindScope" }],
  // Dual mode
  ["dual modus aan", { type: "dualMode", enabled: true }],
  ["dual mode on", { type: "dualMode", enabled: true }],
  ["zet dual modus aan", { type: "dualMode", enabled: true }],
  ["dual modus uit", { type: "dualMode", enabled: false }],
  ["dual mode off", { type: "dualMode", enabled: false }],
  ["zet dual modus uit", { type: "dualMode", enabled: false }],
]);

// "onthoud dat …" and "vergeet …" carry the words to keep, with their casing.
const REMEMBER =
  /^(?:(?:hey\s+)?loft[,\s]+)?(?:onthoud(?:\s+(?:dat|maar))?|remember(?:\s+that)?)\s+(.{3,280})$/iu;
const FORGET =
  /^(?:(?:hey\s+)?loft[,\s]+)?(?:vergeet(?:\s+(?:dat|maar))?|forget(?:\s+that)?)\s+(.{2,280})$/iu;
function memoryCommand(text) {
  const raw = String(text || "")
    .trim()
    .replace(/[.!?]+$/, "")
    .replace(/\s+/g, " ");
  const remember = REMEMBER.exec(raw);
  if (remember) return { type: "remember", text: remember[1].trim() };
  const forget = FORGET.exec(raw);
  if (forget) return { type: "forget", query: forget[1].trim() };
  return null;
}

function parseSessionCommand(text) {
  const clean = normalize(text);
  if (!clean) return null;
  const memory = memoryCommand(text);
  if (memory) return memory;
  if (EXACT_COMMANDS.has(clean)) return { ...EXACT_COMMANDS.get(clean) };
  // Allow optional polite prefix ("loft ", "hey loft ") on handoff/scope phrases.
  const withoutLoft = clean.replace(/^(?:hey\s+)?loft\s+/, "").trim();
  if (withoutLoft !== clean && EXACT_COMMANDS.has(withoutLoft)) {
    const cmd = EXACT_COMMANDS.get(withoutLoft);
    // "loft neem over" -> handback, whereas "neem over" -> takeover; exact map handles both.
    return { ...cmd };
  }
  return null;
}

class SessionControl {
  constructor() {
    this.owner = "user";
    this.phase = "idle";
    this.guidanceQueue = [];
  }

  setState({ owner, phase } = {}) {
    if (owner === "user" || owner === "system") this.owner = owner;
    if (
      ["idle", "listening", "working", "paused", "reviewing"].includes(phase)
    ) {
      this.phase = phase;
    }
  }

  enqueueGuidance(text) {
    const clean = typeof text === "string" ? text.trim() : "";
    if (clean.length < 2) return false;
    if (this.guidanceQueue.length >= 3) this.guidanceQueue.shift();
    this.guidanceQueue.push(clean.slice(0, 500));
    return true;
  }

  shiftGuidance() {
    return this.guidanceQueue.shift() || "";
  }

  clearGuidance() {
    this.guidanceQueue.length = 0;
  }

  snapshot({
    dualMode = false,
    scope = { kind: "desktop" },
    ai = "",
    stt = "",
    tts = "",
    step = "",
    scale = 1,
    tr = (s) => s,
  } = {}) {
    const scopeInfo = describeScope(scope, tr);
    return {
      owner: this.owner,
      phase: this.phase,
      dualMode: Boolean(dualMode),
      scope: {
        kind: scopeInfo.kind,
        badge: scopeInfo.badge,
        detail: scopeInfo.detail,
        displayId: scope?.displayId || "",
        hwnd: scope?.hwnd || "",
      },
      ai,
      stt,
      tts,
      step,
      scale,
      queuedCount: this.guidanceQueue.length,
      queuedPreview: this.guidanceQueue[0] || "",
    };
  }
}

module.exports = { parseSessionCommand, SessionControl };
