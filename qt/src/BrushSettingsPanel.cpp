#include "BrushSettingsPanel.h"

#include <QCheckBox>
#include <QDir>
#include <QDoubleSpinBox>
#include <QFileDialog>
#include <QGridLayout>
#include <QHBoxLayout>
#include <QLabel>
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
    m_size->setRange(1.0, 500.0);
    m_size->setDecimals(1);
    m_size->setSuffix(QStringLiteral(" px"));
    m_size->setToolTip(QStringLiteral("Размер оттиска (в Krita — диаметр маски кисти)"));

    m_spacingPercent = new QDoubleSpinBox(this);
    m_spacingPercent->setRange(1.0, 500.0);
    m_spacingPercent->setDecimals(1);
    m_spacingPercent->setSuffix(QStringLiteral(" %"));
    m_spacingPercent->setToolTip(QStringLiteral("Шаг оттисков в долях размера (Krita: Spacing/Value)"));

    m_isotropic = new QCheckBox(QStringLiteral("Изотропный"), this);
    m_isotropic->setToolTip(QStringLiteral("Один шаг на обе оси (Spacing/Isotropic); иначе ширина и высота считаются отдельно"));

    m_distanceSpacing = new QCheckBox(QStringLiteral("Шаг по расстоянию"), this);
    m_distanceSpacing->setToolTip(QStringLiteral("Выключено — оттиск на каждое событие пера, как у Krita без distance-spacing"));

    m_autoSpacing = new QCheckBox(QStringLiteral("Авто-спейсинг"), this);
    m_autoCoeff = new QDoubleSpinBox(this);
    m_autoCoeff->setRange(0.01, 20.0);
    m_autoCoeff->setDecimals(2);
    m_autoCoeff->setToolTip(QStringLiteral("Коэффициент авто-спейсинга (calcAutoSpacing() из Krita)"));

    m_timingEnabled = new QCheckBox(QStringLiteral("Аэрозоль"), this);
    m_timingInterval = new QDoubleSpinBox(this);
    m_timingInterval->setRange(1.0, 5000.0);
    m_timingInterval->setDecimals(0);
    m_timingInterval->setSuffix(QStringLiteral(" мс"));
    m_timingInterval->setToolTip(QStringLiteral("Интервальный спейсинг: оттиски по времени, даже если перо стоит"));

    m_pressureSize = new QCheckBox(QStringLiteral("Размер от давления"), this);
    m_pressureSize->setToolTip(QStringLiteral("Давление меняет размер оттиска (кривые Krita — Блок 7, пока линейно)"));

    auto* saveButton = new QPushButton(QStringLiteral("Сохранить пресет"), this);
    auto* loadButton = new QPushButton(QStringLiteral("Загрузить пресет"), this);

    auto* grid = new QGridLayout;
    grid->setContentsMargins(8, 4, 8, 4);
    grid->addWidget(new QLabel(QStringLiteral("Размер:"), this), 0, 0);
    grid->addWidget(m_size, 0, 1);
    grid->addWidget(new QLabel(QStringLiteral("Шаг:"), this), 0, 2);
    grid->addWidget(m_spacingPercent, 0, 3);
    grid->addWidget(m_isotropic, 0, 4);
    grid->addWidget(m_distanceSpacing, 0, 5);

    grid->addWidget(new QLabel(QStringLiteral("Аэрозоль:"), this), 1, 0);
    grid->addWidget(m_timingEnabled, 1, 1);
    grid->addWidget(m_timingInterval, 1, 2);
    grid->addWidget(m_autoSpacing, 1, 3);
    grid->addWidget(m_autoCoeff, 1, 4);
    grid->addWidget(m_pressureSize, 1, 5);

    auto* buttons = new QHBoxLayout;
    buttons->addWidget(saveButton);
    buttons->addWidget(loadButton);
    buttons->addStretch(1);
    grid->addLayout(buttons, 2, 0, 1, 6);

    m_effective = new QLabel(this);
    m_effective->setTextInteractionFlags(Qt::TextSelectableByMouse);
    grid->addWidget(m_effective, 3, 0, 1, 6);

    setLayout(grid);
    setObjectName(QStringLiteral("brushSettingsPanel"));

    connect(m_size, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_spacingPercent, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_autoCoeff, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_timingInterval, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_isotropic, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_distanceSpacing, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_autoSpacing, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_timingEnabled, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_pressureSize, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(saveButton, &QPushButton::clicked, this, &BrushSettingsPanel::onSavePreset);
    connect(loadButton, &QPushButton::clicked, this, &BrushSettingsPanel::onLoadPreset);

    syncControlsFromPreset();
}

