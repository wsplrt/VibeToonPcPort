// Интеграционный прогон web/game.js в Node с мок-WebGL2 и мок-DOM.
//
// Ловит то, что не видит статический анализ: обращение к несуществующим элементам,
// рассинхрон layout'а инстансов, переполнение буфера, draw с пустым VAO,
// ошибки в путях старт/пауза/смерть/рестарт.
//
// Запуск: node game/tools/dom-check.mjs
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const root = path.resolve(here, '..');
const errors = [];
const err = (m) => { errors.push(m); };

/* ───────────────────────── мок WebGL2 ───────────────────────── */
const GL = {
  ARRAY_BUFFER: 0x8892, STATIC_DRAW: 0x88e4, DYNAMIC_DRAW: 0x88e8,
  FLOAT: 0x1406, TRIANGLE_STRIP: 5, VERTEX_SHADER: 0x8b31, FRAGMENT_SHADER: 0x8b30,
  COMPILE_STATUS: 0x8b81, LINK_STATUS: 0x8b82, BLEND: 0x0be2, DEPTH_TEST: 0x0b71,
  CULL_FACE: 0x0b44, ONE: 1, ONE_MINUS_SRC_ALPHA: 0x0303, COLOR_BUFFER_BIT: 0x4000,
};

function makeGL() {
  const buffers = new Map();
  const vaos = new Map();
  const gl = { ...GL, drawingBufferWidth: 0, drawingBufferHeight: 0, _draws: [] };

  let current = null;
  gl.createBuffer = () => { const b = { id: Symbol('buf'), bytes: 0 }; buffers.set(b, b); return b; };
  gl.bindBuffer = (target, b) => { current = b; };
  gl.bufferData = (target, data, usage) => {
    if (!current) return err('bufferData без bindBuffer');
    // допустимо: размер числом или типизированный массив
    if (typeof data === 'number') current.bytes = data;
    else if (data && typeof data.byteLength === 'number') current.bytes = data.byteLength;
    else return err('bufferData с невалидными данными: ' + typeof data);
  };
  gl.bufferSubData = (target, offset, data) => {
    if (!current) return err('bufferSubData без bindBuffer');
    if (offset + data.byteLength > current.bytes) {
      err(`переполнение буфера: subData ${offset + data.byteLength} > ${current.bytes}`);
    }
    if (!(data instanceof Float32Array)) err('bufferSubData не Float32Array');
    if (data.some && !Number.isFinite(data[0])) err('в буфер улетел NaN');
  };
  gl.createVertexArray = () => { const v = { attrs: new Map(), bufs: new Map() }; vaos.set(v, v); return v; };
  gl.bindVertexArray = (v) => { gl._vao = v; };
  gl.enableVertexAttribArray = (loc) => { checkVao(); gl._vao.attrs.set(loc, true); };
  gl.disableVertexAttribArray = (loc) => { checkVao(); gl._vao.attrs.delete(loc); };
  gl.vertexAttribPointer = (loc, size, type, norm, stride, offset) => {
    if (!current) return err('vertexAttribPointer без bindBuffer');
    checkVao();
    gl._vao.bufs.set(loc, current);
    if (stride !== 0 && stride !== 40) err('неожиданный stride: ' + stride);
    if (offset !== undefined && offset + size * 4 > stride && stride !== 0) err(`атрибут ${loc} выходит за stride (offset ${offset})`);
  };
  gl.vertexAttribDivisor = (loc, d) => {
    checkVao();
    if (d !== 1) err('divisor для инстансов должен быть 1, получено ' + d);
  };
  function checkVao() { if (!gl._vao) err('операция с атрибутами без bindVertexArray'); }

  gl.createShader = (t) => ({ type: t, src: '' });
  gl.shaderSource = (s, src) => { s.src = src; };
  gl.compileShader = (s) => {
    if (!s.src.startsWith('#version 300 es')) err('шейдер без #version 300 es');
    if (s.type === GL.VERTEX_SHADER && !s.src.includes('layout(location=0) in vec2 aQuad')) err('VS без aQuad');
    if (s.type === GL.VERTEX_SHADER && s.src.includes('undefined')) err('VS содержит undefined');
    s.ok = true;
  };
  gl.getShaderParameter = (s, p) => (p === GL.COMPILE_STATUS ? true : true);
  gl.getShaderInfoLog = () => '';
  gl.createProgram = () => ({ shaders: [] });
  gl.attachShader = (p, s) => p.shaders.push(s);
  gl.linkProgram = (p) => { p.ok = p.shaders.length === 2; if (!p.ok) err('программа без двух шейдеров'); };
  gl.getProgramParameter = (p, k) => (k === GL.LINK_STATUS ? !!p.ok : true);
  gl.getProgramInfoLog = () => '';
  gl.useProgram = (p) => { gl._program = p; };
  gl.getUniformLocation = (p, name) => { if (!p) err('getUniformLocation без программы'); return { name }; };
  gl.uniform2f = (loc, a, b) => {
    if (!loc) err('uniform2f с null-loc');
    if (loc && loc.name === 'uRes' && (!(a > 100) || !(b > 100))) err(`uRes подозрительный: ${a}x${b}`);
  };
  gl.uniform3f = (loc, a, b, c) => {
    if (!loc) err('uniform3f с null-loc');
    if (loc && loc.name === 'uCam') {
      if (!Number.isFinite(a) || !Number.isFinite(b)) err('uCam NaN');
      if (!(c > 0.05 && c < 10)) err('uCam.z (zoom) вне разумного: ' + c);
    }
  };
  gl.viewport = () => {};
  gl.clearColor = () => {};
  gl.clear = () => {};
  gl.enable = () => {};
  gl.disable = () => {};
  gl.blendFunc = (a, b) => {
    if (![GL.ONE, GL.ONE_MINUS_SRC_ALPHA].includes(a) || ![GL.ONE, GL.ONE_MINUS_SRC_ALPHA].includes(b)) {
      err(`странный blendFunc(${a},${b})`);
    }
  };
  gl.drawArraysInstanced = (mode, first, count, instances) => {
    if (mode !== GL.TRIANGLE_STRIP) err('draw не TRIANGLE_STRIP');
    if (count !== 4) err('draw count != 4: ' + count);
    if (!gl._vao) return err('draw без VAO');
    for (const loc of [0, 1, 2, 3, 4, 5]) {
      if (!gl._vao.attrs.get(loc)) err('атрибут ' + loc + ' не включён перед draw');
    }
    if (!(instances > 0)) return;
    gl._draws.push(instances);
  };
  gl.getExtension = () => null;
  gl._buffers = buffers;
  gl._vaos = vaos;
  return gl;
}

