#pragma once

#include <QMetaType>
#include <QPointF>
#include <QString>

#include "kis_paint_information.h"
#include "kis_spacing_information.h"
#include "kis_timing_information.h"
#include "vt_curve_option.h"

namespace vt {

/**
 * Настройки кисти, от которых зависит шаг оттисков.
 *
 * Поля повторяют смысл настроек Krita 1:1 (в скобках — ключ/класс Krita):
 *   * `dabWidth`/`dabHeight` — размер оттиска в пикселях (диаметр маски кисти);
 *   * `spacingValue`    — шаг как доля размера (`Spacing/Value`, «Spacing» в пресете);
 *   * `isotropicSpacing` — один шаг на обе оси (`Spacing/Isotropic`);
 *   * `distanceSpacingEnabled` — спейсинг по расстоянию. В Krita эта галочка — часть опций
 *     аэрографа («игнорировать шаг»: `airbrushOption->ignoreSpacing`), и выключают её только
 *     вместе с включённым аэрозолем; если выключить и то и другое, оттисков не будет вовсе
 *     (так ведёт себя `KisDistanceInformation::getNextPointPosition()`, возвращая -1);
 *   * `autoSpacingActive`/`autoSpacingCoeff` — «авто-спейсинг» (`calcAutoSpacing()`, коэффициент
 *     из `autoSpacingCoeff` в XML кисти);
 *   * `useSpacingUpdates` — пересчитывать спейсинг между оттисками
 *     (`PaintOpSettings/updateSpacingBetweenDabs`, у Krita — `KisSpacingOption::usingSpacingUpdates()`);
 *   * `timingEnabled`/`timingIntervalMs` — аэрозольный (по времени) спейсинг.
 *
 * Настоящие классы Krita (`KisSpacingOption`, `KisSpacingOptionData`) сюда не перенесены:
 * их цепочка наследования тянет `KisPaintOpOption` (kritaui, виджеты) и `pigment`, то есть
 * Блоки 6–7. Поля и семантика взяты из них, а сама математика шага — родная
 * (`KisPaintOpUtils::effectiveSpacing()`/`effectiveTiming()`, Блок 3).
 */
struct BrushSpacingSettings {
    /** Shared `.vtbrush` metadata (the Compose app uses these same keys). */
    QString name = QStringLiteral("Ink pen");
    QString tool = QStringLiteral("BRUSH");
    bool stabilizerEnabled = true;
    qreal stabilizerStrength = 0.45;
    QString interpolation = QStringLiteral("SOFT");
    bool taperEnabled = true;
    qreal taperEntryLength = 18.0;
    qreal taperExitLength = 26.0;
    qreal taperStrength = 0.7;
    qreal tiltSizeStrength = 0.0;
    /** Pressure influence on dab opacity, 0 = off and 1 = full pressure response. */
    qreal pressureOpacityStrength = 0.35;
    qreal dabWidth = 20.0;
    qreal dabHeight = 20.0;
    /** Composite alpha and flow, exposed by the Qt Studio controls. */
    qreal opacity = 1.0;
    qreal flow = 1.0;
    /** 0 = soft falloff, 1 = hard edge. */
    qreal hardness = 0.6;

    qreal spacingValue = 0.10;
    bool distanceSpacingEnabled = true;
    bool isotropicSpacing = false;

    bool autoSpacingActive = false;
    qreal autoSpacingCoeff = 1.0;

    bool useSpacingUpdates = false;
    qreal spacingUpdateIntervalMs = 50.0;

    bool timingEnabled = false;
    qreal timingIntervalMs = 20.0;

    /** Давление управляет размером оттиска (в Krita — кривая размера, Блоки 7 и 10). */
    bool pressureControlsSize = true;
    /** Доля размера при давлении 0 (при давлении 1 — полный размер). */
    qreal minPressureScale = 0.3;

    // --- Блок 10: кривые давления и скорости -------------------------------------------
    /**
     * Кривая «давление → размер» в формате Krita (`KisCubicCurve`, строка `0,0;1,1;`).
     * Пустая строка — кривая identity, то есть влияние линейное (как `minPressureScale`
     * в Блоке 3). Используется, только если включено `pressureControlsSize`.
     */
    QString pressureSizeCurve = QStringLiteral("0,0;1,1;");
    /** Сила влияния кривой давления (`strengthValue` опции в Krita, 0..1). */
    qreal pressureSizeStrength = 1.0;
    /** Нижняя/верхняя граница масштаба от кривой давления (Krita: `strengthMin/MaxValue`). */
    qreal pressureSizeMin = 0.0;
    qreal pressureSizeMax = 1.0;

