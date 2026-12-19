// Settings, one page at a time inside the bar. Changes apply at once. If one
// can't be saved, the control goes back and the page says why.
let page = "";
const here = () =>
  tr(
    prefs.platform === "darwin"
      ? "this Mac"
      : prefs.platform === "win32"
        ? "this PC"
        : "this computer",
  );
const set = async (name, value) =>
  applyPrefs(await sky.invoke("set", name, value));
// Run something from a page and show its problem there, not over it.
const attempt = (fn) => async (value) => {
  $("settings").querySelector(".problem")?.remove();
  try {
    await fn(value);
  } catch (error) {
    const text = tr(reason(error));
    $("settings").append(
      h(
        "p.problem",
        { role: "alert" },
        text,
        h(
          "button.link.log-link",
          { type: "button", onclick: () => sky.invoke("openLog") },
          tr("Open log"),
        ),
      ),
    );
    throw error;
  }
};
const quietly = (fn) => (value) => attempt(fn)(value).catch(() => {});
const languageName = (id) => {
  const entry = prefs.languages.find((l) => l.id === id);
  return entry?.native || entry?.label || tr("Automatic");
};
const askNames = {
  matters: "Moving, sending, buying, deleting",
  all: "Every click and keystroke",
  clicks: "Clicks and typing",
  never: "Never asks",
};
function speechSummary() {
  const mode = prefs.speechOutput || "auto";
  if (mode === "off") return tr("Off");
  if (mode === "gemini") return "Gemini Live";
  const name = prefs.elevenLabs?.voiceName;
  if (mode === "elevenlabs")
    return name ? "ElevenLabs · " + name : "ElevenLabs";
  if (
    prefs.elevenLabs?.voiceId &&
    (prefs.elevenLabs?.saved || prefs.elevenLabs?.env)
  )
    return name ? "ElevenLabs · " + name : "ElevenLabs";
  return tr("Auto");
}
let elevenLabsVoices = [];
function openSetupPage(step) {
  closeSettings();
  sky.invoke("openSetup", step).catch(fail);
}
function accessRows() {
  const { input, screen, mic } = prefs.permissions;
  const fix = (action) => () =>
    prefs.platform === "darwin" && action !== "mic"
      ? openSetupPage("access")
      : sky.invoke("permissions", action).then(watchAccess, fail);
  const rows = [];
  const add = (title, detail, state, action) => {
    const off = ["allow", "settings", "help", "restricted"].includes(state);
    rows.push({
      off,
      node: off
        ? h(
            "button.ln",
            { onclick: fix(action), disabled: state === "restricted" },
            h("span.st.no"),
            words(
              title,
              state === "restricted"
                ? tr("Turned off by whoever manages this computer")
                : detail,
            ),
            h(
              "span.r",
              null,
              h(
                "span.btn.sec.sm",
                null,
                tr(state === "help" ? "Help" : "Turn on"),
              ),
            ),
          )
        : row(title, detail, tr("On"), "ok"),
    });
  };
  if (prefs.voice) add(tr("Microphone"), tr("To hear you"), mic, "mic");
  if (prefs.platform === "win32") return rows;
  const action = prefs.platform === "linux" ? "help" : "input";
  add(
    tr("Click and type"),
    tr("Only when you ask for something"),
    input,
    action,
  );
  add(
    tr("See your screen"),
    tr("To find the right button"),
    screen,
    prefs.platform === "linux" ? "help" : "screen",
  );
  return rows;
}
// Access changes in System Settings. Notice when people come back.
async function watchAccess() {
  applyPrefs(await sky.invoke("settings"));
}
window.addEventListener("focus", () => {
  if (page === "access" || page === "main") watchAccess().catch(() => {});
});

function aiLine() {
  if (!prefs.configured) return tr("Not set up yet");
  const name = modelName(prefs.model);
  return tr(serviceName(prefs.provider)) + (name ? ", " + name : "");
}
function aiStatus() {
  const id = prefs.provider;
  if (id === "chatgpt") return tr("Signed in");
  if (["here", "ollama", "studio", "minicpm"].includes(id))
    return tr("On {computer}", { computer: here() });
  const saved = prefs.credentials[id];
  if (id === "custom") return prefs.customBaseUrl;
  return saved?.env
    ? tr("Key from {variable}", { variable: saved.env })
    : tr("Key saved on {computer}", { computer: here() });
}
// Where the sound goes. Only ChatGPT works both ways without a live
// conversation, so only there it's a choice.
function hearing() {
  const computer = { computer: here() };
  if (prefs.provider !== "chatgpt")
    return tip(
      prefs.hears === "ai"
        ? tr("{service} hears you directly while you talk.", {
            service: tr(serviceName(prefs.provider)),
          })
        : tr(
            "Speech is turned into text on {computer}. The sound is never saved or sent.",
            computer,
          ),
    );
  return (
    prefs.voice &&
    toggles(
      tr("Turn speech into text on {computer}", computer),
      tr(
        prefs.hears === "here"
          ? "The sound is never saved or sent"
          : "Off. ChatGPT hears you directly.",
      ),
      prefs.hears === "here",
      attempt((on) => set("localVoice", on)),
    )
  );
}
const connect = (connection, model) =>
  sky.invoke("connect", { connection, model }).then(applyPrefs);

// Identify the destination even when a model or permission changes the rows.
const section = (name, title, detail, props) =>
  opens(title, detail, () => go(name), { ...props, "data-page": name });

