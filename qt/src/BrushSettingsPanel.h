#pragma once

#include <QString>
#include <QWidget>

#include "BrushPreset.h"

class QCheckBox;
class QComboBox;
class QDoubleSpinBox;
class QLabel;
class QLineEdit;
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
    /**
     * Показать кривую в комбо: выбрать заготовку или временно добавить нестандартную
     * строку (ровно один пункт, `extra` помнит её, чтобы не добавлять повторно).
     */
    static void setCurveCombo(QComboBox* combo, QString& extra, const QString& curve);

    void syncControlsFromPreset();

    BrushPreset m_preset;
    bool m_updating = false;

    QLineEdit* m_name = nullptr;
    QComboBox* m_tool = nullptr;
    QDoubleSpinBox* m_size = nullptr;
    QDoubleSpinBox* m_spacingPercent = nullptr;
    QDoubleSpinBox* m_opacity = nullptr;
    QDoubleSpinBox* m_flow = nullptr;
    QDoubleSpinBox* m_hardness = nullptr;
    QCheckBox* m_isotropic = nullptr;
    QCheckBox* m_distanceSpacing = nullptr;
    QCheckBox* m_autoSpacing = nullptr;
    QDoubleSpinBox* m_autoCoeff = nullptr;
    QCheckBox* m_timingEnabled = nullptr;
    QDoubleSpinBox* m_timingInterval = nullptr;
    QCheckBox* m_pressureSize = nullptr;
    QCheckBox* m_stabilizer = nullptr;
    QDoubleSpinBox* m_stabilizerStrength = nullptr;
    QDoubleSpinBox* m_pressureOpacity = nullptr;
    QComboBox* m_strokeInterpolation = nullptr;
    QCheckBox* m_taper = nullptr;
    QDoubleSpinBox* m_taperEntry = nullptr;
    QDoubleSpinBox* m_taperExit = nullptr;
    QDoubleSpinBox* m_taperStrength = nullptr;

    // --- Блок 10: кривые давления и скорости ------------------------------------------------
    /**
     * Кривые задаются пресетами-заготовками, а не редактором точек: `KisCurveWidget`
     * (полноценный редактор кривых Krita) — UI-виджет на 400 строк, который тянет
     * `QSpinBox`, компрессор сигналов и IO-контролы; он осознанно не переносился
     * (см. docs/qt/krita-blocks.md §11). Значения строк — родной формат
     * `KisCubicCurve::toString()`.
     */
    QComboBox* m_pressureCurve = nullptr;
    QDoubleSpinBox* m_pressureStrength = nullptr;
    QComboBox* m_speedCurve = nullptr;
    QLineEdit* m_speedNorm = nullptr;
    QDoubleSpinBox* m_speedStrength = nullptr;
    /** Нестандартные строки кривых, временно добавленные в списки (чтобы не дублировать). */
    QString m_pressureExtraCurve;
    QString m_speedExtraCurve;
    QLabel* m_effective = nullptr;
};

}  // namespace vt
