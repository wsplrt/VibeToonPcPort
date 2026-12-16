/*
 *  SPDX-FileCopyrightText: 2026 VibeToon
 *
 * SPDX-FileCopyrightText: 2026 hochykvasik and Margo
 *  SPDX-License-Identifier: GPL-3.0-or-later
 *
 *  [Блок 10, наш файл] Скорость пера для сенсора «Speed» — порт `KisSpeedSmoother`.
 *
 *  В Krita это `libs/ui/tool/kis_speed_smoother.{h,cpp}` (GPL-2.0-or-later, 2015 Dmitry
 *  Kazakov). Логика взята оттуда дословно:
 *    * последняя точка и время; нулевое расстояние (перо «прыгнуло» на то же место) —
 *      скорость не меняется;
 *    * средний интервал между событиями оценивается по **сглаженному среднему**
 *      (`KisFilteredRollingMean timeDiffsMean(200, 0.8)`), потому что отметки времени
 *      планшета ненадёжны, а частота событий примерно постоянна;
 *    * скорость = сумма расстояний / сумма интервалов по последним
 *      `numSmoothingSamples` (3) точкам, но не меньше `MIN_TRACKING_DISTANCE` (5 px) —
 *      иначе на дрожании получаются гигантские значения.
 *
 *  Отклонения от upstream (почему не скопирован сам файл):
 *    * `boost::circular_buffer` недоступен: порт `boost-circular-buffer` в vcpkg не
 *      ставится (CI ставит только boost-utility/optional/random/accumulators), а тянуть
 *      новый порт ради кольцевого буфера на 512 элементов не нужно ⇒ `QVarLengthArray`
 *      с ручным вытеснением самого старого элемента (та же семантика `push_back`);
 *    * `KisConfig` (чтение `useTimestampsForBrushSpeed`, `speedValueSmoothing`) не
 *      перенесён: настроек Krita у нас нет, значения — параметры конструктора;
 *    * `KisFilteredRollingMean` заменён на `QVarLengthArray` + сортировку (см.
 *      `vt::FilteredRollingMean` ниже): арифметика та же — отбрасываем «хвост»
 *      `(1 - effectivePortion)` значений с обеих сторон окна.
 *
 *  Единицы — как в Krita: пиксели на миллисекунду (1 px/мс = 1000 px/с). Сенсор «Speed»
 *  получает не это значение, а нормированное `min(1, speed / maxAllowedSpeed)`, как
 *  `KisPaintingInformationBuilder::createPaintingInformation()` (там `maxAllowedSpeed = 30`).
 */
#pragma once

#include <QPointF>
#include <QVarLengthArray>

namespace vt {

/**
 * Сглаженное среднее по «окну» последних значений — замена `KisFilteredRollingMean`.
 *
 * upstream: `libs/global/KisFilteredRollingMean.{h,cpp}` (GPL-2.0-or-later, 2022 Dmitry
 * Kazakov), внутри `boost::circular_buffer` + частичная сортировка. Здесь та же идея:
 * копим окно `windowSize`, при запросе отбрасываем по половине «хвоста»
 * `(1 - effectivePortion)` сверху и снизу и усредняем остаток.
 *
 * O(1) на `addValue()` (просто вытесняем старое) и O(N log N) на `filteredMean()` —
 * ровно как у Krita, только вместо `partial_sort_copy` в буфер вызывается `std::sort`
 * по копии окна.
 */
class FilteredRollingMean {
public:
    FilteredRollingMean(int windowSize, qreal effectivePortion);

    void addValue(qreal value);
    qreal filteredMean() const;
    bool isEmpty() const;

private:
    QVarLengthArray<qreal, 64> m_values;
    int m_windowSize;
    qreal m_effectivePortion;
};

/**
 * Скорость пера — порт `KisSpeedSmoother` без boost и `KisConfig`.
 *
 * @param numSmoothingSamples сколько последних событий складывать в скорость (Krita: 3);
 * @param useTimestamps      брать время из отметки события, а не из собственных часов
 *                           (Krita: настройка `useTimestampsForBrushSpeed`).
 */
class SpeedSmoother {
public:
    explicit SpeedSmoother(int numSmoothingSamples = 3, bool useTimestamps = true);

    /** Скорость на момент последнего вызова `nextSpeed()` (px/мс). */
    qreal lastSpeed() const { return m_lastSpeed; }

    /**
     * Учесть точку. @p timestamp — время события в миллисекундах (монотонное);
     * если `useTimestamps` выключен, значение игнорируется и берутся внутренние часы.
     */
    qreal nextSpeed(const QPointF& pt, qreal timestamp);

    /** Начать новый штрих: история очищается, первая точка даёт скорость 0. */
    void clear();

    void setNumSmoothingSamples(int samples);
    int numSmoothingSamples() const { return m_numSmoothingSamples; }

private:
    struct DistancePoint {
        qreal distance = 0.0;
        qreal time = 0.0;
    };

    static constexpr int kMaxHistory = 512;
    static constexpr qreal kMinTrackingDistance = 5.0;

    qreal nextSpeedImpl(const QPointF& pt, qreal time);

    QVarLengthArray<DistancePoint, 64> m_distances;
    FilteredRollingMean m_timeDiffsMean{200, 0.8};
    QPointF m_lastPoint;
    qreal m_lastTime = 0.0;
    qreal m_lastSpeed = 0.0;
    bool m_useTimestamps = true;
    int m_numSmoothingSamples = 3;
};

}  // namespace vt
