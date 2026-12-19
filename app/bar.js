const $ = (id) => document.getElementById(id);
const input = $("prompt");
const panel = $("bar");
const palette = $("palette");
const statusPill = $("status-pill");
const ownerBadge = $("owner-badge");
const scopeBtn = $("scope-btn");
const procToggle = $("proc-toggle");
const processStrip = $("process-strip");
const scopeSheet = $("scope-sheet");
const iconMenu = $("icon-menu");
const barIcon = $("bar-icon") || document.querySelector("#command img");
const iconWrap = $("icon-wrap");
// Hold the Loft mark this long (ms) to open its menu. Keep in sync with
// ICON_LONG_PRESS_MS in privacy-pause.js and the ring animation in bar.css.
const ICON_HOLD_MS = 600;
const scaleHandle = $("scale-handle");
const wave = new Wave($("wave"));
palette.hidden = true;
statusPill.hidden = true;
processStrip.hidden = true;
scopeSheet.hidden = true;
if (iconMenu) iconMenu.hidden = true;
$("gear").append(draw("gear"));
$("go").append(draw("mic"));
$("stop").append(draw("stop"));
procToggle.append(draw("activity"));

let prefs,
  // What the bar is doing. Only the main process changes it, except for a
  // voice session that is starting here.
  mode = "idle",
  said = "",
  hint = "",
  over = false,
  voice = false,
  audioReady = false,
  busy = false,
  paletteItems = [],
  paletteIndex = -1,
  paletteTimer,
  paletteOpen = false,
  stream,
  context,
  audioTimer,
  doneTimer,
  recordTimer,
  latencyTimer,
  latencyStartedAt = 0,
  recorder,
  display,
  opening,
  displayVersion = 0,
  version = 0,
  scopeOpen = false,
  iconMenuOpen = false,
  privacyPaused = false,
  telemetry = {
    owner: "user",
    phase: "idle",
    privacyPaused: false,
    dualMode: false,
    scope: { kind: "desktop", badge: "Desktop", detail: "All screens" },
    ai: "",
    stt: "",
    tts: "",
    step: "",
    scale: 1,
    queuedCount: 0,
  };
const video = document.createElement("video");
video.muted = true;

// The window is transparent, so it must never be larger than what is drawn.
// Grow it before the bar grows and shrink it after, or the edges are cut off.
let size = { width: 240, height: 42 },
  shrink;
const measure = document.createElement("canvas").getContext("2d");
function wantedWidth() {
  if (!palette.hidden) return 520;
  if (!$("sheet").hidden || !$("settings").hidden) return 352;
  if (!scopeSheet.hidden) return 460;
  if (iconMenu && !iconMenu.hidden)
    return Math.max(280, !processStrip.hidden ? 430 : 280);
  const hudFloor = !processStrip.hidden ? 430 : 240;
  if (mode === "idle" && (!hint || input.value))
    return over || input.value ? Math.max(430, hudFloor) : hudFloor;
  if (mode === "listening" && !said) return hudFloor === 430 ? 430 : 190;
  const style = getComputedStyle(input);
  measure.font = style.font || style.fontSize + " sans-serif";
  const extra = { listening: 180, paused: 210 + $("carry").offsetWidth };
  return Math.min(
    520,
    Math.max(
      hudFloor === 430 ? 430 : mode === "listening" ? 220 : 360,
      Math.ceil(measure.measureText(said || hint).width) + (extra[mode] || 200),
    ),
  );
}
function resize(width, height) {
  if (width === size.width && height === size.height) return;
  size = { width, height };
  sky.send("resize", width, height);
}
function fit() {
  const width = wantedWidth();
  panel.style.width = width + "px";
  const height = panel.offsetHeight;
  if (!height) return;
  resize(Math.max(width, size.width), Math.max(height, size.height));
  clearTimeout(shrink);
  shrink = setTimeout(() => resize(width, panel.offsetHeight || height), 430);
}
new ResizeObserver(fit).observe(panel);
// Long pages scroll inside the sheet, so the bar stays in reach.
function setRoom() {
  const room = Math.max(160, (screen.availHeight || 800) - 24);
  $("settings").style.maxHeight = room + "px";
  $("sheet").style.maxHeight = room - 42 + "px";
}
setRoom();

