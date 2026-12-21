#include "BrushPreset.h"

#include <QFile>
#include <QTextStream>
#include <QXmlStreamReader>
#include <QXmlStreamWriter>

#include <algorithm>
#include <cmath>

#include "kis_paintop_utils.h"

namespace vt {

namespace {

qreal clampPressure(qreal pressure) {
    if (!std::isfinite(pressure)) return 1.0;
    return std::clamp(pressure, qreal(0.0), qreal(1.0));
}

qreal sanitizePositive(qreal value, qreal fallback) {
    return (std::isfinite(value) && value > 0.0) ? value : fallback;
}

}  // namespace

BrushPreset::BrushPreset() {
    // Опции кривых собираются сразу: без этого у пресета по умолчанию не было бы активных
    // сенсоров, и `pressureScale()` игнорировал бы давление (поведение Блока 3 сломалось бы).
    rebuildCurveOptions();
}

BrushPreset::BrushPreset(const BrushSpacingSettings& settings) : m_settings(settings) {
    setSettings(settings);
}

void BrushPreset::setSettings(const BrushSpacingSettings& settings) {
    m_settings = settings;
    m_settings.dabWidth = sanitizePositive(m_settings.dabWidth, 20.0);
    m_settings.dabHeight = sanitizePositive(m_settings.dabHeight, m_settings.dabWidth);
    m_settings.opacity = std::clamp(std::isfinite(m_settings.opacity) ? m_settings.opacity : qreal(1.0), qreal(0.0), qreal(1.0));
    m_settings.flow = std::clamp(std::isfinite(m_settings.flow) ? m_settings.flow : qreal(1.0), qreal(0.0), qreal(1.0));
    m_settings.hardness = std::clamp(std::isfinite(m_settings.hardness) ? m_settings.hardness : qreal(0.6), qreal(0.0), qreal(1.0));
    m_settings.smudgeStrength = std::clamp(std::isfinite(m_settings.smudgeStrength)
        ? m_settings.smudgeStrength : qreal(0.35), qreal(0.0), qreal(1.0));
    m_settings.smudgeLength = std::clamp(std::isfinite(m_settings.smudgeLength)
        ? m_settings.smudgeLength : qreal(1.0), qreal(0.1), qreal(5.0));
    m_settings.smoothingStrength = std::clamp(std::isfinite(m_settings.smoothingStrength)
        ? m_settings.smoothingStrength : qreal(0.5), qreal(0.0), qreal(1.0));
    m_settings.smoothingDistance = std::clamp(std::isfinite(m_settings.smoothingDistance)
        ? m_settings.smoothingDistance : qreal(8.0), qreal(1.0), qreal(100.0));
    m_settings.stabilizerDelayMs = std::clamp(std::isfinite(m_settings.stabilizerDelayMs)
        ? m_settings.stabilizerDelayMs : qreal(20.0), qreal(0.0), qreal(500.0));
    if (m_settings.smoothingMode != StrokeSmoothingMode::Off &&
        m_settings.smoothingMode != StrokeSmoothingMode::Basic &&
        m_settings.smoothingMode != StrokeSmoothingMode::Stabilizer &&
        m_settings.smoothingMode != StrokeSmoothingMode::Weighted)
        m_settings.smoothingMode = StrokeSmoothingMode::Off;
    if (m_settings.engineMode != BrushEngineMode::Paint && m_settings.engineMode != BrushEngineMode::Smudge)
        m_settings.engineMode = BrushEngineMode::Paint;
    if (!std::isfinite(m_settings.spacingValue) || m_settings.spacingValue < 0.0) {
        m_settings.spacingValue = 0.10;
    }
    m_settings.autoSpacingCoeff = sanitizePositive(m_settings.autoSpacingCoeff, 1.0);
    m_settings.spacingUpdateIntervalMs = sanitizePositive(m_settings.spacingUpdateIntervalMs, 50.0);
    m_settings.timingIntervalMs = sanitizePositive(m_settings.timingIntervalMs, 20.0);
    if (m_settings.timingIntervalMs >= LONG_TIME) m_settings.timingIntervalMs = LONG_TIME;
    m_settings.minPressureScale = std::clamp(
        std::isfinite(m_settings.minPressureScale) ? m_settings.minPressureScale : qreal(0.0),
        qreal(0.0), qreal(1.0));
    // Блок 10: кривые — часть настроек, поэтому собираем опции заново (как paintop Krita
    // пересоздаёт `KisCurveOption` при загрузке пресета).
    m_settings.pressureSizeStrength = std::clamp(
        std::isfinite(m_settings.pressureSizeStrength) ? m_settings.pressureSizeStrength : qreal(1.0),
        qreal(0.0), qreal(1.0));
    m_settings.speedSizeStrength = std::clamp(
        std::isfinite(m_settings.speedSizeStrength) ? m_settings.speedSizeStrength : qreal(0.0),
        qreal(0.0), qreal(1.0));
    m_settings.speedNormValue = sanitizePositive(m_settings.speedNormValue, 30.0);
    if (!std::isfinite(m_settings.pressureSizeMin)) m_settings.pressureSizeMin = 0.0;
    if (!std::isfinite(m_settings.pressureSizeMax)) m_settings.pressureSizeMax = 1.0;
    if (m_settings.pressureSizeMax < m_settings.pressureSizeMin) {
        std::swap(m_settings.pressureSizeMin, m_settings.pressureSizeMax);
    }
    rebuildCurveOptions();
}

void BrushPreset::rebuildCurveOptions() {
    // Опция «давление → размер»: одна и та же математика Krita (`KisCurveOption`),
    // границы — из настроек, кривая — из строки пресета.
    m_pressureOption.setValueRange(m_settings.pressureSizeMin, m_settings.pressureSizeMax);
    m_pressureOption.setStrengthValue(m_settings.pressureSizeStrength);
    m_pressureOption.setChecked(m_settings.pressureControlsSize);
    m_pressureOption.setUseSameCurve(true);
    m_pressureOption.setCommonCurve(KisCubicCurve(m_settings.pressureSizeCurve));
    m_pressureOption.setActiveSensors({QString::fromLatin1(sensor_id::Pressure)});

    // Опция «скорость → размер»: сенсор `speed` отдаёт px/мс; чтобы получить 0..1,
    // нормируем по `speedNormValue` — как `qMin(1.0, speed / maxAllowedSpeedValue)`
    // в `KisPaintingInformationBuilder` Krita.
    m_speedOption.setValueRange(m_settings.pressureSizeMin, m_settings.pressureSizeMax);
    m_speedOption.setStrengthValue(m_settings.speedSizeStrength);
    m_speedOption.setChecked(m_settings.speedSizeStrength > 0.0);
    m_speedOption.setUseSameCurve(true);
    m_speedOption.setCommonCurve(KisCubicCurve(m_settings.speedSizeCurve));
    m_speedOption.setActiveSensors({QString::fromLatin1(sensor_id::Speed)});
}

void BrushPreset::setPressureSizeCurve(const QString& curveString) {
    // Пустая строка в Krita означает «кривой нет» и подставляет identity — `KisCubicCurve`
    // со строкой из одного пробела даёт как раз пару (0,0),(1,1).
    m_settings.pressureSizeCurve = curveString.isEmpty() ? QStringLiteral("0,0;1,1;") : curveString;
    rebuildCurveOptions();
}

void BrushPreset::setSpeedSizeCurve(const QString& curveString) {
    m_settings.speedSizeCurve = curveString.isEmpty() ? QStringLiteral("0,0;1,1;") : curveString;
    rebuildCurveOptions();
}

void BrushPreset::setDabSize(qreal widthPx, qreal heightPx) {
    m_settings.dabWidth = sanitizePositive(widthPx, m_settings.dabWidth);
    m_settings.dabHeight = heightPx < 0.0 ? m_settings.dabWidth : sanitizePositive(heightPx, m_settings.dabWidth);
}

void BrushPreset::setSpacingValue(qreal fraction) {
    if (!std::isfinite(fraction) || fraction < 0.0) return;
    m_settings.spacingValue = fraction;
}

void BrushPreset::setIsotropicSpacing(bool on) { m_settings.isotropicSpacing = on; }

void BrushPreset::setDistanceSpacingEnabled(bool on) { m_settings.distanceSpacingEnabled = on; }

void BrushPreset::setAutoSpacing(bool active, qreal coeff) {
    m_settings.autoSpacingActive = active;
    m_settings.autoSpacingCoeff = sanitizePositive(coeff, 1.0);
}

void BrushPreset::setTiming(bool enabled, qreal intervalMs) {
    m_settings.timingEnabled = enabled;
    m_settings.timingIntervalMs = sanitizePositive(intervalMs, 20.0);
}

void BrushPreset::setUseSpacingUpdates(bool on, qreal intervalMs) {
    m_settings.useSpacingUpdates = on;
    m_settings.spacingUpdateIntervalMs = sanitizePositive(intervalMs, 50.0);
}

void BrushPreset::setPressureControlsSize(bool on, qreal minScale) {
    m_settings.pressureControlsSize = on;
    m_settings.minPressureScale = std::clamp(
        std::isfinite(minScale) ? minScale : qreal(0.0), qreal(0.0), qreal(1.0));
    rebuildCurveOptions();
}

qreal BrushPreset::pressureScale(const KisPaintInformation& info) const {
    qreal scale = 1.0;

    // Давление планшета может прийти NaN/вне [0,1]. Сенсор `KisCurveOption` читает
    // `info.pressure()` как есть, а `qBound(min, NaN * ..., max)` в Qt возвращает **min**
    // (обе проверки с NaN ложны) — то есть оттиск схлопывался бы в минимальный. Поэтому
    // считаем по «вычищенной» копии, где давление уже зажато в 0..1.
    const qreal pressure = clampPressure(info.pressure());
    KisPaintInformation pressureInfo = info;
    pressureInfo.setPressure(pressure);

    // --- давление ---------------------------------------------------------------------
    if (m_settings.pressureControlsSize) {
        const qreal p = pressure;

        // Блок 10: значение кривой давления — это `sizeLikeValue()` опции Krita, то есть
        // qBound(min, strength * curve(pressure), max). Дальше оно линейно отображается в
        // масштаб размера: при 0 — `minPressureScale`, при 1 — полный размер.
        // Для прямой `0,0;1,1;` и strength = 1 получается ровно прежняя формула Блока 3,
        // поэтому поведение старых пресетов не меняется.
        const qreal curveValue =
            m_pressureOption.isChecked() ? m_pressureOption.computeSizeLikeValue(pressureInfo, true) : p;
        scale = m_settings.minPressureScale + (1.0 - m_settings.minPressureScale) * curveValue;
    }

    // --- скорость ---------------------------------------------------------------------
    // В Krita давление и скорость — два сенсора **одной** опции `Size`, и по умолчанию они
    // перемножаются (`curveMode == 0`). У нас это две опции (у каждой своя кривая в
    // настройках кисти), поэтому произведение считаем здесь.
    //
    // Сенсор скорости выключен при `speedSizeStrength == 0` (умолчание): включение кривых
    // не должно менять оттиски существующих пресетов. Когда он включён, он работает и сам
    // по себе — при выключенном «давление → размер» (так сенсоры можно проверять по
    // отдельности, как в Krita с единственным активным сенсором).
    if (m_speedOption.isChecked() && m_settings.speedSizeStrength > 0.0) {
        const qreal rawSpeed = std::isfinite(info.drawingSpeed()) ? info.drawingSpeed() : 0.0;
        // Нормировка в 0..1 — как `qMin(1.0, speed / maxAllowedSpeedValue)` в
        // `KisPaintingInformationBuilder` Krita (там maxAllowedSpeedValue = 30 px/мс).
        const qreal normSpeed =
            std::clamp(rawSpeed / m_settings.speedNormValue, qreal(0.0), qreal(1.0));
        // Сенсор скорости читает `drawingSpeed()`, поэтому подставляем нормированное значение.
        const KisPaintInformation speedInfo(info.pos(), pressure, info.xTilt(), info.yTilt(),
                                           info.rotation(), info.tangentialPressure(),
                                           info.perspective(), info.currentTime(), normSpeed);
        scale *= m_speedOption.computeSizeLikeValue(speedInfo, true);
    }

    // NaN или отрицательный результат кривой не должен схлопнуть оттиск.
    if (!std::isfinite(scale)) return 1.0;
    return std::clamp(scale, qreal(0.0), qreal(1.0));
}

QPointF BrushPreset::dabSize(const KisPaintInformation& info) const {
    // Размер самого оттиска всегда из настроек кисти; изотропность влияет только на шаг
    // (в effectiveSpacing() она берёт большую ось) — как в Krita.
    const qreal scale = pressureScale(info);
    return QPointF(m_settings.dabWidth * scale, m_settings.dabHeight * scale);
}

KisSpacingInformation BrushPreset::spacing(const KisPaintInformation& info) const {
    const qreal scale = pressureScale(info);
    // В анизотропном режиме Krita берёт ширину и высоту оттиска отдельно, в изотропном —
    // большую из них (это делает сам effectiveSpacing(), мы лишь передаём размер одной оси).
    const qreal width = m_settings.dabWidth * scale;
    const qreal height = m_settings.dabHeight * scale;

    return KisPaintOpUtils::effectiveSpacing(width,
                                             height,
                                             1.0,   // extraScale: у нас нет LOD/масштаба холста
                                             m_settings.distanceSpacingEnabled,
                                             m_settings.isotropicSpacing,
                                             m_settings.rotationRadians,
                                             m_settings.axesFlipped,
                                             m_settings.spacingValue,
                                             m_settings.autoSpacingActive,
                                             m_settings.autoSpacingCoeff,
                                             1.0);  // lodScale
}

KisTimingInformation BrushPreset::timing(const KisPaintInformation& info) const {
    Q_UNUSED(info);
    // rateExtraScale = 1.0: масштаб скорости/давления для аэрозоля в Krita даёт paintop,
    // у нас он появится вместе с кривыми (Блок 7).
    return KisPaintOpUtils::effectiveTiming(m_settings.timingEnabled,
                                            m_settings.timingIntervalMs,
                                            1.0);
}

qreal BrushPreset::nominalSpacing() const {
    const KisSpacingInformation info = spacing(KisPaintInformation(QPointF(), 1.0));
    return info.isIsotropic() ? info.distanceSpacing().x() : info.scalarApprox();
}

BrushPreset BrushPreset::defaultPreset() {
    return BrushPreset(BrushSpacingSettings{});
}

QString BrushPreset::toXml() const {
    QString xml;
    QXmlStreamWriter writer(&xml);
    writer.setAutoFormatting(true);
    writer.writeStartDocument();
    writer.writeStartElement(QStringLiteral("BrushPreset"));
    writer.writeAttribute(QStringLiteral("version"), QStringLiteral("1"));
    // Имена атрибутов — как в XML кисти Krita там, где они совпадают по смыслу.
    writer.writeAttribute(QStringLiteral("dabWidth"), QString::number(m_settings.dabWidth));
    writer.writeAttribute(QStringLiteral("dabHeight"), QString::number(m_settings.dabHeight));
    writer.writeAttribute(QStringLiteral("opacity"), QString::number(m_settings.opacity));
    writer.writeAttribute(QStringLiteral("flow"), QString::number(m_settings.flow));
    writer.writeAttribute(QStringLiteral("hardness"), QString::number(m_settings.hardness));
    writer.writeAttribute(QStringLiteral("engineMode"), m_settings.engineMode == BrushEngineMode::Smudge
        ? QStringLiteral("smudge") : QStringLiteral("paint"));
    writer.writeAttribute(QStringLiteral("smudgeStrength"), QString::number(m_settings.smudgeStrength));
    writer.writeAttribute(QStringLiteral("smudgeLength"), QString::number(m_settings.smudgeLength));
    const QString smoothingMode = m_settings.smoothingMode == StrokeSmoothingMode::Basic ? QStringLiteral("basic")
        : m_settings.smoothingMode == StrokeSmoothingMode::Stabilizer ? QStringLiteral("stabilizer")
        : m_settings.smoothingMode == StrokeSmoothingMode::Weighted ? QStringLiteral("weighted")
        : QStringLiteral("off");
    writer.writeAttribute(QStringLiteral("smoothingMode"), smoothingMode);
    writer.writeAttribute(QStringLiteral("smoothingStrength"), QString::number(m_settings.smoothingStrength));
    writer.writeAttribute(QStringLiteral("smoothingDistance"), QString::number(m_settings.smoothingDistance));
    writer.writeAttribute(QStringLiteral("stabilizerDelayMs"), QString::number(m_settings.stabilizerDelayMs));
    writer.writeAttribute(QStringLiteral("finishStabilizedCurve"), m_settings.finishStabilizedCurve
        ? QStringLiteral("1") : QStringLiteral("0"));
    writer.writeAttribute(QStringLiteral("spacing"), QString::number(m_settings.spacingValue));
    writer.writeAttribute(QStringLiteral("distanceSpacing"),
                          m_settings.distanceSpacingEnabled ? QStringLiteral("1") : QStringLiteral("0"));
    writer.writeAttribute(QStringLiteral("isotropicSpacing"),
                          m_settings.isotropicSpacing ? QStringLiteral("1") : QStringLiteral("0"));
    writer.writeAttribute(QStringLiteral("autoSpacing"),
                          m_settings.autoSpacingActive ? QStringLiteral("1") : QStringLiteral("0"));
    writer.writeAttribute(QStringLiteral("autoSpacingCoeff"), QString::number(m_settings.autoSpacingCoeff));
    writer.writeAttribute(QStringLiteral("updateSpacingBetweenDabs"),
                          m_settings.useSpacingUpdates ? QStringLiteral("1") : QStringLiteral("0"));
    writer.writeAttribute(QStringLiteral("spacingUpdateInterval"),
                          QString::number(m_settings.spacingUpdateIntervalMs));
    writer.writeAttribute(QStringLiteral("timingEnabled"),
                          m_settings.timingEnabled ? QStringLiteral("1") : QStringLiteral("0"));
    writer.writeAttribute(QStringLiteral("timingInterval"), QString::number(m_settings.timingIntervalMs));
    writer.writeAttribute(QStringLiteral("pressureControlsSize"),
                          m_settings.pressureControlsSize ? QStringLiteral("1") : QStringLiteral("0"));
    writer.writeAttribute(QStringLiteral("minPressureScale"), QString::number(m_settings.minPressureScale));
    writer.writeAttribute(QStringLiteral("rotation"), QString::number(m_settings.rotationRadians));
    writer.writeAttribute(QStringLiteral("axesFlipped"),
                          m_settings.axesFlipped ? QStringLiteral("1") : QStringLiteral("0"));
    // Блок 10: кривые давления и скорости. Строка кривой — родной формат Krita
    // (`KisCubicCurve::toString()`: «x,y;x,y;» + необязательный `is_corner`).
    // Имена атрибутов совпадают с ключами пресетов Krita там, где смысл тот же:
    // `PressureSizeCurve`/`SpeedSizeCurve` — как `SizePressureCurve`/`SizeSpeedCurve`.
    writer.writeAttribute(QStringLiteral("pressureSizeCurve"), m_settings.pressureSizeCurve);
    writer.writeAttribute(QStringLiteral("pressureSizeStrength"),
                          QString::number(m_settings.pressureSizeStrength));
    writer.writeAttribute(QStringLiteral("pressureSizeMin"), QString::number(m_settings.pressureSizeMin));
    writer.writeAttribute(QStringLiteral("pressureSizeMax"), QString::number(m_settings.pressureSizeMax));
    writer.writeAttribute(QStringLiteral("speedSizeCurve"), m_settings.speedSizeCurve);
    writer.writeAttribute(QStringLiteral("speedNormValue"), QString::number(m_settings.speedNormValue));
    writer.writeAttribute(QStringLiteral("speedSizeStrength"), QString::number(m_settings.speedSizeStrength));
    writer.writeEndElement();
    writer.writeEndDocument();
    return xml;
}

bool BrushPreset::fromXml(const QString& xml) {
    QXmlStreamReader reader(xml);
    BrushSpacingSettings parsed;

    bool sawRoot = false;
    while (!reader.atEnd()) {
        reader.readNext();
        if (!reader.isStartElement()) continue;
        if (reader.name() != QStringLiteral("BrushPreset")) {
            // Чужой корень — пресет не наш, оставляем настройки как есть.
            return false;
        }
        sawRoot = true;
        const QXmlStreamAttributes attrs = reader.attributes();
        // QXmlStreamAttributes::value(name) отдаёт само значение атрибута (QStringView),
        // отсутствующий атрибут — пустую строку; этого достаточно для разбора с запасными
        // значениями.
        auto real = [&attrs](const char* name, qreal fallback) {
            bool ok = false;
            const qreal value = attrs.value(QString::fromLatin1(name)).toString().toDouble(&ok);
            return ok ? value : fallback;
        };
        auto boolean = [&attrs](const char* name, bool fallback) {
            const QString text = attrs.value(QString::fromLatin1(name)).toString();
            if (text.isEmpty()) return fallback;
            if (text == QStringLiteral("1") || text.compare(QStringLiteral("true"), Qt::CaseInsensitive) == 0) {
                return true;
            }
            if (text == QStringLiteral("0") || text.compare(QStringLiteral("false"), Qt::CaseInsensitive) == 0) {
                return false;
            }
            return fallback;
        };

        parsed.dabWidth = real("dabWidth", parsed.dabWidth);
        parsed.dabHeight = real("dabHeight", parsed.dabHeight);
        parsed.opacity = real("opacity", parsed.opacity);
        parsed.flow = real("flow", parsed.flow);
        parsed.hardness = real("hardness", parsed.hardness);
        parsed.smudgeStrength = real("smudgeStrength", parsed.smudgeStrength);
        parsed.smudgeLength = real("smudgeLength", parsed.smudgeLength);
        parsed.smoothingStrength = real("smoothingStrength", parsed.smoothingStrength);
        parsed.smoothingDistance = real("smoothingDistance", parsed.smoothingDistance);
        parsed.stabilizerDelayMs = real("stabilizerDelayMs", parsed.stabilizerDelayMs);
        parsed.finishStabilizedCurve = boolean("finishStabilizedCurve", parsed.finishStabilizedCurve);
        const QString engine = attrs.value(QStringLiteral("engineMode")).toString();
        parsed.engineMode = engine == QLatin1String("smudge") ? BrushEngineMode::Smudge : BrushEngineMode::Paint;
        const QString smoothing = attrs.value(QStringLiteral("smoothingMode")).toString();
        parsed.smoothingMode = smoothing == QLatin1String("basic") ? StrokeSmoothingMode::Basic
            : smoothing == QLatin1String("stabilizer") ? StrokeSmoothingMode::Stabilizer
            : smoothing == QLatin1String("weighted") ? StrokeSmoothingMode::Weighted
            : StrokeSmoothingMode::Off;
        parsed.spacingValue = real("spacing", parsed.spacingValue);
        parsed.distanceSpacingEnabled = boolean("distanceSpacing", parsed.distanceSpacingEnabled);
        parsed.isotropicSpacing = boolean("isotropicSpacing", parsed.isotropicSpacing);
        parsed.autoSpacingActive = boolean("autoSpacing", parsed.autoSpacingActive);
        parsed.autoSpacingCoeff = real("autoSpacingCoeff", parsed.autoSpacingCoeff);
        parsed.useSpacingUpdates = boolean("updateSpacingBetweenDabs", parsed.useSpacingUpdates);
        parsed.spacingUpdateIntervalMs = real("spacingUpdateInterval", parsed.spacingUpdateIntervalMs);
        parsed.timingEnabled = boolean("timingEnabled", parsed.timingEnabled);
        parsed.timingIntervalMs = real("timingInterval", parsed.timingIntervalMs);
        parsed.pressureControlsSize = boolean("pressureControlsSize", parsed.pressureControlsSize);
        parsed.minPressureScale = real("minPressureScale", parsed.minPressureScale);
        parsed.rotationRadians = real("rotation", parsed.rotationRadians);
        parsed.axesFlipped = boolean("axesFlipped", parsed.axesFlipped);
        // Блок 10: кривые давления/скорости — строки, а не числа, поэтому читаем отдельно.
        auto string = [&attrs](const char* name, const QString& fallback) {
            const QString text = attrs.value(QString::fromLatin1(name)).toString();
            return text.isEmpty() ? fallback : text;
        };
        parsed.pressureSizeCurve = string("pressureSizeCurve", parsed.pressureSizeCurve);
        parsed.pressureSizeStrength = real("pressureSizeStrength", parsed.pressureSizeStrength);
        parsed.pressureSizeMin = real("pressureSizeMin", parsed.pressureSizeMin);
        parsed.pressureSizeMax = real("pressureSizeMax", parsed.pressureSizeMax);
        parsed.speedSizeCurve = string("speedSizeCurve", parsed.speedSizeCurve);
        parsed.speedNormValue = real("speedNormValue", parsed.speedNormValue);
        parsed.speedSizeStrength = real("speedSizeStrength", parsed.speedSizeStrength);
        break;
    }

    if (reader.hasError() || !sawRoot) return false;
    setSettings(parsed);
    return true;
}

bool BrushPreset::saveToFile(const QString& path) const {
    QFile file(path);
    if (!file.open(QIODevice::WriteOnly | QIODevice::Text)) return false;
    QTextStream stream(&file);
    stream << toXml();
    return true;
}

bool BrushPreset::loadFromFile(const QString& path) {
    QFile file(path);
    if (!file.open(QIODevice::ReadOnly | QIODevice::Text)) return false;
    QTextStream stream(&file);
    return fromXml(stream.readAll());
}

}  // namespace vt
