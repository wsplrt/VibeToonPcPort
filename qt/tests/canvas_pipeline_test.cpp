// Сквозной тест холста (раунд 32): ввод штриха → очередь штрихов Krita → оттиски движка шага
// → тайловый слой `KisTiledDataManager` → кадр для экрана (`TileSurface::toImage`) → отмена.
//
// Что проверяется:
//   1) конвейер стартует пустым: ни оттисков, ни тайлов, режим `over`, цвет по умолчанию;
//   2) штрих через очередь: init/dab/finish-джобы дают оттиски, они попадают в тайлы,
//      очередь после завершения пуста (нет зависших штрихов), штрих попадает в отменяемые;
//   3) вывод на экран: `renderImage()` возвращает кадр именно из тайлов — цвет и альфа
//      в точке штриха совпадают с залитым, вне нарисованного прозрачно, размер кадра =
//      размеру запрошенного прямоугольника;
//   4) «грязь» для частичной перерисовки: после оттисков прямоугольник непустой и накрывает
//      весь штрих, `takeDirtyRect()` очищает накопитель;
//   5) смена цвета кисти (`KoColor`): новый штрих другого цвета, старый остаётся прежним;
//   6) режимы наложения: `multiply` реально смешивает оттиск с уже нарисованным
//      (128 × 128 / 255 ≈ 64), неизвестный режим отвергается без смены состояния;
//   7) отмена текущего штриха (Esc): канцел-джоб снимает только оттиски этого штриха,
//      слой перерисовывается, пиксели отменённого штриха исчезают с холста и из кадра;
//   8) отмена последнего завершённого штриха (Undo): снимается ровно последний штрих,
//      предыдущие остаются, счётчик отменяемых уменьшается;
//   9) вид холста (`CanvasView`): зум держит точку под курсором, панорама сдвигает вид,
//      `screenToCanvas`/`canvasToScreen` взаимно обратны, `visibleCanvasRect` корректен;
//  10) серия штрихов подряд не оставляет мусора в очереди, а кадр покрывает все штрихи.

#include "CanvasPipeline.h"
#include "CanvasView.h"
#include "ProjectIO.h"
#include "TileSurface.h"

#include <QColor>
#include <QCoreApplication>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QImage>
#include <QJsonDocument>
#include <QJsonObject>
#include <QLineF>
#include <QTemporaryDir>
#include <QPointF>
#include <QRect>
#include <QSize>
#include <QString>
#include <QStringList>

#include <cmath>
#include <cstdio>

namespace {

int g_failures = 0;

void check(bool ok, const char* what) {
    if (!ok) {
        std::printf("FAIL: %s\n", what);
        ++g_failures;
    }
}

void checkInt(int actual, int expected, const char* what) {
    if (actual != expected) {
        std::printf("FAIL: %s (получено %d, ожидалось %d)\n", what, actual, expected);
        ++g_failures;
    }
}

void checkNear(int actual, int expected, int tolerance, const char* what) {
    if (std::abs(actual - expected) > tolerance) {
        std::printf("FAIL: %s (получено %d, ожидалось %d±%d)\n", what, actual, expected, tolerance);
        ++g_failures;
    }
}

/** Штрих по горизонтали: касание → ведение → отпускание (как жест пера). */
void stroke(vt::CanvasPipeline& pipeline, const QPointF& from, const QPointF& to) {
    pipeline.beginStroke(from);
    pipeline.extendStrokeTo((from + to) / 2.0);
    pipeline.finishStroke(to);
}

}  // namespace

