// Рисование слоя: Stroke FBO, штампы (instanced quads), зерно кисти, запекание превью, Undo-прямоугольники, превью кистей.
#include <algorithm>
#include <cmath>
#include <stdexcept>

#include "common/Log.h"
#include "render/PackPolicy.h"
#include "render/PaintBackupPolicy.h"
#include "render/PaintUndoBudget.h"
#include "render/GlUtil.h"
#include "render/GlState.h"
#include "render/GradientMath.h"
#include "render/Renderer.h"

namespace vt {
namespace {

// Штамп: единичный квадрат (aQuad 0..1) растягивается до диаметра + 1.5 px запаса на сглаживание края.
// vWorld - позиция пикселя в координатах слоя (пиксели): по ней зерно привязывается к холсту, а не к штампу.
const char* kDabVert = R"(#version 300 es
layout(location = 0) in vec2 aQuad;
layout(location = 1) in vec4 aDab;      // x, y (пиксели слоя), радиус (пиксели), непрозрачность штампа
layout(location = 2) in float aRot;     // a_DabRotation: поворот штампа (радианы)
layout(location = 3) in vec4 aExt;      // 0.3.0: размытие края, сдвиг тона, насыщенности, яркости
uniform vec2 uSize;                      // размер цели в пикселях
out vec4 vExt;
out vec2 vLocal;
out vec2 vWorld;
out float vOpacity;
out float vRadius;
out float vAngle;
void main() {
    vec2 local = aQuad * 2.0 - 1.0;
    vLocal = local;
    vOpacity = aDab.w;
    vRadius = aDab.z;
    vAngle = aRot;
    vExt = aExt;
    float cs = cos(aRot), sn = sin(aRot);
    vec2 off = local * (aDab.z + 1.5);
    vec2 p = aDab.xy + vec2(cs * off.x - sn * off.y, sn * off.x + cs * off.y);   // квад поворачивается, vLocal остаётся в осях штампа
    vWorld = p;
    // строка 0 текстуры = верх слоя: y не переворачивается, как и у остальных слоёв
    gl_Position = vec4(p / uSize * 2.0 - 1.0, 0.0, 1.0);
}
)";

// Круг: мягкий край от radius*hardness до radius (smoothstep), у hardness = 1 - сглаживание в 1 px.
// Квадрат: бинарная отсечка step() без smoothstep (пиксель-арт, маркер).
// Итоговая альфа = shapeAlpha * grainAlpha * flow (давление меняет радиус штампа).
// Зерно: MOVING - по UV штампа; CANVAS - grainUV = worldPos / (grainTextureSize * grainScale), текстура GL_REPEAT.
// Вывод premultiplied: цвет * alpha; ластик пишет только маску alpha.
const char* kDabFrag = R"(#version 300 es
precision highp float;
in vec2 vLocal;
in vec2 vWorld;
in float vOpacity;
in float vRadius;
in float vAngle;
in vec4 vExt;
uniform vec3 uColor;
uniform float uHardness;
uniform int uShape;
uniform float uRoundness;             // 1 - круг/квадрат, меньше - сплющивание по оси Y штампа
uniform int uCurve;                   // 1 - двойной smoothstep (градиентное перо)
uniform int uErase;
uniform int uGrainMode;
uniform sampler2D uGrain;
uniform vec2 uGrainSize;
uniform float uGrainScale;
uniform float uGrainContrast;
// 0.3.0: свои кисти
uniform sampler2D uTip;               // кончик: маска R8 (блок 1), вписана в квадрат штампа с сохранением пропорций
uniform float uTipStrength;           // 0 - кончика нет; доля маски кончика против круга/квадрата
uniform vec2 uTipAspect;
uniform float uShapeSmooth;           // 0 - жёсткий порог маски, 1 - плавная
uniform sampler2D uPat;               // узор: маска R8 (блок 2), GL_REPEAT
uniform int uPatMode;                 // 0 - нет, 1 - на холсте, 2 - в штампе
uniform float uPatStrength;
uniform float uPatLower;              // нижний предел: в «дырах» узора остаётся столько краски
uniform float uPatScale;
uniform float uPatAngle;
uniform float uPatSmooth;
uniform vec2 uPatOff;
uniform vec2 uPatSize;
uniform int uType;                    // 0 - моно, 1 - акварель (мокрые края), 2 - двойная (узор как вторая форма)
uniform int uHsv;                     // 1 - разброс цвета штампов
out vec4 outColor;
vec3 rgb2hsv(vec3 c) {
    vec4 K = vec4(0.0, -1.0 / 3.0, 2.0 / 3.0, -1.0);
    vec4 p = mix(vec4(c.bg, K.wz), vec4(c.gb, K.xy), step(c.b, c.g));
    vec4 q = mix(vec4(p.xyw, c.r), vec4(c.r, p.yzx), step(p.x, c.r));
    float d = q.x - min(q.w, q.y);
    float e = 1.0e-10;
    return vec3(abs(q.z + (q.w - q.y) / (6.0 * d + e)), d / (q.x + e), q.x);
}
vec3 hsv2rgb(vec3 c) {
    vec3 p = abs(fract(c.xxx + vec3(1.0, 2.0 / 3.0, 1.0 / 3.0)) * 6.0 - 3.0);
    return c.z * mix(vec3(1.0), clamp(p - 1.0, 0.0, 1.0), c.y);
}
void main() {
    vec2 q = vLocal * (vRadius + 1.5);
    q.y /= max(uRoundness, 0.05);
    float blur = clamp(vExt.x, 0.0, 1.0);
    float a;
    if (uShape == 1) {
        float m = max(abs(q.x), abs(q.y));
        a = blur > 0.0 ? clamp((vRadius + 0.5 - m) / max(vRadius * blur, 1.0), 0.0, 1.0) : step(m, vRadius);
    } else {
        float soft = max(vRadius * (1.0 - uHardness * (1.0 - blur)), 1.0);
        float t = clamp((vRadius + 0.5 - length(q)) / soft, 0.0, 1.0);
        a = t * t * (3.0 - 2.0 * t);
        if (uCurve == 1) a = a * a * (3.0 - 2.0 * a);
    }
    if (uTipStrength > 0.0) {
        vec2 tuv = q / max(vRadius, 0.5) / (2.0 * uTipAspect) + 0.5;
        float inside = step(0.0, tuv.x) * step(tuv.x, 1.0) * step(0.0, tuv.y) * step(tuv.y, 1.0);
        float t = texture(uTip, clamp(tuv, 0.0, 1.0), blur * 4.0).r * inside;
        t = mix(step(0.5, t), t, uShapeSmooth);
        a = mix(a, t, uTipStrength);
    }
    if (uPatMode != 0) {
        float ang = uPatAngle + (uType == 2 ? vAngle * 1.618 : 0.0);
        float ca = cos(ang), sa = sin(ang);
        // 0.3.2: смещение действует и «По штампу» (раньше только на холсте - ползунки X/Y ничего не меняли)
        vec2 pq = uPatMode == 1 ? vWorld - uPatOff : q - uPatOff;
        pq = vec2(ca * pq.x - sa * pq.y, sa * pq.x + ca * pq.y);
        vec2 puv = uPatMode == 1 ? pq / (uPatSize * uPatScale) : pq / (2.0 * max(vRadius, 0.5) * uPatScale) + 0.5;
        float pv = texture(uPat, puv).r;
        pv = mix(step(0.5, pv), pv, uPatSmooth);
        pv = uPatLower + (1.0 - uPatLower) * pv;
        a *= mix(1.0, pv, uPatStrength);
    }
    if (uType == 1) {
        // акварель: середина штампа светлее, у края - «мокрая» кайма; перекрытия копятся (смешивание «поверх»)
        float rim = 4.0 * a * (1.0 - a);
        a *= 0.45 + 0.55 * rim;
    }
    if (uGrainMode != 0) {
        // MOVING: зерно в пикселях штампа (едет и поворачивается вместе с ним);
        // CANVAS: зерно на холсте, но штрихи идут вдоль направления (поворот UV на угол штампа).
        vec2 guv = vWorld;
        if (uGrainMode == 2) {
            float cs = cos(vAngle), sn = sin(vAngle);
            guv = vec2(cs * vWorld.x - sn * vWorld.y, sn * vWorld.x + cs * vWorld.y);
        }
        vec2 uv = uGrainMode == 1 ? vLocal * (vRadius + 1.5) / (uGrainSize * uGrainScale) + 0.5 : guv / (uGrainSize * uGrainScale);
        float g = texture(uGrain, uv).r;
        g = clamp((g - 0.5) * uGrainContrast + 0.5, 0.0, 1.0);
        a *= g;
    }
    a *= vOpacity;
    if (a <= 0.0) discard;
    vec3 col = uColor;
    if (uHsv == 1 && uErase == 0) {
        vec3 hsv = rgb2hsv(col);
        hsv.x = fract(hsv.x + vExt.y + 1.0);
        hsv.y = clamp(hsv.y + vExt.z, 0.0, 1.0);
        hsv.z = clamp(hsv.z + vExt.w, 0.0, 1.0);
        col = hsv2rgb(hsv);
    }
    outColor = uErase == 1 ? vec4(a) : vec4(col * a, a);
}
)";