void BrushSettingsPanel::setPreset(const BrushPreset& preset) {
    m_preset = preset;
    syncControlsFromPreset();
}

void BrushSettingsPanel::syncControlsFromPreset() {
    m_updating = true;
    const BrushSpacingSettings& s = m_preset.settings();
    m_size->setValue(s.dabWidth);
    m_spacingPercent->setValue(s.spacingValue * 100.0);
    m_isotropic->setChecked(s.isotropicSpacing);
    m_distanceSpacing->setChecked(s.distanceSpacingEnabled);
    m_autoSpacing->setChecked(s.autoSpacingActive);
    m_autoCoeff->setValue(s.autoSpacingCoeff);
    m_timingEnabled->setChecked(s.timingEnabled);
    m_timingInterval->setValue(s.timingIntervalMs);
    m_pressureSize->setChecked(s.pressureControlsSize);
    m_updating = false;
    updateEffectiveLabels();
}

void BrushSettingsPanel::onControlsChanged() {
    if (m_updating) return;

    BrushSpacingSettings s = m_preset.settings();
    s.dabWidth = m_size->value();
    s.dabHeight = m_size->value();
    s.spacingValue = m_spacingPercent->value() / 100.0;
    s.isotropicSpacing = m_isotropic->isChecked();
    s.distanceSpacingEnabled = m_distanceSpacing->isChecked();
    s.autoSpacingActive = m_autoSpacing->isChecked();
    s.autoSpacingCoeff = m_autoCoeff->value();
    s.timingEnabled = m_timingEnabled->isChecked();
    s.timingIntervalMs = m_timingInterval->value();
    s.pressureControlsSize = m_pressureSize->isChecked();

    m_preset = BrushPreset(s);
    updateEffectiveLabels();
    emit presetChanged(m_preset);
}

void BrushSettingsPanel::updateEffectiveLabels() {
    const BrushSpacingSettings& s = m_preset.settings();
    const QPointF spacing = m_preset.spacing(KisPaintInformation(QPointF(), 1.0)).distanceSpacing();
    QString text = QStringLiteral("Эффективный шаг: %1 × %2 px").arg(spacing.x(), 0, 'f', 2).arg(spacing.y(), 0, 'f', 2);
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
        this, QStringLiteral("Сохранить пресет кисти"), dir + QStringLiteral("/vibetoon-brush.vtbrush"),
        QStringLiteral("Пресет кисти (*.vtbrush)"));
    if (path.isEmpty()) return;
    if (m_preset.saveToFile(path)) {
        emit statusMessage(QStringLiteral("Пресет сохранён: %1").arg(path));
    } else {
        emit statusMessage(QStringLiteral("Не удалось сохранить пресет: %1").arg(path));
    }
}

void BrushSettingsPanel::onLoadPreset() {
    const QString dir = defaultPresetDir();
    const QString path = QFileDialog::getOpenFileName(
        this, QStringLiteral("Загрузить пресет кисти"), dir, QStringLiteral("Пресет кисти (*.vtbrush)"));
    if (path.isEmpty()) return;
    BrushPreset loaded = m_preset;
    if (loaded.loadFromFile(path)) {
        setPreset(loaded);
        emit presetChanged(m_preset);
        emit statusMessage(QStringLiteral("Пресет загружен: %1").arg(path));
    } else {
        emit statusMessage(QStringLiteral("Не удалось прочитать пресет: %1").arg(path));
    }
}

}  // namespace vt
