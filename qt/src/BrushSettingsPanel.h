#pragma once

#include <QWidget>

#include "BrushPreset.h"

class QCheckBox;
class QDoubleSpinBox;
class QLabel;
class QPushButton;

namespace vt {

/**
 * Панель настроек кисти (наш виджет, не код Krita).
 *
 * Даёт то, чего не хватало Блоку 2: шаг оттисков больше не константа в коде, а результат
 * настроек — размер оттиска, доля шага, изотропность, авто-спейсинг, аэрозольный интервал.
 * Пересчёт шага делает `vt::BrushPreset` через родные функции Krita
 * (`KisPaintOpUtils::effectiveSpacing()`/`effectiveTiming()`).
 *
 * Панель также умеет сохранять/загружать пресет в XML — формат наш, имена полей взяты
 * из пресетов Krita там, где они совпадают по смыслу.
 */
class BrushSettingsPanel : public QWidget {
    Q_OBJECT

public:
    explicit BrushSettingsPanel(QWidget* parent = nullptr);

    const BrushPreset& preset() const { return m_preset; }
    void setPreset(const BrushPreset& preset);

signals:
    void presetChanged(const vt::BrushPreset& preset);
    void statusMessage(const QString& message);

private slots:
    void onControlsChanged();
    void onSavePreset();
    void onLoadPreset();

private:
    void updateEffectiveLabels();
    void syncControlsFromPreset();

    BrushPreset m_preset;
    bool m_updating = false;

    QDoubleSpinBox* m_size = nullptr;
    QDoubleSpinBox* m_spacingPercent = nullptr;
    QCheckBox* m_isotropic = nullptr;
    QCheckBox* m_distanceSpacing = nullptr;
    QCheckBox* m_autoSpacing = nullptr;
    QDoubleSpinBox* m_autoCoeff = nullptr;
    QCheckBox* m_timingEnabled = nullptr;
    QDoubleSpinBox* m_timingInterval = nullptr;
    QCheckBox* m_pressureSize = nullptr;
    QLabel* m_effective = nullptr;
};

}  // namespace vt
