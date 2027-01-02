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
  ARRAY_BUFFER: 0x8892,
  ELEMENT_ARRAY_BUFFER: 0x8893,
  STATIC_DRAW: 0x88e4,
  DYNAMIC_DRAW: 0x88e8,
  FLOAT: 0x1406,
  UNSIGNED_SHORT: 0x1403,
  UNSIGNED_BYTE: 0x1401,
  TRIANGLE_STRIP: 5,
  TRIANGLES: 4,
  VERTEX_SHADER: 0x8b31,
  FRAGMENT_SHADER: 0x8b30,
  COMPILE_STATUS: 0x8b81,
  LINK_STATUS: 0x8b82,
  BLEND: 0x0be2,
  DEPTH_TEST: 0x0b71,
  CULL_FACE: 0x0b44,
  SRC_ALPHA: 0x0302,
  ONE: 1,
  ONE_MINUS_SRC_ALPHA: 0x0303,
  ZERO: 0,
  COLOR_BUFFER_BIT: 0x4000,
  DEPTH_BUFFER_BIT: 0x0100,
  LEQUAL: 0x0203,
  TEXTURE_2D_ARRAY: 0x8c1a,
  TEXTURE0: 0x84c0,
  RGBA8: 0x8058,
  RGBA: 0x1908,
  TEXTURE_MIN_FILTER: 0x2801,
  TEXTURE_MAG_FILTER: 0x2800,
  TEXTURE_WRAP_S: 0x2802,
  TEXTURE_WRAP_T: 0x2803,
  LINEAR_MIPMAP_LINEAR: 0x2703,
  LINEAR: 0x2601,
  REPEAT: 0x2901,
  UNPACK_FLIP_Y_WEBGL: 0x9240,
};

const STRIDES = new Set([0, 36, 40, 44]);

