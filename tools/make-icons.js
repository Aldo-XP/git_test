#!/usr/bin/env node
/* Generates the Hearth app icons (a terracotta house with a heart cutout on linen)
   as PNGs with no image libraries — run: node tools/make-icons.js */
'use strict';
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

const OUT = path.join(__dirname, '..', 'public', 'icons');
fs.mkdirSync(OUT, { recursive: true });

/* ---- minimal PNG encoder ---- */
const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();
const crc32 = (buf) => {
  let c = 0xffffffff;
  for (const b of buf) c = CRC_TABLE[(c ^ b) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
};
const chunk = (type, data) => {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length);
  const body = Buffer.concat([Buffer.from(type), data]);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(body));
  return Buffer.concat([len, body, crc]);
};
function png(width, height, rgba) {
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; ihdr[9] = 6; // 8-bit RGBA
  const raw = Buffer.alloc((width * 4 + 1) * height);
  for (let y = 0; y < height; y++) {
    raw[y * (width * 4 + 1)] = 0; // filter: none
    rgba.copy(raw, y * (width * 4 + 1) + 1, y * width * 4, (y + 1) * width * 4);
  }
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

/* ---- drawing ---- */
const LINEN = [0xf6, 0xf1, 0xe7];
const CLAY = [0xc4, 0x59, 0x3a];
const CLAY_DARK = [0xa8, 0x47, 0x2e];

// All shape tests in unit coordinates (0..1, y down). Returns [r,g,b].
function colorAt(x, y) {
  // house body
  const inBody = x > 0.26 && x < 0.74 && y > 0.46 && y < 0.84;
  // roof: triangle, apex (0.5, 0.16), eaves y=0.50, overhang to x=0.18/0.82
  const inRoof = y > 0.16 && y < 0.5 && Math.abs(x - 0.5) < ((y - 0.16) / (0.5 - 0.16)) * 0.32;
  // heart cutout centered (0.5, 0.63), scaled
  const hx = (x - 0.5) / 0.115;
  const hy = -(y - 0.635) / 0.115;
  const h = Math.pow(hx * hx + hy * hy - 1, 3) - hx * hx * hy * hy * hy;
  const inHeart = h < 0;
  if (inHeart && (inBody || inRoof)) return LINEN;
  if (inRoof) return CLAY_DARK;
  if (inBody) return CLAY;
  return LINEN;
}

function render(size) {
  const SS = 3; // supersample for smooth edges
  const big = size * SS;
  const rgba = Buffer.alloc(size * size * 4);
  for (let py = 0; py < size; py++) {
    for (let px = 0; px < size; px++) {
      let r = 0, g = 0, b = 0;
      for (let sy = 0; sy < SS; sy++) {
        for (let sx = 0; sx < SS; sx++) {
          const c = colorAt((px * SS + sx + 0.5) / big, (py * SS + sy + 0.5) / big);
          r += c[0]; g += c[1]; b += c[2];
        }
      }
      const i = (py * size + px) * 4;
      rgba[i] = r / (SS * SS);
      rgba[i + 1] = g / (SS * SS);
      rgba[i + 2] = b / (SS * SS);
      rgba[i + 3] = 255;
    }
  }
  return png(size, size, rgba);
}

for (const size of [512, 192, 180]) {
  const file = path.join(OUT, `icon-${size}.png`);
  fs.writeFileSync(file, render(size));
  console.log('wrote', file);
}
