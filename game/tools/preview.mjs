// Софтверный 3D-растеризатор кадра: повторяет математику шейдеров
// (game/web/game.js) на CPU, чтобы посмотреть, что игра рисует, без GPU.
// Заливка земли лучом, модели с z-буфером и атласом, билборды, декали.
// Запуск: node game/tools/preview.mjs [кадров-подготовки] [файл.png]
//   PW/PH — размер, WEAPON — оружие бота (0..7), SEED — сид.
import fs from 'node:fs';
import zlib from 'node:zlib';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';

const require = createRequire(import.meta.url);
const here = path.dirname(fileURLToPath(import.meta.url));
const { buildAtlas, splitLayers } = require(path.resolve(here, '../web/textures.js'));

const wasmPath = path.resolve(here, '../rust/target/wasm32-unknown-unknown/release/megamesivo.wasm');
const bytes = fs.readFileSync(wasmPath);
const { instance } = await WebAssembly.instantiate(bytes, { env: { js_sfx: () => {} } });
const E = instance.exports;

const W = Number(process.env.PW || 960);
const H = Number(process.env.PH || 540);
const warm = Number(process.argv[2] || 1800);
const outFile = process.argv[3] || path.resolve(here, 'preview.png');
const WEAPON = Number(process.env.WEAPON || 2);
const SEED = Number(process.env.SEED || 2024);
const HORDE = Number(process.env.HORDE || 2400);

const FOG = [0.048, 0.026, 0.036];
const LIGHT = norm3([0.42, 0.82, 0.38]);
const VSTRIDE = 10;
const INST_STRIDE = 11;
const BIL_STRIDE = 10;
const DECAL_STRIDE = 9;

function norm3(a) {
  const l = Math.hypot(a[0], a[1], a[2]) || 1;
  return [a[0] / l, a[1] / l, a[2] / l];
}

/* ───────────────────────── атлас → 16 слоёв с мип-уровнями ───────────────────────── */

const atlas = buildAtlas(512);
const TS = atlas.tileSize;
const layers = splitLayers(atlas);
const mips = layers.map((l) => {
  const out = [{ size: TS, data: l }];
  let cur = l;
  let size = TS;
  while (size > 1) {
    const half = size >> 1;
    const nxt = new Uint8Array(half * half * 4);
    for (let y = 0; y < half; y++) {
      for (let x = 0; x < half; x++) {
        for (let c = 0; c < 4; c++) {
          const i00 = ((y * 2) * size + x * 2) * 4 + c;
          const i10 = ((y * 2) * size + x * 2 + 1) * 4 + c;
          const i01 = ((y * 2 + 1) * size + x * 2) * 4 + c;
          const i11 = ((y * 2 + 1) * size + x * 2 + 1) * 4 + c;
          nxt[(y * half + x) * 4 + c] = (cur[i00] + cur[i10] + cur[i01] + cur[i11]) >> 2;
        }
      }
    }
    out.push({ size: half, data: nxt });
    cur = nxt;
    size = half;
  }
  return out;
});

// sample(layer, u, v, lod) — билинейно с REPEAT и мип-уровнем
function sample(layer, u, v, lod, out) {
  const lv = mips[layer];
  let level = lod | 0;
  if (level >= lv.length) level = lv.length - 1;
  if (level < 0) level = 0;
  const { size, data } = lv[level];
  let fx = u * size - 0.5;
  let fy = v * size - 0.5;
  let x0 = Math.floor(fx);
  let y0 = Math.floor(fy);
  const tx = fx - x0;
  const ty = fy - y0;
  x0 = ((x0 % size) + size) % size;
  y0 = ((y0 % size) + size) % size;
  const x1 = (x0 + 1) % size;
  const y1 = (y0 + 1) % size;
  const i00 = (y0 * size + x0) * 4;
  const i10 = (y0 * size + x1) * 4;
  const i01 = (y1 * size + x0) * 4;
  const i11 = (y1 * size + x1) * 4;
  const w00 = (1 - tx) * (1 - ty);
  const w10 = tx * (1 - ty);
  const w01 = (1 - tx) * ty;
  const w11 = tx * ty;
  for (let c = 0; c < 4; c++) {
    out[c] =
      (data[i00 + c] * w00 + data[i10 + c] * w10 + data[i01 + c] * w01 + data[i11 + c] * w11) / 255;
  }
  return out;
}

