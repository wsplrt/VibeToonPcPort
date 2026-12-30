#include "render/d3d11/VibeToonRendererD3D11.h"

#include "render/d3d11/PresentPolicy.h"

#if defined(_WIN32)

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <thread>
#include <unordered_map>

namespace vt::d3d11 {

// Правила Present (см. render/d3d11/PresentPolicy.h) — без D3D11-зависимостей.
namespace present = ::vt::render::present;

namespace {

// Серия кадров: если предыдущий Present был меньше 40 мс назад, идёт активный ввод
// (рисование, кольцо курсора, тяга слайдера) — ждать vblank нельзя, иначе пропущенный
// vblank удваивает интервал и холст держится на ~30 FPS вместо частоты монитора.
constexpr long long kInteractivePresentWindowNs = 40000000LL;


long long steadyNowNs() {
    return std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch())
        .count();
}

// ---------------------------------------------------------------- HLSL
const char* kCommonVs = R"(
struct VSOut {
    float4 pos : SV_Position;
    float2 uv  : TEXCOORD0;
};

// Полноэкранный треугольник: три вершины по SV_VertexID, без вершинного буфера.
VSOut VSMain(uint id : SV_VertexID) {
    VSOut o;
    float2 uv = float2((id << 1) & 2, id & 2);
    o.uv = uv;
    o.pos = float4(uv * float2(2.0, -2.0) + float2(-1.0, 1.0), 0.0, 1.0);
    return o;
}

)";

const char* kCompositePs = R"(
Texture2D<float4> gBase  : register(t0);
Texture2D<float4> gLayer : register(t1);
Texture2D<float>  gMask  : register(t2);
Texture2D<float4> gClip  : register(t3);   // текстура основания клиппинга (нужна только его альфа)
SamplerState gSampler    : register(s0);

cbuffer CompositeCB : register(b0) {
    float4 gQuad;        // x, y, w, h — место слоя на холсте в пикселях холста
    float4 gCanvasSize;  // w, h холста
    float4 gLayerInfo;   // layerW, layerH, opacity, modeIndex
    float4 gMaskInfo;    // useMask, invertMask, 0, 0
    float4 gPassRect;    // x, y, w, h — область холста, которую рисует этот проход
    float4 gClipInfo;    // useClip, clipOpacity, invertClip, 0
    float4 gClipRect;    // x, y, w, h — место маски/основания клиппинга на холсте
    float4 gBaseRect;    // x, y, w, h — место текстуры gBase на холсте (холст или bbox группы)
};

float3 blendColor(int mode, float3 b, float3 s) {
    // Порядок совпадает с vt::core::blendShaderIndex().
    if (mode == 1) return b * s;                                     // Multiply
    if (mode == 2) return 1.0 - (1.0 - b) * (1.0 - s);               // Screen
    if (mode == 3) {                                                 // Overlay
        return lerp(2.0 * b * s, 1.0 - 2.0 * (1.0 - b) * (1.0 - s), step(float3(0.5, 0.5, 0.5), b));
    }
    if (mode == 4) {                                                 // Soft Light (W3C)
        float3 d = lerp(sqrt(b), ((16.0 * b - 12.0) * b + 4.0) * b, step(b, float3(0.25, 0.25, 0.25)));
        return lerp(b - (1.0 - 2.0 * s) * b * (1.0 - b), b + (2.0 * s - 1.0) * (d - b),
                    step(float3(0.5, 0.5, 0.5), s));
    }
    if (mode == 5) return min(b + s, float3(1.0, 1.0, 1.0));         // Add / Linear Dodge
    if (mode == 6) return min(b, s);                                 // Darken
    if (mode == 7) return max(b, s);                                 // Lighten
    if (mode == 8) {                                                 // Color Dodge
        const float3 one = float3(1.0, 1.0, 1.0);
        return lerp(min(one, b / max(1.0 - s, 1e-5)), one, step(float3(0.9999, 0.9999, 0.9999), s));
    }
    if (mode == 9) {                                                 // Color Burn
        const float3 zero = float3(0.0, 0.0, 0.0);
        const float3 one = float3(1.0, 1.0, 1.0);
        return lerp(one - min(one, (one - b) / max(s, 1e-5)), zero, step(s, float3(0.0001, 0.0001, 0.0001)));
    }
    return s;                                                        // Normal / Pass
}

float4 PSMain(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
    // Проход ограничен прямоугольником gPassRect: uv отсчитывается от его левого верхнего угла,
    // поэтому слой рисуется только по своим пикселям, а не по всему холсту.
    float2 canvasPx = gPassRect.xy + uv * gPassRect.zw;
    // База — холст при обычном проходе или буфер группы: координаты считаются
    // от её собственного прямоугольника, поэтому вложенные группы не выходят за bbox.
    float2 baseQ = (canvasPx - gBaseRect.xy) / max(gBaseRect.zw, float2(1, 1));
    float4 base = gBase.Sample(gSampler, baseQ);
    float2 q = (canvasPx - gQuad.xy) / max(gQuad.zw, float2(1, 1));

    float4 src = float4(0, 0, 0, 0);
    if (all(q >= 0.0) && all(q <= 1.0)) {
        src = gLayer.Sample(gSampler, q);
    }

    float maskValue = 1.0;
    if (gMaskInfo.x > 0.5) {
        maskValue = saturate(gMask.Sample(gSampler, canvasPx / gCanvasSize.xy).r);
        if (gMaskInfo.y > 0.5) maskValue = 1.0 - maskValue;
    }

    float sa = saturate(src.a * gLayerInfo.z * maskValue);
    if (gClipInfo.x > 0.5) {
        // Клиппинг слоя: альфа основания (в его собственных координатах) умножается на
        // непрозрачность основания. Вне прямоугольника основания маска нулевая.
        const float2 clipQ = (canvasPx - gClipRect.xy) / max(gClipRect.zw, float2(1.0, 1.0));
        const bool insideClip = all(clipQ >= 0.0) && all(clipQ <= 1.0);
        float clipAlpha = insideClip ? saturate(gClip.Sample(gSampler, clipQ).a) : 0.0;
        // Инверсия маски группы: вне её прямоугольника покрытие полное.
        if (gClipInfo.z > 0.5) clipAlpha = 1.0 - clipAlpha;
        sa *= clipAlpha * saturate(gClipInfo.y);
    }
    if (sa <= 0.0) return base;

    // Premultiplied -> straight для смешивания по формулам W3C.
    float3 s = src.rgb / max(src.a, 1e-5);
    float3 b = base.rgb / max(base.a, 1e-5);
    float3 blended = blendColor((int)gLayerInfo.w, b, s);

    float3 outRgb = s * sa * (1.0 - base.a) + b * base.a * (1.0 - sa) + blended * sa * base.a;
    float outA = sa + base.a * (1.0 - sa);
    return float4(outRgb, outA);   // снова premultiplied
}
)";

const char* kPresentPs = R"(
Texture2D<float4> gCanvas : register(t0);
Texture2D<float4> gOnion  : register(t1);
SamplerState gSampler    : register(s0);

cbuffer PresentCB : register(b0) {
    float4 gCanvasRect;   // x, y, w, h на экране
    float4 gViewport;     // w, h, 0, 0
    float4 gBackground;   // цвет «бумаги» холста
    float4 gCamera;       // поворот в радианах, flipX, flipY, флаг кальки
    float4 gOutside;      // цвет вокруг холста
};

float2 canvasUvFromScreen(float2 screenPx) {
    float2 center = gCanvasRect.xy + gCanvasRect.zw * 0.5;
    float2 p = screenPx - center;
    float s = sin(-gCamera.x);
    float c = cos(-gCamera.x);
    p = float2(p.x * c - p.y * s, p.x * s + p.y * c);
    return (p + gCanvasRect.zw * 0.5) / max(gCanvasRect.zw, float2(1, 1));
}

float4 PSMain(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
    float2 screenPx = uv * gViewport.xy;
    float2 canvasUv = canvasUvFromScreen(screenPx);
    if (any(canvasUv < 0.0) || any(canvasUv > 1.0)) {
        return gOutside;
    }
    // Отражение вида: контент зеркалится внутри места холста.
    if (gCamera.y > 0.0) canvasUv.x = 1.0 - canvasUv.x;
    if (gCamera.z > 0.0) canvasUv.y = 1.0 - canvasUv.y;
    // Слои лежат на «бумаге» холста, бумага — поверх цвета вокруг холста.
    float4 canvas = gCanvas.Sample(gSampler, canvasUv);
    if (gCamera.w > 0.5) {
        // Калька строго под рисунком: обычная композиция «canvas over onion».
        float4 onion = gOnion.Sample(gSampler, canvasUv);
        canvas = canvas + onion * (1.0 - canvas.a);
    }
    return float4(canvas.rgb + gBackground.rgb * (1.0 - canvas.a), 1.0);
}
)";

const char* kOnionPs = R"(
Texture2D<float4> gFrame : register(t0);
SamplerState gSampler   : register(s0);

cbuffer OnionCB : register(b0) {
    float4 gTint;        // rgb + alpha
    float4 gRect;        // x, y, w, h — прямоугольник контента кадра на холсте
    float4 gCanvasSize;  // w, h холста
};

// Калька рисуется в системе холста: камера (зум/панорама/поворот) применяется
// на финальном проходе вместе со слоями.
float4 PSMain(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
    // Проход ограничен прямоугольником непрозрачного содержимого кадра: uv
    // отсчитывается от него, поэтому пустые поля холста не шейдерятся вовсе.
    float2 canvasPx = gRect.xy + uv * gRect.zw;
    float4 texel = gFrame.Sample(gSampler, canvasPx / max(gCanvasSize.xy, float2(1, 1)));
    float3 straight = texel.rgb / max(texel.a, 1e-5);
    float3 tinted = lerp(straight, gTint.rgb * (0.35 + 0.65 * dot(straight, float3(0.299, 0.587, 0.114))), 0.7);
    float a = texel.a * gTint.a;
    return float4(tinted * a, a);   // premultiplied
}
)";

// Диагностический режим (бывшая «треугольник»-проба): рисуем без сцены и без слоёв,
// чтобы можно было проверить устройство и путь выдачи кадра на пустом хосте.
// Мазок с фиксацией альфы: берём текущую альфу слоя из копии области (gBase)
// и не даём ей вырасти — «alpha lock» из панели инструментов.
const char* kDabAlphaLockPs = R"(
Texture2D<float4> gBase : register(t0);
SamplerState gSampler   : register(s0);

cbuffer DabCB : register(b0) {
    float4 gDabCenter;
    float4 gDabRect;
    float4 gDabColor;
    float4 gDabParams;
};

float4 PSMain(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
    float2 canvasPx = gDabRect.xy + uv * gDabRect.zw;
    const float2 radius = float2(max(gDabCenter.z, 0.5), max(gDabCenter.z * saturate(gDabParams.w), 0.5));
    float dist = length((canvasPx - gDabCenter.xy) / radius);
    float inner = saturate(gDabCenter.w);
    float coverage = 1.0 - smoothstep(inner, 1.0, dist);
    float4 base = gBase.Sample(gSampler, canvasPx / max(gDabParams.xy, float2(1, 1)));
    if (coverage <= 0.0) return float4(0, 0, 0, 0);
    float a = min(base.a, coverage * gDabColor.a);
    return float4(gDabColor.rgb * a, a);
}
)";

const char* kTrianglePs = R"(
cbuffer PresentCB : register(b0) {
    float4 gCanvasRect;   // x - угол поворота в секундах
    float4 gViewport;     // w, h
    float4 gBackground;
    float4 gCamera;
};

float4 PSMain(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
    float2 screenPx = uv * gViewport.xy;
    // Экранные координаты -> NDC с сохранением пропорций кадра.
    float2 ndc = (screenPx / max(gViewport.xy, float2(1, 1))) * 2.0 - 1.0;
    ndc.x *= gViewport.x / max(gViewport.y, 1.0);
    float a = gCanvasRect.x;
    float2 p = float2(ndc.x * cos(a) - ndc.y * sin(a), ndc.x * sin(a) + ndc.y * cos(a));

    // Треугольник: три полуплоскости.
    const float2 v0 = float2(0.0, 0.8);
    const float2 v1 = float2(-0.8, -0.8);
    const float2 v2 = float2(0.8, -0.8);
    float w0 = (p.x - v0.x) * (v1.y - v0.y) - (p.y - v0.y) * (v1.x - v0.x);
    float w1 = (p.x - v1.x) * (v2.y - v1.y) - (p.y - v1.y) * (v2.x - v1.x);
    float w2 = (p.x - v2.x) * (v0.y - v2.y) - (p.y - v2.y) * (v0.x - v2.x);
    bool inside = (w0 >= 0 && w1 >= 0 && w2 >= 0) || (w0 <= 0 && w1 <= 0 && w2 <= 0);
    if (!inside) return gBackground;
    return float4(0.2, 0.7, 0.9, 1.0);
}
)";

const char* kDabPs = R"(
cbuffer DabCB : register(b0) {
    float4 gDabCenter;  // xy - центр в пикселях холста, z - радиус, w - жёсткость
    float4 gDabRect;    // x, y, w, h прямоугольника оттиска
    float4 gDabColor;   // rgba (straight)
    float4 gDabParams;  // canvasW, canvasH, erase, verticalScale (1 — круг, <1 — долото)
};

float4 PSMain(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
    float2 canvasPx = gDabRect.xy + uv * gDabRect.zw;
    const float2 radius = float2(max(gDabCenter.z, 0.5), max(gDabCenter.z * saturate(gDabParams.w), 0.5));
    // Нормированное расстояние: 1.0 — край оттиска.
    float dist = length((canvasPx - gDabCenter.xy) / radius);
    float inner = saturate(gDabCenter.w);
    float coverage = 1.0 - smoothstep(inner, 1.0, dist);
    if (coverage <= 0.0) { if (gDabParams.z > 0.5) return float4(1, 1, 1, 0); return float4(0, 0, 0, 0); }

    if (gDabParams.z > 0.5) {
        return float4(1, 1, 1, coverage * gDabColor.a);  // ластик: множитель (1 - a)
    }
    float a = coverage * gDabColor.a;
    return float4(gDabColor.rgb * a, a);                 // premultiplied
}
)";

// Пакетный оттиск: один instanced draw call на пачку штампов кисти.
// Инстанс несёт центр, радиус, альфу, цвет, жёсткость и вертикальный масштаб,
// поэтому длинный мазок стоит один draw call вместо одного на каждый штамп.
const char* kDabBatchVs = R"(
cbuffer DabBatchCB : register(b0) {
    float4 gScene;   // xy - размер слоя, z - ластик, w - alpha lock
};

struct InstIn {
    float4 inst0 : INST0;   // cx, cy, radius, alpha
    float4 inst1 : INST1;   // r, g, b, hardness
    float4 inst2 : INST2;   // verticalScale, accumulation (1/k), 0, 0
};

struct VSOut {
    float4 pos    : SV_Position;
    float2 px     : TEXCOORD0;
    float4 color  : COLOR0;
    float4 center : TEXCOORD1;   // cx, cy, radiusX, radiusY
    float  hard   : TEXCOORD2;
    float  accum  : TEXCOORD3;   // 1/k: сколько оттисков ложится на одну точку
};

VSOut VSMain(uint vid : SV_VertexID, InstIn inst) {
    // Четыре вершины на инстанс — два треугольника (TRIANGLESTRIP), без вершинного буфера.
    const float2 corners[4] = { float2(-1.0, -1.0), float2(1.0, -1.0), float2(-1.0, 1.0), float2(1.0, 1.0) };
    const float2 corner = corners[vid & 3u];
    const float radiusX = max(inst.inst0.z, 0.5);
    const float radiusY = max(inst.inst0.z * saturate(inst.inst2.x), 0.5);
    // +1 пиксель запаса под сглаженный край, как у одиночного оттиска.
    const float2 px = inst.inst0.xy + corner * (float2(radiusX, radiusY) + 1.0);
    const float2 size = max(gScene.xy, float2(1.0, 1.0));
    VSOut o;
    o.pos = float4(px.x / size.x * 2.0 - 1.0, 1.0 - px.y / size.y * 2.0, 0.0, 1.0);
    o.px = px;
    o.color = float4(inst.inst1.xyz, inst.inst0.w);
    o.center = float4(inst.inst0.xy, radiusX, radiusY);
    o.hard = saturate(inst.inst1.w);
    // 0 — «нет поправки» (значение по умолчанию у старых буферов инстансов).
    o.accum = inst.inst2.y > 0.0 ? inst.inst2.y : 1.0;
    return o;
}
)";

const char* kDabBatchPs = R"(
cbuffer DabBatchCB : register(b0) {
    float4 gScene;
};

/** Альфа одного оттиска с поправкой на перекрытие: k слоёв дают исходную непрозрачность. */
float dabAlpha(float coverage, float alpha, float accum) {
    const float single = saturate(coverage * alpha);
    if (accum >= 0.999 || single >= 0.999) return single;
    // 1 - (1 - a)^(1/k) — ровно столько нужно на оттиск, чтобы k оттисков дали «a».
    // pow(0,...) на некоторых драйверах даёт NaN, поэтому аргумент ограничен снизу.
    return saturate(1.0 - pow(max(1.0 - single, 1e-5), accum));
}

float4 PSMain(float4 pos : SV_Position, float2 px : TEXCOORD0, float4 color : COLOR0,
              float4 center : TEXCOORD1, float hard : TEXCOORD2, float accum : TEXCOORD3) : SV_Target {
    const float dist = length((px - center.xy) / max(center.zw, float2(0.5, 0.5)));
    const float coverage = 1.0 - smoothstep(hard, 1.0, dist);
    if (coverage <= 0.0) {
        if (gScene.z > 0.5) return float4(1.0, 1.0, 1.0, 0.0);
        return float4(0.0, 0.0, 0.0, 0.0);
    }
    const float a = dabAlpha(coverage, color.a, accum);
    if (gScene.z > 0.5) return float4(1.0, 1.0, 1.0, a);   // ластик
    return float4(color.rgb * a, a);                       // premultiplied
}
)";

const char* kDabBatchLockPs = R"(
Texture2D<float4> gBase : register(t0);
SamplerState gSampler   : register(s0);

cbuffer DabBatchCB : register(b0) {
    float4 gScene;
};

/** Та же поправка на перекрытие, что и в kDabBatchPs (шейдеры компилируются раздельно). */
float dabAlpha(float coverage, float alpha, float accum) {
    const float single = saturate(coverage * alpha);
    if (accum >= 0.999 || single >= 0.999) return single;
    return saturate(1.0 - pow(max(1.0 - single, 1e-5), accum));
}