function announce(text) {
  if ($("live").textContent !== text) $("live").textContent = text;
}
function refresh() {
  const typed = !!input.value.trim();
  const idle = mode === "idle";
  const running = voice || busy || ["listening", "working"].includes(mode);
  const recording = mode === "recording";
  panel.classList.toggle("wide", idle && (over || typed));
  panel.classList.toggle("listening", mode === "listening");
  panel.classList.toggle("heard", mode === "listening" && !!said);
  panel.classList.toggle("paused", mode === "paused" || privacyPaused);
  panel.classList.toggle("privacy-paused", privacyPaused);
  panel.classList.toggle("working", ["working", "waiting"].includes(mode));
  panel.classList.toggle(
    "words-clickable",
    mode === "paused" || mode === "done",
  );
  input.hidden = !idle || privacyPaused;
  input.placeholder =
    !$("sheet").hidden && $("sheet").dataset.kind === "reply"
      ? tr("Ask a follow-up…")
      : hint || tr("Ask Loft…");
  $("words").hidden =
    !privacyPaused && (idle || (mode === "listening" && !said));
  $("words").textContent = privacyPaused
    ? tr("Privacy pause · All sensors off")
    : said;
  $("rec").hidden = !recording;
  $("wave").hidden = mode !== "listening";
  $("gear").hidden = (!idle && !privacyPaused) || !!prefs?.wayland;
  $("carry").hidden = mode !== "paused" && !privacyPaused;
  $("carry").textContent = privacyPaused ? tr("Resume Loft") : tr("Carry on");
  const showStatusPill =
    idle &&
    !prefs?.wayland &&
    $("settings").hidden &&
    !!prefs?.network &&
    (paletteOpen || typed);
  statusPill.hidden = !showStatusPill;
  if (showStatusPill) renderStatusPill();
  renderTelemetry();
  $("mark").hidden = !["working", "done"].includes(mode);
  $("mark").className = "st " + (mode === "done" ? "ok" : "go");
  $("stop").hidden = !(running || recording);
  // Typing works without a microphone. The button then sends what's written.
  const voiceOff = prefs?.wayland || prefs?.voice === false || privacyPaused;
  $("go").hidden =
    privacyPaused || running || recording || ["paused", "done"].includes(mode)
      ? true
      : voiceOff && !typed;
  $("go").classList.toggle("mic", !typed);
  $("go").classList.toggle("stop", typed);
  $("go").replaceChildren(draw(typed ? "send" : "mic"));
  $("go").title = tr(typed ? "Send" : "Start listening");
  $("go").setAttribute("aria-label", $("go").title);
  if (mode === "listening") wave.start();
  else wave.stop();
  fit();
}
function renderStatusPill() {
  const netMode = prefs?.network?.mode || "local-only";
  const profileLabel =
    netMode === "air-gapped"
      ? tr("Air-gapped")
      : netMode === "local-only"
        ? tr("100% Local")
        : netMode === "lan"
          ? tr("LAN Server")
          : prefs?.activeProfile?.name || tr("Google AI Ultra");
  const dotClass =
    netMode === "external" ? "warn" : netMode === "google-ultra" ? "sky" : "ok";
  statusPill.replaceChildren(
    h("span.privacy-dot." + dotClass),
    h("span", null, profileLabel),
  );
  statusPill.setAttribute("aria-label", profileLabel);
  statusPill.title = profileLabel;
}
function renderTelemetry() {
  const hideExtra =
    !!prefs?.wayland || !$("settings").hidden || !$("sheet").hidden;
  ownerBadge.hidden = hideExtra;
  scopeBtn.hidden = hideExtra || mode === "listening";
  procToggle.hidden = hideExtra || mode === "listening";
  if (hideExtra) {
    processStrip.hidden = true;
    scopeSheet.hidden = true;
    return;
  }
  const pausedState =
    privacyPaused || mode === "paused" || telemetry.phase === "paused";
  const sys =
    !pausedState &&
    (telemetry.owner === "system" ||
      voice ||
      busy ||
      ["listening", "working", "waiting"].includes(mode));
  ownerBadge.className =
    "owner-pill " + (sys ? "system" : pausedState ? "paused" : "user");
  const ownerLabel = privacyPaused
    ? tr("Muted")
    : sys
      ? "Loft"
      : pausedState
        ? tr("Paused")
        : tr("Ready");
  ownerBadge.replaceChildren(h("span.owner-dot"), h("span", null, ownerLabel));
  ownerBadge.title = privacyPaused
    ? tr("Privacy pause · All sensors off")
    : sys
      ? tr("Loft is active. Click to pause.")
      : pausedState
        ? tr("Loft is paused. Click to resume.")
        : tr("Loft is ready.");
  ownerBadge.setAttribute("aria-label", ownerBadge.title);

  const scopeLabel = telemetry.scope?.badge || tr("Desktop");
  const dual = Boolean(telemetry.dualMode ?? prefs?.dualMode);
  scopeBtn.className = "scope-pill" + (dual ? " dual" : "");
  scopeBtn.replaceChildren(
    h("span", null, dual ? `${scopeLabel} · Dual` : scopeLabel),
  );
  scopeBtn.title = telemetry.scope?.detail || tr("Scope and Dual Mode");
  scopeBtn.setAttribute("aria-label", scopeBtn.title);

  const showHud =
    prefs?.showProcessHud === true &&
    $("sheet").hidden &&
    $("settings").hidden &&
    palette.hidden;
  procToggle.classList.toggle("active", prefs?.showProcessHud === true);
  processStrip.hidden = !showHud;
  if (showHud) {
    const audioChips = [];
    if (telemetry.stt && telemetry.tts && telemetry.stt !== telemetry.tts) {
      audioChips.push(
        h("span.proc-chip", null, tr("In: {name}", { name: telemetry.stt })),
        h("span.proc-chip", null, tr("Voice: {name}", { name: telemetry.tts })),
      );
    } else if (telemetry.stt) {
      audioChips.push(h("span.proc-chip", null, telemetry.stt));
    } else if (telemetry.tts) {
      audioChips.push(
        h("span.proc-chip", null, tr("Voice: {name}", { name: telemetry.tts })),
      );
    }
    const chips = [
      h(
        "span.proc-chip" + (sys ? ".live" : pausedState ? ".warn" : ""),
        null,
        h("span.dot"),
        sys ? tr("Loft active") : pausedState ? tr("Paused") : tr("You active"),
      ),
      telemetry.ai && h("span.proc-chip", null, telemetry.ai),
      ...audioChips,
      dual && h("span.proc-chip.live", null, tr("Dual Mode")),
      !pausedState &&
        telemetry.step &&
        h("span.proc-chip", null, telemetry.step),
      telemetry.queuedCount > 0 &&
        h(
          "span.proc-chip.live",
          null,
          tr("Queued: {count}", { count: telemetry.queuedCount }),
        ),
      telemetry.perf?.p95Ms > 0 &&
        h(
          "span.proc-chip",
          {
            title:
              telemetry.perf.staleRejects > 0
                ? `Stale rejects: ${telemetry.perf.staleRejects}`
                : "Pipeline latency p95",
          },
          telemetry.perf.frameAgeMs != null
            ? `p95 ${telemetry.perf.p95Ms}ms · ${telemetry.perf.frameAgeMs}ms`
            : `p95 ${telemetry.perf.p95Ms}ms`,
        ),
    ].filter(Boolean);
    processStrip.replaceChildren(...chips);
  }
  scopeSheet.hidden = !scopeOpen || !$("settings").hidden || !$("sheet").hidden;
}
function closeScopeSheet() {
  if (!scopeOpen) return;
  scopeOpen = false;
  scopeSheet.hidden = true;
  scopeSheet.replaceChildren();
  refresh();
}
async function openScopeSheet() {
  scopeOpen = !scopeOpen;
  if (!scopeOpen) return closeScopeSheet();
  closePalette();
  const data = await sky.invoke("scope", "listDisplays").catch(() => null);
  if (!scopeOpen) return;
  const current = data?.scope || telemetry.scope || { kind: "desktop" };
  const dual = Boolean(data?.dualMode ?? prefs?.dualMode);
  const displays = Array.isArray(data?.displays) ? data.displays : [];
  const displayMap = Array.isArray(data?.displayMap) ? data.displayMap : [];
  const tabs = Array.isArray(data?.tabs) ? data.tabs : [];
  const windows = Array.isArray(data?.windows) ? data.windows : [];
  const choose = async (action, payload) => {
    const res = await sky.invoke("scope", action, payload).catch(fail);
    if (res?.scope) {
      telemetry = {
        ...telemetry,
        scope: { ...telemetry.scope, ...res.scope },
        dualMode: res.dualMode,
      };
    }
    closeScopeSheet();
    refresh();
  };
  const renderCard = (item, kind) => {
    const active =
      current.kind === kind &&
      current.hwnd &&
      String(current.hwnd) === String(item.hwnd);
    const title =
      kind === "tab" ? item.tabTitle || item.title : item.label || item.title;
    const sub =
      kind === "tab"
        ? item.browserName || item.processName || "Browser"
        : item.title !== item.label
          ? item.processName || ""
          : item.processName && !/ApplicationFrameHost/i.test(item.processName)
            ? item.processName
            : "";
    return h(
      "button.scope-card" + (active ? ".active" : ""),
      {
        title: item.title || title,
        onclick: () =>
          choose(kind === "tab" ? "bindTabById" : "bindWindowById", item),
      },
      item.thumbnail && h("img.scope-thumb", { src: item.thumbnail, alt: "" }),
      h(".scope-card-title", null, title),
      sub && h(".scope-card-sub", null, sub),
    );
  };
  scopeSheet.replaceChildren(
    h(
      ".scope-head",
      null,
      h("span", null, tr("Scope and Dual Mode")),
      h(
        ".scope-head-actions",
        null,
        h(
          "button.scope-opt" + (dual ? ".active" : ""),
          {
            onclick: async () => {
              await sky.invoke("scope", "setDualMode", { enabled: !dual });
              if (prefs) prefs = { ...prefs, dualMode: !dual };
              scopeOpen = false;
              await openScopeSheet();
            },
          },
          dual ? tr("Dual Mode: On") : tr("Dual Mode: Off"),
        ),
        btn("sec sm", tr("Close"), closeScopeSheet),
      ),
    ),
    h(
      ".scope-section",
      null,
      h(".scope-label", null, tr("Screens")),
      displayMap.length > 0 &&
        h(
          ".scope-minimap",
          null,
          ...displayMap.map((m) =>
            h(
              "button.scope-monitor" +
                (current.kind === "display" && current.displayId === m.id
                  ? ".active"
                  : ""),
              {
                style: `left:${m.left}%;top:${m.top}%;width:${m.width}%;height:${m.height}%`,
                onclick: () => choose("bindDisplay", { displayId: m.id }),
              },
              m.primary ? `${m.shortLabel} ★` : m.shortLabel,
            ),
          ),
        ),
      h(
        ".scope-grid",
        null,
        h(
          "button.scope-opt" + (current.kind === "desktop" ? ".active" : ""),
          { onclick: () => choose("bindDesktop") },
          tr("All screens"),
        ),
        ...displays.map((d) =>
          h(
            "button.scope-opt" +
              (current.kind === "display" && current.displayId === d.id
                ? ".active"
                : ""),
            { onclick: () => choose("bindDisplay", { displayId: d.id }) },
            d.label,
          ),
        ),
      ),
    ),
    h(
      ".scope-section",
      null,
      h(".scope-label", null, tr("Browser tabs")),
      tabs.length > 0
        ? h(".scope-cards", null, ...tabs.map((t) => renderCard(t, "tab")))
        : h(
            ".scope-grid",
            null,
            h("p.scope-empty", null, tr("No open browser tabs detected")),
            h(
              "button.scope-opt" + (current.kind === "tab" ? ".active" : ""),
              { onclick: () => choose("bindActiveTab") },
              tr("Current tab"),
            ),
          ),
    ),
    h(
      ".scope-section",
      null,
      h(".scope-label", null, tr("Apps & windows")),
      windows.length > 0
        ? h(
            ".scope-cards",
            null,
            ...windows.map((w) => renderCard(w, "window")),
          )
        : h(
            ".scope-grid",
            null,
            h("p.scope-empty", null, tr("No open app windows detected")),
            h(
              "button.scope-opt" + (current.kind === "window" ? ".active" : ""),
              { onclick: () => choose("bindActiveWindow") },
              data?.lastWindow?.label
                ? tr("Window: {name}", { name: data.lastWindow.label })
                : tr("Active window"),
            ),
          ),
    ),
  );
  scopeSheet.hidden = false;
  refresh();
}
const clampBarScale = (v) =>
  Math.round(Math.min(1.6, Math.max(0.75, v)) * 100) / 100;