/* ───────────────────────── мок DOM ───────────────────────── */
function makeElement(id) {
  const el = {
    id, style: {}, dataset: {}, children: [], textContent: '', innerHTML: '',
    classList: {
      _s: new Set(),
      add(c) { this._s.add(c); }, remove(c) { this._s.delete(c); },
      toggle(c, on) { if (on === undefined ? !this._s.has(c) : on) this._s.add(c); else this._s.delete(c); },
      contains(c) { return this._s.has(c); },
    },
    addEventListener(type, fn) { (this._h ||= {})[type] = fn; },
    removeEventListener() {},
    appendChild(c) { this.children.push(c); return c; },
    getBoundingClientRect() { return { left: 0, top: 0, width: 1280, height: 720 }; },
    requestFullscreen() {},
    offsetWidth: 1280,
  };
  return el;
}

const ids = new Map();
const html = fs.readFileSync(path.join(root, 'web/index.html'), 'utf8');
for (const m of html.matchAll(/id="([^"]+)"/g)) ids.set(m[1], makeElement(m[1]));

const canvas = ids.get('game');
const gl = makeGL();
canvas.getContext = () => gl;
canvas.width = 1280; canvas.height = 720;

const listeners = {};
const win = {
  innerWidth: 1280, innerHeight: 720, devicePixelRatio: 1,
  addEventListener(type, fn) { (listeners[type] ||= []).push(fn); },
  requestAnimationFrame: (fn) => { win._raf = fn; return 1; },
  fullscreenElement: null,
  AudioContext: null,
};

const document = {
  getElementById: (id) => {
    if (!ids.has(id)) { err('getElementById: нет элемента #' + id); return makeElement(id); }
    return ids.get(id);
  },
  querySelector: (sel) => {
    const m = /^#([\w-]+)\s*>\s*i$/.exec(sel);
    if (m) {
      const parent = ids.get(m[1]);
      if (!parent) { err('querySelector: нет #' + m[1]); return makeElement(sel); }
      if (!parent._child) parent._child = makeElement(sel);
      return parent._child;
    }
    err('querySelector не поддержан: ' + sel);
    return makeElement(sel);
  },
  createElement: (t) => makeElement(t),
  addEventListener() {},
  fullscreenElement: null,
  exitFullscreen() {},
};
canvas.addEventListener = (type, fn) => { (canvas._h ||= {})[type] = fn; };
canvas.style = {};