    /**
     * Кривая «скорость → размер» в формате Krita. По умолчанию — прямая, то есть сенсор
     * скорости включён формально и ничего не меняет; чтобы «тонкие быстрые штрихи»
     * заработали, достаточно поменять кривую (например `0,1;1,0;` — быстрее, тоньше).
     */
    QString speedSizeCurve = QStringLiteral("0,0;1,1;");
    /** Порог нормировки скорости (px/мс): как `maxAllowedSpeedValue` в Krita (30). */
    qreal speedNormValue = 30.0;
    /**
     * Сила влияния сенсора скорости: 0 — выключен (размер от скорости не зависит,
     * поведение Блока 3), 1 — размер идёт по кривой скорости целиком. По умолчанию 0,
     * чтобы включение кривых не меняло оттиски существующих пресетов.
     */
    qreal speedSizeStrength = 0.0;

    /** Поворот эллипса спейсинга (анизотропный режим). */
    qreal rotationRadians = 0.0;
    bool axesFlipped = false;
};

/**
 * Пресет кисти: настройки + расчёт шага/тайминга родными функциями Krita.
 *
 * `spacing()`/`timing()` — тонкая обёртка над `KisPaintOpUtils::effectiveSpacing()` и
 * `effectiveTiming()` (файл `krita/libs/image/brushengine/kis_paintop_utils.cpp`, GPL-2.0-or-later,
 * Krita-блок 3). Своей арифметики шага здесь нет.
 */
class BrushPreset {
public:
    /** Пресет по умолчанию: настройки `BrushSpacingSettings` и собранные из них кривые. */
    BrushPreset();
    explicit BrushPreset(const BrushSpacingSettings& settings);

    const BrushSpacingSettings& settings() const { return m_settings; }
    void setSettings(const BrushSpacingSettings& settings);

    // Сеттеры держат инварианты (как проверки в KisSpacingOption).
    void setDabSize(qreal widthPx, qreal heightPx = -1.0);
    void setSpacingValue(qreal fraction);
    void setIsotropicSpacing(bool on);
    void setDistanceSpacingEnabled(bool on);
    void setAutoSpacing(bool active, qreal coeff = 1.0);
    void setTiming(bool enabled, qreal intervalMs = 20.0);
    void setUseSpacingUpdates(bool on, qreal intervalMs = 50.0);
    void setPressureControlsSize(bool on, qreal minScale = 0.3);

    // --- Блок 10: кривые ------------------------------------------------------------------
    /**
     * Кривые давления/скорости, собранные из настроек. Опции пересоздаются при каждом
     * `setSettings()` — как `KisCurveOption` в paintop'е Krita, только без XML-свойств.
     */
    const CurveOption& pressureSizeOption() const { return m_pressureOption; }
    const CurveOption& speedSizeOption() const { return m_speedOption; }

    /** Задать кривую давления строкой Krita (`0,0;0.5,0.3;1,1;`). */
    void setPressureSizeCurve(const QString& curveString);
    /** Задать кривую скорости строкой Krita. */
    void setSpeedSizeCurve(const QString& curveString);

    /**
     * Масштаб размера оттиска от давления: 1.0 — полный размер.
     *
     * Блок 10: считается **кривой Krita** (`KisCubicCurve::floatTransfer(256)` +
     * `interpolateLinear`), а не линейной формулой Блока 3. Для прямой `0,0;1,1;` результат
     * совпадает с прежним (`minPressureScale + (1 - min) * p`), поэтому старые тесты
     * остаются в силе; нелинейная кривая даёт нелинейный размер.
     */
    qreal pressureScale(const KisPaintInformation& info) const;

    /** Размер оттиска с учётом давления, px (в анизотропном режиме оси разные). */
    QPointF dabSize(const KisPaintInformation& info) const;

    /** Родной расчёт спейсинга Krita по настройкам пресета. */
    KisSpacingInformation spacing(const KisPaintInformation& info) const;

    /** Родной расчёт интервального спейсинга Krita по настройкам пресета. */
    KisTimingInformation timing(const KisPaintInformation& info) const;

    /** Шаг по расстоянию в пикселях при полном давлении — для подписи и статуса. */
    qreal nominalSpacing() const;

    QString toXml() const;
    bool fromXml(const QString& xml);
    /** Compose-compatible portable text format (`vtbrush 1`); unsupported dynamics remain metadata. */
    QString toVtBrush() const;
    bool fromVtBrush(const QString& text);
    bool saveToFile(const QString& path) const;
    bool loadFromFile(const QString& path);

    /** Пресет по умолчанию: круглая кисть 20 px, шаг 10 % размера. */
    static BrushPreset defaultPreset();

private:
    /** Пересобрать кривые из `m_settings` (после загрузки пресета или смены кривой). */
    void rebuildCurveOptions();

    BrushSpacingSettings m_settings;
    /** Блок 10: кривая «давление → размер» (опция Krita `Size`). */
    CurveOption m_pressureOption{QStringLiteral("Size")};
    /** Блок 10: кривая «скорость → размер» (Krita: второй сенсор той же опции `Size`). */
    CurveOption m_speedOption{QStringLiteral("Size")};
};

}  // namespace vt

// Тип проходит через сигналы панели настроек кисти (Блок 3).
Q_DECLARE_METATYPE(vt::BrushPreset)
