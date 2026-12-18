function interpolate(text, values) {
  if (!values) return text;
  return text.replace(/\{(\w+)\}/g, (_, k) =>
    Object.hasOwn(values, k) ? String(values[k]) : `{${k}}`,
  );
}

async function timed(fn) {
  const start = Date.now();
  try {
    const value = await fn();
    return { ok: true, value, ms: Math.max(0, Date.now() - start) };
  } catch (error) {
    return { ok: false, error, ms: Math.max(0, Date.now() - start) };
  }
}

async function checkAiConnection(deps, tr) {
  if (!deps.configured) {
    return {
      id: "ai",
      status: "warn",
      title: tr("AI connection"),
      detail: tr("Not set up yet"),
      badge: tr("Set up"),
      ms: 0,
      action: "welcome",
    };
  }
  const result = await timed(() => deps.checkAi());
  if (result.ok) {
    const label = result.value?.label || result.value?.model || tr("Ready");
    return {
      id: "ai",
      status: "ok",
      title: tr("AI connection"),
      detail: `${label} (${result.ms} ms)`,
      badge: tr("Connected"),
      ms: result.ms,
    };
  }
  return {
    id: "ai",
    status: "warn",
    title: tr("AI connection"),
    detail: result.error?.message || tr("Could not reach AI"),
    badge: tr("Check"),
    ms: result.ms,
    action: "welcome",
  };
}

async function checkVoiceService(deps, tr) {
  if (deps.voice === false) {
    return {
      id: "voice",
      status: "muted",
      title: tr("Voice & speech"),
      detail: tr("Voice is off. Typing works everywhere."),
      badge: tr("Typing only"),
      ms: 0,
    };
  }
  if (deps.hearsDirectly) {
    return {
      id: "voice",
      status: "ok",
      title: tr("Voice & speech"),
      detail: deps.liveLabel || tr("Direct live voice"),
      badge: tr("Ready"),
      ms: 0,
    };
  }
  const result = await timed(() => deps.checkWhisper());
  if (result.ok) {
    const port = result.value?.port ? String(result.value.port) : "";
    return {
      id: "voice",
      status: "ok",
      title: tr("Voice & speech"),
      detail: port
        ? tr("Local Whisper ready · port {port}", { port })
        : tr("Local Whisper ready"),
      badge: tr("Ready"),
      ms: result.ms,
    };
  }
  return {
    id: "voice",
    status: "warn",
    title: tr("Voice & speech"),
    detail: tr("Local speech unavailable. Typing still works."),
    badge: tr("Typing only"),
    ms: result.ms,
  };
}

async function checkDesktopControl(deps, tr) {
  const result = await timed(() => deps.checkDesktop());
  if (!result.ok) {
    return {
      id: "desktop",
      status: "warn",
      title: tr("Desktop & quick commands"),
      detail: result.error?.message || tr("Desktop control needs attention"),
      badge: tr("Check"),
      ms: result.ms,
      action: "access",
    };
  }
  const data = result.value || {};
  return {
    id: "desktop",
    status: data.status || "ok",
    title: tr("Desktop & quick commands"),
    detail: data.detail || tr("Instant commands ready"),
    badge: data.badge || tr("Ready"),
    ms: result.ms,
    ...(data.action ? { action: data.action } : {}),
  };
}

function checkShortcutBinding(deps, tr) {
  const keys = Array.isArray(deps.shortcutKeys) ? deps.shortcutKeys : [];
  if (keys.length) {
    return {
      id: "shortcut",
      status: "ok",
      title: tr("Global shortcut"),
      detail: tr("Press anytime to open or hide Loft"),
      badge: keys.join(" + "),
      ms: 0,
    };
  }
  return {
    id: "shortcut",
    status: "muted",
    title: tr("Global shortcut"),
    detail: tr("Open Loft from the tray or set keys in Settings"),
    badge: tr("Tray"),
    ms: 0,
  };
}

async function runSelfTest(deps = {}) {
  const tr =
    typeof deps.tr === "function"
      ? (text, values) => deps.tr(text, values)
      : interpolate;

  const [ai, voice, desktop] = await Promise.all([
    checkAiConnection(deps, tr),
    checkVoiceService(deps, tr),
    checkDesktopControl(deps, tr),
  ]);
  const shortcut = checkShortcutBinding(deps, tr);
  const checks = [ai, voice, desktop, shortcut];
  return {
    ok: checks.every((item) => item.status !== "warn"),
    checks,
    checkedAt: Date.now(),
  };
}

module.exports = { runSelfTest };