int main(int argc, char** argv) {
    QCoreApplication app(argc, argv);

    // --- 1. Пустой конвейер ---------------------------------------------------------------
    {
        vt::CanvasPipeline pipeline;
        checkInt(pipeline.dabCount(), 0, "старт: оттисков нет");
        check(pipeline.surface().extent().isEmpty(), "старт: тайловый слой пуст");
        check(!pipeline.strokeRunning(), "старт: штрих не идёт");
        check(!pipeline.hasOpenedStroke(), "старт: открытых штрихов нет");
        // У Krita id операции OVER — "normal" (KoCompositeOpRegistry::COMPOSITE_OVER).
        check(pipeline.blendMode() == QLatin1String("normal"), "старт: режим наложения normal (OVER)");
        checkInt(pipeline.undoableStrokes(), 0, "старт: отменять нечего");
        check(!pipeline.undoLastStroke(), "старт: undo нечего отменять");
        check(!pipeline.cancelStroke(), "старт: отменять текущий штрих нечего");

        const QColor color = pipeline.paintColor();
        check(color.isValid() && color.alpha() == 255, "старт: цвет кисти задан и непрозрачен");
        const QStringList modes = pipeline.availableBlendModes();
        check(modes.contains(QStringLiteral("normal")), "старт: режим normal (OVER) зарегистрирован");
        check(modes.contains(QStringLiteral("multiply")), "старт: режим multiply зарегистрирован");
        check(modes.contains(QStringLiteral("screen")), "старт: режим screen зарегистрирован");
    }

    // --- 2–4. Штрих через очередь, тайлы, кадр и «грязь» ---------------------------------
    vt::CanvasPipeline pipeline;
    {
        const QColor base = pipeline.paintColor();
        pipeline.beginStroke(QPointF(30.0, 30.0));
        check(pipeline.strokeRunning(), "штрих: после касания идёт");
        check(pipeline.hasOpenedStroke(), "штрих: в очереди есть открытый штрих");
        checkInt(pipeline.dabCount(), 1, "штрих: первый оттиск в точке касания");
        checkInt(pipeline.tiledDabs(), 1, "штрих: первый оттиск уже в тайлах");
        check(!pipeline.surface().extent().isEmpty(), "штрих: тайловый слой получил extent");

        pipeline.extendStrokeTo(QPointF(60.0, 30.0));
        pipeline.finishStroke(QPointF(90.0, 30.0));
        check(!pipeline.strokeRunning(), "штрих: завершён, стратегии нет");
        check(!pipeline.hasOpenedStroke(), "штрих: очередь пуста, зависших штрихов нет");
        check(pipeline.queue().isEmpty(), "штрих: очередь штрихов пуста");
        check(pipeline.queue().executedJobs() >= 4, "штрих: джобы init/dab/x2/finish выполнены");
        checkInt(pipeline.undoableStrokes(), 1, "штрих: он отменяем");
        checkInt(pipeline.completedStrokes(), 1, "штрих: счётчик завершённых штрихов");
        check(pipeline.dabCount() > 3, "штрих: оттисков больше одного");
        checkInt(pipeline.dabCount(), pipeline.tiledDabs(), "штрих: все оттиски дошли до тайлов");

        // Пиксели в тайлах: центры штриха совпадают с цветом кисти, край — прозрачен.
        const QColor center = pipeline.surface().pixelAt(60, 30);
        check(center.alpha() > 240, "тайлы: центр штриха непрозрачен");
        checkNear(center.red(), base.red(), 2, "тайлы: красный канал = цвет кисти");
        checkNear(center.green(), base.green(), 2, "тайлы: зелёный канал = цвет кисти");
        checkNear(center.blue(), base.blue(), 2, "тайлы: синий канал = цвет кисти");
        checkInt(pipeline.surface().pixelAt(200, 200).alpha(), 0, "тайлы: вне штриха прозрачно");

        // Кадр для экрана: он берётся из тайлов, а не из списка оттисков.
        const QRect canvasRect(0, 0, 256, 256);
        const QImage frame = pipeline.renderImage(canvasRect);
        checkInt(frame.width(), 256, "кадр: ширина = запрошенной");
        checkInt(frame.height(), 256, "кадр: высота = запрошенной");
        check(frame.format() == QImage::Format_ARGB32, "кадр: формат ARGB32 (RGBA8 Krita)");
        const QColor frameCenter = frame.pixelColor(60, 30);
        check(frameCenter.alpha() > 240, "кадр: пиксель штриха непрозрачен");
        checkNear(frameCenter.red(), base.red(), 2, "кадр: пиксель штриха того же цвета");
        checkInt(frame.pixelColor(200, 200).alpha(), 0, "кадр: вне штриха прозрачно");
        const QImage small = pipeline.renderImage(QRect(30, 30, 16, 16));
        checkInt(small.width(), 16, "кадр: частичный прямоугольник — своя ширина");
        checkInt(small.height(), 16, "кадр: частичный прямоугольник — своя высота");

        // «Грязь» для частичной перерисовки экрана.
        const QRect dirty = pipeline.takeDirtyRect();
        check(!dirty.isNull(), "грязь: область после оттисков непустая");
        check(dirty.contains(QPoint(30, 30)), "грязь: накрывает начало штриха");
        check(dirty.contains(QPoint(90, 30)), "грязь: накрывает конец штриха");
        check(pipeline.takeDirtyRect().isNull(), "грязь: takeDirtyRect() очищает накопитель");
    }

    // --- 5. Смена цвета (KoColor) ---------------------------------------------------------
    {
        pipeline.setPaintColor(QColor(220, 40, 40, 255));
        check(pipeline.paintColor() == QColor(220, 40, 40, 255), "цвет: KoColor принял новый цвет");
        stroke(pipeline, QPointF(30.0, 80.0), QPointF(60.0, 80.0));

        const QColor red = pipeline.surface().pixelAt(45, 80);
        check(red.red() > 200, "цвет: новый штрих красный");
        check(red.green() < 80, "цвет: новый штрих не серый");

        const QColor old = pipeline.surface().pixelAt(60, 30);
        check(old.red() < 60, "цвет: прежний штрих свой цвет не поменял");
        checkInt(pipeline.undoableStrokes(), 2, "цвет: два отменяемых штриха");
    }

    // --- 6. Режимы наложения --------------------------------------------------------------
    {
        vt::CanvasPipeline blend;
        const QColor gray(128, 128, 128, 255);
        blend.setPaintColor(gray);
        stroke(blend, QPointF(30.0, 30.0), QPointF(90.0, 30.0));
        const QColor under = blend.surface().pixelAt(60, 30);
        checkNear(under.red(), 128, 2, "наложение: подложка серая 128");

        check(blend.setBlendMode(QStringLiteral("multiply")), "наложение: multiply включён");
        check(blend.blendMode() == QLatin1String("multiply"), "наложение: режим запомнен");

        // Умножение на белое не меняет подложку — это свойство multiply, не зависящее от
        // того, сколько перекрывающихся оттисков легло в точку (шаг кисти — 10 % размера).
        blend.setPaintColor(QColor(255, 255, 255, 255));
        stroke(blend, QPointF(30.0, 30.0), QPointF(90.0, 30.0));
        const QColor byWhite = blend.surface().pixelAt(60, 30);
        checkNear(byWhite.red(), 128, 2, "наложение: multiply белым сохраняет 128");
        checkNear(byWhite.alpha(), 255, 1, "наложение: результат непрозрачен");

        // Красный (255,0,0) поверх серого по multiply: красный канал остаётся 128, зелёный → 0.
        blend.setPaintColor(QColor(255, 0, 0, 255));
        stroke(blend, QPointF(30.0, 30.0), QPointF(90.0, 30.0));
        const QColor multiplied = blend.surface().pixelAt(60, 30);
        checkNear(multiplied.red(), 128, 3, "наложение: 255×128/255 = 128 (красный)");
        checkNear(multiplied.green(), 0, 3, "наложение: 0×128/255 = 0 (зелёный)");

        // Krita на неизвестный id молча подставляет OVER — наша обёртка должна отказать.
        check(!blend.setBlendMode(QStringLiteral("no-such-op")), "наложение: неизвестный режим отвергнут");
        check(blend.blendMode() == QLatin1String("multiply"), "наложение: после отказа режим прежний");
        check(blend.setBlendMode(QStringLiteral("normal")), "наложение: возврат к normal (OVER)");
        check(!blend.setBlendMode(QStringLiteral("over")), "наложение: псевдо-id over (не Krita) отвергнут");
    }

    // --- 7. Отмена текущего штриха (Esc) --------------------------------------------------
    {
        const int dabsBefore = pipeline.dabCount();
        pipeline.beginStroke(QPointF(30.0, 180.0));
        pipeline.extendStrokeTo(QPointF(60.0, 180.0));
        pipeline.extendStrokeTo(QPointF(90.0, 180.0));
        check(pipeline.dabCount() > dabsBefore, "отмена: штрих успел поставить оттиски");
        check(pipeline.surface().pixelAt(60, 180).alpha() > 0, "отмена: до отмены пиксель есть");

        check(pipeline.cancelStroke(), "отмена: канцел-джоб выполнен");
        check(!pipeline.strokeRunning(), "отмена: штрих закрыт");
        check(!pipeline.hasOpenedStroke(), "отмена: очередь пуста");
        checkInt(pipeline.dabCount(), dabsBefore, "отмена: оттиски штриха сняты из списка");
        check(pipeline.lastResult().cancelledDabs > 0, "отмена: счётчик отменённых оттисков");
        checkInt(pipeline.surface()
                     .pixelAt(60, 180)
                     .alpha(),
                 0,
                 "отмена: пиксели отменённого штриха исчезли из слоя");
        checkInt(pipeline.renderImage(QRect(40, 160, 40, 40)).pixelColor(20, 20).alpha(), 0,
                 "отмена: кадр тоже без отменённого штриха");
        check(!pipeline.cancelStroke(), "отмена: повторно отменять нечего");
        checkInt(pipeline.completedStrokes(), 2, "отмена: счётчик завершённых штрихов не вырос");
        checkInt(pipeline.undoableStrokes(), 2, "отмена: отменяемые штрихи те же два");
    }

    // --- 8. Undo последнего завершённого штриха -------------------------------------------
    {
        stroke(pipeline, QPointF(30.0, 120.0), QPointF(90.0, 120.0));
        // К этому месту завершены три штриха: тесты 2, 5 и только что нарисованный.
        checkInt(pipeline.undoableStrokes(), 3, "undo: три завершённых штриха");
        check(pipeline.surface().pixelAt(60, 120).alpha() > 0, "undo: штрих на месте");

        check(pipeline.undoLastStroke(), "undo: последний штрих снят");
        checkInt(pipeline.undoableStrokes(), 2, "undo: осталось два отменяемых штриха");
        checkInt(pipeline.surface().pixelAt(60, 120).alpha(), 0, "undo: пиксели штриха убраны");
        check(pipeline.surface().pixelAt(45, 80).red() > 200, "undo: предыдущий штрих на месте");

        check(pipeline.undoLastStroke(), "undo: снят красный штрих");
        checkInt(pipeline.undoableStrokes(), 1, "undo: остался один отменяемый штрих");
        checkInt(pipeline.surface().pixelAt(45, 80).alpha(), 0, "undo: красный штрих убран");

        check(pipeline.undoLastStroke(), "undo: снят последний штрих");
        checkInt(pipeline.undoableStrokes(), 0, "undo: отменяемых больше нет");
        checkInt(pipeline.surface().pixelAt(60, 30).alpha(), 0, "undo: холст очищен от штрихов");
        check(!pipeline.undoLastStroke(), "undo: отменять больше нечего");
        checkInt(pipeline.completedStrokes(), 0, "undo: счётчик завершённых штрихов вернулся к нулю");
    }

    // --- 8a. Сброс истории холста перед изменением состава слоёв ---------------------------
    {
        vt::CanvasPipeline history;
        stroke(history, QPointF(40.0, 40.0), QPointF(80.0, 40.0));
        check(history.surface().pixelAt(60, 40).alpha() > 0,
              "сброс истории: завершённый штрих остаётся на холсте");
        check(history.undoLastStroke(), "сброс истории: undo доступен до сброса");
        check(history.redoLastStroke(), "сброс истории: redo доступен до сброса");

        history.clearUndoHistory();
        checkInt(history.undoableStrokes(), 0, "сброс истории: завершённые штрихи забыты");
        check(!history.undoLastStroke(), "сброс истории: undo больше недоступен");
        check(!history.redoLastStroke(), "сброс истории: redo больше недоступен");
        check(history.surface().pixelAt(60, 40).alpha() > 0,
              "сброс истории: очистка undo не удаляет текущие пиксели");
    }

    // --- 8b. Pruning redo after a new document edit preserves earlier undo entries ---------
    {
        vt::CanvasPipeline history;
        stroke(history, QPointF(30.0, 30.0), QPointF(60.0, 30.0));
        stroke(history, QPointF(30.0, 70.0), QPointF(60.0, 70.0));
        check(history.undoLastStroke(), "очистка redo: последний штрих отменён");
        history.clearRedoHistory();
        check(!history.canRedoStroke(), "очистка redo: отменённый штрих удалён из redo");
        check(history.undoLastStroke(), "очистка redo: предыдущий undo сохранён");
        check(history.surface().extent().isEmpty(), "очистка redo: предыдущий штрих тоже отменён");
    }

    // --- 9. Вид холста: зум и панорама ---------------------------------------------------
    {
        vt::CanvasView view;
        view.setViewportSize(QSize(800, 600));
        check(view.isIdentity(), "вид: по умолчанию зум 1 и без сдвига");
        check(view.canvasToScreen(QPointF(10.0, 10.0)) == QPointF(10.0, 10.0), "вид: 1:1 без сдвига");
        check(view.visibleCanvasRect() == QRect(0, 0, 800, 600), "вид: видимая область 800×600");

        view.setZoom(2.0);
        checkNear(int(view.zoom() * 100.0), 200, 1, "вид: зум 200 %");
        // setZoom держит центр вьюпорта на той же точке канвы (как «100 %» в Krita),
        // поэтому при зуме 2 видно 400×300 канвы с центром в (400,300).
        check(view.screenToCanvas(QPointF(400.0, 300.0)) == QPointF(400.0, 300.0),
              "вид: центр вьюпорта не сместился при зуме");
        check(view.visibleCanvasRect() == QRect(200, 150, 400, 300), "вид: при зуме 2 видно 400×300");
        const QPointF scaled = view.canvasToScreen(QPointF(210.0, 160.0));
        check(qRound(scaled.x()) == 20 && qRound(scaled.y()) == 20, "вид: канва ×2 вокруг центра");

        const QPointF anchor(500.0, 400.0);
        const QPointF before = view.screenToCanvas(anchor);
        view.zoomStep(anchor, 1);
        const QPointF after = view.screenToCanvas(anchor);
        check(std::abs(before.x() - after.x()) < 0.5 && std::abs(before.y() - after.y()) < 0.5,
              "вид: зум держит точку под курсором");
        check(view.zoom() > 2.0, "вид: колесо вперёд увеличивает");

        view.setZoom(1.0);
        view.setPan(QPointF(0.0, 0.0));
        view.panBy(QPointF(100.0, 50.0));
        check(view.canvasToScreen(QPointF(0.0, 0.0)) == QPointF(100.0, 50.0), "вид: панорама сдвигает");
        check(view.visibleCanvasRect().topLeft() == QPoint(-100, -50), "вид: панорама меняет видимую область");
        const QPointF roundTrip = view.screenToCanvas(view.canvasToScreen(QPointF(37.0, -12.0)));
        check(std::abs(roundTrip.x() - 37.0) < 0.001 && std::abs(roundTrip.y() + 12.0) < 0.001,
              "вид: экран↔канва взаимно обратны");

        view.reset();
        check(view.isIdentity(), "вид: сброс возвращает 1:1");
    }

    // --- 10. Серия штрихов подряд ---------------------------------------------------------
    {
        vt::CanvasPipeline series;
        series.setPaintColor(QColor(30, 90, 200, 255));
        for (int i = 0; i < 5; ++i) {
            const qreal y = 20.0 + i * 20.0;
            stroke(series, QPointF(20.0, y), QPointF(120.0, y));
            check(!series.hasOpenedStroke(), "серия: после каждого штриха очередь пуста");
            check(!series.strokeRunning(), "серия: после каждого штриха нет открытой стратегии");
        }
        checkInt(series.completedStrokes(), 5, "серия: пять завершённых штрихов");
        checkInt(series.undoableStrokes(), 5, "серия: все пять отменяемы");
        const QImage frame = series.renderImage(QRect(0, 0, 160, 140));
        for (int i = 0; i < 5; ++i) {
            const QColor pixel = frame.pixelColor(70, 20 + i * 20);
            check(pixel.alpha() > 240, "серия: каждый штрих виден в кадре");
            checkNear(pixel.blue(), 200, 4, "серия: цвет штриха в кадре");
        }
        while (series.undoLastStroke()) {
        }
        checkInt(series.undoableStrokes(), 0, "серия: undo очистил все штрихи");
        checkInt(series.surface().extent().isEmpty() ? 0 : 1, 0, "серия: слой пуст после undo всех штрихов");
    }

    // --- 11. Brush dynamics: Compose-style curve interpolation and endpoint taper ----------
    {
        vt::BrushSpacingSettings settings;
        settings.dabWidth = 18.0;
        settings.dabHeight = 18.0;
        settings.pressureControlsSize = false;
        settings.interpolation = QStringLiteral("STRONG");
        settings.taperEnabled = true;
        settings.taperEntryLength = 10.0;
        settings.taperExitLength = 10.0;
        settings.taperStrength = 1.0;
        vt::CanvasPipeline pipeline;
        pipeline.setBrushPreset(vt::BrushPreset(settings));
        pipeline.beginInputStroke(QPointF(10, 20), 1.0, 0.0);
        pipeline.extendInputStroke(QPointF(25, 20), 1.0, 8.0);
        pipeline.extendInputStroke(QPointF(40, 32), 1.0, 16.0);
        pipeline.finishInputStroke(QPointF(55, 20), 1.0, 24.0);
        const auto& dabs = pipeline.dabsForTest();
        check(dabs.size() > 20, "Strong interpolation densifies sparse pointer events");
        if (dabs.size() > 8) {
            const qreal firstRadius = dabs.front().size.x();
            const qreal middleRadius = dabs[dabs.size() / 2].size.x();
            const qreal lastRadius = dabs.back().size.x();
            check(firstRadius < middleRadius && lastRadius < middleRadius,
                  "taper scales both stroke endpoints relative to the body");
            check(QLineF(dabs.back().pos, QPointF(55, 20)).length() < 3.0,
                  "interpolation closes the curve at the released pointer position");
        }
        const QRect strokeExtent = pipeline.surface().extent();
        check(pipeline.undoLastStroke(), "interpolated/tapered stroke remains one undo transaction");
        check(pipeline.surface().extent().isEmpty(), "undo removes the final tapered raster pass");
        check(pipeline.redoLastStroke(), "redo replays the interpolated/tapered stroke transaction");
        check(pipeline.surface().extent() == strokeExtent,
              "redo restores tapered pixels and their original bounds");
        check(pipeline.undoLastStroke(), "tapered transaction can be undone again after redo");
    }

    // --- 12. Rectangular selection transform: clear source, preserve overlap, move pixels ---
    {
        vt::TileSurface selected;
        selected.stampDab(QPointF(10, 10), 3.0, QColor(20, 140, 220), 1.0, 1.0);
        check(selected.movePixels(QRect(7, 7, 7, 7), QPoint(2, 0)),
              "selection transform moves a bounded region by integer canvas pixels");
        check(selected.pixelAt(8, 10).alpha() == 0,
              "selection transform clears the source-only pixels left behind by an overlapping move");
        check(selected.pixelAt(12, 10).blue() > 180,
              "selection transform preserves the selected pixels at their destination");
        check(!selected.movePixels(QRect(100, 100, 4, 4), QPoint(1, 0)),
              "selection transform rejects an empty source without mutating the surface");
    }

    // --- 13. Собственный проект: timeline/cel/layer/onion round-trip + PNG sequence ---
    {
        QTemporaryDir temp;
        vt::LayerStack sourceLayers;
        const int sourceLayerId = sourceLayers.addLayer(QStringLiteral("Ink"));
        const int discardedId = sourceLayers.addLayer(QStringLiteral("Discarded"));
        sourceLayers.removeLayer(discardedId);
        const int stableLayerId = sourceLayers.addLayer(QStringLiteral("Stable ID"));
        sourceLayers.setOpacity(sourceLayerId, 0.72);
        sourceLayers.setVisible(sourceLayerId, true);
        vt::TimelineModel sourceTimeline;
        const int trackId = sourceTimeline.addTrack(QStringLiteral("Ink track"), sourceLayerId, false);
        const int celId = sourceTimeline.celIdAt(trackId, 0);
        sourceLayers.setActiveCel(sourceLayerId, celId);
        sourceLayers.ensureCelSurface(sourceLayerId, celId).stampDab(QPointF(12, 9), 3.0,
                                                                       QColor(210, 40, 80), 1.0, 1.0);
        vt::OnionSkinSettings onion;
        onion.enabled = true; onion.before = 2; onion.after = 3;
        onion.opacity = 0.47f; onion.keyframesOnly = true;
        vt::BrushSpacingSettings brushSettings;
        brushSettings.name = QStringLiteral("Project pen");
        brushSettings.tool = QStringLiteral("MARKER");
        brushSettings.interpolation = QStringLiteral("STRONG");
        brushSettings.taperStrength = 0.84;
        const vt::BrushPreset projectBrush(brushSettings);
        const QColor projectColor(18, 72, 190, 230);
        const QString projectPath = temp.filePath(QStringLiteral("roundtrip.vtp"));
        QString error;
        check(vt::ProjectIO::saveProject(projectPath, sourceLayers, sourceTimeline, onion,
                                         &error, &projectBrush, &projectColor),
              "project file saves atomically");
        vt::LayerStack restoredLayers;
        vt::TimelineModel restoredTimeline;
        vt::OnionSkinSettings restoredOnion;
        int restoredActive = -1;
        vt::BrushPreset restoredBrush;
        QColor restoredColor;
        check(vt::ProjectIO::loadProject(projectPath, restoredLayers, restoredTimeline,
                                         restoredOnion, &restoredActive, &error,
                                         &restoredBrush, &restoredColor),
              "project round-trip loads");
        check(restoredTimeline.frameCount() == 1 && restoredTimeline.tracks().size() == 1,
              "project restores timeline tracks and frame count");
        check(restoredLayers.layerCount() == 2 && restoredLayers.name(restoredActive) == QStringLiteral("Ink"),
              "project restores layer order/name and active layer");
        check(restoredLayers.layerById(stableLayerId) &&
                  restoredLayers.name(stableLayerId) == QStringLiteral("Stable ID"),
              "project preserves non-contiguous stable layer IDs for undo snapshots");
        checkNear(qRound(restoredLayers.opacity(restoredActive) * 100), 72, 1,
                  "project restores layer opacity");
        const int restoredCel = restoredTimeline.celIdAt(restoredTimeline.tracks().front().id, 0);
        const vt::TileSurface* restoredSurface = restoredLayers.celSurface(restoredActive, restoredCel);
        check(restoredSurface && restoredSurface->pixelAt(12, 9).red() > 190,
              "project restores cel pixel buffer");
        check(restoredOnion.enabled && restoredOnion.before == 2 && restoredOnion.after == 3 &&
                  restoredOnion.keyframesOnly,
              "project restores onion skin settings");
        check(restoredBrush.settings().name == QLatin1String("Project pen") &&
                  restoredBrush.settings().tool == QLatin1String("MARKER") &&
                  restoredBrush.settings().interpolation == QLatin1String("STRONG"),
              "project restores the portable brush preset");
        checkNear(qRound(restoredBrush.settings().taperStrength * 100), 84, 1,
                  "project restores brush dynamics");
        check(restoredColor == projectColor, "project restores the active paint color");

        QFile originalProject(projectPath);
        QJsonObject legacyRoot;
        if (originalProject.open(QIODevice::ReadOnly))
            legacyRoot = QJsonDocument::fromJson(originalProject.readAll()).object();
        originalProject.close();
        legacyRoot.remove(QStringLiteral("brushPresetXml"));
        legacyRoot.remove(QStringLiteral("paintColor"));
        const QString legacyPath = temp.filePath(QStringLiteral("legacy.vtp"));
        QFile legacyProject(legacyPath);
        check(legacyProject.open(QIODevice::WriteOnly) &&
                  legacyProject.write(QJsonDocument(legacyRoot).toJson()) > 0,
              "legacy project fixture without brush metadata is writable");
        legacyProject.close();
        vt::BrushSpacingSettings legacyDefaults;
        legacyDefaults.name = QStringLiteral("Keep current brush");
        vt::BrushPreset retainedBrush(legacyDefaults);
        const QColor retainedColor(145, 90, 12);
        QColor legacyColor = retainedColor;
        vt::LayerStack legacyLayers;
        vt::TimelineModel legacyTimeline;
        vt::OnionSkinSettings legacyOnion;
        check(vt::ProjectIO::loadProject(legacyPath, legacyLayers, legacyTimeline, legacyOnion,
                                         nullptr, &error, &retainedBrush, &legacyColor),
              "legacy version-one project without brush metadata still loads");
        check(retainedBrush.settings().name == QLatin1String("Keep current brush") &&
                  legacyColor == retainedColor,
              "legacy project preserves current brush and color defaults");
        const QString sequenceDir = temp.filePath(QStringLiteral("sequence"));
        check(vt::ProjectIO::exportPngSequence(sequenceDir, restoredLayers, restoredTimeline, &error),
              "PNG sequence export succeeds");
        const QImage exported(QDir(sequenceDir).filePath(QStringLiteral("frame_0001.png")));
        const QRect exportedBounds = restoredSurface ? restoredSurface->extent() : QRect();
        check(!exported.isNull() && exported.pixelColor(12 - exportedBounds.x(), 9 - exportedBounds.y()).alpha() > 0,
              "PNG sequence contains the active cel pixels");
        const QString zipPath = temp.filePath(QStringLiteral("frames.zip"));
        check(vt::ProjectIO::exportPngZip(zipPath, restoredLayers, restoredTimeline, &error),
              "ZIP export writes a frame archive");
        QFile zipFile(zipPath);
        check(zipFile.open(QIODevice::ReadOnly), "ZIP archive is readable after commit");
        const QByteArray zipBytes = zipFile.readAll();
        check(zipBytes.startsWith(QByteArray("PK\x03\x04", 4)) &&
                  zipBytes.contains(QByteArray("frame-000000.png")) &&
                  zipBytes.lastIndexOf(QByteArray("PK\x05\x06", 4)) == zipBytes.size() - 22,
              "ZIP uses interoperable local entry and end-directory signatures");
    }

    if (g_failures == 0) {
        std::printf("OK: сквозной путь холста — штрих → очередь → тайлы → кадр → отмена\n");
        return 0;
    }
    std::printf("FAILED: %d проверок\n", g_failures);
    return 1;
}
