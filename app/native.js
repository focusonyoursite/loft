// Bind once. No shell or helper process on the input path.
const ffi = require("koffi");
const {
  windowsTyping,
  waitForApprovalRelease,
  waitForEnterRelease,
} = require("./input-guard");
const { normalizeShortcut } = require("./commands");
const mac = process.platform === "darwin";
const keys = {
  enter: [36, 13],
  tab: [48, 9],
  space: [49, 32],
  escape: [53, 27],
  backspace: [51, 8],
  delete: [117, 46],
  left: [123, 37],
  right: [124, 39],
  down: [125, 40],
  up: [126, 38],
  home: [115, 36],
  end: [119, 35],
  pageup: [116, 33],
  pagedown: [121, 34],
  primary: [55, 17],
  ctrl: [59, 17],
  shift: [56, 16],
  alt: [58, 18],
  meta: [55, 91],
  "-": [27, 189],
  "=": [24, 187],
  ",": [43, 188],
  ".": [47, 190],
  "/": [44, 191],
  "[": [33, 219],
  "]": [30, 221],
};
[
  0, 11, 8, 2, 14, 3, 5, 4, 34, 38, 40, 37, 46, 45, 31, 35, 12, 15, 1, 17, 32,
  9, 13, 7, 16, 6,
].forEach((code, i) => (keys[String.fromCharCode(97 + i)] = [code, 65 + i]));
[29, 18, 19, 20, 21, 23, 22, 26, 28, 25].forEach(
  (code, i) => (keys[i] = [code, 48 + i]),
);