const pages = {
  main() {
    const off = accessRows().some((r) => r.off);
    const places =
      prefs.platform === "darwin" ? ["Menu bar", "Dock"] : ["Tray", "Taskbar"];
    const netLabel =
      prefs.network?.mode === "air-gapped"
        ? tr("Air-gapped")
        : prefs.network?.mode === "local-only"
          ? tr("100% Local")
          : prefs.network?.mode === "lan"
            ? tr("LAN Server")
            : tr("Google AI Ultra");
    const activeId = prefs.activeProfile?.id || "";
    const quickMode =
      activeId === "google-ultra-live"
        ? "google-ultra-live"
        : activeId === "local-private"
          ? "local-private"
          : activeId === "google-ultra-fast" || activeId === "google-ultra-auto"
            ? "google-ultra-fast"
            : "";
    const selectQuickMode = attempt(async (id) => {
      let next = await sky.invoke("switchProfile", id);
      if (id !== "local-private") {
        await set("replyLanguage", "nl");
        next = (await set("addressStyle", "direct")) || next;
      }
      applyPrefs(next);
    });
    return [
      h(
        "div.seg-stack",
        null,
        h("span.seg-label", null, tr("Speed mode")),
        segments(
          tr("Speed mode"),
          [
            ["google-ultra-live", "Live"],
            ["google-ultra-fast", tr("Fast")],
            ["local-private", tr("Local")],
          ],
          quickMode,
          selectQuickMode,
        ),
      ),
      toggles(
        tr("Auto-switch (Live ↔ Fast)"),
        tr("Stays on this device when Local is active."),
        Boolean(prefs.autoSwitch),
        attempt((on) => set("autoSwitch", on)),
      ),
      section(
        "profiles",
        tr("Profiles & AI"),
        prefs.activeProfile?.name || aiLine(),
      ),
      section("privacy", tr("Privacy & Network"), netLabel, {
        warn: prefs.network?.mode === "external",
      }),
      section(
        "macros",
        tr("Macros"),
        prefs.macroRecording ? tr("Recording") : tr("Saved workflows"),
      ),
      section("ai", tr("Your AI"), aiLine()),
      section(
        "voice",
        tr("Voice"),
        !prefs.voice
          ? tr("Off")
          : prefs.hears === "ai"
            ? tr("Heard by {service}", {
                service: tr(serviceName(prefs.provider)),
              })
            : tr("Turned into text on {computer}", { computer: here() }),
      ),
      section("ask", tr("Ask before"), tr(askNames[prefs.reviewMode])),
      section(
        "access",
        tr("Access"),
        tr(off ? "Something is off" : "Everything is on"),
        { warn: off },
      ),
      section(
        "shortcut",
        tr("Shortcut"),
        prefs.shortcutKeys.join(" ") || tr("Not set"),
        { warn: !prefs.shortcutKeys.length && !prefs.shortcutFixed },
      ),
      section(
        "bar",
        tr("Bar & Dual Mode"),
        `${Math.round((prefs.barScale ?? 1) * 100)}%` +
          (prefs.dualMode ? ` · ${tr("Dual Mode")}` : ""),
      ),
      prefs.platform !== "linux" &&
        row(
          tr("Show Loft in"),
          "",
          segments(
            tr("Show Loft in"),
            [
              ["bar", tr(places[0])],
              ["dock", tr(places[1])],
              ["both", tr("Both")],
            ],
            prefs.show,
            attempt((value) => set("show", value)),
          ),
        ),
      prefs.startAtLoginAvailable &&
        toggles(
          tr("Open at login"),
          "",
          prefs.startAtLogin,
          attempt((on) => sky.invoke("startAtLogin", on).then(applyPrefs)),
        ),
      section("audit", tr("Audit log"), tr("Local activity history")),
      section("guide", tr("Self-check & tour"), tr("Test Loft and view guide")),
      section("more", tr("More"), "", {
        value: tr("Version {version}", { version: prefs.version }),
      }),
    ];
  },
  profiles() {
    const list = Array.isArray(prefs.profiles) ? prefs.profiles : [];
    const activeId = prefs.profile || "google-ultra-auto";
    return [
      choices(
        tr("Profiles & AI"),
        list.map((p) => ({
          value: p.id,
          title: p.name,
          detail: tr(p.description),
          badge: p.id === "google-ultra-auto" ? tr("Suggested") : "",
        })),
        activeId,
        attempt((id) => sky.invoke("switchProfile", id).then(applyPrefs)),
      ),
      section("ai", tr("Model & API key"), aiLine()),
      (() => {
        const note = h(
          "div.qr-host",
          null,
          tr("Read-only local scan; saves app names to memory only."),
        );
        return h(
          "div.sync-fields",
          null,
          h(
            "div.sync-actions",
            null,
            h(
              "button.btn.sec.sm",
              {
                type: "button",
                onclick: attempt(async () => {
                  const res = await sky.invoke("scanApps", {
                    saveToMemory: true,
                  });
                  if (!res) return;
                  note.textContent = res.count
                    ? `${res.count} ${tr("apps found")}: ${res.apps.slice(0, 8).join(", ")}${res.count > 8 ? "…" : ""}`
                    : tr("No apps found.");
                }),
              },
              tr("Scan installed apps"),
            ),
          ),
          note,
        );
      })(),
    ];
  },
  privacy() {
    const locked = !!prefs.policy?.locked;
    const hw = prefs.hardware;
    const vram = prefs.hardwareInfo?.vramMB
      ? Math.round(prefs.hardwareInfo.vramMB / 1024) + " GB VRAM"
      : (prefs.hardwareInfo?.ramGB || 8) + " GB RAM";
    return [
      toggles(
        tr("Air-gapped lock"),
        locked
          ? tr("Enforced by administrator policy")
          : tr("Blocks all internet traffic and runs 100% locally"),
        !!prefs.airGapped,
        locked ? () => {} : attempt((on) => set("airGapped", on)),
      ),
      !prefs.airGapped &&
        toggles(
          tr("Allow Google AI"),
          tr("Required for Google AI Ultra profiles"),
          prefs.allowGoogle !== false,
          attempt((on) => set("allowGoogle", on)),
        ),
      !prefs.airGapped &&
        toggles(
          tr("Allow other cloud providers"),
          tr("OpenAI, OpenRouter, Vercel, DeepSeek"),
          prefs.allowCloudProviders !== false,
          attempt((on) => set("allowCloudProviders", on)),
        ),
      !prefs.airGapped &&
        toggles(
          tr("Allow local model downloads"),
          tr("Download local GGUF models when requested"),
          prefs.allowModelDownloads !== false,
          attempt((on) => set("allowModelDownloads", on)),
        ),
      !prefs.airGapped &&
        toggles(
          tr("Allow LAN servers"),
          tr("Connect to an OpenAI-compatible server on your network"),
          !!prefs.allowLanHosts,
          attempt((on) => set("allowLanHosts", on)),
        ),
      hw &&
        row(
          tr("Hardware profile"),
          hw.id + " · " + vram,
          hw.recommendedOllama || "",
        ),
    ];
  },
  macros() {
    const box = h("div", null, tip(tr("Looking…")));
    const nameInput = h("input.find", {
      placeholder: tr("New macro name (e.g. dagstart)"),
      "aria-label": tr("Macro name"),
    });
    const rec = prefs.macroRecording;
    const controls = two(
      rec
        ? btn(
            "pri",
            tr("Stop & save macro"),
            quietly(async () => {
              await sky.invoke("macro", "stop", { save: true });
              applyPrefs(await sky.invoke("settings"));
            }),
          )
        : btn(
            "pri",
            tr("Record macro"),
            quietly(async () => {
              await sky.invoke("macro", "start", {
                name: nameInput.value.trim() || "nieuwe-macro",
              });
              applyPrefs(await sky.invoke("settings"));
            }),
          ),
    );
    sky.invoke("macro", "list").then(
      (entries) => {
        if (!Array.isArray(entries) || !entries.length) {
          box.replaceChildren(
            tip(
              tr("No saved macros yet. Record one above without writing JSON."),
            ),
          );
          return;
        }
        box.replaceChildren(
          ...entries.map((entry) =>
            opens(
              entry.name,
              entry.steps.length + " " + tr("steps"),
              () => {
                closeSettings();
                sky.send("command", "run workflow " + entry.name);
              },
              { value: tr("Run") },
            ),
          ),
        );
      },
      (err) => box.replaceChildren(tip(tr(reason(err)), "warn")),
    );
    return [
      !rec && nameInput,
      rec &&
        tip(
          tr(
            "Recording macro “{name}”. Actions you run are added automatically.",
            {
              name: rec.name,
            },
          ),
        ),
      controls,
      box,
    ];
  },
  audit() {
    const list = h("div", null, tip(tr("Looking…")));
    const statusTip = tip(
      tr("Screenshots and typed secrets are never stored."),
    );
    sky.invoke("auditLog", 30).then(
      (rows) => {
        if (!Array.isArray(rows) || !rows.length) {
          list.replaceChildren(tip(tr("No recorded actions yet.")));
          return;
        }
        list.replaceChildren(
          h(
            ".cmds",
            null,
            ...rows
              .slice(0, 12)
              .map((r) =>
                h(
                  "div",
                  null,
                  h(
                    "bdi",
                    null,
                    [r.tier, r.action].filter(Boolean).join(" · "),
                  ),
                  h(
                    "span",
                    null,
                    [
                      r.networkMode,
                      r.latencyMs != null ? r.latencyMs + " ms" : "",
                    ]
                      .filter(Boolean)
                      .join(" · "),
                  ),
                ),
              ),
          ),
        );
      },
      () => list.replaceChildren(tip(tr("Couldn’t load audit log."), "warn")),
    );
    return [
      statusTip,
      two(
        btn(
          "sec",
          tr("Copy CSV"),
          quietly(async () => {
            const res = await sky.invoke("auditExport");
            if (res?.csv && navigator.clipboard?.writeText)
              await navigator.clipboard.writeText(res.csv);
            statusTip.textContent = tr("Copied {count} entries as CSV.", {
              count: res?.count || 0,
            });
            statusTip.className = "tip ok";
          }),
        ),
      ),
      list,
    ];
  },
  ai() {
    const service = serviceFor(prefs.provider);
    const chat = prefs.provider === "chatgpt";
    const list = chat
      ? chatModels.map((m) => ({ ...m, connection: "chatgpt" }))
      : (service?.models || []).filter((m) => !m.live || m.id === prefs.model);
    const current = prefs.provider + " " + prefs.model;
    const key = (m) => m.connection + " " + m.id;
    if (prefs.model && !list.some((m) => key(m) === current))
      list.push({
        connection: prefs.provider,
        id: prefs.model,
        name: modelName(prefs.model),
        detail: tr("The one you chose"),
      });
    const pair = livePair(prefs.provider);
    const live = isLive(prefs.provider);
    const name = tr(serviceName(prefs.provider));
    return [
      section(
        "switch",
        name,
        prefs.configured ? aiStatus() : tr("Not set up yet"),
        { value: tr("Switch") },
      ),
      list.length > 0 && h(".lab", null, tr("Model")),
      list.length > 0 &&
        choices(
          tr("Model"),
          list.map((m, i) => ({
            value: key(m),
            title: m.name,
            detail: tr(m.detail),
            badge: !i && list.length > 1 && !live && tr("Suggested"),
          })),
          current,
          attempt((value) => {
            const at = value.indexOf(" ");
            return connect(value.slice(0, at), value.slice(at + 1));
          }),
        ),
      (chat ||
        browsable.includes(prefs.provider) ||
        ["custom", "ollama"].includes(prefs.provider)) &&
        section("models", tr("More models"), ""),
      chat &&
        row(
          tr("Speed"),
          tr("Fast uses more of your plan"),
          segments(
            tr("Speed"),
            [
              ["", tr("Normal")],
              ["priority", tr("Fast")],
            ],
            prefs.speed === "ultrafast" ? "priority" : prefs.speed,
            attempt((value) => set("speed", value)),
          ),
        ),
      pair &&
        toggles(
          tr("Live conversation"),
          live
            ? tr("Your voice and screen go to {service} while you talk", {
                service: name,
              })
            : tr("Follows along as you talk. Costs more."),
          live,
          attempt((on) => {
            const next = on ? pair.live : pair.quiet;
            return connect(next.connection, next.id);
          }),
        ),
    ];
  },
  models() {
    const list = h("div", null, tip(tr("Looking…")));
    const find = h("input.find", {
      placeholder: tr("Search models"),
      "aria-label": tr("Search models"),
    });
    sky.invoke("models").then(
      (models) => {
        find.oninput = () => {
          const query = find.value.trim().toLowerCase();
          const shown = models
            .filter((m) => m.id.toLowerCase().includes(query))
            .slice(0, 60);
          list.replaceChildren(
            shown.length
              ? choices(
                  tr("Model"),
                  shown.map((m) => ({
                    value: m.id,
                    title: modelName(m.id),
                    detail: modelName(m.id) === m.id ? "" : m.id,
                  })),
                  prefs.model,
                  attempt(async (id) => {
                    await connect(prefs.provider, id);
                    go("ai");
                  }),
                )
              : tip(tr("Nothing found. Only models that can see are listed.")),
          );
        };
        find.oninput();
      },
      (error) => list.replaceChildren(tip(tr(reason(error)), "warn")),
    );
    return [find, list];
  },
  switch() {
    const setup = (step) => () => openSetupPage(step);
    return [
      opens(
        "Google AI Ultra",
        tr("Gemini 4 Live, Neon & Carbon with an AI Studio key"),
        setup("key"),
      ),
      opens(
        tr("On {computer}", { computer: here() }),
        tr("100% Local and private via Ollama or local model"),
        setup("local"),
      ),
      opens(
        tr("Your own server"),
        tr("On your network or online"),
        setup("server"),
      ),
      opens("ChatGPT", tr("Uses the plan you already have"), setup("chatgpt")),
      tip(tr("Your current AI stays connected until the new one works.")),
    ];
  },
  voice() {
    return [
      toggles(
        tr("Voice"),
        tr(prefs.voice ? "Say it instead of typing" : "You can still type"),
        prefs.voice,
        attempt((on) => set("voice", on)),
      ),
      section("language", tr("Language"), languageName(prefs.language)),
      h(
        "div.seg-stack",
        null,
        h("span.seg-label", null, tr("Reply language")),
        segments(
          tr("Reply language"),
          [
            ["nl", "NL"],
            ["en", "EN"],
            ["de", "DE"],
            ["fr", "FR"],
            ["auto", tr("Auto")],
          ],
          prefs.replyLanguage || "nl",
          attempt((value) => set("replyLanguage", value)),
        ),
      ),
      h(
        "div.seg-stack",
        null,
        h("span.seg-label", null, tr("Form of address")),
        segments(
          tr("Form of address"),
          [
            ["informal", tr("Casual")],
            ["formal", tr("Formal")],
            ["direct", tr("Direct")],
            ["coach", tr("Coach")],
          ],
          prefs.addressStyle || "informal",
          attempt((value) => set("addressStyle", value)),
        ),
      ),
      toggles(
        tr("Hands-free listening"),
        "",
        prefs.handsFree !== false,
        attempt((on) => set("handsFree", on)),
      ),
      (() => {
        const ms = prefs.memorySync || {};
        const mode = ms.mode || "lan";
        const invokeSync = async (action, payload) => {
          const next = await sky.invoke("memorySync", action, payload);
          if (next) prefs.memorySync = next;
          go("voice");
        };
        const modePicker = h(
          "div.seg-stack",
          null,
          h("span.seg-label", null, tr("Device sync")),
          segments(
            tr("Device sync"),
            [
              ["off", tr("Off")],
              ["lan", "Wi-Fi"],
              ["gdrive", "Drive"],
              ["webdav", "WebDAV"],
              ["file", tr("Folder")],
            ],
            mode,
            (nextMode) => invokeSync("setMode", { mode: nextMode }),
          ),
        );
        if (mode === "off") {
          return h(
            "div",
            null,
            modePicker,
            h("div.qr-host", null, tr("Memory stays on this device only.")),
          );
        }
        if (mode === "lan") {
          const statusNote = ms.pairingCode
            ? `${tr("Waiting for phone…")} ${ms.pairingCode} · ${ms.host || "127.0.0.1"}:${ms.port}`
            : ms.peerCount > 0
              ? `${tr("Connected")} · ${ms.peerCount} ${ms.peerCount === 1 ? tr("device") : tr("devices")}`
              : tr("Not paired");
          const syncRow = row(
            tr("Local Wi-Fi"),
            statusNote,
            h(
              "div.sync-actions",
              null,
              h(
                "button.btn.sec.sm",
                {
                  type: "button",
                  onclick: () => invokeSync("pair"),
                },
                ms.pairingCode ? tr("New code") : tr("Pair phone"),
              ),
              ms.peerCount > 0 &&
                h(
                  "button.btn.sec.sm",
                  {
                    type: "button",
                    onclick: () => invokeSync("unpair"),
                  },
                  tr("Unpair"),
                ),
            ),
          );
          if (!ms.pairQr?.path || !ms.pairingCode) {
            return h("div", null, modePicker, syncRow);
          }
          const svgNS = "http://www.w3.org/2000/svg";
          const svg = document.createElementNS(svgNS, "svg");
          svg.setAttribute(
            "viewBox",
            `0 0 ${ms.pairQr.size} ${ms.pairQr.size}`,
          );
          svg.setAttribute("shape-rendering", "crispEdges");
          svg.setAttribute("aria-label", tr("Scan with phone camera"));
          const pathEl = document.createElementNS(svgNS, "path");
          pathEl.setAttribute("d", ms.pairQr.path);
          pathEl.setAttribute("fill", "currentColor");
          svg.appendChild(pathEl);
          return h(
            "div",
            null,
            modePicker,
            syncRow,
            h(
              "div.qr-card",
              null,
              h("div.qr-box", null, svg),
              h(
                "div.qr-meta",
                null,
                h("span", null, tr("Scan with phone camera")),
                h("span.qr-code", null, ms.pairingCode),
                h("span.qr-host", null, `${ms.host || "127.0.0.1"}:${ms.port}`),
              ),
            ),
          );
        }
        const passInput = h("input", {
          type: "password",
          placeholder: ms.hasPassphrase
            ? tr("Passphrase saved (leave empty to keep)")
            : tr("Optional E2E passphrase (min 6 chars)"),
        });
        const syncStatus = ms.lastError
          ? ms.lastError
          : ms.lastSyncAt
            ? `${tr("Synced")} · ${new Date(ms.lastSyncAt).toLocaleTimeString()}`
            : ms.encrypted
              ? tr("Encrypted")
              : tr("Ready");
        if (mode === "file") {
          return h(
            "div",
            null,
            modePicker,
            h(
              "div.sync-fields",
              null,
              h(
                "div.qr-host",
                null,
                ms.target ||
                  ms.syncFilePath ||
                  tr("OneDrive, Dropbox, iCloud Drive or Syncthing"),
              ),
              passInput,
              h(
                "div.sync-actions",
                null,
                h(
                  "button.btn.sec.sm",
                  {
                    type: "button",
                    onclick: () => invokeSync("pickFile"),
                  },
                  tr("Choose folder"),
                ),
                h(
                  "button.btn.sec.sm",
                  {
                    type: "button",
                    onclick: async () => {
                      if (passInput.value) {
                        await sky.invoke("memorySync", "configure", {
                          passphrase: passInput.value,
                        });
                      }
                      await invokeSync("syncNow");
                    },
                  },
                  tr("Sync now"),
                ),
              ),
              h("div.qr-host", null, syncStatus),
            ),
          );
        }
        if (mode === "webdav") {
          const urlInput = h("input", {
            type: "url",
            value: ms.syncWebDavUrl || "",
            placeholder: "https://cloud.example.com/remote.php/dav/files/...",
          });
          const userInput = h("input", {
            type: "text",
            value: ms.syncWebDavUser || "",
            placeholder: tr("Username"),
          });
          const pwInput = h("input", {
            type: "password",
            placeholder: ms.syncWebDavHasPass
              ? tr("Password saved")
              : tr("Password"),
          });
          return h(
            "div",
            null,
            modePicker,
            h(
              "div.sync-fields",
              null,
              urlInput,
              userInput,
              pwInput,
              passInput,
              h(
                "div.sync-actions",
                null,
                h(
                  "button.btn.sec.sm",
                  {
                    type: "button",
                    onclick: () =>
                      invokeSync("configure", {
                        syncWebDavUrl: urlInput.value,
                        syncWebDavUser: userInput.value,
                        ...(pwInput.value
                          ? { webdavPassword: pwInput.value }
                          : {}),
                        ...(passInput.value
                          ? { passphrase: passInput.value }
                          : {}),
                      }),
                  },
                  tr("Save"),
                ),
                h(
                  "button.btn.sec.sm",
                  {
                    type: "button",
                    onclick: () => invokeSync("syncNow"),
                  },
                  tr("Sync now"),
                ),
              ),
              h("div.qr-host", null, syncStatus),
            ),
          );
        }
        const clientInput = h("input", {
          type: "text",
          value: ms.syncGdriveClientId || "",
          placeholder: "Google OAuth Client ID",
        });
        return h(
          "div",
          null,
          modePicker,
          h(
            "div.sync-fields",
            null,
            clientInput,
            passInput,
            h(
              "div.sync-actions",
              null,
              h(
                "button.btn.sec.sm",
                {
                  type: "button",
                  onclick: async () => {
                    await sky.invoke("memorySync", "configure", {
                      syncGdriveClientId: clientInput.value,
                      ...(passInput.value
                        ? { passphrase: passInput.value }
                        : {}),
                    });
                    await invokeSync("gdriveSignIn");
                  },
                },
                ms.syncGdriveSignedIn ? tr("Reconnect") : tr("Sign in"),
              ),
              ms.syncGdriveSignedIn &&
                h(
                  "button.btn.sec.sm",
                  {
                    type: "button",
                    onclick: () => invokeSync("syncNow"),
                  },
                  tr("Sync now"),
                ),
              ms.syncGdriveSignedIn &&
                h(
                  "button.btn.sec.sm",
                  {
                    type: "button",
                    onclick: () => invokeSync("gdriveSignOut"),
                  },
                  tr("Sign out"),
                ),
            ),
            h("div.qr-host", null, syncStatus),
          ),
        );
      })(),
      section("speech", tr("Spoken replies"), speechSummary()),
      prefs.voice &&
        toggles(
          tr("Start listening when Loft opens"),
          prefs.hears === "ai" &&
            tr(
              "Your voice and screen go to {service} until you stop. This can cost money.",
              { service: tr(serviceName(prefs.provider)) },
            ),
          prefs.autoListen,
          attempt((on) => set("autoListen", on)),
        ),
      hearing(),
    ];
  },
  language() {
    const find = h("input.find", {
      placeholder: tr("Search {count} languages", {
        count: prefs.languages.length,
      }),
      "aria-label": tr("Search languages"),
    });
    const list = h("div");
    const all = [
      {
        value: "auto",
        title: tr("Automatic"),
        detail: tr("Switches as you do"),
        badge: tr("Suggested"),
      },
      ...prefs.languages.map((l) => ({
        value: l.id,
        title: l.native || l.label,
        detail:
          l.whisper === false && prefs.hears === "here"
            ? tr("Typing only")
            : l.native && l.native !== l.label
              ? l.label
              : "",
      })),
    ];
    find.oninput = () => {
      const query = find.value.trim().toLowerCase();
      const shown = all.filter(
        (l) =>
          // Some have no name on this computer. A search by code finds them.
          (query || l.title !== l.value) &&
          (l.value + " " + l.title + " " + l.detail)
            .toLowerCase()
            .includes(query),
      );
      list.replaceChildren(
        shown.length
          ? choices(
              tr("Language"),
              shown,
              prefs.language,
              attempt((id) => set("language", id)),
            )
          : tip(tr("No language with that name.")),
      );
    };
    find.oninput();
    return [find, list];
  },
  speech() {
    const hasEleven =
      !!(prefs.elevenLabs?.saved || prefs.elevenLabs?.env) &&
      !!prefs.elevenLabs?.voiceId;
    return [
      choices(
        tr("Spoken replies"),
        [
          {
            value: "auto",
            title: tr("Automatic"),
            detail: tr("ElevenLabs once set up, otherwise Gemini Live"),
          },
          {
            value: "gemini",
            title: "Gemini Live",
            detail: tr("Direct live audio from Gemini Live"),
          },
          {
            value: "elevenlabs",
            title: "ElevenLabs",
            detail: tr("Uses your ElevenLabs Pro voice for every AI"),
          },
          {
            value: "off",
            title: tr("Off"),
            detail: tr("Show text replies only"),
          },
        ],
        prefs.speechOutput || "auto",
        attempt((mode) => set("speechOutput", mode)),
      ),
      section(
        "elevenlabs",
        "ElevenLabs",
        prefs.elevenLabs?.voiceName ||
          (hasEleven || prefs.elevenLabs?.saved || prefs.elevenLabs?.env
            ? tr("Connected")
            : tr("Add API key")),
      ),
      tip(tr("Spoken replies stop immediately if you speak or press Esc.")),
    ];
  },
  elevenlabs() {
    const info = prefs.elevenLabs || {};
    const hasKey = !!(info.saved || info.env);
    const keyInput = h("input.find", {
      type: "password",
      placeholder: tr("ElevenLabs API key"),
      "aria-label": tr("ElevenLabs API key"),
    });
    const statusTip = prefs.airGapped
      ? tip(tr("Air-Gapped lock blocks ElevenLabs cloud requests."), "warn")
      : info.env
        ? tip(tr("Using ELEVENLABS_API_KEY"), "ok")
        : info.saved
          ? tip(tr("Saved on this computer"), "ok")
          : tip(tr("Paste your ElevenLabs Pro API key to load your voices."));
    const voiceIdInput = h("input.find", {
      type: "text",
      value: info.voiceId || "",
      placeholder: tr("Custom Voice ID (8–64 chars)"),
      "aria-label": tr("ElevenLabs Voice ID"),
      spellcheck: "false",
    });
    const voiceIdNote = h("div.qr-host", null, "");
    const saveVoiceIdBtn = btn(
      "sec",
      tr("Save Voice ID"),
      attempt(async () => {
        const clean = voiceIdInput.value.trim();
        if (clean && !/^[a-zA-Z0-9_-]{8,64}$/.test(clean)) {
          voiceIdNote.textContent = tr(
            "Invalid Voice ID (8–64 letters, digits, - or _).",
          );
          return;
        }
        await sky.invoke("set", "elevenLabsVoiceId", clean);
        await set("elevenLabsVoiceName", clean ? clean : "");
        voiceIdNote.textContent = clean
          ? tr("ElevenLabs Voice ID saved.")
          : tr("Custom Voice ID cleared.");
      }),
    );
    const voiceSearch = h("input.find", {
      placeholder: tr("Search voices"),
      "aria-label": tr("Search voices"),
    });
    const voicesBox = h("div");
    const renderVoices = () => {
      const q = voiceSearch.value.trim().toLowerCase();
      const source = elevenLabsVoices.length
        ? elevenLabsVoices
        : info.voiceId
          ? [
              {
                id: info.voiceId,
                name: info.voiceName || info.voiceId,
                category: "",
                accent: "",
              },
            ]
          : [];
      const shown = source.filter(
        (v) =>
          !q ||
          (v.name + " " + v.category + " " + v.accent)
            .toLowerCase()
            .includes(q),
      );
      if (!shown.length) {
        voicesBox.replaceChildren(tip(tr("No voices loaded yet.")));
        return;
      }
      voicesBox.replaceChildren(
        choices(
          tr("Choose a voice"),
          shown.map((v) => ({
            value: v.id,
            title: v.name,
            detail: [v.category, v.accent].filter(Boolean).join(" · "),
          })),
          info.voiceId || "",
          attempt(async (voiceId) => {
            const picked = source.find((v) => v.id === voiceId);
            await sky.invoke("set", "elevenLabsVoiceId", voiceId);
            await set("elevenLabsVoiceName", picked ? picked.name : voiceId);
          }),
        ),
      );
    };
    voiceSearch.oninput = renderVoices;
    renderVoices();
    return [
      statusTip,
      !info.env && keyInput,
      !info.env &&
        two(
          btn(
            "pri",
            tr("Save & load voices"),
            quietly(async () => {
              const res = await sky.invoke("elevenLabs", "saveKey", {
                key: keyInput.value,
              });
              elevenLabsVoices = res?.voices || [];
              if (res?.settings) applyPrefs(res.settings);
            }),
          ),
          info.saved &&
            btn(
              "sec",
              tr("Remove"),
              quietly(async () => {
                const res = await sky.invoke("elevenLabs", "removeKey");
                elevenLabsVoices = [];
                if (res?.settings) applyPrefs(res.settings);
              }),
            ),
        ),
      h(
        "div.sync-fields",
        null,
        h("span.seg-label", null, tr("ElevenLabs Voice ID")),
        voiceIdInput,
        h("div.sync-actions", null, saveVoiceIdBtn),
        voiceIdNote,
      ),
      choices(
        "ElevenLabs",
        [
          {
            value: "eleven_v4_turbo",
            title: "Eleven v4 Turbo",
            detail: tr("Lowest latency expressive voice"),
            badge: tr("Suggested"),
          },
          {
            value: "eleven_v4",
            title: "Eleven v4",
            detail: tr("Flagship studio quality"),
          },
          {
            value: "eleven_flash_v2_5",
            title: "Flash v2.5",
            detail: tr("Fastest low-latency multilingual voice"),
          },
          {
            value: "eleven_multilingual_v2",
            title: "Multilingual v2",
            detail: tr("Richest natural expression"),
          },
        ],
        info.model || "eleven_v4_turbo",
        attempt((m) => set("elevenLabsModel", m)),
      ),
      hasKey &&
        two(
          btn(
            "sec",
            tr("Load voices"),
            quietly(async () => {
              const res = await sky.invoke("elevenLabs", "voices");
              elevenLabsVoices = res?.voices || [];
              renderVoices();
            }),
          ),
          btn(
            "pri",
            tr("Test voice"),
            quietly(() => sky.invoke("elevenLabs", "test")),
          ),
        ),
      hasKey && voiceSearch,
      hasKey && voicesBox,
    ];
  },
  ask() {
    const never = prefs.reviewMode === "never";
    const passInput = h("input.field", {
      type: "text",
      placeholder: tr("e.g. Loft confirm (optional)"),
      value: prefs.voicePassphrase || "",
      "aria-label": tr("High-risk voice passphrase"),
    });
    return [
      choices(
        tr("Ask before"),
        [
          {
            value: "matters",
            title: tr("Only when it matters"),
            detail: tr("Moving, sending, buying, deleting or recording."),
            badge: tr("Suggested"),
          },
          {
            value: "all",
            title: tr("Every click and keystroke"),
            detail: tr("Slower. You approve each step."),
          },
          {
            value: "never",
            title: tr("Never"),
            detail: tr("Loft acts without checking with you."),
          },
        ],
        prefs.reviewMode,
        attempt((mode) => set("reviewMode", mode)),
      ),
      row(
        tr("High-risk voice passphrase"),
        tr("2+ words to confirm paying, deleting or running by voice"),
        prefs.voicePassphrase ? tr("On") : tr("Off"),
      ),
      h(".stack", null, passInput),
      two(
        prefs.voicePassphrase &&
          btn(
            "sec",
            tr("Clear"),
            quietly(() => set("voicePassphrase", "")),
          ),
        btn(
          "pri",
          tr("Save"),
          quietly(() => set("voicePassphrase", passInput.value.trim())),
        ),
      ),
      tip(
        tr(
          never
            ? "A wrong click could send, buy or delete something. Stop still works at any time."
            : "Speaker audio could trigger single words, so keep high-risk confirmations at 2+ words.",
        ),
        never ? "warn" : undefined,
      ),
    ];
  },
  access() {
    const note = tip(tr("The test stays on {computer}.", { computer: here() }));
    const test = btn("sec", tr("Test everything"), async () => {
      test.disabled = true;
      test.textContent = tr("Testing…");
      try {
        prefs.permissions = await sky.invoke("testAccess");
        note.textContent = tr("Tested just now. Everything works.");
        note.className = "tip ok";
      } catch (error) {
        note.textContent = tr(reason(error));
        note.className = "tip warn";
      } finally {
        test.disabled = false;
        test.textContent = tr("Test everything");
      }
    });
    return [...accessRows().map((r) => r.node), note, two(test)];
  },
  shortcut() {
    if (prefs.shortcutFixed)
      return [
        tip(
          tr(
            "Your desktop doesn’t let apps set this. Add a shortcut in its keyboard settings that opens Loft.",
          ),
        ),
      ];
    return [
      caps(prefs.shortcutKeys),
      tip(tr("Opens and hides Loft from any app.")),
      two(btn("sec", tr("Change"), () => recordShortcut())),
    ];
  },
  bar() {
    const currentScale = Math.round((prefs.barScale ?? 1) * 100);
    return [
      row(
        tr("Bar scale"),
        tr("Drag the bottom-right corner or press Ctrl +/-"),
        segments(
          tr("Bar scale"),
          [
            [0.75, "75%"],
            [1, "100%"],
            [1.25, "125%"],
            [1.5, "150%"],
          ],
          prefs.barScale ?? 1,
          attempt((v) => set("barScale", v)),
        ),
      ),
      row(tr("Current scale"), "", currentScale + "%"),
      toggles(
        tr("Place over taskbar"),
        tr("Keep Loft on top of the taskbar and full-screen overlays"),
        prefs.allowTaskbarOverlay !== false,
        attempt((on) => set("allowTaskbarOverlay", on)),
      ),
      toggles(
        tr("Dual Mode"),
        tr("Use your mouse on another screen without pausing Loft"),
        !!prefs.dualMode,
        attempt((on) => set("dualMode", on)),
      ),
      toggles(
        tr("Show active processes"),
        tr(
          "Show status strip with model, voice, scope and step (Ctrl+Shift+P)",
        ),
        prefs.showProcessHud === true,
        attempt((on) => set("showProcessHud", on)),
      ),
    ];
  },
  more() {
    return [
      section(
        "commands",
        tr("What you can say"),
        tr("Quick commands that skip your AI"),
      ),
      section(
        "instructions",
        tr("Instructions"),
        tr("How Loft should work with you"),
      ),
      toggles(
        tr("Slower mouse"),
        tr("So you can follow along"),
        prefs.slow,
        attempt((on) => set("slow", on)),
      ),
      prefs.controlNames &&
        prefs.provider !== "minicpm" &&
        toggles(
          tr("Share button names"),
          tr("Helps your AI find things. Names can include private text."),
          prefs.shareControls,
          attempt((on) => set("shareControls", on)),
        ),
      section("updates", tr("Updates"), ""),
      opens(tr("Set up again"), "", () => openSetupPage("welcome")),
    ];
  },
  commands() {
    const own = prefs.languages.find((l) => l.id === prefs.language)?.examples;
    return [
      h(
        ".cmds",
        null,
        ...[
          ...(own && prefs.language !== "en"
            ? own.map((text) => ["“" + text + "”", ""])
            : []),
          ["“Scroll down”", "Any page"],
          ["“Open Calculator”", "Any app"],
          ["“Press Command A”", "Any keys"],
          ["“Type Hello”", "Where you’re typing"],
          ["“Show numbers”", "Then “Click 6”"],
          ["“Point to the Search button”", ""],
          ["“Take a screenshot”", "To the clipboard"],
          ["“Record 10”", "Seconds of video"],
        ].map(([say, what]) =>
          h("div", null, h("bdi", null, say), h("span", null, tr(what))),
        ),
      ),
      tip(tr("These happen right away, without your AI.")),
    ];
  },
  instructions() {
    const area = h("textarea.area", {
      "aria-label": tr("Instructions"),
      placeholder: tr("For example: use metric units, and keep emails short."),
      maxlength: 3000,
      dir: "auto",
    });
    area.value = prefs.preferences;
    return [
      area,
      tip(
        tr("Sent to {service} with your requests. Don’t put passwords here.", {
          service: tr(serviceName(prefs.provider)),
        }),
      ),
      two(
        btn(
          "pri",
          tr("Save"),
          quietly(async () => {
            await set("preferences", area.value);
            go("more");
          }),
        ),
      ),
    ];
  },
  updates() {
    return [
      row("Loft " + prefs.version, prefs.updateProgress, ""),
      prefs.packaged &&
        toggles(
          tr("Check every day"),
          "",
          prefs.automaticUpdates,
          attempt((on) => set("automaticUpdates", on)),
        ),
      two(
        btn(
          "sec",
          tr("Check now"),
          quietly(() => sky.invoke("checkUpdates")),
        ),
      ),
    ];
  },
  guide() {
    return [
      opens(
        tr("Test everything works"),
        tr("Check AI, voice, desktop & shortcut"),
        () => openSetupPage("test"),
      ),
      opens(tr("Start quick tour"), tr("4 short tips with live demo"), () =>
        openSetupPage("tour"),
      ),
      opens(tr("Practice on desktop"), tr("3 guided hands-on tasks"), () =>
        openSetupPage("practice"),
      ),
      opens(tr("Run full onboarding"), tr("Profile, API key & settings"), () =>
        openSetupPage("welcome"),
      ),
    ];
  },
};
const titles = {
  profiles: ["Profiles & AI", "main"],
  privacy: ["Privacy & Network", "main"],
  macros: ["Macros", "main"],
  audit: ["Audit log", "main"],
  guide: ["Self-check & tour", "main"],
  ai: ["Your AI", "main"],
  models: ["More models", "ai"],
  switch: ["Switch AI", "ai"],
  voice: ["Voice", "main"],
  speech: ["Spoken replies", "voice"],
  elevenlabs: ["ElevenLabs", "speech"],
  language: ["Language", "voice"],
  ask: ["Ask before", "main"],
  access: ["Access", "main"],
  shortcut: ["Shortcut", "main"],
  bar: ["Bar & Dual Mode", "main"],
  more: ["More", "main"],
  commands: ["What you can say", "more"],
  instructions: ["Instructions", "more"],
  updates: ["Updates", "more"],
};

