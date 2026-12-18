// Pure scope normalization, browser tab-title matching, and Dual-Mode
// focus/pointer isolation helpers.

const SCOPE_KINDS = Object.freeze(["desktop", "display", "window", "tab"]);
const DEFAULT_SCOPE = Object.freeze({ kind: "desktop" });

const BROWSER_SUFFIX_RE =
  /\s+[-—]\s+(?:Google Chrome|Microsoft\s*Edge|Mozilla Firefox|Brave|Opera|Vivaldi|Arc)(?:\s+\(.*\))?$/i;
const TAB_BADGE_RE = /^(?:[([【]\s*\d+\+?\s*[)\]】]\s*)+/;

function normalizeScope(raw) {
  if (!raw || typeof raw !== "object") return { ...DEFAULT_SCOPE };
  const kind = SCOPE_KINDS.includes(raw.kind) ? raw.kind : "desktop";
  if (kind === "desktop") return { kind: "desktop" };
  const next = { kind };
  if (raw.displayId != null) next.displayId = String(raw.displayId);
  if (typeof raw.displayLabel === "string" && raw.displayLabel.trim())
    next.displayLabel = raw.displayLabel.trim().slice(0, 48);
  if (kind === "window" || kind === "tab") {
    if (raw.hwnd != null && String(raw.hwnd).trim())
      next.hwnd = String(raw.hwnd).trim();
    if (Number.isSafeInteger(raw.pid) && raw.pid > 0) next.pid = raw.pid;
    if (typeof raw.processName === "string" && raw.processName.trim())
      next.processName = raw.processName.trim().slice(0, 64);
    if (typeof raw.title === "string" && raw.title.trim())
      next.title = raw.title.trim().slice(0, 160);
  }
  if (kind === "tab") {
    const tabSource =
      typeof raw.tabTitle === "string" && raw.tabTitle.trim()
        ? raw.tabTitle
        : next.title || "";
    const core = extractTabCore(tabSource);
    if (core) next.tabTitle = core.slice(0, 140);
  }
  return next;
}

function stripTabBadge(title) {
  if (typeof title !== "string") return "";
  return title.replace(TAB_BADGE_RE, "").replace(/\s+/g, " ").trim();
}

function extractTabCore(title) {
  const clean = stripTabBadge(title);
  if (!clean) return "";
  return clean.replace(BROWSER_SUFFIX_RE, "").trim();
}

function matchesTabTitle(currentTitle, boundTabTitle) {
  const bound = extractTabCore(boundTabTitle).toLowerCase();
  const current = extractTabCore(currentTitle).toLowerCase();
  if (!bound || !current) return false;
  if (current === bound) return true;
  if (bound.length >= 8 && current.startsWith(bound)) return true;
  if (current.length >= 8 && bound.startsWith(current)) return true;
  return false;
}

function pointInRect(point, rect) {
  if (
    !point ||
    !rect ||
    !Number.isFinite(point.x) ||
    !Number.isFinite(point.y) ||
    !Number.isFinite(rect.x) ||
    !Number.isFinite(rect.y) ||
    !Number.isFinite(rect.width) ||
    !Number.isFinite(rect.height)
  )
    return false;
  return (
    point.x >= rect.x &&
    point.x < rect.x + rect.width &&
    point.y >= rect.y &&
    point.y < rect.y + rect.height
  );
}

// In strict single-control mode, every movement counts. In Dual Mode, pointer
// activity outside the bound scope (other monitor or other app window) never
// pauses Loft.
function isPointInScope(
  point,
  {
    scope = DEFAULT_SCOPE,
    dualMode = false,
    displayBounds = null,
    windowRect = null,
    sessionDisplayBounds = null,
  } = {},
) {
  if (!dualMode) return true;
  const kind = scope?.kind || "desktop";
  if (kind === "window" || kind === "tab") {
    if (windowRect) return pointInRect(point, windowRect);
    if (displayBounds) return pointInRect(point, displayBounds);
    return sessionDisplayBounds
      ? pointInRect(point, sessionDisplayBounds)
      : true;
  }
  if (kind === "display") {
    if (displayBounds) return pointInRect(point, displayBounds);
    return sessionDisplayBounds
      ? pointInRect(point, sessionDisplayBounds)
      : true;
  }
  // Desktop scope under Dual Mode still isolates per monitor when the session
  // screen is known, so working on Monitor 2 does not interrupt Monitor 1.
  if (sessionDisplayBounds) return pointInRect(point, sessionDisplayBounds);
  return true;
}

function isTypingInScope({
  activeHwnd = null,
  activeDisplayId = null,
  scope = DEFAULT_SCOPE,
  dualMode = false,
  sessionDisplayId = null,
} = {}) {
  if (!dualMode) return true;
  const kind = scope?.kind || "desktop";
  if (kind === "window" || kind === "tab") {
    return Boolean(
      scope.hwnd && activeHwnd && String(activeHwnd) === String(scope.hwnd),
    );
  }
  if (kind === "display") {
    return Boolean(
      scope.displayId != null &&
      activeDisplayId != null &&
      String(activeDisplayId) === String(scope.displayId),
    );
  }
  if (sessionDisplayId != null && activeDisplayId != null)
    return String(activeDisplayId) === String(sessionDisplayId);
  return true;
}