float4 PSMain(float4 pos : SV_Position, float2 px : TEXCOORD0, float4 color : COLOR0,
              float4 center : TEXCOORD1, float hard : TEXCOORD2, float accum : TEXCOORD3) : SV_Target {
    const float dist = length((px - center.xy) / max(center.zw, float2(0.5, 0.5)));
    const float coverage = 1.0 - smoothstep(hard, 1.0, dist);
    if (coverage <= 0.0) return float4(0.0, 0.0, 0.0, 0.0);
    const float4 base = gBase.Sample(gSampler, px / max(gScene.xy, float2(1.0, 1.0)));
    const float a = min(base.a, dabAlpha(coverage, color.a, accum));
    return float4(color.rgb * a, a);
}
)";

// Кольцо курсора кисти: рисуется в back buffer поверх готового кадра, поэтому
// не попадает ни в кадр пипетки, ни в экспорт. Геометрия — тот же полноэкранный
// треугольник с ограниченным viewport'ом вокруг кольца.
// TYPE_INT_ARGB_PRE на Windows хранится как BGRA. Текстура не входит в кадр документа.
const char* kEditPs = R"(
Texture2D<float4> proxy : register(t0);
SamplerState linearClamp : register(s0);
float4 PSMain(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
    return proxy.Sample(linearClamp, uv);
}
)";

const char* kRingPs = R"(
cbuffer DabCB : register(b0) {
    float4 gDabCenter;  // xy - центр в пикселях вьюпорта, z - радиус, w - толщина
    float4 gDabRect;    // x, y, w, h прямоугольника кольца в пикселях вьюпорта
    float4 gDabColor;   // rgba (straight)
    float4 gDabParams;  // не используется
};

float4 PSMain(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
    float2 px = gDabRect.xy + uv * gDabRect.zw;
    const float outer = max(gDabCenter.z, 0.5);
    const float inner = max(outer - max(gDabCenter.w, 1.0), 0.0);
    const float r = length(px - gDabCenter.xy);
    // Антиалиасное кольцо: снаружи гаснет за 1 пиксель, изнутри — тоже за 1 пиксель.
    float a = (1.0 - smoothstep(outer - 1.0, outer, r)) * smoothstep(inner - 1.0, inner, r);
    a *= gDabColor.a;
    // Цвет контура — инверсия того, что под ним: прицел не закрашивает рисунок, а
    // выворачивает цвет. Смешивание INV_DEST_COLOR/INV_SRC_COLOR даёт
    // dst' = a * (1 - dst) + dst * (1 - a), то есть плавную инверсию с антиалиасингом.
    return float4(a, a, a, 1.0);
}
)";

// Цвет вокруг холста (рабочее поле вьюпорта).
constexpr float kOutsideColor[4] = {0.09f, 0.10f, 0.12f, 1.0f};

struct CompositeCB {
    float quad[4];
    float canvasSize[4];
    float layerInfo[4];
    float maskInfo[4];
    float passRect[4];   // x, y, w, h области холста для этого прохода
    float clipInfo[4];   // useClip, clipOpacity, invertClip, 0
    float clipRect[4];   // x, y, w, h маски/основания клиппинга на холсте
    float baseRect[4];   // x, y, w, h текстуры base на холсте (холст или bbox группы)
};

struct PresentCB {
    float canvasRect[4];
    float viewport[4];
    float background[4];   // цвет бумаги холста
    float camera[4];
    float outside[4];      // цвет вокруг холста
};

struct OnionCB {
    float tint[4];
    float rect[4];        // x, y, w, h прямоугольника контента на холсте
    float canvasSize[4];  // w, h холста
};

struct DabCB {
    float center[4];
    float rect[4];
    float color[4];
    float params[4];
};

// Пакетный проход: только размер слоя и режимы, всё остальное — в инстансах.
struct DabBatchCB {
    float scene[4];   // w, h слоя, ластик, alpha lock
};

// ------------------------------------------------------------ кэш шейдеров на диске
// D3DCompile — самая долгая часть старта (сотни миллисекунд на слабых машинах). Байткод
// зависит только от исходника, entry и target, поэтому компилируем один раз и держим
// результат в %LOCALAPPDATA%\VibeToon\shaders-1. Кэш-версия в имени каталога позволяет
// сбросить его без миграции, если поменяется компилятор или профиль.
constexpr const char* kShaderCacheVersion = "shaders-1";

std::string shaderCachePath(const char* entry, const char* target, const std::string& hash) {
    const char* base = std::getenv("LOCALAPPDATA");
    if (base == nullptr || *base == '\0') base = std::getenv("TEMP");
    if (base == nullptr || *base == '\0') return {};
    std::string dir = std::string(base) + "\\VibeToon\\" + kShaderCacheVersion;
    for (size_t at = dir.find("\\", 1); at != std::string::npos; at = dir.find("\\", at + 1)) {
        const std::string part = dir.substr(0, at);
        if (part.size() > 2) CreateDirectoryA(part.c_str(), nullptr);
    }
    CreateDirectoryA(dir.c_str(), nullptr);
    return dir + "\\" + entry + "_" + target + "_" + hash + ".bin";
}

std::string fnvHash(const std::string& text) {
    unsigned long long hash = 1469598103934665603ULL;
    for (unsigned char c : text) {
        hash ^= c;
        hash *= 1099511628211ULL;
    }
    char buffer[32] = {0};
    std::snprintf(buffer, sizeof(buffer), "%016llx", hash);
    return buffer;
}

bool readFile(const std::string& path, std::string& out) {
    if (path.empty()) return false;
    std::FILE* file = std::fopen(path.c_str(), "rb");
    if (file == nullptr) return false;
    std::fseek(file, 0, SEEK_END);
    const long size = std::ftell(file);
    std::fseek(file, 0, SEEK_SET);
    if (size <= 0 || size > (64L << 20)) {
        std::fclose(file);
        return false;
    }
    out.resize(static_cast<size_t>(size));
    const size_t read = std::fread(out.data(), 1, out.size(), file);
    std::fclose(file);
    return read == out.size();
}

void writeFile(const std::string& path, const std::string& data) {
    if (path.empty()) return;
    std::FILE* file = std::fopen(path.c_str(), "wb");
    if (file == nullptr) return;
    std::fwrite(data.data(), 1, data.size(), file);
    std::fclose(file);
}

/**
 * Компилирует шейдер или берёт готовый байткод из кэша. [fromCache] говорит вызывающему,
 * что при отказе CreatePixelShader/CreateVertexShader кэш надо сбросить и скомпилировать заново.
 */
bool compileOrLoad(const char* source, const char* entry, const char* target, ID3DBlob** blob,
                   std::string& error, bool& fromCache, std::string& cachePath);

bool compile(const char* source, const char* entry, const char* target, ID3DBlob** blob, std::string& error) {
    bool fromCache = false;
    std::string cachePath;
    return compileOrLoad(source, entry, target, blob, error, fromCache, cachePath);
}

bool compileOrLoad(const char* source, const char* entry, const char* target, ID3DBlob** blob,
                   std::string& error, bool& fromCache, std::string& cachePath) {
    fromCache = false;
    const std::string hash = fnvHash(std::string(kShaderCacheVersion) + "|" + entry + "|" + target + "|" + source);
    cachePath = shaderCachePath(entry, target, hash);
    std::string cached;
    if (readFile(cachePath, cached)) {
        ComPtr<ID3DBlob> loaded;
        if (SUCCEEDED(D3DCreateBlob(cached.size(), &loaded)) && loaded) {
            std::memcpy(loaded->GetBufferPointer(), cached.data(), cached.size());
            *blob = loaded.Detach();
            fromCache = true;
            return true;
        }
    }
    UINT flags = D3DCOMPILE_ENABLE_STRICTNESS | D3DCOMPILE_OPTIMIZATION_LEVEL3;
    ComPtr<ID3DBlob> errors;
    const HRESULT hr = D3DCompile(source, std::strlen(source), "vibetoon.hlsl", nullptr, nullptr, entry, target,
                                  flags, 0, blob, &errors);
    if (FAILED(hr)) {
        error = std::string("HLSL ") + entry + ": " + hresultText(hr);
        std::string compilerText;
        if (errors && errors->GetBufferSize() > 0) {
            compilerText.assign(static_cast<const char*>(errors->GetBufferPointer()), errors->GetBufferSize());
        }
        while (!compilerText.empty() && (compilerText.back() == '\n' || compilerText.back() == '\r')) {
            compilerText.pop_back();
        }
        for (char& c : compilerText) {
            if (c == '\r' || c == '\n') c = ' ';
        }
        // Строка FXC «vibetoon.hlsl(12,34-56)»: печатаем саму строку и соседние, чтобы
        // ошибку было видно в логах CI без доступа к артефактам.
        int lineNo = 0;
        const std::string marker = "vibetoon.hlsl(";
        const size_t at = compilerText.find(marker);
        if (at != std::string::npos) {
            lineNo = std::atoi(compilerText.c_str() + at + marker.size());
        }
        if (lineNo > 0) {
            const size_t length = std::strlen(source);
            size_t offset = 0;
            int current = 1;
            while (offset <= length && current <= lineNo + 2) {
                size_t end = offset;
                while (end < length && source[end] != '\n') ++end;
                if (current >= lineNo - 1) {
                    const std::string text(source + offset, end - offset);
                    compilerText += " | error context " + std::to_string(current) + ": " + text;
                }
                offset = end + 1;
                ++current;
            }
        }
        error += " | " + compilerText;
        return false;
    }
    if (*blob != nullptr) {
        const auto* bytes = static_cast<const char*>((*blob)->GetBufferPointer());
        writeFile(cachePath, std::string(bytes, (*blob)->GetBufferSize()));
    }
    return true;
}

}  // namespace

// ------------------------------------------------------------------ создание
bool RendererD3D11::create(std::unique_ptr<RendererD3D11>& out, std::string& error, bool allowWarp) {
    auto renderer = std::unique_ptr<RendererD3D11>(new RendererD3D11());
    if (!renderer->createDevice(allowWarp, error)) return false;
    if (!renderer->createSampler(error)) return false;
    if (!renderer->createBlendStates(error)) return false;
    if (!renderer->createShaders(error)) return false;
    if (!renderer->createQuad(error)) return false;
    out = std::move(renderer);
    return true;
}

bool RendererD3D11::createDevice(bool allowWarp, std::string& error) {
    UINT flags = D3D11_CREATE_DEVICE_BGRA_SUPPORT;
    D3D_FEATURE_LEVEL levels[] = {D3D_FEATURE_LEVEL_11_1, D3D_FEATURE_LEVEL_11_0};
    const D3D_DRIVER_TYPE drivers[] = {D3D_DRIVER_TYPE_HARDWARE, D3D_DRIVER_TYPE_WARP};
    HRESULT hr = E_FAIL;

    for (int i = 0; i < 2; ++i) {
        if (i == 1 && !allowWarp) break;
        D3D_FEATURE_LEVEL obtained = D3D_FEATURE_LEVEL_11_0;
        hr = D3D11CreateDevice(nullptr, drivers[i], nullptr, flags, levels, 2, D3D11_SDK_VERSION, &device_, &obtained,
                               &context_);
        if (SUCCEEDED(hr)) {
            featureLevel_ = obtained;
            warp_ = (i == 1);
            break;
        }
        device_.Reset();
        context_.Reset();
    }

    if (FAILED(hr) || !device_) {
        error = "D3D11CreateDevice: " + hresultText(hr);
        return false;
    }

    ComPtr<IDXGIDevice> dxgiDevice;
    if (SUCCEEDED(device_.As(&dxgiDevice))) {
        ComPtr<IDXGIAdapter> adapter;
        if (SUCCEEDED(dxgiDevice->GetAdapter(&adapter))) {
            DXGI_ADAPTER_DESC desc{};
            if (SUCCEEDED(adapter->GetDesc(&desc))) {
                char name[256] = {0};
                WideCharToMultiByte(CP_UTF8, 0, desc.Description, -1, name, sizeof(name) - 1, nullptr, nullptr);
                adapterName_ = name;
            }
        }
    }
    if (adapterName_.empty()) adapterName_ = warp_ ? "WARP" : "D3D11 device";
    // Контекст D3D11.1 (если доступен) даёт ClearView — очистку только области пересборки.
    context1_.Reset();
    context_.As(&context1_);
    return true;
}

bool RendererD3D11::createSampler(std::string& error) {
    D3D11_SAMPLER_DESC desc{};
    desc.Filter = D3D11_FILTER_MIN_MAG_MIP_LINEAR;
    desc.AddressU = D3D11_TEXTURE_ADDRESS_CLAMP;
    desc.AddressV = D3D11_TEXTURE_ADDRESS_CLAMP;
    desc.AddressW = D3D11_TEXTURE_ADDRESS_CLAMP;
    desc.MaxLOD = D3D11_FLOAT32_MAX;
    const HRESULT hr = device_->CreateSamplerState(&desc, &sampler_);
    if (FAILED(hr)) {
        error = "CreateSamplerState: " + hresultText(hr);
        return false;
    }
    return true;
}

bool RendererD3D11::createBlendStates(std::string& error) {
    // Непрозрачный режим: композиция считается в шейдере, аппаратное смешивание не нужно.
    {
        D3D11_BLEND_DESC desc{};
        desc.RenderTarget[0].BlendEnable = FALSE;
        desc.RenderTarget[0].RenderTargetWriteMask = D3D11_COLOR_WRITE_ENABLE_ALL;
        const HRESULT hr = device_->CreateBlendState(&desc, &opaqueBlend_);
        if (FAILED(hr)) {
            error = "CreateBlendState(opaque): " + hresultText(hr);
            return false;
        }
    }

    // Premultiplied over: результат = src + dst * (1 - srcA).
    {
        D3D11_BLEND_DESC desc{};
        desc.RenderTarget[0].BlendEnable = TRUE;
        desc.RenderTarget[0].SrcBlend = D3D11_BLEND_ONE;
        desc.RenderTarget[0].DestBlend = D3D11_BLEND_INV_SRC_ALPHA;
        desc.RenderTarget[0].BlendOp = D3D11_BLEND_OP_ADD;
        desc.RenderTarget[0].SrcBlendAlpha = D3D11_BLEND_ONE;
        desc.RenderTarget[0].DestBlendAlpha = D3D11_BLEND_INV_SRC_ALPHA;
        desc.RenderTarget[0].BlendOpAlpha = D3D11_BLEND_OP_ADD;
        desc.RenderTarget[0].RenderTargetWriteMask = D3D11_COLOR_WRITE_ENABLE_ALL;
        const HRESULT hr = device_->CreateBlendState(&desc, &alphaBlend_);
        if (FAILED(hr)) {
            error = "CreateBlendState(alpha): " + hresultText(hr);
            return false;
        }
    }

    // Кольцо-прицел: инверсия цвета под контуром. Для RGB:
    //   dst' = src * (1 - dst) + dst * (1 - src)  -> при src = a (покрытие) получается
    //   плавная инверсия с антиалиасингом; альфа назначения сохраняется как есть.
    {
        D3D11_BLEND_DESC desc{};
        desc.RenderTarget[0].BlendEnable = TRUE;
        desc.RenderTarget[0].SrcBlend = D3D11_BLEND_INV_DEST_COLOR;
        desc.RenderTarget[0].DestBlend = D3D11_BLEND_INV_SRC_COLOR;
        desc.RenderTarget[0].BlendOp = D3D11_BLEND_OP_ADD;
        desc.RenderTarget[0].SrcBlendAlpha = D3D11_BLEND_ZERO;
        desc.RenderTarget[0].DestBlendAlpha = D3D11_BLEND_ONE;
        desc.RenderTarget[0].BlendOpAlpha = D3D11_BLEND_OP_ADD;
        desc.RenderTarget[0].RenderTargetWriteMask = D3D11_COLOR_WRITE_ENABLE_ALL;
        const HRESULT hr = device_->CreateBlendState(&desc, &ringInvertBlend_);
        if (FAILED(hr)) {
            error = "CreateBlendState(cursor ring): " + hresultText(hr);
            return false;
        }
    }

    // Ластик: dst *= (1 - srcA) и для цвета, и для альфы.
    {
        D3D11_BLEND_DESC desc{};
        desc.RenderTarget[0].BlendEnable = TRUE;
        desc.RenderTarget[0].SrcBlend = D3D11_BLEND_ZERO;
        desc.RenderTarget[0].DestBlend = D3D11_BLEND_INV_SRC_ALPHA;
        desc.RenderTarget[0].BlendOp = D3D11_BLEND_OP_ADD;
        desc.RenderTarget[0].SrcBlendAlpha = D3D11_BLEND_ZERO;
        desc.RenderTarget[0].DestBlendAlpha = D3D11_BLEND_INV_SRC_ALPHA;
        desc.RenderTarget[0].BlendOpAlpha = D3D11_BLEND_OP_ADD;
        desc.RenderTarget[0].RenderTargetWriteMask = D3D11_COLOR_WRITE_ENABLE_ALL;
        const HRESULT hr = device_->CreateBlendState(&desc, &eraseBlend_);
        if (FAILED(hr)) {
            error = "CreateBlendState(erase): " + hresultText(hr);
            return false;
        }
    }
    return true;
}

