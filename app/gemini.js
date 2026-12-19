const WebSocket = require("ws");
const { isDeepStrictEqual } = require("node:util");
const { setTimeout: delay } = require("node:timers/promises");
const { validate, local, appNames, googleUrls } = require("./commands");
const { matchLabel, readWords } = require("./pointing");
const { isLoud } = require("./speech");
const { google, router } = require("./gemini-wire");
const { EchoGate, UtteranceDeduper, withPersona } = require("./persona");
const { liveModels } = require("./providers");
const {
  createLogger,
  sanitizeUrl,
  formatError,
  recordError,
} = require("./logger");
const {
  InstructionRevision,
  ToolIdempotencyCache,
  LatencyTracker,
  TransientEventRing,
  checkFrameAge,
  validateToolStepsStrict,
} = require("./control-plane");

const RECOVERABLE_TOOL_ERROR_RE =
  /^(?:Could not open |Waiting for a screen image|Paused · The target changed|No visible change)/i;
const FATAL_TOOL_ERROR_RE =
  /^(?:Stopped|Paused · You took control|Paused · You took over|Aborted)/i;

function isRecoverableToolError(err) {
  if (!err || err.name === "AbortError") return false;
  const msg = String(err.message || err);
  if (FATAL_TOOL_ERROR_RE.test(msg)) return false;
  return RECOVERABLE_TOOL_ERROR_RE.test(msg);
}

function shouldAutoReconnect(message, attempts, maxAttempts = 3, options = {}) {
  if (options?.privacyPaused) return false;
  if (attempts >= maxAttempts) return false;
  const msg = String(message || "");
  if (
    /api key|unauthorized|forbidden|quota|billing|stopped|you took|invalid|unsupported model|privacy\s*pause/i.test(
      msg,
    )
  )
    return false;
  return /disconnect|closed|network|timeout|socket|econn|enotfound|reset|503|502|504|temporarily/i.test(
    msg,
  );
}

const log = createLogger("gemini-live");

const jpeg = "data:image/jpeg;base64,";
const defaultFrameInterval = 1000;
const activeFrameInterval = 750;
const maxFrameInterval = 1500;
const defaultIdlePauseMs = 180000;

// Before the socket opens, a transport error says nothing about the API key.
// Match only known codes. The error text can contain a credential or URL.
function openingFailure(code) {
  switch (code) {
    case "ECONNREFUSED":
      return "The Gemini Live connection was refused. Check your network or proxy settings.";
    case "ENETUNREACH":
    case "EHOSTUNREACH":
    case "ENETDOWN":
      return "Could not reach Gemini Live. Check your network or proxy settings.";
    case "CERT_NOT_YET_VALID":
    case "CERT_HAS_EXPIRED":
    case "CERT_REVOKED":
    case "CERT_UNTRUSTED":
    case "CERT_REJECTED":
    case "CERT_SIGNATURE_FAILURE":
    case "DEPTH_ZERO_SELF_SIGNED_CERT":
    case "SELF_SIGNED_CERT_IN_CHAIN":
    case "UNABLE_TO_GET_ISSUER_CERT":
    case "UNABLE_TO_GET_ISSUER_CERT_LOCALLY":
    case "UNABLE_TO_VERIFY_LEAF_SIGNATURE":
    case "ERR_TLS_CERT_ALTNAME_INVALID":
      return "Could not verify the Gemini Live server certificate. Check your device clock or contact your network administrator.";
    default:
      return "Gemini Live connection failed. Try again.";
  }
}

