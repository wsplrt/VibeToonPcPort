// Проверка ABI/данных, которые JS-хост отдаёт в WebGL2 (без GPU).
// Ловит NaN, битые нормали/UV/каналы анимации, разъехавшийся layout
// инстансов, поломанную матрицу камеры и рассинхрон прицела с камерой.
// Запуск: node game/tools/abi-check.mjs
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const wasmPath = path.resolve(here, '../rust/target/wasm32-unknown-unknown/release/megamesivo.wasm');
const bytes = fs.readFileSync(wasmPath);
const { instance } = await WebAssembly.instantiate(bytes, { env: { js_sfx: () => {} } });
const E = instance.exports;

const VSTRIDE = 10; // pos3 + normal3 + uv2 + anim2
const INST_STRIDE = 11; // pos3 + yaw + scale + phase + amp + rgba4
const BIL_STRIDE = 10; // pos3 + size + rot + tile + rgba4
const DECAL_STRIDE = 9; // x, z, size, rot, tile, rgba4

const W = 1600;
const H = 900;
E.vt_init(4242);
E.vt_resize(W, H);
E.vt_set_max_enemies(1500);

let bad = 0;
const fail = (m) => {
  if (bad++ < 12) console.log('  ! ' + m);
};
const f32 = (ptr, len) => new Float32Array(E.memory.buffer, ptr, len);
const unit = (x, y, z) => Math.hypot(x, y, z);

/* ─────────────────────── 1. меши: формат вершин ─────────────────────── */

const meshCount = E.vt_mesh_count();
let totalTris = 0;
let totalVerts = 0;
const meshInfo = [];
for (let i = 0; i < meshCount; i++) {
  const vlen = E.vt_mesh_verts_len(i);
  const ilen = E.vt_mesh_idx_len(i);
  if (vlen < 3) fail(`модель ${i}: вершин ${vlen}`);
  if (ilen < 3 || ilen % 3 !== 0) fail(`модель ${i}: индексов ${ilen}`);
  const v = f32(E.vt_mesh_verts_ptr(i), vlen * VSTRIDE);
  const idx = new Uint16Array(E.memory.buffer, E.vt_mesh_idx_ptr(i), ilen);
  let minY = Infinity;
  let maxY = -Infinity;
  let maxR = 0;
  for (let k = 0; k < vlen; k++) {
    const o = k * VSTRIDE;
    for (let j = 0; j < VSTRIDE; j++) {
      if (!Number.isFinite(v[o + j])) {
        fail(`модель ${i} вершина ${k}: не число в поле ${j}`);
        break;
      }
    }
    const nl = unit(v[o + 3], v[o + 4], v[o + 5]);
    if (Math.abs(nl - 1) > 0.02) fail(`модель ${i} вершина ${k}: нормаль ${nl.toFixed(3)}`);
    if (v[o + 6] < -0.001 || v[o + 6] > 1.001 || v[o + 7] < -0.001 || v[o + 7] > 1.001) {
      fail(`модель ${i} вершина ${k}: uv (${v[o + 6]},${v[o + 7]})`);
    }
    const ax = v[o + 8];
    if (Math.abs(ax - Math.round(ax)) > 1e-3 || Math.abs(ax) > 1.001) {
      fail(`модель ${i} вершина ${k}: anim.x=${ax}`);
    }
    if (v[o + 9] < -0.001) fail(`модель ${i} вершина ${k}: anim.y=${v[o + 9]}`);
    minY = Math.min(minY, v[o + 1]);
    maxY = Math.max(maxY, v[o + 1]);
    maxR = Math.max(maxR, Math.abs(v[o]), Math.abs(v[o + 2]));
  }
  for (let k = 0; k < ilen; k++) {
    if (idx[k] >= vlen) {
      fail(`модель ${i}: индекс ${idx[k]} >= ${vlen}`);
      break;
    }
  }
  totalTris += ilen / 3;
  totalVerts += vlen;
  meshInfo.push({ i, vlen, tris: ilen / 3, minY, maxY, maxR });
}

/* ─────────────────────── 2. матрица и базис камеры ─────────────────────── */

