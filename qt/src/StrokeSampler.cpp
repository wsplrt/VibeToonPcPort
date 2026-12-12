#include "StrokeSampler.h"

#include "kis_spacing_information.h"

#include <QtMath>

#include <algorithm>

namespace vt {

qreal effectiveSpacing(qreal diameter, qreal spacingCoeff, qreal scale, bool autoSpacing, qreal autoCoeff,
                       qreal minSpacing) {
    const qreal safeDiameter = std::isfinite(diameter) ? std::max<qreal>(0.0, diameter) : 0.0;
    qreal coeff = std::isfinite(spacingCoeff) ? spacingCoeff : 0.0;
    coeff = std::clamp(coeff, qreal(0.0), qreal(1.0));
    const qreal lod = std::isfinite(scale) && scale > 0.0 ? scale : 1.0;

    // Размер оттиска на «базовом» уровне детализации, как в Krita: сначала делим на lod,
    // считаем шаг, потом возвращаем масштаб обратно.
    const qreal base = safeDiameter / lod;
    qreal spacing = 0.0;
    if (autoSpacing) {
        // calcAutoSpacing: для больших оттисков шаг растёт как корень, для мелких — линейно.
        const qreal autoStep = base < 1.0 ? base : qSqrt(base);
        spacing = autoStep * (std::isfinite(autoCoeff) ? std::max<qreal>(0.0, autoCoeff) : 0.0);
    } else {
        spacing = base * coeff;
    }
    spacing *= lod;
    return std::max<qreal>(std::isfinite(minSpacing) ? minSpacing : 0.5, spacing);
}

qreal dabSpacingForRadius(qreal radius, qreal spacingCoeff, qreal minSpacing) {
    const qreal floorStep = std::isfinite(minSpacing) ? std::max<qreal>(0.01, minSpacing) : 0.5;
    if (!std::isfinite(radius) || radius <= 0.0) return floorStep;
    const qreal coeff = std::isfinite(spacingCoeff) ? std::clamp(spacingCoeff, qreal(0.02), qreal(0.5)) : 0.10;
    const qreal byDiameter = 2.0 * radius * coeff;
    // С Блока 1 шаг живёт в родном типе Krita: `KisSpacingInformation` — ровно то, что
    // получает каждый paintop Krita в `KisPaintInformation` (libs/image/kis_spacing_information.h).
    // Изотропный конструктор даёт одинаковый шаг по осям, `distanceSpacing()` — его и берём.
    // Смысл в том, что дальше (Блоки 2–3) по этой же структуре пойдут анизотропия,
    // поворот оттиска и `coordinateSystemFlipped`, и наш шаг станет одним из режимов Krita,
    // а не отдельной формулой рядом с движком.
    const KisSpacingInformation spacing(byDiameter);
    const qreal fromKrita = spacing.isIsotropic() ? spacing.distanceSpacing().x() : spacing.scalarApprox();
    // Верхняя граница — радиус: шаг больше радиуса означал бы разрыв мазка.
    return std::clamp(fromKrita, floorStep, std::max(floorStep, radius));
}

QVector<DabSample> dabsAlongSegment(const DabSample& from, const DabSample& to, qreal spacing, int maxDabs) {
    QVector<DabSample> dabs;
    const qreal step = std::isfinite(spacing) ? spacing : 0.0;
    if (step <= 0.0 || maxDabs <= 0) return dabs;
    if (!std::isfinite(from.pos.x()) || !std::isfinite(from.pos.y()) || !std::isfinite(to.pos.x()) ||
        !std::isfinite(to.pos.y())) {
        return dabs;
    }

    const qreal dx = to.pos.x() - from.pos.x();
    const qreal dy = to.pos.y() - from.pos.y();
    const qreal length = std::hypot(dx, dy);
    if (length <= step) {
        // Событие почти не сдвинулось: важен сам факт оттиска (касание/смена давления).
        dabs.append(DabSample{to.pos, to.pressure, to.radius});
        return dabs;
    }

    const qreal stepsReal = length / step;
    if (!std::isfinite(stepsReal) || stepsReal > qreal(maxDabs - 1)) return dabs;
    const int steps = std::max(1, static_cast<int>(qCeil(stepsReal)));
    dabs.reserve(steps + 1);
    for (int i = 0; i <= steps; ++i) {
        const qreal t = qreal(i) / qreal(steps);
        DabSample dab;
        dab.pos = QPointF(from.pos.x() + dx * t, from.pos.y() + dy * t);
        dab.pressure = from.pressure + (to.pressure - from.pressure) * t;
        dab.radius = from.radius + (to.radius - from.radius) * t;
        dabs.append(dab);
    }
    return dabs;
}

QRect dabRect(const QPointF& center, qreal radius, qreal edgeSoftness) {
    const qreal safeRadius = std::isfinite(radius) ? std::max<qreal>(0.5, radius) : 0.5;
    const qreal soft = std::isfinite(edgeSoftness) ? std::max<qreal>(0.0, edgeSoftness) : 0.0;
    const qreal extent = safeRadius + soft + 1.0;
    return QRectF(center.x() - extent, center.y() - extent, extent * 2.0, extent * 2.0).toAlignedRect();
}

QVector<QRect> splitDabRects(const QVector<QRect>& dabRects, int idealRects, qreal diameter, qreal spacing) {
    QVector<QRect> result;
    if (dabRects.isEmpty()) return result;

    QRect total;
    for (const QRect& rect : dabRects) {
        if (rect.isEmpty()) continue;
        total = total.isNull() ? rect : total.united(rect);
    }
    if (total.isEmpty()) return result;

    constexpr int minPatch = 128;
    constexpr int maxPatch = 512;
    constexpr int patchStep = 64;
    constexpr int halfStep = patchStep >> 1;

    // Размер патча: крупный оттиск обновляем крупными кусками, но не больше 512 px —
    // иначе один мазок «приводил» весь холст 4800×7000 в грязные.
    const qreal safeSpacing = std::clamp(std::isfinite(spacing) ? spacing : 0.0, qreal(0.0), qreal(1.0));
    const qreal want = std::isfinite(diameter) ? diameter * (2.0 - safeSpacing) : 0.0;
    int patch = static_cast<int>(want) + halfStep;
    patch = (patch & ~(patchStep - 1));
    patch = std::clamp(patch, minPatch, maxPatch);

    const auto splitAndFilter = [&dabRects](const QRect& area, int size) {
        QVector<QRect> patches;
        for (int y = area.top(); y <= area.bottom(); y += size) {
            for (int x = area.left(); x <= area.right(); x += size) {
                const QRect patch(x, y, size, size);
                for (const QRect& dab : dabRects) {
                    if (!dab.isEmpty() && dab.intersects(patch)) {
                        patches.append(patch);
                        break;
                    }
                }
            }
        }
        return patches;
    };

    result = splitAndFilter(total, patch);
    // Чем больше кусков нужно, тем мельче патчи — но не меньше minPatch (у Krita то же).
    while (result.size() < idealRects && patch > minPatch) {
        patch = std::max(minPatch, patch - patchStep);
        result = splitAndFilter(total, patch);
    }
    return result;
}

}  // namespace vt