// The screen-space projection keeps the A→B angle correct for rotated/nonuniformly scaled layers.
const char* kGradientVert = R"(#version 300 es
layout(location=0) in vec2 aPos;
out vec2 uv;
void main() { uv = aPos; gl_Position = vec4(aPos * 2.0 - 1.0, 0.0, 1.0); }
)";
const char* kGradientFrag = R"(#version 300 es
precision highp float;
in vec2 uv;
uniform vec2 origin, axisX, axisY, startPoint, endPoint;
uniform vec3 color;
uniform int radial;
out vec4 outColor;
void main() {
    vec2 p = origin + uv.x * axisX + uv.y * axisY;
    vec2 d = endPoint - startPoint;
    // 0.4.5: радиальный - от центра (первое касание) до края круга (точка отпускания)
    float t = radial != 0 ? length(p - startPoint) / length(d) : dot(p - startPoint, d) / dot(d, d);
    float alpha = 1.0 - clamp(t, 0.0, 1.0);
    outColor = vec4(color * alpha, alpha);
}
)";

// 0.4.4: запекание штриха через маску выделения. Цель - текстура слоя того же размера, что и штрих и маска:
// пиксель (x, y) цели берёт пиксель (x, y) штриха, умноженный на покрытие выделения (0..1).
const char* kClipVert = R"(#version 300 es
layout(location=0) in vec2 aPos;
void main() { gl_Position = vec4(aPos * 2.0 - 1.0, 0.0, 1.0); }
)";
const char* kClipFrag = R"(#version 300 es
precision highp float;
uniform sampler2D uStroke;
uniform sampler2D uClip;
uniform float uOpacity;
out vec4 outColor;
void main() {
    ivec2 p = ivec2(gl_FragCoord.xy);
    outColor = texelFetch(uStroke, p, 0) * (uOpacity * texelFetch(uClip, p, 0).r);
}
)";

// 0.5.1: копия слой <-> «до штриха» пиксель в пиксель (цели одного размера). Шейдер вместо glBlitFramebuffer:
// на части драйверов blit из текстуры с mip-уровнями молча не выполнялся - копия «до» оставалась мусором или прошлым
// слоем, и каждое запекание вписывало её в слой (белые ступеньки по ходу кисти). Обычная отрисовка работает везде.
const char* kCopyFrag = R"(#version 300 es
precision highp float;
uniform sampler2D uSrc;
out vec4 outColor;
void main() { outColor = texelFetch(uSrc, ivec2(gl_FragCoord.xy), 0); }
)";

// Единичный квадрат -> вся цель (NDC); строка 0 текстуры остаётся строкой 0.
const GLfloat kPaintFull[9] = {2.f, 0.f, 0.f, 0.f, 2.f, 0.f, -1.f, -1.f, 1.f};

// Целевая текстура без mip-уровней: фильтр NEAREST (иначе незавершённая текстура читается чёрной).
GLuint makeTarget(int w, int h) {
    GLuint t = 0;
    glGenTextures(1, &t);
    glBindTexture(GL_TEXTURE_2D, t);
    glTexStorage2D(GL_TEXTURE_2D, 1, GL_RGBA8, w, h);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    return t;
}

GLuint makeFbo(GLuint tex) {
    GLuint f = 0;
    glGenFramebuffers(1, &f);
    glBindFramebuffer(GL_FRAMEBUFFER, f);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
    return f;
}

// Сохраняет и возвращает привязки GL, которые меняет рисование.
using GlSave = GlState;

}  // namespace

// Шейдер штампов и VAO (единичный квадрат + instance-буфер). Создаётся один раз на контекст.
bool Renderer::paintInit() {
    if (progDab_) return true;
    if (!vbo_) return false;
    progDab_ = buildProgram(kDabVert, kDabFrag);
    if (!progDab_) return false;
    uDabSize_ = glGetUniformLocation(progDab_, "uSize");
    uDabColor_ = glGetUniformLocation(progDab_, "uColor");
    uDabHard_ = glGetUniformLocation(progDab_, "uHardness");
    uDabShape_ = glGetUniformLocation(progDab_, "uShape");
    uDabRound_ = glGetUniformLocation(progDab_, "uRoundness");
    uDabCurve_ = glGetUniformLocation(progDab_, "uCurve");
    uDabErase_ = glGetUniformLocation(progDab_, "uErase");
    uDabGrainMode_ = glGetUniformLocation(progDab_, "uGrainMode");
    uDabGrain_ = glGetUniformLocation(progDab_, "uGrain");
    uDabGrainSize_ = glGetUniformLocation(progDab_, "uGrainSize");
    uDabGrainScale_ = glGetUniformLocation(progDab_, "uGrainScale");
    uDabGrainContrast_ = glGetUniformLocation(progDab_, "uGrainContrast");
    uDabX_.tip = glGetUniformLocation(progDab_, "uTip");
    uDabX_.tipStrength = glGetUniformLocation(progDab_, "uTipStrength");
    uDabX_.tipAspect = glGetUniformLocation(progDab_, "uTipAspect");
    uDabX_.shapeSmooth = glGetUniformLocation(progDab_, "uShapeSmooth");
    uDabX_.pat = glGetUniformLocation(progDab_, "uPat");
    uDabX_.patMode = glGetUniformLocation(progDab_, "uPatMode");
    uDabX_.patStrength = glGetUniformLocation(progDab_, "uPatStrength");
    uDabX_.patLower = glGetUniformLocation(progDab_, "uPatLower");
    uDabX_.patScale = glGetUniformLocation(progDab_, "uPatScale");
    uDabX_.patAngle = glGetUniformLocation(progDab_, "uPatAngle");
    uDabX_.patSmooth = glGetUniformLocation(progDab_, "uPatSmooth");
    uDabX_.patOff = glGetUniformLocation(progDab_, "uPatOff");
    uDabX_.patSize = glGetUniformLocation(progDab_, "uPatSize");
    uDabX_.type = glGetUniformLocation(progDab_, "uType");
    uDabX_.hsv = glGetUniformLocation(progDab_, "uHsv");
    glGenVertexArrays(1, &dabVao_);
    glBindVertexArray(dabVao_);
    glBindBuffer(GL_ARRAY_BUFFER, vbo_);   // единичный квадрат
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 0, nullptr);
    glGenBuffers(1, &dabVbo_);
    glBindBuffer(GL_ARRAY_BUFFER, dabVbo_);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, kDabStride * sizeof(GLfloat), nullptr);
    glVertexAttribDivisor(1, 1);
    glEnableVertexAttribArray(2);   // a_DabRotation: 5-й float штампа
    glVertexAttribPointer(2, 1, GL_FLOAT, GL_FALSE, kDabStride * sizeof(GLfloat), reinterpret_cast<const void*>(4 * sizeof(GLfloat)));
    glVertexAttribDivisor(2, 1);
    glEnableVertexAttribArray(3);   // 0.3.0: размытие и сдвиги HSV - float 6..9 штампа
    glVertexAttribPointer(3, 4, GL_FLOAT, GL_FALSE, kDabStride * sizeof(GLfloat), reinterpret_cast<const void*>(5 * sizeof(GLfloat)));
    glVertexAttribDivisor(3, 1);
    glBindVertexArray(0);
    return true;
}

// Текстура зерна (R8, GL_REPEAT): создаётся при первом использовании из переданных байт, дальше берётся из кэша.
GLuint Renderer::grainTexture(int kind, const uint8_t* bytes) {
    if (kind <= 0 || kind >= kGrainKinds) return 0;
    if (grainTex_[kind]) return grainTex_[kind];
    if (!bytes) return 0;
    GLuint t = 0;
    glGenTextures(1, &t);
    glBindTexture(GL_TEXTURE_2D, t);
    glTexStorage2D(GL_TEXTURE_2D, 1, GL_R8, kGrainSize, kGrainSize);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, kGrainSize, kGrainSize, GL_RED, GL_UNSIGNED_BYTE, bytes);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
    grainTex_[kind] = t;
    return t;
}