/* ───────────────────────── бот: подготовка состояния ───────────────────────── */

E.vt_init(SEED);
E.vt_resize(W, H);
E.vt_set_max_enemies(HORDE);
E.vt_set_weapon(WEAPON);

const f32 = (ptr, len) => new Float32Array(E.memory.buffer, ptr, len);
const hud = () => f32(E.vt_hud_ptr(), 32);

function aimPixels() {
  const cam = f32(E.vt_cam_ptr(), 32);
  const vp = f32(E.vt_vp_ptr(), 16);
  const dx = E.vt_dev_nearest_dx();
  const dy = E.vt_dev_nearest_dy();
  const dist = Math.hypot(dx, dy);
  const tx = dist < 60 ? E.vt_dev_far_dx() : dx;
  const ty = dist < 60 ? E.vt_dev_far_dy() : dy;
  const px = cam[17] + tx;
  const pz = cam[19] + ty;
  const cx = vp[0] * px + vp[8] * pz + vp[12];
  const cy = vp[1] * px + vp[9] * pz + vp[13];
  const cw = vp[3] * px + vp[11] * pz + vp[15];
  if (!(cw > 1)) return { mx: 0, my: 140, dist };
  return { mx: ((cx / cw) * W) / 2, my: (-(cy / cw) * H) / 2, dist };
}

let deaths = 0;
for (let f = 0; f < warm; f++) {
  const h = hud();
  if (h[9] > 0.5) {
    deaths++;
    E.vt_restart(SEED + f * 7);
    E.vt_set_max_enemies(HORDE);
    E.vt_set_weapon(WEAPON);
    E.vt_step(1 / 60, 0, 0, 0);
    continue;
  }
  const dx = E.vt_dev_nearest_dx();
  const dy = E.vt_dev_nearest_dy();
  const { mx, my, dist } = aimPixels();
  let input = 16;
  if (dist < 280) {
    input |= dy > 0 ? 1 : 2;
    input |= dx > 0 ? 4 : 8;
    if (f % 90 === 0) input |= 64;
  } else {
    input |= dy > 0 ? 2 : 1;
    input |= dx > 0 ? 8 : 4;
  }
  if (h[2] >= 1) input |= 128;
  E.vt_step(1 / 60, input, mx, my);
}

/* ───────────────────────── кадр ───────────────────────── */

const cam = f32(E.vt_cam_ptr(), 32);
const vp = f32(E.vt_vp_ptr(), 16);
const eye = [cam[0], cam[1], cam[2]];
const fwd = [cam[8], cam[9], cam[10]];
const right = [cam[11], cam[12], cam[13]];
const up = [cam[14], cam[15], cam[16]];
const tanFov = Math.tan(cam[3] * 0.5);
const aspect = W / H;
const fogNear = cam[4];
const fogFar = cam[5];
const arena = cam[20];
const time = cam[21];

const col = new Float32Array(W * H * 3);
const dep = new Float32Array(W * H).fill(1e9);
const texel = new Float32Array(4);

function writePx(i, r, g, b) {
  col[i] = r;
  col[i + 1] = g;
  col[i + 2] = b;
}