function checkCam(label) {
  const vp = f32(E.vt_vp_ptr(), 16);
  for (let i = 0; i < 16; i++) if (!Number.isFinite(vp[i])) fail(`${label}: vp[${i}] не число`);
  // нижняя строка VP = направление взгляда камеры → обязана быть единичной
  const bottom = Math.hypot(vp[3], vp[7], vp[11]);
  if (Math.abs(bottom - 1) > 0.01) fail(`${label}: нижняя строка VP не единичная (${bottom.toFixed(4)})`);

  const cam = f32(E.vt_cam_ptr(), 32);
  for (let i = 0; i < 23; i++) if (!Number.isFinite(cam[i])) fail(`${label}: cam[${i}] не число`);
  if (!(cam[1] > 200)) fail(`${label}: камера слишком низко (eye.y=${cam[1]})`);
  if (!(cam[5] > cam[4] && cam[4] > 100)) fail(`${label}: туман ${cam[4]}..${cam[5]}`);
  if (!(cam[3] > 0.2 && cam[3] < 1.6)) fail(`${label}: fov=${cam[3]}`);
  if (!(cam[20] > 500)) fail(`${label}: радиус арены ${cam[20]}`);

  const f = [cam[8], cam[9], cam[10]];
  const r = [cam[11], cam[12], cam[13]];
  const u = [cam[14], cam[15], cam[16]];
  for (const [name, a] of [['fwd', f], ['right', r], ['up', u]]) {
    const l = unit(a[0], a[1], a[2]);
    if (Math.abs(l - 1) > 0.01) fail(`${label}: базис ${name} не единичный (${l.toFixed(3)})`);
  }
  const dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
  if (Math.abs(dot(f, r)) > 0.02) fail(`${label}: fwd·right=${dot(f, r)}`);
  if (Math.abs(dot(f, u)) > 0.02) fail(`${label}: fwd·up=${dot(f, u)}`);
  if (Math.abs(dot(r, u)) > 0.02) fail(`${label}: right·up=${dot(r, u)}`);
  if (!(u[1] > 0.5)) fail(`${label}: up смотрит вниз (${u[1]})`);
  // right должен быть «вправо по экрану»: при взгляде на -Z это +X
  if (!(r[0] > 0)) fail(`${label}: right.x=${r[0]} (экран зеркален)`);
  return { vp, cam };
}

function project(vp, x, y, z) {
  const cx = vp[0] * x + vp[4] * y + vp[8] * z + vp[12];
  const cy = vp[1] * x + vp[5] * y + vp[9] * z + vp[13];
  const cw = vp[3] * x + vp[7] * y + vp[11] * z + vp[15];
  return { x: cx, y: cy, w: cw };
}

/* ─────────────────────── 3. прогон симуляции ─────────────────────── */

for (let f = 0; f < 900; f++) {
  const input = 16 | (f % 120 < 60 ? 1 : 2) | (f % 240 < 120 ? 8 : 0) | (f % 60 === 0 ? 64 : 0);
  E.vt_step(1 / 60, input, Math.cos(f * 0.02) * 300, Math.sin(f * 0.02) * 300);
}

const { vp, cam } = checkCam('после 900 кадров');

// камера должна смотреть на игрока: его точка ≈ центр кадра
const p = project(vp, cam[17], 0, cam[19]);
if (Math.abs(p.w) < 1) fail('игрок за камерой');
else {
  const nx = p.x / p.w;
  const ny = p.y / p.w;
  if (Math.abs(nx) > 0.25) fail(`игрок не в центре по X: ndc.x=${nx.toFixed(3)}`);
  if (Math.abs(ny) > 0.45) fail(`игрок не в центре по Y: ndc.y=${ny.toFixed(3)}`);
}

/* ─────────────────────── 4. прицел: камера ↔ мышь ─────────────────────── */

{
  // ближайший враг должен быть не «под носом», иначе прицел законно замирает
  // берём самого дальнего врага в пределах экрана: ближние сидят на игроке
  let dx = 0;
  let dy = 0;
  for (let k = 0; k < 60; k++) {
    dx = E.vt_dev_far_dx();
    dy = E.vt_dev_far_dy();
    if (Math.hypot(dx, dy) > 200) break;
    E.vt_step(1 / 120, 0, 0, 0);
  }
  const c2 = f32(E.vt_cam_ptr(), 32);
  const vp2 = f32(E.vt_vp_ptr(), 16);
  const px = c2[17] + dx;
  const pz = c2[19] + dy;
  const q = project(vp2, px, 0, pz);
  const mx = (q.x / q.w) * W * 0.5;
  const my = -(q.y / q.w) * H * 0.5; // экранная Y вниз
  E.vt_step(1 / 120, 0, mx, my);
  const aim = E.vt_dev_aim();
  const want = Math.atan2(dy, dx);
  let d = ((aim - want + Math.PI * 3) % (Math.PI * 2)) - Math.PI;
  d = Math.abs(d);
  if (d > 0.15) {
    fail(`прицел мимо: мышь → ${aim.toFixed(3)} рад, враг ${want.toFixed(3)} рад (Δ${d.toFixed(3)})`);
  } else {
    console.log(`прицел по камере: Δ${(d * 57.3).toFixed(2)}° (ok)`);
  }
}

/* ─────────────────────── 5. инстансы моделей ─────────────────────── */