function stepScale(delta, persist = true) {
  const cur = clampBarScale(prefs?.barScale ?? telemetry.scale ?? 1);
  const next = delta === 0 ? 1 : clampBarScale(cur + delta);
  if (prefs) prefs = { ...prefs, barScale: next };
  telemetry = { ...telemetry, scale: next };
  sky.send("setScale", next);
  if (persist) sky.invoke("set", "barScale", next).catch(() => {});
}
function closePalette() {
  clearTimeout(paletteTimer);
  paletteOpen = false;
  paletteItems = [];
  paletteIndex = -1;
  if (!palette.hidden) {
    palette.hidden = true;
    palette.replaceChildren();
    refresh();
  }
}
function renderPalette() {
  if (
    !paletteOpen ||
    !paletteItems.length ||
    !$("settings").hidden ||
    !$("sheet").hidden
  ) {
    palette.hidden = true;
    palette.replaceChildren();
    return;
  }
  palette.hidden = false;
  const list = h(
    ".palette-list",
    { role: "listbox", "aria-label": tr("Suggestions") },
    ...paletteItems.map((item, idx) =>
      h(
        "button.palette-row" + (idx === paletteIndex ? ".active" : ""),
        {
          type: "button",
          role: "option",
          "aria-selected": String(idx === paletteIndex),
          onclick: () => runPaletteItem(item),
        },
        h("span", null, item.title),
        h(
          "span.palette-meta",
          null,
          item.category && h("span", null, tr(item.category)),
          item.latency && h("span", null, item.latency),
        ),
      ),
    ),
  );
  palette.replaceChildren(list);
  refresh();
}
function runPaletteItem(item) {
  if (!item) return;
  closePalette();
  input.value = "";
  if (item.command?.startsWith("__profile__:")) {
    sky.send("switchProfile", item.command.slice("__profile__:".length));
  } else if (item.command) {
    sky.send("command", item.command);
  }
  refresh();
}
function loadPalette(query = "") {
  if (
    prefs?.wayland ||
    mode !== "idle" ||
    !$("settings").hidden ||
    !$("sheet").hidden
  )
    return;
  clearTimeout(paletteTimer);
  paletteTimer = setTimeout(
    async () => {
      const list = await sky.invoke("suggestions", query).catch(() => []);
      if (!Array.isArray(list) || !list.length || mode !== "idle") {
        closePalette();
        return;
      }
      paletteOpen = true;
      paletteItems = list;
      paletteIndex = query.trim() ? 0 : -1;
      renderPalette();
    },
    query ? 45 : 0,
  );
}
function show(next, text = "") {
  clearTimeout(doneTimer);
  clearInterval(recordTimer);
  clearInterval(latencyTimer);
  latencyTimer = undefined;
  mode = next;
  said = text;
  hint = "";
  if (
    next === "working" &&
    !privacyPaused &&
    typeof latencyPhaseKey === "function"
  ) {
    const isGenericWait = !text || text === tr("Working") || text === "Working";
    if (isGenericWait) {
      latencyStartedAt = Date.now();
      said = tr(latencyPhaseKey(0));
      latencyTimer = setInterval(
        () => {
          if (mode !== "working" || privacyPaused) {
            clearInterval(latencyTimer);
            latencyTimer = undefined;
            return;
          }
          const nextCue = tr(latencyPhaseKey(Date.now() - latencyStartedAt));
          if (said !== nextCue) {
            said = nextCue;
            $("words").textContent = said;
          }
        },
        typeof PHASE_TICK_MS === "number" ? PHASE_TICK_MS : 320,
      );
    }
  }
  if (!["idle", "listening"].includes(next)) closeSheet();
  announce(next === "listening" ? tr("Listening") : said);
  refresh();
}
function closeSheet() {
  $("sheet").hidden = true;
  $("sheet").dataset.kind = "";
  $("sheet").replaceChildren();
}
function openSheet(kind, ...nodes) {
  closePalette();
  if (!$("settings").hidden) closeSettings();
  $("sheet").replaceChildren(...nodes.filter(Boolean));
  $("sheet").dataset.kind = kind;
  $("sheet").hidden = false;
  $("sheet").scrollTop = 0;
  refresh();
}

