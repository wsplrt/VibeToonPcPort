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

/* ────────────────────────────── WebGL2: 3D-сцена ────────────────────────────── */

const gl = canvas.getContext('webgl2', {
  antialias: false,
  alpha: false,
  depth: true,
  stencil: false,
  desynchronized: true,
  powerPreference: 'high-performance',
  preserveDrawingBuffer: false,
});

const FOG = [0.048, 0.026, 0.036];
const LIGHT_DIR = [0.42, 0.82, 0.38];

/* земля: полноэкранный квад, луч в плоскость y=0, тайлинг из текстурного массива */
const GROUND_VS = `#version 300 es
precision highp float;
layout(location=0) in vec2 aPos;
out vec2 vNdc;
void main() {
  vNdc = aPos;
  gl_Position = vec4(aPos, 0.0, 1.0);
}`;

const GROUND_FS = `#version 300 es
precision highp float;
precision highp sampler2DArray;
in vec2 vNdc;
uniform vec3 uEye, uFwd, uRight, uUp, uFog;
uniform float uTan, uAspect, uArena, uTime;
uniform sampler2DArray uTex;
out vec4 o;

float h21(vec2 p) {
  return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453);
}

void main() {
  vec3 d = normalize(uFwd + uRight * (vNdc.x * uTan * uAspect) + uUp * (vNdc.y * uTan));
  if (d.y > -0.015) {
    o = vec4(uFog, 1.0);
    return;
  }
  float t = -uEye.y / d.y;
  vec3 p = uEye + d * t;
  float r = length(p.xz);

  vec4 dirt = texture(uTex, vec3(p.xz / 300.0, 6.0));
  vec2 rot = vec2(p.x * 0.82 - p.z * 0.57, p.x * 0.57 + p.z * 0.82) / 133.0;
  vec4 dirt2 = texture(uTex, vec3(rot, 6.0));
  vec4 stone = texture(uTex, vec3(p.xz / 82.0, 11.0));
  vec3 col = mix(dirt.rgb, dirt2.rgb, 0.42);
  col = mix(col, stone.rgb, 0.26);

  // засохшая кровь: маска берётся из альфы тайла, а не из клеток
  vec4 blood = texture(uTex, vec3(p.xz / 760.0, 7.0));
  vec4 blood2 = texture(uTex, vec3(p.xz / 210.0, 14.0));
  float bmask = clamp(blood.a * 0.9 + blood2.a * 0.35, 0.0, 1.0);
  col = mix(col, col * 0.48 + vec3(0.13, 0.015, 0.02), bmask * 0.5);

  // край арены: тьма + багровое свечение
  float edge = smoothstep(uArena - 60.0, uArena + 140.0, r);
  col *= 1.0 - edge * 0.86;
  float pulse = 0.5 + 0.5 * sin(uTime * 1.7 - r * 0.004);
  col += vec3(0.20, 0.03, 0.05) * edge * (0.35 + pulse * 0.65);

  // туман по глубине
  float fog = clamp((t - 1500.0) / 5200.0, 0.0, 1.0);
  col = mix(col, uFog, fog * 0.9);

  // виньетка
  col *= 1.0 - 0.22 * dot(vNdc, vNdc);
  o = vec4(col, 1.0);
}`;

/* модели: инстансы с юлой, ступенчатой анимацией конечностей и ламбертом */
const MODEL_VS = `#version 300 es
precision highp float;
layout(location=0) in vec3 aPos;
layout(location=1) in vec3 aNrm;
layout(location=2) in vec2 aUv;
layout(location=3) in vec2 aAnim;
layout(location=4) in vec3 iPos;
layout(location=5) in vec2 iYawScale;
layout(location=6) in vec2 iPhaseAmp;
layout(location=7) in vec4 iColor;
uniform mat4 uVP;
out vec3 vN;
out vec2 vUv;
out vec4 vColor;
out float vY;
out float vDist;

void main() {
  float yaw = iYawScale.x;
  float scale = iYawScale.y;
  vec3 p = aPos * scale;
  vec3 n = aNrm;

  if (abs(aAnim.x) > 0.001) {
    float ang = sin(iPhaseAmp.x * 6.2831853) * iPhaseAmp.y * aAnim.x;
    float s = sin(ang);
    float c = cos(ang);
    float hinge = aAnim.y * scale;
    float oy = p.y - hinge;
    float px = p.x * c - oy * s;
    p.y = hinge + p.x * s + oy * c;
    p.x = px;
    float nx = n.x * c - n.y * s;
    n.y = n.x * s + n.y * c;
    n.x = nx;
  }

  float cy = cos(yaw);
  float sy = sin(yaw);
  vec3 w;
  w.x = iPos.x + p.x * cy - p.z * sy;
  w.y = iPos.y + p.y;
  w.z = iPos.z + p.x * sy + p.z * cy;
  vec3 wn;
  wn.x = n.x * cy - n.z * sy;
  wn.y = n.y;
  wn.z = n.x * sy + n.z * cy;

  vN = wn;
  vUv = aUv;
  vColor = iColor;
  vY = w.y;
  vec4 cp = uVP * vec4(w, 1.0);
  vDist = cp.w;
  gl_Position = cp;
}`;