// 0.3.0: текстура кончика/узора (R8 с mip-уровнями: размытие и мелкие штампы читают уменьшенную маску).
// Есть в кэше - отдаётся без загрузки; нет байт или размер неверный - 0 (кисть рисует без текстуры).
GLuint Renderer::brushTexture(uint64_t key, bool repeat, const uint8_t* bytes, int w, int h, int& outW, int& outH) {
    if (!key) return 0;
    const uint64_t ck = key * 2u + (repeat ? 1u : 0u);
    auto it = brushTex_.find(ck);
    if (it != brushTex_.end()) {
        it->second.lastUse = ++brushTexClock_;
        outW = it->second.w; outH = it->second.h;
        return it->second.id;
    }
    if (!bytes || !brushext::validTexture(w, h, static_cast<long long>(w) * h)) return 0;
    std::vector<brushext::CacheEntry> entries;
    std::vector<uint64_t> keys;
    for (const auto& kv : brushTex_) { entries.push_back({kv.first, kv.second.lastUse}); keys.push_back(kv.first); }
    const uint64_t busyA = paintActive_ && paintPreset_.tipKey ? paintPreset_.tipKey * 2u : 0u;
    const uint64_t busyB = paintActive_ && paintPreset_.patKey ? paintPreset_.patKey * 2u + 1u : 0u;
    const int ev = brushext::pickEvict(entries, busyA, busyB);
    if (ev >= 0) {
        auto victim = brushTex_.find(keys[ev]);
        if (victim != brushTex_.end()) { glDeleteTextures(1, &victim->second.id); brushTex_.erase(victim); }
    } else if (static_cast<int>(brushTex_.size()) >= brushext::kCacheMax) {
        return 0;
    }
    int levels = 1;
    for (int m = std::max(w, h); m > 1; m >>= 1) ++levels;
    GLuint t = 0;
    glGenTextures(1, &t);
    glBindTexture(GL_TEXTURE_2D, t);
    glTexStorage2D(GL_TEXTURE_2D, levels, GL_R8, w, h);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RED, GL_UNSIGNED_BYTE, bytes);
    glGenerateMipmap(GL_TEXTURE_2D);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    const GLint wrap = repeat ? GL_REPEAT : GL_CLAMP_TO_EDGE;
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrap);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrap);
    if (!checkGl("brushTexture")) { glDeleteTextures(1, &t); return 0; }
    BrushTex bt; bt.id = t; bt.w = w; bt.h = h; bt.lastUse = ++brushTexClock_;
    brushTex_[ck] = bt;
    outW = w; outH = h;
    return t;
}

void Renderer::freeBrushTextures(bool deleteGl) {
    if (deleteGl) for (auto& kv : brushTex_) if (kv.second.id) glDeleteTextures(1, &kv.second.id);
    brushTex_.clear();
    staged_ = BrushPreset{};
    stagedSet_ = false;
}

void Renderer::stageBrushExt(const float* v, int n, uint64_t tipKey, const uint8_t* tip, int tw, int th,
                             uint64_t patKey, const uint8_t* pat, int pw, int ph) {
    GlSave save;
    BrushPreset s;
    s.ext = brushext::unpack(v, n);
    if (s.ext.tipStrength > 0.f) {
        int w = 0, h = 0;
        s.tipTex = brushTexture(tipKey, false, tip, tw, th, w, h);
        if (s.tipTex && w > 0 && h > 0) {
            const float m = static_cast<float>(std::max(w, h));
            s.tipKey = tipKey; s.tipAspX = w / m; s.tipAspY = h / m;
        } else { s.tipTex = 0; s.ext.tipStrength = 0.f; }
    }
    if (s.ext.patMode != 0) {
        int w = 0, h = 0;
        s.patTex = brushTexture(patKey, true, pat, pw, ph, w, h);
        if (s.patTex && w > 0 && h > 0) { s.patKey = patKey; s.patW = static_cast<float>(w); s.patH = static_cast<float>(h); }
        else { s.patTex = 0; s.ext.patMode = 0; if (s.ext.type == 2) s.ext.type = 0; }
    }
    staged_ = s;
    stagedSet_ = true;
}

void Renderer::applyStagedExt(BrushPreset& p) {
    if (!stagedSet_) return;
    p.ext = staged_.ext;
    p.tipTex = staged_.tipTex; p.patTex = staged_.patTex;
    p.tipKey = staged_.tipKey; p.patKey = staged_.patKey;
    p.tipAspX = staged_.tipAspX; p.tipAspY = staged_.tipAspY; p.patW = staged_.patW; p.patH = staged_.patH;
    stagedSet_ = false;
}

bool Renderer::paintEnsureTargets(int w, int h) {
    if (strokeTex_ && paintW_ == w && paintH_ == h) return true;
    paintFreeTargets();
    strokeTex_ = makeTarget(w, h);
    strokeFbo_ = makeFbo(strokeTex_);
    const bool a = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    backupTex_ = makeTarget(w, h);
    backupFbo_ = makeFbo(backupTex_);
    const bool b = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    if (!layerFbo_) glGenFramebuffers(1, &layerFbo_);
    paintW_ = w;
    paintH_ = h;
    if (!a || !b) {
        LOGW("paint targets incomplete %dx%d", w, h);
        paintFreeTargets();
        return false;
    }
    // 0.5.1: новые цели - прозрачные целиком (в новой текстуре мусор видеопамяти: он не должен попасть в слой никогда)
    if (paintbackup::clearOnCreate(true)) {
        glDisable(GL_SCISSOR_TEST);
        glClearColor(0.f, 0.f, 0.f, 0.f);
        glBindFramebuffer(GL_FRAMEBUFFER, strokeFbo_);
        glClear(GL_COLOR_BUFFER_BIT);
        glBindFramebuffer(GL_FRAMEBUFFER, backupFbo_);
        glClear(GL_COLOR_BUFFER_BIT);
    }
    return true;
}

bool Renderer::copyProgram() {
    if (progCopy_) return true;
    progCopy_ = buildProgram(kClipVert, kCopyFrag);
    if (!progCopy_) return false;
    uCopySrc_ = glGetUniformLocation(progCopy_, "uSrc");
    return true;
}

// 0.5.1: прямоугольник [x, y, w, h] текстуры srcTex -> те же пиксели цели dstFbo (цели одного размера paintW_ x paintH_).
// Шейдер texelFetch без смешивания; не удалось собрать шейдер - запасной путь glBlitFramebuffer из srcFbo.
bool Renderer::paintCopy(GLuint srcTex, GLuint srcFbo, GLuint dstFbo, int x, int y, int w, int h) {
#ifdef _WIN32
    desktopLastCopyShader_ = false;
#endif
    if (!paintbackup::clampRect(paintW_, paintH_, x, y, w, h)) return true;   // пустой прямоугольник - копировать нечего
    if (copyMode_ == paintbackup::kCopyBroken) return false;
    if (paintbackup::useShader(copyMode_) && srcTex && vao_ && copyProgram()) {
        const GLboolean dither = glIsEnabled(GL_DITHER);
        glBindFramebuffer(GL_FRAMEBUFFER, dstFbo);
        glViewport(0, 0, paintW_, paintH_);
        glEnable(GL_SCISSOR_TEST);
        glScissor(x, y, w, h);
        glDisable(GL_BLEND);
        glDisable(GL_DITHER);
        glUseProgram(progCopy_);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, srcTex);
        glUniform1i(uCopySrc_, 0);
        glBindVertexArray(vao_);
        glDrawArrays(GL_TRIANGLES, 0, 6);
        glDisable(GL_SCISSOR_TEST);
        if (dither) glEnable(GL_DITHER);
        const bool ok = checkGl("paintCopy");
#ifdef _WIN32
        desktopLastCopyShader_ = ok;
#endif
        return ok;
    }
    glDisable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, srcFbo);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, dstFbo);
    glBlitFramebuffer(x, y, x + w, y + h, x, y, x + w, y + h, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    return checkGl("paintCopy blit");
}

// 0.5.1: копия «до» совпадает со слоем в нескольких точках (слой привязан к layerFbo_, копия - backupFbo_).
bool Renderer::paintBackupMatches(int w, int h) {
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    for (int i = 0; i < paintbackup::kSamplePoints; ++i) {
        int x = 0, y = 0;
        paintbackup::samplePoint(i, w, h, x, y);
        uint8_t a[4] = {0, 0, 0, 0}, b[4] = {1, 1, 1, 1};
        glBindFramebuffer(GL_READ_FRAMEBUFFER, layerFbo_);
        glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, a);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, backupFbo_);
        glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, b);
        if (a[0] != b[0] || a[1] != b[1] || a[2] != b[2] || a[3] != b[3]) {
            LOGW("paint: backup copy mismatch at %d,%d layer=%u,%u,%u,%u copy=%u,%u,%u,%u (mode %d)",
                 x, y, a[0], a[1], a[2], a[3], b[0], b[1], b[2], b[3], copyMode_);
            return false;
        }
    }
    return checkGl("paintBackupMatches");
}

bool Renderer::paintTargetValid() const {
    const auto t = textures_.find(paintLayer_);
    if (t == textures_.end()) return false;
    return paintbackup::targetValid(paintTexId_, t->second.id, paintW_, paintH_, t->second.w, t->second.h);
}

