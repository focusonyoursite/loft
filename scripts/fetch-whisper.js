const childProcess = require("node:child_process");
const { createHash } = require("node:crypto");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { model, modelDigest } = require("../app/whisper");

const releaseAssets = {
  "win-x64": {
    url: "https://github.com/ggml-org/whisper.cpp/releases/download/b5907/whisper-bin-x64.zip",
    sha256: "ecca07b277d943e9b9f4712856a144b857271a6b333104e511e1988e80db582b",
    archive: "zip",
    binary: "whisper-server.exe",
    libExt: ".dll",
  },
  "linux-x64": {
    url: "https://github.com/ggml-org/whisper.cpp/releases/download/b5907/whisper-bin-ubuntu-x64.tar.gz",
    sha256: "a6199027fe5b4239c84171d2bca4c0ff44ec86a515494d5a39b237b212d429bd",
    archive: "tar.gz",
    binary: "whisper-server",
    libExt: ".so",
  },
};

const modelUrl =
  "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1/" +
  model;

function defaultTarget() {
  const osName =
    process.platform === "win32"
      ? "win"
      : process.platform === "darwin"
        ? "mac"
        : "linux";
  return `${osName}-${process.arch}`;
}

function parseTarget(argv) {
  const idx = argv.indexOf("--target");
  if (idx !== -1 && argv[idx + 1]) return argv[idx + 1];
  const eq = argv.find((arg) => arg.startsWith("--target="));
  if (eq) return eq.slice("--target=".length);
  return defaultTarget();
}

function sha256File(filePath) {
  return new Promise((resolve, reject) => {
    const hash = createHash("sha256");
    const stream = fs.createReadStream(filePath);
    stream.on("data", (chunk) => hash.update(chunk));
    stream.on("error", reject);
    stream.on("end", () => resolve(hash.digest("hex")));
  });
}

async function downloadVerified(url, destPath, expectedSha256) {
  const res = await fetch(url);
  if (!res.ok) throw Error(`Download failed (${res.status}) for ${url}`);
  const buf = Buffer.from(await res.arrayBuffer());
  const actual = createHash("sha256").update(buf).digest("hex");
  if (actual !== expectedSha256) {
    throw Error(
      `SHA-256 mismatch for ${url}: expected ${expectedSha256}, got ${actual}`,
    );
  }
  const tmpPath = destPath + ".tmp";
  fs.writeFileSync(tmpPath, buf);
  fs.renameSync(tmpPath, destPath);
}

function walkFiles(dir, out = []) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) walkFiles(full, out);
    else if (entry.isFile() || entry.isSymbolicLink()) out.push(full);
  }
  return out;
}

function extractArchive(archivePath, archiveType, outDir) {
  if (archiveType === "tar.gz") {
    const res = childProcess.spawnSync(
      "tar",
      ["-xzf", archivePath, "-C", outDir],
      {
        stdio: "inherit",
      },
    );
    if (res.status !== 0) throw Error("Failed to extract tar.gz archive.");
    return;
  }
  if (process.platform === "win32") {
    const res = childProcess.spawnSync(
      "powershell.exe",
      [
        "-NoProfile",
        "-NonInteractive",
        "-Command",
        `Expand-Archive -LiteralPath '${archivePath.replace(/'/g, "''")}' -DestinationPath '${outDir.replace(/'/g, "''")}' -Force`,
      ],
      { stdio: "inherit" },
    );
    if (res.status !== 0) throw Error("Failed to extract zip archive.");
    return;
  }
  const res = childProcess.spawnSync(
    "python3",
    ["-m", "zipfile", "-e", archivePath, outDir],
    { stdio: "inherit" },
  );
  if (res.status !== 0) throw Error("Failed to extract zip archive.");
}

async function fetchWhisper(target = parseTarget(process.argv.slice(2))) {
  const asset = releaseAssets[target];
  if (!asset) {
    throw Error(
      `Unsupported prebuilt whisper target "${target}". Supported: ${Object.keys(releaseAssets).join(", ")}`,
    );
  }

  const outDir = path.join(__dirname, "../vendor/whisper", target);
  fs.mkdirSync(outDir, { recursive: true });

  const binDest = path.join(outDir, asset.binary);
  if (!fs.existsSync(binDest)) {
    const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), "loft-whisper-"));
    try {
      const ext = asset.archive === "tar.gz" ? ".tar.gz" : ".zip";
      const archivePath = path.join(tmpDir, "whisper" + ext);
      const extractDir = path.join(tmpDir, "extracted");
      fs.mkdirSync(extractDir, { recursive: true });

      console.log(`Downloading ${asset.binary} (${target})...`);
      await downloadVerified(asset.url, archivePath, asset.sha256);
      extractArchive(archivePath, asset.archive, extractDir);

      const extractedFiles = walkFiles(extractDir);
      const binarySrc = extractedFiles.find(
        (file) =>
          path.basename(file).toLowerCase() === asset.binary.toLowerCase(),
      );
      if (!binarySrc)
        throw Error(`Could not find ${asset.binary} in extracted archive.`);

      const runtimeLibs = extractedFiles.filter((file) => {
        const lower = path.basename(file).toLowerCase();
        if (asset.libExt === ".dll") return lower.endsWith(".dll");
        return lower.endsWith(".so") || lower.includes(".so.");
      });
      const licenseSrc = extractedFiles.find(
        (file) => path.basename(file).toLowerCase() === "license",
      );

      for (const src of [
        binarySrc,
        ...runtimeLibs,
        ...(licenseSrc ? [licenseSrc] : []),
      ]) {
        const dest = path.join(outDir, path.basename(src));
        try {
          fs.copyFileSync(src, dest);
        } catch {
          continue;
        }
        if (process.platform !== "win32" && src === binarySrc)
          fs.chmodSync(dest, 0o755);
      }
    } finally {
      fs.rmSync(tmpDir, { recursive: true, force: true });
    }
  }

  const modelDest = path.join(outDir, model);
  const haveModel =
    fs.existsSync(modelDest) && (await sha256File(modelDest)) === modelDigest;
  if (!haveModel) {
    console.log(`Downloading ${model}...`);
    await downloadVerified(modelUrl, modelDest, modelDigest);
  }

  return outDir;
}

if (require.main === module) {
  fetchWhisper().then(
    (dir) => console.log("Whisper ready in " + dir),
    (err) => {
      console.error(err.message);
      process.exitCode = 1;
    },
  );
}

module.exports = { fetchWhisper, releaseAssets };