bool RendererD3D11::createShaders(std::string& error) {
    // Отчёт о старте: сколько шейдеров взято из кэша и сколько реально компилировалось.
    int fromCacheCount = 0;
    int compiledCount = 0;
    const auto shadersStarted = std::chrono::steady_clock::now();

    // Байткод из кэша может быть повреждён (обрезанная запись, другой драйвер): тогда
    // удаляем файл и компилируем заново, а не падаем на старте.
    auto createVertex = [&](const char* source, const char* entry, ComPtr<ID3D11VertexShader>& shader,
                            ComPtr<ID3DBlob>* reusable, std::string& failure) {
        for (int attempt = 0; attempt < 2; ++attempt) {
            ComPtr<ID3DBlob> blob;
            bool fromCache = false;
            std::string cachePath;
            if (!compileOrLoad(source, entry, "vs_5_0", &blob, failure, fromCache, cachePath)) return false;
            if (fromCache) ++fromCacheCount; else ++compiledCount;
            const HRESULT hr =
                device_->CreateVertexShader(blob->GetBufferPointer(), blob->GetBufferSize(), nullptr, &shader);
            if (SUCCEEDED(hr)) {
                if (reusable != nullptr) *reusable = blob;
                return true;
            }
            if (!fromCache) {
                failure = std::string("CreateVertexShader(") + entry + "): " + hresultText(hr);
                return false;
            }
            std::remove(cachePath.c_str());
        }
        return false;
    };

    if (!createVertex(kCommonVs, "VSMain", quadVs_, nullptr, error)) return false;

    auto pixelShader = [&](const char* source, ComPtr<ID3D11PixelShader>& shader) {
        std::string compileError;
        for (int attempt = 0; attempt < 2; ++attempt) {
            ComPtr<ID3DBlob> blob;
            bool fromCache = false;
            std::string cachePath;
            if (!compileOrLoad(source, "PSMain", "ps_5_0", &blob, compileError, fromCache, cachePath)) {
                error = compileError;
                shaderLog_ = compileError;
                return false;
            }
            if (fromCache) ++fromCacheCount; else ++compiledCount;
            const HRESULT result =
                device_->CreatePixelShader(blob->GetBufferPointer(), blob->GetBufferSize(), nullptr, &shader);
            if (SUCCEEDED(result)) return true;
            if (!fromCache) {
                error = "CreatePixelShader: " + hresultText(result);
                return false;
            }
            std::remove(cachePath.c_str());
        }
        return false;
    };

    if (!pixelShader(kCompositePs, compositePs_)) return false;
    if (!pixelShader(kPresentPs, presentPs_)) return false;
    if (!pixelShader(kOnionPs, onionPs_)) return false;
    if (!pixelShader(kDabPs, dabPs_)) return false;
    if (!pixelShader(kTrianglePs, trianglePs_)) return false;
    if (!pixelShader(kDabAlphaLockPs, dabAlphaLockPs_)) return false;
    if (!pixelShader(kRingPs, ringPs_)) return false;
    if (!pixelShader(kEditPs, editPs_)) return false;
    if (!pixelShader(kDabBatchPs, dabBatchPs_)) return false;
    if (!pixelShader(kDabBatchLockPs, dabBatchLockPs_)) return false;

    // Вершинный шейдер пакетных оттисков: инстансные атрибуты вместо constants на каждый штамп.
    ComPtr<ID3DBlob> dabVsBlob;
    if (!createVertex(kDabBatchVs, "VSMain", dabVs_, &dabVsBlob, error)) return false;
    // Семантика INST с индексом 0..2: в HLSL это INST0/INST1/INST2 (имя + индекс),
    // поэтому в layout имя без цифры, а номер задаётся SemanticIndex.
    const D3D11_INPUT_ELEMENT_DESC dabElements[3] = {
        {"INST", 0, DXGI_FORMAT_R32G32B32A32_FLOAT, 0, 0, D3D11_INPUT_PER_INSTANCE_DATA, 1},
        {"INST", 1, DXGI_FORMAT_R32G32B32A32_FLOAT, 0, 16, D3D11_INPUT_PER_INSTANCE_DATA, 1},
        {"INST", 2, DXGI_FORMAT_R32G32B32A32_FLOAT, 0, 32, D3D11_INPUT_PER_INSTANCE_DATA, 1},
    };
    const HRESULT layoutHr = device_->CreateInputLayout(dabElements, 3, dabVsBlob->GetBufferPointer(),
                                                       dabVsBlob->GetBufferSize(), &dabLayout_);
    if (FAILED(layoutHr)) {
        error = "CreateInputLayout(dab batch): " + hresultText(layoutHr);
        return false;
    }

    auto constantBuffer = [&](size_t size, ComPtr<ID3D11Buffer>& buffer) {
        D3D11_BUFFER_DESC desc{};
        desc.ByteWidth = static_cast<UINT>((size + 15) & ~size_t(15));
        desc.Usage = D3D11_USAGE_DYNAMIC;
        desc.BindFlags = D3D11_BIND_CONSTANT_BUFFER;
        desc.CPUAccessFlags = D3D11_CPU_ACCESS_WRITE;
        const HRESULT result = device_->CreateBuffer(&desc, nullptr, &buffer);
        if (FAILED(result)) error = "CreateBuffer(constants): " + hresultText(result);
        return SUCCEEDED(result);
    };

    if (!constantBuffer(sizeof(CompositeCB), compositeCb_)) return false;
    if (!constantBuffer(sizeof(DabCB), dabCb_)) return false;
    if (!constantBuffer(sizeof(DabBatchCB), dabBatchCb_)) return false;
    // Финальный проход и калька используют один и тот же буфер констант.
    const size_t overlaySize = sizeof(PresentCB);   // буфер общий: PresentCB крупнее OnionCB
    if (!constantBuffer(overlaySize, presentCb_)) return false;

    const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(
                             std::chrono::steady_clock::now() - shadersStarted).count();
    std::fprintf(stderr, "D3D11 shaders: из кэша %d, скомпилировано %d, %lld ms\n", fromCacheCount, compiledCount,
                 static_cast<long long>(elapsed));
    std::fflush(stderr);
    return true;
}

bool RendererD3D11::createQuad(std::string& error) {
    // Вершины не нужны: полноэкранный треугольник строится в VS по SV_VertexID.
    (void)error;
    return true;
}

// ------------------------------------------------------------------ ресурсы
bool RendererD3D11::ensureCanvasTargets(std::string& error) {
    if (canvasWidth_ <= 0 || canvasHeight_ <= 0) return true;
    // Новые текстуры не содержат прошлого композита: первый кадр после них — полный.
    if (!canvasReady_ || !canvasA_ || !canvasB_) {
        canvasValid_ = false;
        compositeReady_ = false;
    }
    if (canvasReady_ && canvasA_ && canvasB_) {
        D3D11_TEXTURE2D_DESC existing{};
        canvasA_->GetDesc(&existing);
        if (static_cast<int>(existing.Width) == canvasWidth_ && static_cast<int>(existing.Height) == canvasHeight_) {
            return true;
        }
        // Размер холста изменился: старый композит недействителен.
        canvasValid_ = false;
        compositeReady_ = false;
    }

    auto makeTarget = [&](ComPtr<ID3D11Texture2D>& texture, ComPtr<ID3D11RenderTargetView>& rtv,
                          ComPtr<ID3D11ShaderResourceView>& srv) {
        D3D11_TEXTURE2D_DESC desc{};
        desc.Width = static_cast<UINT>(canvasWidth_);
        desc.Height = static_cast<UINT>(canvasHeight_);
        desc.MipLevels = 1;
        desc.ArraySize = 1;
        desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.Usage = D3D11_USAGE_DEFAULT;
        desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
        HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &texture);
        if (FAILED(hr)) {
            error = "CreateTexture2D(canvas): " + hresultText(hr);
            return false;
        }
        if (FAILED(device_->CreateRenderTargetView(texture.Get(), nullptr, &rtv))) {
            error = "CreateRenderTargetView(canvas)";
            return false;
        }
        if (FAILED(device_->CreateShaderResourceView(texture.Get(), nullptr, &srv))) {
            error = "CreateShaderResourceView(canvas)";
            return false;
        }
        return true;
    };

    if (!makeTarget(canvasA_, canvasARtv_, canvasASrv_)) return false;
    if (!makeTarget(canvasB_, canvasBRtv_, canvasBSrv_)) return false;
    canvasReady_ = true;
    dirty_.markFrame();
    return true;
}

/**
 * Прогрев шейдеров, состояний и тяжёлых ресурсов.
 *
 * D3D11 создаёт PSO лениво: первый draw каждого шейдера и первого состояния смешивания
 * компилируется драйвером в момент вызова. Без прогрева это попадало на открытие документа
 * и на первый оттиск (ступор в начале мазка). Здесь один раз прогоняются все ветки:
 * композит слоя, оттиск кисти (instanced), калька и финальный проход — на крошечном
 * 8x8 холсте, плюс заранее создаются цели кадра, staging и текстура кальки.
 *
 * Прогрев идёт на потоке рендера во время старта приложения (пока виден стартовый экран) и
 * ничего не меняет в состоянии документа: холст/сцена/калька восстанавливаются как были, а
 * временный слой удаляется.
 */
bool RendererD3D11::warmup(std::string& error) {
    if (warmedUp_) return true;
    if (!device_ || !context_) {
        error = "прогрев: устройство не создано";
        return false;
    }
    const uint64_t start = static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now().time_since_epoch())
            .count());

    // 1. Цели кадра и staging: их создание на первом кадре — ещё одна невидимая пауза.
    if (!ensureFrameTarget(error)) return false;
    if (!ensureStaging(error)) return false;

    const int savedCanvasW = canvasWidth_;
    const int savedCanvasH = canvasHeight_;
    const std::vector<SceneItem> savedScene = scene_;
    const bool savedCanvasValid = canvasValid_;

    // 2. Крошечный холст и слой: композит, оттиск, калька и финальный проход на 8x8.
    setCanvas(8, 8);
    const int warmLayer = 0x7FFF0001;
    std::vector<uint8_t> pixels(static_cast<size_t>(8) * 8 * 4, 64);
    if (!uploadLayer(warmLayer, 8, 8, pixels.data(), 32, error)) {
        setCanvas(savedCanvasW, savedCanvasH);
        return false;
    }
    {
        SceneItem item;
        item.layerId = warmLayer;
        item.width = 8.0f;
        item.height = 8.0f;
        item.opacity = 1.0f;
        std::vector<SceneItem> warmScene;
        warmScene.push_back(item);
        scene_ = std::move(warmScene);
        dirty_.markFrame();
    }

    // Оттиск кисти: тот же instanced-путь, что и у штриха (dab-шейдер + alphaBlend).
    {
        DabInstance dab{};
        dab.center[0] = 2.0f;
        dab.center[1] = 2.0f;
        dab.radius = 3.0f;
        dab.alpha = 1.0f;
        dab.color[0] = 0.2f;
        dab.color[1] = 0.3f;
        dab.color[2] = 0.4f;
        dab.hardness = 0.6f;
        dab.verticalScale = 1.0f;
        dab.accumulation = 1.0f;
        std::string dabError;
        if (!paintDabBatch(warmLayer, &dab, 1, false, false, dabError)) {
            std::fprintf(stderr, "[warmup] оттиск не прогрет: %s\n", dabError.c_str());
        }
    }

    // Калька: рисуем слот в её собственную текстуру (onion-шейдер + RTV кальки).
    {
        std::vector<uint8_t> onionPixels(8 * 8 * 4, 96);
        std::string onionError;
        if (uploadOnion(0, 8, 8, onionPixels.data(), 32, onionError)) {
            OnionLayer layer;
            layer.active = true;
            layer.tint[0] = 0.9f;
            layer.tint[1] = 0.2f;
            layer.tint[2] = 0.2f;
            layer.alpha = 0.5f;
            setOnionSlot(0, layer);
        } else {
            std::fprintf(stderr, "[warmup] калька не прогрета: %s\n", onionError.c_str());
        }
    }

    // Композит + калька + финальный проход одним принудительным кадром.
    if (!render(true, pixels_, error)) {
        // Прогрев не должен ломать старт: сообщаем и продолжаем без него.
        std::fprintf(stderr, "[warmup] кадр прогрева не удался: %s\n", error.c_str());
        error.clear();
    }

    // 3. Снимаем временное состояние: документ пользователя не затронут.
    clearOnion();
    dropLayer(warmLayer);
    setCanvas(savedCanvasW, savedCanvasH);
    scene_ = savedScene;
    canvasValid_ = savedCanvasValid;
    // Композит прогрева собран на 8x8: он не должен достаться первому настоящему кадру.
    compositeReady_ = false;
    dirty_.markFrame();
    warmedUp_ = true;
    flushGpuForWarmup();
    warmupMicros_ = static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now().time_since_epoch())
            .count()) - start;
    std::fprintf(stderr, "[warmup] шейдеры/состояния/ресурсы прогреты за %llu us\n",
                 static_cast<unsigned long long>(warmupMicros_));
    return true;
}

void RendererD3D11::flushGpuForWarmup() {
    if (!context_) return;
    context_->Flush();
    ++stats_.warmups;
}

bool RendererD3D11::ensureFrameTarget(std::string& error) {
    if (viewportWidth_ <= 0 || viewportHeight_ <= 0) return true;
    if (frameReady_) {
        D3D11_TEXTURE2D_DESC existing{};
        frame_->GetDesc(&existing);
        if (static_cast<int>(existing.Width) == viewportWidth_ &&
            static_cast<int>(existing.Height) == viewportHeight_) {
            return true;
        }
    }

    D3D11_TEXTURE2D_DESC desc{};
    desc.Width = static_cast<UINT>(viewportWidth_);
    desc.Height = static_cast<UINT>(viewportHeight_);
    desc.MipLevels = 1;
    desc.ArraySize = 1;
    desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    desc.SampleDesc.Count = 1;
    desc.Usage = D3D11_USAGE_DEFAULT;
    desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &frame_);
    if (FAILED(hr)) {
        error = "CreateTexture2D(frame): " + hresultText(hr);
        return false;
    }
    if (FAILED(device_->CreateRenderTargetView(frame_.Get(), nullptr, &frameRtv_))) {
        error = "CreateRenderTargetView(frame)";
        return false;
    }
    if (FAILED(device_->CreateShaderResourceView(frame_.Get(), nullptr, &frameSrv_))) {
        error = "CreateShaderResourceView(frame)";
        return false;
    }
    frameReady_ = true;
    stagingReady_ = false;
    dirty_.markFrame();
    return true;
}

bool RendererD3D11::ensureScratch(int width, int height, std::string& error) {
    if (scratchReady_ && scratchWidth_ == width && scratchHeight_ == height && scratch_) return true;
    D3D11_TEXTURE2D_DESC desc{};
    desc.Width = static_cast<UINT>(width);
    desc.Height = static_cast<UINT>(height);
    desc.MipLevels = 1;
    desc.ArraySize = 1;
    desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    desc.SampleDesc.Count = 1;
    desc.Usage = D3D11_USAGE_DEFAULT;
    desc.BindFlags = D3D11_BIND_SHADER_RESOURCE;
    HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &scratch_);
    if (FAILED(hr)) {
        error = "CreateTexture2D(scratch): " + hresultText(hr);
        return false;
    }
    if (FAILED(device_->CreateShaderResourceView(scratch_.Get(), nullptr, &scratchSrv_))) {
        error = "CreateShaderResourceView(scratch)";
        return false;
    }
    scratchWidth_ = width;
    scratchHeight_ = height;
    scratchReady_ = true;
    return true;
}

bool RendererD3D11::ensureStaging(std::string& error) {
    if (stagingReady_) return true;
    D3D11_TEXTURE2D_DESC desc{};
    desc.Width = static_cast<UINT>(viewportWidth_);
    desc.Height = static_cast<UINT>(viewportHeight_);
    desc.MipLevels = 1;
    desc.ArraySize = 1;
    desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    desc.SampleDesc.Count = 1;
    desc.Usage = D3D11_USAGE_STAGING;
    desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
    const HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &staging_);
    if (FAILED(hr)) {
        error = "CreateTexture2D(staging): " + hresultText(hr);
        return false;
    }
    stagingReady_ = true;
    return true;
}

bool RendererD3D11::ensureOnionCanvas(std::string& error) {
    if (canvasWidth_ <= 0 || canvasHeight_ <= 0) return true;
    if (!device_) {
        error = "калька: устройство D3D11 недоступно";
        return false;
    }
    if (onionCanvasReady_ && onionCanvas_ && onionCanvasRtv_ && onionCanvasSrv_) {
        D3D11_TEXTURE2D_DESC existing{};
        onionCanvas_->GetDesc(&existing);
        if (static_cast<int>(existing.Width) == canvasWidth_ &&
            static_cast<int>(existing.Height) == canvasHeight_) {
            return true;
        }
    }
    D3D11_TEXTURE2D_DESC desc{};
    desc.Width = static_cast<UINT>(canvasWidth_);
    desc.Height = static_cast<UINT>(canvasHeight_);
    desc.MipLevels = 1;
    desc.ArraySize = 1;
    desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    desc.SampleDesc.Count = 1;
    desc.Usage = D3D11_USAGE_DEFAULT;
    desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    const HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &onionCanvas_);
    if (FAILED(hr)) {
        error = "CreateTexture2D(onion): " + hresultText(hr);
        return false;
    }
    if (FAILED(device_->CreateRenderTargetView(onionCanvas_.Get(), nullptr, &onionCanvasRtv_))) {
        error = "CreateRenderTargetView(onion)";
        return false;
    }
    if (FAILED(device_->CreateShaderResourceView(onionCanvas_.Get(), nullptr, &onionCanvasSrv_))) {
        error = "CreateShaderResourceView(onion)";
        return false;
    }
    onionCanvasReady_ = true;
    onionCanvasHasContent_ = false;
    onionCanvasDirty_ = true;
    dirty_.markFrame();
    return true;
}

uint64_t RendererD3D11::layerTextureCountForDiagnostics() const {
    uint64_t count = 0;
    for (const auto& entry : layers_) {
        if (entry.second.texture.Get() != nullptr) ++count;
        if (entry.second.mask.Get() != nullptr) ++count;
    }
    return count;
}

uint64_t RendererD3D11::layerTextureBytesForDiagnostics() const {
    uint64_t bytes = 0;
    for (const auto& entry : layers_) {
        const auto& layer = entry.second;
        if (layer.texture.Get() != nullptr) bytes += static_cast<uint64_t>(layer.width) * layer.height * 4;
        if (layer.mask.Get() != nullptr) bytes += static_cast<uint64_t>(layer.maskWidth) * layer.maskHeight * 4;
    }
    return bytes;
}

bool RendererD3D11::classifyDeviceLoss(std::string& error) const {
    if (!device_) return false;
    const HRESULT reason = device_->GetDeviceRemovedReason();
    if (SUCCEEDED(reason)) return false;
    error = "D3D11_DEVICE_LOST: device removed " + hresultText(reason) +
            (error.empty() ? std::string() : " | " + error);
    return true;
}