// 0.5.1: штрих закрывается без записи (текстура слоя подменена или копия «до» не сделана): в слой ничего не пишется.
void Renderer::paintAbort(const char* why) {
    LOGW("paint: stroke on layer %d cancelled (%s)", paintLayer_, why);
    paintActive_ = false;
    paintTexId_ = 0;
}

void Renderer::paintFreeTargets() {
    if (strokeFbo_) glDeleteFramebuffers(1, &strokeFbo_);
    if (backupFbo_) glDeleteFramebuffers(1, &backupFbo_);
    if (strokeTex_) glDeleteTextures(1, &strokeTex_);
    if (backupTex_) glDeleteTextures(1, &backupTex_);
    strokeFbo_ = backupFbo_ = strokeTex_ = backupTex_ = 0;
    paintW_ = paintH_ = 0;
}

// Рисует пакет штампов в текущий кадровый буфер (привязан вызывающим) размера w x h.
// mode 1 - накопление (premultiplied ADD), иначе GL_MAX по 4 каналам; ластик (mode 2) пишет маску alpha.
void Renderer::paintDrawDabs(int mode, const float color[3], const BrushPreset& pr, const float* dabs, int count, int w, int h) {
    glViewport(0, 0, w, h);
    glDisable(GL_SCISSOR_TEST);
    glUseProgram(progDab_);
    glUniform2f(uDabSize_, static_cast<float>(w), static_cast<float>(h));
    glUniform3f(uDabColor_, color[0], color[1], color[2]);
    glUniform1f(uDabHard_, pr.hardness);
    glUniform1i(uDabShape_, pr.shape);
    glUniform1f(uDabRound_, pr.roundness);
    glUniform1i(uDabCurve_, pr.curve);
    glUniform1i(uDabErase_, mode == 2 ? 1 : 0);
    const GLuint gt = pr.grainMode != 0 ? grainTexture(pr.grainKind, nullptr) : 0;
    glUniform1i(uDabGrainMode_, gt ? pr.grainMode : 0);
    glUniform2f(uDabGrainSize_, static_cast<float>(kGrainSize), static_cast<float>(kGrainSize));
    glUniform1f(uDabGrainScale_, std::max(0.05f, pr.grainScale));
    glUniform1f(uDabGrainContrast_, pr.grainContrast);
    const brushext::Ext& x = pr.ext;
    const bool tipOn = pr.tipTex && x.tipStrength > 0.f;
    const bool patOn = pr.patTex && x.patMode != 0;
    glUniform1f(uDabX_.tipStrength, tipOn ? x.tipStrength : 0.f);
    glUniform2f(uDabX_.tipAspect, pr.tipAspX, pr.tipAspY);
    glUniform1f(uDabX_.shapeSmooth, x.shapeSmoothing);
    glUniform1i(uDabX_.patMode, patOn ? x.patMode : 0);
    glUniform1f(uDabX_.patStrength, x.patStrength);
    glUniform1f(uDabX_.patLower, x.patLower);
    glUniform1f(uDabX_.patScale, std::max(0.1f, x.patScale));
    glUniform1f(uDabX_.patAngle, x.patAngle);
    glUniform1f(uDabX_.patSmooth, x.patSmoothing);
    glUniform2f(uDabX_.patOff, x.patOffX, x.patOffY);
    glUniform2f(uDabX_.patSize, std::max(1.f, pr.patW), std::max(1.f, pr.patH));
    glUniform1i(uDabX_.type, (x.type == 2 && !patOn) ? 0 : x.type);
    glUniform1i(uDabX_.hsv, x.hsv);
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, tipOn ? pr.tipTex : 0);
    glUniform1i(uDabX_.tip, 1);
    glActiveTexture(GL_TEXTURE2);
    glBindTexture(GL_TEXTURE_2D, patOn ? pr.patTex : 0);
    glUniform1i(uDabX_.pat, 2);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, gt);
    glUniform1i(uDabGrain_, 0);
    glBindVertexArray(dabVao_);
    glBindBuffer(GL_ARRAY_BUFFER, dabVbo_);
    glBufferData(GL_ARRAY_BUFFER, static_cast<GLsizeiptr>(count) * kDabStride * sizeof(GLfloat), dabs, GL_STREAM_DRAW);
    glEnable(GL_BLEND);
    // 0.3.0: акварель и разброс цвета копятся «поверх» (GL_MAX по каналам смешал бы оттенки в чужой цвет)
    if (mode == 1 || (mode != 2 && (x.type == 1 || x.hsv == 1))) {
        glBlendEquation(GL_FUNC_ADD);                  // ACCUMULATE: краска копится (аэрограф)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
    } else {
        glBlendEquation(GL_MAX);                        // CAP_OPACITY и ластик: максимум по 4 каналам, перекрытия не темнее
    }
    glDrawArraysInstanced(GL_TRIANGLES, 0, 6, count);
    glBlendEquation(GL_FUNC_ADD);
    glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, 0);
    glActiveTexture(GL_TEXTURE2); glBindTexture(GL_TEXTURE_2D, 0);
    glActiveTexture(GL_TEXTURE0);
}

bool Renderer::clipProgram() {
    if (progClip_) return true;
    progClip_ = buildProgram(kClipVert, kClipFrag);
    if (!progClip_) return false;
    uClipStroke_ = glGetUniformLocation(progClip_, "uStroke");
    uClipMask_ = glGetUniformLocation(progClip_, "uClip");
    uClipOpacity_ = glGetUniformLocation(progClip_, "uOpacity");
    return true;
}

void Renderer::freeClip(bool deleteGl) {
    if (deleteGl) {
        if (clipTex_) glDeleteTextures(1, &clipTex_);
        if (progClip_) glDeleteProgram(progClip_);
    }
    clipTex_ = progClip_ = 0;
    clipTexKey_ = 0; clipTexW_ = clipTexH_ = 0;
    clip_ = paintclip::Clip();
    paintClipOn_ = false;
}

bool Renderer::paintClipNeedsData(uint64_t key) const {
    return paintclip::needsUpload(clipTexKey_, clipTex_ != 0, key);
}

bool Renderer::paintSetClip(int layerId, uint64_t key, int w, int h, const int bounds[4], const uint8_t* cov) {
    if (key == 0 || !bounds || !paintclip::validBounds(w, h, bounds[0], bounds[1], bounds[2], bounds[3])) {
        // выделение снято: маска больше не действует, текстура освобождается (до w*h байт видеопамяти)
        if (clipTex_) glDeleteTextures(1, &clipTex_);
        clipTex_ = 0; clipTexKey_ = 0; clipTexW_ = clipTexH_ = 0;
        clip_ = paintclip::Clip();
        return key == 0;
    }
    if (paintclip::needsUpload(clipTexKey_, clipTex_ != 0, key)) {
        size_t n = 0;
        if (!cov || !paintclip::maskBytes(w, h, n)) return false;
        GlSave save;
        if (clipTex_ && (clipTexW_ != w || clipTexH_ != h)) { glDeleteTextures(1, &clipTex_); clipTex_ = 0; }
        if (!clipTex_) {
            glGenTextures(1, &clipTex_);
            glBindTexture(GL_TEXTURE_2D, clipTex_);
            glTexStorage2D(GL_TEXTURE_2D, 1, GL_R8, w, h);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            clipTexW_ = w; clipTexH_ = h;
        } else {
            glBindTexture(GL_TEXTURE_2D, clipTex_);
        }
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, GL_RED, GL_UNSIGNED_BYTE, cov);
        glBindTexture(GL_TEXTURE_2D, 0);
        if (!checkGl("paintSetClip")) {
            glDeleteTextures(1, &clipTex_);
            clipTex_ = 0; clipTexKey_ = 0; clipTexW_ = clipTexH_ = 0;
            clip_ = paintclip::Clip();
            return false;
        }
        clipTexKey_ = key;
    }
    clip_.key = key; clip_.layer = layerId; clip_.w = w; clip_.h = h;
    clip_.bx0 = bounds[0]; clip_.by0 = bounds[1]; clip_.bx1 = bounds[2]; clip_.by1 = bounds[3];
    return true;
}

