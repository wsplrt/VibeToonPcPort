/* МЕГА МЕСИЛОВО — JS-хост для Rust-ядра (wasm32).
 *
 * Хост намеренно тонкий: WebGL2 (instanced quads), ввод, процедурный
 * WebAudio, DOM-HUD. Вся симуляция, весь геймплей и вся геометрия кадра —
 * в Rust (см. game/rust/src/sim.rs).
 */
'use strict';

const WEAPON_NAMES = [
  'МЯСОРУБКА', 'ДРОБОВИК', 'МИНИГАН', 'РАКЕТНИЦА',
  'ОГНЁМЁТ', 'РЕЛЬСА', 'БЕНЗОПИЛА', 'МЯСОЛУЧ',
];

const canvas = document.getElementById('game');
const errBox = document.getElementById('err');
function fail(msg) {
  console.error(msg);
  errBox.textContent = String(msg);
}
window.addEventListener('error', (e) => fail(e.message));

/* ────────────────────────────── звук ────────────────────────────── */

const Sfx = {
  ctx: null,
  master: null,
  noise: null,
  last: new Float64Array(40),
  voices: 0,
  ready: false,

  init() {
    if (this.ctx) return;
    const C = window.AudioContext || window.webkitAudioContext;
    if (!C) return;
    this.ctx = new C();
    const comp = this.ctx.createDynamicsCompressor();
    comp.threshold.value = -16;
    comp.knee.value = 24;
    comp.ratio.value = 9;
    comp.attack.value = 0.002;
    comp.release.value = 0.16;
    this.master = this.ctx.createGain();
    this.master.gain.value = 0.5;
    this.master.connect(comp).connect(this.ctx.destination);
    const sr = this.ctx.sampleRate;
    const len = Math.floor(sr * 0.7);
    const buf = this.ctx.createBuffer(1, len, sr);
    const d = buf.getChannelData(0);
    for (let i = 0; i < len; i++) d[i] = Math.random() * 2 - 1;
    this.noise = buf;
    this.ready = true;
  },

  panner(pan) {
    const p = this.ctx.createStereoPanner ? this.ctx.createStereoPanner() : null;
    if (p) { p.pan.value = Math.max(-1, Math.min(1, pan || 0)); p.connect(this.master); return p; }
    return this.master;
  },

  noiseBurst(dur, f0, f1, gain, pan, type) {
    const t = this.ctx.currentTime;
    const src = this.ctx.createBufferSource();
    src.buffer = this.noise;
    src.playbackRate.value = 1;
    const flt = this.ctx.createBiquadFilter();
    flt.type = type || 'lowpass';
    flt.frequency.setValueAtTime(f0, t);
    flt.frequency.exponentialRampToValueAtTime(Math.max(60, f1), t + dur);
    flt.Q.value = 1.1;
    const g = this.ctx.createGain();
    g.gain.setValueAtTime(0.0001, t);
    g.gain.exponentialRampToValueAtTime(Math.max(0.0002, gain), t + 0.006);
    g.gain.exponentialRampToValueAtTime(0.0001, t + dur);
    src.connect(flt).connect(g).connect(this.panner(pan));
    src.start(t, Math.random() * 0.4, dur + 0.02);
    src.stop(t + dur + 0.03);
  },

  tone(type, f0, f1, dur, gain, pan) {
    const t = this.ctx.currentTime;
    const o = this.ctx.createOscillator();
    o.type = type;
    o.frequency.setValueAtTime(f0, t);
    o.frequency.exponentialRampToValueAtTime(Math.max(20, f1), t + dur);
    const g = this.ctx.createGain();
    g.gain.setValueAtTime(0.0001, t);
    g.gain.exponentialRampToValueAtTime(Math.max(0.0002, gain), t + 0.008);
    g.gain.exponentialRampToValueAtTime(0.0001, t + dur);
    o.connect(g).connect(this.panner(pan));
    o.start(t);
    o.stop(t + dur + 0.02);
  },

  play(kind, pan, gain) {
    if (!this.ready) return;
    gain = Math.max(0.02, Math.min(1.4, gain || 0.5));
    const t = performance.now();
    // троттлинг по типу
    const minGap = [45, 0, 38, 0, 80, 0, 55, 0, 30, 55, 0, 0, 0, 0, 0, 0, 0, 0, 0][kind] || 20;
    if (t - this.last[kind] < minGap) return;
    this.last[kind] = t;
    if (this.voices > 26) return;
    this.voices++;
    setTimeout(() => { this.voices--; }, 260);
    switch (kind) {
      case 0: // автомат
        this.noiseBurst(0.075, 4200, 700, gain * 0.5, pan, 'bandpass');
        this.tone('square', 220, 90, 0.05, gain * 0.16, pan);
        break;
      case 1: // дробовик
        this.noiseBurst(0.24, 2600, 260, gain * 0.7, pan, 'lowpass');
        this.tone('triangle', 130, 48, 0.18, gain * 0.4, pan);
        break;
      case 2: // миниган
        this.noiseBurst(0.055, 5200, 1400, gain * 0.34, pan, 'bandpass');
        break;
      case 3: // ракета
        this.noiseBurst(0.4, 1800, 200, gain * 0.6, pan, 'lowpass');
        this.tone('sawtooth', 300, 60, 0.3, gain * 0.2, pan);
        break;
      case 4: // огнемёт
        this.noiseBurst(0.16, 1100, 700, gain * 0.34, pan, 'bandpass');
        break;
      case 5: // рельса
        this.tone('sawtooth', 2600, 220, 0.28, gain * 0.35, pan);
        this.noiseBurst(0.2, 9000, 1800, gain * 0.4, pan, 'highpass');
        break;
      case 6: // пила
        this.tone('square', 150, 92, 0.1, gain * 0.32, pan);
        this.noiseBurst(0.09, 2400, 900, gain * 0.26, pan, 'bandpass');
        break;
      case 7: // мясолуч
        this.tone('sawtooth', 70, 180, 0.6, gain * 0.45, pan);
        this.noiseBurst(0.6, 400, 2400, gain * 0.35, pan, 'lowpass');
        break;
      case 8: // попадание
        this.noiseBurst(0.05, 2200, 500, gain * 0.3, pan, 'bandpass');
        break;
      case 9: // шлёпок крови
        this.noiseBurst(0.13, 900, 140, gain * 0.5, pan, 'lowpass');
        break;
      case 10: // взрыв
        this.noiseBurst(0.62, 1500, 70, gain * 0.85, pan, 'lowpass');
        this.tone('triangle', 90, 28, 0.5, gain * 0.45, pan);
        break;
      case 11: // плевок
        this.noiseBurst(0.1, 1600, 600, gain * 0.3, pan, 'bandpass');
        break;
      case 12: // подбор
        this.tone('sine', 520, 1180, 0.16, gain * 0.4, pan);
        break;
      case 13: // ярость
        this.tone('sawtooth', 90, 420, 0.7, gain * 0.5, pan);
        this.noiseBurst(0.7, 400, 5200, gain * 0.4, pan, 'bandpass');
        break;
      case 14: // рывок
        this.noiseBurst(0.18, 700, 2600, gain * 0.4, pan, 'bandpass');
        break;
      case 15: // рёв босса
        this.tone('sawtooth', 60, 38, 1.1, gain * 0.5, pan);
        this.noiseBurst(1.0, 500, 90, gain * 0.45, pan, 'lowpass');
        break;
      case 16: // новая волна
        this.tone('square', 180, 360, 0.3, gain * 0.3, pan);
        this.tone('square', 360, 720, 0.3, gain * 0.22, pan);
        break;
      case 17: // игрок ранен
        this.noiseBurst(0.28, 700, 90, gain * 0.7, pan, 'lowpass');
        this.tone('square', 160, 60, 0.22, gain * 0.35, pan);
        break;
      case 18: // смерть
        this.tone('sawtooth', 200, 30, 1.6, gain * 0.5, pan);
        this.noiseBurst(1.4, 900, 60, gain * 0.5, pan, 'lowpass');
        break;
      default:
        break;
    }
  },
};

