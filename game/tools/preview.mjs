// Софтверный растеризатор кадра: повторяет математику шейдера (game/web/game.js)
// на CPU, чтобы можно было посмотреть, что игра рисует, без браузера/GPU.
// Запуск: node game/tools/preview.mjs [кадров-подготовки] [файл.png]
import fs from 'node:fs';
import zlib from 'node:zlib';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const wasmPath = path.resolve(here, '../rust/target/wasm32-unknown-unknown/release/megamesivo.wasm');
const bytes = fs.readFileSync(wasmPath);
const { instance } = await WebAssembly.instantiate(bytes, { env: { js_sfx: () => {} } });
const E = instance.exports;

const W = Number(process.env.PW || 960);
const H = Number(process.env.PH || 540);
const warm = Number(process.argv[2] || 1800);
const outFile = process.argv[3] || path.resolve(here, 'preview.png');

E.vt_init(2024);
E.vt_resize(W, H);
E.vt_set_max_enemies(1400);

const hud = () => new Float32Array(E.memory.buffer, E.vt_hud_ptr(), 32);
let f = 0;
for (; f < warm; f++) {
  const h = hud();
  if (h[9] > 0.5) { E.vt_restart(7); E.vt_set_max_enemies(1400); E.vt_step(1 / 60, 0, 0, 0); continue; }
  const cam = new Float32Array(E.memory.buffer, E.vt_cam_ptr(), 8);
  const dx = E.vt_dev_nearest_dx(), dy = E.vt_dev_nearest_dy();
  let input = 16 | (dy > 0 ? 1 : 2) | (f % 600 < 300 ? 4 : 8);
  if (h[2] >= 1) input |= 128;
  if (f % 900 === 0) E.vt_cycle_weapon(1);
  E.vt_step(1 / 60, input, dx * cam[2], dy * cam[2]);
}

const cam = new Float32Array(E.memory.buffer, E.vt_cam_ptr(), 8);
const [cx, cy, zoom] = [cam[0], cam[1], cam[2]];

const buf = new Float32Array(W * H * 3);
for (let i = 0; i < buf.length; i += 3) { buf[i] = 0.024; buf[i + 1] = 0.011; buf[i + 2] = 0.027; }

function raster(ptr, count, additive) {
  if (count <= 0) return;
  const v = new Float32Array(E.memory.buffer, ptr, count * 10);
  for (let n = 0; n < count; n++) {
    const o = n * 10;
    const wx = v[o], wy = v[o + 1], hw = v[o + 2] * zoom, hh = v[o + 3] * zoom, rot = v[o + 4];
    const r = v[o + 5], g = v[o + 6], b = v[o + 7], a0 = v[o + 8], shape = v[o + 9];
    let px = (wx - cx) * zoom + W * 0.5;
    let py = (wy - cy) * zoom + H * 0.5;
    const c = Math.cos(rot), s = Math.sin(rot);
    // AABB повёрнутого прямоугольника
    const ex = Math.abs(hw * c) + Math.abs(hh * s);
    const ey = Math.abs(hw * s) + Math.abs(hh * c);
    const x0 = Math.max(0, Math.floor(px - ex)), x1 = Math.min(W - 1, Math.ceil(px + ex));
    const y0 = Math.max(0, Math.floor(py - ey)), y1 = Math.min(H - 1, Math.ceil(py + ey));
    if (x1 < x0 || y1 < y0) continue;
    const inv = 1 / (hw || 1e-6), invy = 1 / (hh || 1e-6);
    for (let y = y0; y <= y1; y++) {
      for (let x = x0; x <= x1; x++) {
        const dx = x + 0.5 - px, dy = y + 0.5 - py;
        const lx = (dx * c + dy * s) * inv;
        const ly = (-dx * s + dy * c) * invy;
        if (lx < -1 || lx > 1 || ly < -1 || ly > 1) continue;
        const d = Math.hypot(lx, ly);
        let a = a0;
        if (shape < 0.5) {
          // box
        } else if (shape < 1.5) {
          a *= Math.min(1, Math.max(0, (1 - d) / 0.16));
        } else if (shape < 2.5) {
          const k = Math.max(0, 1 - d);
          a *= k * k;
        } else if (shape < 3.5) {
          if (ly > 1 - Math.abs(lx)) continue;
        } else {
          const t = Math.abs(d - 0.9975);
          a *= Math.min(1, Math.max(0, 1 - t / 0.004));
        }
        if (a <= 0.004) continue;
        const i3 = (y * W + x) * 3;
        if (additive) {
          buf[i3] += r * a; buf[i3 + 1] += g * a; buf[i3 + 2] += b * a;
        } else {
          buf[i3] = r * a + buf[i3] * (1 - a);
          buf[i3 + 1] = g * a + buf[i3 + 1] * (1 - a);
          buf[i3 + 2] = b * a + buf[i3 + 2] * (1 - a);
        }
      }
    }
  }
}

// тот же порядок, что в game.js: solid → glow (additive)
raster(E.vt_inst_ptr(), E.vt_inst_len(), false);
raster(E.vt_glow_ptr(), E.vt_glow_len(), true);

// ── PNG (без зависимостей)
function png(w, h, rgb) {
  const raw = Buffer.alloc((w * 3 + 1) * h);
  let o = 0;
  for (let y = 0; y < h; y++) {
    raw[o++] = 0;
    for (let x = 0; x < w; x++) {
      const i3 = (y * w + x) * 3;
      raw[o++] = Math.max(0, Math.min(255, Math.round(Math.pow(rgb[i3], 1 / 1.6) * 255)));
      raw[o++] = Math.max(0, Math.min(255, Math.round(Math.pow(rgb[i3 + 1], 1 / 1.6) * 255)));
      raw[o++] = Math.max(0, Math.min(255, Math.round(Math.pow(rgb[i3 + 2], 1 / 1.6) * 255)));
    }
  }
  const chunk = (type, data) => {
    const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
    const body = Buffer.concat([Buffer.from(type, 'ascii'), data]);
    const crcTable = png.crcTable || (png.crcTable = (() => {
      const t = new Int32Array(256);
      for (let n = 0; n < 256; n++) {
        let c = n;
        for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
        t[n] = c;
      }
      return t;
    })());
    let crc = -1;
    for (let i = 0; i < body.length; i++) crc = crcTable[(crc ^ body[i]) & 0xff] ^ (crc >>> 8);
    const cb = Buffer.alloc(4); cb.writeUInt32BE((crc ^ -1) >>> 0);
    return Buffer.concat([len, body, cb]);
  };
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4);
  ihdr[8] = 8; ihdr[9] = 2; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw, { level: 6 })),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

fs.writeFileSync(outFile, png(W, H, buf));
const h = hud();
console.log(`кадр ${warm}: волна ${h[3]}, врагов ${h[8]}, убийств ${h[4]}, инстансы ${E.vt_inst_len()}+${E.vt_glow_len()}`);
console.log(`zoom ${zoom.toFixed(3)}, камера ${cx.toFixed(0)},${cy.toFixed(0)} → ${outFile}`);
