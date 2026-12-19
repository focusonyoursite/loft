"use strict";

// Minimal ISO/IEC 18004 Model 2 QR Code encoder (Byte mode, ECC Level L, V1-V4).
// Single-block Reed-Solomon per version, zero external dependencies.

const VERSIONS = [
  null,
  { version: 1, size: 21, dataCw: 19, ecCw: 7, maxBytes: 17, align: [] },
  { version: 2, size: 25, dataCw: 34, ecCw: 10, maxBytes: 32, align: [18] },
  { version: 3, size: 29, dataCw: 55, ecCw: 15, maxBytes: 53, align: [22] },
  { version: 4, size: 33, dataCw: 80, ecCw: 20, maxBytes: 78, align: [26] },
];

// GF(256) with primitive polynomial 0x11d.
const EXP = new Uint8Array(512);
const LOG = new Uint8Array(256);
{
  let x = 1;
  for (let i = 0; i < 255; i++) {
    EXP[i] = x;
    LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) EXP[i] = EXP[i - 255];
}

function gfMul(a, b) {
  return a === 0 || b === 0 ? 0 : EXP[LOG[a] + LOG[b]];
}

function rsGenerator(degree) {
  let poly = [1];
  for (let i = 0; i < degree; i++) {
    const next = new Array(poly.length + 1).fill(0);
    const root = EXP[i];
    for (let j = 0; j < poly.length; j++) {
      next[j] ^= poly[j];
      next[j + 1] ^= gfMul(poly[j], root);
    }
    poly = next;
  }
  return poly;
}

function rsEncode(data, ecCount) {
  const gen = rsGenerator(ecCount);
  const res = new Uint8Array(data.length + ecCount);
  res.set(data);
  for (let i = 0; i < data.length; i++) {
    const coef = res[i];
    if (coef !== 0) {
      for (let j = 0; j < gen.length; j++) {
        res[i + j] ^= gfMul(gen[j], coef);
      }
    }
  }
  return res.slice(data.length);
}

function encodeDataCodewords(bytes, spec) {
  const bits = [];
  const push = (val, len) => {
    for (let i = len - 1; i >= 0; i--) bits.push((val >>> i) & 1);
  };
  // Mode 0100 (Byte), 8-bit character count (for versions 1..9).
  push(0b0100, 4);
  push(bytes.length, 8);
  for (const b of bytes) push(b, 8);
  const maxBits = spec.dataCw * 8;
  const term = Math.min(4, maxBits - bits.length);
  push(0, term);
  while (bits.length % 8 !== 0) bits.push(0);

  const out = [];
  for (let i = 0; i < bits.length; i += 8) {
    let byte = 0;
    for (let j = 0; j < 8; j++) byte = (byte << 1) | bits[i + j];
    out.push(byte);
  }
  let padToggle = 0;
  while (out.length < spec.dataCw) {
    out.push(padToggle ? 0x11 : 0xec);
    padToggle ^= 1;
  }
  return Uint8Array.from(out);
}

function formatBits(mask) {
  // ECC Level L = 01 (2 bits), mask = 3 bits.
  const data = (0b01 << 3) | (mask & 7);
  let rem = data << 10;
  const gen = 0x537;
  for (let i = 14; i >= 10; i--) {
    if ((rem >>> i) & 1) rem ^= gen << (i - 10);
  }
  return ((data << 10) | rem) ^ 0x5412;
}