/* ── земля: луч на пиксель ── */
const t0 = Date.now();
for (let y = 0; y < H; y++) {
  const ndcY = 1 - (2 * (y + 0.5)) / H;
  for (let x = 0; x < W; x++) {
    const ndcX = (2 * (x + 0.5)) / W - 1;
    const dx = fwd[0] + right[0] * ndcX * tanFov * aspect + up[0] * ndcY * tanFov;
    const dy = fwd[1] + right[1] * ndcX * tanFov * aspect + up[1] * ndcY * tanFov;
    const dz = fwd[2] + right[2] * ndcX * tanFov * aspect + up[2] * ndcY * tanFov;
    const l = Math.hypot(dx, dy, dz) || 1;
    const py = dy / l;
    const i3 = (y * W + x) * 3;
    if (py > -0.015) {
      writePx(i3, FOG[0], FOG[1], FOG[2]);
      continue;
    }
    const t = -eye[1] / py;
    const wx = eye[0] + (dx / l) * t;
    const wz = eye[2] + (dz / l) * t;
    const r = Math.hypot(wx, wz);

    sample(6, wx / 300, wz / 300, 0, texel);
    let cr = texel[0];
    let cg = texel[1];
    let cb = texel[2];
    const rx2 = (wx * 0.82 - wz * 0.57) / 133;
    const rz2 = (wx * 0.57 + wz * 0.82) / 133;
    sample(6, rx2, rz2, 0, texel);
    cr += (texel[0] - cr) * 0.42;
    cg += (texel[1] - cg) * 0.42;
    cb += (texel[2] - cb) * 0.42;
    sample(11, wx / 82, wz / 82, 1, texel);
    cr += (texel[0] - cr) * 0.26;
    cg += (texel[1] - cg) * 0.26;
    cb += (texel[2] - cb) * 0.26;

    sample(7, wx / 760, wz / 760, 2, texel);
    let bmask = texel[3] * 0.9;
    sample(14, wx / 210, wz / 210, 1, texel);
    bmask = Math.min(1, bmask + texel[3] * 0.35);
    const k = bmask * 0.5;
    cr += (cr * 0.48 + 0.13 - cr) * k;
    cg += (cg * 0.48 + 0.015 - cg) * k;
    cb += (cb * 0.48 + 0.02 - cb) * k;

    const edge = smoothstep(arena - 60, arena + 140, r);
    cr *= 1 - edge * 0.86;
    cg *= 1 - edge * 0.86;
    cb *= 1 - edge * 0.86;
    const pulse = 0.5 + 0.5 * Math.sin(time * 1.7 - r * 0.004);
    const e = edge * (0.35 + pulse * 0.65);
    cr += 0.2 * e;
    cg += 0.03 * e;
    cb += 0.05 * e;

    const fog = Math.min(1, Math.max(0, (t - 1500) / 5200)) * 0.9;
    cr += (FOG[0] - cr) * fog;
    cg += (FOG[1] - cg) * fog;
    cb += (FOG[2] - cb) * fog;

    const vig = 1 - 0.22 * (ndcX * ndcX + ndcY * ndcY);
    writePx(i3, cr * vig, cg * vig, cb * vig);
    dep[y * W + x] = t;
  }
}

function fract(v) {
  return v - Math.floor(v);
}
function smoothstep(a, b, x) {
  const t = Math.min(1, Math.max(0, (x - a) / (b - a || 1e-6)));
  return t * t * (3 - 2 * t);
}

/* ── проекция ── */
function project(x, y, z) {
  const cx = vp[0] * x + vp[4] * y + vp[8] * z + vp[12];
  const cy = vp[1] * x + vp[5] * y + vp[9] * z + vp[13];
  const cw = vp[3] * x + vp[7] * y + vp[11] * z + vp[15];
  if (!(cw > 0.5)) return null;
  const invw = 1 / cw;
  return {
    x: (cx * invw * 0.5 + 0.5) * W,
    y: (0.5 - cy * invw * 0.5) * H,
    iw: invw,
  };
}

let trisDrawn = 0;
let fragsDrawn = 0;

