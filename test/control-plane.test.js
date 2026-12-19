const test = require("node:test");
const assert = require("node:assert/strict");
const {
  InstructionRevision,
  ToolIdempotencyCache,
  LatencyTracker,
  TransientEventRing,
  checkFrameAge,
  validateToolStepsStrict,
} = require("../app/control-plane");

test("InstructionRevision cancels stale plan even when screen looks identical", () => {
  const rev = new InstructionRevision();
  const planRev = rev.current(); // "Set K-42 to 18"
  assert.equal(rev.isCurrent(planRev), true);
  // User corrects mid-sentence: "make that 16"; sheet sorts and sorts back.
  rev.bump();
  assert.equal(rev.isCurrent(planRev), false);
  assert.equal(rev.isCurrent(rev.current()), true);
});

test("checkFrameAge enforces 1200ms for actions and 2500ms for nav", () => {
  const clickSteps = [{ action: "click", x: 100, y: 200 }];
  const scrollSteps = [{ action: "scroll", x: 100, y: 200 }];

  assert.equal(checkFrameAge(clickSteps, 1000, 2200).fresh, true);
  const staleClick = checkFrameAge(clickSteps, 1000, 2201);
  assert.equal(staleClick.fresh, false);
  assert.equal(staleClick.reason, "stale_frame");
  assert.equal(staleClick.limitMs, 1200);

  assert.equal(checkFrameAge(scrollSteps, 1000, 3400).fresh, true);
  assert.equal(checkFrameAge(scrollSteps, 1000, 3501).fresh, false);
  assert.equal(checkFrameAge(clickSteps, undefined, 2000).fresh, false);
});

test("ToolIdempotencyCache dedupes replayed calls and expires by TTL", () => {
  let now = 100;
  const cache = new ToolIdempotencyCache({
    maxEntries: 2,
    ttlMs: 500,
    now: () => now,
  });
  cache.set("call_1", "done");
  assert.equal(cache.get("call_1").output, "done");
  now = 700;
  assert.equal(cache.get("call_1"), null);

  cache.set("a", "1");
  cache.set("b", "2");
  cache.set("c", "3");
  assert.equal(cache.get("a"), null);
  assert.equal(cache.get("c").output, "3");
});

test("LatencyTracker computes exact p50/p95/p99 and tracks counters", () => {
  const tracker = new LatencyTracker({ windowSize: 100 });
  for (let i = 1; i <= 100; i++) tracker.record("decision", i);
  tracker.record("frameAgeAtDispatch", 140);
  tracker.recordStaleReject();
  tracker.recordRevisionCancel();
  tracker.recordIdempotencyHit();

  const summary = tracker.summary();
  assert.equal(summary.decision.p50, 50);
  assert.equal(summary.decision.p95, 95);
  assert.equal(summary.decision.p99, 99);
  assert.equal(summary.frameAgeMs, 140);
  assert.equal(summary.staleRejects, 1);
  assert.equal(summary.revisionCancels, 1);
  assert.equal(summary.idempotencyHits, 1);
});

test("TransientEventRing caps entries and validateToolStepsStrict rejects bad input", () => {
  const ring = new TransientEventRing({ maxEntries: 3 });
  ring.push("toast", "Saved");
  ring.push("toast", "Retry");
  ring.push("error", "Save failed");
  ring.push("info", "Recovered");
  assert.equal(ring.recent(10).length, 3);
  assert.equal(ring.recent(1)[0].text, "Recovered");

  assert.throws(() => validateToolStepsStrict([]), /non-empty/);
  assert.throws(
    () => validateToolStepsStrict([{ action: "exec_shell", text: "rm -rf" }]),
    /Unsupported action/,
  );
  assert.throws(
    () => validateToolStepsStrict([{ action: "click", x: NaN, y: 10 }]),
    /Invalid coordinate/,
  );
  assert.ok(validateToolStepsStrict([{ action: "click", x: 10, y: 20 }]));
});