bool Renderer::paintBegin(int layerId, int mode, float opacity, bool alphaLock, float r, float g, float b, const BrushPreset& preset, const uint8_t* grain) {
    bumpEpoch();   // текстура слоя меняется на месте: кэш эффектов устарел
    touchTex(layerId);   // пакет 27: и кэш групп с этим слоем
    markModified(layerId);   // пакет 29: содержимое теперь только в GPU - текстуру не вытеснять
    const auto t = textures_.find(layerId);
    if (t == textures_.end() || t->second.w <= 0 || t->second.h <= 0 || !vbo_) return false;
    if (paintActive_) {  // прерванный штрих (потеря касания и т.п.): слой возвращается к состоянию до него
        std::vector<uint8_t> tmp;
        paintEnd(false, tmp);
    }
    GlSave save;
    if (!paintInit()) return false;
    if (preset.grainMode != 0) grainTexture(preset.grainKind, grain);   // зерно загружается один раз на контекст
    const int w = t->second.w, h = t->second.h;
    if (!paintEnsureTargets(w, h)) return false;

    glBindFramebuffer(GL_FRAMEBUFFER, layerFbo_);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, t->second.id, 0);
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
        LOGW("paint: layer %d texture is not renderable", layerId);
        return false;
    }
    glDisable(GL_SCISSOR_TEST);
    // копия слоя "до штриха": от неё считается превью, из неё же берутся пиксели для Undo.
    // 0.5.1: шейдером 1:1 и с проверкой - без копии штрих не открывается (иначе запекание вписало бы в слой мусор)
    checkGl("before paintBegin");   // чужие старые ошибки не должны отменить этот штрих
    bool copied = paintCopy(t->second.id, layerFbo_, backupFbo_, 0, 0, w, h);
    // первые штрихи контекста: копия сверяется со слоем; шейдер не совпал - blit; не совпал и он - штрих не открывается
    while (copied && paintbackup::needsCheck(copyChecks_) && copyMode_ != paintbackup::kCopyBroken) {
        const bool matched = paintBackupMatches(w, h);
        const int before = copyMode_;
        copyMode_ = paintbackup::afterCheck(copyMode_, matched);
        if (matched) {
#ifdef _WIN32
            // Remember the actual backup path, not a later successful shader use.
            if (desktopLastCopyShader_ && progCopy_) desktopShaderBackupVerified_ = true;
#endif
            ++copyChecks_; break;
        }
        LOGW("paint: backup copy mode %d -> %d", before, copyMode_);
        copied = copyMode_ != paintbackup::kCopyBroken && paintCopy(t->second.id, layerFbo_, backupFbo_, 0, 0, w, h);
    }
    glBindFramebuffer(GL_FRAMEBUFFER, strokeFbo_);
    glDisable(GL_SCISSOR_TEST);
    glClearColor(0.f, 0.f, 0.f, 0.f);
    glClear(GL_COLOR_BUFFER_BIT);
    if (!paintbackup::beginSucceeded(copied, checkGl("paintBegin copy"))) {
        LOGW("paint: layer %d backup copy failed - stroke not started", layerId);
        paintActive_ = false;
        paintTexId_ = 0;
        return false;
    }

    paintLayer_ = layerId;
    paintMode_ = mode;
    paintPreset_ = preset;
    paintOpacity_ = std::min(1.f, std::max(0.f, opacity));
    paintAlphaLock_ = alphaLock;
    paintPreset_.hardness = std::min(1.f, std::max(0.f, preset.hardness));
    paintColor_[0] = r; paintColor_[1] = g; paintColor_[2] = b;
    pbx0_ = w; pby0_ = h; pbx1_ = 0; pby1_ = 0;
    // 0.4.4: выделение на этом слое - штрих запекается только внутри него
    paintClipOn_ = paintclip::applies(clip_, layerId, w, h) && clipTex_ != 0 && clipTexKey_ == clip_.key && clipProgram();
    paintTexId_ = t->second.id;
    paintActive_ = true;
    // 0.5.1: ошибка здесь закрывает штрих (раньше он оставался открытым при ответе false - Kotlin продолжал штампы)
    if (!checkGl("paintBegin")) { paintAbort("GL error at begin"); return false; }
    return true;
}

// Превью: прямоугольник слоя = копия "до" + Stroke FBO, запечённый по правилам режима. Потом mip-уровни.
void Renderer::paintBake(int x, int y, int w, int h) {
    const auto t = textures_.find(paintLayer_);
    if (t == textures_.end() || w <= 0 || h <= 0) return;
    glDisable(GL_SCISSOR_TEST);
    paintCopy(backupTex_, backupFbo_, layerFbo_, x, y, w, h);   // 0.5.1: шейдером 1:1 (blit - запасной путь)

    glBindFramebuffer(GL_FRAMEBUFFER, layerFbo_);
    glViewport(0, 0, paintW_, paintH_);
    glEnable(GL_SCISSOR_TEST);
    glScissor(x, y, w, h);
    glEnable(GL_BLEND);
    // Alpha Lock: альфа кисти умножается на альфу слоя, альфа слоя не меняется (ластик под замком ничего не стирает);
    // ластик - Destination-Out; иначе режим смешивания кисти (0.3.0: обычный/сложение/экран/позади), непрозрачность - здесь.
    {
        const brushext::BlendFn fn = brushext::bakeBlend(paintPreset_.ext.blend, paintMode_ == 2, paintAlphaLock_);
        auto gf = [](brushext::Factor f) -> GLenum {
            switch (f) {
                case brushext::kZero: return GL_ZERO;
                case brushext::kOne: return GL_ONE;
                case brushext::kSrcAlpha: return GL_SRC_ALPHA;
                case brushext::kOneMinusSrcAlpha: return GL_ONE_MINUS_SRC_ALPHA;
                case brushext::kDstAlpha: return GL_DST_ALPHA;
                case brushext::kOneMinusDstAlpha: return GL_ONE_MINUS_DST_ALPHA;
                case brushext::kOneMinusSrcColor: return GL_ONE_MINUS_SRC_COLOR;
            }
            return GL_ONE;
        };
        glBlendEquation(GL_FUNC_ADD);
        glBlendFuncSeparate(gf(fn.srcRgb), gf(fn.dstRgb), gf(fn.srcA), gf(fn.dstA));
    }
    if (paintClipOn_ && progClip_ && clipTex_) {
        // 0.4.4: маска выделения - за выделением штрих не ложится (мягкий край лассо/овала - частично)
        glUseProgram(progClip_);
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, clipTex_);
        glUniform1i(uClipMask_, 1);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, strokeTex_);
        glUniform1i(uClipStroke_, 0);
        glUniform1f(uClipOpacity_, paintOpacity_);
    } else {
        glUseProgram(progTex_);
        glActiveTexture(GL_TEXTURE0);
        glBindTexture(GL_TEXTURE_2D, strokeTex_);
        glUniform1i(uTexSampler_, 0);
        glUniformMatrix3fv(uTexMvp_, 1, GL_FALSE, kPaintFull);
        glUniform1f(uTexOpacity_, paintOpacity_);
        glUniform1i(uTexMesh_, 0);
        glUniform1i(uTexPersp_, 0);
        glUniform1i(uTexWarp_, 0);
        glUniform4f(uTexTurb_, 0.f, 0.f, 0.f, 0.f);
        // спринт 66: штрих запекается всей текстурой 1:1 - без обрезки/рамки и смещения mip последнего слоя
        glUniform4f(uTexCrop_, 0.f, 0.f, 0.f, 0.f);
        glUniform4f(uTexUv_, 0.f, 0.f, 0.f, 0.f);
        glUniform1f(uTexLod_, 0.f);
        glUniform1i(uTexAniso_, 1);   // 0.4.7: запекание 1:1 - одна выборка
    }
    glBindVertexArray(vao_);
    glDrawArrays(GL_TRIANGLES, 0, 6);
    glDisable(GL_SCISSOR_TEST);
    if (paintClipOn_) { glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, 0); glActiveTexture(GL_TEXTURE0); }

    glBindTexture(GL_TEXTURE_2D, t->second.id);
    glGenerateMipmap(GL_TEXTURE_2D);
}

void Renderer::paintDabs(const float* dabs, int count) {
    bumpEpoch();   // текстура слоя меняется на месте: кэш эффектов устарел
    touchTex(paintLayer_);   // пакет 27: и кэш групп с этим слоем
    if (!paintActive_ || !dabs || count <= 0) return;
    if (!paintTargetValid()) { paintAbort("layer texture replaced"); return; }   // 0.5.1
    GlSave save;
    glBindFramebuffer(GL_FRAMEBUFFER, strokeFbo_);
    paintDrawDabs(paintMode_, paintColor_, paintPreset_, dabs, count, paintW_, paintH_);

    int x0 = paintW_, y0 = paintH_, x1 = 0, y1 = 0;
    for (int i = 0; i < count; ++i) {
        const float cx = dabs[i * kDabStride], cy = dabs[i * kDabStride + 1], r = dabs[i * kDabStride + 2] + 2.f;
        x0 = std::min(x0, static_cast<int>(std::floor(cx - r)));
        y0 = std::min(y0, static_cast<int>(std::floor(cy - r)));
        x1 = std::max(x1, static_cast<int>(std::ceil(cx + r)));
        y1 = std::max(y1, static_cast<int>(std::ceil(cy + r)));
    }
    x0 = std::max(0, x0); y0 = std::max(0, y0);
    x1 = std::min(paintW_, x1); y1 = std::min(paintH_, y1);
    if (x1 <= x0 || y1 <= y0) return;
    if (paintClipOn_ && !paintclip::clampRect(clip_, x0, y0, x1, y1)) return;   // 0.4.4: штамп целиком за выделением
    pbx0_ = std::min(pbx0_, x0); pby0_ = std::min(pby0_, y0);
    pbx1_ = std::max(pbx1_, x1); pby1_ = std::max(pby1_, y1);
    paintBake(x0, y0, x1 - x0, y1 - y0);
    checkGl("paintDabs");
}

