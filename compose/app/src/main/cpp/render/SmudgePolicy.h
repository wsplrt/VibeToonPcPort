// VibeToon — политика инструмента «смоук» (Smudge) без обращений к GPU.
//
// Раньше смоука в порте не было вовсе: палитра инструментов заканчивалась маркером, а
// «размазывание» пигмента требовало бы читать слой (readLayer) на каждый оттиск — то есть
// синхронного Map на 1000 Гц, того самого залипания курсора. Здесь перенос пигмента
// считается на CPU по небольшой сетке выборок (носитель пигмента), которая забирается из
// уже существующей CPU-копии слоя (кэш тайлов) и «тащится» за кистью по траектории.
//
// Файл портируемый: ни D3D11, ни Windows-заголовков. Собирается и проверяется на Linux-CI
// (target `SmudgePolicy`), а рендерер использует его как единственный источник правды.
#pragma once

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>

#include "render/core/ComposeCore.h"

namespace vt::smudge {

// Размер сетки носителя пигмента. 4x4 = 16 выборок (~256 байт): копируется на каждый
// оттиск без аллокаций и при этом сохраняет цветовой градиент под кистью.
constexpr int kGrid = 4;

/**
 * Пигмент в premultiplied RGBA, компоненты 0..1 — как в текстуре слоя.
 *
 * Premultiplied удобен для арифметики: усреднение и подмешивание идут покомпонентно и
 * прозрачные участки не «светятся». В оттиск (`Dab`) цвет уходит уже **straight**:
 * шейдер оттиска сам умножает rgb на альфу (`color.rgb * a, a`).
 */
struct Pigment {
    float r = 0.0f;
    float g = 0.0f;
    float b = 0.0f;
    float a = 0.0f;
};

/** Четыре параметра инструмента, которые приходят из UI пресета кисти. */
struct Params {
    /** Сила: доля пигмента, оседающего за один оттиск (0..1). */
    float strength = 0.65f;
    /** Длина переноса в пикселях слоя: дальше этого пигмент полностью истощается. */
    float lengthPx = 36.0f;
    /** Шаг оттисков; 0 — взять общее правило движка штриха (`dabSpacing`). */
    float spacingPx = 0.0f;
    /** Влияние давления: 0 — давление игнорируется, 1 — альфа пропорциональна нажиму. */
    float pressureInfluence = 0.6f;
    /**
     * Доля свежего пигмента, подмешиваемого к носителю за один забор (раз в радиус кисти).
     * Малое значение — это и есть перенос: кисть тащит пигмент, а не перекрашивает точку.
     */
    float pickupWeight = 0.05f;
    /** Истощение носителя за пиксель пути (в долях единицы). */
    float depletionPerPx = 0.008f;

    Params sanitized() const;
};

/** Носитель пигмента: сетка выборок + пройденный путь + остаток заряда. */
class PigmentCarrier {
public:
    PigmentCarrier() { reset(); }

    /** Полный сброс: сетка прозрачна, путь 0, заряд 1. */
    void reset();

    /** Замена сетки целиком (первый забор под кистью, начало штриха). */
    void set(const Pigment* grid);

    /**
     * Подмешивание свежего забора: amount = 0 — ничего, 1 — полностью заменить.
     * Вместе с сеткой подмешивается и заряд: кисть набирает пигмент, въезжая в краску,
     * и теряет его в чистой области — но не мгновенно.
     */
    void merge(const Pigment* grid, float amount);

    Pigment at(int ix, int iy) const;
    /** Билинейная выборка по нормированным координатам 0..1 (устойчива к клампингу). */
    Pigment sample(float u, float v) const;
    /** Средневзвешенный по альфе пигмент сетки. */
    Pigment mean() const;

    /** Остаток заряда 0..1: единица сразу после забора. */
    float load() const { return load_; }
    void consume(float amount);
    /** Пройденный мазком путь в пикселях слоя. */
    float travelled() const { return travelled_; }
    void advance(float distance);

private:
    Pigment grid_[kGrid * kGrid];
    float load_ = 1.0f;
    float travelled_ = 0.0f;
};

/**
 * Забор пигмента из CPU-копии слоя (кэш тайлов): сетка `kGrid x kGrid` по квадрату кисти.
 *
 * Никакого GPU-чтения: копия слоя уже лежит в памяти хоста, потому что каждый штрих
 * начинается с загруженного кадра и обновляется патчами Undo. `false` — нет данных
 * (слой не загружен, координаты за пределами), тогда носитель остаётся прозрачным.
 */
bool pickUp(const uint8_t* rgba, int width, int height, float cx, float cy, float radius,
            Pigment* outGrid);

/** Один оттиск смоука, готовый к `paintDabBatch` (цвет и альфа — по пигменту). */
struct Dab {
    float x = 0.0f;
    float y = 0.0f;
    float radius = 0.0f;
    float alpha = 0.0f;
    float r = 0.0f;
    float g = 0.0f;
    float b = 0.0f;
    /** false — оттиск не оставляет пигмента (заряд кончился): его можно не рисовать. */
    bool visible = false;
};

/**
 * Оттиск вдоль траектории.
 *
 * @param carrier носитель пигмента (изменяется: путь, заряд, сетка)
 * @param params  параметры инструмента (уже `sanitized()`)
 * @param x,y     центр оттиска в пикселях слоя
 * @param prevX,prevY предыдущая точка оттиска — направление переноса
 * @param radius  радиус оттиска (после Taper и отклика на нажим)
 * @param pressure нажим 0..1 (уже с кривой)
 *
 * Альфа оттиска = strength * давление * затухание по длине * остаток заряда.
 * Цвет оттиска — цвет носителя, а не цвет кисти: именно поэтому это перенос, а не заливка.
 */
Dab deposit(PigmentCarrier& carrier, const Params& params, float x, float y, float prevX, float prevY,
            float radius, float pressure);

/** Прямоугольник изменений оттиска (для dirty rect и планирования патча Undo). */
vt::core::Rect dabRect(const Dab& dab);

/** Затухание по длине переноса: 1 в начале, 0 после `lengthPx`. Вынесено для тестов. */
float lengthFade(const Params& params, float travelled);

/** Итоговая альфа оттиска до учёта заряда носителя. Вынесено для тестов. */
float dabAlpha(const Params& params, float pressure, float travelled);

}  // namespace vt::smudge