let recording = false;
function stopRecording() {
  if (!recording) return;
  recording = false;
  window.removeEventListener("keydown", onShortcutKey, true);
}
// Electron's names for the keys. The physical key counts, so the shortcut
// stays the same on every keyboard layout.
function keyOf({ code }) {
  if (code === "Space") return "Space";
  if (/^Key[A-Z]$/.test(code)) return code.slice(3);
  if (/^Digit\d$/.test(code)) return code.slice(5);
  if (/^F\d{1,2}$/.test(code)) return code;
  return {
    ArrowUp: "Up",
    ArrowDown: "Down",
    ArrowLeft: "Left",
    ArrowRight: "Right",
    Enter: "Enter",
    Tab: "Tab",
  }[code];
}
async function onShortcutKey(event) {
  event.preventDefault();
  event.stopPropagation();
  if (event.code === "Escape") return cancelRecording();
  const key = keyOf(event);
  if (!key || event.repeat) return;
  const held = [
    event.metaKey && (prefs.platform === "darwin" ? "Command" : "Super"),
    event.ctrlKey && "Control",
    event.altKey && "Alt",
    event.shiftKey && "Shift",
  ].filter(Boolean);
  stopRecording();
  const result = await sky
    .invoke("shortcut", "change", [...held, key].join("+"))
    .catch(() => ({ error: "unsuitable" }));
  if (!result?.error) return go("shortcut");
  const owner =
    result.owner === "input"
      ? tr("switching keyboards")
      : result.owner === "system" || !result.owner
        ? ""
        : result.owner;
  draw1(
    "Shortcut",
    "shortcut",
    result.keys?.length ? caps(result.keys) : caps([]),
    tip(
      result.error === "unsuitable"
        ? tr("Hold Control, Option or Command and press another key with it.")
        : owner
          ? tr("{app} already uses this one. Pick another.", { app: owner })
          : tr("Another app already uses this one. Pick another."),
      "warn",
    ),
    two(
      btn(
        "sec",
        tr("Keep {keys}", { keys: prefs.shortcutKeys.join(" ") }),
        () => go("shortcut"),
      ),
      btn("pri", tr("Try again"), () => recordShortcut()),
    ),
  );
}
function cancelRecording() {
  stopRecording();
  sky.invoke("shortcut", "cancel");
  go("shortcut");
}
async function recordShortcut() {
  await sky.invoke("shortcut", "record");
  recording = true;
  const box = caps([], "rec");
  box.append(tr("Press the keys you want"));
  draw1(
    "Shortcut",
    "shortcut",
    box,
    tip(
      tr(
        prefs.platform === "darwin"
          ? "Use Control, Option or Command with another key."
          : "Use Ctrl or Alt with another key.",
      ),
    ),
    two(btn("sec", tr("Cancel"), cancelRecording)),
  );
  window.addEventListener("keydown", onShortcutKey, true);
}

