#include "BrushSettingsPanel.h"

#include <QCheckBox>
#include <QDir>
#include <QDoubleSpinBox>
#include <QFileDialog>
#include <QGridLayout>
#include <QHBoxLayout>
#include <QLabel>
#include <QComboBox>
#include <QLineEdit>
#include <QPushButton>
#include <QStandardPaths>

namespace vt {

namespace {
QString defaultPresetDir() {
    const QString base = QStandardPaths::writableLocation(QStandardPaths::AppDataLocation);
    return base.isEmpty() ? QDir::currentPath() : base;
}
}  // namespace

BrushSettingsPanel::BrushSettingsPanel(QWidget* parent) : QWidget(parent) {
    m_size = new QDoubleSpinBox(this);
    m_size->setRange(1.0, 600.0);
    m_size->setDecimals(1);
    m_size->setSuffix(QStringLiteral(" px"));
    m_size->setToolTip(QStringLiteral("Dab size (Krita uses the brush mask diameter)"));

    m_spacingPercent = new QDoubleSpinBox(this);
    m_spacingPercent->setRange(1.0, 500.0);
    m_spacingPercent->setDecimals(1);
    m_spacingPercent->setSuffix(QStringLiteral(" %"));
    m_spacingPercent->setToolTip(QStringLiteral("Dab spacing as a fraction of size (Krita: Spacing/Value)"));

    auto makePercent = [this](const QString& name) {
        auto* box = new QDoubleSpinBox(this);
        box->setObjectName(name);
        box->setRange(0.0, 100.0);
        box->setDecimals(0);
        box->setSuffix(QStringLiteral(" %"));
        return box;
    };
    m_opacity = makePercent(QStringLiteral("brushOpacity"));
    m_opacity->setToolTip(QStringLiteral("Overall brush opacity"));
    m_flow = makePercent(QStringLiteral("brushFlow"));
    m_flow->setToolTip(QStringLiteral("Density of each dab; overlapping dabs accumulate at small spacing"));
    m_hardness = makePercent(QStringLiteral("brushHardness"));
    m_hardness->setToolTip(QStringLiteral("Round dab hardness: 0 soft, 100 hard"));

    m_isotropic = new QCheckBox(QStringLiteral("Isotropic"), this);
    m_isotropic->setToolTip(QStringLiteral("Same spacing on both axes; otherwise width and height are calculated separately"));

    m_distanceSpacing = new QCheckBox(QStringLiteral("Distance Spacing"), this);
    m_distanceSpacing->setToolTip(QStringLiteral("Off places a dab at each pen event, like Krita without distance spacing"));

    m_autoSpacing = new QCheckBox(QStringLiteral("Auto Spacing"), this);
    m_autoCoeff = new QDoubleSpinBox(this);
    m_autoCoeff->setRange(0.01, 20.0);
    m_autoCoeff->setDecimals(2);
    m_autoCoeff->setToolTip(QStringLiteral("Auto-spacing coefficient"));

    m_timingEnabled = new QCheckBox(QStringLiteral("Airbrush"), this);
    m_timingInterval = new QDoubleSpinBox(this);
    m_timingInterval->setRange(1.0, 5000.0);
    m_timingInterval->setDecimals(0);
    m_timingInterval->setSuffix(QStringLiteral(" мс"));
    m_timingInterval->setToolTip(QStringLiteral("Timed spacing places dabs even while the pen is stationary"));

    m_pressureSize = new QCheckBox(QStringLiteral("Pressure Controls Size"), this);
    m_pressureSize->setToolTip(QStringLiteral("Pen pressure changes dab size; pressure curves currently use linear interpolation"));

    m_engineMode = new QComboBox(this);
    m_engineMode->addItem(QStringLiteral("Brush"), int(BrushEngineMode::Paint));
    m_engineMode->addItem(QStringLiteral("Smudge"), int(BrushEngineMode::Smudge));
    m_engineMode->setToolTip(QStringLiteral("Paint normally or smudge existing pigment in the active cel"));
    m_smudgeStrength = makePercent(QStringLiteral("smudgeStrength"));
    m_smudgeStrength->setValue(35.0);
    m_smudgeStrength->setToolTip(QStringLiteral("Smudge pigment transfer strength"));
    m_smudgeLength = new QDoubleSpinBox(this);
    m_smudgeLength->setObjectName(QStringLiteral("smudgeLength"));
    m_smudgeLength->setRange(0.1, 5.0);
    m_smudgeLength->setSingleStep(0.1);
    m_smudgeLength->setValue(1.0);
    m_smudgeLength->setToolTip(QStringLiteral("Pickup offset length relative to brush movement"));

    m_smoothingMode = new QComboBox(this);
    m_smoothingMode->setObjectName(QStringLiteral("strokeSmoothingMode"));
    m_smoothingMode->addItem(QStringLiteral("Off · без сглаживания"), int(StrokeSmoothingMode::Off));
    m_smoothingMode->addItem(QStringLiteral("Basic"), int(StrokeSmoothingMode::Basic));
    m_smoothingMode->addItem(QStringLiteral("Stabilizer"), int(StrokeSmoothingMode::Stabilizer));
    m_smoothingMode->addItem(QStringLiteral("Weighted"), int(StrokeSmoothingMode::Weighted));
    m_smoothingMode->setToolTip(QStringLiteral("Off передаёт сырые координаты без задержки и хвоста"));
    m_smoothingStrength = makePercent(QStringLiteral("smoothingStrength"));
    m_smoothingStrength->setValue(50.0);
    m_smoothingDistance = new QDoubleSpinBox(this);
    m_smoothingDistance->setObjectName(QStringLiteral("smoothingDistance"));
    m_smoothingDistance->setRange(1.0, 100.0);
    m_smoothingDistance->setDecimals(0);
    m_smoothingDistance->setSuffix(QStringLiteral(" samples"));
    m_stabilizerDelay = new QDoubleSpinBox(this);
    m_stabilizerDelay->setObjectName(QStringLiteral("stabilizerDelay"));
    m_stabilizerDelay->setRange(0.0, 500.0);
    m_stabilizerDelay->setDecimals(0);
    m_stabilizerDelay->setSuffix(QStringLiteral(" мс"));
    m_finishStabilizedCurve = new QCheckBox(QStringLiteral("Finish Stroke Tail"), this);

    // Блок 10: кривые давления и скорости. Редактора точек нет (см. пояснение в
    // BrushSettingsPanel.h) — есть заготовки в формате `KisCubicCurve`, сила влияния и
    // порог нормировки скорости.
    m_pressureCurve = new QComboBox(this);
    // Подписи — просто пояснения к строке; сама кривая хранится как данные (userData),
    // потому что менять её будет `KisCubicCurve` Krita, а не текст подписи.
    m_pressureCurve->addItem(QStringLiteral("Linear"), QStringLiteral("0,0;1,1;"));
    m_pressureCurve->addItem(QStringLiteral("Soft"), QStringLiteral("0,0;0.5,0.3;1,1;"));
    m_pressureCurve->addItem(QStringLiteral("Hard"), QStringLiteral("0,0;0.5,0.8;1,1;"));
    m_pressureCurve->addItem(QStringLiteral("Threshold"), QStringLiteral("0,0;0.3,0;1,1;"));
    m_pressureCurve->setToolTip(QStringLiteral("Кривая «давление → размер» в формате Krita: "
                                               "пары x,y через ; (0,0;1,1 — линейная)"));

    m_pressureStrength = new QDoubleSpinBox(this);
    m_pressureStrength->setRange(0.0, 1.0);
    m_pressureStrength->setDecimals(2);
    m_pressureStrength->setSingleStep(0.05);
    m_pressureStrength->setToolTip(QStringLiteral("Сила влияния кривой давления (strengthValue Krita)"));

    m_speedCurve = new QComboBox(this);
    m_speedCurve->addItem(QStringLiteral("Linear"), QStringLiteral("0,0;1,1;"));
    m_speedCurve->addItem(QStringLiteral("Faster — thinner"), QStringLiteral("0,1;1,0;"));
    m_speedCurve->addItem(QStringLiteral("Faster — thicker"), QStringLiteral("0,0;1,1;"));
    m_speedCurve->setToolTip(QStringLiteral("Speed-to-size curve"));

    m_speedNorm = new QLineEdit(this);
    m_speedNorm->setToolTip(QStringLiteral("Speed threshold, px/ms"));
    m_speedNorm->setText(QStringLiteral("30"));

    m_speedStrength = new QDoubleSpinBox(this);
    m_speedStrength->setRange(0.0, 1.0);
    m_speedStrength->setDecimals(2);
    m_speedStrength->setSingleStep(0.05);
    m_speedStrength->setToolTip(QStringLiteral("Speed influence strength (0 disables the effect)"));

    auto* saveButton = new QPushButton(QStringLiteral("Save Preset"), this);
    auto* loadButton = new QPushButton(QStringLiteral("Load Preset"), this);

    auto* grid = new QGridLayout;
    grid->setContentsMargins(8, 4, 8, 4);
    grid->addWidget(new QLabel(QStringLiteral("Size:"), this), 0, 0);
    grid->addWidget(m_size, 0, 1);
    grid->addWidget(new QLabel(QStringLiteral("Spacing:"), this), 0, 2);
    grid->addWidget(m_spacingPercent, 0, 3);
    grid->addWidget(m_isotropic, 0, 4);
    grid->addWidget(m_distanceSpacing, 0, 5);
    grid->addWidget(new QLabel(QStringLiteral("Opacity:"), this), 1, 0);
    grid->addWidget(m_opacity, 1, 1);
    grid->addWidget(new QLabel(QStringLiteral("Flow:"), this), 1, 2);
    grid->addWidget(m_flow, 1, 3);
    grid->addWidget(new QLabel(QStringLiteral("Hardness:"), this), 1, 4);
    grid->addWidget(m_hardness, 1, 5);

    grid->addWidget(new QLabel(QStringLiteral("Аэрозоль:"), this), 2, 0);
    grid->addWidget(m_timingEnabled, 2, 1);
    grid->addWidget(m_timingInterval, 2, 2);
    grid->addWidget(m_autoSpacing, 2, 3);
    grid->addWidget(m_autoCoeff, 2, 4);
    grid->addWidget(m_pressureSize, 2, 5);

    grid->addWidget(new QLabel(QStringLiteral("Pressure Curve:"), this), 3, 0);
    grid->addWidget(m_pressureCurve, 3, 1);
    grid->addWidget(m_pressureStrength, 3, 2);
    grid->addWidget(new QLabel(QStringLiteral("Speed Curve:"), this), 3, 3);
    grid->addWidget(m_speedCurve, 3, 4);
    grid->addWidget(m_speedStrength, 3, 5);

    grid->addWidget(new QLabel(QStringLiteral("Speed Threshold:"), this), 4, 0);
    grid->addWidget(m_speedNorm, 4, 1);

    grid->addWidget(new QLabel(QStringLiteral("Brush Mode:"), this), 5, 0);
    grid->addWidget(m_engineMode, 5, 1);
    grid->addWidget(new QLabel(QStringLiteral("Smudge Strength:"), this), 5, 2);
    grid->addWidget(m_smudgeStrength, 5, 3);
    grid->addWidget(new QLabel(QStringLiteral("Длина:"), this), 5, 4);
    grid->addWidget(m_smudgeLength, 5, 5);
    grid->addWidget(new QLabel(QStringLiteral("Smoothing:"), this), 6, 0);
    grid->addWidget(m_smoothingMode, 6, 1, 1, 2);
    grid->addWidget(new QLabel(QStringLiteral("Strength:"), this), 6, 3);
    grid->addWidget(m_smoothingStrength, 6, 4);
    grid->addWidget(new QLabel(QStringLiteral("Window:"), this), 7, 0);
    grid->addWidget(m_smoothingDistance, 7, 1);
    grid->addWidget(new QLabel(QStringLiteral("Delay:"), this), 7, 2);
    grid->addWidget(m_stabilizerDelay, 7, 3);
    grid->addWidget(m_finishStabilizedCurve, 7, 4, 1, 2);

    auto* buttons = new QHBoxLayout;
    buttons->addWidget(saveButton);
    buttons->addWidget(loadButton);
    buttons->addStretch(1);
    grid->addLayout(buttons, 8, 0, 1, 6);

    m_effective = new QLabel(this);
    m_effective->setTextInteractionFlags(Qt::TextSelectableByMouse);
    grid->addWidget(m_effective, 9, 0, 1, 6);

    setLayout(grid);
    setObjectName(QStringLiteral("brushSettingsPanel"));

    connect(m_size, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_spacingPercent, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_opacity, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_flow, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_hardness, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_autoCoeff, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_timingInterval, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_isotropic, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_distanceSpacing, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_autoSpacing, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_timingEnabled, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_pressureSize, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_engineMode, &QComboBox::currentIndexChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_smudgeStrength, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_smudgeLength, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_smoothingMode, &QComboBox::currentIndexChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_smoothingStrength, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_smoothingDistance, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_stabilizerDelay, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_finishStabilizedCurve, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_pressureCurve, &QComboBox::currentIndexChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_pressureStrength, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_speedCurve, &QComboBox::currentIndexChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_speedStrength, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_speedNorm, &QLineEdit::editingFinished, this, &BrushSettingsPanel::onControlsChanged);
    connect(saveButton, &QPushButton::clicked, this, &BrushSettingsPanel::onSavePreset);
    connect(loadButton, &QPushButton::clicked, this, &BrushSettingsPanel::onLoadPreset);

    syncControlsFromPreset();
}

void BrushSettingsPanel::setPreset(const BrushPreset& preset) {
    m_preset = preset;
    syncControlsFromPreset();
}

void BrushSettingsPanel::setCurveCombo(QComboBox* combo, QString& extra, const QString& curve) {
    const int index = combo->findData(curve);
    if (index >= 0) {
        // Кривая есть среди заготовок: временный пункт (если был) убираем.
        if (!extra.isEmpty()) {
            const int stale = combo->findData(extra);
            if (stale >= 0 && stale != index) combo->removeItem(stale);
            extra.clear();
        }
        combo->setCurrentIndex(index);
        return;
    }

    // Нестандартная кривая: один пункт, который переиспользуется при следующих синках.
    if (extra != curve) {
        if (!extra.isEmpty()) {
            const int stale = combo->findData(extra);
            if (stale >= 0) combo->removeItem(stale);
        }
        combo->addItem(curve, curve);
        extra = curve;
    }
    combo->setCurrentIndex(combo->findData(curve));
}

void BrushSettingsPanel::syncControlsFromPreset() {
    m_updating = true;
    const BrushSpacingSettings& s = m_preset.settings();
    m_size->setValue(s.dabWidth);
    m_spacingPercent->setValue(s.spacingValue * 100.0);
    m_opacity->setValue(s.opacity * 100.0);
    m_flow->setValue(s.flow * 100.0);
    m_hardness->setValue(s.hardness * 100.0);
    m_isotropic->setChecked(s.isotropicSpacing);
    m_distanceSpacing->setChecked(s.distanceSpacingEnabled);
    m_autoSpacing->setChecked(s.autoSpacingActive);
    m_autoCoeff->setValue(s.autoSpacingCoeff);
    m_timingEnabled->setChecked(s.timingEnabled);
    m_timingInterval->setValue(s.timingIntervalMs);
    m_pressureSize->setChecked(s.pressureControlsSize);
    m_engineMode->setCurrentIndex(m_engineMode->findData(int(s.engineMode)));
    m_smudgeStrength->setValue(s.smudgeStrength * 100.0);
    m_smudgeLength->setValue(s.smudgeLength);
    m_smoothingMode->setCurrentIndex(m_smoothingMode->findData(int(s.smoothingMode)));
    m_smoothingStrength->setValue(s.smoothingStrength * 100.0);
    m_smoothingDistance->setValue(s.smoothingDistance);
    m_stabilizerDelay->setValue(s.stabilizerDelayMs);
    m_finishStabilizedCurve->setChecked(s.finishStabilizedCurve);
    // Блок 10: кривые. Если в пресете нестандартная строка кривой (например, из файла
    // другого автора), временно показываем её как один пункт списка — ровно один, иначе
    // каждый синк добавлял бы новый и список рос бы бесконечно.
    setCurveCombo(m_pressureCurve, m_pressureExtraCurve, s.pressureSizeCurve);
    m_pressureStrength->setValue(s.pressureSizeStrength);

    setCurveCombo(m_speedCurve, m_speedExtraCurve, s.speedSizeCurve);
    m_speedStrength->setValue(s.speedSizeStrength);
    m_speedNorm->setText(QString::number(s.speedNormValue));
    m_updating = false;
    updateEffectiveLabels();
}

void BrushSettingsPanel::onControlsChanged() {
    if (m_updating) return;

    BrushSpacingSettings s = m_preset.settings();
    s.dabWidth = m_size->value();
    s.dabHeight = m_size->value();
    s.spacingValue = m_spacingPercent->value() / 100.0;
    s.opacity = m_opacity->value() / 100.0;
    s.flow = m_flow->value() / 100.0;
    s.hardness = m_hardness->value() / 100.0;
    s.isotropicSpacing = m_isotropic->isChecked();
    s.distanceSpacingEnabled = m_distanceSpacing->isChecked();
    s.autoSpacingActive = m_autoSpacing->isChecked();
    s.autoSpacingCoeff = m_autoCoeff->value();
    s.timingEnabled = m_timingEnabled->isChecked();
    s.timingIntervalMs = m_timingInterval->value();
    s.pressureControlsSize = m_pressureSize->isChecked();
    s.engineMode = static_cast<BrushEngineMode>(m_engineMode->currentData().toInt());
    s.smudgeStrength = m_smudgeStrength->value() / 100.0;
    s.smudgeLength = m_smudgeLength->value();
    s.smoothingMode = static_cast<StrokeSmoothingMode>(m_smoothingMode->currentData().toInt());
    s.smoothingStrength = m_smoothingStrength->value() / 100.0;
    s.smoothingDistance = m_smoothingDistance->value();
    s.stabilizerDelayMs = m_stabilizerDelay->value();
    s.finishStabilizedCurve = m_finishStabilizedCurve->isChecked();
    s.pressureSizeCurve = m_pressureCurve->currentData().toString();
    s.pressureSizeStrength = m_pressureStrength->value();
    s.speedSizeCurve = m_speedCurve->currentData().toString();
    s.speedSizeStrength = m_speedStrength->value();
    bool normOk = false;
    const qreal normValue = m_speedNorm->text().toDouble(&normOk);
    if (normOk && normValue > 0.0) s.speedNormValue = normValue;

    m_preset = BrushPreset(s);
    updateEffectiveLabels();
    emit presetChanged(m_preset);
}

void BrushSettingsPanel::updateEffectiveLabels() {
    const BrushSpacingSettings& s = m_preset.settings();
    const QPointF spacing = m_preset.spacing(KisPaintInformation(QPointF(), 1.0)).distanceSpacing();
    QString text = QStringLiteral("Effective spacing: %1 × %2 px").arg(spacing.x(), 0, 'f', 2).arg(spacing.y(), 0, 'f', 2);
    if (s.autoSpacingActive) {
        text += QStringLiteral(" (авто, коэффициент %1)").arg(s.autoSpacingCoeff, 0, 'f', 2);
    }
    if (s.timingEnabled) {
        text += QStringLiteral(" · аэрозоль %1 мс").arg(s.timingIntervalMs, 0, 'f', 0);
    }
    if (!s.distanceSpacingEnabled) {
        text += QStringLiteral(" · шаг по расстоянию выключен");
    }
    m_effective->setText(text);
}

void BrushSettingsPanel::onSavePreset() {
    const QString dir = defaultPresetDir();
    QDir().mkpath(dir);
    const QString path = QFileDialog::getSaveFileName(
        this, QStringLiteral("Save Brush Preset"), dir + QStringLiteral("/vibetoon-brush.vtbrush"),
        QStringLiteral("Brush Preset (*.vtbrush)"));
    if (path.isEmpty()) return;
    if (m_preset.saveToFile(path)) {
        emit statusMessage(QStringLiteral("Preset saved: %1").arg(path));
    } else {
        emit statusMessage(QStringLiteral("Failed to save preset: %1").arg(path));
    }
}

void BrushSettingsPanel::onLoadPreset() {
    const QString dir = defaultPresetDir();
    const QString path = QFileDialog::getOpenFileName(
        this, QStringLiteral("Load Brush Preset"), dir, QStringLiteral("Brush Preset (*.vtbrush)"));
    if (path.isEmpty()) return;
    BrushPreset loaded = m_preset;
    if (loaded.loadFromFile(path)) {
        setPreset(loaded);
        emit presetChanged(m_preset);
        emit statusMessage(QStringLiteral("Preset loaded: %1").arg(path));
    } else {
        emit statusMessage(QStringLiteral("Failed to read preset: %1").arg(path));
    }
}

}  // namespace vt