// Replies are data. Only bold, lists and web addresses get any formatting.
function inline(text) {
  return text
    .split(/(\*\*[^*\n]+\*\*|https:\/\/[^\s<>"”)\]]+[^\s<>"”)\].,;:!?])/)
    .filter(Boolean)
    .map((part) =>
      part.startsWith("**") && part.endsWith("**") && part.length > 4
        ? h("b", null, part.slice(2, -2))
        : part.startsWith("https://")
          ? h(
              "a",
              {
                role: "link",
                tabindex: "0",
                onclick: () => sky.invoke("openLink", part).catch(fail),
                onkeydown: (e) => e.key === "Enter" && e.currentTarget.click(),
              },
              part,
            )
          : part,
    );
}
function reply(text) {
  const node = h(".reply", { tabindex: "0", dir: "auto", lang: input.lang });
  let list;
  for (const line of text.split("\n")) {
    const item = /^\s*(?:([-*•])|\d+[.)])\s+(.+)/.exec(line);
    if (item) {
      const kind = item[1] ? "ul" : "ol";
      if (list?.localName !== kind) node.append((list = h(kind)));
      list.append(h("li", null, ...inline(item[2])));
      continue;
    }
    list = null;
    const plain = line.trim().replace(/^#{1,6}\s+/, "");
    if (plain) node.append(h("p", null, ...inline(plain)));
  }
  return node;
}
// Keep the scroll container and unchanged paragraphs while the answer grows.
// Replacing the sheet on each update drops keyboard focus and text selection.
function showReply(text) {
  const next = reply(text);
  const current = document.querySelector("#sheet .reply");
  if (!current) return openSheet("reply", next);
  const top = current.scrollTop;
  const focused = current.contains(document.activeElement);
  current.lang = next.lang;
  let index = 0;
  for (const child of [...next.children]) {
    const old = current.children[index++];
    if (!old) current.append(child);
    else if (!old.isEqualNode(child)) old.replaceWith(child);
  }
  while (current.children.length > index) current.lastChild.remove();
  if (focused && !current.contains(document.activeElement))
    current.focus({ preventScroll: true });
  current.scrollTop = top;
  refresh();
}
// A problem or a decision. The main process sends the words and names the
// action behind each button. Nothing here can approve anything.
function notice({ title, text, left, right, progress }) {
  mode = "idle";
  said = "";
  const button = (kind, b) =>
    btn(kind, b.label, () => {
      closeSheet();
      refresh();
      if (b.act === "settings") openSettings(b.page);
      else if (b.act === "mic") sky.invoke("permissions", "mic").catch(fail);
      else sky.send("next", b.act);
    });
  const buttons = [left && button("sec", left), right && button("pri", right)];
  const showLogLink =
    progress === undefined &&
    right?.act !== "update" &&
    right?.act !== "daily:on" &&
    left?.act !== "daily:on";
  openSheet(
    "notice",
    h("b.sh", null, title),
    h(
      "p.sp2",
      { dir: "auto" },
      text,
      showLogLink &&
        h(
          "button.link.log-link",
          { type: "button", onclick: () => sky.invoke("openLog") },
          tr("Open log"),
        ),
    ),
    progress !== undefined &&
      h(".prog", null, h("i", { style: `width:${progress}%` })),
    (left || right) && two(...buttons.filter(Boolean)),
  );
  announce(title + ". " + text);
}
// Something to say when the bar has nothing else to show. It never covers a
// reply, a problem or Settings, and never interrupts listening.
let offered,
  settled = false;