const MODEL_FS = `#version 300 es
precision highp float;
precision highp sampler2DArray;
in vec3 vN;
in vec2 vUv;
in vec4 vColor;
in float vY;
in float vDist;
uniform sampler2DArray uTex;
uniform vec3 uFog, uLight;
uniform float uFogNear, uFogFar;
out vec4 o;

void main() {
  vec2 auv = vUv * 4.0;
  float layer = floor(auv.y) * 4.0 + floor(auv.x);
  vec2 luv = fract(auv);
  vec4 tex = texture(uTex, vec3(luv, layer));
  if (tex.a < 0.4) discard;

  vec3 n = normalize(vN);
  float diff = max(dot(n, uLight), 0.0);
  float amb = 0.30 + 0.22 * clamp(n.y, 0.0, 1.0);
  float rim = pow(1.0 - clamp(dot(n, uLight), 0.0, 1.0), 2.5) * 0.35;
  vec3 col = tex.rgb * vColor.rgb * (amb + diff * 1.05 + rim);

  // отскок света от кровавой земли
  col += tex.rgb * vec3(0.42, 0.07, 0.05) * (1.0 - clamp(vY / 260.0, 0.0, 1.0)) * 0.3;

  float fog = clamp((vDist - uFogNear) / (uFogFar - uFogNear), 0.0, 1.0);
  col = mix(col, uFog, fog * 0.92);
  o = vec4(col, 1.0);
}`;

/* билборды: кровь, гибсы, искры, полоски hp */
const BIL_VS = `#version 300 es
precision highp float;
layout(location=0) in vec2 aCorner;
layout(location=1) in vec3 iPos;
layout(location=2) in float iSize;
layout(location=3) in float iRot;
layout(location=4) in float iTile;
layout(location=5) in vec4 iColor;
uniform mat4 uVP;
uniform vec3 uRight, uUp;
out vec2 vUv;
out vec4 vColor;
out float vTile;
out float vDist;

void main() {
  float c = cos(iRot);
  float s = sin(iRot);
  // полоски hp (тайлы 99/100) — плоские прямоугольники, остальное квадраты
  float flatK = iTile > 98.5 ? 0.13 : 1.0;
  vec2 q = vec2(aCorner.x * c - aCorner.y * s, aCorner.x * s + aCorner.y * c) * iSize;
  q.y *= flatK;
  vec3 w = iPos + uRight * q.x + uUp * q.y;
  vUv = aCorner + 0.5;
  vColor = iColor;
  vTile = iTile;
  vec4 cp = uVP * vec4(w, 1.0);
  vDist = cp.w;
  gl_Position = cp;
}`;

const BIL_FS = `#version 300 es
precision highp float;
precision highp sampler2DArray;
in vec2 vUv;
in vec4 vColor;
in float vTile;
in float vDist;
uniform sampler2DArray uTex;
uniform float uFogFar;
out vec4 o;

void main() {
  float a = vColor.a;
  vec3 col = vColor.rgb;
  if (vTile > 98.5) {
    // полоска hp — без текстуры
    o = vec4(col, a);
    return;
  }
  vec4 tex = texture(uTex, vec3(vUv, vTile));
  if (tex.a < 0.02) discard;
  col *= tex.rgb;
  a *= tex.a;
  a *= 1.0 - clamp((vDist - uFogFar * 0.55) / (uFogFar * 0.6), 0.0, 0.85);
  o = vec4(col, a);
}`;

