const test = require("node:test");
const assert = require("node:assert/strict");
const {
  PHASE_TICK_MS,
  LONG_WAIT_MS,
  latencyPhaseKey,
  shouldShowOccupiedHint,
} = require("../app/latency-pacer");

test("latencyPhaseKey progresses across occupied-time thresholds", () => {
  assert.equal(latencyPhaseKey(0), "Just a moment…");
  assert.equal(latencyPhaseKey(-50), "Just a moment…");
  assert.equal(latencyPhaseKey(400), "Reading screen…");
  assert.equal(latencyPhaseKey(1200), "Planning action…");
  assert.equal(latencyPhaseKey(2600), "Almost ready…");
  assert.equal(latencyPhaseKey(5000), "One more second…");
  assert.ok(PHASE_TICK_MS > 0 && PHASE_TICK_MS <= 500);
  assert.equal(shouldShowOccupiedHint(LONG_WAIT_MS - 1), false);
  assert.equal(shouldShowOccupiedHint(LONG_WAIT_MS), true);
});