function offer(data = offered) {
  offered = data;
  if (!data || !settled) return;
  if (voice || busy || starting !== undefined || mode !== "idle") return;
  if (!$("settings").hidden || !$("sheet").hidden || input.value.trim()) return;
  offered = undefined;
  notice(data);
  $("sheet").dataset.kind = "offer";
}
function fail(e) {
  console.error("[bar] notice error:", reason(e));
  notice({
    title: tr("That didn’t work"),
    text: tr(reason(e)),
    right: { label: tr("OK"), act: "dismiss" },
  });
}
function finish({ kind, text, notice: problem }) {
  clearTimeout(startErrorTimer);
  if (kind === "notice") {
    console.warn(
      "[bar] end notice:",
      problem?.title || "",
      problem?.text || "",
    );
    return notice(problem);
  }
  if (kind === "paused") {
    console.info("[bar] paused:", text);
    return show("paused", text);
  }
  if (kind === "missed" || kind === "note") {
    show("idle");
    hint = text;
    announce(text);
    doneTimer = setTimeout(() => {
      show(voice ? "listening" : "idle");
    }, 5000);
    return refresh();
  }
  if (kind === "reply") {
    show(voice ? "listening" : "idle");
    showReply(text);
    return announce(text);
  }
  show("done", text);
  doneTimer = setTimeout(() => {
    if (mode === "done") show(voice ? "listening" : "idle");
  }, 2000);
}