// One capture at a time. Skip unchanged background frames.
// A tool result must never be paired with a frame taken before the action.
class ScreenStream {
  constructor(frame, send, error, options = {}) {
    this.frame = frame;
    this.send = send;
    this.error = error;
    this.frameInterval =
      typeof options.frameInterval === "number" && options.frameInterval > 0
        ? options.frameInterval
        : defaultFrameInterval;
    this.maxFrameInterval =
      typeof options.maxFrameInterval === "number" &&
      options.maxFrameInterval >= this.frameInterval
        ? options.maxFrameInterval
        : Math.max(this.frameInterval, maxFrameInterval);
    this.currentInterval = this.frameInterval;
    this.lastSent = -Infinity;
    this.lastCapturedAtMs = undefined;
    this.metrics = options.metrics || null;
    this.controller = new AbortController();
  }
  close() {
    clearTimeout(this.timer);
    this.controller.abort();
    this.previous = null;
    this.lastCapturedAtMs = undefined;
  }
  async update(inline = false) {
    const { signal } = this.controller;
    while (this.reading) await this.reading;
    if (signal.aborted) return;
    clearTimeout(this.timer);
    this.reading = this.capture(signal, inline);
    try {
      return await this.reading;
    } finally {
      this.reading = null;
      if (!signal.aborted && this.continuous)
        this.timer = setTimeout(
          () => this.update().catch(this.error),
          this.currentInterval,
        );
    }
  }
  async capture(signal, inline) {
    const captureStartedAt = performance.now();
    let frame = await this.frame(this.continuous);
    const captureMs = performance.now() - captureStartedAt;
    this.metrics?.record("capture", captureMs);
    // Gemini's ordered content and tool responses accept an inline image.
    // This keeps a new observation tied to the exact request that needs it.
    if (inline && !signal.aborted) {
      if (!frame?.startsWith(jpeg))
        throw Error("Missing Gemini Live screen frame.");
      this.currentInterval = this.frameInterval;
      this.previous = frame;
      this.lastCapturedAtMs = captureStartedAt;
      return frame.slice(jpeg.length);
    }
    if (signal.aborted || !frame) return;
    if (this.previous === frame) {
      this.currentInterval = Math.min(
        this.maxFrameInterval,
        Math.round(this.currentInterval * 1.25),
      );
      return;
    }
    const wait = this.lastSent + this.currentInterval - performance.now();
    if (wait > 0) {
      // A just-completed action may still have the same view. In that case
      // we already returned above, without holding up the tool response.
      await delay(Math.ceil(wait), null, { signal }).catch(() => {});
      if (signal.aborted) return;
      frame = await this.frame(this.continuous);
    }
    if (signal.aborted || !frame) return;
    if (this.previous === frame) {
      this.currentInterval = Math.min(
        this.maxFrameInterval,
        Math.round(this.currentInterval * 1.25),
      );
      return;
    }
    if (!frame.startsWith(jpeg))
      throw Error("Gemini Live needs a JPEG screen frame.");
    this.send(frame.slice(jpeg.length));
    this.lastSent = performance.now();
    this.lastCapturedAtMs = captureStartedAt;
    this.currentInterval = this.frameInterval;
    this.previous = frame;
  }
}