/* ───────────────────────── мок аудио ───────────────────────── */
const node = () => ({
  connect(n) { return n; },
  start() {}, stop() {},
  gain: { value: 0, setValueAtTime() {}, exponentialRampToValueAtTime() {} },
  frequency: { value: 0, setValueAtTime() {}, exponentialRampToValueAtTime() {} },
  Q: { value: 0 }, pan: { value: 0 }, type: 'sine', buffer: null, playbackRate: { value: 1 },
  threshold: { value: 0 }, knee: { value: 0 }, ratio: { value: 0 }, attack: { value: 0 }, release: { value: 0 },
});
class FakeCtx {
  constructor() { this.currentTime = 0; this.sampleRate = 48000; this.state = 'running'; this.destination = node(); }
  createGain() { return node(); }
  createOscillator() { return node(); }
  createBufferSource() { return node(); }
  createBiquadFilter() { return node(); }
  createDynamicsCompressor() { return node(); }
  createStereoPanner() { return node(); }
  createBuffer(ch, len) { return { getChannelData: () => new Float32Array(len) }; }
  resume() {}
}

/* ───────────────────────── запуск game.js ───────────────────────── */
const src = fs.readFileSync(path.join(root, 'web/game.js'), 'utf8');
const wasmBytes = fs.readFileSync(path.join(root, 'web/megamesivo.wasm'));

const fakeFetch = async (url) => ({
  ok: true,
  status: 200,
  arrayBuffer: async () => wasmBytes.buffer.slice(wasmBytes.byteOffset, wasmBytes.byteOffset + wasmBytes.byteLength),
});

// BUNDLE=1 — проверяем путь одиночного HTML: wasm только из base64, fetch запрещён
const BUNDLE = process.env.BUNDLE === '1';
if (BUNDLE) {
  win.__MEGAMESIVO_WASM_B64 = wasmBytes.toString('base64');
}
const fetchImpl = async (u) => {
  if (BUNDLE) { err('в бандле был вызван fetch(' + u + ') — одиночный HTML должен жить без сети'); throw new Error('no fetch'); }
  return fakeFetch(u);
};

const fn = new Function(
  'window', 'document', 'performance', 'AudioContext', 'requestAnimationFrame',
  'fetch', 'setTimeout', 'setInterval', 'navigator', 'self', 'globalThis',
  src + '\n//# sourceURL=game.js',
);

let t = 0;
const perf = { now: () => t };
const rafQueue = [];
win.requestAnimationFrame = (cb) => { rafQueue.push(cb); return rafQueue.length; };

fn(win, document, perf, FakeCtx, win.requestAnimationFrame, fetchImpl, setTimeout, setInterval, {}, win, win);

// ждём инициализации wasm
await new Promise((r) => setTimeout(r, 300));

function pump(frames, dtMs = 16.7) {
  for (let i = 0; i < frames; i++) {
    const q = rafQueue.splice(0);
    if (!q.length) return i;
    t += dtMs;
    for (const cb of q) cb(t);
  }
  return frames;
}

pump(5);
if (gl._draws.length === 0) err('после boot не было ни одного draw');

// старт игры (кнопка)
ids.get('startBtn')._h.click();
pump(30);
if (ids.get('startPanel').classList.contains('hidden') !== true) err('панель старта не скрылась');

// ввод: движение + огонь + смена оружия + рычание
win._raf;
for (const k of ['w', 'd', ' ']) for (const fn2 of listeners.keydown || []) fn2({ key: k, preventDefault() {} });
canvas._h.mousedown({ button: 0 });
canvas._h.mousemove({ clientX: 900, clientY: 400 });
pump(120);

// смерть не должна ломать хост: прогоняем долго с максимальной ордой
pump(1200);

const hud = ids.get('alive');
if (!/\d/.test(hud.innerHTML)) err('HUD "alive" не обновился: ' + hud.innerHTML);
const fpsText = ids.get('fps').textContent;
if (!fpsText.includes('FPS')) err('FPS не обновился: ' + fpsText);

// рестарт
const deadPanel = ids.get('deadPanel');
if (!deadPanel.classList.contains('hidden')) ids.get('retryBtn')._h.click();
pump(20);

const draws = gl._draws;
const maxInst = Math.max(...draws.filter((d) => d > 0));
console.log(`режим: ${BUNDLE ? 'одиночный HTML (base64 wasm)' : 'web/ + fetch'}`);
console.log(`кадров отрисовано: ${Math.floor(draws.length / 2)}, макс. инстансов в батче: ${maxInst}`);
console.log(`оружие в HUD: ${ids.get('weapons').children.length}, fps в HUD: "${fpsText}"`);
console.log(`волна в HUD: "${ids.get('wave').textContent}", твари: "${ids.get('alive').innerHTML}"`);

if (errors.length) {
  console.log('\nОШИБКИ:');
  for (const e of [...new Set(errors)].slice(0, 25)) console.log(' - ' + e);
  process.exit(1);
}
console.log('\nDOM + WebGL-конвейер OK: ошибок нет');