/* ────────────────────────────── WebGL2 ────────────────────────────── */

const VS = `#version 300 es
layout(location=0) in vec2 aQuad;
layout(location=1) in vec2 aPos;
layout(location=2) in vec2 aSize;
layout(location=3) in float aRot;
layout(location=4) in vec4 aCol;
layout(location=5) in float aShape;
uniform vec2 uRes;
uniform vec3 uCam;
out vec4 vCol;
out float vShape;
out vec2 vLocal;
void main() {
  float c = cos(aRot), s = sin(aRot);
  vec2 l = vec2(aQuad.x * aSize.x, aQuad.y * aSize.y);
  l = vec2(l.x * c - l.y * s, l.x * s + l.y * c);
  vec2 p = (aPos - uCam.xy + l) * uCam.z;
  gl_Position = vec4(p.x / (uRes.x * 0.5), -p.y / (uRes.y * 0.5), 0.0, 1.0);
  vCol = aCol;
  vShape = aShape;
  vLocal = aQuad;
}`;

const FS = `#version 300 es
precision highp float;
in vec4 vCol;
in float vShape;
in vec2 vLocal;
out vec4 fragColor;
void main() {
  float d = length(vLocal);
  float a = vCol.a;
  if (vShape < 0.5) {
    // box
  } else if (vShape < 1.5) {
    a *= smoothstep(1.0, 0.84, d);
  } else if (vShape < 2.5) {
    float k = max(0.0, 1.0 - d);
    a *= k * k;
  } else if (vShape < 3.5) {
    // triangle
    float t = 1.0 - abs(vLocal.x);
    if (vLocal.y > t) discard;
  } else {
    a *= smoothstep(0.004, 0.0, abs(d - 0.9975));
  }
  if (a <= 0.004) discard;
  fragColor = vec4(vCol.rgb * a, a);
}`;