function createBaseMatrix(spec) {
  const n = spec.size;
  const grid = Array.from({ length: n }, () => new Int8Array(n).fill(-1));
  const reserved = Array.from({ length: n }, () => new Uint8Array(n));

  const setFixed = (r, c, val) => {
    if (r < 0 || c < 0 || r >= n || c >= n) return;
    grid[r][c] = val ? 1 : 0;
    reserved[r][c] = 1;
  };

  const placeFinder = (top, left) => {
    for (let r = -1; r <= 7; r++) {
      for (let c = -1; c <= 7; c++) {
        const rr = top + r;
        const cc = left + c;
        if (rr < 0 || cc < 0 || rr >= n || cc >= n) continue;
        const inOuter = r >= 0 && r <= 6 && c >= 0 && c <= 6;
        const onBorder = inOuter && (r === 0 || r === 6 || c === 0 || c === 6);
        const inCenter = r >= 2 && r <= 4 && c >= 2 && c <= 4;
        setFixed(rr, cc, onBorder || inCenter);
      }
    }
  };

  placeFinder(0, 0);
  placeFinder(0, n - 7);
  placeFinder(n - 7, 0);

  // Timing patterns.
  for (let i = 8; i < n - 8; i++) {
    setFixed(6, i, i % 2 === 0);
    setFixed(i, 6, i % 2 === 0);
  }

  // Alignment pattern(s) for V2-V4.
  for (const center of spec.align) {
    for (let r = -2; r <= 2; r++) {
      for (let c = -2; c <= 2; c++) {
        const dist = Math.max(Math.abs(r), Math.abs(c));
        setFixed(center + r, center + c, dist !== 1);
      }
    }
  }

  // Dark module.
  setFixed(4 * spec.version + 9, 8, true);

  // Reserve format info strips.
  for (let i = 0; i < 9; i++) {
    if (!reserved[8][i]) {
      grid[8][i] = 0;
      reserved[8][i] = 1;
    }
    if (!reserved[i][8]) {
      grid[i][8] = 0;
      reserved[i][8] = 1;
    }
  }
  for (let i = 0; i < 8; i++) {
    grid[8][n - 1 - i] = 0;
    reserved[8][n - 1 - i] = 1;
    if (i < 7) {
      grid[n - 1 - i][8] = 0;
      reserved[n - 1 - i][8] = 1;
    }
  }

  return { grid, reserved };
}

function writeFormat(grid, mask) {
  const n = grid.length;
  const bits = formatBits(mask);
  const bit = (i) => (bits >>> i) & 1;

  // Around top-left finder (bit 14 -> 0).
  const tl = [
    [8, 0],
    [8, 1],
    [8, 2],
    [8, 3],
    [8, 4],
    [8, 5],
    [8, 7],
    [8, 8],
    [7, 8],
    [5, 8],
    [4, 8],
    [3, 8],
    [2, 8],
    [1, 8],
    [0, 8],
  ];
  for (let i = 0; i < 15; i++) {
    const [r, c] = tl[i];
    grid[r][c] = bit(14 - i);
  }

  // Split copy: bottom-left (14..8) and top-right (7..0).
  for (let i = 0; i < 7; i++) grid[n - 1 - i][8] = bit(14 - i);
  for (let i = 0; i < 8; i++) grid[8][n - 8 + i] = bit(7 - i);
}

function maskBit(mask, r, c) {
  switch (mask) {
    case 0:
      return (r + c) % 2 === 0;
    case 1:
      return r % 2 === 0;
    case 2:
      return c % 3 === 0;
    case 3:
      return (r + c) % 3 === 0;
    case 4:
      return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
    case 5:
      return ((r * c) % 2) + ((r * c) % 3) === 0;
    case 6:
      return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
    case 7:
      return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
    default:
      return false;
  }
}

function placeData(grid, reserved, codewords, mask) {
  const n = grid.length;
  const totalBits = codewords.length * 8;
  let bitIdx = 0;
  let upward = true;
  for (let col = n - 1; col > 0; col -= 2) {
    if (col === 6) col--;
    for (let step = 0; step < n; step++) {
      const r = upward ? n - 1 - step : step;
      for (let dx = 0; dx < 2; dx++) {
        const c = col - dx;
        if (reserved[r][c]) continue;
        let v = 0;
        if (bitIdx < totalBits) {
          v = (codewords[bitIdx >>> 3] >>> (7 - (bitIdx & 7))) & 1;
          bitIdx++;
        }
        if (maskBit(mask, r, c)) v ^= 1;
        grid[r][c] = v;
      }
    }
    upward = !upward;
  }
}

