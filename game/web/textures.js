/* МЕГА МЕСИЛОВО — атлас текстур.
 *
 * Один RGBA-атлас 4×4 тайла, генерируется кодом (никаких бинарных ассетов,
 * никаких загрузок): тайлы-материалы для мешей + альфа-тайлы для крови,
 * искр и теней. Функция чистого JS, поэтому её используют и браузер
 * (загрузка в GL-текстуру), и tools/preview.mjs (софт-рендер).
 *
 * Раскладка рядами СВЕРХУ ВНИЗ: пиксель (0,0) = UV (0,0). При загрузке в GL
 * используем UNPACK_FLIP_Y = false, чтобы v=0 остался верхней строкой.
 */
'use strict';

const TILE_GRID = 4;
const TILE_COUNT = TILE_GRID * TILE_GRID;

// индексы тайлов (совпадают с mesh.rs)
const T = {
  SKIN: 0,
  CLOTH_RED: 1,
  METAL: 2,
  BONE: 3,
  FLESH: 4,
  EYE: 5,
  DIRT: 6,
  BLOOD: 7,
  WOOD: 8,
  CLOTH_DARK: 9,
  ORGAN: 10,
  STONE: 11,
  GOLD: 12,
  RUST: 13,
  GORE: 14,
  GLOW: 15,
};

/* ───────────────────────── шум (бесшовный) ───────────────────────── */

function hash2(ix, iy) {
  let h = (ix * 374761393 + iy * 668265263) | 0;
  h = (h ^ (h >>> 13)) * 1274126177;
  h = h ^ (h >>> 16);
  return (h >>> 0) / 4294967295;
}

function vnoise(x, y, period) {
  const x0 = Math.floor(x);
  const y0 = Math.floor(y);
  const fx = x - x0;
  const fy = y - y0;
  const sx = fx * fx * (3 - 2 * fx);
  const sy = fy * fy * (3 - 2 * fy);
  const p = Math.max(1, Math.round(period));
  const wx0 = ((x0 % p) + p) % p;
  const wx1 = ((x0 + 1) % p + p) % p;
  const wy0 = ((y0 % p) + p) % p;
  const wy1 = ((y0 + 1) % p + p) % p;
  const a = hash2(wx0, wy0);
  const b = hash2(wx1, wy0);
  const c = hash2(wx0, wy1);
  const d = hash2(wx1, wy1);
  return (a + (b - a) * sx) * (1 - sy) + (c + (d - c) * sx) * sy;
}

function fbm(x, y, period, oct) {
  let s = 0;
  let amp = 0.5;
  let f = 1;
  let tot = 0;
  for (let o = 0; o < oct; o++) {
    s += vnoise(x * f, y * f, period * f) * amp;
    tot += amp;
    amp *= 0.5;
    f *= 2;
  }
  return s / tot;
}

const clamp01 = (x) => (x < 0 ? 0 : x > 1 ? 1 : x);
const mix = (a, b, t) => a + (b - a) * t;

/* ───────────────────────── тайлы ───────────────────────── */
// каждый генератор получает (u,v) в [0,1) внутри тайла и пишет в out[o..o+3]