const gl = canvas.getContext('webgl2', {
  antialias: false,
  alpha: false,
  depth: false,
  stencil: false,
  desynchronized: true,
  powerPreference: 'high-performance',
  preserveDrawingBuffer: false,
});

let prog = null;
let uRes = null;
let uCam = null;
let quadBuf = null;
let solidVbo = null;
let glowVbo = null;
let solidVao = null;
let glowVao = null;

function compileShader(type, src) {
  const sh = gl.createShader(type);
  gl.shaderSource(sh, src);
  gl.compileShader(sh);
  if (!gl.getShaderParameter(sh, gl.COMPILE_STATUS)) {
    throw new Error('shader: ' + gl.getShaderInfoLog(sh));
  }
  return sh;
}

function initGL() {
  prog = gl.createProgram();
  gl.attachShader(prog, compileShader(gl.VERTEX_SHADER, VS));
  gl.attachShader(prog, compileShader(gl.FRAGMENT_SHADER, FS));
  gl.linkProgram(prog);
  if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) {
    throw new Error('program: ' + gl.getProgramInfoLog(prog));
  }
  gl.useProgram(prog);
  uRes = gl.getUniformLocation(prog, 'uRes');
  uCam = gl.getUniformLocation(prog, 'uCam');

  quadBuf = gl.createBuffer();
  gl.bindBuffer(gl.ARRAY_BUFFER, quadBuf);
  gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);

  solidVbo = makeVbo(300000);
  glowVbo = makeVbo(200000);
  solidVao = makeVao(solidVbo);
  glowVao = makeVao(glowVbo);

  gl.disable(gl.DEPTH_TEST);
  gl.disable(gl.CULL_FACE);
  gl.enable(gl.BLEND);
  gl.blendFunc(gl.ONE, gl.ONE_MINUS_SRC_ALPHA);
  gl.clearColor(0.024, 0.011, 0.027, 1.0);
}

