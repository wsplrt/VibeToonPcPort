// VibeToon — реализация политики смоука (перенос пигмента без GPU).
// См. render/SmudgePolicy.h: файл портируемый, используется и нативной частью, и тестами.
#include "render/SmudgePolicy.h"

namespace vt::smudge {
namespace {

inline float clamp01(float value) {
    if (!std::isfinite(value)) return 0.0f;
    return std::clamp(value, 0.0f, 1.0f);
}

inline int gridIndex(int ix, int iy) {
    const int x = std::clamp(ix, 0, kGrid - 1);
    const int y = std::clamp(iy, 0, kGrid - 1);
    return y * kGrid + x;
}

inline Pigment premultiplied(float r, float g, float b, float a) {
    const float alpha = clamp01(a);
    return Pigment{r * alpha, g * alpha, b * alpha, alpha};
}

// Straight-цвет из premultiplied: шейдер оттиска сам умножает rgb на альфу.
inline float straight(float channel, float alpha) {
    if (alpha <= 1e-5f) return 0.0f;
    return clamp01(channel / alpha);
}

}  // namespace

Params Params::sanitized() const {
    Params out;
    out.strength = std::isfinite(strength) ? std::clamp(strength, 0.0f, 1.0f) : 0.65f;
    out.lengthPx = std::isfinite(lengthPx) ? std::clamp(lengthPx, 1.0f, 4096.0f) : 36.0f;
    out.spacingPx = std::isfinite(spacingPx) ? std::clamp(spacingPx, 0.0f, 128.0f) : 0.0f;
    out.pressureInfluence =
        std::isfinite(pressureInfluence) ? std::clamp(pressureInfluence, 0.0f, 1.0f) : 0.6f;
    out.pickupWeight = std::isfinite(pickupWeight) ? std::clamp(pickupWeight, 0.0f, 1.0f) : 0.05f;
    out.depletionPerPx = std::isfinite(depletionPerPx) ? std::clamp(depletionPerPx, 0.0f, 0.5f) : 0.008f;
    return out;
}

void PigmentCarrier::reset() {
    for (int i = 0; i < kGrid * kGrid; ++i) grid_[i] = Pigment{};
    load_ = 1.0f;
    travelled_ = 0.0f;
}

void PigmentCarrier::set(const Pigment* grid) {
    if (!grid) {
        reset();
        return;
    }
    float sum = 0.0f;
    for (int i = 0; i < kGrid * kGrid; ++i) {
        grid_[i] = grid[i];
        sum += clamp01(grid[i].a);
    }
    // Заряд пропорционален тому, сколько пигмента реально зачерпнули: пустой холст
    // (alpha = 0) не должен «рисовать» прозрачными оттисками.
    load_ = clamp01(sum / float(kGrid * kGrid));
    travelled_ = 0.0f;
}

void PigmentCarrier::merge(const Pigment* grid, float amount) {
    if (!grid) return;
    const float w = clamp01(amount);
    float sum = 0.0f;
    for (int i = 0; i < kGrid * kGrid; ++i) {
        grid_[i].r += (grid[i].r - grid_[i].r) * w;
        grid_[i].g += (grid[i].g - grid_[i].g) * w;
        grid_[i].b += (grid[i].b - grid_[i].b) * w;
        grid_[i].a += (grid[i].a - grid_[i].a) * w;
        sum += clamp01(grid[i].a);
    }
    // Заряд следует за свежим забором: кисть, начавшая штрих на пустом месте, набирает
    // пигмент, как только въезжает в краску, а уход в чистую область заряд не обнуляет
    // мгновенно — он «разбавляется» ровно настолько, насколько разбавлена сетка.
    const float picked = clamp01(sum / float(kGrid * kGrid));
    load_ = clamp01(load_ + (picked - load_) * w);
}

Pigment PigmentCarrier::at(int ix, int iy) const { return grid_[gridIndex(ix, iy)]; }

Pigment PigmentCarrier::sample(float u, float v) const {
    const float cu = std::isfinite(u) ? std::clamp(u, 0.0f, 1.0f) : 0.5f;
    const float cv = std::isfinite(v) ? std::clamp(v, 0.0f, 1.0f) : 0.5f;
    const float fx = cu * float(kGrid - 1);
    const float fy = cv * float(kGrid - 1);
    const int x0 = std::min(int(fx), kGrid - 1);
    const int y0 = std::min(int(fy), kGrid - 1);
    const int x1 = std::min(x0 + 1, kGrid - 1);
    const int y1 = std::min(y0 + 1, kGrid - 1);
    const float tx = fx - float(x0);
    const float ty = fy - float(y0);
    const Pigment a = at(x0, y0);
    const Pigment b = at(x1, y0);
    const Pigment c = at(x0, y1);
    const Pigment d = at(x1, y1);
    Pigment out;
    out.r = (a.r * (1.0f - tx) + b.r * tx) * (1.0f - ty) + (c.r * (1.0f - tx) + d.r * tx) * ty;
    out.g = (a.g * (1.0f - tx) + b.g * tx) * (1.0f - ty) + (c.g * (1.0f - tx) + d.g * tx) * ty;
    out.b = (a.b * (1.0f - tx) + b.b * tx) * (1.0f - ty) + (c.b * (1.0f - tx) + d.b * tx) * ty;
    out.a = (a.a * (1.0f - tx) + b.a * tx) * (1.0f - ty) + (c.a * (1.0f - tx) + d.a * tx) * ty;
    return out;
}

Pigment PigmentCarrier::mean() const {
    Pigment out;
    float weightSum = 0.0f;
    for (int i = 0; i < kGrid * kGrid; ++i) {
        const float w = clamp01(grid_[i].a);
        out.r += grid_[i].r * w;
        out.g += grid_[i].g * w;
        out.b += grid_[i].b * w;
        out.a += grid_[i].a * w;
        weightSum += w;
    }
    if (weightSum <= 1e-5f) {
        // Носитель пуст: средний цвет не определён, отдаём прозрачный пигмент.
        return Pigment{};
    }
    // Все компоненты — с одним и тем же весом (альфа), поэтому rgb остаётся
    // premultiplied: straight-цвет получается делением на ту же альфу.
    out.r /= weightSum;
    out.g /= weightSum;
    out.b /= weightSum;
    out.a /= weightSum;
    return out;
}

void PigmentCarrier::consume(float amount) {
    if (!std::isfinite(amount) || amount <= 0.0f) return;
    load_ = clamp01(load_ - amount);
}

void PigmentCarrier::advance(float distance) {
    if (!std::isfinite(distance) || distance <= 0.0f) return;
    travelled_ += distance;
}

bool pickUp(const uint8_t* rgba, int width, int height, float cx, float cy, float radius,
            Pigment* outGrid) {
    if (!rgba || !outGrid || width <= 0 || height <= 0) return false;
    if (!std::isfinite(cx) || !std::isfinite(cy) || !std::isfinite(radius) || radius <= 0.0f) return false;
    const float half = std::max(radius, 0.5f);
    for (int iy = 0; iy < kGrid; ++iy) {
        for (int ix = 0; ix < kGrid; ++ix) {
            // Выборки по квадрату кисти (центр клетки), а не по кругу: квадрат даёт
            // ровный градиент и не теряет пигмент на краях оттиска.
            const float fx = (float(ix) + 0.5f) / float(kGrid);
            const float fy = (float(iy) + 0.5f) / float(kGrid);
            const float px = cx + (fx * 2.0f - 1.0f) * half;
            const float py = cy + (fy * 2.0f - 1.0f) * half;
            const int sx = std::clamp(int(std::lround(px)), 0, width - 1);
            const int sy = std::clamp(int(std::lround(py)), 0, height - 1);
            const uint8_t* texel = rgba + (static_cast<size_t>(sy) * static_cast<size_t>(width) +
                                           static_cast<size_t>(sx)) * 4u;
            outGrid[iy * kGrid + ix] = Pigment{
                float(texel[0]) / 255.0f, float(texel[1]) / 255.0f, float(texel[2]) / 255.0f,
                float(texel[3]) / 255.0f};
        }
    }
    return true;
}

float lengthFade(const Params& params, float travelled) {
    const Params p = params.sanitized();
    if (!std::isfinite(travelled)) return 0.0f;
    const float ratio = std::clamp(travelled, 0.0f, 1e9f) / p.lengthPx;
    return clamp01(1.0f - ratio);
}

float dabAlpha(const Params& params, float pressure, float travelled) {
    const Params p = params.sanitized();
    const float shaped = std::isfinite(pressure) ? clamp01(pressure) : 1.0f;
    const float pressureScale = 1.0f - p.pressureInfluence * (1.0f - shaped);
    return clamp01(p.strength * clamp01(pressureScale) * lengthFade(p, travelled));
}

// --- Живой носитель: журнал оттисков штриха -------------------------------------------

void StampLog::clear() {
    start_ = 0;
    count_ = 0;
    dropped_ = 0;
}

bool StampLog::push(const Stamp& stamp) {
    if (!std::isfinite(stamp.alpha) || stamp.alpha <= 1e-4f) return false;
    if (!std::isfinite(stamp.radiusX) || stamp.radiusX <= 0.0f) return false;
    if (!std::isfinite(stamp.x) || !std::isfinite(stamp.y)) return false;
    if (count_ == kCapacity) {
        // Кольцо: самый старый оттиск уступает место новому. Далеко позади кисти он уже не
        // нужен — забор пигмента смотрит только под текущий оттиск.
        start_ = (start_ + 1) % kCapacity;
        --count_;
        ++dropped_;
    }
    stamps_[(start_ + count_) % kCapacity] = stamp;
    ++count_;
    return true;
}

const Stamp& StampLog::at(int index) const {
    const int clamped = std::clamp(index, 0, count_ > 0 ? count_ - 1 : 0);
    return stamps_[(start_ + clamped) % kCapacity];
}

float dabCoverage(const Stamp& stamp, float px, float py) {
    const float rx = std::max(stamp.radiusX, 0.5f);
    const float ry = std::max(std::isfinite(stamp.radiusY) ? stamp.radiusY : rx, 0.5f);
    const float dx = (px - stamp.x) / rx;
    const float dy = (py - stamp.y) / ry;
    const float dist = std::sqrt(dx * dx + dy * dy);
    const float hard = clamp01(stamp.hardness);
    if (dist <= hard) return 1.0f;
    if (dist >= 1.0f) return 0.0f;
    // smoothstep(hard, 1, dist) = t*t*(3 - 2t), t = (dist - hard) / (1 - hard)
    const float span = std::max(1.0f - hard, 1e-4f);
    const float t = clamp01((dist - hard) / span);
    return clamp01(1.0f - t * t * (3.0f - 2.0f * t));
}

float stampAlphaAt(const Stamp& stamp, float px, float py) {
    const float coverage = dabCoverage(stamp, px, py);
    if (coverage <= 0.0f) return 0.0f;
    const float single = clamp01(coverage * clamp01(stamp.alpha));
    const float accum = std::isfinite(stamp.accumulation) ? stamp.accumulation : 1.0f;
    if (accum >= 0.999f || single >= 0.999f) return single;
    // 1 - (1 - a)^(1/k): ровно столько нужно на оттиск, чтобы k оттисков дали «a».
    const float a = clamp01(accum <= 0.0f ? 1.0f : accum);
    return clamp01(1.0f - std::pow(std::max(1.0f - single, 1e-5f), a));
}

Pigment compositeLive(Pigment base, const StampLog& log, float px, float py) {
    Pigment out = base;
    for (int i = 0; i < log.size(); ++i) {
        const Stamp& stamp = log.at(i);
        // Дешёвый AABB-отсев: за один забор пробегает весь журнал, а точка обычно
        // накрыта лишь несколькими свежими оттисками.
        const float rx = std::max(stamp.radiusX, 0.5f);
        const float ry = std::max(std::isfinite(stamp.radiusY) ? stamp.radiusY : rx, 0.5f);
        if (px < stamp.x - rx || px > stamp.x + rx || py < stamp.y - ry || py > stamp.y + ry) continue;
        const float a = stampAlphaAt(stamp, px, py);
        if (a <= 1e-5f) continue;
        if (stamp.kind == StampKind::AlphaLock) {
            // alpha-lock: оттиск не может сделать пиксель непрозрачнее базы.
            const float clamped = std::min(a, out.a);
            const float keepClamped = 1.0f - clamped;
            out.r = clamp01(clamp01(stamp.r) * clamped + out.r * keepClamped);
            out.g = clamp01(clamp01(stamp.g) * clamped + out.g * keepClamped);
            out.b = clamp01(clamp01(stamp.b) * clamped + out.b * keepClamped);
            out.a = clamp01(clamped + out.a * keepClamped);
            continue;
        }
        if (stamp.kind == StampKind::Erase) {
            // Ластик: пигмент убирается, цвет не добавляется.
            const float keep = 1.0f - a;
            out.r *= keep;
            out.g *= keep;
            out.b *= keep;
            out.a *= keep;
            continue;
        }
        // Source-over в premultiplied: src + dst * (1 - a).
        const float keep = 1.0f - a;
        out.r = clamp01(clamp01(stamp.r) * a + out.r * keep);
        out.g = clamp01(clamp01(stamp.g) * a + out.g * keep);
        out.b = clamp01(clamp01(stamp.b) * a + out.b * keep);
        out.a = clamp01(a + out.a * keep);
    }
    return out;
}

bool pickUpLive(const uint8_t* rgba, int width, int height, float cx, float cy, float radius,
                const StampLog& log, Pigment* outGrid, int* liveCells) {
    if (!pickUp(rgba, width, height, cx, cy, radius, outGrid)) return false;
    if (log.empty()) {
        if (liveCells) *liveCells = 0;
        return true;
    }
    const float half = std::max(radius, 0.5f);
    int changed = 0;
    for (int iy = 0; iy < kGrid; ++iy) {
        for (int ix = 0; ix < kGrid; ++ix) {
            const float fx = (float(ix) + 0.5f) / float(kGrid);
            const float fy = (float(iy) + 0.5f) / float(kGrid);
            const float px = cx + (fx * 2.0f - 1.0f) * half;
            const float py = cy + (fy * 2.0f - 1.0f) * half;
            const int index = iy * kGrid + ix;
            const Pigment base = outGrid[index];
            const Pigment live = compositeLive(base, log, px, py);
            const bool differs = std::fabs(live.r - base.r) > 1e-4f || std::fabs(live.g - base.g) > 1e-4f ||
                                 std::fabs(live.b - base.b) > 1e-4f || std::fabs(live.a - base.a) > 1e-4f;
            if (differs) ++changed;
            outGrid[index] = live;
        }
    }
    if (liveCells) *liveCells = changed;
    return true;
}

Dab deposit(PigmentCarrier& carrier, const Params& params, float x, float y, float prevX, float prevY,
            float radius, float pressure) {
    const Params p = params.sanitized();
    Dab dab;
    dab.x = x;
    dab.y = y;
    dab.radius = std::isfinite(radius) ? std::clamp(radius, 0.35f, 2048.0f) : 0.35f;
    if (!std::isfinite(x) || !std::isfinite(y)) return dab;

    const float dx = x - prevX;
    const float dy = y - prevY;
    const float step = (std::isfinite(dx) && std::isfinite(dy)) ? std::hypot(dx, dy) : 0.0f;
    carrier.advance(step);

    const float alpha = clamp01(dabAlpha(p, pressure, carrier.travelled()) * carrier.load());
    const Pigment pigment = carrier.mean();
    // Истощение: чем больше пигмента осело, тем меньше его осталось в кисти.
    // Скорость привязана к пути (а не к числу оттисков), поэтому «spacing» не
    // меняет длину переноса — это важное свойство инструмента.
    carrier.consume(p.depletionPerPx * step);

    if (alpha <= 1e-4f || pigment.a <= 1e-4f) {
        dab.visible = false;
        return dab;
    }
    dab.visible = true;
    dab.alpha = alpha;
    dab.r = straight(pigment.r, pigment.a);
    dab.g = straight(pigment.g, pigment.a);
    dab.b = straight(pigment.b, pigment.a);
    return dab;
}

vt::core::Rect dabRect(const Dab& dab) {
    if (!dab.visible || !std::isfinite(dab.x) || !std::isfinite(dab.y)) return vt::core::Rect{};
    const float radius = std::max(dab.radius, 0.5f) + 1.0f;
    const vt::core::Rect raw{int(std::floor(dab.x - radius)), int(std::floor(dab.y - radius)),
                            int(std::ceil(dab.x + radius)), int(std::ceil(dab.y + radius))};
    return raw;
}

}  // namespace vt::smudge