// Draw a page under its title. The main page keeps the bar on top instead.
function draw1(title, back, ...nodes) {
  const main = !title;
  panel.classList.toggle("paged", !main);
  $("settings").replaceChildren(
    ...(main
      ? []
      : [
          h(
            ".head",
            null,
            round("", tr("Back"), "back", () => go(back)),
            h(
              "span",
              { role: "heading", "aria-level": "1", tabindex: "-1" },
              tr(title),
            ),
          ),
        ]),
    ...nodes.flat().filter(Boolean),
  );
}
const positions = new Map();
function go(next) {
  stopRecording();
  const settings = $("settings");
  const from = page;
  const [title, back] = titles[next] || [];
  if (back === from) positions.set(from, settings.scrollTop);
  page = next;
  draw1(title, back, pages[next]());
  const opener = settings.querySelector(`[data-page="${from}"]`);
  settings.scrollTop = opener ? (positions.get(next) ?? 0) : 0;
  refresh();
  if (opener) return opener.focus();
  // Start at the search field or the title, so Tab reaches the controls next.
  if (next !== "main")
    settings.querySelector("input.find, [role=heading]").focus();
}
function openSettings(next = "main") {
  if (prefs?.wayland) return;
  if (typeof closePalette === "function") closePalette();
  closeSheet();
  positions.clear();
  page = "";
  $("settings").hidden = false;
  go(Object.hasOwn(pages, next) ? next : "main");
}
function closeSettings() {
  if (recording) sky.invoke("shortcut", "cancel");
  stopRecording();
  $("settings").hidden = true;
  $("settings").replaceChildren();
  panel.classList.remove("paged");
  page = "";
  refresh();
  input.focus();
}
function settingsBack() {
  const back = titles[page]?.[1];
  if (back) go(back);
  else closeSettings();
}
// Draw the open page again when something changed, but keep the place, what
// is being typed and the focused control.
function applyPrefs(next) {
  const prevLocale = prefs?.locale;
  prefs = next;
  if (
    next.locale &&
    next.locale !== prevLocale &&
    typeof setUiLanguage === "function"
  )
    setUiLanguage(next.locale);
  input.lang = prefs.language === "auto" ? "" : prefs.language;
  refresh();
  if (
    !page ||
    recording ||
    ["instructions", "models", "language"].includes(page)
  )
    return;
  const top = $("settings").scrollTop;
  const list = () => [...$("settings").querySelectorAll("button, input")];
  const at = list().indexOf(document.activeElement);
  const [title, back] = titles[page] || [];
  draw1(title, back, pages[page]());
  $("settings").scrollTop = top;
  list()[at]?.focus({ preventScroll: true });
}

$("gear").onclick = () =>
  $("settings").hidden ? openSettings() : closeSettings();
sky
  .invoke("settings")
  .then(async (saved) => {
    setPlatform(saved.platform);
    setUiLanguage(saved.locale);
    applyPrefs(saved);
    // A login launch stays quiet: no microphone, screen or ChatGPT process
    // until the bar is opened and the person asks.
    if (!saved.wayland && !saved.startedAtLogin && saved.onboarded) {
      if (saved.autoListen && saved.voice) await beginVoice(true);
      else if (saved.provider === "chatgpt") sky.send("warm");
    }
    settled = true;
    offer();
  })
  .catch(fail);