/* растеризация треугольника с перспективно-корректными UV */
function triangle(p0, p1, p2, uv0, uv1, uv2, layer, nx, ny, nz, tintR, tintG, tintB, mode, tintA = 1) {
  const additive = mode === 'glow';
  const blended = mode === 'bil';
  const area = (p1.x - p0.x) * (p2.y - p0.y) - (p1.y - p0.y) * (p2.x - p0.x);
  if (Math.abs(area) < 1e-7) return;
  const minX = Math.max(0, Math.floor(Math.min(p0.x, p1.x, p2.x)));
  const maxX = Math.min(W - 1, Math.ceil(Math.max(p0.x, p1.x, p2.x)));
  const minY = Math.max(0, Math.floor(Math.min(p0.y, p1.y, p2.y)));
  const maxY = Math.min(H - 1, Math.ceil(Math.max(p0.y, p1.y, p2.y)));
  if (maxX < minX || maxY < minY) return;
  const inv = 1 / area;
  const ax = p0.x;
  const ay = p0.y;
  const bx = p1.x - ax;
  const by = p1.y - ay;
  const cx2 = p2.x - ax;
  const cy2 = p2.y - ay;

  // ламберт по грани + отскок от земли
  const diff = Math.max(0, nx * LIGHT[0] + ny * LIGHT[1] + nz * LIGHT[2]);
  const amb = 0.3 + 0.22 * Math.max(0, ny);
  const rim = Math.pow(1 - Math.min(1, Math.max(0, nx * LIGHT[0] + ny * LIGHT[1] + nz * LIGHT[2])), 2.5) * 0.35;
  const lightK = amb + diff * 1.05 + rim * (additive ? 0 : 1);
  const bounce = additive ? 0 : 0.3 * (1 - Math.min(1, Math.max(0, p0.y / 260)));

  trisDrawn++;
  for (let y = minY; y <= maxY; y++) {
    const py = y + 0.5;
    for (let x = minX; x <= maxX; x++) {
      const px = x + 0.5;
      const rx = px - ax;
      const ry = py - ay;
      const wb = (rx * cy2 - ry * cx2) * inv;
      const wc = (bx * ry - by * rx) * inv;
      const wa = 1 - wb - wc;
      if (wa < 0 || wb < 0 || wc < 0) continue;
      const iw = wa * p0.iw + wb * p1.iw + wc * p2.iw;
      if (iw <= 0) continue;
      const d = 1 / iw;
      const idx = y * W + x;
      if (d >= dep[idx]) continue;
      const uu = (wa * uv0[0] * p0.iw + wb * uv1[0] * p1.iw + wc * uv2[0] * p2.iw) * d;
      const vv = (wa * uv0[1] * p0.iw + wb * uv1[1] * p1.iw + wc * uv2[1] * p2.iw) * d;
      sample(layer, uu, vv, 1, texel);
      const a = texel[3];
      if (additive) {
        if (a < 0.02) continue;
        const i3 = idx * 3;
        col[i3] += texel[0] * tintR * a * tintA;
        col[i3 + 1] += texel[1] * tintG * a * tintA;
        col[i3 + 2] += texel[2] * tintB * a * tintA;
        fragsDrawn++;
        continue;
      }
      if (blended) {
        const alpha = a * tintA;
        if (alpha < 0.01) continue;
        const i3 = idx * 3;
        col[i3] += (texel[0] * tintR - col[i3]) * alpha;
        col[i3 + 1] += (texel[1] * tintG - col[i3 + 1]) * alpha;
        col[i3 + 2] += (texel[2] * tintB - col[i3 + 2]) * alpha;
        fragsDrawn++;
        continue;
      }
      if (a < 0.4) continue;
      const fog = Math.min(1, Math.max(0, (d - fogNear) / (fogFar - fogNear))) * 0.92;
      const i3 = idx * 3;
      let r = texel[0] * tintR * (lightK + bounce);
      let g = texel[1] * tintG * (lightK + bounce * 0.17);
      let b = texel[2] * tintB * (lightK + bounce * 0.12);
      r += (FOG[0] - r) * fog;
      g += (FOG[1] - g) * fog;
      b += (FOG[2] - b) * fog;
      col[i3] = r;
      col[i3 + 1] = g;
      col[i3 + 2] = b;
      dep[idx] = d;
      fragsDrawn++;
    }
  }
}

/* ── декали: лужи крови и тени ── */
function quadDecal(x, z, size, rot, layer, r, g, b, a) {
  const c = Math.cos(rot);
  const s = Math.sin(rot);
  const corners = [
    [-0.5, -0.5],
    [0.5, -0.5],
    [-0.5, 0.5],
    [0.5, 0.5],
  ];
  const world = corners.map(([qx, qy]) => {
    const ox = (qx * c - qy * s) * size;
    const oz = (qx * s + qy * c) * size;
    return project(x + ox, 0.5, z + oz);
  });
  const uvs = corners.map(([qx, qy]) => [qx + 0.5, qy + 0.5]);
  const idx = [0, 1, 2, 2, 1, 3];
  for (let i = 0; i < 6; i += 3) {
    const p0 = world[idx[i]];
    const p1 = world[idx[i + 1]];
    const p2 = world[idx[i + 2]];
    if (!p0 || !p1 || !p2) continue;
    decalTri(p0, p1, p2, uvs[idx[i]], uvs[idx[i + 1]], uvs[idx[i + 2]], layer, r, g, b, a);
  }
}

