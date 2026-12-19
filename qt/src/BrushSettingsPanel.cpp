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
    m_name = new QLineEdit(this);
    m_name->setPlaceholderText(QStringLiteral("Имя пресета"));
    m_tool = new QComboBox(this);
    m_tool->addItem(QStringLiteral("Кисть"), QStringLiteral("BRUSH"));
    m_tool->addItem(QStringLiteral("Маркер"), QStringLiteral("MARKER"));
    m_tool->addItem(QStringLiteral("Ластик"), QStringLiteral("ERASER"));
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

    auto makePercent = [this](const QString& name) {
        auto* box = new QDoubleSpinBox(this);
        box->setObjectName(name);
        box->setRange(0.0, 100.0);
        box->setDecimals(0);
        box->setSuffix(QStringLiteral(" %"));
        return box;
    };
    m_opacity = makePercent(QStringLiteral("brushOpacity"));
    m_opacity->setToolTip(QStringLiteral("Общая непрозрачность кисти"));
    m_flow = makePercent(QStringLiteral("brushFlow"));
    m_flow->setToolTip(QStringLiteral("Плотность каждого оттиска; при малом шаге повторные оттиски накапливаются"));
    m_hardness = makePercent(QStringLiteral("brushHardness"));
    m_hardness->setToolTip(QStringLiteral("Жёсткость круглого оттиска: 0 — мягкий, 100 — жёсткий"));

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
    m_pressureSize->setToolTip(QStringLiteral("Давление меняет размер оттиска по кривой"));
    m_stabilizer = new QCheckBox(QStringLiteral("Стабилизатор"), this);
    m_stabilizer->setToolTip(QStringLiteral("Включает сэмплер и сглаживание точек пера"));
    m_stabilizerStrength = makePercent(QStringLiteral("brushStabilizerStrength"));
    m_stabilizerStrength->setToolTip(QStringLiteral("Сила сглаживания стабилизатора"));
    m_pressureOpacity = makePercent(QStringLiteral("brushPressureOpacity"));
    m_pressureOpacity->setToolTip(QStringLiteral("Сила влияния давления на прозрачность (общий формат .vtbrush)"));
    m_strokeInterpolation = new QComboBox(this);
    m_strokeInterpolation->addItem(QStringLiteral("Off"), QStringLiteral("OFF"));
    m_strokeInterpolation->addItem(QStringLiteral("Soft"), QStringLiteral("SOFT"));
    m_strokeInterpolation->addItem(QStringLiteral("Strong"), QStringLiteral("STRONG"));
    m_strokeInterpolation->setToolTip(QStringLiteral("Квадратичная B-spline интерполяция редких событий пера"));
    m_taper = new QCheckBox(QStringLiteral("Taper"), this);
    m_taper->setToolTip(QStringLiteral("Сужение начала и конца мазка; финальный проход атомарно входит в Undo"));
    auto makePixels = [this](const QString& name) {
        auto* box = new QDoubleSpinBox(this);
        box->setObjectName(name);
        box->setRange(0.0, 512.0);
        box->setDecimals(1);
        box->setSuffix(QStringLiteral(" px"));
        return box;
    };
    m_taperEntry = makePixels(QStringLiteral("brushTaperEntry"));
    m_taperEntry->setToolTip(QStringLiteral("Длина сужения начала мазка"));
    m_taperExit = makePixels(QStringLiteral("brushTaperExit"));
    m_taperExit->setToolTip(QStringLiteral("Длина сужения конца мазка"));
    m_taperStrength = makePercent(QStringLiteral("brushTaperStrength"));
    m_taperStrength->setToolTip(QStringLiteral("Сила сужения кончиков мазка"));

    // Блок 10: кривые давления и скорости. Редактора точек нет (см. пояснение в
    // BrushSettingsPanel.h) — есть заготовки в формате `KisCubicCurve`, сила влияния и
    // порог нормировки скорости.
    m_pressureCurve = new QComboBox(this);
    // Подписи — просто пояснения к строке; сама кривая хранится как данные (userData),
    // потому что менять её будет `KisCubicCurve` Krita, а не текст подписи.
    m_pressureCurve->addItem(QStringLiteral("линейная"), QStringLiteral("0,0;1,1;"));
    m_pressureCurve->addItem(QStringLiteral("мягкая"), QStringLiteral("0,0;0.5,0.3;1,1;"));
    m_pressureCurve->addItem(QStringLiteral("жёсткая"), QStringLiteral("0,0;0.5,0.8;1,1;"));
    m_pressureCurve->addItem(QStringLiteral("порог"), QStringLiteral("0,0;0.3,0;1,1;"));
    m_pressureCurve->setToolTip(QStringLiteral("Кривая «давление → размер» в формате Krita: "
                                               "пары x,y через ; (0,0;1,1 — линейная)"));

    m_pressureStrength = new QDoubleSpinBox(this);
    m_pressureStrength->setRange(0.0, 1.0);
    m_pressureStrength->setDecimals(2);
    m_pressureStrength->setSingleStep(0.05);
    m_pressureStrength->setToolTip(QStringLiteral("Сила влияния кривой давления (strengthValue Krita)"));

    m_speedCurve = new QComboBox(this);
    m_speedCurve->addItem(QStringLiteral("линейная"), QStringLiteral("0,0;1,1;"));
    m_speedCurve->addItem(QStringLiteral("быстрее — тоньше"), QStringLiteral("0,1;1,0;"));
    m_speedCurve->addItem(QStringLiteral("быстрее — толще"), QStringLiteral("0,0;1,1;"));
    m_speedCurve->setToolTip(QStringLiteral("Кривая «скорость → размер» (сенсор speed Krita)"));

    m_speedNorm = new QLineEdit(this);
    m_speedNorm->setToolTip(QStringLiteral("Порог скорости, px/мс (в Krita — maxAllowedSpeedValue = 30)"));
    m_speedNorm->setText(QStringLiteral("30"));

    m_speedStrength = new QDoubleSpinBox(this);
    m_speedStrength->setRange(0.0, 1.0);
    m_speedStrength->setDecimals(2);
    m_speedStrength->setSingleStep(0.05);
    m_speedStrength->setToolTip(QStringLiteral("Сила влияния скорости (0 — выключено, как в Блоке 3)"));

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
    grid->addWidget(new QLabel(QStringLiteral("Непрозрачность:"), this), 1, 0);
    grid->addWidget(m_opacity, 1, 1);
    grid->addWidget(new QLabel(QStringLiteral("Поток:"), this), 1, 2);
    grid->addWidget(m_flow, 1, 3);
    grid->addWidget(new QLabel(QStringLiteral("Жёсткость:"), this), 1, 4);
    grid->addWidget(m_hardness, 1, 5);

    grid->addWidget(new QLabel(QStringLiteral("Аэрозоль:"), this), 2, 0);
    grid->addWidget(m_timingEnabled, 2, 1);
    grid->addWidget(m_timingInterval, 2, 2);
    grid->addWidget(m_autoSpacing, 2, 3);
    grid->addWidget(m_autoCoeff, 2, 4);
    grid->addWidget(m_pressureSize, 2, 5);

    grid->addWidget(new QLabel(QStringLiteral("Кривая давления:"), this), 3, 0);
    grid->addWidget(m_pressureCurve, 3, 1);
    grid->addWidget(m_pressureStrength, 3, 2);
    grid->addWidget(new QLabel(QStringLiteral("Кривая скорости:"), this), 3, 3);
    grid->addWidget(m_speedCurve, 3, 4);
    grid->addWidget(m_speedStrength, 3, 5);

    grid->addWidget(new QLabel(QStringLiteral("Порог скорости:"), this), 4, 0);
    grid->addWidget(m_speedNorm, 4, 1);
    grid->addWidget(m_stabilizer, 4, 2);
    grid->addWidget(m_stabilizerStrength, 4, 3);
    grid->addWidget(new QLabel(QStringLiteral("Давление → альфа:"), this), 4, 4);
    grid->addWidget(m_pressureOpacity, 4, 5);

    grid->addWidget(new QLabel(QStringLiteral("Имя / инструмент:"), this), 5, 0);
    grid->addWidget(m_name, 5, 1, 1, 3);
    grid->addWidget(m_tool, 5, 4, 1, 2);
    grid->addWidget(new QLabel(QStringLiteral("Интерполяция:"), this), 6, 0);
    grid->addWidget(m_strokeInterpolation, 6, 1);
    grid->addWidget(m_taper, 6, 2);
    grid->addWidget(m_taperEntry, 6, 3);
    grid->addWidget(m_taperExit, 6, 4);
    grid->addWidget(m_taperStrength, 6, 5);

    auto* buttons = new QHBoxLayout;
    buttons->addWidget(saveButton);
    buttons->addWidget(loadButton);
    buttons->addStretch(1);
    grid->addLayout(buttons, 7, 0, 1, 6);

    m_effective = new QLabel(this);
    m_effective->setTextInteractionFlags(Qt::TextSelectableByMouse);
    grid->addWidget(m_effective, 8, 0, 1, 6);

    setLayout(grid);
    setObjectName(QStringLiteral("brushSettingsPanel"));

    connect(m_name, &QLineEdit::editingFinished, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_tool, &QComboBox::currentTextChanged, this, &BrushSettingsPanel::onControlsChanged);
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
    connect(m_stabilizer, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_stabilizerStrength, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_pressureOpacity, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_strokeInterpolation, &QComboBox::currentIndexChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_taper, &QCheckBox::toggled, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_taperEntry, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_taperExit, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
    connect(m_taperStrength, &QDoubleSpinBox::valueChanged, this, &BrushSettingsPanel::onControlsChanged);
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
    m_name->setText(s.name);
    m_tool->setCurrentIndex(qMax(0, m_tool->findData(s.tool)));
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
    m_stabilizer->setChecked(s.stabilizerEnabled);
    m_stabilizerStrength->setValue(s.stabilizerStrength * 100.0);
    m_pressureOpacity->setValue(s.pressureOpacityStrength * 100.0);
    m_strokeInterpolation->setCurrentIndex(qMax(0, m_strokeInterpolation->findData(s.interpolation)));
    m_taper->setChecked(s.taperEnabled);
    m_taperEntry->setValue(s.taperEntryLength);
    m_taperExit->setValue(s.taperExitLength);
    m_taperStrength->setValue(s.taperStrength * 100.0);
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
    s.name = m_name->text();
    s.tool = m_tool->currentData().toString();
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
    s.stabilizerEnabled = m_stabilizer->isChecked();
    s.stabilizerStrength = m_stabilizerStrength->value() / 100.0;
    s.pressureOpacityStrength = m_pressureOpacity->value() / 100.0;
    s.interpolation = m_strokeInterpolation->currentData().toString();
    s.taperEnabled = m_taper->isChecked();
    s.taperEntryLength = m_taperEntry->value();
    s.taperExitLength = m_taperExit->value();
    s.taperStrength = m_taperStrength->value() / 100.0;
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
        const auto& settings = m_preset.settings();
        const bool unsupportedDynamics = settings.tiltSizeStrength > 0.0;
        QString message = QStringLiteral("Пресет загружен: %1").arg(path);
        if (unsupportedDynamics) {
            message += QStringLiteral(" · tilt_size сохранён в общем формате, но QTabletEvent tilt ещё не подключён к оттиску");
        }
        emit statusMessage(message);
    } else {
        emit statusMessage(QStringLiteral("Не удалось прочитать пресет: %1").arg(path));
    }
}

}  // namespace vt