function makeVbo(floats) {
  const b = gl.createBuffer();
  b.capFloats = floats;
  gl.bindBuffer(gl.ARRAY_BUFFER, b);
  gl.bufferData(gl.ARRAY_BUFFER, floats * 4, gl.DYNAMIC_DRAW);
  return b;
}

function makeVao(vbo) {
  const vao = gl.createVertexArray();
  gl.bindVertexArray(vao);
  gl.bindBuffer(gl.ARRAY_BUFFER, quadBuf);
  gl.enableVertexAttribArray(0);
  gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);

  const S = 40;
  gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
  const attr = (loc, n, off) => {
    gl.enableVertexAttribArray(loc);
    gl.vertexAttribPointer(loc, n, gl.FLOAT, false, S, off);
    gl.vertexAttribDivisor(loc, 1);
  };
  attr(1, 2, 0);   // pos
  attr(2, 2, 8);   // size
  attr(3, 1, 16);  // rot
  attr(4, 4, 20);  // color
  attr(5, 1, 36);  // shape
  gl.bindVertexArray(null);
  return vao;
}

function drawBatch(vao, vbo, ptr, count, additive) {
  if (count <= 0) return;
  const floats = count * 10;
  const view = new Float32Array(wasmMemory.buffer, ptr, floats);
  gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
  if (vbo.capFloats < floats) {
    const cap = Math.ceil(floats * 1.4);
    gl.bufferData(gl.ARRAY_BUFFER, cap * 4, gl.DYNAMIC_DRAW);
    vbo.capFloats = cap;
  }
  gl.bufferSubData(gl.ARRAY_BUFFER, 0, view);
  gl.bindVertexArray(vao);
  gl.blendFunc(gl.ONE, additive ? gl.ONE : gl.ONE_MINUS_SRC_ALPHA);
  gl.drawArraysInstanced(gl.TRIANGLE_STRIP, 0, 4, count);
  gl.bindVertexArray(null);
}

/* ────────────────────────────── загрузка wasm ────────────────────────────── */

let wasmMemory = null;
let E = null;
let camCache = null;

const wasmImports = {
  env: {
    js_sfx: (kind, x, y, gain) => {
      if (!E || !camCache) return;
      // панорама по экранной X
      const pan = Math.max(-1, Math.min(1, ((x - camCache[0]) * camCache[2]) / (view.w * 0.5 || 800)));
      Sfx.play(kind, pan, gain);
    },
  },
};

async function loadWasm() {
  let bytes;
  if (window.__MEGAMESIVO_WASM_B64) {
    const raw = atob(window.__MEGAMESIVO_WASM_B64);
    bytes = new Uint8Array(raw.length);
    for (let i = 0; i < raw.length; i++) bytes[i] = raw.charCodeAt(i);
  } else {
    const res = await fetch('megamesivo.wasm', { cache: 'no-cache' });
    if (!res.ok) throw new Error('не могу загрузить megamesivo.wasm: ' + res.status);
    bytes = new Uint8Array(await res.arrayBuffer());
  }
  const mod = await WebAssembly.instantiate(bytes, wasmImports);
  const inst = mod.instance;
  wasmMemory = inst.exports.memory;
  E = inst.exports;
}

/* ────────────────────────────── состояние хоста ────────────────────────────── */

const view = { w: 1280, h: 720, dpr: 1 };
const keys = new Set();
const mouse = { x: 0, y: 0, left: false, right: false };
let started = false;
let paused = false;
let dead = false;
let lastWave = 0;
let fpsAvg = 60;
let maxEnemies = 2600;
let frameCount = 0;
let lastTime = performance.now();
let enemyCountSmoothed = 0;