panel.onmouseenter = () => {
  over = true;
  refresh();
};
panel.onmouseleave = () => {
  over = false;
  refresh();
};
input.oninput = () => {
  refresh();
  if (mode === "idle" && !prefs?.wayland) {
    if (input.value.trim()) loadPalette(input.value);
    else closePalette();
  }
  if (!prefs?.wayland && input.value.length === 1) sky.send("warm");
};
input.onkeydown = (e) => {
  if (
    e.key === "ArrowDown" &&
    !paletteOpen &&
    mode === "idle" &&
    !prefs?.wayland &&
    $("settings").hidden &&
    $("sheet").hidden
  ) {
    e.preventDefault();
    loadPalette(input.value);
    return;
  }
  if (!paletteOpen || !paletteItems.length) return;
  if (e.key === "ArrowDown") {
    e.preventDefault();
    paletteIndex = (paletteIndex + 1) % paletteItems.length;
    renderPalette();
  } else if (e.key === "ArrowUp") {
    e.preventDefault();
    paletteIndex =
      (paletteIndex - 1 + paletteItems.length) % paletteItems.length;
    renderPalette();
  } else if (
    e.key === "Enter" &&
    paletteIndex >= 0 &&
    paletteItems[paletteIndex]
  ) {
    e.preventDefault();
    runPaletteItem(paletteItems[paletteIndex]);
  }
};
statusPill.onclick = () => {
  closePalette();
  openSettings("profiles");
};
$("gear").onfocus = () => {
  over = true;
  refresh();
};
$("gear").onblur = () => {
  over = panel.matches(":hover");
  refresh();
};
function release() {
  version++;
  releaseDisplay();
}
function releaseDisplay() {
  displayVersion++;
  if (recorder?.state === "recording") recorder.stop();
  display?.getTracks().forEach((t) => t.stop());
  display = null;
  video.srcObject = null;
  frameCanvas.width = 0;
  opening = null;
}
function reset() {
  release();
  stopAudio();
  clearTimeout(audioTimer);
  context?.close();
  context = null;
  stream?.getTracks().forEach((t) => t.stop());
  stream = null;
  voice = audioReady = busy = false;
  if (!["idle", "done", "paused"].includes(mode)) show("idle");
  refresh();
}
async function startVoice(automatic) {
  const v = version;
  const session = await sky.invoke("voice", automatic);
  if (v !== version || !session) return;
  voice = true;
  show("listening");
  const mic = await navigator.mediaDevices.getUserMedia({
    audio: { channelCount: 1, echoCancellation: true, noiseSuppression: true },
  });
  if (v !== version) {
    mic.getTracks().forEach((t) => t.stop());
    return;
  }
  stream = mic;
  function audioFailed() {
    if (v !== version) return;
    sky.send("stop", "microphone");
    // Drop queued audio and release capture before the main process replies.
    reset();
  }
  const track = mic.getAudioTracks()[0];
  if (!track || track.readyState === "ended") return audioFailed();
  track.onended = audioFailed;
  // Even complete silence produces a block every 20 ms. Start the deadline
  // after permission is granted, and avoid scheduling a timer per block.
  let lastBlock = performance.now();
  function checkAudio() {
    if (v !== version) return;
    const remaining = 5000 - (performance.now() - lastBlock);
    if (remaining <= 0) return audioFailed();
    audioTimer = setTimeout(checkAudio, remaining);
  }
  checkAudio();
  const rate = session.rate || 24000;
  context = new AudioContext({ sampleRate: rate });
  await context.audioWorklet.addModule("audio.js");
  if (v !== version) return;
  const processor = new AudioWorkletNode(context, "pcm");
  processor.onprocessorerror = audioFailed;
  processor.port.onmessage = ({ data }) => {
    if (!voice || v !== version) return;
    if (data?.byteLength !== rate / 25) return audioFailed();
    lastBlock = performance.now();
    if (!audioReady) {
      audioReady = true;
      refresh();
    }
    wave.set(loudness(data));
    sky.send("audio", data);
  };
  context
    .createMediaStreamSource(stream)
    .connect(processor)
    .connect(context.destination);
  await context.resume();
  if (v === version && session.capture) await capture();
}
$("command").onsubmit = async (e) => {
  e.preventDefault();
  closePalette();
  closeIconMenu();
  if (privacyPaused) {
    announce(tr("Privacy pause · All sensors off"));
    return;
  }
  if (input.value.trim()) {
    clearTimeout(startErrorTimer);
    closeSheet();
    sky.send("command", input.value);
    input.value = "";
    refresh();
  } else if (prefs?.wayland || prefs?.voice === false) return;
  else if (voice) sky.send("stop");
  else await beginVoice();
};
// A second press while voice is still connecting would open another
// microphone that Stop never releases.
let starting;
// Stop clears the bar before a startup error shows. Only a new message or
// request may replace that error.
let startErrorTimer;
async function beginVoice(automatic = false) {
  if (privacyPaused) return;
  if (starting === version) return;
  clearTimeout(startErrorTimer);
  if ($("sheet").dataset.kind === "offer") closeSheet();
  const requested = (starting = version);
  try {
    await startVoice(automatic);
  } catch (e) {
    // Stop can close the AudioContext while addModule is still loading.
    // A cancelled start must never shut down the next recording.
    if (requested !== version) return;
    console.error("[bar] beginVoice failed:", reason(e));
    sky.send("stop");
    startErrorTimer = setTimeout(() => fail(e), 60);
  } finally {
    if (starting === requested) starting = undefined;
  }
}
$("stop").onclick = () => {
  stopAudio();
  sky.send("stop");
};
$("carry").onclick = () => {
  if (privacyPaused) {
    sky.invoke("control", "privacyResume").catch(fail);
    return;
  }
  sky.send("next", "carry");
};
ownerBadge.onclick = () => {
  if (privacyPaused) {
    sky.invoke("control", "privacyResume").catch(fail);
  } else if (telemetry.owner === "system" || voice || busy) {
    sky.invoke("control", "takeover").catch(fail);
  } else if (mode === "paused" || telemetry.phase === "paused") {
    sky.invoke("control", "handback").catch(fail);
  } else {
    openIconMenu();
  }
};
function closeIconMenu() {
  if (!iconMenu || !iconMenuOpen) return;
  iconMenuOpen = false;
  iconMenu.hidden = true;
  iconMenu.replaceChildren();
  fit();
}
function openIconMenu() {
  if (!iconMenu) return;
  closePalette();
  if (scopeOpen) closeScopeSheet();
  iconMenuOpen = true;
  iconMenu.hidden = false;
  iconMenu.replaceChildren(
    h(
      "button.icon-menu-item" + (privacyPaused ? ".resume" : ""),
      {
        type: "button",
        role: "menuitem",
        onclick: () => {
          closeIconMenu();
          sky
            .invoke("control", privacyPaused ? "privacyResume" : "privacyPause")
            .catch(fail);
        },
      },
      h(
        "span",
        null,
        privacyPaused ? tr("Resume Loft") : tr("Privacy pause (mute all)"),
      ),
      h(
        "span.icon-menu-hint",
        null,
        privacyPaused ? tr("Unlock") : tr("All off"),
      ),
    ),
    h(
      "button.icon-menu-item",
      {
        type: "button",
        role: "menuitem",
        onclick: () => {
          closeIconMenu();
          sky.send("hide");
        },
      },
      h("span", null, tr("Close Loft")),
      h("span.icon-menu-hint", null, tr("Stays in the tray")),
    ),
    h(
      "button.icon-menu-item.danger",
      {
        type: "button",
        role: "menuitem",
        onclick: () => {
          closeIconMenu();
          sky.send("quit");
        },
      },
      h("span", null, tr("Quit completely")),
    ),
  );
  fit();
}
if (barIcon) {
  barIcon.draggable = false;
  barIcon.oncontextmenu = (e) => {
    e.preventDefault();
    if (iconMenuOpen) closeIconMenu();
    else openIconMenu();
  };
  barIcon.onpointerdown = (e) => {
    if (e.button === 2) return;
    e.preventDefault();
    const startX = e.screenX;
    const startY = e.screenY;
    let lastX = startX;
    let lastY = startY;
    let dragged = false;
    let longPressed = false;
    iconWrap?.classList.add("holding");
    const holdTimer = setTimeout(() => {
      if (dragged) return;
      longPressed = true;
      iconWrap?.classList.remove("holding");
      openIconMenu();
    }, ICON_HOLD_MS);
    const onMove = (ev) => {
      if (longPressed) return;
      const dist = Math.hypot(ev.screenX - startX, ev.screenY - startY);
      if (!dragged && dist > 6) {
        dragged = true;
        clearTimeout(holdTimer);
        iconWrap?.classList.remove("holding");
        closeIconMenu();
      }
      if (dragged) {
        const dx = ev.screenX - lastX;
        const dy = ev.screenY - lastY;
        lastX = ev.screenX;
        lastY = ev.screenY;
        if (dx || dy) sky.send("drag", dx, dy);
      }
    };
    const cleanupDrag = () => {
      clearTimeout(holdTimer);
      iconWrap?.classList.remove("holding");
      window.removeEventListener?.("pointermove", onMove);
      window.removeEventListener?.("pointerup", cleanupDrag);
      window.removeEventListener?.("pointercancel", cleanupDrag);
    };
    window.addEventListener?.("pointermove", onMove);
    window.addEventListener?.("pointerup", cleanupDrag);
    window.addEventListener?.("pointercancel", cleanupDrag);
  };
}
if (typeof document !== "undefined") {
  document.addEventListener?.("pointerdown", (e) => {
    if (!iconMenuOpen || !iconMenu) return;
    if (iconMenu.contains(e.target) || barIcon?.contains(e.target)) return;
    closeIconMenu();
  });
}
scopeBtn.onclick = () => {
  void openScopeSheet();
};
procToggle.onclick = () => {
  const next = !(prefs?.showProcessHud === true);
  if (prefs) prefs = { ...prefs, showProcessHud: next };
  renderTelemetry();
  fit();
  sky.invoke("set", "showProcessHud", next).catch(() => {});
};
scaleHandle.onpointerdown = (e) => {
  if (typeof window === "undefined") return;
  e.preventDefault();
  const startX = e.screenX;
  const startY = e.screenY;
  const startScale = clampBarScale(prefs?.barScale ?? telemetry.scale ?? 1);
  let latest = startScale;
  const onMove = (ev) => {
    const delta = (ev.screenX - startX + (ev.screenY - startY)) / 240;
    latest = clampBarScale(startScale + delta);
    if (prefs) prefs = { ...prefs, barScale: latest };
    telemetry = { ...telemetry, scale: latest };
    sky.send("setScale", latest);
  };
  const onUp = () => {
    window.removeEventListener?.("pointermove", onMove);
    window.removeEventListener?.("pointerup", onUp);
    sky.invoke("set", "barScale", latest).catch(() => {});
  };
  window.addEventListener?.("pointermove", onMove);
  window.addEventListener?.("pointerup", onUp);
};
if (typeof window !== "undefined") {
  window.addEventListener?.(
    "wheel",
    (e) => {
      if (!e.ctrlKey) return;
      e.preventDefault();
      stepScale(e.deltaY < 0 ? 0.05 : -0.05, true);
    },
    { passive: false },
  );
}
$("words").onclick = () => {
  if (mode === "paused" || mode === "done") {
    show("idle");
    input.focus();
  }
};
document.onkeydown = (e) => {
  if (e.isComposing) return;
  if (e.ctrlKey && e.shiftKey && (e.key === "P" || e.key === "p")) {
    e.preventDefault();
    procToggle.onclick();
    return;
  }
  if (e.ctrlKey && ["=", "+", "-", "0"].includes(e.key)) {
    e.preventDefault();
    stepScale(e.key === "0" ? 0 : e.key === "-" ? -0.1 : 0.1, true);
    return;
  }
  if (e.key !== "Escape") return;
  if (iconMenuOpen) {
    closeIconMenu();
    return;
  }
  if (scopeOpen) {
    closeScopeSheet();
    return;
  }
  if (paletteOpen) {
    closePalette();
    return;
  }
  if (!$("settings").hidden) settingsBack();
  else if (!$("sheet").hidden) {
    const { kind } = $("sheet").dataset;
    if (kind === "notice") sky.send("next", "dismiss");
    if (kind === "offer") sky.send("next", "daily:later");
    closeSheet();
    refresh();
  } else if (mode === "paused") {
    show("idle");
    input.focus();
  } else sky.send("hide");
};
function capture() {
  if (privacyPaused)
    return Promise.reject(Error(tr("Privacy pause · All sensors off")));
  if (opening) return opening;
  const v = displayVersion;
  opening = (async () => {
    const s = await navigator.mediaDevices
      .getDisplayMedia({ video: { frameRate: 24 }, audio: false })
      .catch((cause) => {
        if (v !== displayVersion) throw Error("Cancelled");
        throw Error("Loft couldn’t see the screen.", { cause });
      });
    if (v !== displayVersion) {
      s.getTracks().forEach((t) => t.stop());
      throw Error("Cancelled");
    }
    display = s;
    s.getVideoTracks()[0].onended = () => {
      if (s === display) sky.send("stop");
    };
    video.srcObject = s;
    await video.play();
  })();
  // The next request starts over instead of repeating an old failure.
  opening.catch(() => {
    if (v === displayVersion) releaseDisplay();
  });
  return opening;
}
const frameCanvas = document.createElement("canvas");
async function media(kind, arg, fresh = false, maxEdge = 1440, quality = 0.78) {
  if (fresh) {
    // Bind every GNOME recording to a new verified source. Leave the voice
    // session and any newer recording alone on failure or cancellation.
    releaseDisplay();
    const current = displayVersion;
    try {
      return await media(kind, arg, false, maxEdge, quality);
    } finally {
      if (current === displayVersion) releaseDisplay();
    }
  }
  await capture();
  if (kind === "record") {
    const parts = [];
    const blob = await new Promise((resolve, reject) => {
      recorder = new MediaRecorder(display, { mimeType: "video/webm" });
      const current = recorder;
      current.ondataavailable = (e) => parts.push(e.data);
      current.onerror = () => reject(Error("Recording failed"));
      current.onstop = () => resolve(new Blob(parts));
      current.start();
      setTimeout(() => {
        if (current.state === "recording") current.stop();
      }, arg * 1000);
    });
    return blob.arrayBuffer();
  }
  const { videoWidth: w, videoHeight: h } = video;
  const c = kind === "crop" ? document.createElement("canvas") : frameCanvas;
  const r = kind === "crop" ? arg : { x: 0, y: 0, w: 1000, h: 1000 };
  const scale =
    kind === "crop" ? 1 : Math.min(1, (maxEdge || 1440) / Math.max(w, h));
  const width = Math.max(1, Math.round(((w * r.w) / 1000) * scale));
  const height = Math.max(1, Math.round(((h * r.h) / 1000) * scale));
  if (c.width !== width) c.width = width;
  if (c.height !== height) c.height = height;
  c.getContext("2d").drawImage(
    video,
    (w * r.x) / 1000,
    (h * r.y) / 1000,
    (w * r.w) / 1000,
    (h * r.h) / 1000,
    0,
    0,
    c.width,
    c.height,
  );
  return kind === "crop"
    ? c.toDataURL()
    : c.toDataURL("image/jpeg", quality || 0.78);
}
function record(seconds) {
  const started = performance.now();
  const clock = (s) =>
    Math.floor(s / 60) + ":" + String(s % 60).padStart(2, "0");
  const tick = () => {
    said = tr("Recording, {now} of {total}", {
      now: clock(
        Math.min(seconds, Math.floor((performance.now() - started) / 1000)),
      ),
      total: clock(seconds),
    });
    refresh();
  };
  show("recording");
  tick();
  announce(said);
  recordTimer = setInterval(tick, 500);
}
let playbackContext = null;
let nextPlayTime = 0;
const activeSources = new Set();