bool RendererD3D11::resize(int width, int height, std::string& error) {
    // Жёсткие guard'ы: вызов D3D с нулевым device/context — это access violation внутри
    // d3d11.dll, а не возвращаемый HRESULT. Размер 0/отрицательный приходит при
    // сворачивании окна и тоже не должен доходить до D3D.
    if (!device_ || !context_) {
        error = "resize: устройство D3D11 недоступно";
        return false;
    }
    if (width <= 0 || height <= 0) {
        error = "resize: некорректный размер " + std::to_string(width) + "x" + std::to_string(height);
        return false;
    }
    width = std::max(1, width);
    height = std::max(1, height);
    if (width == viewportWidth_ && height == viewportHeight_ && frameReady_) return true;
    viewportWidth_ = width;
    viewportHeight_ = height;
    frameReady_ = false;
    stagingReady_ = false;
    pixels_.assign(static_cast<size_t>(width) * height * 4, 0);
    if (swapChain_) {
        // Back buffer'ы обязаны совпадать по размеру с кадром, иначе CopyResource не пройдёт.
        // Перед ResizeBuffers освобождаем все ссылки на back buffer и снимаем биндинги:
        // иначе DXGI отвечает E_ACCESSDENIED (0x80070005) — это и был баг ресайза окна.
        HRESULT hr = E_FAIL;
        for (int attempt = 0; attempt < 2; ++attempt) {
            releaseBackBufferRefs();
            // Флаги обязаны совпадать с флагами создания: иначе DXGI меняет их молча
            // (именно на этом сломался ALLOW_TEARING в раунде 23).
            hr = swapChain_->ResizeBuffers(0, static_cast<UINT>(width), static_cast<UINT>(height),
                                           DXGI_FORMAT_UNKNOWN, swapChainFlags_);
            if (SUCCEEDED(hr)) break;
        }
        if (FAILED(hr)) {
            // Не пересоздаём цепочку на живом HWND: второй CreateSwapChainForHwnd для того же
            // окна — источник падений внутри d3d11.dll. Отцепляем поверхность целиком, и
            // вызывающая сторона продолжает на AWT-кадре (пиксели через readback).
            const std::string text = hresultText(hr);
            std::fprintf(stderr,
                         "[resize] ResizeBuffers failed size=%dx%d hr=%s; detaching present surface\n",
                         width, height, text.c_str());
            detachSwapChain();
            ++stats_.swapChainRecreates;
            error = "swap chain отцеплен после сбоя ResizeBuffers " + text;
            return false;
        }
        backWidth_ = width;
        backHeight_ = height;
    }
    return ensureFrameTarget(error);
}

void RendererD3D11::setCanvas(int width, int height) {
    width = std::max(1, width);
    height = std::max(1, height);
    if (width == canvasWidth_ && height == canvasHeight_) return;
    canvasWidth_ = width;
    canvasHeight_ = height;
    onionCanvasDirty_ = true;
    canvasReady_ = false;
    compositeReady_ = false;
    std::string ignored;
    ensureCanvasTargets(ignored);
    dirty_.markFrame();
}

void RendererD3D11::setBackground(float r, float g, float b, float a) {
    if (background_[0] == r && background_[1] == g && background_[2] == b && background_[3] == a) return;
    background_[0] = r;
    background_[1] = g;
    background_[2] = b;
    background_[3] = a;
    // Фон рисуется только в финальном проходе: композит холста от него не зависит.
    dirty_.markPresent();
}

// -------------------------------------------------------------------- слои
bool RendererD3D11::layerFor(int layerId, LayerRes** out) {
    auto it = layers_.find(layerId);
    if (it == layers_.end()) return false;
    *out = &it->second;
    return true;
}

bool RendererD3D11::uploadLayer(int layerId, int width, int height, const uint8_t* rgba, size_t stride,
                                std::string& error) {
    if (width <= 0 || height <= 0 || !rgba) {
        error = "uploadLayer: некорректные размеры или буфер";
        return false;
    }
    LayerRes& layer = layers_[layerId];
    const bool recreate = layer.width != width || layer.height != height || !layer.texture;

    if (recreate) {
        D3D11_TEXTURE2D_DESC desc{};
        desc.Width = static_cast<UINT>(width);
        desc.Height = static_cast<UINT>(height);
        desc.MipLevels = 1;
        desc.ArraySize = 1;
        desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.Usage = D3D11_USAGE_DEFAULT;
        desc.BindFlags = D3D11_BIND_SHADER_RESOURCE | D3D11_BIND_RENDER_TARGET;
        HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &layer.texture);
        if (FAILED(hr)) {
            error = "uploadLayer: CreateTexture2D " + hresultText(hr);
            return false;
        }
        if (FAILED(device_->CreateShaderResourceView(layer.texture.Get(), nullptr, &layer.srv)) ||
            FAILED(device_->CreateRenderTargetView(layer.texture.Get(), nullptr, &layer.rtv))) {
            error = "uploadLayer: не удалось создать SRV/RTV слоя";
            return false;
        }
        layer.width = width;
        layer.height = height;
        ++textureGeneration_;
    }

    // Построчная копия только когда stride не совпадает с плотной упаковкой.
    const size_t row = static_cast<size_t>(width) * 4;
    if (stride == row) {
        context_->UpdateSubresource(layer.texture.Get(), 0, nullptr, rgba, static_cast<UINT>(row), 0);
    } else {
        std::vector<uint8_t> packed(row * static_cast<size_t>(height));
        for (int y = 0; y < height; ++y) {
            std::memcpy(packed.data() + static_cast<size_t>(y) * row, rgba + static_cast<size_t>(y) * stride, row);
        }
        context_->UpdateSubresource(layer.texture.Get(), 0, nullptr, packed.data(), static_cast<UINT>(row), 0);
    }

    dirty_.markLayer(layerId, vt::core::fullCanvas(width, height));
    return true;
}

bool RendererD3D11::uploadMask(int layerId, int width, int height, const uint8_t* alpha, size_t stride,
                               std::string& error) {
    auto it = layers_.find(layerId);
    if (it == layers_.end()) {
        error = "uploadMask: слой не загружен";
        return false;
    }
    if (width <= 0 || height <= 0 || !alpha) {
        error = "uploadMask: некорректные размеры или буфер";
        return false;
    }
    LayerRes& layer = it->second;
    if (!layer.mask || layer.maskWidth != width || layer.maskHeight != height) {
        D3D11_TEXTURE2D_DESC desc{};
        desc.Width = static_cast<UINT>(width);
        desc.Height = static_cast<UINT>(height);
        desc.MipLevels = 1;
        desc.ArraySize = 1;
        desc.Format = DXGI_FORMAT_R8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.Usage = D3D11_USAGE_DEFAULT;
        desc.BindFlags = D3D11_BIND_SHADER_RESOURCE;
        const HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &layer.mask);
        if (FAILED(hr)) {
            error = "uploadMask: CreateTexture2D " + hresultText(hr);
            return false;
        }
        if (FAILED(device_->CreateShaderResourceView(layer.mask.Get(), nullptr, &layer.maskSrv))) {
            error = "uploadMask: CreateShaderResourceView";
            return false;
        }
        layer.maskWidth = width;
        layer.maskHeight = height;
    }
    const size_t row = static_cast<size_t>(width);
    if (stride == row) {
        context_->UpdateSubresource(layer.mask.Get(), 0, nullptr, alpha, static_cast<UINT>(row), 0);
    } else {
        std::vector<uint8_t> packed(row * static_cast<size_t>(height));
        for (int y = 0; y < height; ++y) {
            std::memcpy(packed.data() + static_cast<size_t>(y) * row, alpha + static_cast<size_t>(y) * stride, row);
        }
        context_->UpdateSubresource(layer.mask.Get(), 0, nullptr, packed.data(), static_cast<UINT>(row), 0);
    }
    layer.hasMask = true;
    dirty_.markFrame();
    return true;
}

bool RendererD3D11::layerSize(int layerId, int* width, int* height) const {
    auto it = layers_.find(layerId);
    if (it == layers_.end()) return false;
    if (width) *width = it->second.width;
    if (height) *height = it->second.height;
    return true;
}

bool RendererD3D11::readLayer(int layerId, std::vector<uint8_t>& out, int& width, int& height, std::string& error) {
    auto it = layers_.find(layerId);
    if (it == layers_.end()) {
        error = "readLayer: слой не загружен";
        return false;
    }
    LayerRes& layer = it->second;
    D3D11_TEXTURE2D_DESC desc{};
    layer.texture->GetDesc(&desc);
    desc.Usage = D3D11_USAGE_STAGING;
    desc.BindFlags = 0;
    desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
    desc.MiscFlags = 0;
    ComPtr<ID3D11Texture2D> staging;
    HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &staging);
    if (FAILED(hr)) {
        error = "readLayer: staging " + hresultText(hr);
        return false;
    }
    context_->CopyResource(staging.Get(), layer.texture.Get());
    D3D11_MAPPED_SUBRESOURCE mapped{};
    hr = context_->Map(staging.Get(), 0, D3D11_MAP_READ, 0, &mapped);
    if (FAILED(hr)) {
        error = "readLayer: Map " + hresultText(hr);
        return false;
    }
    width = layer.width;
    height = layer.height;
    out.assign(static_cast<size_t>(width) * height * 4, 0);
    for (int y = 0; y < height; ++y) {
        std::memcpy(out.data() + static_cast<size_t>(y) * width * 4,
                    static_cast<const uint8_t*>(mapped.pData) + static_cast<size_t>(y) * mapped.RowPitch,
                    static_cast<size_t>(width) * 4);
    }
    context_->Unmap(staging.Get(), 0);
    ++stats_.layerReadbacks;
    return true;
}


// ---------------------------------------------- снимок прямоугольника слоя
//
// Полный readLayer() на каждом касании пера стоил 134 МБ staging + CopyResource всего
// слоя + блокирующий Map: на 4800x7000 это десятки миллисекунд, из-за которых FPS падал
// со 166 до 0.2. Здесь снимок берётся ТОЛЬКО по грязному прямоугольнику штриха, а
// ожидание GPU заменено на опрос Map с D3D11_MAP_FLAG_DO_NOT_WAIT.
bool RendererD3D11::ensureSnapshotStaging(int width, int height, std::string& error) {
    if (width <= 0 || height <= 0) {
        error = "снимок слоя: пустой прямоугольник";
        return false;
    }
    if (snapshotStaging_ && snapshotWidth_ == width && snapshotHeight_ == height) return true;
    D3D11_TEXTURE2D_DESC desc{};
    desc.Width = static_cast<UINT>(width);
    desc.Height = static_cast<UINT>(height);
    desc.MipLevels = 1;
    desc.ArraySize = 1;
    desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    desc.SampleDesc.Count = 1;
    desc.Usage = D3D11_USAGE_STAGING;
    desc.CPUAccessFlags = D3D11_CPU_ACCESS_READ;
    // Прежняя текстура отпускается только после неудачного создания: иначе терять нечего.
    ComPtr<ID3D11Texture2D> fresh;
    const HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &fresh);
    if (FAILED(hr)) {
        error = "снимок слоя: staging " + hresultText(hr);
        return false;
    }
    snapshotStaging_ = fresh;
    snapshotWidth_ = width;
    snapshotHeight_ = height;
    return true;
}

bool RendererD3D11::beginLayerSnapshot(int layerId, int x, int y, int w, int h, std::string& error) {
    snapshotPending_ = false;
    auto it = layers_.find(layerId);
    if (it == layers_.end()) {
        error = "снимок слоя: слой не загружен";
        return false;
    }
    const vt::core::Rect rect = vt::core::clipToCanvas(
        vt::core::Rect{x, y, x + w, y + h}, it->second.width, it->second.height);
    snapshotRect_ = rect;
    snapshotLayer_ = layerId;
    if (rect.empty()) return true;   // штрих ничего не изменил — патч не нужен
    if (!ensureSnapshotStaging(rect.width(), rect.height(), error)) return false;
    const D3D11_BOX box{static_cast<UINT>(rect.x0), static_cast<UINT>(rect.y0), 0,
                        static_cast<UINT>(rect.x1), static_cast<UINT>(rect.y1), 1};
    context_->CopySubresourceRegion(snapshotStaging_.Get(), 0, 0, 0, 0, it->second.texture.Get(), 0, &box);
    snapshotPending_ = true;
    ++stats_.historySnapshots;
    return true;
}

RendererD3D11::SnapshotState RendererD3D11::snapshotState() const {
    if (snapshotPending_) return SnapshotState::Pending;
    if (snapshotRect_.empty()) return SnapshotState::Idle;
    return SnapshotState::Ready;
}

RendererD3D11::SnapshotState RendererD3D11::pollLayerSnapshot(std::vector<uint8_t>& out, int& width,
                                                             int& height, std::string& error) {
    if (!snapshotPending_) {
        if (snapshotRect_.empty()) return SnapshotState::Idle;
        return SnapshotState::Ready;
    }
    if (!snapshotStaging_) {
        error = "снимок слоя: staging не создан";
        snapshotPending_ = false;
        return SnapshotState::Failed;
    }
    ++stats_.snapshotPolls;
    D3D11_MAPPED_SUBRESOURCE mapped{};
    // DO_NOT_WAIT: пока GPU копирует, Map отдаёт WAS_STILL_DRAWING, и воркер просто
    // возвращается к следующей задаче — ни ожидания, ни stall в горячем пути.
    const HRESULT hr = context_->Map(snapshotStaging_.Get(), 0, D3D11_MAP_READ,
                                     D3D11_MAP_FLAG_DO_NOT_WAIT, &mapped);
    if (hr == DXGI_ERROR_WAS_STILL_DRAWING) return SnapshotState::Pending;
    if (FAILED(hr)) {
        error = "снимок слоя: Map " + hresultText(hr);
        snapshotPending_ = false;
        return SnapshotState::Failed;
    }
    width = snapshotRect_.width();
    height = snapshotRect_.height();
    const size_t rowBytes = static_cast<size_t>(width) * 4;
    out.resize(rowBytes * static_cast<size_t>(height));
    const uint8_t* source = static_cast<const uint8_t*>(mapped.pData);
    if (static_cast<size_t>(mapped.RowPitch) == rowBytes) {
        std::memcpy(out.data(), source, rowBytes * static_cast<size_t>(height));
    } else {
        for (int row = 0; row < height; ++row) {
            std::memcpy(out.data() + static_cast<size_t>(row) * rowBytes,
                        source + static_cast<size_t>(row) * mapped.RowPitch, rowBytes);
        }
    }
    context_->Unmap(snapshotStaging_.Get(), 0);
    snapshotPending_ = false;
    return SnapshotState::Ready;
}

bool RendererD3D11::readLayerRegion(int layerId, int x, int y, int w, int h, std::vector<uint8_t>& out,
                                   std::string& error) {
    if (!beginLayerSnapshot(layerId, x, y, w, h, error)) return false;
    // Явная операция (пипетка, отладочный снимок): короткое ожидание допустимо, но оно
    // ограничено по ВРЕМЕНИ, а не по числу попыток: опрос без ожидания на быстром
    // устройстве успевает «прокрутиться» сотни раз, пока копирование ещё идёт.
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(250);
    while (std::chrono::steady_clock::now() < deadline) {
        int width = 0;
        int height = 0;
        const SnapshotState state = pollLayerSnapshot(out, width, height, error);
        if (state == SnapshotState::Ready) {
            ++stats_.regionReadbacks;
            if (strokeActiveForStats_) ++stats_.strokeReadbacks;
            return true;
        }
        if (state == SnapshotState::Idle) return true;
        if (state == SnapshotState::Failed) return false;
        std::this_thread::sleep_for(std::chrono::microseconds(200));
    }
    error = "readLayerRegion: снимок не дождались за 250 мс";
    return false;
}

bool RendererD3D11::uploadLayerRegion(int layerId, int x, int y, int w, int h,
                                      const unsigned char* rgba, size_t stride, std::string& error) {
    auto it = layers_.find(layerId);
    if (it == layers_.end()) {
        error = "uploadLayerRegion: слой не загружен";
        return false;
    }
    LayerRes& layer = it->second;
    const vt::core::Rect rect = vt::core::clipToCanvas(vt::core::Rect{x, y, x + w, y + h}, layer.width,
                                                      layer.height);
    if (rect.empty() || !rgba) return true;
    if (rect.width() != w || rect.height() != h) {
        error = "uploadLayerRegion: прямоугольник вне слоя";
        return false;
    }
    const size_t row = static_cast<size_t>(w) * 4;
    if (stride < row) {
        error = "uploadLayerRegion: короткая строка";
        return false;
    }
    const bool packed = stride == row;
    if (!packed) {
        // UpdateSubresource ждёт плотно упакованный прямоугольник.
        std::vector<uint8_t> dense(row * static_cast<size_t>(h));
        for (int line = 0; line < h; ++line) {
            std::memcpy(dense.data() + static_cast<size_t>(line) * row, rgba + static_cast<size_t>(line) * stride, row);
        }
        return uploadLayerRegion(layerId, x, y, w, h, dense.data(), row, error);
    }
    const D3D11_BOX box{static_cast<UINT>(rect.x0), static_cast<UINT>(rect.y0), 0,
                        static_cast<UINT>(rect.x1), static_cast<UINT>(rect.y1), 1};
    context_->UpdateSubresource(layer.texture.Get(), 0, &box, rgba, static_cast<UINT>(row),
                                static_cast<UINT>(row * static_cast<size_t>(h)));
    ++stats_.regionUploads;
    // Прямоугольник правки попадает в грязную зону слоя: следующий кадр пересоберёт
    // только его, а не весь холст (иначе Undo/Redo на 4800x7000 стоит кадр целиком).
    // Раньше здесь стоял ещё и markFrame(), и он ровно это обещание и отменял: каждая
    // загрузка прямоугольника (Undo/Redo, откат штриха) пересобирала холст целиком.
    dirty_.markLayer(layerId, rect);
    return true;
}

void RendererD3D11::dropLayer(int layerId) {
    if (layers_.erase(layerId) > 0) dirty_.markFrame();
}

void RendererD3D11::clearLayers() {
    layers_.clear();
    dirty_.markFrame();
}