function decalTri(p0, p1, p2, uv0, uv1, uv2, layer, tr, tg, tb, ta) {
  const area = (p1.x - p0.x) * (p2.y - p0.y) - (p1.y - p0.y) * (p2.x - p0.x);
  if (Math.abs(area) < 1e-7) return;
  const minX = Math.max(0, Math.floor(Math.min(p0.x, p1.x, p2.x)));
  const maxX = Math.min(W - 1, Math.ceil(Math.max(p0.x, p1.x, p2.x)));
  const minY = Math.max(0, Math.floor(Math.min(p0.y, p1.y, p2.y)));
  const maxY = Math.min(H - 1, Math.ceil(Math.max(p0.y, p1.y, p2.y)));
  const inv = 1 / area;
  const ax = p0.x;
  const ay = p0.y;
  const bx = p1.x - ax;
  const by = p1.y - ay;
  const cx2 = p2.x - ax;
  const cy2 = p2.y - ay;
  for (let y = minY; y <= maxY; y++) {
    for (let x = minX; x <= maxX; x++) {
      const rx = x + 0.5 - ax;
      const ry = y + 0.5 - ay;
      const wb = (rx * cy2 - ry * cx2) * inv;
      const wc = (bx * ry - by * rx) * inv;
      const wa = 1 - wb - wc;
      if (wa < 0 || wb < 0 || wc < 0) continue;
      const iw = wa * p0.iw + wb * p1.iw + wc * p2.iw;
      if (iw <= 0) continue;
      const d = 1 / iw;
      const idx = y * W + x;
      if (d >= dep[idx]) continue;
      const uu = (wa * uv0[0] * p0.iw + wb * uv1[0] * p1.iw + wc * uv2[0] * p2.iw) * d;
      const vv = (wa * uv0[1] * p0.iw + wb * uv1[1] * p1.iw + wc * uv2[1] * p2.iw) * d;
      sample(layer, uu, vv, 1, texel);
      const a = texel[3] * ta;
      if (a < 0.01) continue;
      const i3 = idx * 3;
      const sr = texel[0] * tr;
      const sg = texel[1] * tg;
      const sb = texel[2] * tb;
      col[i3] += (sr - col[i3]) * a;
      col[i3 + 1] += (sg - col[i3 + 1]) * a;
      col[i3 + 2] += (sb - col[i3 + 2]) * a;
    }
  }
}

const decalN = E.vt_decal_len();
if (decalN > 0) {
  const v = f32(E.vt_decal_ptr(), decalN * DECAL_STRIDE);
  for (let k = 0; k < decalN; k++) {
    const o = k * DECAL_STRIDE;
    quadDecal(v[o], v[o + 1], v[o + 2], v[o + 3], v[o + 4], v[o + 5], v[o + 6], v[o + 7], v[o + 8]);
  }
}

/* ── модели ── */
const meshCount = E.vt_mesh_count();
const meshes = [];
for (let i = 0; i < meshCount; i++) {
  const vlen = E.vt_mesh_verts_len(i);
  const ilen = E.vt_mesh_idx_len(i);
  meshes.push({
    verts: f32(E.vt_mesh_verts_ptr(i), vlen * VSTRIDE).slice(),
    idx: new Uint16Array(E.memory.buffer, E.vt_mesh_idx_ptr(i), ilen).slice(),
    vlen,
  });
}

const TAU = Math.PI * 2;
let modelTris = 0;