const BROWSER_PROCESS_RE =
  /^(?:chrome|msedge|firefox|brave|opera|vivaldi|arc|chromium|iexplore)$/i;
const WRAPPER_PROCESS_RE =
  /^(?:ApplicationFrameHost|WWAHost|msedgewebview2|TextInputHost|SystemSettings)$/i;
const BROWSER_NAMES = Object.freeze({
  chrome: "Chrome",
  chromium: "Chromium",
  msedge: "Edge",
  firefox: "Firefox",
  brave: "Brave",
  opera: "Opera",
  vivaldi: "Vivaldi",
  arc: "Arc",
});

function isBrowserWindow({ processName = "", title = "" } = {}) {
  return (
    BROWSER_PROCESS_RE.test(String(processName).trim()) ||
    BROWSER_SUFFIX_RE.test(String(title).trim())
  );
}

function browserNameFrom({ processName = "", title = "" } = {}) {
  const proc = String(processName).trim().toLowerCase();
  if (Object.hasOwn(BROWSER_NAMES, proc)) return BROWSER_NAMES[proc];
  const m = BROWSER_SUFFIX_RE.exec(String(title).trim());
  if (!m) return processName ? String(processName).trim() : "Browser";
  return m[0]
    .replace(/^\s*[-—]\s+/, "")
    .replace(/\s+\(.*\)$/, "")
    .trim();
}

function friendlyWindowLabel({ processName = "", title = "" } = {}) {
  const rawTitle = String(title || "").trim();
  const proc = String(processName || "").trim();
  if (rawTitle) {
    if (isBrowserWindow({ processName: proc, title: rawTitle })) {
      const core = extractTabCore(rawTitle);
      if (core) return core;
    }
    return rawTitle;
  }
  if (proc && !WRAPPER_PROCESS_RE.test(proc)) return proc;
  return "";
}

function computeDisplayMap(displays = [], primaryId = null) {
  const list = Array.isArray(displays)
    ? displays.filter(
        (d) => d?.bounds && d.bounds.width > 0 && d.bounds.height > 0,
      )
    : [];
  if (!list.length) return [];
  const minX = Math.min(...list.map((d) => d.bounds.x));
  const minY = Math.min(...list.map((d) => d.bounds.y));
  const maxX = Math.max(...list.map((d) => d.bounds.x + d.bounds.width));
  const maxY = Math.max(...list.map((d) => d.bounds.y + d.bounds.height));
  const spanW = Math.max(1, maxX - minX);
  const spanH = Math.max(1, maxY - minY);
  return list.map((d, i) => ({
    id: String(d.id),
    shortLabel: `M${i + 1}`,
    primary: primaryId != null ? String(d.id) === String(primaryId) : i === 0,
    left: Math.round(((d.bounds.x - minX) / spanW) * 1000) / 10,
    top: Math.round(((d.bounds.y - minY) / spanH) * 1000) / 10,
    width: Math.max(8, Math.round((d.bounds.width / spanW) * 1000) / 10),
    height: Math.max(14, Math.round((d.bounds.height / spanH) * 1000) / 10),
  }));
}

function describeScope(scope, tr = (s) => s) {
  const s = normalizeScope(scope);
  if (s.kind === "display") {
    const badge = s.displayLabel || tr("Screen");
    return {
      kind: "display",
      badge,
      detail: tr("Bound to {target}", { target: badge }),
    };
  }
  if (s.kind === "window") {
    const label = friendlyWindowLabel(s) || tr("Window");
    const badge = label.slice(0, 22);
    return {
      kind: "window",
      badge,
      detail: tr("Bound to {target}", {
        target: s.title || s.processName || badge,
      }),
    };
  }
  if (s.kind === "tab") {
    const rawTab = s.tabTitle || extractTabCore(s.title) || tr("Tab");
    const tab = rawTab.slice(0, 18);
    return {
      kind: "tab",
      badge: `Tab · ${tab}`,
      detail: tr("Bound to tab {target}", {
        target: rawTab,
      }),
    };
  }
  return {
    kind: "desktop",
    badge: tr("Desktop"),
    detail: tr("All screens"),
  };
}

module.exports = {
  SCOPE_KINDS,
  DEFAULT_SCOPE,
  normalizeScope,
  stripTabBadge,
  extractTabCore,
  matchesTabTitle,
  isBrowserWindow,
  browserNameFrom,
  friendlyWindowLabel,
  computeDisplayMap,
  pointInRect,
  isPointInScope,
  isTypingInScope,
  describeScope,
};