function penalty(grid) {
  const n = grid.length;
  let score = 0;

  // Rule 1: runs of 5+ identical modules in rows/cols.
  const scanRuns = (get) => {
    for (let i = 0; i < n; i++) {
      let run = 1;
      for (let j = 1; j < n; j++) {
        if (get(i, j) === get(i, j - 1)) {
          run++;
        } else {
          if (run >= 5) score += 3 + (run - 5);
          run = 1;
        }
      }
      if (run >= 5) score += 3 + (run - 5);
    }
  };
  scanRuns((r, c) => grid[r][c]);
  scanRuns((c, r) => grid[r][c]);

  // Rule 2: 2x2 blocks.
  for (let r = 0; r < n - 1; r++) {
    for (let c = 0; c < n - 1; c++) {
      const v = grid[r][c];
      if (
        v === grid[r][c + 1] &&
        v === grid[r + 1][c] &&
        v === grid[r + 1][c + 1]
      ) {
        score += 3;
      }
    }
  }

  // Rule 3: finder-like pattern in rows/cols.
  const patA = [1, 0, 1, 1, 1, 0, 1, 0, 0, 0, 0];
  const patB = [0, 0, 0, 0, 1, 0, 1, 1, 1, 0, 1];
  const scanPat = (get) => {
    for (let i = 0; i < n; i++) {
      for (let j = 0; j <= n - 11; j++) {
        let mA = true;
        let mB = true;
        for (let k = 0; k < 11; k++) {
          const v = get(i, j + k);
          if (v !== patA[k]) mA = false;
          if (v !== patB[k]) mB = false;
          if (!mA && !mB) break;
        }
        if (mA || mB) score += 40;
      }
    }
  };
  scanPat((r, c) => grid[r][c]);
  scanPat((c, r) => grid[r][c]);

  // Rule 4: dark/light balance.
  let dark = 0;
  for (let r = 0; r < n; r++) {
    for (let c = 0; c < n; c++) dark += grid[r][c];
  }
  const pct = (dark * 100) / (n * n);
  score += Math.floor(Math.abs(pct - 50) / 5) * 10;

  return score;
}

function encodeQr(text) {
  const bytes = Buffer.from(String(text || ""), "utf8");
  const spec = VERSIONS.find((v) => v && bytes.length <= v.maxBytes);
  if (!spec) {
    throw new RangeError(`QR payload too long (${bytes.length} bytes, max 78)`);
  }
  const data = encodeDataCodewords(bytes, spec);
  const ec = rsEncode(data, spec.ecCw);
  const codewords = new Uint8Array(data.length + ec.length);
  codewords.set(data, 0);
  codewords.set(ec, data.length);

  let bestMask = 0;
  let bestScore = Infinity;
  let bestGrid = null;
  for (let mask = 0; mask < 8; mask++) {
    const { grid, reserved } = createBaseMatrix(spec);
    placeData(grid, reserved, codewords, mask);
    writeFormat(grid, mask);
    const s = penalty(grid);
    if (s < bestScore) {
      bestScore = s;
      bestMask = mask;
      bestGrid = grid;
    }
  }
  return {
    version: spec.version,
    size: spec.size,
    mask: bestMask,
    modules: bestGrid.map((row) => Array.from(row, (v) => v === 1)),
  };
}

function qrPath(text, { margin = 2 } = {}) {
  const qr = encodeQr(text);
  const total = qr.size + margin * 2;
  const parts = [];
  for (let r = 0; r < qr.size; r++) {
    for (let c = 0; c < qr.size; c++) {
      if (qr.modules[r][c]) {
        parts.push(`M${c + margin},${r + margin}h1v1h-1z`);
      }
    }
  }
  return {
    size: total,
    modules: qr.size,
    version: qr.version,
    path: parts.join(""),
  };
}

module.exports = { encodeQr, qrPath, rsEncode, formatBits };