bool Renderer::paintGradient(int layerId, const float* g) {
    bumpEpoch();   // текстура слоя меняется на месте: кэш эффектов устарел
    touchTex(layerId);   // пакет 27: и кэш групп с этим слоем
    // 0.4.5: режим ластика (2) - стирающий градиент: альфа штриха стирает слой при запекании (Destination-Out)
    if (!paintActive_ || layerId != paintLayer_ || !g) return false;
    for (int i = 0; i < 11; ++i) if (!std::isfinite(g[i])) return false;
    if (!validGradientGesture(g[6], g[7], g[8], g[9])) return false;
    if (!paintTargetValid()) { paintAbort("layer texture replaced"); return false; }   // 0.5.1
    GlSave save;
    const GLuint program = buildProgram(kGradientVert, kGradientFrag);
    if (!program) return false;
    glBindFramebuffer(GL_FRAMEBUFFER, strokeFbo_);
    glViewport(0, 0, paintW_, paintH_);
    glDisable(GL_SCISSOR_TEST); glDisable(GL_BLEND);
    glUseProgram(program);
    glUniform2f(glGetUniformLocation(program, "origin"), g[0], g[1]);
    glUniform2f(glGetUniformLocation(program, "axisX"), g[2], g[3]);
    glUniform2f(glGetUniformLocation(program, "axisY"), g[4], g[5]);
    glUniform2f(glGetUniformLocation(program, "startPoint"), g[6], g[7]);
    glUniform2f(glGetUniformLocation(program, "endPoint"), g[8], g[9]);
    glUniform3f(glGetUniformLocation(program, "color"), paintColor_[0], paintColor_[1], paintColor_[2]);
    glUniform1i(glGetUniformLocation(program, "radial"), gradientRadial(g[10]) ? 1 : 0);
    glBindVertexArray(vao_); glDrawArrays(GL_TRIANGLES, 0, 6);
    glDeleteProgram(program);
    if (!checkGl("paintGradient")) return false;
    pbx0_ = 0; pby0_ = 0; pbx1_ = paintW_; pby1_ = paintH_;
    if (paintClipOn_) paintclip::clampRect(clip_, pbx0_, pby0_, pbx1_, pby1_);   // 0.4.4: градиент - только в выделении
    glBlendEquation(GL_FUNC_ADD);
    paintBake(pbx0_, pby0_, pbx1_ - pbx0_, pby1_ - pby0_);
    if (!checkGl("paintGradientBake")) { std::vector<uint8_t> discarded; paintEnd(false, discarded); return false; }
    return true;
}

bool Renderer::paintEnd(bool commit, std::vector<uint8_t>& out, size_t maxUndoBytes) {
    bumpEpoch();   // текстура слоя меняется на месте: кэш эффектов устарел
    touchTex(paintLayer_);   // пакет 27: и кэш групп с этим слоем
    if (!paintActive_) return false;
    // 0.5.1: текстура слоя подменена посреди штриха - ни отмена, ни запись в неё не идут (другие пиксели)
    if (!paintTargetValid()) { paintAbort("layer texture replaced"); return false; }
    paintActive_ = false;
    paintTexId_ = 0;
    const int x = pbx0_, y = pby0_, w = pbx1_ - pbx0_, h = pby1_ - pby0_;
    const auto t = textures_.find(paintLayer_);
    if (t == textures_.end() || w <= 0 || h <= 0) return false;
    GlSave save;
    glDisable(GL_SCISSOR_TEST);
    if (!commit) {   // отмена штриха: прямоугольник возвращается из копии "до"
        paintCopy(backupTex_, backupFbo_, layerFbo_, x, y, w, h);   // 0.5.1: шейдером 1:1
        glBindTexture(GL_TEXTURE_2D, t->second.id);
        glGenerateMipmap(GL_TEXTURE_2D);
        return false;
    }
    size_t bytes = 0;
    // Oversized desktop strokes are cancelled before allocating the undo readback.
    if (!paintUndoBudget(w, h, maxUndoBytes, bytes)) {
        if (!paintCopy(backupTex_, backupFbo_, layerFbo_, x, y, w, h))
            throw std::runtime_error("Stroke budget rollback failed; texture state uncertain");
        glBindTexture(GL_TEXTURE_2D, t->second.id);
        glGenerateMipmap(GL_TEXTURE_2D);
        checkGl("paintEnd budget rollback");
        out.clear(); return false;
    }
    out.assign(16 + bytes * 2, 0);
    const int hdr[4] = {x, y, w, h};
    for (int i = 0; i < 4; ++i)
        for (int k = 0; k < 4; ++k) out[i * 4 + k] = static_cast<uint8_t>((hdr[i] >> (8 * k)) & 0xFF);
    glPixelStorei(GL_PACK_ALIGNMENT, 1);
    // сначала "до" (копия слоя), потом "после" (слой с запечённым штрихом)
    glBindFramebuffer(GL_FRAMEBUFFER, backupFbo_);
    glReadPixels(x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, out.data() + 16);
    glBindFramebuffer(GL_FRAMEBUFFER, layerFbo_);
    glReadPixels(x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, out.data() + 16 + bytes);
    // карта прозрачности для hit-test: прямоугольник обновляется из "после"
    Tex& tex = t->second;
    const uint8_t* after = out.data() + 16 + bytes;
    // спринт 65: как в paintPoll - карта прозрачности обновляется, только если прямоугольник внутри текстуры
    if (pack::rectInside(x, y, w, h, tex.w, tex.h) && tex.alpha.size() == static_cast<size_t>(tex.w) * tex.h)
        for (int row = 0; row < h; ++row)
            for (int col = 0; col < w; ++col)
                tex.alpha[static_cast<size_t>(y + row) * tex.w + (x + col)] = after[(static_cast<size_t>(row) * w + col) * 4 + 3];
    if (!checkGl("paintEnd")) { out.clear(); return false; }   // нули вместо пикселей в Undo не записываются
    return true;
}

bool Renderer::paintEndAsync(int layerId) {
    bumpEpoch();   // текстура слоя меняется на месте: кэш эффектов устарел
    touchTex(layerId);   // пакет 27: и кэш групп с этим слоем
    if (!paintActive_) return false;
    if (!paintTargetValid()) { paintAbort("layer texture replaced"); return false; }   // 0.5.1
    paintActive_ = false;
    paintTexId_ = 0;
    const int x = pbx0_, y = pby0_, w = pbx1_ - pbx0_, h = pby1_ - pby0_;
    if (textures_.find(paintLayer_) == textures_.end() || w <= 0 || h <= 0) return false;
    const size_t bytes = static_cast<size_t>(w) * h * 4;
    GlSave save;
    glDisable(GL_SCISSOR_TEST);
    PaintRead pr;
    pr.layerId = layerId; pr.x = x; pr.y = y; pr.w = w; pr.h = h;
    glGenBuffers(1, &pr.pbo);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, pr.pbo);
    glBufferData(GL_PIXEL_PACK_BUFFER, static_cast<GLsizeiptr>(bytes * 2), nullptr, GL_STREAM_READ);
    glPixelStorei(GL_PACK_ALIGNMENT, 1);
    // команды чтения встают в очередь GPU и снимают пиксели "до" и "после" в порядке выполнения: следующий штрих их не портит
    glBindFramebuffer(GL_FRAMEBUFFER, backupFbo_);
    glReadPixels(x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glBindFramebuffer(GL_FRAMEBUFFER, layerFbo_);
    glReadPixels(x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, reinterpret_cast<void*>(bytes));
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    pr.fence = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    glFlush();   // отправить команды, но не ждать их
    paintReads_.push_back(pr);
    // Спринт 65: чтение уже в очереди - ответ true при любом результате checkGl. Раньше false после постановки
    // заставлял Kotlin идти синхронным путём, а поставленное чтение доставалось СЛЕДУЮЩЕМУ штриху (чужие пиксели в
    // Undo). Сломанное чтение (нет fence, ошибка карты) paintPoll вернёт как -1 - ровно для этого штриха.
    checkGl("paintEndAsync");
    return true;
}

// Спринт 65: смена проекта / освобождение рендерера. Штрих отменяется, PBO-чтения и их fence удаляются: paintPoll
// вернёт -1 (null), и Kotlin закроет ожидающие записи истории без пикселей прежнего проекта.
void Renderer::dropPaintWork() {
    for (PaintRead& pr : paintReads_) {
        if (pr.fence) glDeleteSync(pr.fence);
        if (pr.pbo) glDeleteBuffers(1, &pr.pbo);
    }
    paintReads_.clear();
    paintActive_ = false;
    paintTexId_ = 0;
}