const GEN = {
  // кожа героя/врагов: бледная, с порами и краснотой
  [T.SKIN]: (u, v, o, out) => {
    const n = fbm(u * 9, v * 9, 9, 3);
    const pores = vnoise(u * 34, v * 34, 34);
    const bruise = fbm(u * 3.4 + 11, v * 3.4, 3.4, 2);
    let r = 0.60, g = 0.48, b = 0.42;
    r = mix(r, 0.76, n * 0.6);
    g = mix(g, 0.60, n * 0.5);
    b = mix(b, 0.54, n * 0.5);
    const vein = clamp01((bruise - 0.62) * 3.2);
    r = mix(r, 0.46, vein);
    g = mix(g, 0.18, vein);
    b = mix(b, 0.18, vein);
    const d = pores > 0.78 ? 0.82 : 1.0;
    out[o] = clamp01(r * d) * 255;
    out[o + 1] = clamp01(g * d) * 255;
    out[o + 2] = clamp01(b * d) * 255;
    out[o + 3] = 255;
  },
  // пропитанная кровью ткань
  [T.CLOTH_RED]: (u, v, o, out) => {
    const weave = (Math.sin(u * 130) * 0.5 + 0.5) * (Math.sin(v * 130) * 0.5 + 0.5);
    const n = fbm(u * 6, v * 6, 6, 3);
    const stain = clamp01((fbm(u * 2.2 + 5, v * 2.2, 2.2, 2) - 0.45) * 2.6);
    let r = 0.34, g = 0.07, b = 0.09;
    r = mix(r, 0.46, n * 0.7);
    g = mix(g, 0.11, n * 0.7);
    b = mix(b, 0.13, n * 0.7);
    r = mix(r, 0.20, stain * 0.8);
    g = mix(g, 0.03, stain * 0.8);
    b = mix(b, 0.05, stain * 0.8);
    const w = 0.88 + weave * 0.24;
    out[o] = clamp01(r * w) * 255;
    out[o + 1] = clamp01(g * w) * 255;
    out[o + 2] = clamp01(b * w) * 255;
    out[o + 3] = 255;
  },
  // грязная сталь с царапинами
  [T.METAL]: (u, v, o, out) => {
    const n = fbm(u * 12, v * 12, 12, 3);
    const scratch = vnoise(u * 60, v * 4, 60);
    const rust = clamp01((fbm(u * 4 + 3, v * 4, 4, 3) - 0.58) * 3.4);
    let r = 0.42, g = 0.45, b = 0.5;
    r = mix(r, 0.62, n * 0.8);
    g = mix(g, 0.65, n * 0.8);
    b = mix(b, 0.70, n * 0.8);
    if (scratch > 0.86) { r += 0.3; g += 0.3; b += 0.3; }
    r = mix(r, 0.55, rust);
    g = mix(g, 0.26, rust);
    b = mix(b, 0.12, rust);
    out[o] = clamp01(r) * 255;
    out[o + 1] = clamp01(g) * 255;
    out[o + 2] = clamp01(b) * 255;
    out[o + 3] = 255;
  },
  [T.BONE]: (u, v, o, out) => {
    const n = fbm(u * 10, v * 10, 10, 3);
    const crack = clamp01((vnoise(u * 22, v * 22, 22) - 0.72) * 4.5);
    let r = 0.86, g = 0.82, b = 0.70;
    r = mix(r, 0.96, n * 0.5);
    g = mix(g, 0.92, n * 0.5);
    b = mix(b, 0.80, n * 0.5);
    r = mix(r, 0.45, crack);
    g = mix(g, 0.38, crack);
    b = mix(b, 0.30, crack);
    out[o] = clamp01(r) * 255;
    out[o + 1] = clamp01(g) * 255;
    out[o + 2] = clamp01(b) * 255;
    out[o + 3] = 255;
  },
  // сырое мясо с прожилками
  [T.FLESH]: (u, v, o, out) => {
    const n = fbm(u * 7, v * 7, 7, 4);
    const veins = clamp01((fbm(u * 5.5 + 2, v * 5.5, 5.5, 3) - 0.5) * 3.0);
    let r = 0.40, g = 0.11, b = 0.12;
    r = mix(r, 0.62, n * 0.85);
    g = mix(g, 0.19, n * 0.7);
    b = mix(b, 0.20, n * 0.7);
    r = mix(r, 0.72, veins * 0.5);
    g = mix(g, 0.34, veins * 0.5);
    b = mix(b, 0.32, veins * 0.5);
    out[o] = clamp01(r) * 255;
    out[o + 1] = clamp01(g) * 255;
    out[o + 2] = clamp01(b) * 255;
    out[o + 3] = 255;
  },
  [T.EYE]: (u, v, o, out) => {
    const d = Math.hypot(u - 0.5, v - 0.5) * 2;
    const iris = clamp01(1 - d * 1.15);
    const pupil = d < 0.32 ? 1 : 0;
    let r = mix(0.95, 1.0, iris), g = mix(0.55, 0.93, iris), b = mix(0.10, 0.42, iris);
    r = mix(r, 0.02, pupil);
    g = mix(g, 0.01, pupil);
    b = mix(b, 0.02, pupil);
    out[o] = r * 255;
    out[o + 1] = g * 255;
    out[o + 2] = b * 255;
    out[o + 3] = 255;
  },
  // земля арены (бесшовная)
  [T.DIRT]: (u, v, o, out) => {
    const big = fbm(u * 3, v * 3, 3, 4);
    const small = vnoise(u * 40, v * 40, 40);
    const stone = clamp01((fbm(u * 6 + 7, v * 6, 6, 3) - 0.68) * 3.6);
    let r = 0.20, g = 0.155, b = 0.14;
    r = mix(r, 0.30, big);
    g = mix(g, 0.24, big);
    b = mix(b, 0.21, big);
    const d = 0.85 + small * 0.3;
    r *= d; g *= d; b *= d;
    r = mix(r, 0.34, stone);
    g = mix(g, 0.32, stone);
    b = mix(b, 0.31, stone);
    out[o] = clamp01(r) * 255;
    out[o + 1] = clamp01(g) * 255;
    out[o + 2] = clamp01(b) * 255;
    out[o + 3] = 255;
  },
  // лужа крови (с альфой для декалей)
  [T.BLOOD]: (u, v, o, out) => {
    const d = Math.hypot(u - 0.5, v - 0.5) * 2;
    const edge = fbm(u * 5, v * 5, 5, 3);
    const a = clamp01((1.02 - d - (edge - 0.5) * 0.45) * 2.6);
    const n = fbm(u * 9, v * 9, 9, 3);
    const dark = mix(0.18, 0.42, n);
    out[o] = mix(0.25, 0.62, n) * 255;
    out[o + 1] = 0.045 * 255;
    out[o + 2] = 0.06 * 255;
    out[o + 3] = a * 235 * (0.75 + dark * 0.5);
  },
  [T.WOOD]: (u, v, o, out) => {
    const grain = Math.sin(v * 60 + fbm(u * 4, v * 4, 4, 3) * 6) * 0.5 + 0.5;
    const n = fbm(u * 8, v * 8, 8, 3);
    const r = mix(0.20, 0.42, grain * 0.7 + n * 0.3);
    const g = mix(0.11, 0.26, grain * 0.7 + n * 0.3);
    const b = mix(0.05, 0.13, grain * 0.7 + n * 0.3);
    out[o] = clamp01(r) * 255;
    out[o + 1] = clamp01(g) * 255;
    out[o + 2] = clamp01(b) * 255;
    out[o + 3] = 255;
  },
  [T.CLOTH_DARK]: (u, v, o, out) => {
    const weave = (Math.sin(u * 150) * 0.5 + 0.5) * (Math.sin(v * 150) * 0.5 + 0.5);
    const n = fbm(u * 7, v * 7, 7, 3);
    const r = mix(0.055, 0.12, n) * (0.9 + weave * 0.2);
    const g = mix(0.05, 0.10, n) * (0.9 + weave * 0.2);
    const b = mix(0.06, 0.11, n) * (0.9 + weave * 0.2);
    out[o] = clamp01(r) * 255;
    out[o + 1] = clamp01(g) * 255;
    out[o + 2] = clamp01(b) * 255;
    out[o + 3] = 255;
  },
  [T.ORGAN]: (u, v, o, out) => {
    const n = fbm(u * 6, v * 6, 6, 4);
    const veins = clamp01((fbm(u * 9 + 1, v * 9, 9, 3) - 0.55) * 3.4);
    let r = 0.80, g = 0.34, b = 0.42;
    r = mix(r, 0.96, n * 0.6);
    g = mix(g, 0.55, n * 0.6);
    b = mix(b, 0.58, n * 0.6);
    r = mix(r, 0.55, veins);
    g = mix(g, 0.12, veins);
    b = mix(b, 0.20, veins);
    out[o] = clamp01(r) * 255;
    out[o + 1] = clamp01(g) * 255;
    out[o + 2] = clamp01(b) * 255;
    out[o + 3] = 255;
  },
  [T.STONE]: (u, v, o, out) => {
    const n = fbm(u * 8, v * 8, 8, 4);
    const crack = clamp01((vnoise(u * 18, v * 18, 18) - 0.74) * 4.0);
    let r = mix(0.26, 0.42, n);
    let g = mix(0.25, 0.40, n);
    let b = mix(0.26, 0.42, n);
    r = mix(r, 0.12, crack);
    g = mix(g, 0.11, crack);
    b = mix(b, 0.12, crack);
    out[o] = clamp01(r) * 255;
    out[o + 1] = clamp01(g) * 255;
    out[o + 2] = clamp01(b) * 255;
    out[o + 3] = 255;
  },
  [T.GOLD]: (u, v, o, out) => {
    const n = fbm(u * 10, v * 10, 10, 3);
    const shine = clamp01((vnoise(u * 24, v * 24, 24) - 0.5) * 2.2);
    const r = mix(0.80, 1.0, n) * (0.85 + shine * 0.4);
    const g = mix(0.58, 0.86, n) * (0.85 + shine * 0.4);
    const b = mix(0.12, 0.30, n);
    out[o] = clamp01(r) * 255;
    out[o + 1] = clamp01(g) * 255;
    out[o + 2] = clamp01(b) * 255;
    out[o + 3] = 255;
  },
  [T.RUST]: (u, v, o, out) => {
    const n = fbm(u * 9, v * 9, 9, 4);
    const pitting = vnoise(u * 30, v * 30, 30);
    const r = mix(0.34, 0.62, n) * (0.9 + pitting * 0.2);
    const g = mix(0.16, 0.32, n);
    const b = mix(0.08, 0.16, n);
    out[o] = clamp01(r) * 255;
    out[o + 1] = clamp01(g) * 255;
    out[o + 2] = clamp01(b) * 255;
    out[o + 3] = 255;
  },
  // кровавая капля/гибс с альфой
  [T.GORE]: (u, v, o, out) => {
    const d = Math.hypot(u - 0.5, v - 0.5) * 2;
    const wob = fbm(u * 6, v * 6, 6, 3);
    const a = clamp01((1.0 - d - (wob - 0.5) * 0.35) * 3.0);
    const n = fbm(u * 12, v * 12, 12, 3);
    out[o] = mix(0.42, 0.78, n) * 255;
    out[o + 1] = 0.06 * 255;
    out[o + 2] = 0.09 * 255;
    out[o + 3] = a * 255;
  },
  // мягкое свечение (аддитивные искры/вспышки)
  [T.GLOW]: (u, v, o, out) => {
    const d = Math.hypot(u - 0.5, v - 0.5) * 2;
    const a = clamp01(1 - d);
    out[o] = 255;
    out[o + 1] = 255;
    out[o + 2] = 255;
    out[o + 3] = Math.pow(a, 1.7) * 255;
  },
};

