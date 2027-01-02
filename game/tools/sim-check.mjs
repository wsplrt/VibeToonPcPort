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

const hud = () => new Float32Array(E.memory.buffer, E.vt_hud_ptr(), 24);
console.log(`старт: волна ${hud()[3]}, врагов ${hud()[8]}`);

let worst = 0;
let worstFrame = 0;
let sum = 0;
let maxEnemies = 0;
let maxInst = 0;
const hist = [];

for (let f = 0; f < frames; f++) {
  const t = f * dt;
  const ang = t * 0.7;
  const input =
    16 |
    (Math.sin(ang * 3) > 0.4 ? 2 : 0) |
    (Math.sin(ang * 3) < -0.4 ? 1 : 0) |
    (Math.cos(ang * 2) > 0.4 ? 8 : 0) |
    (Math.cos(ang * 2) < -0.4 ? 4 : 0) |
    (f % 300 === 0 ? 64 : 0);
  if (f % 2400 === 0) E.vt_cycle_weapon(1);
  const a = performance.now();
  E.vt_step(dt, input, Math.cos(ang) * 380, Math.sin(ang) * 380);
  const ms = performance.now() - a;
  sum += ms; hist.push(ms);
  if (ms > worst) { worst = ms; worstFrame = f; }
  const h = hud();
  maxEnemies = Math.max(maxEnemies, h[8]);
  maxInst = Math.max(maxInst, E.vt_inst_len() + E.vt_glow_len());
}

hist.sort((x, y) => x - y);
const p = (q) => hist[Math.min(hist.length - 1, Math.floor(hist.length * q))];
const h = hud();
console.log(`wasm: ${(bytes.length / 1024).toFixed(1)} KB  кадров: ${frames}`);
console.log(`CPU кадра, ms: среднее ${(sum / frames).toFixed(2)}  p50 ${p(0.5).toFixed(2)}  p95 ${p(0.95).toFixed(2)}  p99 ${p(0.99).toFixed(2)}  макс ${worst.toFixed(2)} (кадр ${worstFrame})`);
console.log(`макс. врагов ${maxEnemies}, макс. инстансов/кадр ${maxInst}`);
console.log(`волна ${h[3]}, убийств ${h[4]}, счёт ${Math.round(h[5])}, hp ${h[0].toFixed(0)}/${h[1].toFixed(0)}, gameover ${h[9]}`);
console.log(`сейчас: врагов ${h[8]}, пуль ${h[17]}, частиц ${h[18]}, инстансов ${E.vt_inst_len()}+${E.vt_glow_len()}`);
console.log(`sfx-вызовов: ${sfxCount}`);
