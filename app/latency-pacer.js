// Pure perceived-latency pacer: replaces static waits with instant feedback
// and progressive micro-status phases (Doherty Threshold / occupied time).

const PHASE_TICK_MS = 320;
const LONG_WAIT_MS = 1050;

function latencyPhaseKey(elapsedMs) {
  const ms = Math.max(0, Number(elapsedMs) || 0);
  if (ms < 350) return "Just a moment…";
  if (ms < 1100) return "Reading screen…";
  if (ms < 2400) return "Planning action…";
  if (ms < 4500) return "Almost ready…";
  return "One more second…";
}

function shouldShowOccupiedHint(elapsedMs) {
  return (Number(elapsedMs) || 0) >= LONG_WAIT_MS;
}

if (typeof module !== "undefined" && module.exports) {
  module.exports = {
    PHASE_TICK_MS,
    LONG_WAIT_MS,
    latencyPhaseKey,
    shouldShowOccupiedHint,
  };
}
