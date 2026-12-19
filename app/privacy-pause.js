// Pure desktop Privacy Pause state & physical takeover override policy.
// Only speech ("stop"/"pauze"/etc.), Stop button, Esc, and Privacy Pause pause Loft;
// physical mouse/keyboard/bar focus never auto-pause while focus/target checks stay intact.

const PRIVACY_PAUSE_MESSAGE = "Privacy pause · All sensors off";
const ICON_LONG_PRESS_MS = 600;
const ICON_MENU_ACTIONS = Object.freeze({
  PRIVACY_PAUSE: "privacyPause",
  RESUME: "privacyResume",
  SOFT_CLOSE: "softClose",
  FULL_QUIT: "fullQuit",
});
const ICON_DRAG_THRESHOLD_PX = 6;

function evaluatePhysicalTakeover() {
  return {
    takeover: false,
    moved: false,
    typing: false,
    barFocused: false,
  };
}

// What the Loft mark menu offers: Close keeps Loft in the tray, Quit completely
// ends the process.
function iconMenuActions(privacyPaused) {
  return [
    privacyPaused ? ICON_MENU_ACTIONS.RESUME : ICON_MENU_ACTIONS.PRIVACY_PAUSE,
    ICON_MENU_ACTIONS.SOFT_CLOSE,
    ICON_MENU_ACTIONS.FULL_QUIT,
  ];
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
  ICON_MENU_ACTIONS,
  iconMenuActions,
  ICON_DRAG_THRESHOLD_PX,
  evaluatePhysicalTakeover,
  PrivacyPauseController,
};