/* декали: лужи крови и мягкие тени на земле */
const DECAL_VS = `#version 300 es
precision highp float;
layout(location=0) in vec2 aCorner;
layout(location=1) in vec2 iXZ;
layout(location=2) in float iSize;
layout(location=3) in float iRot;
layout(location=4) in float iTile;
layout(location=5) in vec4 iColor;
uniform mat4 uVP;
out vec2 vUv;
out vec4 vColor;
out float vTile;
out float vDist;

void main() {
  float c = cos(iRot);
  float s = sin(iRot);
  vec2 q = vec2(aCorner.x * c - aCorner.y * s, aCorner.x * s + aCorner.y * c) * iSize;
  vec3 w = vec3(iXZ.x + q.x, 0.5, iXZ.y + q.y);
  vUv = aCorner + 0.5;
  vColor = iColor;
  vTile = iTile;
  vec4 cp = uVP * vec4(w, 1.0);
  vDist = cp.w;
  gl_Position = cp;
}`;

const DECAL_FS = `#version 300 es
precision highp float;
precision highp sampler2DArray;
in vec2 vUv;
in vec4 vColor;
in float vTile;
in float vDist;
uniform sampler2DArray uTex;
out vec4 o;

void main() {
  vec4 tex = texture(uTex, vec3(vUv, vTile));
  float a = tex.a * vColor.a;
  if (a < 0.01) discard;
  o = vec4(tex.rgb * vColor.rgb, a);
}`;

/* ─────────────────────────────── GL-объекты ─────────────────────────────── */

let progGround = null;
let progModel = null;
let progBil = null;
let progDecal = null;
let atlasTex = null;
let quadBuf = null;
let groundVao = null;
let bilVao = null;
let bilVbo = null;
let glowVao = null;
let glowVbo = null;
let decalVao = null;
let decalVbo = null;
let instVbo = null;
let models = []; // { vao, quads, verts }
let totalTris = 0;

const INST_STRIDE = 11;
const BIL_STRIDE = 10;
const DECAL_STRIDE = 9;

function compileShader(type, src) {
  const sh = gl.createShader(type);
  gl.shaderSource(sh, src);
  gl.compileShader(sh);
  if (!gl.getShaderParameter(sh, gl.COMPILE_STATUS)) {
    throw new Error('shader: ' + gl.getShaderInfoLog(sh));
  }
  return sh;
}

function makeProgram(vs, fs, uniforms) {
  const p = gl.createProgram();
  gl.attachShader(p, compileShader(gl.VERTEX_SHADER, vs));
  gl.attachShader(p, compileShader(gl.FRAGMENT_SHADER, fs));
  gl.linkProgram(p);
  if (!gl.getProgramParameter(p, gl.LINK_STATUS)) {
    throw new Error('program: ' + gl.getProgramInfoLog(p));
  }
  const u = {};
  for (const n of uniforms) u[n] = gl.getUniformLocation(p, n);
  return { p, u };
}

function dynBuf(floats) {
  const b = gl.createBuffer();
  b.floatCap = floats;
  gl.bindBuffer(gl.ARRAY_BUFFER, b);
  gl.bufferData(gl.ARRAY_BUFFER, floats * 4, gl.DYNAMIC_DRAW);
  return b;
}

function uploadInst(buf, arr) {
  gl.bindBuffer(gl.ARRAY_BUFFER, buf);
  if (buf.floatCap < arr.length) {
    buf.floatCap = Math.ceil(arr.length * 1.5) + 4096;
    gl.bufferData(gl.ARRAY_BUFFER, buf.floatCap * 4, gl.DYNAMIC_DRAW);
  }
  gl.bufferSubData(gl.ARRAY_BUFFER, 0, arr);
}

/* текстурный массив 16 слоёв из процедурного атласа */
function makeAtlas() {
  const atlas = buildAtlas(1024);
  const layers = splitLayers(atlas);
  const total = layers.reduce((s, l) => s + l.length, 0);
  const flat = new Uint8Array(total);
  let off = 0;
  for (const l of layers) {
    flat.set(l, off);
    off += l.length;
  }
  const tex = gl.createTexture();
  gl.bindTexture(gl.TEXTURE_2D_ARRAY, tex);
  gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
  gl.texImage3D(
    gl.TEXTURE_2D_ARRAY, 0, gl.RGBA8,
    atlas.tileSize, atlas.tileSize, layers.length, 0,
    gl.RGBA, gl.UNSIGNED_BYTE, flat,
  );
  gl.generateMipmap(gl.TEXTURE_2D_ARRAY);
  gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_MIN_FILTER, gl.LINEAR_MIPMAP_LINEAR);
  gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
  gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_WRAP_S, gl.REPEAT);
  gl.texParameteri(gl.TEXTURE_2D_ARRAY, gl.TEXTURE_WRAP_T, gl.REPEAT);
  const aniso = gl.getExtension('EXT_texture_filter_anisotropic');
  if (aniso) gl.texParameterf(gl.TEXTURE_2D_ARRAY, aniso.TEXTURE_MAX_ANISOTROPY_EXT, 4);
  return tex;
}