for (let mi = 0; mi < meshCount; mi++) {
  const n = E.vt_inst_len(mi);
  if (n <= 0) continue;
  const inst = f32(E.vt_inst_ptr(mi), n * INST_STRIDE);
  const mesh = meshes[mi];
  const verts = mesh.verts;
  const idx = mesh.idx;

  for (let k = 0; k < n; k++) {
    const o = k * INST_STRIDE;
    const ix = inst[o];
    const iy = inst[o + 1];
    const iz = inst[o + 2];
    const yaw = inst[o + 3];
    const scale = inst[o + 4];
    const phase = inst[o + 5];
    const amp = inst[o + 6];
    const tr = inst[o + 7];
    const tg = inst[o + 8];
    const tb = inst[o + 9];
    const cyaw = Math.cos(yaw);
    const syaw = Math.sin(yaw);
    const swing = Math.sin(phase * TAU) * amp;
    const csw = Math.cos(swing);
    const ssw = Math.sin(swing);

    // мир: вершина → камера
    const out = new Array(mesh.vlen);
    for (let vi = 0; vi < mesh.vlen; vi++) {
      const p = vi * VSTRIDE;
      let px = verts[p] * scale;
      let py = verts[p + 1] * scale;
      const pz = verts[p + 2] * scale;
      let nx = verts[p + 3];
      let ny = verts[p + 4];
      const nz = verts[p + 5];
      const side = verts[p + 8];
      if (Math.abs(side) > 0.001) {
        const hinge = verts[p + 9] * scale;
        const ang = swing * side;
        const c = Math.cos(ang);
        const s = Math.sin(ang);
        const oy = py - hinge;
        const nxp = px * c - oy * s;
        py = hinge + px * s + oy * c;
        px = nxp;
        const nnx = nx * c - ny * s;
        ny = nx * s + ny * c;
        nx = nnx;
      }
      const wx = ix + px * cyaw - pz * syaw;
      const wy = iy + py;
      const wz = iz + px * syaw + pz * cyaw;
      const wnx = nx * cyaw - nz * syaw;
      const wny = ny;
      const wnz = nx * syaw + nz * cyaw;
      // UV модели заданы в координатах атласа (4×4) → слой + локальный uv
      const au = verts[p + 6] * 4;
      const av = verts[p + 7] * 4;
      const fl = Math.floor(au);
      const fv = Math.floor(av);
      out[vi] = {
        n: [wnx, wny, wnz],
        uv: [au - fl, av - fv],
        layer: fv * 4 + fl,
        p: project(wx, wy, wz),
      };
    }

    for (let t = 0; t < idx.length; t += 3) {
      const a = out[idx[t]];
      const b = out[idx[t + 1]];
      const c = out[idx[t + 2]];
      if (!a.p || !b.p || !c.p) continue;
      const layer = Math.min(15, Math.max(0, a.layer));
      const nx = a.n[0] + b.n[0] + c.n[0];
      const ny = a.n[1] + b.n[1] + c.n[1];
      const nz = a.n[2] + b.n[2] + c.n[2];
      const nl = Math.hypot(nx, ny, nz) || 1;
      triangle(a.p, b.p, c.p, a.uv, b.uv, c.uv, layer, nx / nl, ny / nl, nz / nl, tr, tg, tb, 'model');
      modelTris++;
    }
  }
}

/* ── билборды ── */
function billboards(ptr, count, additive) {
  if (count <= 0) return;
  const v = f32(ptr, count * BIL_STRIDE);
  const corners = [
    [-0.5, -0.5],
    [0.5, -0.5],
    [-0.5, 0.5],
    [0.5, 0.5],
  ];
  const order = [0, 1, 2, 2, 1, 3];
  for (let k = 0; k < count; k++) {
    const o = k * BIL_STRIDE;
    const px = v[o];
    const py = v[o + 1];
    const pz = v[o + 2];
    const size = v[o + 3];
    const rot = v[o + 4];
    const tile = v[o + 5];
    const cr = v[o + 6];
    const cg = v[o + 7];
    const cb = v[o + 8];
    const ca = v[o + 9];
    const c = Math.cos(rot);
    const s = Math.sin(rot);
    const proj = [];
    const uvs = [];
    const flat = tile > 98.5 ? 0.13 : 1.0;
    for (const [qx, qy] of corners) {
      const lx = (qx * c - qy * s) * size;
      const ly = (qx * s + qy * c) * size * flat;
      const wx = px + right[0] * lx + up[0] * ly;
      const wy = py + right[1] * lx + up[1] * ly;
      const wz = pz + right[2] * lx + up[2] * ly;
      proj.push(project(wx, wy, wz));
      uvs.push([qx + 0.5, qy + 0.5]);
    }
    for (let t = 0; t < 6; t += 3) {
      const p0 = proj[order[t]];
      const p1 = proj[order[t + 1]];
      const p2 = proj[order[t + 2]];
      if (!p0 || !p1 || !p2) continue;
      if (tile > 98.5) {
        solidTri(p0, p1, p2, cr, cg, cb, ca, additive);
      } else {
        triangle(
          p0, p1, p2, uvs[order[t]], uvs[order[t + 1]], uvs[order[t + 2]],
          tile, 0, 1, 0, cr, cg, cb, additive ? 'glow' : 'bil', ca,
        );
      }
    }
  }
}

