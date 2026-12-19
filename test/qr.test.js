"use strict";

const test = require("node:test");
const assert = require("node:assert/strict");
const { encodeQr, qrPath, formatBits } = require("../app/qr");
const { pairingUri } = require("../app/memory-sync");

const ECC_LEN = [0, 7, 10, 15, 20];
const DATA_LEN = [0, 19, 34, 55, 80];
const ALIGN = [[], [], [18], [22], [26]];

// Build GF(256) tables to verify RS syndrome == 0 independently.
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
const gfMul = (a, b) => (a === 0 || b === 0 ? 0 : EXP[LOG[a] + LOG[b]]);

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

function decodePayload(qr) {
  const n = qr.size;
  const reserved = Array.from({ length: n }, () => new Uint8Array(n));
  const mark = (r, c) => {
    if (r >= 0 && c >= 0 && r < n && c < n) reserved[r][c] = 1;
  };
  const markRect = (r0, c0, h, w) => {
    for (let r = r0; r < r0 + h; r++) {
      for (let c = c0; c < c0 + w; c++) mark(r, c);
    }
  };
  markRect(0, 0, 9, 9);
  markRect(0, n - 8, 9, 8);
  markRect(n - 8, 0, 8, 9);
  for (let i = 0; i < n; i++) {
    mark(6, i);
    mark(i, 6);
  }
  for (const center of ALIGN[qr.version])
    markRect(center - 2, center - 2, 5, 5);

  const bits = [];
  let upward = true;
  for (let col = n - 1; col > 0; col -= 2) {
    if (col === 6) col--;
    for (let step = 0; step < n; step++) {
      const r = upward ? n - 1 - step : step;
      for (let dx = 0; dx < 2; dx++) {
        const c = col - dx;
        if (reserved[r][c]) continue;
        let v = qr.modules[r][c] ? 1 : 0;
        if (maskBit(qr.mask, r, c)) v ^= 1;
        bits.push(v);
      }
    }
    upward = !upward;
  }
  const cwCount = DATA_LEN[qr.version] + ECC_LEN[qr.version];
  const cw = new Uint8Array(cwCount);
  for (let i = 0; i < cwCount; i++) {
    let b = 0;
    for (let j = 0; j < 8; j++) b = (b << 1) | bits[i * 8 + j];
    cw[i] = b;
  }
  // Verify Reed-Solomon syndromes at alpha^0 .. alpha^(ec-1) are all 0.
  for (let s = 0; s < ECC_LEN[qr.version]; s++) {
    let val = 0;
    for (let i = 0; i < cw.length; i++) val = gfMul(val, EXP[s]) ^ cw[i];
    assert.equal(val, 0, `RS syndrome ${s} non-zero for V${qr.version}`);
  }
  const mode = (cw[0] >>> 4) & 0xf;
  assert.equal(mode, 0b0100);
  const len = ((cw[0] & 0xf) << 4) | ((cw[1] >>> 4) & 0xf);
  const out = Buffer.alloc(len);
  for (let i = 0; i < len; i++) {
    out[i] = ((cw[i + 1] & 0xf) << 4) | ((cw[i + 2] >>> 4) & 0xf);
  }
  return out.toString("utf8");
}

test("QR encoder produces valid ISO/IEC 18004 matrices with zero RS syndrome", () => {
  const samples = [
    "hello",
    pairingUri("664124", "192.168.178.42", 50111),
    "https://example.com/" + "a".repeat(58), // exactly 78 bytes (V4-L max)
  ];
  for (const s of samples) {
    const qr = encodeQr(s);
    assert.equal(qr.modules.length, qr.size);
    assert.equal(qr.modules[4 * qr.version + 9][8], true);
    // Top-left finder corners and center.
    assert.equal(qr.modules[0][0], true);
    assert.equal(qr.modules[3][3], true);
    assert.equal(qr.modules[1][1], false);
    // Verify format strip matches BCH formatBits(mask).
    const expectedFmt = formatBits(qr.mask);
    for (let i = 0; i < 8; i++) {
      assert.equal(
        qr.modules[8][qr.size - 8 + i],
        Boolean((expectedFmt >>> (7 - i)) & 1),
      );
    }
    assert.equal(decodePayload(qr), s);
  }
});

test("qrPath includes quiet zone and rejects oversized payloads", () => {
  const uri = pairingUri("007331", "10.0.0.5", 50111);
  assert.equal(uri, "loft://pair?c=007331&h=10.0.0.5&p=50111");
  const svg = qrPath(uri, { margin: 2 });
  assert.equal(svg.size, 33); // V3 (29) + 2*2 quiet zone
  assert.match(svg.path, /^M\d+,\d+h1v1h-1z/);
  assert.throws(() => encodeQr("x".repeat(79)), RangeError);
});

test("pairingUri rejects non-LAN hosts, invalid codes, and invalid ports", () => {
  assert.equal(pairingUri("12345", "192.168.1.2", 50111), null);
  assert.equal(pairingUri("123456", "8.8.8.8", 50111), null);
  assert.equal(pairingUri("123456", "192.168.1.2", 0), null);
  assert.equal(pairingUri("123456", "192.168.1.2", 70000), null);
});