class Gemini {
  constructor(key, callbacks, Socket = WebSocket) {
    Object.assign(this, callbacks);
    this.Socket = Socket;
    this.direct = this.provider === "gemini";
    if (!liveModels[this.provider]?.includes(this.model))
      throw Error("Choose a Gemini Live model in Settings.");
    if (
      !key ||
      (!this.direct && !key.startsWith("sk-or-")) ||
      (this.direct && key.startsWith("sk-"))
    )
      throw Error(
        this.direct
          ? "Add a Google Gemini API key in Settings."
          : "Add an OpenRouter API key in Settings.",
      );
    this.wire = (this.direct ? google : router)(
      key,
      this.model,
      withPersona(this.preferences, this.persona),
    );
    this.rate = this.wire.rate;
    this.seen = new Set();
    this.revision = new InstructionRevision();
    this.idempotency = new ToolIdempotencyCache();
    this.metrics = new LatencyTracker();
    this.transientEvents = new TransientEventRing();
    this.recentContext = [];
    this.reconnectAttempts = 0;
    // Loft must never hear its own voice or repeat itself.
    this.echo = new EchoGate();
    this.deduper = new UtteranceDeduper();
  }
  metricsSummary() {
    return this.metrics.summary();
  }
  rememberContext(role, text) {
    const clean = String(text || "")
      .replace(/\s+/g, " ")
      .trim()
      .slice(0, 180);
    if (!clean) return;
    this.recentContext.push({ role, text: clean });
    if (this.recentContext.length > 6) this.recentContext.shift();
  }
  contextSummary() {
    if (!this.recentContext.length) return "";
    return this.recentContext
      .map((item) => `${item.role}: ${item.text}`)
      .join(" | ");
  }
  async voiceReady() {
    await this.connect();
  }
  connect() {
    if (this.closed) return Promise.resolve();
    return (this.connection ??= this.open());
  }
  open(retry = true) {
    return new Promise((resolve, reject) => {
      const { url, headers } = this.wire;
      log.info("Opening WebSocket session", {
        model: this.model,
        direct: Boolean(this.direct),
        url: sanitizeUrl(url),
        retry,
      });
      const ws = (this.ws = new this.Socket(url, {
        headers,
        perMessageDeflate: false,
        handshakeTimeout: 10000,
      }));
      const current = () => !this.closed && ws === this.ws;
      const fail = (message) => {
        if (!current()) return;
        log.error("Gemini Live session error", { model: this.model, message });
        if (this.ready) this.fail(message);
        else {
          reject(Error(message));
          this.disconnect();
        }
      };
      const setup = () => this.send(this.wire.setup(this.handle));
      this.finishConnect = resolve;
      this.timeout = setTimeout(
        () => fail("Gemini Live connection timed out."),
        15000,
      );
      const retryHandshake = () => {
        log.warn("Retrying Gemini Live handshake", { model: this.model });
        // No session was established, so no input or action is replayed.
        this.finishConnect = null;
        this.disconnect({ keepDeadline: true });
        const retrying = delay(400).then(() =>
          this.closed || this.connection !== retrying
            ? undefined
            : this.open(false),
        );
        this.connection = retrying;
        resolve(retrying);
      };
      let opened = false;
      ws.on("open", () => {
        opened = true;
        log.debug("WebSocket opened", { model: this.model });
        if (current() && this.direct) setup();
      });
      ws.on("error", (error) => {
        if (!current()) return;
        log.warn("WebSocket transport error", {
          model: this.model,
          opened,
          error: formatError(error),
        });
        // The socket URL may contain a key. Never display the raw error.
        // ws emits a code-less handshake timeout before the setup timer fires.
        if (
          !opened &&
          (error?.code === "ETIMEDOUT" ||
            error?.message === "Opening handshake has timed out")
        )
          return fail("Gemini Live connection timed out.");
        switch (error?.code) {
          case "ECONNRESET":
            if (retry && !opened) return retryHandshake();
            return fail(
              "Gemini Live connection was reset. Check your network and try again.",
            );
          case "ENOTFOUND":
          case "EAI_AGAIN":
            return fail(
              "Could not resolve the Gemini Live server. Check your network and DNS.",
            );
          default:
            if (!opened) {
              const message = openingFailure(error?.code);
              return fail(this.tr?.(message) ?? message);
            }
            fail(
              "Gemini Live connection failed. Check your network and API key.",
            );
        }
      });
      ws.on("unexpected-response", (_, res) => {
        res.resume();
        if (!current()) return;
        log.warn("WebSocket unexpected HTTP response", {
          model: this.model,
          statusCode: res.statusCode,
        });
        if (retry && res.statusCode === 503) return retryHandshake();
        fail(
          {
            401: "Check your Gemini Live provider key.",
            402: "OpenRouter needs more credits.",
            403: "Check your API key and access to this Live model.",
            429: "Gemini Live rate limit reached. Try again shortly.",
            503: "Gemini Live is temporarily unavailable. Try again shortly.",
          }[res.statusCode] ||
            "Gemini Live refused the connection (" + res.statusCode + ").",
        );
      });
      ws.on("close", (code, reason) => {
        log.info("WebSocket closed", {
          model: this.model,
          code,
          reason: reason ? String(reason) : "",
        });
        fail(
          code === 1008 || code === 1007
            ? "Check your API key and access to " + this.model + "."
            : "Gemini Live disconnected. Start again to reconnect.",
        );
      });
      ws.on("message", (data) => {
        if (!current()) return;
        let event;
        try {
          event = this.wire.read(JSON.parse(data));
        } catch {
          return fail("Invalid Gemini Live message.");
        }
        if (event.error) {
          log.warn("Gemini Live event error", {
            model: this.model,
            eventError: event.error,
          });
          return fail(
            "Gemini Live request failed. Check model access and quota.",
          );
        }
        if (event.setup) return setup();
        if (event.ready && !this.ready) {
          clearTimeout(this.timeout);
          this.ready = true;
          this.finishConnect = null;
          log.info("Gemini Live setup complete", { model: this.model });
          this.screen = new ScreenStream(
            this.frame,
            (data) => this.send(this.wire.image(data)),
            (e) => fail(e.message),
            {
              frameInterval: this.frameInterval,
              maxFrameInterval: this.maxFrameInterval,
              metrics: this.metrics,
            },
          );
          if (this.streaming) this.startVideo();
          resolve();
          return;
        }
        if (this.ready) this.receive(event).catch((e) => fail(e.message));
      });
    });
  }
  send(message) {
    if (this.ws?.readyState === 1) this.ws.send(JSON.stringify(message));
  }
  touchIdle() {
    clearTimeout(this.idleTimer);
    this.idleTimer = null;
    if (this.closed || !this.streaming) return;
    const ms =
      typeof this.idlePauseMs === "number"
        ? this.idlePauseMs
        : this.idlePauseMs === false
          ? 0
          : defaultIdlePauseMs;
    if (ms > 0) {
      this.idleTimer = setTimeout(() => this.pauseIdle(), ms);
      this.idleTimer.unref?.();
    }
  }
  pauseIdle() {
    this.idleTimer = null;
    if (this.closed || !this.streaming) return;
    if (this.turn || this.speaking) {
      this.touchIdle();
      return;
    }
    this.streaming = false;
    if (this.screen) {
      this.screen.continuous = false;
      clearTimeout(this.screen.timer);
      this.screen.timer = null;
    }
    this.onIdle?.();
  }
  startVideo() {
    const screen = this.screen;
    screen.continuous = true;
    this.touchIdle();
    screen.update().catch((e) => {
      if (screen === this.screen) this.fail(e.message);
    });
  }
  audio(bytes) {
    if (this.closed || !this.ready) return;
    const data = Buffer.from(bytes);
    if (data.length !== this.rate / 25) return;
    // Skip the speaker's echo: while Loft speaks, and for 350 ms after.
    if (this.echo.shouldDropMic()) return;
    if (!this.streaming) {
      this.streaming = true;
      this.startVideo();
    } else {
      this.touchIdle();
    }
    // Bound the backlog on a slow uplink. Acting on seconds-old input is unsafe.
    if (this.ws.bufferedAmount > 1024 * 1024)
      return this.fail("Gemini Live upload stalled. Check your connection.");
    this.send(this.wire.audio(data.toString("base64")));
    // OpenRouter can deliver speech_stopped without a speech_started event.
    // Cancel a running batch locally while the provider detects the new turn.
    if (!this.direct && this.turn) {
      this.loud = isLoud(data) ? this.loud + 1 : 0;
      if (this.loud >= 4) this.barge();
    }
  }
  begin() {
    this.turn?.controller.abort();
    const planRevision = this.revision.bump();
    const turn = (this.turn = {
      rounds: 0,
      reply: "",
      revision: planRevision,
      startedAtMs: performance.now(),
      controller: new AbortController(),
    });
    this.loud = 0;
    this.touchIdle();
    this.arm();
    this.prepare?.();
    this.status("Thinking…");
    this.deadline(turn);
    return turn;
  }
  // Count only pauses after delivered characters. Reserving time for the
  // whole string would also extend approval waits and stalled actions.
  typingPause(ms) {
    if (this.turn?.pending) this.turn.pacing += ms;
  }
  deadline(turn) {
    clearTimeout(this.timer);
    turn.pacing = 0;
    const expire = () => {
      if (this.turn !== turn) return;
      if (turn.pacing) {
        this.timer = setTimeout(expire, turn.pacing);
        turn.pacing = 0;
        return;
      }
      this.fail("Gemini Live timed out. Start again to retry.");
    };
    this.timer = setTimeout(expire, 30000);
  }
  async ask(text) {
    if (this.closed) return;
    const turn = this.begin();
    turn.preparing = true;
    await this.connect();
    if (this.turn !== turn) return;
    const data = await this.screen.update(this.direct);
    if (this.turn !== turn) return;
    if (!this.screen.previous?.startsWith(jpeg))
      throw Error("Gemini Live needs a JPEG screen frame.");
    this.expect(turn, text);
    const hint = this.observe && (await this.observe(this.screen.previous));
    if (this.turn !== turn) return;
    turn.observed = true;
    turn.preparing = false;
    for (const message of this.wire.text(
      hint ? hint + "\n" + text : text,
      data,
    ))
      this.send(message);
  }
  // Only constrain the next tool call. A transcript never triggers input by itself.
  expect(turn, raw) {
    if (turn.rounds || typeof raw !== "string") return;
    const text = raw
      .trim()
      .replace(/[.!?]+$/, "")
      .trim();
    const step = local(text, this.language);
    turn.builtin =
      step?.action === "scroll" || /^press space$/i.test(text) ? step : null;
    turn.target = /^(?:point (?:at|to)|highlight) (?:the )?(.{1,120})$/i.exec(
      text,
    )?.[1];
    if (turn.target && this.screen?.previous) {
      turn.reading = this.findLabel(
        this.screen.previous,
        turn.target,
        turn.controller.signal,
        turn,
      );
    }
  }
  // Transcript fragments refine the target on one frame. Read its words once
  // per turn, so the cache ends with the turn.
  findLabel(frame, text, signal, turn = {}) {
    if (turn.ocr?.frame !== frame)
      turn.ocr = { frame, words: this.readWords(frame, signal) };
    return turn.ocr.words.then(
      (r) => r && matchLabel(r.words, text, r.width, r.height),
    );
  }
  readWords(frame, signal) {
    return readWords(frame, signal);
  }
  async receive(e) {
    if (e.resume) this.handle = e.resume.resumable ? e.resume.newHandle : null;
    if (e.renew) {
      this.renew = true;
      return this.renewIfIdle();
    }
    if (e.cost != null) this.cost?.(e.cost);
    if (e.started || e.spoken || e.delta || e.calls?.length) this.touchIdle();
    if (e.started) this.speaking = true;
    if (
      e.started ||
      e.interrupted ||
      e.cancelled?.some((id) => this.turn?.pending?.has(id))
    ) {
      this.barge();
      return;
    }
    if (e.spoken && this.streaming) {
      this.speaking = false;
      if (!this.turn) this.begin();
    }
    const turn = this.turn;
    // Never let a frame, a greeting or a late response initiate desktop input.
    if (!turn || turn.preparing) return;
    if (e.transcript && this.streaming) {
      // Google streams input transcription in fragments; OpenRouter sends it whole.
      turn.heard = this.direct
        ? (turn.heard || "") + e.transcript
        : e.transcript;
      this.expect(turn, turn.heard);
      this.rememberContext("user", turn.heard);
    }
    if (e.audio?.length) {
      this.touchIdle();
      this.echo.setSpeaking(true);
      for (const chunk of e.audio) this.audioOut?.(chunk, 24000);
    }
    if (e.delta) {
      turn.reply = this.deduper.collapse(turn.reply + e.delta);
      this.rememberContext("assistant", turn.reply);
      this.status(turn.reply);
      // Audio playback can outlast the transcript by more than a second.
      if (!turn.previewed && !turn.rounds && turn.reply.trim()) {
        turn.previewed = true;
        this.preview?.(turn.reply);
      }
      this.deadline(turn);
    }
    if (e.calls?.length) return this.execute(turn, e.calls);
    if (e.done) {
      // Native NON_BLOCKING tools close the originating model turn before
      // generating a follow-up. The router folds the calls into response.done.
      if (turn.toolTurn) {
        turn.toolTurn = false;
        return;
      }
      if (turn.pending) return;
      turn.controller.abort();
      this.turn = null;
      clearTimeout(this.timer);
      this.echo.setSpeaking(false);
      this.done(turn.reply.trim() || "Done");
      this.renewIfIdle();
    }
  }
  renewIfIdle() {
    if (!this.renew || this.turn || this.speaking || this.closed) return;
    this.renew = false;
    this.disconnect();
    this.connect().catch((err) => this.fail(err.message));
  }
  async execute(turn, calls) {
    if (calls.every((c) => this.seen.has(c.id))) {
      this.metrics.recordIdempotencyHit();
      return;
    }
    const single = !!(turn.builtin || turn.target);
    if (single && turn.pending) return;
    if (turn.pending || turn.rounds + calls.length > 20)
      throw Error("Paused. Ask to continue.");
    const ids = new Set();
    for (const c of calls) {
      if (
        c.name !== "desktop" ||
        typeof c.id !== "string" ||
        !c.id ||
        ids.has(c.id) ||
        this.seen.has(c.id)
      )
        throw Error("Invalid Gemini Live tool call.");
      ids.add(c.id);
    }
    if (!this.screen.previous)
      throw Error("Waiting for a screen image. Retry your request.");
    let batches;
    try {
      batches = calls.map((c) => validate(c.args?.steps));
    } catch (e) {
      log.warn("Gemini Live tool call rejected", {
        model: this.model,
        reason: e.message,
        calls: calls.map((c) => ({
          id: c.id,
          name: c.name,
          steps: Array.isArray(c.args?.steps)
            ? c.args.steps.map((s) => ({
                action: s?.action,
                ...(s?.action === "open" ||
                s?.action === "open_url" ||
                s?.action === "press"
                  ? { text: String(s?.text || "").slice(0, 60) }
                  : {}),
              }))
            : null,
        })),
      });
      if (
        !single &&
        calls.length === 1 &&
        !turn.rejected &&
        ["Unsupported app", "Unsupported URL", "Unsupported shortcut"].includes(
          e.message,
        ) &&
        this.screen.previous.startsWith(jpeg)
      ) {
        turn.rejected = true;
        turn.toolTurn = this.direct;
        this.seen.add(calls[0].id);
        turn.rounds += 1;
        turn.pending = null;
        this.deadline(turn);
        const data = this.screen.previous.slice(jpeg.length);
        const output =
          e.message === "Unsupported shortcut"
            ? "Loft rejected that shortcut before running it. Nothing changed on screen. Use a valid modifier+key chord (for example ctrl+l, ctrl+t, alt+tab, enter, escape) or click the element directly."
            : "Loft rejected that step before running it: " +
              e.message +
              ". Nothing changed on screen. Allowed apps for open: " +
              appNames.join(", ") +
              ". Allowed Google services for open_url: " +
              Object.keys(googleUrls).join(", ") +
              ". For any other app or website, use OS search or the browser, or explain that it is unavailable.";
        for (const message of this.wire.results(
          [{ id: calls[0].id, name: "desktop", response: { output } }],
          data,
        ))
          this.send(message);
        return;
      }
      throw e;
    }
    if (single) {
      const first = batches[0][0];
      if (turn.builtin) {
        if (first.action !== turn.builtin.action)
          throw Error("Action did not match the spoken command.");
        batches[0] = validate([turn.builtin]);
      } else if (!["label", "box"].includes(first.action)) {
        throw Error("A pointing request can only draw a marker.");
      } else batches[0] = [first];
    }
    // Live providers can retry an action with a new call ID before the
    // updated screen arrives. Don't apply an identical input twice.
    const repeat =
      batches.flat().some((s) => s.action !== "wait") &&
      isDeepStrictEqual(turn.previous, batches);
    if (repeat && turn.skipped) {
      this.turn = null;
      clearTimeout(this.timer);
      this.done("Paused a repeated action. Ask to continue.");
      this.renewIfIdle();
      return;
    }
    turn.previous = batches;
    turn.skipped = repeat;
    turn.pending = ids;
    turn.toolTurn = this.direct;
    turn.rounds += calls.length;
    for (const id of ids) this.seen.add(id);
    const results = [];
    try {
      // Live audio has no initial text turn. Keep the first lookup local.
      if (!turn.observed && this.observe) {
        await this.observe(this.screen.previous, false);
        if (this.turn !== turn) return;
        turn.observed = true;
      }
      for (const [i, steps] of batches.entries()) {
        const skip = repeat || (i > 0 && single);
        let input = steps;
        if (!skip && turn.target && turn.reading) {
          const point = await turn.reading;
          if (this.turn !== turn) return;
          if (point)
            input = validate([
              { action: "label", text: turn.target, ...point },
            ]);
        }
        let output = "";
        const cached = this.idempotency.get(calls[i].id);
        const staleCheck =
          !skip && !cached && this.screen.lastCapturedAtMs !== undefined
            ? checkFrameAge(input, this.screen.lastCapturedAtMs)
            : null;
        if (staleCheck) {
          this.metrics.record("frameAgeAtDispatch", staleCheck.frameAgeMs);
        }
        if (skip) {
          output =
            "This action already ran. The duplicate was skipped. Stop and wait for a new request.";
        } else if (cached) {
          this.metrics.recordIdempotencyHit();
          output = cached.output;
        } else if (!this.revision.isCurrent(turn.revision)) {
          this.metrics.recordRevisionCancel();
          output =
            "Action cancelled before dispatch because a newer instruction arrived.";
        } else if (staleCheck && !staleCheck.fresh) {
          this.metrics.recordStaleReject();
          this.transientEvents.push(
            "stale_frame",
            `frameAge=${staleCheck.frameAgeMs}ms > ${staleCheck.limitMs}ms`,
          );
          output = `Frame too old (${staleCheck.frameAgeMs}ms > ${staleCheck.limitMs}ms). Inspect the fresh screenshot before acting.`;
        } else {
          try {
            validateToolStepsStrict(input);
            const dispatchStartedAt = performance.now();
            if (turn.startedAtMs) {
              this.metrics.record(
                "decision",
                dispatchStartedAt - turn.startedAtMs,
              );
            }
            output = await this.act(input);
            this.metrics.record(
              "dispatch",
              performance.now() - dispatchStartedAt,
            );
            this.idempotency.set(calls[i].id, output || "Executed");
          } catch (actErr) {
            if (
              turn.controller.signal.aborted ||
              this.turn !== turn ||
              !isRecoverableToolError(actErr)
            )
              throw actErr;
            const msg = String(actErr?.message || actErr);
            this.transientEvents.push("tool_error", msg);
            recordError("gemini-live", "recoverable_tool_error", actErr, {
              model: this.model,
              callId: calls[i].id,
              rounds: turn.rounds,
              context: this.contextSummary(),
            });
            output =
              "Action stopped before completing: " +
              msg +
              ". Do NOT automatically repeat the same click or typing. Inspect the fresh screenshot and briefly respond or ask the user.";
          }
        }
        if (this.turn !== turn) return;
        this.rememberContext("tool", output || "Executed");
        results.push({
          id: calls[i].id,
          name: "desktop",
          response: { output: output || "Executed" },
        });
      }
      // The app already knows when an exact one-step request is complete.
      // Acknowledge it without asking the model to act or narrate again.
      if (single) {
        for (const message of this.wire.results(results, null, true))
          this.send(message);
        this.turn = null;
        turn.controller.abort();
        clearTimeout(this.timer);
        this.done(turn.target ? "Marked · " + turn.target : "Done");
        this.renewIfIdle();
        return;
      }
      this.arm();
      const data = await this.screen.update(this.direct);
      if (this.turn !== turn) return;
      const hint = this.observe && (await this.observe(this.screen.previous));
      if (this.turn !== turn) return;
      if (hint) results.at(-1).response.output += "\n" + hint;
      turn.pending = null;
      this.deadline(turn);
      for (const message of this.wire.results(results, data))
        this.send(message);
    } catch (e) {
      if (this.turn === turn) throw e;
    }
  }
  barge() {
    this.echo.markSpeechEnded();
    this.audioStop?.();
    if (!this.turn) return;
    this.turn.controller.abort();
    this.turn = null;
    clearTimeout(this.timer);
    this.cancel();
    this.done("Listening…");
  }
  interrupt() {
    this.echo.reset();
    this.audioStop?.();
    this.turn?.controller.abort();
    this.cancel();
    if (this.turn || this.speaking) {
      this.turn = null;
      this.speaking = false;
      this.handle = null;
      this.disconnect();
      if (this.streaming) this.connect().catch((e) => this.fail(e.message));
    }
  }
  disconnect({ keepDeadline = false } = {}) {
    clearTimeout(this.timeout);
    clearTimeout(this.idleTimer);
    this.idleTimer = null;
    if (!keepDeadline) clearTimeout(this.timer);
    this.screen?.close();
    this.screen = null;
    this.ready = false;
    this.connection = null;
    const ws = this.ws;
    this.ws = null;
    ws?.close();
    this.finishConnect?.();
    this.finishConnect = null;
  }
  close() {
    this.echo.reset();
    this.audioStop?.();
    this.turn?.controller.abort();
    this.closed = true;
    this.turn = null;
    this.disconnect();
    this.handle = null;
  }
  fail(message) {
    if (this.closed) return;
    recordError("gemini-live", "session_error", Error(String(message || "")), {
      model: this.model,
      reconnectAttempts: this.reconnectAttempts,
      context: this.contextSummary(),
    });
    const allowReconnect =
      typeof this.canReconnect === "function" ? this.canReconnect() : true;
    if (
      allowReconnect &&
      this.streaming &&
      this.ready &&
      shouldAutoReconnect(message, this.reconnectAttempts, 3, {
        privacyPaused: !allowReconnect,
      })
    ) {
      const attempt = ++this.reconnectAttempts;
      const backoffMs = [600, 1500, 3000][attempt - 1] || 3000;
      log.warn("Auto-reconnecting Gemini Live session", {
        model: this.model,
        attempt,
        backoffMs,
      });
      this.status?.("Reconnecting…");
      this.disconnect();
      setTimeout(() => {
        if (this.closed) return;
        if (typeof this.canReconnect === "function" && !this.canReconnect())
          return;
        this.connect()
          .then(() => {
            this.reconnectAttempts = 0;
            this.status?.("Listening…");
          })
          .catch((err) => this.fail(err.message));
      }, backoffMs);
      return;
    }
    this.close();
    this.error(message);
  }
}
module.exports = {
  Gemini,
  ScreenStream,
  activeFrameInterval,
  defaultFrameInterval,
  maxFrameInterval,
  defaultIdlePauseMs,
  isRecoverableToolError,
  shouldAutoReconnect,
};