function initGL() {
  progGround = makeProgram(GROUND_VS, GROUND_FS, [
    'uEye', 'uFwd', 'uRight', 'uUp', 'uFog', 'uTan', 'uAspect', 'uArena', 'uTime', 'uTex',
  ]);
  progModel = makeProgram(MODEL_VS, MODEL_FS, [
    'uVP', 'uTex', 'uFog', 'uLight', 'uFogNear', 'uFogFar',
  ]);
  progBil = makeProgram(BIL_VS, BIL_FS, ['uVP', 'uRight', 'uUp', 'uTex', 'uFogFar']);
  progDecal = makeProgram(DECAL_VS, DECAL_FS, ['uVP', 'uTex']);

  atlasTex = makeAtlas();

  quadBuf = gl.createBuffer();
  gl.bindBuffer(gl.ARRAY_BUFFER, quadBuf);
  gl.bufferData(
    gl.ARRAY_BUFFER,
    new Float32Array([-0.5, -0.5, 0.5, -0.5, -0.5, 0.5, 0.5, 0.5]),
    gl.STATIC_DRAW,
  );

  groundVao = gl.createVertexArray();
  gl.bindVertexArray(groundVao);
  gl.bindBuffer(gl.ARRAY_BUFFER, quadBuf);
  gl.enableVertexAttribArray(0);
  gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
  gl.bindVertexArray(null);

  instVbo = dynBuf(4096 * INST_STRIDE);

  bilVbo = dynBuf(4096 * BIL_STRIDE);
  bilVao = makeInstVao(bilVbo, [
    [1, 3, 0],
    [2, 1, 12],
    [3, 1, 16],
    [4, 1, 20],
    [5, 4, 24],
  ]);

  glowVbo = dynBuf(2048 * BIL_STRIDE);
  glowVao = makeInstVao(glowVbo, [
    [1, 3, 0],
    [2, 1, 12],
    [3, 1, 16],
    [4, 1, 20],
    [5, 4, 24],
  ]);

  decalVbo = dynBuf(4096 * DECAL_STRIDE);
  decalVao = makeInstVao(decalVbo, [
    [1, 2, 0],
    [2, 1, 8],
    [3, 1, 12],
    [4, 1, 16],
    [5, 4, 20],
  ]);

  gl.clearColor(FOG[0], FOG[1], FOG[2], 1.0);
  gl.clearDepth(1.0);
  gl.enable(gl.DEPTH_TEST);
  gl.depthFunc(gl.LEQUAL);
  gl.disable(gl.CULL_FACE);
  gl.enable(gl.BLEND);
  gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
  gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
}

function makeInstVao(vbo, attrs) {
  const vao = gl.createVertexArray();
  gl.bindVertexArray(vao);
  gl.bindBuffer(gl.ARRAY_BUFFER, quadBuf);
  gl.enableVertexAttribArray(0);
  gl.vertexAttribPointer(0, 2, gl.FLOAT, false, 0, 0);
  gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
  let stride = 0;
  for (const a of attrs) stride = Math.max(stride, a[2] + a[1] * 4);
  for (const [loc, n, off] of attrs) {
    gl.enableVertexAttribArray(loc);
    gl.vertexAttribPointer(loc, n, gl.FLOAT, false, stride, off);
    gl.vertexAttribDivisor(loc, 1);
  }
  gl.bindVertexArray(null);
  return vao;
}