// ------------------------------------------------------------------- калька
bool RendererD3D11::uploadOnion(int slot, int width, int height, const uint8_t* rgba, size_t stride,
                                std::string& error) {
    if (slot < 0 || slot >= vt::core::kMaxOnionSlots) {
        error = "uploadOnion: слот 0.." + std::to_string(vt::core::kMaxOnionSlots - 1);
        return false;
    }
    if (width <= 0 || height <= 0 || !rgba) {
        error = "uploadOnion: некорректные размеры или буфер";
        return false;
    }
    OnionRes& target = onion_[slot];
    if (!target.texture || target.width != width || target.height != height) {
        D3D11_TEXTURE2D_DESC desc{};
        desc.Width = static_cast<UINT>(width);
        desc.Height = static_cast<UINT>(height);
        desc.MipLevels = 1;
        desc.ArraySize = 1;
        desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.Usage = D3D11_USAGE_DEFAULT;
        desc.BindFlags = D3D11_BIND_SHADER_RESOURCE;
        HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &target.texture);
        if (FAILED(hr)) {
            error = "uploadOnion: CreateTexture2D " + hresultText(hr);
            return false;
        }
        if (FAILED(device_->CreateShaderResourceView(target.texture.Get(), nullptr, &target.srv))) {
            error = "uploadOnion: CreateShaderResourceView";
            return false;
        }
        target.width = width;
        target.height = height;
    }
    const size_t row = static_cast<size_t>(width) * 4;
    if (stride == row) {
        context_->UpdateSubresource(target.texture.Get(), 0, nullptr, rgba, static_cast<UINT>(row), 0);
    } else {
        std::vector<uint8_t> packed(row * static_cast<size_t>(height));
        for (int y = 0; y < height; ++y) {
            std::memcpy(packed.data() + static_cast<size_t>(y) * row, rgba + static_cast<size_t>(y) * stride, row);
        }
        context_->UpdateSubresource(target.texture.Get(), 0, nullptr, packed.data(), static_cast<UINT>(row), 0);
    }
    // Прямоугольник непрозрачного содержимого: по нему пройдёт проход кальки.
    int minX = width;
    int minY = height;
    int maxX = -1;
    int maxY = -1;
    for (int y = 0; y < height; ++y) {
        const uint8_t* line = rgba + static_cast<size_t>(y) * stride;
        for (int x = 0; x < width; ++x) {
            if (line[static_cast<size_t>(x) * 4 + 3] == 0) continue;
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
        }
    }
    if (maxX < minX || maxY < minY) {
        target.content[0] = target.content[1] = target.content[2] = target.content[3] = 0;
        target.ready = false;   // пустой кадр рисовать нечего
        onionCanvasDirty_ = true;
        dirty_.markPresent();   // только накладка кальки: слои не пересобираются
        return true;
    }
    target.content[0] = minX;
    target.content[1] = minY;
    target.content[2] = maxX + 1;
    target.content[3] = maxY + 1;
    target.ready = true;
    onionCanvasDirty_ = true;
    dirty_.markPresent();   // только накладка кальки: слои не пересобираются
    return true;
}

void RendererD3D11::setOnionParams(const OnionLayer& previous, const OnionLayer& next) {
    setOnionSlot(0, previous);
    setOnionSlot(1, next);
}

void RendererD3D11::setOnionSlot(int slot, const OnionLayer& params) {
    if (slot < 0 || slot >= vt::core::kMaxOnionSlots) return;
    onion_[slot].params = params;
    onionCanvasDirty_ = true;
    dirty_.markPresent();   // только накладка кальки: слои не пересобираются
}

void RendererD3D11::clearOnion() {
    for (OnionRes& slot : onion_) slot.ready = false;
    onionCanvasDirty_ = true;
    dirty_.markPresent();   // только накладка кальки: слои не пересобираются
}

// -------------------------------------------------------------------- кисть
bool RendererD3D11::paintDab(int layerId, float cx, float cy, float radius, float hardness, float r, float g,
                             float b, float a, bool erase, bool alphaLock, std::string& error) {
    return paintDabShaped(layerId, cx, cy, radius, 1.0f, hardness, r, g, b, a, erase, alphaLock, error);
}

bool RendererD3D11::paintDabShaped(int layerId, float cx, float cy, float radius, float verticalScale,
                                   float hardness, float r, float g, float b, float a, bool erase, bool alphaLock,
                                   std::string& error) {
    LayerRes* layer = nullptr;
    if (!layerFor(layerId, &layer)) {
        error = "paintDab: слой не загружен";
        return false;
    }
    const vt::core::Rect bounds =
        vt::core::clipToCanvas(vt::core::dabBounds(cx, cy, radius + 1.0f), layer->width, layer->height);
    if (bounds.empty()) return true;

    D3D11_VIEWPORT viewport{};
    viewport.TopLeftX = static_cast<float>(bounds.x0);
    viewport.TopLeftY = static_cast<float>(bounds.y0);
    viewport.Width = static_cast<float>(bounds.width());
    viewport.Height = static_cast<float>(bounds.height());
    viewport.MinDepth = 0.0f;
    viewport.MaxDepth = 1.0f;

    DabCB cb{};
    cb.center[0] = cx;
    cb.center[1] = cy;
    cb.center[2] = std::max(0.5f, radius);
    cb.center[3] = std::clamp(hardness, 0.0f, 1.0f);
    cb.rect[0] = static_cast<float>(bounds.x0);
    cb.rect[1] = static_cast<float>(bounds.y0);
    cb.rect[2] = static_cast<float>(bounds.width());
    cb.rect[3] = static_cast<float>(bounds.height());
    cb.color[0] = r;
    cb.color[1] = g;
    cb.color[2] = b;
    cb.color[3] = std::clamp(a, 0.0f, 1.0f);
    cb.params[0] = static_cast<float>(layer->width);
    cb.params[1] = static_cast<float>(layer->height);
    cb.params[2] = erase ? 1.0f : 0.0f;
    cb.params[3] = std::clamp(verticalScale, 0.05f, 1.0f);

    D3D11_MAPPED_SUBRESOURCE mapped{};
    if (FAILED(context_->Map(dabCb_.Get(), 0, D3D11_MAP_WRITE_DISCARD, 0, &mapped))) {
        error = "paintDab: не удалось обновить константы";
        return false;
    }
    std::memcpy(mapped.pData, &cb, sizeof(cb));
    context_->Unmap(dabCb_.Get(), 0);

    // Alpha lock: копия области слоя нужна как источник альфы в шейдере.
    ComPtr<ID3D11ShaderResourceView> alphaSource;
    if (alphaLock && !erase) {
        if (!ensureScratch(layer->width, layer->height, error)) return false;
        const D3D11_BOX box{static_cast<UINT>(bounds.x0), static_cast<UINT>(bounds.y0), 0,
                            static_cast<UINT>(bounds.x1), static_cast<UINT>(bounds.y1), 1};
        context_->CopySubresourceRegion(scratch_.Get(), 0, box.left, box.top, 0, layer->texture.Get(), 0, &box);
        alphaSource = scratchSrv_;
    }

    ID3D11RenderTargetView* rtvs[1] = {layer->rtv.Get()};
    context_->OMSetRenderTargets(1, rtvs, nullptr);
    context_->RSSetViewports(1, &viewport);
    context_->OMSetBlendState(erase ? eraseBlend_.Get() : alphaBlend_.Get(), nullptr, 0xFFFFFFFF);
    context_->IASetInputLayout(nullptr);
    context_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
    context_->VSSetShader(quadVs_.Get(), nullptr, 0);
    context_->PSSetShader(alphaSource ? dabAlphaLockPs_.Get() : dabPs_.Get(), nullptr, 0);
    if (alphaSource) {
        ID3D11ShaderResourceView* srvs[1] = {alphaSource.Get()};
        context_->PSSetShaderResources(0, 1, srvs);
    }
    ID3D11Buffer* cbs[1] = {dabCb_.Get()};
    context_->PSSetConstantBuffers(0, 1, cbs);
    ID3D11SamplerState* samplers[1] = {sampler_.Get()};
    context_->PSSetSamplers(0, 1, samplers);
    context_->Draw(3, 0);

    ID3D11RenderTargetView* none[1] = {nullptr};
    context_->OMSetRenderTargets(1, none, nullptr);
    if (alphaSource) {
        ID3D11ShaderResourceView* noneSrv[1] = {nullptr};
        context_->PSSetShaderResources(0, 1, noneSrv);
    }

    dirty_.markLayer(layerId, bounds);
    return true;
}

bool RendererD3D11::ensureDabInstances(size_t bytes, std::string& error) {
    // Динамический вершинный буфер инстансов: растём по необходимости, на кадр не аллоцируем.
    if (dabInstances_ && dabInstanceBytes_ >= bytes) return true;
    const size_t target = std::max<size_t>(bytes, 4096 * sizeof(DabInstance));
    D3D11_BUFFER_DESC desc{};
    desc.ByteWidth = static_cast<UINT>(target);
    desc.Usage = D3D11_USAGE_DYNAMIC;
    desc.BindFlags = D3D11_BIND_VERTEX_BUFFER;
    desc.CPUAccessFlags = D3D11_CPU_ACCESS_WRITE;
    ComPtr<ID3D11Buffer> buffer;
    const HRESULT hr = device_->CreateBuffer(&desc, nullptr, &buffer);
    if (FAILED(hr)) {
        error = "пакет оттисков: CreateBuffer " + hresultText(hr);
        return false;
    }
    dabInstances_ = buffer;
    dabInstanceBytes_ = target;
    return true;
}

bool RendererD3D11::paintDabBatch(int layerId, const DabInstance* dabs, int count, bool erase, bool alphaLock,
                                  std::string& error) {
    LayerRes* layer = nullptr;
    if (!layerFor(layerId, &layer)) {
        error = "paintDabBatch: слой не загружен";
        return false;
    }
    if (dabs == nullptr || count <= 0) return true;
    if (count > 65536) {
        error = "paintDabBatch: слишком большой пакет";
        return false;
    }

    // Общий bbox пакета: копия слоя для alpha lock и пометка изменений делаются один раз.
    vt::core::Rect unionRect;
    bool any = false;
    for (int i = 0; i < count; ++i) {
        const DabInstance& d = dabs[i];
        if (!std::isfinite(d.center[0]) || !std::isfinite(d.center[1]) || !std::isfinite(d.radius) ||
            d.radius <= 0.0f || d.radius > 2048.0f) {
            continue;
        }
        const vt::core::Rect bounds =
            vt::core::clipToCanvas(vt::core::dabBounds(d.center[0], d.center[1], d.radius + 1.0f), layer->width,
                                   layer->height);
        if (bounds.empty()) continue;
        unionRect = any ? vt::core::unite(unionRect, bounds) : bounds;
        any = true;
    }
    if (!any) return true;

    ComPtr<ID3D11ShaderResourceView> alphaSource;
    if (alphaLock && !erase) {
        if (!ensureScratch(layer->width, layer->height, error)) return false;
        const D3D11_BOX box{static_cast<UINT>(unionRect.x0), static_cast<UINT>(unionRect.y0), 0,
                            static_cast<UINT>(unionRect.x1), static_cast<UINT>(unionRect.y1), 1};
        context_->CopySubresourceRegion(scratch_.Get(), 0, box.left, box.top, 0, layer->texture.Get(), 0, &box);
        alphaSource = scratchSrv_;
    }

    const size_t bytes = static_cast<size_t>(count) * sizeof(DabInstance);
    if (!ensureDabInstances(bytes, error)) return false;

    D3D11_MAPPED_SUBRESOURCE mapped{};
    if (FAILED(context_->Map(dabInstances_.Get(), 0, D3D11_MAP_WRITE_DISCARD, 0, &mapped))) {
        error = "пакет оттисков: не удалось заполнить инстансы";
        return false;
    }
    std::memcpy(mapped.pData, dabs, bytes);
    context_->Unmap(dabInstances_.Get(), 0);

    DabBatchCB cb{};
    cb.scene[0] = static_cast<float>(layer->width);
    cb.scene[1] = static_cast<float>(layer->height);
    cb.scene[2] = erase ? 1.0f : 0.0f;
    cb.scene[3] = alphaSource ? 1.0f : 0.0f;
    D3D11_MAPPED_SUBRESOURCE cbMapped{};
    if (FAILED(context_->Map(dabBatchCb_.Get(), 0, D3D11_MAP_WRITE_DISCARD, 0, &cbMapped))) {
        error = "пакет оттисков: не удалось обновить константы";
        return false;
    }
    std::memcpy(cbMapped.pData, &cb, sizeof(cb));
    context_->Unmap(dabBatchCb_.Get(), 0);

    D3D11_VIEWPORT viewport{};
    viewport.Width = static_cast<float>(layer->width);
    viewport.Height = static_cast<float>(layer->height);
    viewport.MaxDepth = 1.0f;

    const UINT stride = sizeof(DabInstance);
    const UINT offset = 0;
    ID3D11Buffer* vertexBuffers[1] = {dabInstances_.Get()};
    ID3D11RenderTargetView* rtvs[1] = {layer->rtv.Get()};
    ID3D11Buffer* cbs[1] = {dabBatchCb_.Get()};
    context_->OMSetRenderTargets(1, rtvs, nullptr);
    context_->RSSetViewports(1, &viewport);
    context_->OMSetBlendState(erase ? eraseBlend_.Get() : alphaBlend_.Get(), nullptr, 0xFFFFFFFF);
    context_->IASetInputLayout(dabLayout_.Get());
    context_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLESTRIP);
    context_->IASetVertexBuffers(0, 1, vertexBuffers, &stride, &offset);
    context_->VSSetShader(dabVs_.Get(), nullptr, 0);
    context_->PSSetShader(alphaSource ? dabBatchLockPs_.Get() : dabBatchPs_.Get(), nullptr, 0);
    // gScene читают оба шейдера: VS переводит пиксели слоя в clip space, PS берёт режимы.
    context_->VSSetConstantBuffers(0, 1, cbs);
    context_->PSSetConstantBuffers(0, 1, cbs);
    if (alphaSource) {
        ID3D11ShaderResourceView* srvs[1] = {alphaSource.Get()};
        context_->PSSetShaderResources(0, 1, srvs);
    }
    context_->DrawInstanced(4, static_cast<UINT>(count), 0, 0);

    ID3D11RenderTargetView* none[1] = {nullptr};
    context_->OMSetRenderTargets(1, none, nullptr);
    context_->IASetInputLayout(nullptr);
    // Вершинный буфер не снимаем: все прочие проходы работают без input layout, а
    // IASetVertexBuffers с нулевым stride на WARP роняет процесс. Следующий батч
    // перепривяжет буфер сам.
    if (alphaSource) {
        ID3D11ShaderResourceView* noneSrv[1] = {nullptr};
        context_->PSSetShaderResources(0, 1, noneSrv);
    }
    ++stats_.dabBatches;
    stats_.dabInstances += static_cast<uint64_t>(count);
    dirty_.markLayer(layerId, unionRect);
    return true;
}

// ------------------------------------------------------------------ рендер
// Бюджет буферов групп: два bbox-буфера на уровень вложенности. Если группа не
// влезает, она рисуется плоско — кадр остаётся корректным, память ограниченной.
constexpr size_t kGroupBufferBudgetBytes = 96u * 1024u * 1024u;

bool RendererD3D11::ensureGroupSurface(size_t depth, int width, int height, std::string& error) {
    if (width <= 0 || height <= 0) {
        error = "группа: пустой прямоугольник буфера";
        return false;
    }
    if (groupSurfaces_.size() <= depth) groupSurfaces_.resize(depth + 1);
    GroupSurface& surface = groupSurfaces_[depth];
    if (surface.ready && surface.width == width && surface.height == height) return true;

    surface = GroupSurface{};
    D3D11_TEXTURE2D_DESC desc{};
    desc.Width = static_cast<UINT>(width);
    desc.Height = static_cast<UINT>(height);
    desc.MipLevels = 1;
    desc.ArraySize = 1;
    desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    desc.SampleDesc.Count = 1;
    desc.Usage = D3D11_USAGE_DEFAULT;
    desc.BindFlags = D3D11_BIND_RENDER_TARGET | D3D11_BIND_SHADER_RESOURCE;
    for (int i = 0; i < 2; ++i) {
        HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &surface.texture[i]);
        if (FAILED(hr)) {
            error = "группа: CreateTexture2D(" + std::to_string(width) + "x" + std::to_string(height) +
                    "): " + hresultText(hr);
            return false;
        }
        if (FAILED(device_->CreateRenderTargetView(surface.texture[i].Get(), nullptr, &surface.rtv[i]))) {
            error = "группа: CreateRenderTargetView";
            return false;
        }
        if (FAILED(device_->CreateShaderResourceView(surface.texture[i].Get(), nullptr, &surface.srv[i]))) {
            error = "группа: CreateShaderResourceView";
            return false;
        }
    }
    surface.width = width;
    surface.height = height;
    surface.ready = true;
    surface.bytes = static_cast<size_t>(width) * static_cast<size_t>(height) * 4u * 2u;
    return true;
}