function makeGL() {
  const buffers = new Map();
  const vaos = new Map();
  const gl = { ...GL, drawingBufferWidth: 0, drawingBufferHeight: 0, _draws: [], _tris: [] };
  let current = null;
  let elBuf = null;

  gl.createBuffer = () => {
    const b = { id: Symbol('buf'), bytes: 0, elems: 0 };
    buffers.set(b, b);
    return b;
  };
  gl.bindBuffer = (target, b) => {
    if (target === GL.ELEMENT_ARRAY_BUFFER) {
      elBuf = b;
      if (gl._vao) gl._vao.elBuf = b;
      return;
    }
    current = b;
  };
  gl.bufferData = (target, data, usage) => {
    const b = target === GL.ELEMENT_ARRAY_BUFFER ? elBuf : current;
    if (!b) return err('bufferData без bindBuffer');
    if (typeof data === 'number') {
      b.bytes = data;
      b.elems = target === GL.ELEMENT_ARRAY_BUFFER ? data / 2 : 0;
    } else if (data && typeof data.byteLength === 'number') {
      b.bytes = data.byteLength;
      if (target === GL.ELEMENT_ARRAY_BUFFER) {
        if (!(data instanceof Uint16Array)) err('индексы не Uint16Array');
        b.elems = data.length;
      }
    } else {
      return err('bufferData с невалидными данными: ' + typeof data);
    }
  };
  gl.bufferSubData = (target, offset, data) => {
    if (!current) return err('bufferSubData без bindBuffer');
    if (offset + data.byteLength > current.bytes) {
      err(`переполнение буфера: subData ${offset + data.byteLength} > ${current.bytes}`);
    }
    if (!(data instanceof Float32Array)) err('bufferSubData не Float32Array');
    if (data.length && !Number.isFinite(data[0])) err('в буфер улетел NaN');
  };

  gl.createVertexArray = () => {
    const v = { attrs: new Map(), div: new Map(), elBuf: null };
    vaos.set(v, v);
    return v;
  };
  gl.bindVertexArray = (v) => {
    gl._vao = v;
    if (v) elBuf = v.elBuf;
  };
  function checkVao() {
    if (!gl._vao) err('операция с атрибутами без bindVertexArray');
  }
  gl.enableVertexAttribArray = (loc) => {
    checkVao();
    gl._vao.attrs.set(loc, { buf: null, size: 0, stride: 0, offset: 0 });
  };
  gl.disableVertexAttribArray = (loc) => {
    checkVao();
    gl._vao.attrs.delete(loc);
  };
  gl.vertexAttribPointer = (loc, size, type, norm, stride, offset) => {
    checkVao();
    if (!current) return err('vertexAttribPointer без bindBuffer');
    const a = gl._vao.attrs.get(loc);
    if (!a) return err('vertexAttribPointer для выключенного атрибута ' + loc);
    if (!STRIDES.has(stride)) err(`неожиданный stride: ${stride}`);
    if (stride !== 0 && offset + size * 4 > stride) {
      err(`атрибут ${loc} выходит за stride ${stride} (offset ${offset}, size ${size})`);
    }
    a.buf = current;
    a.size = size;
    a.stride = stride;
    a.offset = offset;
  };
  gl.vertexAttribDivisor = (loc, d) => {
    checkVao();
    if (d !== 1) err('divisor для инстансов должен быть 1, получено ' + d);
    gl._vao.div.set(loc, d);
  };

  gl.createShader = (t) => ({ type: t, src: '' });
  gl.shaderSource = (s, src) => {
    s.src = src;
  };
  gl.compileShader = (s) => {
    if (!s.src.startsWith('#version 300 es')) err('шейдер без #version 300 es');
    if (s.src.includes('undefined')) err('шейдер содержит undefined');
    // flat/smooth/noperspective — квалификаторы GLSL, их нельзя брать именами
    for (const bad of ['flat', 'smooth', 'noperspective']) {
      if (new RegExp(`\\b(float|int|vec[234]|ivec[234])\\s+${bad}\\b`).test(s.src)) {
        err(`шейдер использует зарезервированное слово ${bad} как имя`);
      }
    }
    if (s.type === GL.VERTEX_SHADER) {
      if (!/layout\(location=0\) in vec[234] a/.test(s.src)) err('VS без layout(location=0) in a*');
      if (!/uniform mat4 uVP|void main/.test(s.src)) err('VS без uVP/main');
    } else {
      if (!s.src.includes('out vec4')) err('FS без out vec4');
      if (!s.src.includes('precision highp float')) err('FS без precision');
    }
    s.ok = true;
  };
  gl.getShaderParameter = (s, p) => (p === GL.COMPILE_STATUS ? !!s.ok : true);
  gl.getShaderInfoLog = () => '';

  gl.createProgram = () => ({ shaders: [], uniforms: new Map() });
  gl.attachShader = (p, s) => p.shaders.push(s);
  gl.linkProgram = (p) => {
    p.ok = p.shaders.length === 2;
    if (!p.ok) err('программа без двух шейдеров');
  };
  gl.getProgramParameter = (p, k) => (k === GL.LINK_STATUS ? !!p.ok : true);
  gl.getProgramInfoLog = () => '';
  gl.useProgram = (p) => {
    gl._program = p;
  };
  gl.getUniformLocation = (p, name) => {
    if (!p) err('getUniformLocation без программы');
    const loc = { name, prog: p };
    p.uniforms.set(name, loc);
    return loc;
  };

  function uniNum(name, v) {
    if (!Number.isFinite(v)) err(`uniform ${name} = ${v}`);
    return v;
  }
  gl.uniform1f = (loc, v) => {
    if (!loc) return err('uniform1f с null-loc');
    uniNum(loc.name, v);
    if (loc.name === 'uTan' && !(v > 0.05 && v < 3)) err('uTan вне разумного: ' + v);
    if (loc.name === 'uAspect' && !(v > 0.2 && v < 8)) err('uAspect вне разумного: ' + v);
    if (loc.name === 'uFogNear' && !(v > 1)) err('uFogNear подозрительный: ' + v);
  };
  gl.uniform1i = (loc, v) => {
    if (!loc) return err('uniform1i с null-loc');
    if (loc.name === 'uTex' && v !== 0) err('uTex должен быть 0, получено ' + v);
  };
  gl.uniform3f = (loc, a, b, c) => {
    if (!loc) return err('uniform3f с null-loc');
    for (const v of [a, b, c]) uniNum(loc.name, v);
    if (['uFwd', 'uRight', 'uUp', 'uLight'].includes(loc.name)) {
      const l = Math.hypot(a, b, c);
      if (Math.abs(l - 1) > 0.02) err(`uniform ${loc.name} не единичный: ${l.toFixed(3)}`);
    }
    if (loc.name === 'uUp' && !(b > 0.5)) err('uUp смотрит вниз: ' + b);
    if (loc.name === 'uRight' && !(a > 0)) err('uRight.x должен быть > 0: ' + a);
    if (loc.name === 'uEye' && !(b > 100)) err('uEye слишком низко: ' + b);
  };
  gl.uniformMatrix4fv = (loc, transpose, m) => {
    if (!loc) return err('uniformMatrix4fv с null-loc');
    if (transpose) err('uniformMatrix4fv с transpose=true');
    if (!m || m.length !== 16) return err('матрица не 16 элементов');
    for (let i = 0; i < 16; i++) if (!Number.isFinite(m[i])) return err(`матрица: m[${i}] NaN`);
    const bottom = Math.hypot(m[3], m[7], m[11]);
    if (Math.abs(bottom - 1) > 0.02) err(`нижняя строка VP не единичная: ${bottom.toFixed(3)}`);
    if (Math.abs(m[15]) > 20000) err('w-компонента VP подозрительная: ' + m[15]);
  };

  gl.createTexture = () => ({ id: Symbol('tex'), layers: 0, tiles: 0 });
  gl.bindTexture = () => {};
  gl.activeTexture = () => {};
  gl.pixelStorei = () => {};
  gl.texImage3D = (target, level, ifmt, w, h, depth, border, fmt, type, data) => {
    if (target !== GL.TEXTURE_2D_ARRAY) err('texImage3D не в 2D-массив');
    if (ifmt !== GL.RGBA8) err('формат текстурного массива не RGBA8: ' + ifmt);
    if (depth !== 16) err('слоёв в атласе должно быть 16, получено ' + depth);
    if (w !== h) err('тайл не квадратный: ' + w + 'x' + h);
    if (w < 64 || w > 2048) err('размер тайла подозрительный: ' + w);
    if (!data || data.length !== w * h * depth * 4) {
      err(`texImage3D: данных ${data ? data.length : 0}, ожидали ${w * h * depth * 4}`);
    }
  };
  gl.generateMipmap = () => {};
  gl.texParameteri = () => {};
  gl.texParameterf = () => {};
  gl.getExtension = () => null;

  gl.viewport = () => {};
  gl.clearColor = () => {};
  gl.clearDepth = () => {};
  gl.clear = () => {};
  gl.enable = () => {};
  gl.disable = () => {};
  gl.depthFunc = (f) => {
    if (f !== GL.LEQUAL) err('depthFunc не LEQUAL: ' + f);
  };
  gl.depthMask = () => {};
  gl.blendFunc = (a, b) => {
    const ok = [
      [GL.SRC_ALPHA, GL.ONE_MINUS_SRC_ALPHA],
      [GL.SRC_ALPHA, GL.ONE],
    ].some(([x, y]) => x === a && y === b);
    if (!ok) err(`странный blendFunc(${a},${b})`);
  };

  function checkAttrs(want) {
    if (!gl._vao) {
      err('draw без VAO');
      return false;
    }
    for (let loc = 0; loc <= want; loc++) {
      const a = gl._vao.attrs.get(loc);
      if (!a) {
        err('атрибут ' + loc + ' не включён перед draw');
        return false;
      }
      if (!a.buf) {
        err('атрибут ' + loc + ' без буфера');
        return false;
      }
    }
    return true;
  }

  gl.drawArrays = (mode, first, count) => {
    if (mode !== GL.TRIANGLE_STRIP) err('drawArrays не TRIANGLE_STRIP');
    if (count !== 4) err('drawArrays count != 4: ' + count);
    if (!gl._vao) return err('drawArrays без VAO');
  };

  gl.drawArraysInstanced = (mode, first, count, instances) => {
    if (mode !== GL.TRIANGLE_STRIP) err('draw не TRIANGLE_STRIP');
    if (count !== 4) err('draw count != 4: ' + count);
    if (instances <= 0) return;
    const top = Math.max(...gl._vao.attrs.keys());
    if (!checkAttrs(top)) return;
    gl._draws.push(instances);
  };

  gl.drawElementsInstanced = (mode, count, type, offset, instances) => {
    if (mode !== GL.TRIANGLES) err('drawElements не TRIANGLES');
    if (type !== GL.UNSIGNED_SHORT) err('индексы не UNSIGNED_SHORT');
    if (!gl._vao) return err('drawElements без VAO');
    if (!gl._vao.elBuf) return err('drawElements без индексного буфера');
    if (count > gl._vao.elBuf.elems) {
      err(`drawElements: индексов ${count} > в буфере ${gl._vao.elBuf.elems}`);
    }
    for (let loc = 4; loc <= 7; loc++) {
      if (gl._vao.div.get(loc) !== 1) err('инстансный атрибут ' + loc + ' без divisor=1');
    }
    if (!checkAttrs(7)) return;
    if (instances <= 0) return;
    gl._draws.push(instances);
    gl._tris.push((count / 3) * instances);
  };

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
const texSrc = fs.readFileSync(path.join(root, 'web/textures.js'), 'utf8');
const gameSrc = fs.readFileSync(path.join(root, 'web/game.js'), 'utf8');
const src = texSrc + '\n' + gameSrc;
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