const el = {
  hpbar: document.querySelector('#hpbar > i'),
  hpwrap: document.getElementById('hpbar'),
  hpnum: document.getElementById('hpnum'),
  ragebar: document.querySelector('#ragebar > i'),
  ragewrap: document.getElementById('ragebar'),
  ragenum: document.getElementById('ragenum'),
  dashbar: document.querySelector('#dashbar > i'),
  wave: document.getElementById('wave'),
  waveprog: document.querySelector('#waveprog > i'),
  alive: document.getElementById('alive'),
  score: document.getElementById('score'),
  kills: document.getElementById('kills'),
  combo: document.getElementById('combo'),
  fps: document.getElementById('fps'),
  weapons: document.getElementById('weapons'),
  banner: document.getElementById('banner'),
  hurt: document.getElementById('hurt'),
  rage: document.getElementById('rage'),
  start: document.getElementById('startPanel'),
  deadp: document.getElementById('deadPanel'),
  deadStats: document.getElementById('deadStats'),
  pausep: document.getElementById('pausePanel'),
  loading: document.getElementById('loading'),
};

function buildWeaponHud() {
  el.weapons.innerHTML = '';
  WEAPON_NAMES.forEach((nm, i) => {
    const d = document.createElement('div');
    d.className = 'wslot' + (i === 6 ? ' hint' : '');
    d.dataset.i = String(i);
    d.innerHTML = `<span class="num">${i + 1}</span>${nm}`;
    el.weapons.appendChild(d);
  });
}

function resize() {
  const w = Math.max(320, window.innerWidth);
  const h = Math.max(240, window.innerHeight);
  view.dpr = Math.min(window.devicePixelRatio || 1, 1.75);
  view.w = w;
  view.h = h;
  canvas.style.width = w + 'px';
  canvas.style.height = h + 'px';
  canvas.width = Math.floor(w * view.dpr);
  canvas.height = Math.floor(h * view.dpr);
  if (gl) gl.viewport(0, 0, canvas.width, canvas.height);
  if (E) E.vt_resize(w, h);
}

/* ────────────────────────────── ввод ────────────────────────────── */

function inputBits() {
  let b = 0;
  if (keys.has('w') || keys.has('arrowup') || keys.has('ц')) b |= 1;
  if (keys.has('s') || keys.has('arrowdown') || keys.has('ы')) b |= 2;
  if (keys.has('a') || keys.has('arrowleft') || keys.has('ф')) b |= 4;
  if (keys.has('d') || keys.has('arrowright') || keys.has('в')) b |= 8;
  if (mouse.left) b |= 16;
  if (mouse.right) b |= 32;
  if (keys.has(' ')) b |= 64;
  if (keys.has('r') || keys.has('к')) b |= 128;
  return b;
}

window.addEventListener('keydown', (e) => {
  const k = e.key.toLowerCase();
  if ([' ', 'arrowup', 'arrowdown', 'arrowleft', 'arrowright'].includes(k)) e.preventDefault();
  keys.add(k);
  if (!E) return;
  if (k >= '1' && k <= '8') E.vt_set_weapon(parseInt(k, 10) - 1);
  if (k === 'q') E.vt_cycle_weapon(-1);
  if (k === 'e') E.vt_cycle_weapon(1);
  if (k === 'p' || k === 'escape') {
    if (started && !dead) togglePause();
  }
  if (k === 'f') {
    if (!document.fullscreenElement) canvas.requestFullscreen?.();
    else document.exitFullscreen?.();
  }
  if (k === 'enter') {
    if (!started || dead) restart();
    else if (paused) togglePause();
  }
  Sfx.init();
}, { passive: false });

window.addEventListener('keyup', (e) => keys.delete(e.key.toLowerCase()));
window.addEventListener('blur', () => { keys.clear(); mouse.left = false; mouse.right = false; });

canvas.addEventListener('contextmenu', (e) => e.preventDefault());
canvas.addEventListener('mousemove', (e) => {
  const r = canvas.getBoundingClientRect();
  mouse.x = e.clientX - r.left - r.width * 0.5;
  mouse.y = e.clientY - r.top - r.height * 0.5;
});
canvas.addEventListener('mousedown', (e) => {
  Sfx.init();
  if (e.button === 0) mouse.left = true;
  if (e.button === 2) mouse.right = true;
});
window.addEventListener('mouseup', (e) => {
  if (e.button === 0) mouse.left = false;
  if (e.button === 2) mouse.right = false;
});
canvas.addEventListener('wheel', (e) => {
  e.preventDefault();
  if (E) E.vt_cycle_weapon(e.deltaY > 0 ? 1 : -1);
}, { passive: false });