bool RendererD3D11::drawComposite(const Accumulator& acc, const CompositeDraw& draw, std::string& error) {
    if (draw.texture == nullptr || acc.rtv == nullptr || acc.srv == nullptr || acc.scratchSrv == nullptr) return true;
    if (acc.rect.empty()) return true;

    // Проход ограничен прямоугольником элемента и bbox аккумулятора: на холсте это
    // прежний per-layer проход, в группе — только её область, а не весь холст.
    // Для холста дополнительно действует область пересборки кадра: вне неё пиксели
    // накопителя уже верны, перерисовывать их не нужно. Буферы групп рисуются целиком,
    // потому что в них локальные координаты и своя база.
    // limit — прямоугольник аккумулятора и НАЧАЛО его системы координат (в неё переводятся
    // вьюпорт и копия базы), pass — то, что реально перерисовывается в этом кадре.
    const vt::core::Rect limit = acc.rect;
    vt::core::Rect pass = limit;
    if (compositeClipActive_ && acc.texture == canvasA_.Get()) {
        pass = vt::core::intersect(pass, compositeClip_);
        if (pass.empty()) return true;
    }
    const float left = std::max(static_cast<float>(pass.x0), std::floor(draw.quad[0]));
    const float top = std::max(static_cast<float>(pass.y0), std::floor(draw.quad[1]));
    const float right = std::min(static_cast<float>(pass.x1), std::ceil(draw.quad[0] + draw.quad[2]));
    const float bottom = std::min(static_cast<float>(pass.y1), std::ceil(draw.quad[1] + draw.quad[3]));
    if (!(right > left) || !(bottom > top)) return true;   // элемент вне области

    // Вершинный шейдер строит треугольник по вьюпорту, поэтому координаты вьюпорта —
    // пиксели текущего буфера (на холсте это те же пиксели, в группе — локальные).
    D3D11_VIEWPORT viewport{};
    // Вьюпорт — в координатах текстуры аккумулятора, поэтому смещение считается
    // от начала limit, а не от обрезанного прямоугольника перерисовки.
    viewport.TopLeftX = left - static_cast<float>(limit.x0);
    viewport.TopLeftY = top - static_cast<float>(limit.y0);
    viewport.Width = right - left;
    viewport.Height = bottom - top;
    viewport.MaxDepth = 1.0f;
    context_->RSSetViewports(1, &viewport);

    // Копия накопленного в scratch только по прямоугольнику прохода: дальше шейдер
    // читает базу из неё, а пишет в аккумулятор, поэтому RTV и SRV не совпадают,
    // и при этом за кадр не появляется ни одного прохода по всему холсту.
    ID3D11RenderTargetView* noRtv[1] = {nullptr};
    context_->OMSetRenderTargets(1, noRtv, nullptr);
    ID3D11ShaderResourceView* noSrv[4] = {nullptr, nullptr, nullptr, nullptr};
    context_->PSSetShaderResources(0, 4, noSrv);
    const UINT copyX = static_cast<UINT>(left - static_cast<float>(limit.x0));
    const UINT copyY = static_cast<UINT>(top - static_cast<float>(limit.y0));
    D3D11_BOX copyBox{};
    copyBox.left = copyX;
    copyBox.top = copyY;
    copyBox.front = 0;
    copyBox.right = copyX + static_cast<UINT>(right - left);
    copyBox.bottom = copyY + static_cast<UINT>(bottom - top);
    copyBox.back = 1;
    context_->CopySubresourceRegion(acc.scratch, 0, copyX, copyY, 0, acc.texture, 0, &copyBox);

    ID3D11RenderTargetView* rtvs[1] = {acc.rtv};
    context_->OMSetRenderTargets(1, rtvs, nullptr);
    context_->OMSetBlendState(opaqueBlend_.Get(), nullptr, 0xFFFFFFFF);

    CompositeCB cb{};
    // Текстура растягивается на прямоугольник целиком: координаты нормализуются.
    cb.quad[0] = draw.quad[0];
    cb.quad[1] = draw.quad[1];
    cb.quad[2] = draw.quad[2] > 0.0f ? draw.quad[2] : 1.0f;
    cb.quad[3] = draw.quad[3] > 0.0f ? draw.quad[3] : 1.0f;
    cb.canvasSize[0] = static_cast<float>(canvasWidth_);
    cb.canvasSize[1] = static_cast<float>(canvasHeight_);
    cb.layerInfo[0] = draw.texSize[0];
    cb.layerInfo[1] = draw.texSize[1];
    cb.layerInfo[2] = std::clamp(draw.opacity, 0.0f, 1.0f);
    cb.layerInfo[3] = static_cast<float>(vt::core::blendShaderIndex(draw.blend));
    cb.maskInfo[0] = (draw.useLayerMask && draw.layerMask != nullptr) ? 1.0f : 0.0f;
    cb.maskInfo[1] = draw.invertLayerMask ? 1.0f : 0.0f;
    cb.clipInfo[0] = draw.clip != nullptr ? 1.0f : 0.0f;
    cb.clipInfo[1] = std::clamp(draw.clipOpacity, 0.0f, 1.0f);
    cb.clipInfo[2] = draw.clipInvert ? 1.0f : 0.0f;
    for (int i = 0; i < 4; ++i) cb.clipRect[i] = draw.clipRect[i];
    cb.baseRect[0] = static_cast<float>(limit.x0);
    cb.baseRect[1] = static_cast<float>(limit.y0);
    cb.baseRect[2] = static_cast<float>(limit.width());
    cb.baseRect[3] = static_cast<float>(limit.height());
    // passRect — в пикселях холста: по нему восстанавливается позиция пикселя.
    cb.passRect[0] = left;
    cb.passRect[1] = top;
    cb.passRect[2] = right - left;
    cb.passRect[3] = bottom - top;

    D3D11_MAPPED_SUBRESOURCE mapped{};
    if (FAILED(context_->Map(compositeCb_.Get(), 0, D3D11_MAP_WRITE_DISCARD, 0, &mapped))) {
        error = "композиция: не удалось обновить константы";
        return false;
    }
    std::memcpy(mapped.pData, &cb, sizeof(cb));
    context_->Unmap(compositeCb_.Get(), 0);

    ID3D11ShaderResourceView* srvs[4] = {acc.scratchSrv, draw.texture,
                                        cb.maskInfo[0] > 0.5f ? draw.layerMask : nullptr, draw.clip};
    context_->PSSetShaderResources(0, 4, srvs);
    ID3D11Buffer* cbs[1] = {compositeCb_.Get()};
    context_->PSSetConstantBuffers(0, 1, cbs);
    context_->PSSetShader(compositePs_.Get(), nullptr, 0);
    context_->Draw(3, 0);
    return true;
}

bool RendererD3D11::drawLayer(const Accumulator& acc, const LayerRes& layer, const SceneItem& item,
                              ID3D11ShaderResourceView* clip, const SceneItem* clipItem, std::string& error) {
    CompositeDraw draw;
    draw.texture = layer.srv.Get();
    draw.quad[0] = item.x;
    draw.quad[1] = item.y;
    draw.quad[2] = item.width;
    draw.quad[3] = item.height;
    draw.texSize[0] = static_cast<float>(layer.width);
    draw.texSize[1] = static_cast<float>(layer.height);
    draw.opacity = item.opacity;
    draw.blend = item.blend;
    draw.useLayerMask = item.useMask && layer.hasMask;
    draw.invertLayerMask = item.invertMask;
    draw.layerMask = layer.hasMask ? layer.maskSrv.Get() : nullptr;
    draw.clip = clip;
    draw.clipOpacity = item.clipOpacity;
    draw.clipInvert = false;
    if (clipItem != nullptr) {
        draw.clipRect[0] = clipItem->x;
        draw.clipRect[1] = clipItem->y;
        draw.clipRect[2] = clipItem->width > 0.0f ? clipItem->width : 1.0f;
        draw.clipRect[3] = clipItem->height > 0.0f ? clipItem->height : 1.0f;
    }
    return drawComposite(acc, draw, error);
}

bool RendererD3D11::compositeRange(size_t& index, Accumulator& acc, size_t depth,
                                   std::vector<PendingMask>& masks, std::string& error) {
    const size_t count = scene_.size();
    // Индекс элемента сцены по id слоя: нужен для прямоугольника основания клиппинга.
    std::unordered_map<int, size_t> itemIndexByLayer;
    itemIndexByLayer.reserve(count);
    for (size_t i = 0; i < count; ++i) itemIndexByLayer.emplace(scene_[i].layerId, i);

    while (index < count) {
        const SceneItem& item = scene_[index];
        if (item.op == vt::core::SceneOp::EndGroup) return true;   // закрывает вызывающий

        if (item.op == vt::core::SceneOp::Layer) {
            LayerRes* layer = nullptr;
            if (!layerFor(item.layerId, &layer) || !item.visible || item.opacity <= 0.0f) {
                ++stats_.skippedLayers;
                ++index;
                continue;
            }
            // Клиппинг: нужна текстура основания. Нет её — слой не показываем вовсе,
            // иначе клиппированное содержимое «разлилось» бы по всему холсту.
            LayerRes* clip = nullptr;
            const SceneItem* clipItem = nullptr;
            if (item.clipLayerId >= 0) {
                // Основание должно быть в сцене и стоять ниже клиппированного слоя.
                const auto found = itemIndexByLayer.find(item.clipLayerId);
                if (found != itemIndexByLayer.end() && found->second < index) {
                    clipItem = &scene_[found->second];
                }
                if (clipItem == nullptr || !layerFor(item.clipLayerId, &clip) || clip == nullptr) {
                    ++stats_.skippedLayers;
                    ++index;
                    continue;
                }
            }
            if (!drawLayer(acc, *layer, item, clip != nullptr ? clip->srv.Get() : nullptr, clipItem, error)) return false;

            ++stats_.compositedLayers;
            ++index;
            continue;
        }

        // ---- начало группы -------------------------------------------------
        const size_t beginIndex = index;
        const vt::core::GroupBounds bounds = beginIndex < groupBounds_.size() ? groupBounds_[beginIndex]
                                                                             : vt::core::GroupBounds{};
        const bool normalOrPass = item.blend == vt::core::Blend::Normal || item.blend == vt::core::Blend::Pass;
        const bool needsBuffer = vt::core::maskpolicy::isolated(item.flags, normalOrPass, item.opacity);
        const size_t width = static_cast<size_t>(bounds.valid ? bounds.rect.width() : 0);
        const size_t height = static_cast<size_t>(bounds.valid ? bounds.rect.height() : 0);
        const size_t bytes = width * height * 4u * 2u;
        const bool fits = bounds.valid && groupBytesInUse_ + bytes <= kGroupBufferBudgetBytes;
        ++index;   // первый элемент внутри группы

        if (!needsBuffer || !fits) {
            // Плоский проход: группа не меняет накопление, дети рисуются в текущий буфер.
            // Используется для обычных папок (Normal, opacity 1) и как страховка бюджета.
            ++stats_.flatGroups;
            const size_t masksBefore = masks.size();
            if (!compositeRange(index, acc, depth, masks, error)) return false;
            if (index < count) ++index;   // EndGroup
            if (masks.size() > masksBefore) masks.resize(masksBefore);   // маска не утекает наружу
            continue;
        }

        if (!ensureGroupSurface(depth, bounds.rect.width(), bounds.rect.height(), error)) return false;
        GroupSurface& surface = groupSurfaces_[depth];
        const float clear[4] = {0.0f, 0.0f, 0.0f, 0.0f};
        context_->ClearRenderTargetView(surface.rtv[0].Get(), clear);
        context_->ClearRenderTargetView(surface.rtv[1].Get(), clear);

        groupBytesInUse_ += bytes;
        ++stats_.groupBuffers;
        Accumulator inner;
        inner.texture = surface.texture[0].Get();
        inner.rtv = surface.rtv[0].Get();
        inner.srv = surface.srv[0].Get();
        inner.scratch = surface.texture[1].Get();
        inner.scratchSrv = surface.srv[1].Get();
        inner.rect = bounds.rect;
        const bool drawn = compositeRange(index, inner, depth + 1, masks, error);
        groupBytesInUse_ -= bytes;
        if (!drawn) return false;
        if (index < count) ++index;   // EndGroup

        // Результат группы — накопительный буфер (scratch остаётся копией).
        ID3D11ShaderResourceView* result = surface.srv[0].Get();

        if (!vt::core::maskpolicy::composites(item.flags)) {
            // Группа-маска: на родителя не накладывается, ждёт группу под маской.
            // Буфер переезжает в ожидание, чтобы следующая группа не перезаписала его.
            PendingMask pending;
            pending.srv = result;
            pending.rect[0] = static_cast<float>(bounds.rect.x0);
            pending.rect[1] = static_cast<float>(bounds.rect.y0);
            pending.rect[2] = static_cast<float>(bounds.rect.width());
            pending.rect[3] = static_cast<float>(bounds.rect.height());
            pending.valid = true;
            pending.surface = std::move(groupSurfaces_[depth]);
            groupSurfaces_[depth] = GroupSurface{};
            masks.push_back(std::move(pending));
            continue;
        }

        CompositeDraw draw;
        draw.texture = result;
        draw.quad[0] = static_cast<float>(bounds.rect.x0);
        draw.quad[1] = static_cast<float>(bounds.rect.y0);
        draw.quad[2] = static_cast<float>(bounds.rect.width());
        draw.quad[3] = static_cast<float>(bounds.rect.height());
        draw.texSize[0] = static_cast<float>(surface.width);
        draw.texSize[1] = static_cast<float>(surface.height);
        draw.opacity = item.opacity;
        draw.blend = item.blend;
        // Группа под маской: покрытие маски умножает альфу группы (инверсия — 1 - a).
        const bool consumesMask = (item.flags & vt::core::maskpolicy::kMasked) != 0 && !masks.empty();
        if (consumesMask) {
            const PendingMask& mask = masks.back();
            draw.clip = mask.srv.Get();
            for (int i = 0; i < 4; ++i) draw.clipRect[i] = mask.rect[i];
            draw.clipOpacity = 1.0f;
            draw.clipInvert = vt::core::maskpolicy::inverted(item.flags);
        }
        if (!drawComposite(acc, draw, error)) return false;
        ++stats_.compositedLayers;
        if (consumesMask) masks.pop_back();   // маска израсходована
    }
    return true;
}

/**
 * Перестраивает накладку кальки в её собственной текстуре.
 *
 * Калька накладывается финальным проходом строго под композит слоёв, поэтому её обновление
 * не требует пересборки слоёв: достаточно перерисовать onionCanvas_ и финальный проход.
 * Раньше uploadOnion()/setOnionSlot() вызывали markFrame(), и каждый новый кадр кальки
 * пересобирал весь холст (в журнале `регион=786432(полностью)` и 0.3–6.3 кадра/с).
 *
 * @param rebuilt true, если накладка действительно перерисована в этом вызове
 */
bool RendererD3D11::rebuildOnionOverlay(std::string& error, bool& rebuilt) {
    rebuilt = false;
    ID3D11Buffer* cbs[1];
    bool anyOnionSlot = false;
    for (const auto& slot : onion_) {
        if (slot.ready && slot.params.active && slot.params.alpha > 0.0f) {
            anyOnionSlot = true;
            break;
        }
    }
    if (!onionCanvasDirty_) return true;
    // Накладку перерисовываем только когда реально есть активные слоты: при выключенной
    // кальке счётчик `калька-обновл=` не растёт (и текстура кальки не создаётся).
    if (anyOnionSlot) ++stats_.onionOverlayUpdates;
    {
        stats_.onionLayers = 0;
        if (anyOnionSlot) {
            if (!ensureOnionCanvas(error)) return false;
            const float clearOnion[4] = {0.0f, 0.0f, 0.0f, 0.0f};
            context_->ClearRenderTargetView(onionCanvasRtv_.Get(), clearOnion);
        }
        onionCanvasHasContent_ = false;
        if (anyOnionSlot) {
            for (int slot = 0; slot < vt::core::kMaxOnionSlots; ++slot) {
                const OnionRes& onion = onion_[slot];
                if (!onion.ready || !onion.params.active || onion.params.alpha <= 0.0f) continue;

                const float scaleX = static_cast<float>(canvasWidth_) / static_cast<float>(onion.width);
                const float scaleY = static_cast<float>(canvasHeight_) / static_cast<float>(onion.height);
                const float left = std::max(0.0f, std::floor(onion.content[0] * scaleX));
                const float top = std::max(0.0f, std::floor(onion.content[1] * scaleY));
                const float right = std::min(static_cast<float>(canvasWidth_), std::ceil(onion.content[2] * scaleX));
                const float bottom = std::min(static_cast<float>(canvasHeight_), std::ceil(onion.content[3] * scaleY));
                if (!(right > left) || !(bottom > top)) continue;

                D3D11_VIEWPORT onionViewport{};
                onionViewport.TopLeftX = left;
                onionViewport.TopLeftY = top;
                onionViewport.Width = right - left;
                onionViewport.Height = bottom - top;
                onionViewport.MaxDepth = 1.0f;
                ID3D11RenderTargetView* rtvs[1] = {onionCanvasRtv_.Get()};
                context_->OMSetRenderTargets(1, rtvs, nullptr);
                context_->RSSetViewports(1, &onionViewport);
                context_->OMSetBlendState(alphaBlend_.Get(), nullptr, 0xFFFFFFFF);

                OnionCB cb{};
                cb.tint[0] = onion.params.tint[0];
                cb.tint[1] = onion.params.tint[1];
                cb.tint[2] = onion.params.tint[2];
                cb.tint[3] = onion.params.alpha;
                cb.rect[0] = left;
                cb.rect[1] = top;
                cb.rect[2] = right - left;
                cb.rect[3] = bottom - top;
                cb.canvasSize[0] = static_cast<float>(canvasWidth_);
                cb.canvasSize[1] = static_cast<float>(canvasHeight_);
                D3D11_MAPPED_SUBRESOURCE mapped{};
                if (FAILED(context_->Map(presentCb_.Get(), 0, D3D11_MAP_WRITE_DISCARD, 0, &mapped))) {
                    error = "калька: не удалось обновить константы";
                    return false;
                }
                std::memcpy(mapped.pData, &cb, sizeof(cb));
                context_->Unmap(presentCb_.Get(), 0);
                ID3D11ShaderResourceView* srvs[1] = {onion.srv.Get()};
                context_->PSSetShaderResources(0, 1, srvs);
                cbs[0] = presentCb_.Get();
                context_->PSSetConstantBuffers(0, 1, cbs);
                context_->PSSetShader(onionPs_.Get(), nullptr, 0);
                context_->Draw(3, 0);
                ++stats_.onionLayers;
                onionCanvasHasContent_ = true;
            }
        }
        onionCanvasDirty_ = false;
        ++stats_.onionComposites;
    }
    rebuilt = true;
    return true;
}
vt::core::Rect RendererD3D11::sceneDirtyRegion() {
    vt::core::Rect region{};
    for (const SceneItem& item : scene_) {
        if (item.op != vt::core::SceneOp::Layer) continue;
        if (!dirty_.layerDirtySinceFrame(item.layerId)) continue;
        LayerRes* layer = nullptr;
        if (!layerFor(item.layerId, &layer) || layer == nullptr) continue;
        // Только правки текущего кадра: layerRect() помнит и прошлые кадры (upload слоя целиком),
        // из-за чего область раздувалась до всего холста.
        const vt::core::Rect local = dirty_.layerRectSinceFrame(item.layerId);
        if (local.empty()) continue;
        // Слой растягивается на элемент сцены: масштаб считается от размера текстуры.
        const float sx = item.width > 0.0f && layer->width > 0
                             ? item.width / static_cast<float>(layer->width)
                             : 1.0f;
        const float sy = item.height > 0.0f && layer->height > 0
                             ? item.height / static_cast<float>(layer->height)
                             : 1.0f;
        const vt::core::Rect mapped{static_cast<int>(std::floor(item.x + local.x0 * sx)),
                                    static_cast<int>(std::floor(item.y + local.y0 * sy)),
                                    static_cast<int>(std::ceil(item.x + local.x1 * sx)),
                                    static_cast<int>(std::ceil(item.y + local.y1 * sy))};
        region = vt::core::unite(region, mapped);
    }
    return region;
}

bool RendererD3D11::render(bool force, std::string& error) {
    return render(force, pixels_, error);
}

