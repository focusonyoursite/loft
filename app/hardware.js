const os = require("node:os");
const childProcess = require("node:child_process");

function defaultThreads(cpuCount) {
  const count = Number.isFinite(cpuCount) && cpuCount > 0 ? cpuCount : 1;
  return Math.max(1, Math.min(8, Math.floor(count / 2) || 1));
}

// Probe local hardware capabilities without network calls or throwing when GPU
// utilities are unavailable.
function detectHardware({
  totalmem = os.totalmem,
  cpus = os.cpus,
  execFileSync = childProcess.execFileSync,
  platform = process.platform,
} = {}) {
  let totalmemBytes = 0;
  try {
    const mem = totalmem();
    if (Number.isFinite(mem) && mem > 0) totalmemBytes = mem;
  } catch {
    totalmemBytes = 0;
  }
  const ramGB = totalmemBytes ? Math.round(totalmemBytes / 2 ** 30) : 0;

  let cpuCount = 1;
  try {
    const list = cpus();
    if (Array.isArray(list) && list.length > 0) cpuCount = list.length;
  } catch {
    cpuCount = 1;
  }
  const threads = defaultThreads(cpuCount);

  let vramMB = 0;
  try {
    const out = execFileSync(
      "nvidia-smi",
      ["--query-gpu=memory.total", "--format=csv,noheader,nounits"],
      {
        timeout: 800,
        encoding: "utf8",
        windowsHide: true,
        stdio: ["ignore", "pipe", "ignore"],
      },
    );
    if (typeof out === "string") {
      const values = out
        .split(/\r?\n/)
        .map((line) => Number.parseInt(line.trim(), 10))
        .filter((n) => Number.isFinite(n) && n > 0);
      if (values.length) vramMB = Math.max(...values);
    }
  } catch {
    vramMB = 0;
  }

  return { totalmemBytes, ramGB, cpuCount, threads, platform, vramMB };
}

function hardwareProfile(info = {}) {
  const vramMB =
    Number.isFinite(info?.vramMB) && info.vramMB > 0 ? info.vramMB : 0;
  const ramGB = Number.isFinite(info?.ramGB)
    ? info.ramGB
    : Number.isFinite(info?.totalmemBytes) && info.totalmemBytes > 0
      ? Math.round(info.totalmemBytes / 2 ** 30)
      : 8;
  const cpuCount =
    Number.isFinite(info?.cpuCount) && info.cpuCount > 0 ? info.cpuCount : 4;
  const threads =
    Number.isFinite(info?.threads) && info.threads > 0
      ? Math.round(info.threads)
      : defaultThreads(cpuCount);

  if ((vramMB > 0 && vramMB <= 5120) || ramGB <= 12) {
    return {
      id: "compact-4gb",
      maxImageEdge: 1024,
      jpegQuality: 0.72,
      ctxSize: 4096,
      gpuLayers: 20,
      threads,
      recommendedOllama: "qwen3-vl:2b-instruct",
    };
  }
  if ((vramMB > 0 && vramMB <= 12288) || (vramMB === 0 && ramGB <= 24)) {
    return {
      id: "balanced-8gb",
      maxImageEdge: 1280,
      jpegQuality: 0.76,
      ctxSize: 6144,
      gpuLayers: 99,
      threads,
      recommendedOllama: "qwen3-vl:4b-instruct",
    };
  }
  return {
    id: "workstation-16gb",
    maxImageEdge: 1440,
    jpegQuality: 0.78,
    ctxSize: 8192,
    gpuLayers: 99,
    threads,
    recommendedOllama: "qwen3-vl:8b-instruct",
  };
}

module.exports = { detectHardware, hardwareProfile };