int Renderer::paintPoll(std::vector<uint8_t>& out) {
    if (paintReads_.empty()) return -1;
    PaintRead pr = paintReads_.front();
    const GLenum st = glClientWaitSync(pr.fence, 0, 0);
    if (st == GL_TIMEOUT_EXPIRED) return 0;
    paintReads_.pop_front();
    glDeleteSync(pr.fence);
    bool ok = st != GL_WAIT_FAILED;
    const size_t bytes = static_cast<size_t>(pr.w) * pr.h * 4;
    if (ok) {
        glBindBuffer(GL_PIXEL_PACK_BUFFER, pr.pbo);
        const void* src = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, static_cast<GLsizeiptr>(bytes * 2), GL_MAP_READ_BIT);
        ok = src != nullptr;
        if (ok) {
            out.assign(16 + bytes * 2, 0);
            const int hdr[4] = {pr.x, pr.y, pr.w, pr.h};
            for (int i = 0; i < 4; ++i)
                for (int k = 0; k < 4; ++k) out[i * 4 + k] = static_cast<uint8_t>((hdr[i] >> (8 * k)) & 0xFF);
            std::copy(static_cast<const uint8_t*>(src), static_cast<const uint8_t*>(src) + bytes * 2, out.begin() + 16);
            glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
            // карта прозрачности для hit-test: прямоугольник обновляется из "после"
            const auto t = textures_.find(pr.layerId);
            if (t != textures_.end()) {
                Tex& tex = t->second;
                const uint8_t* after = out.data() + 16 + bytes;
                if (pack::rectInside(pr.x, pr.y, pr.w, pr.h, tex.w, tex.h) && tex.alpha.size() == static_cast<size_t>(tex.w) * tex.h)
                    for (int row = 0; row < pr.h; ++row)
                        for (int col = 0; col < pr.w; ++col)
                            tex.alpha[static_cast<size_t>(pr.y + row) * tex.w + (pr.x + col)] = after[(static_cast<size_t>(row) * pr.w + col) * 4 + 3];
            }
        }
        glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    }
    glDeleteBuffers(1, &pr.pbo);
    return ok ? 1 : -1;
}

bool Renderer::paintRestore(int layerId, int x, int y, int w, int h, const uint8_t* rgba) {
    bumpEpoch();   // текстура слоя меняется на месте: кэш эффектов устарел
    touchTex(layerId);   // пакет 27: и кэш групп с этим слоем
    markModified(layerId);   // пакет 29
    const auto t = textures_.find(layerId);
    if (t == textures_.end() || !rgba) return false;
    Tex& tex = t->second;
    // спринт 65: проверка в 64 битах (x + w в int переполнялся) и согласованность карты прозрачности
    if (!pack::rectInside(x, y, w, h, tex.w, tex.h) || tex.alpha.size() != static_cast<size_t>(tex.w) * tex.h) return false;
    GlSave save;
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, tex.id);
    glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
    glTexSubImage2D(GL_TEXTURE_2D, 0, x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, rgba);   // прямая перезапись, без смешивания
    glGenerateMipmap(GL_TEXTURE_2D);
    // Спринт 66: патч по слою, на котором открыт штрих (смаз, восстановление), пишется и в копию «до»: иначе следующее
    // запекание вернуло бы в прямоугольник штриха прежние пиксели, а Undo штриха - записал бы их обратно.
    if (paintActive_ && paintLayer_ == layerId && backupTex_ && paintW_ == tex.w && paintH_ == tex.h) {
        glBindTexture(GL_TEXTURE_2D, backupTex_);
        glTexSubImage2D(GL_TEXTURE_2D, 0, x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    }
    for (int row = 0; row < h; ++row)
        for (int col = 0; col < w; ++col)
            tex.alpha[static_cast<size_t>(y + row) * tex.w + (x + col)] = rgba[(static_cast<size_t>(row) * w + col) * 4 + 3];
    return checkGl("paintRestore");
}

// Превью кисти: тот же движок штампов в отдельной цели w x h. Ластик показывается чёрным мазком.
bool Renderer::brushPreview(int mode, float r, float g, float b, const BrushPreset& preset, const uint8_t* grain,
                            const float* dabs, int count, int w, int h, std::vector<uint8_t>& out) {
    if (w <= 0 || h <= 0 || !dabs || count <= 0) return false;
    GlSave save;
    if (!paintInit()) return false;
    if (preset.grainMode != 0) grainTexture(preset.grainKind, grain);
    GLuint tex = makeTarget(w, h);
    GLuint fbo = makeFbo(tex);
    bool ok = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    if (ok) {
        glClearColor(0.f, 0.f, 0.f, 0.f);
        glClear(GL_COLOR_BUFFER_BIT);
        // ластик в превью - обычный чёрный мазок (его форма и зерно видны так же)
        const int pm = mode == 2 ? 0 : mode;
        const float col[3] = {mode == 2 ? 0.f : r, mode == 2 ? 0.f : g, mode == 2 ? 0.f : b};
        BrushPreset p = preset;
        paintDrawDabs(pm, col, p, dabs, count, w, h);
        out.assign(static_cast<size_t>(w) * h * 4, 0);
        glPixelStorei(GL_PACK_ALIGNMENT, 1);
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, out.data());
    }
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    glDeleteFramebuffers(1, &fbo);
    glDeleteTextures(1, &tex);
    return ok && checkGl("brushPreview");
}

// 0.3.2: песочница конструктора кистей. Мазки запекаются по одному, как на холсте: штамп копится в своём буфере мазка
// (те же правила mode, что у paintDabs), затем буфер ложится на холст песочницы с непрозрачностью штриха и режимом
// смешивания кисти (brushext::bakeBlend).
// 0.3.3: цели песочницы и превью списка кистей разделены (раньше превью 256 x 64 пересоздавало большие цели открытой
// песочницы при каждом обновлении списка - лишние выделения памяти GPU и подтормаживание). Превью - вызов без starts.
// Плюс живой режим (brushSandboxLive): во время мазка рисуются только новые штампы, на экран читается только
// изменённый прямоугольник.
bool Renderer::sandEnsure(SandTargets& t, int w, int h, bool& created) {
    created = false;
    if (t.canvasTex && t.w == w && t.h == h) return true;
    sandFree(t);
    t.canvasTex = makeTarget(w, h);
    t.canvasFbo = makeFbo(t.canvasTex);
    const bool a = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    t.strokeTex = makeTarget(w, h);
    t.strokeFbo = makeFbo(t.strokeTex);
    const bool c = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    t.outTex = makeTarget(w, h);
    t.outFbo = makeFbo(t.outTex);
    const bool o = glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    if (!a || !c || !o) { LOGW("sandbox targets incomplete %dx%d", w, h); sandFree(t); return false; }
    t.w = w; t.h = h;
    created = true;
    return true;
}

void Renderer::sandFree(SandTargets& t) {
    if (t.canvasFbo) glDeleteFramebuffers(1, &t.canvasFbo);
    if (t.strokeFbo) glDeleteFramebuffers(1, &t.strokeFbo);
    if (t.outFbo) glDeleteFramebuffers(1, &t.outFbo);
    if (t.canvasTex) glDeleteTextures(1, &t.canvasTex);
    if (t.strokeTex) glDeleteTextures(1, &t.strokeTex);
    if (t.outTex) glDeleteTextures(1, &t.outTex);
    t = SandTargets{};
}

// Буфер мазка [strokeTex] ложится в текущий FBO (w x h) с непрозрачностью и режимом смешивания; scissor - если задан.
void Renderer::sandBakeStroke(GLuint strokeTex, int blend, float opacity, int w, int h, const int* scissor) {
    const brushext::BlendFn fn = brushext::bakeBlend(blend, false, false);
    auto gf = [](brushext::Factor f) -> GLenum {
        switch (f) {
            case brushext::kZero: return GL_ZERO;
            case brushext::kOne: return GL_ONE;
            case brushext::kSrcAlpha: return GL_SRC_ALPHA;
            case brushext::kOneMinusSrcAlpha: return GL_ONE_MINUS_SRC_ALPHA;
            case brushext::kDstAlpha: return GL_DST_ALPHA;
            case brushext::kOneMinusDstAlpha: return GL_ONE_MINUS_DST_ALPHA;
            case brushext::kOneMinusSrcColor: return GL_ONE_MINUS_SRC_COLOR;
        }
        return GL_ONE;
    };
    glViewport(0, 0, w, h);
    if (scissor) { glEnable(GL_SCISSOR_TEST); glScissor(scissor[0], scissor[1], scissor[2], scissor[3]); }
    else glDisable(GL_SCISSOR_TEST);
    glEnable(GL_BLEND);
    glBlendEquation(GL_FUNC_ADD);
    glBlendFuncSeparate(gf(fn.srcRgb), gf(fn.dstRgb), gf(fn.srcA), gf(fn.dstA));
    glUseProgram(progTex_);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, strokeTex);
    glUniform1i(uTexSampler_, 0);
    glUniformMatrix3fv(uTexMvp_, 1, GL_FALSE, kPaintFull);
    glUniform1f(uTexOpacity_, opacity);
    glUniform1i(uTexMesh_, 0);
    glUniform1i(uTexPersp_, 0);
    glUniform1i(uTexWarp_, 0);
    glUniform4f(uTexTurb_, 0.f, 0.f, 0.f, 0.f);
    glUniform4f(uTexCrop_, 0.f, 0.f, 0.f, 0.f);
    glUniform4f(uTexUv_, 0.f, 0.f, 0.f, 0.f);
    glUniform1f(uTexLod_, 0.f);
    glUniform1i(uTexAniso_, 1);
    glBindVertexArray(vao_);
    glDrawArrays(GL_TRIANGLES, 0, 6);
    glDisable(GL_SCISSOR_TEST);
}