/**
 * Строит атлас.
 * @param {number} size сторона атласа в пикселях (кратно 4)
 * @returns {{size:number, tileSize:number, data:Uint8Array}}
 */
function buildAtlas(size = 1024) {
  const tileSize = Math.floor(size / TILE_GRID);
  const data = new Uint8Array(size * size * 4);
  for (let t = 0; t < TILE_COUNT; t++) {
    const gen = GEN[t];
    const col = t % TILE_GRID;
    const row = Math.floor(t / TILE_GRID);
    for (let y = 0; y < tileSize; y++) {
      const v = (y + 0.5) / tileSize;
      const gy = row * tileSize + y;
      for (let x = 0; x < tileSize; x++) {
        const u = (x + 0.5) / tileSize;
        const gx = col * tileSize + x;
        const o = (gy * size + gx) * 4;
        if (gen) {
          gen(u, v, o, data);
        } else {
          data[o] = 255; data[o + 1] = 0; data[o + 2] = 255; data[o + 3] = 255;
        }
      }
    }
  }
  return { size, tileSize, grid: TILE_GRID, count: TILE_COUNT, data };
}

/**
 * Режет атлас на отдельные слои (для TEXTURE_2D_ARRAY в WebGL2):
 * без bleeding между тайлами и с честными мип-уровнями.
 * @returns {Uint8Array[]} TILE_COUNT слоёв по tileSize*tileSize*4 байт
 */
function splitLayers(atlas) {
  const { size, tileSize } = atlas;
  const layers = [];
  for (let t = 0; t < TILE_COUNT; t++) {
    const col = t % TILE_GRID;
    const row = Math.floor(t / TILE_GRID);
    const out = new Uint8Array(tileSize * tileSize * 4);
    const rowBytes = tileSize * 4;
    for (let y = 0; y < tileSize; y++) {
      const src = ((row * tileSize + y) * size + col * tileSize) * 4;
      out.set(atlas.data.subarray(src, src + rowBytes), y * rowBytes);
    }
    layers.push(out);
  }
  return layers;
}

/** UV-прямоугольник тайла: [u0, v0, u1, v1] с крошечным инсетом от bleeding. */
function tileRect(t, inset = 0.0015) {
  const col = t % TILE_GRID;
  const row = Math.floor(t / TILE_GRID);
  const s = 1 / TILE_GRID;
  return [col * s + inset, row * s + inset, (col + 1) * s - inset, (row + 1) * s - inset];
}

if (typeof module !== 'undefined' && module.exports) {
  module.exports = { buildAtlas, splitLayers, tileRect, T, TILE_GRID, TILE_COUNT };
}