/* ────────────────────────────── панели ────────────────────────────── */

function showBanner(text) {
  el.banner.textContent = text;
  el.banner.classList.remove('show');
  void el.banner.offsetWidth;
  el.banner.classList.add('show');
}

function togglePause() {
  if (!E) return;
  E.vt_toggle_pause();
  paused = !paused;
  el.pausep.classList.toggle('hidden', !paused);
}

function startGame() {
  Sfx.init();
  if (Sfx.ctx && Sfx.ctx.state === 'suspended') Sfx.ctx.resume();
  el.start.classList.add('hidden');
  started = true;
  paused = false;
  dead = false;
  lastWave = 0;
  if (E) {
    E.vt_restart((Math.random() * 0xffffffff) >>> 0);
    E.vt_set_max_enemies(maxEnemies);
  }
  showBanner('МЯСО НАЧАЛОСЬ');
}

function restart() {
  el.deadp.classList.add('hidden');
  el.pausep.classList.add('hidden');
  startGame();
}

document.getElementById('startBtn').addEventListener('click', startGame);
document.getElementById('retryBtn').addEventListener('click', restart);

/* ────────────────────────────── кадр ────────────────────────────── */

function hudView() {
  return new Float32Array(wasmMemory.buffer, E.vt_hud_ptr(), 24);
}

function camView() {
  camCache = new Float32Array(wasmMemory.buffer, E.vt_cam_ptr(), 8);
  return camCache;
}

function updateHud(hud) {
  const hp = hud[0];
  const hpMax = hud[1] || 1;
  const rage = hud[2];
  const waveNow = hud[3];
  const kills = hud[4];
  const score = hud[5];
  const combo = hud[6];
  const alive = hud[8];
  const isDead = hud[9] > 0.5;
  const spawned = hud[10];
  const target = hud[11] || 1;
  const dashReady = hud[12];
  const weapon = hud[13];
  const rageOn = hud[14] > 0.5;
  const rageT = hud[15];
  const isPaused = hud[20] > 0.5;

  el.hpbar.style.transform = `scaleX(${Math.max(0, Math.min(1, hp / hpMax))})`;
  el.hpwrap.classList.toggle('low', hp / hpMax < 0.3);
  el.hpnum.textContent = Math.round(hp);
  el.ragebar.style.transform = `scaleX(${Math.max(0, Math.min(1, rage))})`;
  el.ragewrap.classList.toggle('full', rage >= 1);
  el.ragenum.textContent = rageOn ? 'ЯРОСТЬ ' + rageT.toFixed(1) + 'с' : Math.round(rage * 100) + '%';
  el.dashbar.style.transform = `scaleX(${Math.max(0, Math.min(1, dashReady))})`;

  el.wave.textContent = 'ВОЛНА ' + waveNow + (waveNow % 5 === 0 && waveNow > 0 ? ' · БОСС' : '');
  el.waveprog.style.width = Math.min(100, (spawned / Math.max(1, target)) * 100) + '%';
  enemyCountSmoothed += (alive - enemyCountSmoothed) * 0.15;
  el.alive.innerHTML = `${Math.round(enemyCountSmoothed)} <small>ТВАРЕЙ</small>`;
  el.alive.style.color = alive > 1200 ? '#ff3b52' : alive > 400 ? '#ffb03b' : '#fff';

  el.score.textContent = Math.round(score).toLocaleString('ru-RU');
  el.kills.textContent = kills + ' УБИЙСТВ';
  const mult = 1 + Math.min(9, combo * 0.05);
  el.combo.textContent = combo > 2 ? `x${mult.toFixed(2)} · ${combo} КОМБО` : '';

  for (const slot of el.weapons.children) {
    slot.classList.toggle('on', Number(slot.dataset.i) === weapon);
  }

  if (waveNow !== lastWave && waveNow > 0) {
    lastWave = waveNow;
    showBanner(waveNow % 5 === 0 ? 'ВОЛНА ' + waveNow + ' · БОСС' : 'ВОЛНА ' + waveNow);
  }

  const flash = camCache ? camCache[6] : 0;
  const lowHp = Math.max(0, 1 - hp / hpMax);
  el.hurt.style.opacity = String(Math.min(0.9, flash * 0.55 + lowHp * 0.3 + (isDead ? 0.75 : 0)));
  el.rage.style.opacity = rageOn ? '1' : '0';

  if (isDead && !dead) {
    dead = true;
    el.deadStats.innerHTML =
      `ВОЛНА <b>${hud[3]}</b> · УБИЙСТВ <b>${Math.round(hud[4])}</b><br>` +
      `СЧЁТ <b>${Math.round(hud[5]).toLocaleString('ru-RU')}</b>`;
    el.deadp.classList.remove('hidden');
    mouse.left = false;
    mouse.right = false;
  }
  if (!isDead && dead) dead = false;
  if (isPaused !== paused && started && !dead) {
    paused = isPaused;
    el.pausep.classList.toggle('hidden', !paused);
  }
}

