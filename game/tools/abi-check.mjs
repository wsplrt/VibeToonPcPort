// Проверка ABI/данных, которые JS-хост отдаёт в WebGL2 (без GPU).
// Ловит NaN, битые shape/alpha, разъехавшийся layout инстансов.
// Запуск: node game/tools/abi-check.mjs
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const wasmPath = path.resolve(here, '../rust/target/wasm32-unknown-unknown/release/megamesivo.wasm');
const bytes = fs.readFileSync(wasmPath);
const { instance } = await WebAssembly.instantiate(bytes, { env: { js_sfx: () => {} } });
const E = instance.exports;

E.vt_init(4242);
E.vt_resize(1600, 900);
E.vt_set_max_enemies(1500);

let bad = 0;
function check(count, ptr, label) {
  if (count === 0) return;
  const v = new Float32Array(E.memory.buffer, ptr, count * 10);
  for (let i = 0; i < count; i++) {
    const o = i * 10;
    for (let k = 0; k < 10; k++) {
      if (!Number.isFinite(v[o + k])) {
        if (bad++ < 5) console.log(`${label}[${i}].${k} = ${v[o + k]}`);
      }
    }
    const [x, y, hw, hh, rot, r, g, b, a, shape] = [v[o], v[o + 1], v[o + 2], v[o + 3], v[o + 4], v[o + 5], v[o + 6], v[o + 7], v[o + 8], v[o + 9]];
    if (![0, 1, 2, 3, 4].includes(shape) && bad++ < 5) console.log(`${label}[${i}] странный shape=${shape}`);
    if (a < 0 || a > 1.001) { if (bad++ < 5) console.log(`${label}[${i}] alpha=${a}`); }
    if (hw < 0 || hh < 0) { if (bad++ < 5) console.log(`${label}[${i}] отрицательный размер ${hw}x${hh}`); }
    if (Math.abs(x) > 4000 || Math.abs(y) > 4000) { if (bad++ < 5) console.log(`${label}[${i}] вне арены ${x},${y}`); }
    if (r < 0 || r > 1.001 || g < 0 || g > 1.001 || b < 0 || b > 1.001) { if (bad++ < 5) console.log(`${label}[${i}] цвет вне [0,1] ${r},${g},${b}`); }
    if (!Number.isFinite(rot)) { if (bad++ < 5) console.log(`${label}[${i}] rot ${rot}`); }
  }
}

for (let f = 0; f < 900; f++) {
  const input = 16 | (f % 120 < 60 ? 1 : 2) | (f % 240 < 120 ? 8 : 0) | (f % 60 === 0 ? 64 : 0);
  E.vt_step(1 / 60, input, Math.cos(f * 0.02) * 300, Math.sin(f * 0.02) * 300);
}

const solidLen = E.vt_inst_len();
const glowLen = E.vt_glow_len();
check(solidLen, E.vt_inst_ptr(), 'solid');
check(glowLen, E.vt_glow_ptr(), 'glow');

const cam = new Float32Array(E.memory.buffer, E.vt_cam_ptr(), 8);
const hud = new Float32Array(E.memory.buffer, E.vt_hud_ptr(), 32);
console.log(`инстансы: solid=${solidLen}, glow=${glowLen}`);
console.log(`камера: cx=${cam[0].toFixed(1)} cy=${cam[1].toFixed(1)} zoom=${cam[2].toFixed(3)} (px на мировую единицу)`);
console.log(`hud: hp=${hud[0].toFixed(0)}/${hud[1].toFixed(0)} волна=${hud[3]} убийств=${hud[4]} врагов=${hud[8]} пуль=${hud[17]} частиц=${hud[18]} popTarget=${hud[24]}`);
const v = new Float32Array(E.memory.buffer, E.vt_inst_ptr(), Math.min(solidLen, 6) * 10);
for (let i = 0; i < Math.min(solidLen, 6); i++) {
  const o = i * 10;
  console.log(`  #${i}: pos=(${v[o].toFixed(0)},${v[o + 1].toFixed(0)}) size=${v[o + 2].toFixed(1)}x${v[o + 3].toFixed(1)} rot=${v[o + 4].toFixed(2)} col=(${v[o + 5].toFixed(2)},${v[o + 6].toFixed(2)},${v[o + 7].toFixed(2)},${v[o + 8].toFixed(2)}) shape=${v[o + 9]}`);
}
console.log(bad === 0 ? 'ABI OK: мусора нет' : `ПРОБЛЕМ: ${bad}`);
process.exit(bad === 0 ? 0 : 1);