bool Renderer::brushSandbox(int mode, float r, float g, float b, const BrushPreset& preset, const uint8_t* grain,
                            const float* dabs, int count, const int* starts, int strokeCount, float opacity,
                            int w, int h, std::vector<uint8_t>& out) {
    if (w <= 0 || h <= 0 || w > 4096 || h > 4096 || !dabs || count <= 0) return false;
    GlSave save;
    if (!paintInit() || !progTex_ || !vao_) return false;
    if (preset.grainMode != 0) grainTexture(preset.grainKind, grain);
    SandTargets& t = starts ? sand_ : prev_;   // 0.3.3: превью списка кистей (без starts) - в своих целях
    bool created = false;
    if (!sandEnsure(t, w, h, created)) return false;
    glDisable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_FRAMEBUFFER, t.canvasFbo);
    glViewport(0, 0, w, h);
    glClearColor(0.f, 0.f, 0.f, 0.f);
    glClear(GL_COLOR_BUFFER_BIT);
    // ластик в песочнице - обычный чёрный мазок (его форма и зерно видны так же)
    const int pm = mode == 2 ? 0 : mode;
    const float col[3] = {mode == 2 ? 0.f : r, mode == 2 ? 0.f : g, mode == 2 ? 0.f : b};
    const float op = std::isfinite(opacity) ? std::min(1.f, std::max(0.f, opacity)) : 1.f;
    const int strokes = (starts && strokeCount > 0) ? strokeCount : 1;
    for (int s = 0; s < strokes; ++s) {
        const int a = (starts && strokeCount > 0) ? std::max(0, std::min(count, starts[s])) : 0;
        const int e = (starts && s + 1 < strokes) ? std::max(a, std::min(count, starts[s + 1])) : count;
        if (e <= a) continue;
        glBindFramebuffer(GL_FRAMEBUFFER, t.strokeFbo);
        glDisable(GL_SCISSOR_TEST);
        glClearColor(0.f, 0.f, 0.f, 0.f);
        glClear(GL_COLOR_BUFFER_BIT);
        BrushPreset p = preset;
        paintDrawDabs(pm, col, p, dabs + static_cast<size_t>(a) * kDabStride, e - a, w, h);
        glBindFramebuffer(GL_FRAMEBUFFER, t.canvasFbo);
        sandBakeStroke(t.strokeTex, preset.ext.blend, op, w, h, nullptr);
    }
    out.assign(static_cast<size_t>(w) * h * 4, 0);
    glBindFramebuffer(GL_FRAMEBUFFER, t.canvasFbo);
    glPixelStorei(GL_PACK_ALIGNMENT, 1);
    glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, out.data());
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    return checkGl("brushSandbox");
}

// 0.3.3: живой мазок песочницы. flags: kLiveReset - холст песочницы очищается (первый мазок после «Очистить»),
// kLiveBegin - новый мазок (буфер мазка очищается), kLiveEnd - мазок закончен (буфер запекается в холст).
// Новые штампы рисуются в буфер мазка; изменённый прямоугольник (холст + мазок) собирается в цели вывода и
// читается в out; rect - x, y, w, h (строка 0 - верх, как у brushSandbox). Нет изменений - rect нулевой, out пуст.
bool Renderer::brushSandboxLive(int mode, float r, float g, float b, const BrushPreset& preset, const uint8_t* grain,
                                const float* dabs, int count, int flags, float opacity, int w, int h,
                                int rect[4], std::vector<uint8_t>& out) {
    rect[0] = rect[1] = rect[2] = rect[3] = 0;
    out.clear();
    if (w <= 0 || h <= 0 || w > 4096 || h > 4096) return false;
    GlSave save;
    if (!paintInit() || !progTex_ || !vao_) return false;
    if (preset.grainMode != 0) grainTexture(preset.grainKind, grain);
    bool created = false;
    if (!sandEnsure(sand_, w, h, created)) return false;
    glDisable(GL_SCISSOR_TEST);
    glClearColor(0.f, 0.f, 0.f, 0.f);
    if (created || (flags & kLiveReset)) {
        glBindFramebuffer(GL_FRAMEBUFFER, sand_.canvasFbo);
        glClear(GL_COLOR_BUFFER_BIT);
        glBindFramebuffer(GL_FRAMEBUFFER, sand_.outFbo);
        glClear(GL_COLOR_BUFFER_BIT);
    }
    if (created || (flags & kLiveBegin)) {
        glBindFramebuffer(GL_FRAMEBUFFER, sand_.strokeFbo);
        glClear(GL_COLOR_BUFFER_BIT);
    }
    const float op = std::isfinite(opacity) ? std::min(1.f, std::max(0.f, opacity)) : 1.f;
    if (dabs && count > 0) {
        const int pm = mode == 2 ? 0 : mode;
        const float col[3] = {mode == 2 ? 0.f : r, mode == 2 ? 0.f : g, mode == 2 ? 0.f : b};
        glBindFramebuffer(GL_FRAMEBUFFER, sand_.strokeFbo);
        BrushPreset p = preset;
        paintDrawDabs(pm, col, p, dabs, count, w, h);
        int x0 = w, y0 = h, x1 = 0, y1 = 0;
        for (int i = 0; i < count; ++i) {
            const float cx = dabs[i * kDabStride], cy = dabs[i * kDabStride + 1];
            // размытие и разброс увеличивают пятно штампа: запас как у paintDabs (+2 px) и на размытие
            const float rr = std::fabs(dabs[i * kDabStride + 2]) * (1.f + std::max(0.f, dabs[i * kDabStride + 5])) + 3.f;
            if (!std::isfinite(cx) || !std::isfinite(cy) || !std::isfinite(rr)) continue;
            x0 = std::min(x0, static_cast<int>(std::floor(cx - rr)));
            y0 = std::min(y0, static_cast<int>(std::floor(cy - rr)));
            x1 = std::max(x1, static_cast<int>(std::ceil(cx + rr)));
            y1 = std::max(y1, static_cast<int>(std::ceil(cy + rr)));
        }
        x0 = std::max(0, x0); y0 = std::max(0, y0); x1 = std::min(w, x1); y1 = std::min(h, y1);
        if (x1 > x0 && y1 > y0) {
            const int rw = x1 - x0, rh = y1 - y0;
            // вывод в прямоугольнике: холст (готовые мазки) + весь текущий мазок
            glBindFramebuffer(GL_READ_FRAMEBUFFER, sand_.canvasFbo);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, sand_.outFbo);
            glBlitFramebuffer(x0, y0, x1, y1, x0, y0, x1, y1, GL_COLOR_BUFFER_BIT, GL_NEAREST);
            glBindFramebuffer(GL_FRAMEBUFFER, sand_.outFbo);
            const int sc[4] = {x0, y0, rw, rh};
            sandBakeStroke(sand_.strokeTex, preset.ext.blend, op, w, h, sc);
            out.assign(static_cast<size_t>(rw) * rh * 4, 0);
            glPixelStorei(GL_PACK_ALIGNMENT, 1);
            glReadPixels(x0, y0, rw, rh, GL_RGBA, GL_UNSIGNED_BYTE, out.data());
            rect[0] = x0; rect[1] = y0; rect[2] = rw; rect[3] = rh;
        }
    }
    if (flags & kLiveEnd) {
        glBindFramebuffer(GL_FRAMEBUFFER, sand_.canvasFbo);
        sandBakeStroke(sand_.strokeTex, preset.ext.blend, op, w, h, nullptr);
    }
    glBindFramebuffer(GL_FRAMEBUFFER, 0);
    return checkGl("brushSandboxLive");
}

void Renderer::sandboxFree() {
    sandFree(sand_);
    sandFree(prev_);
}

}  // namespace vt
