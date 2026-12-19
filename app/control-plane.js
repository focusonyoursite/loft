// Skydive-style control plane for real-time computer use:
// - InstructionRevision: invalidates stale plans even on identical screenshots
// - FrameAgeGate: per-action monotonic freshness check (dispatch - capture)
// - ToolIdempotencyCache: call_id dedupe so retries never repeat side effects
// - LatencyTracker: monotonic p50/p95/p99 per pipeline stage
// - TransientEventRing: bounded ring buffer for brief notices/errors
// - validateToolStepsStrict: app-side strict validation without breaking proxies

const FRAME_AGE_LIMITS = Object.freeze({
  action: 1200,
  nav: 2500,
});

const NAV_ACTIONS = new Set([
  "scroll",
  "wait",
  "open_url",
  "open",
  "focus",
  "label",
  "point",
]);

const ALLOWED_ACTIONS = new Set([
  "click",
  "double_click",
  "right_click",
  "drag",
  "type",
  "press",
  "scroll",
  "wait",
  "open",
  "open_url",
  "focus",
  "label",
  "point",
  "screenshot",
  "record",
]);

const MAX_BATCH_STEPS = 12;
const MAX_TEXT_BYTES = 20000; // Matches app/commands.js max 5000 UTF-16 chars (up to 4 UTF-8 bytes/char).

class InstructionRevision {
  constructor() {
    this.value = 1;
  }

  current() {
    return this.value;
  }

  bump() {
    this.value += 1;
    return this.value;
  }

  isCurrent(planRevision) {
    return typeof planRevision === "number" && planRevision === this.value;
  }
}

function classifyBatch(steps) {
  if (!Array.isArray(steps) || steps.length === 0) return "action";
  return steps.every((step) => NAV_ACTIONS.has(step?.action))
    ? "nav"
    : "action";
}

function checkFrameAge(steps, capturedAtMs, nowMs = performance.now()) {
  if (typeof capturedAtMs !== "number" || !Number.isFinite(capturedAtMs)) {
    return {
      fresh: false,
      frameAgeMs: Infinity,
      limitMs: FRAME_AGE_LIMITS.action,
      kind: classifyBatch(steps),
      reason: "missing_capture_timestamp",
    };
  }
  const kind = classifyBatch(steps);
  const limitMs = FRAME_AGE_LIMITS[kind];
  const frameAgeMs = Math.max(0, Math.round(nowMs - capturedAtMs));
  return {
    fresh: frameAgeMs <= limitMs,
    frameAgeMs,
    limitMs,
    kind,
    reason: frameAgeMs <= limitMs ? "ok" : "stale_frame",
  };
}

class ToolIdempotencyCache {
  constructor({ maxEntries = 128, ttlMs = 5 * 60 * 1000, now } = {}) {
    this.maxEntries = maxEntries;
    this.ttlMs = ttlMs;
    this.now = now || (() => performance.now());
    this.entries = new Map();
  }

  prune(nowMs = this.now()) {
    for (const [key, entry] of this.entries) {
      if (nowMs - entry.completedAtMs > this.ttlMs) {
        this.entries.delete(key);
      }
    }
    while (this.entries.size > this.maxEntries) {
      const oldest = this.entries.keys().next().value;
      if (oldest === undefined) break;
      this.entries.delete(oldest);
    }
  }

  get(callId) {
    if (!callId || typeof callId !== "string") return null;
    const nowMs = this.now();
    const entry = this.entries.get(callId);
    if (!entry) return null;
    if (nowMs - entry.completedAtMs > this.ttlMs) {
      this.entries.delete(callId);
      return null;
    }
    // Refresh recency for LRU eviction.
    this.entries.delete(callId);
    this.entries.set(callId, entry);
    return entry;
  }

  set(callId, output, status = "ok") {
    if (!callId || typeof callId !== "string") return;
    const nowMs = this.now();
    this.entries.delete(callId);
    this.entries.set(callId, {
      status,
      output,
      completedAtMs: nowMs,
    });
    this.prune(nowMs);
  }

  clear() {
    this.entries.clear();
  }
}

function percentile(values, p) {
  if (!values.length) return 0;
  const sorted = [...values].sort((a, b) => a - b);
  const rank = Math.ceil((p / 100) * sorted.length) - 1;
  return Math.round(sorted[Math.max(0, Math.min(sorted.length - 1, rank))]);
}