function solidTri(p0, p1, p2, cr, cg, cb, ca, additive) {
  const area = (p1.x - p0.x) * (p2.y - p0.y) - (p1.y - p0.y) * (p2.x - p0.x);
  if (Math.abs(area) < 1e-7) return;
  const minX = Math.max(0, Math.floor(Math.min(p0.x, p1.x, p2.x)));
  const maxX = Math.min(W - 1, Math.ceil(Math.max(p0.x, p1.x, p2.x)));
  const minY = Math.max(0, Math.floor(Math.min(p0.y, p1.y, p2.y)));
  const maxY = Math.min(H - 1, Math.ceil(Math.max(p0.y, p1.y, p2.y)));
  const inv = 1 / area;
  const ax = p0.x;
  const ay = p0.y;
  const bx = p1.x - ax;
  const by = p1.y - ay;
  const cx2 = p2.x - ax;
  const cy2 = p2.y - ay;
  for (let y = minY; y <= maxY; y++) {
    for (let x = minX; x <= maxX; x++) {
      const rx = x + 0.5 - ax;
      const ry = y + 0.5 - ay;
      const wb = (rx * cy2 - ry * cx2) * inv;
      const wc = (bx * ry - by * rx) * inv;
      const wa = 1 - wb - wc;
      if (wa < 0 || wb < 0 || wc < 0) continue;
      const iw = wa * p0.iw + wb * p1.iw + wc * p2.iw;
      if (iw <= 0) continue;
      const d = 1 / iw;
      const idx = y * W + x;
      if (d >= dep[idx]) continue;
      const i3 = idx * 3;
      if (additive) {
        col[i3] += cr * ca;
        col[i3 + 1] += cg * ca;
        col[i3 + 2] += cb * ca;
      } else {
        col[i3] += (cr - col[i3]) * ca;
        col[i3 + 1] += (cg - col[i3 + 1]) * ca;
        col[i3 + 2] += (cb - col[i3 + 2]) * ca;
      }
    }
  }
}

billboards(E.vt_bil_ptr(), E.vt_bil_len(), false);
billboards(E.vt_glow_ptr(), E.vt_glow_len(), true);

/* ───────────────────────── PNG (без зависимостей) ───────────────────────── */
function png(w, h, rgb) {
  const raw = Buffer.alloc((w * 3 + 1) * h);
  let o = 0;
  for (let y = 0; y < h; y++) {
    raw[o++] = 0;
    for (let x = 0; x < w; x++) {
      const i3 = (y * w + x) * 3;
      raw[o++] = Math.max(0, Math.min(255, Math.round(Math.pow(Math.max(0, rgb[i3]), 1 / 1.6) * 255)));
      raw[o++] = Math.max(0, Math.min(255, Math.round(Math.pow(Math.max(0, rgb[i3 + 1]), 1 / 1.6) * 255)));
      raw[o++] = Math.max(0, Math.min(255, Math.round(Math.pow(Math.max(0, rgb[i3 + 2]), 1 / 1.6) * 255)));
    }
  }
  const chunk = (type, data) => {
    const len = Buffer.alloc(4);
    len.writeUInt32BE(data.length);
    const body = Buffer.concat([Buffer.from(type, 'ascii'), data]);
    const crcTable =
      png.crcTable ||
      (png.crcTable = (() => {
        const t = new Int32Array(256);
        for (let n = 0; n < 256; n++) {
          let c2 = n;
          for (let k = 0; k < 8; k++) c2 = c2 & 1 ? 0xedb88320 ^ (c2 >>> 1) : c2 >>> 1;
          t[n] = c2;
        }
        return t;
      })());
    let crc = -1;
    for (let i = 0; i < body.length; i++) crc = crcTable[(crc ^ body[i]) & 0xff] ^ (crc >>> 8);
    const cb = Buffer.alloc(4);
    cb.writeUInt32BE((crc ^ -1) >>> 0);
    return Buffer.concat([len, body, cb]);
  };
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0);
  ihdr.writeUInt32BE(h, 4);
  ihdr[8] = 8;
  ihdr[9] = 2;
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw, { level: 6 })),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

fs.writeFileSync(outFile, png(W, H, col));
const hh = hud();
const ms = Date.now() - t0;
console.log(
  `кадр ${warm}: волна ${hh[3]}, врагов ${hh[8]}, убийств ${hh[4]}, смертей ${deaths}, ` +
    `счёт ${Math.round(hh[5])}`,
);
console.log(
  `растр: ${modelTris} тр. моделей, ${trisDrawn} тр. в буфере, ${(fragsDrawn / 1e6).toFixed(2)}M фрагментов, ${ms} мс`,
);
console.log(`камера ${eye.map((v) => v.toFixed(0)).join(',')} → ${outFile}`);
