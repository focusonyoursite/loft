const { contextBridge, ipcRenderer: ipc } = require("electron");
contextBridge.exposeInMainWorld("sky", {
  on: (name, fn) => {
    if (["ui", "mark", "clear"].includes(name))
      ipc.on(name, (_, ...args) => fn(...args));
  },
  send: (name, ...args) => {
    if (
      [
        "resize",
        "drag",
        "stop",
        "quit",
        "hide",
        "result",
        "audio",
        "command",
        "next",
        "warm",
        "switchProfile",
        "saveMacro",
        "clearRecent",
        "setScale",
      ].includes(name)
    )
      ipc.send(name, ...args);
  },
  invoke: (name, ...args) => {
    if (
      [
        "voice",
        "settings",
        "set",
        "connect",
        "models",
        "permissions",
        "testAccess",
        "shortcut",
        "startAtLogin",
        "checkUpdates",
        "openLink",
        "openSetup",
        "profiles",
        "switchProfile",
        "suggestions",
        "hardware",
        "auditLog",
        "auditExport",
        "macro",
        "openLog",
        "elevenLabs",
        "scope",
        "control",
        "memorySync",
        "scanApps",
      ].includes(name)
    )
      return ipc.invoke(name, ...args);
  },
});
