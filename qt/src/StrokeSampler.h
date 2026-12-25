#pragma once

#include <QPointF>
#include <QRect>
#include <QVector>

namespace vt {

/** Один оттиск: позиция, давление и радиус — ровно то, что нужно движку штриха. */
struct DabSample {
    QPointF pos;
    qreal pressure = 1.0;
    qreal radius = 0.0;
};

/**
 * Шаг оттисков и грязные прямоугольники мазка.
 *
 * Образец — `KisPaintOpUtils` из Krita (`libs/image/brushengine/kis_paintop_utils.cpp`,
 * GPL-2.0-or-later): `effectiveSpacing()`, `calcAutoSpacing()` и `splitDabsIntoRects()`.
 * До Блока 1 это были только формулы и порядок вычислений, переписанные под наши типы.
 *
 * С Блока 1 часть работы делает родной код Krita: шаг `dabSpacingForRadius()` считается
 * через `KisSpacingInformation` (скопирован из `libs/image/kis_spacing_information.h`,
 * GPL-3.0-or-later), а скорость штриха — через `KisStrokeSpeedMeasurer`
 * (`libs/image/brushengine/`, GPL-2.0-or-later). Перечень скопированных файлов и наши
 * отклонения от upstream — `docs/qt/krita-blocks.md` и `THIRD_PARTY_NOTICES.txt`.
 *
 * Зачем это в Qt-слое: холст Qt будет получать события реже, чем рисует Krita (`QTabletEvent`
 * приходит пачками), и шаг «по расстоянию» без интерполяции даёт разрывы мазка на быстром
 * движении. Здесь расстояние между событиями разбивается на равномерные оттиски, а область
 * перерисовки считается только вокруг них.
 */

/**
 * Эффективный шаг оттисков в пикселях.
 *
 * `spacingCoeff` — доля диаметра (0.02..1, как в пресетах `.vtbrush`), `scale` — поправка
 * на зум/разрешение. При `autoSpacing` шаг растёт как `coeff * sqrt(diameter)` (Krita:
 * `calcAutoSpacing`), иначе — линейно. Результат никогда не меньше [minSpacing].
 */
qreal effectiveSpacing(qreal diameter, qreal spacingCoeff, qreal scale = 1.0, bool autoSpacing = true,
                       qreal autoCoeff = 0.5, qreal minSpacing = 0.5);

/**
 * Шаг оттисков для радиуса оттиска — то же правило, что в нативном движке
 * (`compose/app/src/main/cpp/desktop/DesktopStrokeSampler.h`, `dabSpacing`).
 *
 * Единственный источник истины важен: раньше сэмплер считал шаг как «12% радиуса»,
 * а компенсация перекрытия в движке оттисков — как «2 * radius / spacing». Числа
 * расходились, и полупрозрачный мазок выглядел бледной цепочкой точек.
 *
 * Инвариант непрерывности: шаг **никогда не больше радиуса**, иначе между оттисками
 * остаётся зазор; для очень тонких кистей действует нижняя граница [minSpacing] (0.5 px) —
 * ровно как в нативном `dabSpacing`.
 *
 * @param radius радиус оттиска (половина диаметра) в пикселях слоя.
 * @param spacingCoeff доля диаметра (как `spacing` пресета кисти в Krita).
 */
qreal dabSpacingForRadius(qreal radius, qreal spacingCoeff = 0.10, qreal minSpacing = 0.5);

/**
 * Оттиски вдоль отрезка между двумя событиями.
 *
 * Первый оттиск всегда в начале отрезка, последний — в конце: иначе на стыке событий
 * появляется «ступенька». Давление и радиус интерполируются вместе с позицией.
 * `maxDabs` ограничивает работу на абсурдных входных данных (событие «прыгнуло» через
 * весь холст) — при превышении возвращается пустой список, а не миллионы точек.
 */
QVector<DabSample> dabsAlongSegment(const DabSample& from, const DabSample& to, qreal spacing,
                                    int maxDabs = 4096);

/**
 * Грязные прямоугольники только там, где действительно есть оттиски.
 *
 * Krita (`splitDabsIntoRects`) режет общую область на патчи 128..512 px с шагом 64 и
 * отбрасывает патчи, не пересекающиеся ни с одним оттиском: обновление идёт кусками,
 * а не всем холстом 4800×7000. `idealRects` — сколько кусков хочется (в Krita это число
 * потоков); алгоритм дробит патчи, пока их не станет достаточно.
 */
QVector<QRect> splitDabRects(const QVector<QRect>& dabRects, int idealRects, qreal diameter, qreal spacing);

/** Объединение прямоугольника оттиска: центр, радиус и толщина кромки. */
QRect dabRect(const QPointF& center, qreal radius, qreal edgeSoftness = 1.0);

}  // namespace vt