function frame(now) {
  requestAnimationFrame(frame);
  if (!E) return;
  const dt = Math.min(0.1, Math.max(0.0001, (now - lastTime) / 1000));
  lastTime = now;
  frameCount++;

  if (started && !dead && !paused) {
    E.vt_step(dt, inputBits(), mouse.x, mouse.y);
  }

  // ── отрисовка
  const cam = camView();
  gl.viewport(0, 0, canvas.width, canvas.height);
  gl.clear(gl.COLOR_BUFFER_BIT);
  gl.useProgram(prog);
  gl.uniform2f(uRes, view.w, view.h);
  gl.uniform3f(uCam, cam[0], cam[1], cam[2]);
  drawBatch(solidVao, solidVbo, E.vt_inst_ptr(), E.vt_inst_len(), false);
  drawBatch(glowVao, glowVbo, E.vt_glow_ptr(), E.vt_glow_len(), true);

  // ── HUD / эффекты
  const hud = hudView();
  updateHud(hud);

  // fps + авто-масштаб орды
  fpsAvg += (1 / dt - fpsAvg) * 0.06;
  if (frameCount % 30 === 0) {
    el.fps.textContent = `${Math.round(fpsAvg)} FPS · ${Math.round(hud[8])} тварей · ${maxEnemies} лимит`;
    if (started && !dead) {
      if (fpsAvg < 44 && maxEnemies > 700) {
        maxEnemies = Math.max(700, Math.round(maxEnemies * 0.85));
        E.vt_set_max_enemies(maxEnemies);
      } else if (fpsAvg > 57 && maxEnemies < 3000) {
        maxEnemies = Math.min(3000, Math.round(maxEnemies * 1.08) + 20);
        E.vt_set_max_enemies(maxEnemies);
      }
    }
  }
}

/* ────────────────────────────── старт ────────────────────────────── */

async function boot() {
  if (!gl) {
    el.loading.textContent = 'НУЖЕН WEBGL2 — ОБНОВИ БРАУЗЕР';
    return;
  }
  try {
    initGL();
    buildWeaponHud();
    await loadWasm();
    E.vt_init(1337);
    resize();
    E.vt_set_max_enemies(maxEnemies);
    window.addEventListener('resize', resize);
    // первый кадр без симуляции — чтобы было что рисовать под панелью
    E.vt_step(0.0001, 0, 240, 0);
    el.loading.style.display = 'none';
    lastTime = performance.now();
    requestAnimationFrame(frame);
  } catch (e) {
    fail(e && e.message ? e.message : e);
    el.loading.textContent = 'ОШИБКА ЗАГРУЗКИ';
  }
}

boot();