class LatencyTracker {
  constructor({ windowSize = 200 } = {}) {
    this.windowSize = windowSize;
    this.stages = new Map();
    this.staleRejects = 0;
    this.revisionCancels = 0;
    this.idempotencyHits = 0;
    this.lastFrameAgeMs = null;
  }

  record(stage, ms) {
    if (!stage || typeof ms !== "number" || !Number.isFinite(ms) || ms < 0) {
      return;
    }
    let list = this.stages.get(stage);
    if (!list) {
      list = [];
      this.stages.set(stage, list);
    }
    list.push(ms);
    if (list.length > this.windowSize) list.shift();
    if (stage === "frameAgeAtDispatch") this.lastFrameAgeMs = Math.round(ms);
  }

  recordStaleReject() {
    this.staleRejects += 1;
  }

  recordRevisionCancel() {
    this.revisionCancels += 1;
  }

  recordIdempotencyHit() {
    this.idempotencyHits += 1;
  }

  stageStats(stage) {
    const list = this.stages.get(stage) || [];
    return {
      count: list.length,
      p50: percentile(list, 50),
      p95: percentile(list, 95),
      p99: percentile(list, 99),
    };
  }

  summary() {
    const decision = this.stageStats("decision");
    const capture = this.stageStats("capture");
    const review = this.stageStats("review");
    const dispatch = this.stageStats("dispatch");
    const confirm = this.stageStats("confirm");
    const frameAge = this.stageStats("frameAgeAtDispatch");
    return {
      capture,
      decision,
      review,
      dispatch,
      confirm,
      frameAgeAtDispatch: frameAge,
      p95Ms: decision.p95 || dispatch.p95 || capture.p95,
      frameAgeMs: this.lastFrameAgeMs,
      staleRejects: this.staleRejects,
      revisionCancels: this.revisionCancels,
      idempotencyHits: this.idempotencyHits,
    };
  }
}

class TransientEventRing {
  constructor({ maxEntries = 16 } = {}) {
    this.maxEntries = maxEntries;
    this.events = [];
  }

  push(kind, text, atMs = performance.now()) {
    const clean = String(text || "")
      .trim()
      .slice(0, 240);
    if (!clean) return;
    this.events.push({
      kind: String(kind || "event"),
      text: clean,
      atMs: Math.round(atMs),
    });
    while (this.events.length > this.maxEntries) this.events.shift();
  }

  recent(limit = 5) {
    return this.events.slice(-Math.max(1, limit));
  }

  clear() {
    this.events.length = 0;
  }
}

function validateToolStepsStrict(steps) {
  if (!Array.isArray(steps) || steps.length === 0) {
    throw Error("Tool call must contain a non-empty steps array.");
  }
  if (steps.length > MAX_BATCH_STEPS) {
    throw Error(`Too many steps in batch (max ${MAX_BATCH_STEPS}).`);
  }
  for (const step of steps) {
    if (!step || typeof step !== "object" || Array.isArray(step)) {
      throw Error("Invalid step object.");
    }
    if (typeof step.action !== "string" || !ALLOWED_ACTIONS.has(step.action)) {
      throw Error("Unsupported action.");
    }
    for (const coord of ["x", "y", "endX", "endY"]) {
      if (step[coord] !== undefined) {
        if (typeof step[coord] !== "number" || !Number.isFinite(step[coord])) {
          throw Error(`Invalid coordinate ${coord}.`);
        }
      }
    }
    if (step.text !== undefined) {
      if (typeof step.text !== "string") {
        throw Error("Step text must be a string.");
      }
      if (Buffer.byteLength(step.text, "utf8") > MAX_TEXT_BYTES) {
        throw Error("Step text exceeds maximum size.");
      }
    }
  }
  return steps;
}

module.exports = {
  FRAME_AGE_LIMITS,
  MAX_BATCH_STEPS,
  MAX_TEXT_BYTES,
  InstructionRevision,
  ToolIdempotencyCache,
  LatencyTracker,
  TransientEventRing,
  classifyBatch,
  checkFrameAge,
  validateToolStepsStrict,
  percentile,
};