bool RendererD3D11::render(bool force, std::vector<uint8_t>& frame, std::string& error) {
    if (!device_ || !context_) {
        error = "рендерер не инициализирован";
        return false;
    }
    if (viewportWidth_ <= 0 || viewportHeight_ <= 0) return false;
    if (!force && !dirty_.frameDirty() && !dirty_.presentDirty()) return false;   // кадр не изменился

    if (!ensureFrameTarget(error)) return false;

    // Композит холста не зависит от камеры и фона. Если с прошлого кадра менялись только они
    // (панорамирование, зум колесом, поворот, смена фона), слои не пересобираются: готовый
    // композит просто выводится заново одним полноэкранным проходом. Раньше любое движение
    // камеры шло через markFrame() и пересобирало 79 слоёв — на 4800x7000 это ~2 кадра/с.
    // Общее состояние для композита и для финального прохода: в кадре «только вывод» слои не
    // рисуются, но финальный шейдер всё равно сэмплит композит — без сэмплера он читал бы нули.
    ID3D11Buffer* cbs[1];
    {
        ID3D11SamplerState* samplers[1] = {sampler_.Get()};
        context_->PSSetSamplers(0, 1, samplers);
        context_->IASetInputLayout(nullptr);
        context_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        context_->VSSetShader(quadVs_.Get(), nullptr, 0);
    }

    const bool presentOnly = !force && canvasValid_ && compositeReady_ && dirty_.presentOnlyDirty();
    stats_.lastPresentOnly = presentOnly;
    if (presentOnly) {
        ++stats_.presentOnlyFrames;
        stats_.compositedLayers = 0;
        stats_.skippedLayers = 0;
        stats_.onionLayers = 0;
        stats_.groupBuffers = 0;
        stats_.flatGroups = 0;
        stats_.lastRegionArea = 0;
        stats_.lastRedrawPartial = false;
        // Калька живёт в собственной текстуре: новый соседний кадр/тинт меняет только
        // накладку, слои пересобирать не нужно. Раньше uploadOnion()/setOnionSlot() звали
        // markFrame(), и каждое обновление кальки пересобирало весь холст
        // (`регион=786432(полностью)`, 0.3–6.3 кадра/с).
        bool onionRebuilt = false;
        if (!rebuildOnionOverlay(error, onionRebuilt)) return false;
        if (onionRebuilt) ++stats_.onionOverlayFrames;
    } else {
        if (canvasWidth_ <= 0 || canvasHeight_ <= 0) {
            error = "render: холст не задан (setCanvas)";
            return false;
        }
        if (!ensureCanvasTargets(error)) return false;

        // 1. Область пересборки. Аккумуляторы холста — это и есть кэш: они держат композит
        // прошлого кадра, поэтому при мазке пересобирается только прямоугольник изменённого
        // слоя, а слои ниже/выше переиспользуются как есть вне этой области. Полная
        // пересборка — только когда изменилась структура сцены (setScene: порядок, видимость,
        // прозрачность, режимы, клиппинг, группы), калька, размер холста или контекст
        // устройства. Камера и фон сюда больше не входят: для них есть ветка presentOnly.
        const bool structural = force || !canvasValid_ || dirty_.frameFull();
        vt::core::Rect region;
        if (structural || !context1_) {
            region = vt::core::fullCanvas(canvasWidth_, canvasHeight_);
        } else {
            region = vt::core::clipToCanvas(sceneDirtyRegion(), canvasWidth_, canvasHeight_);
        }
        if (region.empty()) {
            // Изменения не попали на холст: кадр вьюпорта не меняется.
            dirty_.clearFrame();
            return false;
        }

        const float clear[4] = {0.0f, 0.0f, 0.0f, 0.0f};
        const bool wholeCanvas =
            region.x0 <= 0 && region.y0 <= 0 && region.x1 >= canvasWidth_ && region.y1 >= canvasHeight_;
        if (wholeCanvas) {
            context_->ClearRenderTargetView(canvasARtv_.Get(), clear);
            context_->ClearRenderTargetView(canvasBRtv_.Get(), clear);
            ++stats_.fullRedraws;
            // Причина видна в статистике кадра (`полных-причин=...`): локальный мазок
            // обязан попадать в ветку «по области», а не сюда.
            //
            // Порядок проверок — «сначала объективные причины». Раньше `force` стоял первым,
            // и ресайз окна (он сбрасывает frameValid_, поэтому хост зовёт render(true))
            // целиком уезжал в `force:` — по журналу казалось, что принудительных полных
            // перерисовок «развелось» много, хотя это был тот же самый кадр после смены
            // back buffer'а. Теперь `force` — это только те случаи, где не нашлось ни новой
            // канвы, ни отметки кадра: то есть действительно «попросили перерисовать без причины».
            if (!canvasValid_) {
                ++stats_.fullRedrawNewCanvas;
            } else if (dirty_.frameFull()) {
                ++stats_.fullRedrawFrame;
            } else if (force) {
                ++stats_.fullRedrawForced;
            } else {
                ++stats_.fullRedrawRegion;
            }
        } else {
            const D3D11_RECT clearRect{region.x0, region.y0, region.x1, region.y1};
            context1_->ClearView(canvasARtv_.Get(), clear, &clearRect, 1);
            context1_->ClearView(canvasBRtv_.Get(), clear, &clearRect, 1);
            ++stats_.partialRedraws;
        }
        canvasValid_ = true;
        stats_.lastRedrawPartial = !wholeCanvas;
        stats_.lastRegionArea = region.width() * region.height();
        compositeClip_ = region;
        compositeClipActive_ = !wholeCanvas;

        // Сэмплеры, layout, топология и вершинный шейдер выставлены до ветки presentOnly.

        // 2. Калька: до пяти кадров до и после, каждый рисуется только по своему
        // прямоугольнику контента — полноэкранных проходов на слот нет.
        // Калька пишется в собственную текстуру (onionCanvas_) и накладывается финальным
        // проходом строго ПОД композит слоёв: так её альфа не зависит от того, сколько раз
        // пересобиралась область, и она масштабируется вместе с холстом.
        // Калька-ссылки неизменяемы, пока рисуется текущий кадр: смешанная накладка
        // кэшируется и пересобирается только когда меняется слот/картинка/холст (иначе
        // каждый оттиск чистил текстуру во весь холст и играл до десяти проходов —
        // ~134 МиБ на 4800x7000).
        {
            bool onionRebuilt = false;
            if (!rebuildOnionOverlay(error, onionRebuilt)) return false;
            // Полная пересборка холста при активной кальке — то, чего быть не должно во
            // время локального мазка: видно по счётчику `калька-полных=`.
            if (wholeCanvas && hasActiveOnion()) ++stats_.onionFullRepaints;
        }
        compositeClipActive_ = !wholeCanvas;
        compositeClip_ = region;

        // 3. Слои и группы снизу вверх с пинг-понгом накопителя.
        stats_.compositedLayers = 0;
        stats_.skippedLayers = 0;
        stats_.groupBuffers = 0;
        stats_.flatGroups = 0;
        groupBytesInUse_ = 0;

        // Границы групп считает портируемое ядро: bbox = объединение прямоугольников
        // потомков, обрезанное холстом. Один проход по сцене, без обхода холста.
        {
            std::vector<vt::core::SceneOp> ops;
            std::vector<vt::core::Rect> rects;
            ops.reserve(scene_.size());
            rects.reserve(scene_.size());
            for (const SceneItem& item : scene_) {
                ops.push_back(item.op);
                vt::core::Rect rect{};
                if (item.op == vt::core::SceneOp::Layer && item.width > 0.0f && item.height > 0.0f) {
                    const vt::core::Rect raw{static_cast<int>(std::floor(item.x)), static_cast<int>(std::floor(item.y)),
                                             static_cast<int>(std::ceil(item.x + item.width)),
                                             static_cast<int>(std::ceil(item.y + item.height))};
                    rect = vt::core::clipToCanvas(raw, canvasWidth_, canvasHeight_);
                }
                rects.push_back(rect);
            }
            groupBounds_ = vt::core::groupBounds(ops, rects, canvasWidth_, canvasHeight_);
        }

        // Накопитель холста: полная картинка в A, B — scratch-копия для чтения базы.
        Accumulator acc;
        acc.texture = canvasA_.Get();
        acc.rtv = canvasARtv_.Get();
        acc.srv = canvasASrv_.Get();
        acc.scratch = canvasB_.Get();
        acc.scratchSrv = canvasBSrv_.Get();
        acc.rect = vt::core::fullCanvas(canvasWidth_, canvasHeight_);

        std::vector<PendingMask> masks;
        size_t sceneIndex = 0;
        while (sceneIndex < scene_.size()) {
            const size_t before = sceneIndex;
            if (!compositeRange(sceneIndex, acc, 0, masks, error)) return false;
            // Защита от зависания на несбалансированном потоке (лишний EndGroup).
            if (sceneIndex == before) ++sceneIndex;
        }

        compositeClipActive_ = false;
        compositeClip_ = vt::core::fullCanvas(canvasWidth_, canvasHeight_);
        // Композит готов и не зависит от камеры: следующие кадры панорамирования/зума/поворота
        // смогут обойтись без пересборки слоёв.
        compositeReady_ = true;
    }

    // 4. Финальный проход: холст с камерой поверх фона -> кадр вьюпорта.
    ID3D11RenderTargetView* frameRtv[1] = {frameRtv_.Get()};
    context_->OMSetRenderTargets(1, frameRtv, nullptr);
    D3D11_VIEWPORT viewport{};
    viewport.Width = static_cast<float>(viewportWidth_);
    viewport.Height = static_cast<float>(viewportHeight_);
    viewport.MaxDepth = 1.0f;
    context_->RSSetViewports(1, &viewport);
    context_->ClearRenderTargetView(frameRtv_.Get(), kOutsideColor);
    context_->OMSetBlendState(opaqueBlend_.Get(), nullptr, 0xFFFFFFFF);

    const vt::core::CanvasRect rect =
        vt::core::canvasOnScreen(camera_, canvasWidth_, canvasHeight_, viewportWidth_, viewportHeight_);

    PresentCB present{};
    present.canvasRect[0] = rect.x;
    present.canvasRect[1] = rect.y;
    present.canvasRect[2] = rect.width;
    present.canvasRect[3] = rect.height;
    present.viewport[0] = static_cast<float>(viewportWidth_);
    present.viewport[1] = static_cast<float>(viewportHeight_);
    present.background[0] = background_[0];
    present.background[1] = background_[1];
    present.background[2] = background_[2];
    present.background[3] = background_[3];
    std::memcpy(present.outside, kOutsideColor, sizeof(present.outside));
    present.camera[0] = camera_.rotationDeg * 0.017453292519943295f;
    present.camera[1] = camera_.flipX ? 1.0f : 0.0f;
    present.camera[2] = camera_.flipY ? 1.0f : 0.0f;
    present.camera[3] = onionCanvasHasContent_ ? 1.0f : 0.0f;

    D3D11_MAPPED_SUBRESOURCE mapped{};
    if (FAILED(context_->Map(presentCb_.Get(), 0, D3D11_MAP_WRITE_DISCARD, 0, &mapped))) {
        error = "финальный проход: не удалось обновить константы";
        return false;
    }
    std::memcpy(mapped.pData, &present, sizeof(present));
    context_->Unmap(presentCb_.Get(), 0);

    // Композит холста всегда лежит в canvasA_: на уровне холста аккумулятор не меняется
    // (пинг-понг только внутри групп), поэтому и финальный проход, и кадр «только вывод»
    // читают одну и ту же текстуру.
    ID3D11ShaderResourceView* canvasSrv[1] = {canvasASrv_.Get()};
    context_->PSSetShaderResources(0, 1, canvasSrv);
    ID3D11ShaderResourceView* onionSrv[1] = {
        onionCanvasSrv_.Get() != nullptr ? onionCanvasSrv_.Get() : canvasASrv_.Get()};
    context_->PSSetShaderResources(1, 1, onionSrv);
    cbs[0] = presentCb_.Get();
    context_->PSSetConstantBuffers(0, 1, cbs);
    context_->PSSetShader(presentPs_.Get(), nullptr, 0);
    context_->Draw(3, 0);

    // Снимаем привязки, чтобы текстуры можно было читать/обновлять дальше.
    ID3D11ShaderResourceView* noneSrv[4] = {nullptr, nullptr, nullptr, nullptr};
    context_->PSSetShaderResources(0, 4, noneSrv);   // включает t0..t3 (в т.ч. кальку)
    ID3D11RenderTargetView* noneRtv[1] = {nullptr};
    context_->OMSetRenderTargets(1, noneRtv, nullptr);

    // Кадр посчитан. В режиме окна пиксели в CPU не читаются: их отдаёт presentFrame.
    if (readbackEnabled_ && !readback(frame, error)) return false;
    dirty_.clearFrame();
    ++stats_.redraws;
    return true;
}

bool RendererD3D11::renderDiagnostic(float angleSeconds, std::vector<uint8_t>& frame, std::string& error) {
    if (!device_ || !context_) {
        error = "рендерер не инициализирован";
        return false;
    }
    if (viewportWidth_ <= 0 || viewportHeight_ <= 0) return false;
    if (!ensureFrameTarget(error)) return false;

    ID3D11RenderTargetView* rtvs[1] = {frameRtv_.Get()};
    context_->OMSetRenderTargets(1, rtvs, nullptr);
    D3D11_VIEWPORT viewport{};
    viewport.Width = static_cast<float>(viewportWidth_);
    viewport.Height = static_cast<float>(viewportHeight_);
    viewport.MaxDepth = 1.0f;
    context_->RSSetViewports(1, &viewport);
    context_->ClearRenderTargetView(frameRtv_.Get(), kOutsideColor);
    context_->OMSetBlendState(opaqueBlend_.Get(), nullptr, 0xFFFFFFFF);

    PresentCB cb{};
    cb.canvasRect[0] = angleSeconds;
    cb.viewport[0] = static_cast<float>(viewportWidth_);
    cb.viewport[1] = static_cast<float>(viewportHeight_);
    cb.background[0] = background_[0];
    cb.background[1] = background_[1];
    cb.background[2] = background_[2];
    cb.background[3] = background_[3];
    std::memcpy(cb.outside, kOutsideColor, sizeof(cb.outside));

    D3D11_MAPPED_SUBRESOURCE mapped{};
    if (FAILED(context_->Map(presentCb_.Get(), 0, D3D11_MAP_WRITE_DISCARD, 0, &mapped))) {
        error = "диагностический кадр: не удалось обновить константы";
        return false;
    }
    std::memcpy(mapped.pData, &cb, sizeof(cb));
    context_->Unmap(presentCb_.Get(), 0);

    ID3D11SamplerState* samplers[1] = {sampler_.Get()};
    context_->PSSetSamplers(0, 1, samplers);
    ID3D11Buffer* cbs[1] = {presentCb_.Get()};
    context_->PSSetConstantBuffers(0, 1, cbs);
    context_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
    context_->VSSetShader(quadVs_.Get(), nullptr, 0);
    context_->PSSetShader(trianglePs_.Get(), nullptr, 0);
    context_->Draw(3, 0);

    ID3D11RenderTargetView* noneRtv[1] = {nullptr};
    context_->OMSetRenderTargets(1, noneRtv, nullptr);

    if (!readback(frame, error)) return false;
    dirty_.clearFrame();
    ++stats_.redraws;
    return true;
}

bool RendererD3D11::attachSwapChain(void* hwnd, std::string& error) {
    if (!device_ || !context_) {
        error = "рендерер не инициализирован";
        return false;
    }
    if (swapChain_) return true;
    if (!createSwapChainForWindow(hwnd, error)) return false;
    swapHwnd_ = hwnd;
    backWidth_ = viewportWidth_;
    backHeight_ = viewportHeight_;
    // Пиксели в CPU до первого явного запроса не нужны.
    readbackEnabled_ = false;
    dirty_.markFrame();
    return true;
}

bool RendererD3D11::createSwapChainForWindow(void* hwnd, std::string& error) {
    if (!device_ || !context_) {
        error = "рендерер не инициализирован";
        return false;
    }
    if (hwnd == nullptr || !IsWindow(static_cast<HWND>(hwnd))) {
        error = "swap chain: некорректный HWND";
        return false;
    }
    ComPtr<IDXGIDevice> dxgiDevice;
    HRESULT hr = device_.As(&dxgiDevice);
    if (FAILED(hr)) {
        error = "swap chain: IDXGIDevice " + hresultText(hr);
        return false;
    }
    ComPtr<IDXGIAdapter> adapter;
    hr = dxgiDevice->GetAdapter(&adapter);
    if (FAILED(hr)) {
        error = "swap chain: GetAdapter " + hresultText(hr);
        return false;
    }
    ComPtr<IDXGIFactory2> factory;
    hr = adapter->GetParent(IID_PPV_ARGS(&factory));
    if (FAILED(hr)) {
        error = "swap chain: IDXGIFactory2 " + hresultText(hr);
        return false;
    }

    DXGI_SWAP_CHAIN_DESC1 desc{};
    desc.Width = static_cast<UINT>(std::max(1, viewportWidth_));
    desc.Height = static_cast<UINT>(std::max(1, viewportHeight_));
    // Формат совпадает с текстурой кадра (R8G8B8A8_UNORM), поэтому презентация — это
    // CopyResource без конвертации и без чтения пикселей в CPU.
    desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    desc.Stereo = FALSE;
    desc.SampleDesc.Count = 1;
    desc.SampleDesc.Quality = 0;
    desc.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
    desc.BufferCount = 2;
    desc.Scaling = DXGI_SCALING_STRETCH;
    desc.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;
    desc.AlphaMode = DXGI_ALPHA_MODE_IGNORE;
    // Флаги не запрашиваем (в частности, DXGI_SWAP_CHAIN_FLAG_ALLOW_TEARING).
    //
    // Почему: в раунде 23 для «неблокирующего» кадра был включён ALLOW_TEARING, и это дало
    // постоянный `Present` → HRESULT 0x887A0001 (DXGI_ERROR_INVALID_CALL). Причина не в
    // самом флаге, а в том, что каждый `ResizeBuffers(..., 0)` ОЧИЩАЕТ флаги swap chain —
    // после первого же ресайза окна (в том числе при захвате/записи окна, где размер
    // клиентской области меняется) кадр уходил в `Present(0, ALLOW_TEARING)` по цепочке
    // БЕЗ этого флага, что DXGI считает недопустимым вызовом. Дальше Kotlin отключал
    // прямой вывод, включался readback, и FPS падал до 2–7 кадр/с.
    //
    // Неблокирующий кадр достигается без tearing: `Present(0, 0)` на FLIP-модели с
    // `SetMaximumFrameLatency(1)` не ждёт vblank и не требует никаких флагов.
    desc.Flags = 0;
    // Если когда-нибудь снова понадобится ALLOW_TEARING: тот же флаг обязан передаваться
    // и в каждый ResizeBuffers, иначе Present с этим флагом станет невалидным.
    swapChainFlags_ = 0;

    hr = factory->CreateSwapChainForHwnd(device_.Get(), static_cast<HWND>(hwnd), &desc, nullptr, nullptr, &swapChain_);
    if (FAILED(hr)) {
        error = "swap chain: CreateSwapChainForHwnd " + hresultText(hr);
        swapChain_.Reset();
        return false;
    }
    lastPresentNs_ = 0;
    // Alt+Enter не должен переводить студийное окно в полноэкранный режим.
    factory->MakeWindowAssociation(static_cast<HWND>(hwnd), DXGI_MWA_NO_ALT_ENTER);
    // Минимальная очередь кадров: подписчик не должен копить лаг за курсором.
    ComPtr<IDXGISwapChain2> chain2;
    if (SUCCEEDED(swapChain_.As(&chain2))) chain2->SetMaximumFrameLatency(1);
    swapHwnd_ = hwnd;
    return true;
}