function quartz() {
  const lib = ffi.load(
    "/System/Library/Frameworks/ApplicationServices.framework/ApplicationServices",
  );
  const point = ffi.struct("SkyPoint", { x: "double", y: "double" });
  const mouse = lib.func("CGEventCreateMouseEvent", "void *", [
    "void *",
    "int",
    point,
    "int",
  ]);
  const wheel = lib.func(
    "void *CGEventCreateScrollWheelEvent(void *, int, uint32_t, ...)",
  );
  const keyboard = lib.func(
    "void *CGEventCreateKeyboardEvent(void *, uint16_t, bool)",
  );
  const unicode = lib.func(
    "void CGEventKeyboardSetUnicodeString(void *, unsigned long, const void *)",
  );
  const flags = lib.func("void CGEventSetFlags(void *, uint64_t)");
  const field = lib.func(
    "void CGEventSetIntegerValueField(void *, int, int64_t)",
  );
  const post = lib.func("void CGEventPost(int, void *)");
  const release = lib.func("void CFRelease(void *)");
  const idle = lib.func(
    "double CGEventSourceSecondsSinceLastEventType(int, uint32_t)",
  );
  const emit = (e) => {
    post(0, e);
    release(e);
  };
  return {
    typing: () => idle(1, 10) < 0.032,
    move: (p) => emit(mouse(null, 5, p, 0)),
    click(p, button, count) {
      const right = button === "right";
      for (let i = 1; i <= count; i++)
        for (const type of right ? [3, 4] : [1, 2]) {
          const e = mouse(null, type, p, +right);
          field(e, 1, i);
          emit(e);
        }
    },
    scroll: (dy) => emit(wheel(null, 0, 1, "int", -dy)),
    key(code, down, mask) {
      const e = keyboard(null, code, down);
      flags(e, mask);
      emit(e);
    },
    type(value) {
      for (const chunk of value.match(/.{1,12}/gsu) || []) {
        for (const down of [true, false]) {
          const e = keyboard(null, 0, down);
          flags(e, 0);
          unicode(e, chunk.length, Buffer.from(chunk, "utf16le"));
          emit(e);
        }
      }
    },
  };
}
function windows() {
  const lib = ffi.load("user32.dll");
  const kernel = ffi.load("kernel32.dll");
  const move = lib.func("int SetCursorPos(int, int)");
  const getCursor = lib.func("int GetCursorPos(void *)");
  const mouse = lib.func(
    "void mouse_event(uint32_t, uint32_t, uint32_t, uint32_t, uintptr_t)",
  );
  const send = lib.func("uint32_t SendInput(uint32_t, const void *, int)");
  const active = lib.func("void *GetForegroundWindow()");
  const focus = lib.func("int SetForegroundWindow(void *)");
  const getTopWindow = lib.func("void *GetTopWindow(void *)");
  const getWindow = lib.func("void *GetWindow(void *, uint32_t)");
  const isWindow = lib.func("int IsWindow(void *)");
  const isVisible = lib.func("int IsWindowVisible(void *)");
  const isIconic = lib.func("int IsIconic(void *)");
  const getRect = lib.func("int GetWindowRect(void *, void *)");
  const getText = lib.func("int GetWindowTextW(void *, void *, int)");
  const getThreadPid = lib.func(
    "uint32_t GetWindowThreadProcessId(void *, _Out_ uint32_t *)",
  );
  const openProc = kernel.func("void *OpenProcess(uint32_t, int, uint32_t)");
  const closeProc = kernel.func("int CloseHandle(void *)");
  const queryImage = kernel.func(
    "int QueryFullProcessImageNameW(void *, uint32_t, void *, _Inout_ uint32_t *)",
  );
  const held = lib.func("int16_t GetAsyncKeyState(int)");
  const device = lib.func(
    "int EnumDisplayDevicesW(const void *, uint32_t, void *, uint32_t)",
  );
  const hwndMap = new Map();
  const trackHwnd = (ptr) => {
    if (!ptr) return "";
    const addr = ffi.address(ptr);
    if (!addr) return "";
    const id = String(addr);
    hwndMap.set(id, ptr);
    if (hwndMap.size > 128) {
      const oldest = hwndMap.keys().next().value;
      if (oldest && oldest !== id) hwndMap.delete(oldest);
    }
    return id;
  };
  const resolveHwnd = (ref) => {
    if (!ref) return null;
    if (typeof ref === "string" || typeof ref === "number")
      return hwndMap.get(String(ref)) || null;
    return ref;
  };
  const processNameOf = (pid) => {
    if (!pid) return "";
    const proc = openProc(0x1000, 0, pid);
    if (!proc) return "";
    try {
      const pathBuf = Buffer.alloc(1024);
      const size = [512];
      if (!queryImage(proc, 0, pathBuf, size) || !size[0]) return "";
      const file = pathBuf
        .toString("utf16le", 0, size[0] * 2)
        .split("\\")
        .at(-1);
      return file ? file.replace(/\.exe$/i, "") : "";
    } finally {
      closeProc(proc);
    }
  };
  const windowInfo = (ref) => {
    const ptr = resolveHwnd(ref);
    if (!ptr || !isWindow(ptr)) return null;
    const id = trackHwnd(ptr);
    const pidOut = [0];
    getThreadPid(ptr, pidOut);
    const pid = pidOut[0] || 0;
    const titleBuf = Buffer.alloc(512);
    const chars = getText(ptr, titleBuf, 256);
    const title = chars > 0 ? titleBuf.toString("utf16le", 0, chars * 2) : "";
    const rectBuf = Buffer.alloc(16);
    let rect = null;
    if (getRect(ptr, rectBuf)) {
      const left = rectBuf.readInt32LE(0);
      const top = rectBuf.readInt32LE(4);
      const right = rectBuf.readInt32LE(8);
      const bottom = rectBuf.readInt32LE(12);
      if (right > left && bottom > top) {
        rect = {
          x: left,
          y: top,
          width: right - left,
          height: bottom - top,
        };
      }
    }
    return {
      hwnd: id,
      pid,
      processName: processNameOf(pid),
      title,
      rect,
      visible: Boolean(isVisible(ptr)),
      minimized: Boolean(isIconic(ptr)),
      valid: true,
    };
  };
  // Page Up through the arrows and Delete share scan codes with the keypad.
  // Without the extended flag, Num Lock makes Windows release Shift around them.
  const extended = new Set([33, 34, 35, 36, 37, 38, 39, 40, 46]);
  function key(code, down, unicode = false) {
    const b = Buffer.alloc(40);
    b.writeUInt32LE(1);
    b.writeUInt16LE(code, unicode ? 10 : 8);
    b.writeUInt32LE(
      (unicode ? 4 : extended.has(code) ? 1 : 0) | (down ? 0 : 2),
      12,
    );
    if (!send(1, b, 40)) throw Error("Windows blocked input to this window.");
  }
  return {
    active,
    hwndToken: (ptr) => trackHwnd(ptr),
    focus: (ref) => {
      const ptr = resolveHwnd(ref);
      return ptr ? focus(ptr) : 0;
    },
    cursorPhysical: () => {
      const buf = Buffer.alloc(8);
      if (!getCursor(buf)) return null;
      return { x: buf.readInt32LE(0), y: buf.readInt32LE(4) };
    },
    windowInfo,
    activeWindowInfo: () => windowInfo(active()),
    listWindows: (selfPid = process.pid) => {
      const noise = new Set([
        "Program Manager",
        "Windows Input Experience",
        "MSCTFIME UI",
        "Default IME",
        "NVIDIA GeForce Overlay",
      ]);
      const found = [];
      let hwnd = getTopWindow(null);
      let steps = 0;
      while (hwnd && steps < 120 && found.length < 24) {
        steps++;
        const info = windowInfo(hwnd);
        if (
          info &&
          info.pid !== selfPid &&
          info.visible &&
          !info.minimized &&
          info.title.trim() &&
          !noise.has(info.title.trim()) &&
          info.rect &&
          info.rect.width >= 80 &&
          info.rect.height >= 60
        ) {
          found.push({
            hwnd: info.hwnd,
            pid: info.pid,
            processName: info.processName,
            title: info.title,
            rect: info.rect,
          });
        }
        hwnd = getWindow(hwnd, 2);
      }
      return found;
    },
    typing: () => windowsTyping(held),
    enterHeld: () => held(13) < 0,
    // The number Windows gives the main display, or null if that's unclear.
    // Chromium numbers the screens it captures in the same order.
    primaryScreen() {
      const main = [];
      for (let i = 0; i < 64; i++) {
        const info = Buffer.alloc(840); // DISPLAY_DEVICEW
        info.writeUInt32LE(info.length);
        if (!device(null, i, info, 0)) break;
        // Switched on (1) and main (4).
        if ((info.readUInt32LE(324) & 5) === 5) main.push(i);
      }
      return main.length === 1 ? main[0] : null;
    },
    waitForApprovalRelease: (options) => waitForApprovalRelease(held, options),
    waitForEnterRelease: (options) => waitForEnterRelease(held, options),
    move: (p) => {
      if (!move(p.x, p.y)) throw Error("Windows could not move the pointer.");
    },
    click(p, button, count) {
      const flag = button === "right" ? 8 : 2;
      for (let i = 0; i < count; i++) {
        mouse(flag, 0, 0, 0, 0);
        mouse(flag * 2, 0, 0, 0, 0);
      }
    },
    scroll: (dy) => mouse(2048, 0, 0, -dy >>> 0, 0),
    key: (code, down) => key(code, down),
    type(value) {
      for (let i = 0; i < value.length; i++)
        for (const down of [true, false]) key(value.charCodeAt(i), down, true);
    },
  };
}
const driver = mac ? quartz() : windows();
driver.press = (value) => {
  const chord = normalizeShortcut(value).split("+");
  const modifiers = {
    primary: 1 << 20,
    meta: 1 << 20,
    shift: 1 << 17,
    ctrl: 1 << 18,
    alt: 1 << 19,
  };
  if (
    chord.length > 5 ||
    chord.some(
      (k, i) =>
        !Object.hasOwn(keys, k) ||
        (i < chord.length - 1 && !Object.hasOwn(modifiers, k)),
    )
  )
    throw Error("Unsupported shortcut");
  let mask = 0;
  const held = [];
  try {
    for (const k of chord) {
      mask |= modifiers[k] || 0;
      driver.key(keys[k][mac ? 0 : 1], true, mask);
      held.unshift(k);
    }
  } finally {
    for (const k of held) {
      mask &= ~(modifiers[k] || 0);
      driver.key(keys[k][mac ? 0 : 1], false, mask);
    }
  }
};
module.exports = driver;
