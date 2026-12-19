// Тест Krita-блока 3: спейсинг и аэрозоль из настроек кисти.
//
// Проверяется:
//   * родные функции Krita effectiveSpacing()/effectiveTiming() (kis_paintop_utils.cpp):
//     изотропный/анизотропный шаг, авто-спейсинг, выключенный distance-spacing, тайминг;
//   * наша обёртка vt::BrushPreset: размер оттиска, доля шага, давление, XML-пресет;
//   * vt::StrokeStepper: шаг берётся из настроек (число оттисков меняется вместе с ними),
//     а активный KisTimingInformation не затирается при регистрации оттисков
//     (регрессия ошибки Блока 2);
//   * пересчёт шага посреди штриха (Spacing/updateSpacingBetweenDabs).

#include <QPointF>
#include <QString>
#include <QtGlobal>

#include <algorithm>
#include <cmath>
#include <cstdio>

#include "BrushPreset.h"
#include "StrokeStepper.h"
#include "kis_distance_information.h"
#include "kis_paint_information.h"
#include "kis_paintop_utils.h"
#include "kis_spacing_information.h"
#include "kis_timing_information.h"

namespace {

int g_failures = 0;

void check(bool ok, const char* what) {
    if (!ok) {
        std::printf("FAIL: %s\n", what);
        ++g_failures;
    }
}

bool nearly(qreal a, qreal b, qreal eps = 1e-6) {
    return std::abs(a - b) <= eps;
}

void checkNear(qreal actual, qreal expected, const char* what, qreal eps = 1e-6) {
    if (!nearly(actual, expected, eps)) {
        std::printf("FAIL: %s (получено %.6f, ожидалось %.6f)\n", what, double(actual), double(expected));
        ++g_failures;
    }
}

qreal distanceBetween(const QPointF& a, const QPointF& b) {
    return std::hypot(b.x() - a.x(), b.y() - a.y());
}

// ---------------------------------------------------------------------------------------
// 1. Родная математика Krita: KisPaintOpUtils::effectiveSpacing()/effectiveTiming()
// ---------------------------------------------------------------------------------------
void testEffectiveSpacingIsotropic() {
    // Изотропный шаг: 20×20 px, 10 % → 2×2 px, поворот обнуляется (Krita: rotation = 0).
    const KisSpacingInformation info =
        KisPaintOpUtils::effectiveSpacing(20.0, 20.0, 1.0, true, true, 0.5, true, 0.1, false, 1.0, 1.0);
    check(info.isIsotropic(), "изотропный шаг одинаков по осям");
    checkNear(info.distanceSpacing().x(), 2.0, "изотропный шаг: 20 px × 10 % = 2 px");
    checkNear(info.distanceSpacing().y(), 2.0, "изотропный шаг по Y тоже 2 px");
    checkNear(info.rotation(), 0.0, "изотропный режим сбрасывает поворот эллипса");
    check(!info.coordinateSystemFlipped(), "изотропный режим сбрасывает отражение осей");
    check(info.isDistanceSpacingEnabled(), "шаг по расстоянию включён");

    // Изотропный режим берёт БОЛЬШУЮ ось: 40×10 px, 10 % → 4 px по обеим осям.
    const KisSpacingInformation wide =
        KisPaintOpUtils::effectiveSpacing(40.0, 10.0, 1.0, true, true, 0.0, false, 0.1, false, 1.0, 1.0);
    checkNear(wide.distanceSpacing().x(), 4.0, "изотропный шаг по большей оси: 40 px × 10 %");
    checkNear(wide.distanceSpacing().y(), 4.0, "изотропный шаг по Y равен шагу по X");
}

void testEffectiveSpacingAnisotropic() {
    // Анизотропный шаг: 20×10 px, 20 % → (4, 2); поворот и отражение сохраняются.
    const KisSpacingInformation info =
        KisPaintOpUtils::effectiveSpacing(20.0, 10.0, 1.0, true, false, 0.75, true, 0.2, false, 1.0, 1.0);
    check(!info.isIsotropic(), "анизотропный шаг разный по осям");
    checkNear(info.distanceSpacing().x(), 4.0, "анизотропный шаг по X: 20 px × 20 %");
    checkNear(info.distanceSpacing().y(), 2.0, "анизотропный шаг по Y: 10 px × 20 %");
    checkNear(info.rotation(), 0.75, "анизотропный режим сохраняет поворот эллипса");
    check(info.coordinateSystemFlipped(), "анизотропный режим сохраняет отражение осей");

    // extraScale (масштаб холста/LOD) умножает шаг.
    const KisSpacingInformation scaled =
        KisPaintOpUtils::effectiveSpacing(20.0, 20.0, 2.0, true, false, 0.0, false, 0.1, false, 1.0, 1.0);
    checkNear(scaled.distanceSpacing().x(), 4.0, "extraScale масштабирует шаг");

    // Выключенный distance-spacing: флаг доходит до движка как есть.
    const KisSpacingInformation noDistance =
        KisPaintOpUtils::effectiveSpacing(20.0, 20.0, 1.0, false, true, 0.0, false, 0.1, false, 1.0, 1.0);
    check(!noDistance.isDistanceSpacingEnabled(), "выключенный шаг по расстоянию доходит до движка");
}

void testEffectiveSpacingAuto() {
    // Авто-спейсинг Krita: coeff * (value < 1 ? value : sqrt(value)) для каждой оси.
    checkNear(KisPaintOpUtils::calcAutoSpacing(0.25, 1.0), 0.25, "calcAutoSpacing для значения < 1");
    checkNear(KisPaintOpUtils::calcAutoSpacing(36.0, 1.0), 6.0, "calcAutoSpacing: sqrt(36) = 6");

    const KisSpacingInformation autoIso =
        KisPaintOpUtils::effectiveSpacing(36.0, 36.0, 1.0, true, true, 0.0, false, 0.1, true, 1.0, 1.0);
    checkNear(autoIso.distanceSpacing().x(), 6.0, "авто-спейсинг: шаг = sqrt(размер) × коэффициент");

    const KisSpacingInformation autoCoeff =
        KisPaintOpUtils::effectiveSpacing(36.0, 36.0, 1.0, true, true, 0.0, false, 0.1, true, 2.0, 1.0);
    checkNear(autoCoeff.distanceSpacing().x(), 12.0, "коэффициент авто-спейсинга умножает шаг");

    // При авто-спейсинге доля шага (Spacing/Value) не применяется.
    const KisSpacingInformation autoIgnoresValue =
        KisPaintOpUtils::effectiveSpacing(36.0, 36.0, 1.0, true, true, 0.0, false, 5.0, true, 1.0, 1.0);
    checkNear(autoIgnoresValue.distanceSpacing().x(), 6.0, "авто-спейсинг игнорирует Spacing/Value");
}

void testEffectiveTiming() {
    const KisTimingInformation disabled = KisPaintOpUtils::effectiveTiming(false, 20.0, 1.0);
    check(!disabled.isTimedSpacingEnabled(), "выключенный аэрозоль не включает тайминг");
    checkNear(disabled.timedSpacingInterval(), LONG_TIME, "выключенный аэрозоль отдаёт LONG_TIME");

    const KisTimingInformation enabled = KisPaintOpUtils::effectiveTiming(true, 20.0, 1.0);
    check(enabled.isTimedSpacingEnabled(), "включённый аэрозоль даёт активный тайминг");
    checkNear(enabled.timedSpacingInterval(), 20.0, "интервал аэрозоля — из настроек");

    const KisTimingInformation scaled = KisPaintOpUtils::effectiveTiming(true, 20.0, 0.5);
    checkNear(scaled.timedSpacingInterval(), 40.0, "rateExtraScale увеличивает интервал");

    const KisTimingInformation broken = KisPaintOpUtils::effectiveTiming(true, 20.0, 0.0);
    checkNear(broken.timedSpacingInterval(), LONG_TIME, "нулевой rateExtraScale — оттиски по времени не идут");
}

// ---------------------------------------------------------------------------------------
// 2. Наша обёртка: vt::BrushPreset
// ---------------------------------------------------------------------------------------
void testBrushPresetMath() {
    vt::BrushPreset preset = vt::BrushPreset::defaultPreset();
    checkNear(preset.nominalSpacing(), 2.0, "пресет по умолчанию: 20 px × 10 % = 2 px");

    preset.setDabSize(40.0);
    checkNear(preset.nominalSpacing(), 4.0, "шаг растёт вместе с размером кисти");

    preset.setSpacingValue(0.25);
    checkNear(preset.nominalSpacing(), 10.0, "доля шага применяется к размеру");

    // Анизотропный режим: оси считаются отдельно (40×10 px, 25 % → 10×2.5).
    vt::BrushSpacingSettings s = preset.settings();
    s.dabWidth = 40.0;
    s.dabHeight = 10.0;
    s.isotropicSpacing = false;
    vt::BrushPreset anisotropic(s);
    const QPointF spacing = anisotropic.spacing(KisPaintInformation(QPointF(), 1.0)).distanceSpacing();
    checkNear(spacing.x(), 10.0, "анизотропный пресет: шаг по X");
    checkNear(spacing.y(), 2.5, "анизотропный пресет: шаг по Y");

    // Изотропный режим на тех же настройках берёт большую ось.
    s.isotropicSpacing = true;
    vt::BrushPreset isotropic(s);
    const QPointF isoSpacing = isotropic.spacing(KisPaintInformation(QPointF(), 1.0)).distanceSpacing();
    checkNear(isoSpacing.x(), 10.0, "изотропный пресет: шаг по большей оси");
    checkNear(isoSpacing.y(), 10.0, "изотропный пресет: шаг по Y равен X");

    // Давление управляет размером: при 0 — minPressureScale (30 %), при 1 — полный размер.
    vt::BrushPreset pressurePreset = vt::BrushPreset::defaultPreset();
    pressurePreset.setDabSize(100.0);
    const QPointF full = pressurePreset.dabSize(KisPaintInformation(QPointF(), 1.0));
    const QPointF light = pressurePreset.dabSize(KisPaintInformation(QPointF(), 0.0));
    checkNear(full.x(), 100.0, "при полном давлении оттиск полного размера");
    checkNear(light.x(), 30.0, "при нулевом давлении оттиск 30 % размера");
    checkNear(pressurePreset.spacing(KisPaintInformation(QPointF(), 0.0)).distanceSpacing().x(), 3.0,
              "шаг тоже уменьшается вместе с давлением (10 % от 30 px)");

    // Без связи размера с давлением шаг не меняется.
    vt::BrushPreset flatPreset = vt::BrushPreset::defaultPreset();
    flatPreset.setDabSize(100.0);
    flatPreset.setPressureControlsSize(false);
    checkNear(flatPreset.spacing(KisPaintInformation(QPointF(), 0.0)).distanceSpacing().x(), 10.0,
              "без связи с давлением шаг постоянный");

    // Аэрозоль из настроек пресета.
    vt::BrushPreset airbrush = vt::BrushPreset::defaultPreset();
    airbrush.setTiming(true, 33.0);
    check(airbrush.timing(KisPaintInformation()).isTimedSpacingEnabled(), "пресет включает аэрозоль");
    checkNear(airbrush.timing(KisPaintInformation()).timedSpacingInterval(), 33.0, "интервал аэрозоля из пресета");
    airbrush.setTiming(false);
    check(!airbrush.timing(KisPaintInformation()).isTimedSpacingEnabled(), "пресет выключает аэрозоль");

    // Авто-спейсинг доезжает до эффективного шага.
    vt::BrushPreset autoPreset = vt::BrushPreset::defaultPreset();
    autoPreset.setDabSize(36.0);
    autoPreset.setAutoSpacing(true, 1.0);
    checkNear(autoPreset.nominalSpacing(), 6.0, "авто-спейсинг пресета = sqrt(36)");
}

void testBrushPresetXml() {
    vt::BrushSpacingSettings s;
    s.dabWidth = 33.5;
    s.dabHeight = 12.0;
    s.spacingValue = 0.42;
    s.isotropicSpacing = true;
    s.distanceSpacingEnabled = false;
    s.autoSpacingActive = true;
    s.autoSpacingCoeff = 1.5;
    s.useSpacingUpdates = true;
    s.spacingUpdateIntervalMs = 70.0;
    s.timingEnabled = true;
    s.timingIntervalMs = 15.0;
    s.pressureControlsSize = false;
    s.name = QStringLiteral("Soft marker");
    s.tool = QStringLiteral("MARKER");
    s.stabilizerEnabled = false;
    s.stabilizerStrength = 0.72;
    s.pressureOpacityStrength = 0.83;
    s.interpolation = QStringLiteral("STRONG");
    s.taperEnabled = false;
    s.taperEntryLength = 91.0;
    s.taperExitLength = 47.0;
    s.taperStrength = 0.28;
    s.tiltSizeStrength = 0.4;
    s.rotationRadians = 0.25;
    s.axesFlipped = true;
    vt::BrushPreset original(s);

    const QString xml = original.toXml();
    check(xml.contains(QLatin1String("BrushPreset")), "XML-пресет содержит корень BrushPreset");

    vt::BrushPreset restored;
    check(restored.fromXml(xml), "пресет читается из своего XML");
    const vt::BrushSpacingSettings& r = restored.settings();
    checkNear(r.dabWidth, 33.5, "XML: размер оттиска");
    checkNear(r.dabHeight, 12.0, "XML: высота оттиска");
    checkNear(r.spacingValue, 0.42, "XML: доля шага");
    check(r.isotropicSpacing, "XML: изотропность");
    check(!r.distanceSpacingEnabled, "XML: шаг по расстоянию");
    check(r.autoSpacingActive, "XML: авто-спейсинг");
    checkNear(r.autoSpacingCoeff, 1.5, "XML: коэффициент авто-спейсинга");
    check(r.useSpacingUpdates, "XML: пересчёт шага между оттисками");
    checkNear(r.spacingUpdateIntervalMs, 70.0, "XML: интервал пересчёта шага");
    check(r.timingEnabled, "XML: аэрозоль");
    checkNear(r.timingIntervalMs, 15.0, "XML: интервал аэрозоля");
    check(!r.pressureControlsSize, "XML: связь размера с давлением");
    check(r.name == QLatin1String("Soft marker") && r.tool == QLatin1String("MARKER"), "XML: имя и инструмент пресета");
    check(!r.stabilizerEnabled, "XML: стабилизатор");
    checkNear(r.stabilizerStrength, 0.72, "XML: сила стабилизатора");
    checkNear(r.pressureOpacityStrength, 0.83, "XML: чувствительность альфы к давлению");
    check(r.interpolation == QLatin1String("STRONG") && !r.taperEnabled, "XML: динамика интерполяции сохранена");
    checkNear(r.taperEntryLength, 91.0, "XML: длина входного taper");
    checkNear(r.taperExitLength, 47.0, "XML: длина выходного taper");
    checkNear(r.taperStrength, 0.28, "XML: сила taper");
    checkNear(r.tiltSizeStrength, 0.4, "XML: влияние наклона сохранено");
    checkNear(r.rotationRadians, 0.25, "XML: поворот эллипса");
    check(r.axesFlipped, "XML: отражение осей");

    vt::BrushPreset shared;
    check(shared.fromVtBrush(original.toVtBrush()), "Compose .vtbrush импортируется в Qt");
    const auto& sharedSettings = shared.settings();
    check(sharedSettings.name == s.name && sharedSettings.tool == s.tool, "vtbrush: имя и инструмент round-trip");
    checkNear(sharedSettings.dabWidth, s.dabWidth, "vtbrush: диаметр");
    checkNear(sharedSettings.pressureOpacityStrength, s.pressureOpacityStrength, "vtbrush: давление → альфа");
    check(!sharedSettings.stabilizerEnabled && !sharedSettings.taperEnabled,
          "vtbrush: стабилизатор/taper round-trip");
    checkNear(sharedSettings.tiltSizeStrength, s.tiltSizeStrength, "vtbrush: наклон сохранён для совместного обмена");
    check(!shared.fromVtBrush(QStringLiteral("vtbrush 9\nname=Future")), "неизвестная версия vtbrush отклоняется");

    // Чужой/битый XML не должен ломать текущий пресет.
    vt::BrushPreset keep = vt::BrushPreset::defaultPreset();
    const qreal before = keep.nominalSpacing();
    check(!keep.fromXml(QStringLiteral("<NotOurPreset foo=\"1\"/>")), "чужой XML отвергается");
    check(!keep.fromXml(QStringLiteral("это не xml вовсе")), "мусор вместо XML отвергается");
    checkNear(keep.nominalSpacing(), before, "после неудачного чтения пресет не изменился");
}

// ---------------------------------------------------------------------------------------
// 3. Движок оттисков на настройках кисти
// ---------------------------------------------------------------------------------------
void testStepperUsesPresetSpacing() {
    // 100 px при шаге 2 px (20 px × 10 %) → около 50 оттисков.
    vt::BrushPreset thin = vt::BrushPreset::defaultPreset();
    thin.setDabSize(20.0);
    thin.setSpacingValue(0.10);
    vt::StrokeStepper stepper(thin);
    QVector<vt::KritaDab> dabs = stepper.begin(QPointF(0, 0), 0.0, 1.0);
    for (qreal x = 1.0; x <= 100.0; x += 1.0) {
        dabs += stepper.stepTo(QPointF(x, 0), x, 1.0);
    }
    check(dabs.size() >= 45 && dabs.size() <= 55, "шаг 2 px на 100 px → около 50 оттисков");

    vt::BrushSpacingSettings pressureAlphaSettings;
    pressureAlphaSettings.opacity = 0.6;
    pressureAlphaSettings.pressureOpacityStrength = 0.8;
    vt::StrokeStepper pressureAlpha{vt::BrushPreset(pressureAlphaSettings)};
    const QVector<vt::KritaDab> halfPressure = pressureAlpha.begin(QPointF(), 0.0, 0.5);
    check(!halfPressure.isEmpty(), "pressure-alpha: старт штриха создаёт оттиск");
    checkNear(halfPressure.front().opacity, 0.36, "pressure-alpha: Compose strength формула применена к альфе");

    // Тот же штрих, но кисть вчетверо больше — оттисков примерно вчетверо меньше.
    vt::BrushPreset thick = thin;
    thick.setDabSize(80.0);
    vt::StrokeStepper thickStepper(thick);
    QVector<vt::KritaDab> thickDabs = thickStepper.begin(QPointF(0, 0), 0.0, 1.0);
    for (qreal x = 1.0; x <= 100.0; x += 1.0) {
        thickDabs += thickStepper.stepTo(QPointF(x, 0), x, 1.0);
    }
    check(thickDabs.size() >= 10 && thickDabs.size() <= 16,
          "шаг 8 px на 100 px → около 13 оттисков (настройки кисти реально управляют шагом)");

    // Смена пресета посреди штриха сразу меняет шаг, не рвя накопленное расстояние.
    vt::StrokeStepper live(thin);
    QVector<vt::KritaDab> liveDabs = live.begin(QPointF(0, 0), 0.0, 1.0);
    for (qreal x = 1.0; x <= 40.0; x += 1.0) liveDabs += live.stepTo(QPointF(x, 0), x, 1.0);
    live.applyPreset(thick);
    for (qreal x = 41.0; x <= 140.0; x += 1.0) liveDabs += live.stepTo(QPointF(x, 0), x, 1.0);
    check(liveDabs.size() >= 30 && liveDabs.size() <= 45,
          "после смены пресета посреди штриха шаг стал крупнее");

    // Зазор между оттисками соответствует шагу из настроек.
    qreal maxGap = 0.0;
    for (int i = 1; i < thickDabs.size(); ++i) {
        maxGap = std::max(maxGap, distanceBetween(thickDabs[i - 1].pos, thickDabs[i].pos));
    }
    check(maxGap <= 8.0 + 0.5, "зазор между оттисками не больше шага из пресета");
}

void testTimingSurvivesRegistration() {
    // Регрессия ошибки Блока 2: раньше registerPaintedDab() затирал тайминг «выключенным»
    // значением из приёмника оттисков, и аэрозольные оттиски исчезали.
    vt::BrushPreset airbrush = vt::BrushPreset::defaultPreset();
    airbrush.setDabSize(20.0);
    airbrush.setTiming(true, 20.0);
    vt::StrokeStepper stepper(airbrush);

    QVector<vt::KritaDab> dabs = stepper.begin(QPointF(0, 0), 0.0, 1.0);
    check(dabs.size() == 1, "начало штриха даёт один оттиск");
    check(stepper.distanceInfo().currentTiming().isTimedSpacingEnabled(),
          "после первого оттиска тайминг остаётся активным");

    for (qreal t = 5.0; t <= 100.0; t += 5.0) {
        dabs += stepper.stepTo(QPointF(0, 0), t, 1.0);
    }
    check(dabs.size() >= 4, "неподвижное перо с аэрозолем 20 мс даёт оттиски по времени");
    check(stepper.distanceInfo().currentTiming().isTimedSpacingEnabled(),
          "тайминг не затирается и после серии оттисков");
    checkNear(stepper.distanceInfo().currentTiming().timedSpacingInterval(), 20.0,
              "интервал аэрозоля переживает регистрацию оттисков");
}

void testSpacingUpdatesMidStroke() {
    // useSpacingUpdates: движок периодически спрашивает paintop о новом шаге.
    // Меняем размер кисти (имитация «шаг связан с давлением») и проверяем, что шаг
    // действительно пересчитан, а не остался прежним.
    vt::BrushSpacingSettings s;
    s.dabWidth = 20.0;
    s.dabHeight = 20.0;
    s.spacingValue = 0.5;              // шаг 10 px
    s.useSpacingUpdates = true;
    s.spacingUpdateIntervalMs = 1.0;   // пересчёт почти на каждом событии
    vt::BrushPreset preset(s);
    vt::StrokeStepper stepper(preset);

    stepper.begin(QPointF(0, 0), 0.0, 1.0);
    for (qreal x = 5.0; x <= 100.0; x += 5.0) {
        stepper.stepTo(QPointF(x, 0), x, 1.0);
    }
    const QPointF before = stepper.distanceInfo().currentSpacing().distanceSpacing();

    vt::BrushPreset bigger = preset;
    bigger.setDabSize(60.0);           // шаг должен стать 30 px
    stepper.applyPreset(bigger);
    for (qreal x = 105.0; x <= 400.0; x += 5.0) {
        stepper.stepTo(QPointF(x, 0), x, 1.0);
    }
    const QPointF after = stepper.distanceInfo().currentSpacing().distanceSpacing();
    checkNear(before.x(), 10.0, "до смены размера шаг был 10 px");
    checkNear(after.x(), 30.0, "после смены размера движок принял новый шаг 30 px");

    // «Игнорировать шаг» из аэрографа Krita (airbrushOption->ignoreSpacing): шаг по расстоянию
    // выключен, оттиски идут только по времени. Ровно эта комбинация встречается в Krita —
    // галочка ignoreSpacing живёт в группе аэрографа вместе с его включением.
    vt::BrushSpacingSettings ignoreSpacing;
    ignoreSpacing.dabWidth = 20.0;
    ignoreSpacing.dabHeight = 20.0;
    ignoreSpacing.spacingValue = 0.10;        // шаг 2 px, если бы он работал
    ignoreSpacing.distanceSpacingEnabled = false;
    ignoreSpacing.timingEnabled = true;
    ignoreSpacing.timingIntervalMs = 20.0;
    vt::StrokeStepper timedStepper{vt::BrushPreset(ignoreSpacing)};
    QVector<vt::KritaDab> timedDabs = timedStepper.begin(QPointF(0, 0), 0.0, 1.0);
    for (qreal x = 1.0; x <= 100.0; x += 1.0) {
        timedDabs += timedStepper.stepTo(QPointF(x, 0), x, 1.0);
    }
    check(timedDabs.size() >= 5 && timedDabs.size() <= 8,
          "ignoreSpacing: при 20 мс за 100 мс всего ~6 оттисков, а не 50 по расстоянию");
}

void testAnisotropicStepping() {
    // Анизотропный шаг (40×10 px, 25 % → 10×2.5): по горизонтали оттиски реже, чем по вертикали.
    vt::BrushSpacingSettings s;
    s.dabWidth = 40.0;
    s.dabHeight = 10.0;
    s.spacingValue = 0.25;
    s.isotropicSpacing = false;
    vt::StrokeStepper stepper{vt::BrushPreset(s)};

    QVector<vt::KritaDab> horizontal = stepper.begin(QPointF(0, 0), 0.0, 1.0);
    for (qreal x = 1.0; x <= 100.0; x += 1.0) {
        horizontal += stepper.stepTo(QPointF(x, 0), x, 1.0);
    }

    QVector<vt::KritaDab> vertical = stepper.begin(QPointF(0, 0), 0.0, 1.0);
    for (qreal y = 1.0; y <= 100.0; y += 1.0) {
        vertical += stepper.stepTo(QPointF(0, y), y, 1.0);
    }

    check(horizontal.size() >= 9 && horizontal.size() <= 12,
          "анизотропно по X: шаг 10 px на 100 px → около 11 оттисков");
    check(vertical.size() >= 35 && vertical.size() <= 45,
          "анизотропно по Y: шаг 2.5 px на 100 px → около 41 оттиска");
    check(horizontal.size() < vertical.size(), "анизотропный шаг действительно разный по осям");
}

}  // namespace

int main() {
    testEffectiveSpacingIsotropic();
    testEffectiveSpacingAnisotropic();
    testEffectiveSpacingAuto();
    testEffectiveTiming();
    testBrushPresetMath();
    testBrushPresetXml();
    testStepperUsesPresetSpacing();
    testTimingSurvivesRegistration();
    testSpacingUpdatesMidStroke();
    testAnisotropicStepping();

    if (g_failures == 0) {
        std::printf("OK: Krita-блок 3 (спейсинг и аэрозоль из настроек кисти) пройден\n");
    }
    return g_failures == 0 ? 0 : 1;
}