function ensurePlayback(sampleRate) {
  if (!playbackContext || playbackContext.state === "closed") {
    playbackContext = new AudioContext(sampleRate ? { sampleRate } : undefined);
    nextPlayTime = 0;
  }
  if (playbackContext.state === "suspended")
    playbackContext.resume?.().catch(() => {});
  return playbackContext;
}

function stopAudio() {
  for (const source of activeSources) {
    try {
      source.stop();
    } catch {}
    try {
      source.disconnect();
    } catch {}
  }
  activeSources.clear();
  nextPlayTime = 0;
}

function playPcm(base64, rate = 24000) {
  if (typeof base64 !== "string" || !base64) return;
  try {
    const raw = atob(base64);
    const sampleCount = Math.floor(raw.length / 2);
    if (!sampleCount) return;
    const bytes = new Uint8Array(sampleCount * 2);
    for (let i = 0; i < bytes.length; i++) bytes[i] = raw.charCodeAt(i);
    const view = new DataView(bytes.buffer);
    const floats = new Float32Array(sampleCount);
    for (let i = 0; i < sampleCount; i++)
      floats[i] = view.getInt16(i * 2, true) / 32768;
    const ctx = ensurePlayback(rate);
    const buffer = ctx.createBuffer(1, sampleCount, rate);
    buffer.copyToChannel(floats, 0);
    const source = ctx.createBufferSource();
    source.buffer = buffer;
    source.connect(ctx.destination);
    const start = Math.max(ctx.currentTime + 0.01, nextPlayTime);
    nextPlayTime = start + buffer.duration;
    activeSources.add(source);
    source.onended = () => {
      activeSources.delete(source);
      source.disconnect();
    };
    source.start(start);
  } catch (e) {
    console.warn("[bar] playPcm failed:", e?.message || e);
  }
}