/* меши грузятся из wasm один раз */
function uploadMeshes() {
  const n = E.vt_mesh_count();
  const VSTRIDE = 10;
  const IS = INST_STRIDE * 4;
  for (let i = 0; i < n; i++) {
    const vlen = E.vt_mesh_verts_len(i);
    const ilen = E.vt_mesh_idx_len(i);
    const verts = new Float32Array(wasmMemory.buffer, E.vt_mesh_verts_ptr(i), vlen * VSTRIDE).slice();
    const idx = new Uint16Array(wasmMemory.buffer, E.vt_mesh_idx_ptr(i), ilen).slice();

    const vbo = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
    gl.bufferData(gl.ARRAY_BUFFER, verts, gl.STATIC_DRAW);
    const ibo = gl.createBuffer();
    gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, ibo);
    gl.bufferData(gl.ELEMENT_ARRAY_BUFFER, idx, gl.STATIC_DRAW);

    const vao = gl.createVertexArray();
    gl.bindVertexArray(vao);
    gl.bindBuffer(gl.ARRAY_BUFFER, vbo);
    const S = VSTRIDE * 4;
    gl.enableVertexAttribArray(0);
    gl.vertexAttribPointer(0, 3, gl.FLOAT, false, S, 0);
    gl.enableVertexAttribArray(1);
    gl.vertexAttribPointer(1, 3, gl.FLOAT, false, S, 12);
    gl.enableVertexAttribArray(2);
    gl.vertexAttribPointer(2, 2, gl.FLOAT, false, S, 24);
    gl.enableVertexAttribArray(3);
    gl.vertexAttribPointer(3, 2, gl.FLOAT, false, S, 32);
    gl.bindBuffer(gl.ELEMENT_ARRAY_BUFFER, ibo);
    gl.bindBuffer(gl.ARRAY_BUFFER, instVbo);
    gl.enableVertexAttribArray(4);
    gl.vertexAttribPointer(4, 3, gl.FLOAT, false, IS, 0);
    gl.vertexAttribDivisor(4, 1);
    gl.enableVertexAttribArray(5);
    gl.vertexAttribPointer(5, 2, gl.FLOAT, false, IS, 12);
    gl.vertexAttribDivisor(5, 1);
    gl.enableVertexAttribArray(6);
    gl.vertexAttribPointer(6, 2, gl.FLOAT, false, IS, 20);
    gl.vertexAttribDivisor(6, 1);
    gl.enableVertexAttribArray(7);
    gl.vertexAttribPointer(7, 4, gl.FLOAT, false, IS, 28);
    gl.vertexAttribDivisor(7, 1);
    gl.bindVertexArray(null);

    models.push({ vao, idx: ilen / 3, verts: vlen });
    totalTris += ilen / 3;
  }
}

function bindAtlas(unit) {
  gl.activeTexture(gl.TEXTURE0 + unit);
  gl.bindTexture(gl.TEXTURE_2D_ARRAY, atlasTex);
  return unit;
}

