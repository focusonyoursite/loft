const { directTarget, validate } = require("./commands");

function normalizeLabel(value) {
  if (typeof value !== "string") return "";
  return value
    .normalize("NFD")
    .replace(/\p{Mn}/gu, "")
    .normalize("NFC")
    .toLowerCase()
    .trim()
    .replace(/\s+/g, " ");
}

// Tier 1 deterministic local click via accessibility control map.
// Never bypasses Guard approval, cost checks, or target verification.
async function tryFastAction(input, { guard, act, language, signal } = {}) {
  const target = directTarget(input, language);
  if (!target) return null;
  if (
    signal?.aborted ||
    !guard ||
    typeof guard.map !== "function" ||
    typeof act !== "function"
  )
    return null;

  const items = await guard.map();
  if (signal?.aborted || !Array.isArray(items) || !items.length) return null;

  const query = normalizeLabel(target.label);
  if (!query) return null;
  const matches = items.filter((item) => {
    const name = normalizeLabel(item?.name);
    if (!name) return false;
    const role = normalizeLabel(item?.role);
    return name === query || (role && `${name} ${role}` === query);
  });
  if (matches.length !== 1) return null;

  const item = matches[0];
  if (!Number.isFinite(item?.x) || !Number.isFinite(item?.y)) return null;

  if (guard.access?.run) {
    const valid = await guard.access.run("matches", item.target);
    if (!valid || signal?.aborted) return null;
  }

  if (typeof guard.read === "function") {
    const frame = await guard.read();
    if (signal?.aborted || !frame) return null;
    guard.observation = { frame, map: [item] };
  } else {
    guard.observation = { ...(guard.observation || {}), map: [item] };
  }

  const steps = validate([
    { action: target.action, x: item.x, y: item.y, effect: "none" },
  ]);
  const result = await act(steps);
  return { action: target.action, item, result };
}

module.exports = { tryFastAction, normalizeLabel };