async function playAudioBytes(base64) {
  if (typeof base64 !== "string" || !base64) return;
  try {
    stopAudio();
    const raw = atob(base64);
    const bytes = new Uint8Array(raw.length);
    for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
    const ctx = ensurePlayback();
    const decoded = await ctx.decodeAudioData(
      bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength),
    );
    const source = ctx.createBufferSource();
    source.buffer = decoded;
    source.connect(ctx.destination);
    activeSources.add(source);
    source.onended = () => {
      activeSources.delete(source);
      source.disconnect();
    };
    source.start();
  } catch (e) {
    console.warn("[bar] playAudioBytes failed:", e?.message || e);
  }
}

sky.on("ui", async (name, data) => {
  switch (name) {
    case "audioChunk":
      playPcm(data?.data, data?.rate);
      break;
    case "speakAudio":
      void playAudioBytes(data?.data);
      break;
    case "speakStop":
      stopAudio();
      break;
    case "telemetry":
      if (data && typeof data === "object") {
        telemetry = { ...telemetry, ...data };
        if (typeof data.privacyPaused === "boolean")
          privacyPaused = data.privacyPaused;
        refresh();
      }
      break;
    case "privacyPause":
      privacyPaused = Boolean(data);
      if (privacyPaused) {
        closeIconMenu();
        reset();
        mode = "paused";
        said = tr("Privacy pause · All sensors off");
        announce(said);
      } else {
        said = "";
        show("idle");
      }
      refresh();
      break;
    case "displayChanged":
      releaseDisplay();
      break;
    case "prefs":
      applyPrefs(data);
      break;
    case "open":
      openSettings(data);
      break;
    case "focus":
      if ($("settings").hidden) input.focus();
      break;
    case "draft":
      input.value = data;
      refresh();
      break;
    case "listen":
      if (!voice) beginVoice();
      break;
    case "review":
      // The question has its own window, right on top of the bar.
      if (data) show("waiting", tr("Waiting for you"));
      else if (mode === "waiting") show(voice ? "listening" : "working");
      break;
    case "status":
      clearTimeout(startErrorTimer);
      if (mode === "waiting" || mode === "recording") break;
      show("working", data);
      break;
    case "listening":
      if (voice) show("listening");
      break;
    case "answering": {
      clearTimeout(startErrorTimer);
      // A reply that is still being written.
      mode = "working";
      said = tr("Answering");
      showReply(data);
      break;
    }
    case "partial":
      if (mode === "listening") {
        said = data;
        refresh();
      }
      break;
    case "record":
      record(data);
      break;
    case "end":
      finish(data);
      break;
    case "busy":
      busy = data;
      if (!busy && ["working", "recording", "waiting"].includes(mode))
        show(voice ? "listening" : "idle");
      refresh();
      break;
    case "offer":
      offer(data);
      break;
    case "update":
      // Progress stays where it is. Closing it doesn't stop the download.
      if ($("sheet").dataset.kind === "update")
        $("sheet").querySelector(".prog i").style.width = data.percent + "%";
      else if (!data.percent) {
        notice({ ...data, progress: 0 });
        $("sheet").dataset.kind = "update";
      }
      break;
    case "reset":
      reset();
      break;
    case "release":
      release();
      break;
    case "cancel":
      if (recorder?.state === "recording") recorder.stop();
      break;
    case "media":
      try {
        sky.send(
          "result",
          data.id,
          await media(
            data.kind,
            data.arg,
            data.fresh,
            data.maxEdge,
            data.quality,
          ),
        );
      } catch (e) {
        sky.send("result", data.id, null, e.message);
      }
  }
});