let totalInst = 0;
const counts = [];
for (let i = 0; i < meshCount; i++) {
  const n = E.vt_inst_len(i);
  totalInst += n;
  counts.push(n);
  if (n === 0) continue;
  const v = f32(E.vt_inst_ptr(i), n * INST_STRIDE);
  const reach = cam[20] + 400;
  for (let k = 0; k < n; k++) {
    const o = k * INST_STRIDE;
    for (let j = 0; j < INST_STRIDE; j++) {
      if (!Number.isFinite(v[o + j])) {
        fail(`инстанс модели ${i}[${k}]: не число в поле ${j}`);
        break;
      }
    }
    const scale = v[o + 4];
    if (!(scale > 0.05 && scale < 10)) fail(`модель ${i}[${k}]: scale=${scale}`);
    const phase = v[o + 5];
    if (!(phase >= 0 && phase <= 1.0001)) fail(`модель ${i}[${k}]: phase=${phase}`);
    const amp = v[o + 6];
    if (!(amp >= -0.001 && amp <= 1.001)) fail(`модель ${i}[${k}]: amp=${amp}`);
    if (Math.abs(v[o]) > reach || Math.abs(v[o + 2]) > reach) {
      fail(`модель ${i}[${k}]: вне арены (${v[o].toFixed(0)},${v[o + 2].toFixed(0)})`);
    }
    if (v[o + 1] < -40 || v[o + 1] > 400) fail(`модель ${i}[${k}]: высота ${v[o + 1]}`);
    for (let j = 7; j < 11; j++) {
      if (v[o + j] < -0.001 || v[o + j] > 1.001) fail(`модель ${i}[${k}]: цвет[${j}] = ${v[o + j]}`);
    }
  }
}
if (totalInst === 0) fail('инстансов моделей нет');

/* ─────────────────────── 6. билборды и декали ─────────────────────── */

function checkBil(ptr, len, label) {
  if (len <= 0) return 0;
  const v = f32(ptr, len * BIL_STRIDE);
  for (let k = 0; k < len; k++) {
    const o = k * BIL_STRIDE;
    for (let j = 0; j < BIL_STRIDE; j++) {
      if (!Number.isFinite(v[o + j])) {
        fail(`${label}[${k}]: не число в поле ${j}`);
        break;
      }
    }
    if (v[o + 3] < 0) fail(`${label}[${k}]: размер ${v[o + 3]}`);
    const tile = v[o + 5];
    if (tile < -0.001 || (tile > 15.001 && Math.abs(tile - 99) > 0.001 && Math.abs(tile - 100) > 0.001)) {
      fail(`${label}[${k}]: тайл ${tile}`);
    }
    if (v[o + 9] < -0.001 || v[o + 9] > 1.001) fail(`${label}[${k}]: alpha ${v[o + 9]}`);
    if (v[o + 1] < -50 || v[o + 1] > 500) fail(`${label}[${k}]: высота ${v[o + 1]}`);
  }
  return len;
}

const bilN = checkBil(E.vt_bil_ptr(), E.vt_bil_len(), 'bil');
const glowN = checkBil(E.vt_glow_ptr(), E.vt_glow_len(), 'glow');

const decalN = E.vt_decal_len();
if (decalN > 0) {
  const v = f32(E.vt_decal_ptr(), decalN * DECAL_STRIDE);
  for (let k = 0; k < decalN; k++) {
    const o = k * DECAL_STRIDE;
    for (let j = 0; j < DECAL_STRIDE; j++) {
      if (!Number.isFinite(v[o + j])) {
        fail(`decal[${k}]: не число в поле ${j}`);
        break;
      }
    }
    if (v[o + 2] < 0) fail(`decal[${k}]: размер ${v[o + 2]}`);
    if (v[o + 4] < -0.001 || v[o + 4] > 15.001) fail(`decal[${k}]: тайл ${v[o + 4]}`);
    if (v[o + 8] < -0.001 || v[o + 8] > 1.001) fail(`decal[${k}]: alpha ${v[o + 8]}`);
  }
}

/* ─────────────────────── отчёт ─────────────────────── */

const hud = f32(E.vt_hud_ptr(), 32);
console.log(`\nмеши: ${meshCount} моделей, ${totalVerts} вершин, ${totalTris} треугольников`);
console.log('  ' + meshInfo.map((m) => `${m.i}:${m.tris}тр/${m.maxY.toFixed(0)}в`).join(' '));
console.log(`инстансы моделей: ${totalInst} (по моделям: ${counts.join(',')})`);
console.log(`билборды: ${bilN} обычных + ${glowN} аддитивных, декалей: ${decalN}`);
console.log(
  `камера: eye=(${cam[0].toFixed(0)},${cam[1].toFixed(0)},${cam[2].toFixed(0)}) ` +
    `fov=${(cam[3] * 57.3).toFixed(1)}° туман ${cam[4].toFixed(0)}..${cam[5].toFixed(0)}`,
);
console.log(
  `hud: hp=${hud[0].toFixed(0)}/${hud[1].toFixed(0)} волна=${hud[3]} убийств=${hud[4]} ` +
    `врагов=${hud[8]} пуль=${hud[17]} частиц=${hud[18]}`,
);
console.log(bad === 0 ? '\nABI 3D OK: мусора нет' : `\nПРОБЛЕМ: ${bad}`);
process.exit(bad === 0 ? 0 : 1);
