#pragma once

#include <QMetaType>
#include <QPointF>
#include <QString>

#include "kis_paint_information.h"
#include "kis_spacing_information.h"
#include "kis_timing_information.h"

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
    qreal dabWidth = 20.0;
    qreal dabHeight = 20.0;

    qreal spacingValue = 0.10;
    bool distanceSpacingEnabled = true;
    bool isotropicSpacing = false;

    bool autoSpacingActive = false;
    qreal autoSpacingCoeff = 1.0;

    bool useSpacingUpdates = false;
    qreal spacingUpdateIntervalMs = 50.0;

    bool timingEnabled = false;
    qreal timingIntervalMs = 20.0;

    /** Давление управляет размером оттиска (в Krita — кривая размера, Блок 7). */
    bool pressureControlsSize = true;
    /** Доля размера при давлении 0 (при давлении 1 — полный размер). */
    qreal minPressureScale = 0.3;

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
    BrushPreset() = default;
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

    /** Масштаб размера оттиска от давления: 1.0 — полный размер. */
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
    bool saveToFile(const QString& path) const;
    bool loadFromFile(const QString& path);

    /** Пресет по умолчанию: круглая кисть 20 px, шаг 10 % размера. */
    static BrushPreset defaultPreset();

private:
    BrushSpacingSettings m_settings;
};

}  // namespace vt

// Тип проходит через сигналы панели настроек кисти (Блок 3).
Q_DECLARE_METATYPE(vt::BrushPreset)
