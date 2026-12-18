// Pure desktop Privacy Pause state & physical takeover override policy.
// Only speech ("stop"/"pauze"/etc.), Stop button, Esc, and Privacy Pause pause Loft;
// physical mouse/keyboard/bar focus never auto-pause while focus/target checks stay intact.

const PRIVACY_PAUSE_MESSAGE = "Privacy pause · All sensors off";
const ICON_LONG_PRESS_MS = 2000;
const ICON_DRAG_THRESHOLD_PX = 6;

function evaluatePhysicalTakeover() {
  return {
    takeover: false,
    moved: false,
    typing: false,
    barFocused: false,
  };
}

class PrivacyPauseController {
  constructor(hooks = {}) {
    this.paused = false;
    this.hooks = hooks;
  }

  get active() {
    return this.paused;
  }

  enter() {
    this.paused = true;
    this.hooks.onEnter?.();
    return true;
  }

  resume() {
    if (!this.paused) return false;
    this.paused = false;
    this.hooks.onResume?.();
    return true;
  }

  canRunInput() {
    return !this.paused;
  }

  canCapture() {
    return !this.paused;
  }

  canReconnectLive() {
    return !this.paused;
  }

  assertAllowed(tr = (text) => text) {
    if (this.paused) {
      throw Error(tr(PRIVACY_PAUSE_MESSAGE));
    }
  }
}

module.exports = {
  PRIVACY_PAUSE_MESSAGE,
  ICON_LONG_PRESS_MS,
  ICON_DRAG_THRESHOLD_PX,
  evaluatePhysicalTakeover,
  PrivacyPauseController,
};