void RendererD3D11::releaseBackBufferRefs() {
    if (!context_) return;
    // Снимаем render target / depth / SRV биндинги: ResizeBuffers требует, чтобы
    // back buffer нигде не был привязан, иначе возвращает E_ACCESSDENIED.
    ID3D11RenderTargetView* noRtv[1] = {nullptr};
    context_->OMSetRenderTargets(1, noRtv, nullptr);
    ID3D11ShaderResourceView* noSrv[16] = {nullptr};
    context_->PSSetShaderResources(0, 16, noSrv);
    context_->Flush();
}

void RendererD3D11::detachSwapChain() {
    if (swapChain_ && context_) context_->ClearState();
    swapChain_.Reset();
    swapHwnd_ = nullptr;
    backWidth_ = 0;
    backHeight_ = 0;
    readbackEnabled_ = true;
}

bool RendererD3D11::drawCursorRing(ID3D11RenderTargetView* target, std::string& error) {
    if (!target || !ringPs_) return true;
    const float radius = std::max(ring_.radius, 1.0f);
    // Кольцо рисуется с инверсией цвета: испорченный радиус (NaN или размер с ошибкой
    // масштаба) иначе инвертировал бы весь холст — на экране появлялся сплошной
    // «жёлтый» кадр вместо рисунка. Ограничение сверху — защита от такого кадра.
    if (!std::isfinite(radius) || radius > 8192.0f || !std::isfinite(ring_.x) ||
        !std::isfinite(ring_.y) || !std::isfinite(ring_.width)) {
        return true;
    }
    const int pad = static_cast<int>(ring_.width) + 2;
    const int x0 = std::max(0, static_cast<int>(ring_.x - radius) - pad);
    const int y0 = std::max(0, static_cast<int>(ring_.y - radius) - pad);
    const int x1 = std::min(backWidth_, static_cast<int>(ring_.x + radius) + pad);
    const int y1 = std::min(backHeight_, static_cast<int>(ring_.y + radius) + pad);
    if (x1 <= x0 || y1 <= y0) return true;

    D3D11_VIEWPORT viewport{};
    viewport.TopLeftX = static_cast<float>(x0);
    viewport.TopLeftY = static_cast<float>(y0);
    viewport.Width = static_cast<float>(x1 - x0);
    viewport.Height = static_cast<float>(y1 - y0);
    viewport.MinDepth = 0.0f;
    viewport.MaxDepth = 1.0f;

    DabCB cb{};
    cb.center[0] = ring_.x;
    cb.center[1] = ring_.y;
    cb.center[2] = radius;
    cb.center[3] = std::max(ring_.width, 1.0f);
    cb.rect[0] = static_cast<float>(x0);
    cb.rect[1] = static_cast<float>(y0);
    cb.rect[2] = static_cast<float>(x1 - x0);
    cb.rect[3] = static_cast<float>(y1 - y0);
    // Кольцо светлое с тёмной подложкой читается и на белой бумаге, и на тёмном фоне.
    cb.color[0] = 0.98f;
    cb.color[1] = 0.98f;
    cb.color[2] = 0.98f;
    cb.color[3] = 0.9f;

    D3D11_MAPPED_SUBRESOURCE mapped{};
    if (FAILED(context_->Map(dabCb_.Get(), 0, D3D11_MAP_WRITE_DISCARD, 0, &mapped))) {
        error = "кольцо курсора: не удалось обновить константы";
        return false;
    }
    std::memcpy(mapped.pData, &cb, sizeof(cb));
    context_->Unmap(dabCb_.Get(), 0);

    ID3D11RenderTargetView* rtvs[1] = {target};
    context_->OMSetRenderTargets(1, rtvs, nullptr);
    context_->RSSetViewports(1, &viewport);
    context_->IASetInputLayout(nullptr);
    context_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
    context_->VSSetShader(quadVs_.Get(), nullptr, 0);
    ID3D11Buffer* cbs[1] = {dabCb_.Get()};
    context_->PSSetConstantBuffers(0, 1, cbs);
    ID3D11ShaderResourceView* noSrv[1] = {nullptr};
    context_->PSSetShaderResources(0, 1, noSrv);
    context_->PSSetShader(ringPs_.Get(), nullptr, 0);
    context_->OMSetBlendState(ringInvertBlend_.Get(), nullptr, 0xFFFFFFFF);
    context_->Draw(3, 0);
    ID3D11RenderTargetView* none[1] = {nullptr};
    context_->OMSetRenderTargets(1, none, nullptr);
    return true;
}

bool RendererD3D11::setEditOverlay(const uint8_t* bgra, int width, int height, std::string& error) {
    editVisible_ = false;
    if (!bgra) return true;
    if (!editSrv_ || width != editWidth_ || height != editHeight_) {
        D3D11_TEXTURE2D_DESC desc{};
        desc.Width = static_cast<UINT>(width);
        desc.Height = static_cast<UINT>(height);
        desc.Format = DXGI_FORMAT_B8G8R8A8_UNORM;
        desc.ArraySize = desc.MipLevels = desc.SampleDesc.Count = 1;
        desc.BindFlags = D3D11_BIND_SHADER_RESOURCE;
        desc.Usage = D3D11_USAGE_DYNAMIC;
        desc.CPUAccessFlags = D3D11_CPU_ACCESS_WRITE;
        editSrv_.Reset();
        editTexture_.Reset();
        HRESULT hr = device_->CreateTexture2D(&desc, nullptr, &editTexture_);
        if (SUCCEEDED(hr)) hr = device_->CreateShaderResourceView(editTexture_.Get(), nullptr, &editSrv_);
        if (FAILED(hr)) {
            error = "Edit overlay texture: " + hresultText(hr);
            return false;
        }
        editWidth_ = width;
        editHeight_ = height;
    }
    D3D11_MAPPED_SUBRESOURCE mapped{};
    const HRESULT hr = context_->Map(editTexture_.Get(), 0, D3D11_MAP_WRITE_DISCARD, 0, &mapped);
    if (FAILED(hr)) {
        error = "Edit overlay upload: " + hresultText(hr);
        return false;
    }
    const size_t stride = static_cast<size_t>(width) * 4;
    for (int y = 0; y < height; ++y) {
        const auto row = static_cast<size_t>(y);
        std::memcpy(static_cast<uint8_t*>(mapped.pData) + row * mapped.RowPitch, bgra + row * stride, stride);
    }
    context_->Unmap(editTexture_.Get(), 0);
    editVisible_ = true;
    return true;
}

void RendererD3D11::drawEditOverlay(ID3D11RenderTargetView* target) {
    if (!editVisible_) return;
    D3D11_VIEWPORT viewport{};
    viewport.Width = static_cast<float>(viewportWidth_);
    viewport.Height = static_cast<float>(viewportHeight_);
    viewport.MaxDepth = 1.0f;
    context_->RSSetViewports(1, &viewport);
    context_->OMSetRenderTargets(1, &target, nullptr);
    context_->OMSetBlendState(alphaBlend_.Get(), nullptr, 0xFFFFFFFF);
    context_->IASetInputLayout(nullptr);
    context_->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
    context_->VSSetShader(quadVs_.Get(), nullptr, 0);
    context_->PSSetShader(editPs_.Get(), nullptr, 0);
    context_->PSSetSamplers(0, 1, sampler_.GetAddressOf());
    context_->PSSetShaderResources(0, 1, editSrv_.GetAddressOf());
    context_->Draw(3, 0);
    ID3D11ShaderResourceView* none = nullptr;
    context_->PSSetShaderResources(0, 1, &none);
    context_->OMSetRenderTargets(0, nullptr, nullptr);
}

bool RendererD3D11::presentFrame(std::string& error) { return presentFrameInternal(error, 0); }

bool RendererD3D11::presentStretchedFrame(std::string& error) {
    if (!swapChain_) return true;   // поверхности нет — презентовать нечего, это не ошибка
    // Кадра ещё нет: back buffer не инициализирован, и Present показал бы мусор.
    // Именно это выглядело как «сплошной жёлтый холст» сразу после запуска проекта.
    if (!frame_ || !frameRtv_ || !frameReady_) return true;
    // Пока окно тянут, размер клиентской области может быть нулевым (окно свернулось внутри
    // системного цикла перетаскивания): Present в этот момент ничего не даёт и только копит ошибки.
    if (swapHwnd_ != nullptr) {
        RECT client{};
        if (::GetClientRect(static_cast<HWND>(swapHwnd_), &client)) {
            if (client.right <= client.left || client.bottom <= client.top) return true;
        }
    }
    // Флип-модель держит два back buffer'а, поэтому «просто Present» без копии кадра
    // показывает содержимое буфера, который обновлялся раньше: на холсте оставались
    // прошлые кадры и старые кольца курсора (рассыпанные кружки). Пока размеры совпадают,
    // копируем текущий кадр и перерисовываем кольцо — но без ResizeBuffers, окно может
    // быть ещё не того размера, и DXGI растягивает картинку сам.
    bool copied = false;
    if (frame_ && frameRtv_ && context_) {
        ComPtr<ID3D11Texture2D> backBuffer;
        if (SUCCEEDED(swapChain_->GetBuffer(0, IID_PPV_ARGS(&backBuffer)))) {
            D3D11_TEXTURE2D_DESC backDesc{};
            backBuffer->GetDesc(&backDesc);
            const bool sameSize = static_cast<int>(backDesc.Width) == viewportWidth_ &&
                                  static_cast<int>(backDesc.Height) == viewportHeight_;
            if (sameSize) {
                ComPtr<ID3D11RenderTargetView> backRtv;
                if (SUCCEEDED(device_->CreateRenderTargetView(backBuffer.Get(), nullptr, &backRtv))) {
                    context_->CopyResource(backBuffer.Get(), frame_.Get());
                    copied = true;
                    backWidth_ = viewportWidth_;
                    backHeight_ = viewportHeight_;
                    drawEditOverlay(backRtv.Get());
                    if (!editVisible_ && ring_.visible) {
                        const bool ringOk = drawCursorRing(backRtv.Get(), error);
                        backRtv.Reset();
                        backBuffer.Reset();
                        if (!ringOk) return false;
                    } else {
                        backRtv.Reset();
                    }
                }
            }
            backBuffer.Reset();
        }
    }
    // Present без копии кадра показывал содержимое back buffer'а, которое мы не заполняли:
    // на экране был «сплошной жёлтый холст» (цвет неинициализированной текстуры на части
    // драйверов). Пропускаем показ совсем — следующий полный кадр придёт со своего размера.
    if (!present::allowsPresent(copied)) return true;
    // 0 в первом аргументе — не ждать vblank: во время drag важно отдать кадр как можно раньше.
    // Флагов Present нет намеренно: `DXGI_PRESENT_ALLOW_TEARING` после ресайза становится
    // невалидным вызовом (см. createSwapChainForWindow).
    const HRESULT hr = swapChain_->Present(present::syncInterval(true),
                                           present::flags());
    lastPresentNs_ = steadyNowNs();
    if (hr == DXGI_ERROR_DEVICE_REMOVED || hr == DXGI_ERROR_DEVICE_RESET) {
        // Префикс D3D11_DEVICE_LOST: — контракт с Kotlin: по нему кадр считается потерей
        // устройства и хост пересоздаётся. Без префикса потеря драйвера выглядела как
        // «IllegalStateException» и приложение замирало до перезапуска.
        error = "D3D11_DEVICE_LOST: Present(stretch): устройство потеряно";
        return false;
    }
    if (hr == DXGI_STATUS_OCCLUDED) return true;   // окно скрыто — кадр не потерян
    if (FAILED(hr)) {
        error = "Present(stretch): " + hresultText(hr);
        return false;
    }
    ++stats_.presents;
    return true;
}

bool RendererD3D11::presentFrameInternal(std::string& error, int depth) {
    if (!device_ || !context_) {
        error = "Present: устройство D3D11 недоступно";
        return false;
    }
    if (!swapChain_) {
        error = "swap chain не подключён";
        return false;
    }
    if (!frame_ || !frameRtv_) {
        error = "present: кадр ещё не нарисован";
        return false;
    }
    ComPtr<ID3D11Texture2D> backBuffer;
    HRESULT hr = swapChain_->GetBuffer(0, IID_PPV_ARGS(&backBuffer));
    if (FAILED(hr)) {
        error = "Present: GetBuffer " + hresultText(hr);
        return false;
    }
    D3D11_TEXTURE2D_DESC backDesc{};
    backBuffer->GetDesc(&backDesc);
    if ((static_cast<int>(backDesc.Width) != viewportWidth_ ||
         static_cast<int>(backDesc.Height) != viewportHeight_) &&
        depth == 0) {
        // Кадр и back buffer разошлись по размеру (так бывает, если предыдущий ресайз
        // не удался): CopyResource был бы невалиден, а картинка — растянутой.
        backBuffer.Reset();
        releaseBackBufferRefs();
        const HRESULT fixed = swapChain_->ResizeBuffers(0, static_cast<UINT>(viewportWidth_),
                                                       static_cast<UINT>(viewportHeight_), DXGI_FORMAT_UNKNOWN,
                                                       swapChainFlags_);
        if (FAILED(fixed)) {
            error = "Present: ResizeBuffers " + hresultText(fixed);
            return false;
        }
        return presentFrameInternal(error, depth + 1);
    }
    backWidth_ = static_cast<int>(backDesc.Width);
    backHeight_ = static_cast<int>(backDesc.Height);

    ComPtr<ID3D11RenderTargetView> backRtv;
    hr = device_->CreateRenderTargetView(backBuffer.Get(), nullptr, &backRtv);
    if (FAILED(hr)) {
        error = "Present: CreateRenderTargetView " + hresultText(hr);
        return false;
    }
    // Кадр уже посчитан в frame_: копия целиком на видеокарте, без чтения в CPU.
    context_->CopyResource(backBuffer.Get(), frame_.Get());
    bool ringDrawn = true;
    drawEditOverlay(backRtv.Get());
    if (!editVisible_ && ring_.visible) ringDrawn = drawCursorRing(backRtv.Get(), error);
    // Flip model требует отпустить back buffer до Present. Ссылки обязаны быть
    // освобождены и в случае ошибки кольца: иначе ResizeBuffers получит E_ACCESSDENIED.
    backRtv.Reset();
    backBuffer.Reset();
    if (!ringDrawn) return false;

    // Во время серии кадров (рисование, кольцо курсора) Present не ждёт vblank:
    // ожидание блокировало единственный рабочий поток — из-за него же копилась очередь
    // ввода, штрих рвался на «точечки», а кольцо курсора отставало от пера.
    // Флаги Present всегда 0: неблокирующий кадр даёт сам syncInterval=0, а
    // DXGI_PRESENT_ALLOW_TEARING делал вызов невалидным после первого ResizeBuffers.
    const long long nowNs = steadyNowNs();
    const bool interactive = present::interactivePresent(
        lastPresentNs_ != 0, nowNs - lastPresentNs_, kInteractivePresentWindowNs);
    const UINT syncInterval = present::syncInterval(interactive);
    HRESULT presented = swapChain_->Present(syncInterval, present::flags());
    if (present::isInvalidCall(static_cast<std::int32_t>(presented)) && syncInterval == 0) {
        // 0x887A0001: повторяем с обычным ожиданием vblank — один раз и с записью в лог,
        // чтобы такой вызов не превращался в бесконечную ошибку и отключение прямого вывода.
        std::fprintf(stderr, "[present] syncInterval=0 отвергнут DXGI (0x887A0001); повтор с vblank\n");
        presented = swapChain_->Present(1, present::flags());
    }
    lastPresentNs_ = steadyNowNs();
    if (presented == DXGI_ERROR_DEVICE_REMOVED || presented == DXGI_ERROR_DEVICE_RESET) {
        // См. выше: только с этим префиксом Kotlin понимает, что нужен recovery устройства.
        error = "D3D11_DEVICE_LOST: Present: устройство потеряно";
        return false;
    }
    if (presented == DXGI_STATUS_OCCLUDED) return true;   // окно скрыто — кадр не потерян
    if (FAILED(presented)) {
        error = "Present: " + hresultText(presented);
        return false;
    }
    ++stats_.presents;
    return true;
}

bool RendererD3D11::readback(std::vector<uint8_t>& out, std::string& error) {
    if (!ensureStaging(error)) return false;
    context_->CopyResource(staging_.Get(), frame_.Get());

    D3D11_MAPPED_SUBRESOURCE mapped{};
    const HRESULT hr = context_->Map(staging_.Get(), 0, D3D11_MAP_READ, 0, &mapped);
    if (FAILED(hr)) {
        error = "readback: Map " + hresultText(hr);
        return false;
    }
    // Буфер переиспользуется между кадрами: аллокаций на кадр нет.
    const size_t rowBytes = static_cast<size_t>(viewportWidth_) * 4;
    const size_t total = rowBytes * static_cast<size_t>(viewportHeight_);
    if (out.size() != total) out.resize(total);
    const uint8_t* source = static_cast<const uint8_t*>(mapped.pData);
    if (static_cast<size_t>(mapped.RowPitch) == rowBytes) {
        std::memcpy(out.data(), source, total);
    } else {
        for (int y = 0; y < viewportHeight_; ++y) {
            std::memcpy(out.data() + static_cast<size_t>(y) * rowBytes,
                        source + static_cast<size_t>(y) * mapped.RowPitch, rowBytes);
        }
    }
    context_->Unmap(staging_.Get(), 0);
    contentHash_ = vt::core::contentHash(out.data(), total);
    ++stats_.readbacks;
    return true;
}

int RendererD3D11::pixelAt(int x, int y) const {
    return vt::core::argbAt(pixels_, viewportWidth_, viewportHeight_, x, y);
}

RendererD3D11::~RendererD3D11() {
    if (context_) {
        context_->ClearState();
        context_->Flush();
    }
    layers_.clear();
    onion_[0] = OnionRes{};
    onion_[1] = OnionRes{};
}

}  // namespace vt::d3d11

#endif  // _WIN32
