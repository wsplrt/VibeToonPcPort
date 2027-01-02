// Headless-проверка ядра и бенчмарк орды: гоняет симуляцию без GPU.
// Запуск: node game/tools/sim-check.mjs [frames] [horde]
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const wasmPath = path.resolve(here, '../rust/target/wasm32-unknown-unknown/release/megamesivo.wasm');
const bytes = fs.readFileSync(wasmPath);

let sfxCount = 0;
const imports = { env: { js_sfx: () => { sfxCount++; } } };
const { instance } = await WebAssembly.instantiate(bytes, imports);
const E = instance.exports;

const frames = Number(process.argv[2] || 12000);
const horde = Number(process.argv[3] || 0);
const dt = 1 / 60;

E.vt_init(12345);
E.vt_resize(1600, 900);

if (horde > 0) {
  E.vt_dev_set_wave(38);
  E.vt_set_max_enemies(horde + 200);
  E.vt_dev_spawn(horde);
}

const hud = () => new Float32Array(E.memory.buffer, E.vt_hud_ptr(), 32);
const instTotal = () => {
  let n = 0;
  for (let i = 0; i < E.vt_mesh_count(); i++) n += E.vt_inst_len(i);
  return n + E.vt_bil_len() + E.vt_glow_len();
};
console.log(`старт: волна ${hud()[3]}, врагов ${hud()[8]}`);

let worst = 0;
let worstFrame = 0;
let sum = 0;
let maxEnemies = 0;
let maxInst = 0;
const hist = [];

// бот целится мышью в ближайшего врага через матрицу камеры (как живой игрок)
function aimPixels() {
  const cam = new Float32Array(E.memory.buffer, E.vt_cam_ptr(), 32);
  const vp = new Float32Array(E.memory.buffer, E.vt_vp_ptr(), 16);
  const dx = E.vt_dev_nearest_dx();
  const dy = E.vt_dev_nearest_dy();
  const px = cam[17] + dx;
  const pz = cam[19] + dy;
  const cx = vp[0] * px + vp[8] * pz + vp[12];
  const cy = vp[1] * px + vp[9] * pz + vp[13];
  const cw = vp[3] * px + vp[11] * pz + vp[15];
  if (!(cw > 1)) return [0, 120];
  return [((cx / cw) * 1600) / 2, (-(cy / cw) * 900) / 2];
}

let deaths = 0;
for (let f = 0; f < frames; f++) {
  const h0 = hud();
  if (h0[9] > 0.5) {
    deaths++;
    E.vt_restart(1 + f);
    E.vt_step(dt, 0, 0, 0);
  }
  const dxn = E.vt_dev_nearest_dx();
  const dyn = E.vt_dev_nearest_dy();
  const dist = Math.hypot(dxn, dyn);
  // бежим от ближнего врага, иногда вбок
  const input =
    16 |
    (dyn > 30 ? 1 : dyn < -30 ? 2 : 0) |
    (dxn > 30 ? 4 : dxn < -30 ? 8 : 0) |
    (f % 210 === 0 ? 64 : 0);
  if (f % 2400 === 0) E.vt_cycle_weapon(1);
  const [mx, my] = aimPixels();
  const a = performance.now();
  if (dist < 0.001) E.vt_step(dt, input, 0, 120);
  else E.vt_step(dt, input, mx, my);
  const ms = performance.now() - a;
  sum += ms; hist.push(ms);
  if (ms > worst) { worst = ms; worstFrame = f; }
  const h = hud();
  maxEnemies = Math.max(maxEnemies, h[8]);
  maxInst = Math.max(maxInst, instTotal());
}

hist.sort((x, y) => x - y);
const p = (q) => hist[Math.min(hist.length - 1, Math.floor(hist.length * q))];
const h = hud();
console.log(`wasm: ${(bytes.length / 1024).toFixed(1)} KB  кадров: ${frames}`);
console.log(`CPU кадра, ms: среднее ${(sum / frames).toFixed(2)}  p50 ${p(0.5).toFixed(2)}  p95 ${p(0.95).toFixed(2)}  p99 ${p(0.99).toFixed(2)}  макс ${worst.toFixed(2)} (кадр ${worstFrame})`);
console.log(`макс. врагов ${maxEnemies}, макс. инстансов/кадр ${maxInst}`);
console.log(`волна ${h[3]}, убийств ${h[4]}, счёт ${Math.round(h[5])}, hp ${h[0].toFixed(0)}/${h[1].toFixed(0)}, gameover ${h[9]}`);
console.log(`сейчас: врагов ${h[8]}, пуль ${h[17]}, частиц ${h[18]}, рисуемых инстансов ${instTotal()}`);
console.log(`sfx-вызовов: ${sfxCount}, смертей ${deaths}`);