function drawFrame(cam) {
  gl.viewport(0, 0, canvas.width, canvas.height);
  gl.clearColor(FOG[0], FOG[1], FOG[2], 1.0);
  gl.clear(gl.COLOR_BUFFER_BIT | gl.DEPTH_BUFFER_BIT);

  const vp = new Float32Array(wasmMemory.buffer, E.vt_vp_ptr(), 16);
  vpCache = vp;
  const fogNear = cam[4];
  const fogFar = cam[5];
  const tanFov = Math.tan(cam[3] * 0.5);
  const aspect = view.w / view.h;

  // ── земля
  gl.disable(gl.DEPTH_TEST);
  gl.depthMask(false);
  gl.disable(gl.BLEND);
  gl.useProgram(progGround.p);
  const g = progGround.u;
  gl.uniform3f(g.uEye, cam[0], cam[1], cam[2]);
  gl.uniform3f(g.uFwd, cam[8], cam[9], cam[10]);
  gl.uniform3f(g.uRight, cam[11], cam[12], cam[13]);
  gl.uniform3f(g.uUp, cam[14], cam[15], cam[16]);
  gl.uniform3f(g.uFog, FOG[0], FOG[1], FOG[2]);
  gl.uniform1f(g.uTan, tanFov);
  gl.uniform1f(g.uAspect, aspect);
  gl.uniform1f(g.uArena, cam[20]);
  gl.uniform1f(g.uTime, cam[21]);
  gl.uniform1i(g.uTex, bindAtlas(0));
  gl.bindVertexArray(groundVao);
  gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);

  // ── декали (лужи крови, тени) — на землю, до моделей
  const decalN = E.vt_decal_len();
  if (decalN > 0) {
    const arr = new Float32Array(wasmMemory.buffer, E.vt_decal_ptr(), decalN * DECAL_STRIDE);
    uploadInst(decalVbo, arr);
    gl.enable(gl.BLEND);
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
    gl.useProgram(progDecal.p);
    gl.uniformMatrix4fv(progDecal.u.uVP, false, vp);
    gl.uniform1i(progDecal.u.uTex, bindAtlas(0));
    gl.bindVertexArray(decalVao);
    gl.drawArraysInstanced(gl.TRIANGLE_STRIP, 0, 4, decalN);
  }

  // ── модели
  gl.enable(gl.DEPTH_TEST);
  gl.depthMask(true);
  gl.disable(gl.BLEND);
  gl.useProgram(progModel.p);
  const m = progModel.u;
  gl.uniformMatrix4fv(m.uVP, false, vp);
  gl.uniform3f(m.uFog, FOG[0], FOG[1], FOG[2]);
  gl.uniform3f(m.uLight, LIGHT_DIR[0], LIGHT_DIR[1], LIGHT_DIR[2]);
  gl.uniform1f(m.uFogNear, fogNear);
  gl.uniform1f(m.uFogFar, fogFar);
  gl.uniform1i(m.uTex, bindAtlas(0));
  for (let i = 0; i < models.length; i++) {
    const n = E.vt_inst_len(i);
    if (n <= 0) continue;
    const arr = new Float32Array(wasmMemory.buffer, E.vt_inst_ptr(i), n * INST_STRIDE);
    uploadInst(instVbo, arr);
    gl.bindVertexArray(models[i].vao);
    gl.drawElementsInstanced(gl.TRIANGLES, models[i].idx, gl.UNSIGNED_SHORT, 0, n);
  }

  // ── билборды крови/гибсов
  gl.enable(gl.BLEND);
  gl.depthMask(false);
  const bilN = E.vt_bil_len();
  if (bilN > 0) {
    const arr = new Float32Array(wasmMemory.buffer, E.vt_bil_ptr(), bilN * BIL_STRIDE);
    uploadInst(bilVbo, arr);
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA);
    gl.useProgram(progBil.p);
    const b = progBil.u;
    gl.uniformMatrix4fv(b.uVP, false, vp);
    gl.uniform3f(b.uRight, cam[11], cam[12], cam[13]);
    gl.uniform3f(b.uUp, cam[14], cam[15], cam[16]);
    gl.uniform1i(b.uTex, bindAtlas(0));
    gl.uniform1f(b.uFogFar, fogFar);
    gl.bindVertexArray(bilVao);
    gl.drawArraysInstanced(gl.TRIANGLE_STRIP, 0, 4, bilN);
  }

  // ── аддитивные искры/вспышки
  const glowN = E.vt_glow_len();
  if (glowN > 0) {
    const arr = new Float32Array(wasmMemory.buffer, E.vt_glow_ptr(), glowN * BIL_STRIDE);
    uploadInst(glowVbo, arr);
    gl.blendFunc(gl.SRC_ALPHA, gl.ONE);
    gl.useProgram(progBil.p);
    const b = progBil.u;
    gl.uniformMatrix4fv(b.uVP, false, vp);
    gl.uniform3f(b.uRight, cam[11], cam[12], cam[13]);
    gl.uniform3f(b.uUp, cam[14], cam[15], cam[16]);
    gl.uniform1i(b.uTex, bindAtlas(0));
    gl.uniform1f(b.uFogFar, fogFar);
    gl.bindVertexArray(glowVao);
    gl.drawArraysInstanced(gl.TRIANGLE_STRIP, 0, 4, glowN);
  }

  gl.bindVertexArray(null);
  gl.depthMask(true);
  gl.disable(gl.BLEND);
  gl.enable(gl.DEPTH_TEST);
}

/* ────────────────────────────── загрузка wasm ────────────────────────────── */

let wasmMemory = null;
let E = null;
let camCache = null;
let vpCache = null;

/* панорама звука: проекция мировой точки в NDC по матрице камеры */
function audioPan(x, z) {
  const v = vpCache;
  if (!v) return 0;
  const cw = v[3] * x + v[11] * z + v[15];
  if (Math.abs(cw) < 1e-4) return 0;
  const cx = (v[0] * x + v[8] * z + v[12]) / cw;
  return Math.max(-1, Math.min(1, cx));
}

const wasmImports = {
  env: {
    js_sfx: (kind, x, y, gain) => {
      if (!E || !vpCache) return;
      Sfx.play(kind, audioPan(x, y), gain);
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
  camCache = new Float32Array(wasmMemory.buffer, E.vt_cam_ptr(), 32);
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

  // ── 3D-сцена
  drawFrame(camView());

  // ── HUD
  const hud = hudView();
  updateHud(hud);

  fpsAvg += (1 / dt - fpsAvg) * 0.06;
  if (frameCount % 30 === 0) {
    el.fps.textContent =
      `${Math.round(fpsAvg)} FPS · ${Math.round(hud[8])} тварей · ${maxEnemies} лимит`;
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
    uploadMeshes();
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
