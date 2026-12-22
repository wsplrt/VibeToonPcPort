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
#include "CanvasHostWidget.h"
#include "CanvasView.h"
#include "DxgiSwapChain.h"
#include "ProjectIO.h"
#include "TileSurface.h"
#include "BucketFill.h"
#include "TemporaryEraser.h"

#include <QApplication>
#include <QColor>
#include <QDir>
#include <QEventLoop>
#include <QFileInfo>
#include <QImage>
#include <QTemporaryDir>
#include <QPointF>
#include <QRect>
#include <QSize>
#include <QString>
#include <QStringList>
#include <QTimer>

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
    QApplication app(argc, argv);

    // DXGI buffer/viewport geometry is a pure contract used by the native ResizeBuffers and
    // Present path, so guard zero-size minimize and full-frame dimensions without a GPU.
    {
        const vt::DxgiBufferLayout minimized{QSize(0, 0)};
        const vt::DxgiBufferLayout resized{QSize(640, 360)};
        check(!minimized.isValid() && minimized.viewport().isEmpty(), "DXGI resize: 0x0 is rejected safely");
        check(resized.isValid() && resized.viewport() == QRect(0, 0, 640, 360),
              "DXGI resize: viewport/scissor follow the backbuffer dimensions");
        check(resized.acceptsFrame(QSize(640, 360)) && !resized.acceptsFrame(QSize(640, 359)),
              "DXGI Present requires a full frame matching the resized buffer");
        check(vt::DxgiBufferLayout::physicalPixelSize(QSize(832, 639), 1.0) == QSize(832, 639),
              "DXGI buffer dimensions equal logical size at 100% device scale");
        check(vt::DxgiBufferLayout::physicalPixelSize(QSize(832, 639), 1.5) == QSize(1248, 959),
              "DXGI buffer dimensions are rounded physical pixels at high DPI");
        check(vt::DxgiBufferLayout::physicalPixelSize(QSize(832, 639), 0.0).isEmpty(),
              "DXGI physical dimensions reject a nonpositive device scale");
    }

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
        const quint64 revisionBeforeStroke = pipeline.surface().revision();
        const QImage frameBeforeStroke = pipeline.renderImage(QRect(0, 0, 128, 128));
        pipeline.beginStroke(QPointF(30.0, 30.0));
        check(pipeline.strokeRunning(), "штрих: после касания идёт");
        check(pipeline.hasOpenedStroke(), "штрих: в очереди есть открытый штрих");
        checkInt(pipeline.dabCount(), 1, "штрих: первый оттиск в точке касания");
        checkInt(pipeline.tiledDabs(), 1, "штрих: первый оттиск уже в тайлах");
        check(!pipeline.surface().extent().isEmpty(), "штрих: тайловый слой получил extent");
        check(pipeline.surface().tileCount() > 0, "штрих: физический счётчик занятых тайлов стал больше нуля");

        pipeline.extendStrokeTo(QPointF(60.0, 30.0));
        pipeline.finishStroke(QPointF(90.0, 30.0));
        check(!pipeline.strokeRunning(), "штрих: завершён, стратегии нет");
        check(!pipeline.hasOpenedStroke(), "штрих: очередь пуста, зависших штрихов нет");
        check(pipeline.queue().isEmpty(), "штрих: очередь штрихов пуста");
        check(pipeline.queue().executedJobs() >= 4, "штрих: джобы init/dab/x2/finish выполнены");
        checkInt(pipeline.undoableStrokes(), 1, "штрих: он отменяем");
        checkInt(pipeline.completedStrokes(), 1, "штрих: счётчик завершённых штрихов");
        check(pipeline.surface().revision() > revisionBeforeStroke,
              "renderer invalidation: active cel pixel revision advances after input");
        const QImage frameAfterStroke = pipeline.renderImage(QRect(0, 0, 128, 128));
        check(frameBeforeStroke.pixelColor(60, 30) != frameAfterStroke.pixelColor(60, 30),
              "renderer invalidation: updated composite frame contains the new dab");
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

        // Zoomed-out dirty bounds well beyond the visible scene must not schedule a full repaint.
        view.setViewportSize(QSize(100, 80));
        view.setZoom(0.05);
        view.setPan(QPointF(0.0, 0.0));
        check(view.visibleScreenRectForCanvasRect(QRect(10000, 10000, 16, 16)).isEmpty(),
              "вид: zoom-out отсекает грязный прямоугольник вне viewport");
        const QRect clipped = view.visibleScreenRectForCanvasRect(QRect(-20, -20, 40, 40));
        check(!clipped.isEmpty() && QRect(QPoint(0, 0), view.viewportSize()).contains(clipped),
              "вид: zoom-out ограничивает частично видимый dirty rect границами viewport");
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

    // --- 11. Собственный проект: timeline/cel/layer/onion round-trip + PNG sequence ---
    {
        QTemporaryDir temp;
        vt::LayerStack sourceLayers;
        const int sourceLayerId = sourceLayers.addLayer(QStringLiteral("Ink"));
        sourceLayers.setOpacity(sourceLayerId, 0.72);
        sourceLayers.setVisible(sourceLayerId, true);
        sourceLayers.setLocked(sourceLayerId, true);
        vt::TimelineModel sourceTimeline;
        const int trackId = sourceTimeline.addTrack(QStringLiteral("Ink track"), sourceLayerId, false);
        const int celId = sourceTimeline.celIdAt(trackId, 0);
        sourceLayers.setActiveCel(sourceLayerId, celId);
        sourceLayers.ensureCelSurface(sourceLayerId, celId).stampDab(QPointF(12, 9), 3.0,
                                                                       QColor(210, 40, 80), 1.0, 1.0);
        vt::OnionSkinSettings onion;
        onion.enabled = true; onion.before = 2; onion.after = 3;
        onion.opacity = 0.47f; onion.keyframesOnly = true;
        const QString projectPath = temp.filePath(QStringLiteral("roundtrip.vtp"));
        QString error;
        check(vt::ProjectIO::saveProject(projectPath, sourceLayers, sourceTimeline, onion, &error),
              "project file saves atomically");
        vt::LayerStack restoredLayers;
        vt::TimelineModel restoredTimeline;
        vt::OnionSkinSettings restoredOnion;
        int restoredActive = -1;
        check(vt::ProjectIO::loadProject(projectPath, restoredLayers, restoredTimeline,
                                         restoredOnion, &restoredActive, &error),
              "project round-trip loads");
        check(restoredTimeline.frameCount() == 1 && restoredTimeline.tracks().size() == 1,
              "project restores timeline tracks and frame count");
        check(restoredLayers.layerCount() == 1 && restoredLayers.name(restoredActive) == QStringLiteral("Ink"),
              "project restores layer name and active layer");
        checkNear(qRound(restoredLayers.opacity(restoredActive) * 100), 72, 1,
                  "project restores layer opacity");
        check(restoredLayers.isLocked(restoredActive), "project restores layer lock state");
        const int restoredCel = restoredTimeline.celIdAt(restoredTimeline.tracks().front().id, 0);
        const vt::TileSurface* restoredSurface = restoredLayers.celSurface(restoredActive, restoredCel);
        check(restoredSurface && restoredSurface->pixelAt(12, 9).red() > 190,
              "project restores cel pixel buffer");
        check(restoredOnion.enabled && restoredOnion.before == 2 && restoredOnion.after == 3 &&
                  restoredOnion.keyframesOnly,
              "project restores onion skin settings");
        const QString sequenceDir = temp.filePath(QStringLiteral("sequence"));
        check(vt::ProjectIO::exportPngSequence(sequenceDir, restoredLayers, restoredTimeline, &error),
              "PNG sequence export succeeds");
        const QImage exported(QDir(sequenceDir).filePath(QStringLiteral("frame_0001.png")));
        const QRect exportedBounds = restoredSurface ? restoredSurface->extent() : QRect();
        check(!exported.isNull() && exported.pixelColor(12 - exportedBounds.x(), 9 - exportedBounds.y()).alpha() > 0,
              "PNG sequence contains the active cel pixels");
    }

    // --- 12. Bucket Fill: closed contours, tolerance, grow/shrink and no-op edges ---------
    {
        QImage enclosed(16, 16, QImage::Format_ARGB32);
        enclosed.fill(Qt::white);
        for (int x = 3; x <= 12; ++x) {
            enclosed.setPixelColor(x, 3, Qt::black);
            enclosed.setPixelColor(x, 12, Qt::black);
        }
        for (int y = 3; y <= 12; ++y) {
            enclosed.setPixelColor(3, y, Qt::black);
            enclosed.setPixelColor(12, y, Qt::black);
        }
        const QRect filled = vt::BucketFill::apply(enclosed, QPoint(5, 5), QColor(220, 20, 30));
        check(!filled.isEmpty() && enclosed.pixelColor(5, 5).red() > 200,
              "bucket: closed transparent/colored region fills from its seed");
        check(enclosed.pixelColor(2, 2) == QColor(Qt::white), "bucket: disconnected exterior remains unchanged");
        check(enclosed.pixelColor(3, 5) == QColor(Qt::black), "bucket: contour boundary stays intact");

        QImage toleranceImage(3, 1, QImage::Format_ARGB32);
        toleranceImage.setPixelColor(0, 0, QColor(0, 0, 0));
        toleranceImage.setPixelColor(1, 0, QColor(10, 10, 10));
        toleranceImage.setPixelColor(2, 0, QColor(25, 25, 25));
        vt::BucketFill::apply(toleranceImage, QPoint(0, 0), Qt::red, 0);
        check(toleranceImage.pixelColor(1, 0).red() == 10, "bucket: tolerance 0 preserves adjacent different color");
        vt::BucketFill::apply(toleranceImage, QPoint(1, 0), Qt::blue, 10);
        check(toleranceImage.pixelColor(1, 0).blue() > 200 && toleranceImage.pixelColor(2, 0).red() == 25,
              "bucket: tolerance includes close RGBA colors but stops beyond threshold");

        QImage edgeImage(6, 3, QImage::Format_ARGB32);
        edgeImage.fill(Qt::black);
        for (int y = 0; y < 3; ++y) {
            edgeImage.setPixelColor(1, y, Qt::white);
            edgeImage.setPixelColor(2, y, Qt::white);
        }
        vt::BucketFill::apply(edgeImage, QPoint(1, 1), Qt::red, 0, 1);
        check(edgeImage.pixelColor(3, 1).red() > 200 && edgeImage.pixelColor(4, 1) == QColor(Qt::black),
              "bucket: grow dilates the fill mask one pixel only");

        QImage shrinkImage(6, 3, QImage::Format_ARGB32);
        shrinkImage.fill(Qt::black);
        for (int y = 0; y < 3; ++y)
            for (int x = 1; x <= 4; ++x) shrinkImage.setPixelColor(x, y, Qt::white);
        vt::BucketFill::apply(shrinkImage, QPoint(2, 1), Qt::green, 0, -1);
        check(shrinkImage.pixelColor(1, 1) == QColor(Qt::white) && shrinkImage.pixelColor(2, 1).green() > 100,
              "bucket: negative grow erodes the selection edge");

        QImage opacityImage(2, 1, QImage::Format_ARGB32);
        opacityImage.fill(Qt::white);
        vt::BucketFill::apply(opacityImage, QPoint(0, 0), QColor(255, 0, 0), 0, 0, 0.5);
        check(opacityImage.pixelColor(0, 0).red() == 255 &&
              opacityImage.pixelColor(0, 0).green() >= 126 && opacityImage.pixelColor(0, 0).green() <= 128,
              "bucket: fill opacity composites over the active cel pixels");
        check(vt::BucketFill::apply(opacityImage, QPoint(-1, 0), Qt::blue).isEmpty(),
              "bucket: out-of-image seed is ignored safely");
        QImage sameColor(3, 3, QImage::Format_ARGB32);
        sameColor.fill(Qt::red);
        check(vt::BucketFill::apply(sameColor, QPoint(1, 1), Qt::red).isEmpty(),
              "bucket: filling an already-identical color is a no-op");

        vt::CanvasPipeline fillPipeline;
        fillPipeline.setPaintColor(QColor(25, 120, 220));
        vt::TimelineModel fillTimeline;
        const int fillLayer = fillPipeline.layers().activeLayerId();
        const int fillTrack = fillTimeline.addTrack(QStringLiteral("Fill cel"), fillLayer, false);
        const int fillCel = fillTimeline.celIdAt(fillTrack, 0);
        check(fillPipeline.setTimelineFrame(fillTimeline, 0), "bucket pipeline: active exposure is bound");
        check(fillPipeline.fillArea(QPoint(4, 4), QRect(0, 0, 12, 12), 0, 0, 1.0),
              "bucket pipeline: applies to active cel");
        const vt::TileSurface* fillSurface = fillPipeline.layers().celSurface(fillLayer, fillCel);
        check(fillSurface && fillSurface->pixelAt(4, 4).blue() > 200,
              "bucket pipeline: written pixels are stored in the active cel buffer");
        check(fillPipeline.renderTimelineImage(fillTimeline, 0, QRect(0, 0, 12, 12), {})
                      .pixelColor(4, 4).blue() > 200,
              "bucket pipeline: active cel fill appears in rendered frame");
        check(fillPipeline.undoLastStroke() && fillSurface->pixelAt(4, 4).alpha() == 0,
              "bucket pipeline: one Undo restores pre-fill pixels");
        check(fillPipeline.redoLastStroke() && fillSurface->pixelAt(4, 4).blue() > 200,
              "bucket pipeline: one Redo reapplies fill pixels");
    }

    // --- 13. Real widget input adapters: active cel brush + persistent/momentary erase -----
    {
        CanvasHostWidget host;
        // Exercise a real native child-window resize: hidden top-level widgets may defer
        // both resizeEvent delivery and child HWND geometry until they are shown.
        host.show();
        app.processEvents();
        host.resize(640, 360);
        app.processEvents();
        check(host.presentationWidgetSize() == QSize(640, 360),
              "dock/host resize: native child presentation surface tracks the canvas client rect");
        check(host.view().viewportSize() == QSize(640, 360),
              "dock/host resize: canvas viewport is refreshed before the next frame");
        bool settled = false;
        QObject::connect(&host, &CanvasHostWidget::settledSizeChanged, &host,
                         [&settled](int width, int height) { settled = width > 0 && height > 0; });
        QEventLoop resizeLoop;
        host.onClientResized(600, 340);
        QTimer::singleShot(40, &host, [&host] { host.onClientResized(640, 360); });
        QTimer::singleShot(240, &resizeLoop, &QEventLoop::quit);
        resizeLoop.exec();
        check(settled, "dock resize debounce: trailing-edge timer always schedules the final full frame");
        const int layerId = host.layerStack().activeLayerId();
        vt::TimelineModel timeline;
        const int trackId = timeline.addTrack(QStringLiteral("Active cel"), layerId, false);
        const int celId = timeline.celIdAt(trackId, 0);
        check(host.setTimelineFrame(&timeline, 0), "input adapter: timeline selects an editable cel");
        host.setPaintColor(QColor(30, 170, 210));
        host.beginStrokeAt(QPointF(48, 48));
        host.extendStrokeTo(QPointF(56, 48));
        host.finishStrokeAt(QPointF(64, 48));
        const vt::TileSurface* cel = host.layerStack().celSurface(layerId, celId);
        check(cel && cel->pixelAt(56, 48).blue() > 180,
              "input adapter: brush stroke changes pixels in the active cel");
        check(cel && cel->tileCount() > 0 && host.layerStack().totalTiles() > 0,
              "input adapter: active cel allocates tiles after the first brush stroke");
        check(host.renderCanvasImage(QRect(0, 0, 100, 100)).pixelColor(56, 48).alpha() > 0,
              "input adapter: active cel pixels appear in the rendered frame");
        const QColor sampled = host.sampleColorAtScreenPos(QPointF(56, 48));
        check(sampled.isValid() && sampled.blue() > 150,
              "eyedropper: samples the visible composited pixel color");
        check(!host.sampleColorAtScreenPos(QPointF(400, 200)).isValid(),
              "eyedropper: transparent pixels do not replace the foreground color");
        const QColor beforeLockedStroke = cel->pixelAt(56, 48);
        host.layerStack().setLocked(layerId, true);
        host.beginStrokeAt(QPointF(56, 48));
        host.extendStrokeTo(QPointF(80, 48));
        host.finishStrokeAt(QPointF(80, 48));
        check(cel->pixelAt(56, 48) == beforeLockedStroke && !host.strokeRunning(),
              "input adapter: a locked layer rejects paint input");
        host.layerStack().setLocked(layerId, false);

        host.setBlendMode(QStringLiteral("erase"));
        host.beginStrokeAt(QPointF(56, 48));
        host.finishStrokeAt(QPointF(56, 48));
        check(cel->pixelAt(56, 48).alpha() == 0, "input adapter: selected eraser clears active cel pixels");

        host.setBlendMode(QStringLiteral("normal"));
        host.beginStrokeAt(QPointF(64, 48));
        host.finishStrokeAt(QPointF(64, 48));
        check(cel->pixelAt(64, 48).alpha() > 0, "input adapter: brush restores the test pixel before temporary erase");
        vt::TemporaryEraserState temporary;
        check(temporary.keyPress(false, false), "input adapter: E activates temporary eraser state");
        host.setBlendMode(temporary.active() ? QStringLiteral("erase") : QStringLiteral("normal"));
        host.beginStrokeAt(QPointF(64, 48));
        host.finishStrokeAt(QPointF(64, 48));
        check(cel->pixelAt(64, 48).alpha() == 0,
              "input adapter: temporary eraser pipeline does not leave pixels in active cel");
        temporary.keyRelease(false);
        host.setBlendMode(temporary.active() ? QStringLiteral("erase") : QStringLiteral("normal"));
        host.beginStrokeAt(QPointF(80, 48));
        host.finishStrokeAt(QPointF(80, 48));
        check(cel->pixelAt(80, 48).alpha() > 0,
              "input adapter: releasing E restores normal brush rendering");
    }

    // --- 14. Selection mask clips brush/fill and selected-pixel clear is one Undo command --
    {
        vt::CanvasPipeline clearPipeline;
        const int clearLayer = clearPipeline.layers().activeLayerId();
        vt::TimelineModel clearTimeline;
        const int clearTrack = clearTimeline.addTrack(QStringLiteral("Clear cel"), clearLayer, false);
        const int clearCelId = clearTimeline.celIdAt(clearTrack, 0);
        check(clearPipeline.setTimelineFrame(clearTimeline, 0), "selection clear: active cel is bound");
        QImage whiteCel(12, 12, QImage::Format_ARGB32); whiteCel.fill(Qt::white);
        check(clearPipeline.surface().loadImage(whiteCel), "selection clear: test cel initialized");
        clearPipeline.selection().setCanvasBounds(QRect(0, 0, 12, 12));
        clearPipeline.selection().setRect(QRect(3, 3, 4, 4));
        check(clearPipeline.clearSelectedPixels(), "selection clear: selected pixels change");
        check(clearPipeline.surface().pixelAt(4, 4).alpha() == 0 &&
              clearPipeline.surface().pixelAt(1, 1).red() > 240,
              "selection clear: outside pixels remain untouched");
        const vt::TileSurface* clearedCelBuffer = clearPipeline.layers().celSurface(clearLayer, clearCelId);
        check(clearedCelBuffer && clearedCelBuffer->pixelAt(4, 4).alpha() == 0,
              "selection clear: only the active exposure pixel buffer is edited");
        check(clearPipeline.undoLastStroke() && clearPipeline.surface().pixelAt(4, 4).alpha() == 255,
              "selection clear: one Undo restores the active cel memento");
        check(clearPipeline.redoLastStroke() && clearPipeline.surface().pixelAt(4, 4).alpha() == 0,
              "selection clear: one Redo reapplies the clear");

        vt::CanvasPipeline clippedPaint;
        clippedPaint.selection().setCanvasBounds(QRect(0, 0, 64, 64));
        clippedPaint.selection().setRect(QRect(24, 24, 16, 16));
        stroke(clippedPaint, QPointF(5, 5), QPointF(10, 5));
        check(clippedPaint.surface().pixelAt(5, 5).alpha() == 0,
              "selection paint: brush outside the mask writes no pixels");
        stroke(clippedPaint, QPointF(30, 30), QPointF(34, 30));
        check(clippedPaint.surface().pixelAt(30, 30).alpha() > 0 &&
              clippedPaint.surface().pixelAt(20, 30).alpha() == 0,
              "selection paint: brush dabs are clipped to the selected region");

        vt::CanvasPipeline clippedFill;
        const int fillLayerId = clippedFill.layers().activeLayerId();
        vt::TimelineModel selectionFillTimeline;
        const int selectionFillTrack = selectionFillTimeline.addTrack(QStringLiteral("Selection fill"), fillLayerId, false);
        const int selectionFillCel = selectionFillTimeline.celIdAt(selectionFillTrack, 0);
        check(clippedFill.setTimelineFrame(selectionFillTimeline, 0), "selection fill: active cel is bound");
        QImage fillCel(10, 10, QImage::Format_ARGB32); fillCel.fill(Qt::white);
        clippedFill.surface().loadImage(fillCel);
        clippedFill.selection().setCanvasBounds(QRect(0, 0, 10, 10));
        clippedFill.selection().setRect(QRect(2, 2, 3, 3));
        clippedFill.setPaintColor(QColor(20, 100, 220));
        check(clippedFill.fillArea(QPoint(2, 2), QRect(0, 0, 10, 10), 0, 0, 1.0),
              "selection fill: bucket accepts selected seed");
        check(clippedFill.surface().pixelAt(2, 2).blue() > 200 &&
              clippedFill.surface().pixelAt(5, 2) == QColor(Qt::white),
              "selection fill: flood fill is constrained by the mask");
        const vt::TileSurface* selectedFillBuffer = clippedFill.layers().celSurface(fillLayerId, selectionFillCel);
        check(selectedFillBuffer && selectedFillBuffer->pixelAt(2, 2).blue() > 200,
              "selection fill: writes the active exposure buffer, not the base layer surface");
    }

    // --- 15. Compose alpha-lock style: recolor existing coverage without filling transparent pixels --
    {
        vt::CanvasPipeline alphaLocked;
        QImage cel(48, 48, QImage::Format_ARGB32);
        cel.fill(Qt::transparent);
        cel.setPixelColor(24, 24, QColor(210, 40, 30, 128));
        check(alphaLocked.surface().loadImage(cel), "alpha lock: initialized semitransparent test cel");
        alphaLocked.setPaintColor(QColor(20, 120, 240));
        alphaLocked.setAlphaLockEnabled(true);
        stroke(alphaLocked, QPointF(24, 24), QPointF(24, 24));
        const QColor recolored = alphaLocked.surface().pixelAt(24, 24);
        check(recolored.alpha() == 128, "alpha lock: existing semitransparent alpha is preserved");
        check(recolored.blue() > recolored.red(), "alpha lock: existing pixel receives the new brush color");
        check(alphaLocked.surface().pixelAt(25, 24).alpha() == 0,
              "alpha lock: a transparent pixel inside the dab stays transparent");
        check(alphaLocked.setBlendMode(QStringLiteral("erase")), "alpha lock: eraser mode is available");
        stroke(alphaLocked, QPointF(24, 24), QPointF(24, 24));
        check(alphaLocked.surface().pixelAt(24, 24).alpha() == 0,
              "alpha lock: eraser still clears alpha instead of being blocked");
    }

    // --- 16. Tablet pressure must survive the direct (non-stabilized) input path -----------
    {
        vt::CanvasPipeline pressurePipeline;
        pressurePipeline.beginInputStroke(QPointF(20, 20), 0.2, 0.0);
        check(!pressurePipeline.dabsForTest().isEmpty() &&
              std::abs(pressurePipeline.dabsForTest().front().pressure - 0.2) < 1e-4,
              "input pressure: first dab uses the tablet contact pressure");
        const int beforeMovement = pressurePipeline.dabsForTest().size();
        pressurePipeline.extendInputStroke(QPointF(80, 20), 0.5, 12.0);
        bool movementPressureInterpolated = false;
        for (int i = beforeMovement; i < pressurePipeline.dabsForTest().size(); ++i) {
            const qreal dabPressure = pressurePipeline.dabsForTest()[i].pressure;
            movementPressureInterpolated |= dabPressure > 0.2 && dabPressure <= 0.5;
        }
        check(movementPressureInterpolated,
              "input pressure: direct movement interpolates pressure from the latest tablet event");
        const int beforeRelease = pressurePipeline.dabsForTest().size();
        pressurePipeline.finishInputStroke(QPointF(140, 20), 0.75, 24.0);
        bool releasePressureInterpolated = false;
        for (int i = beforeRelease; i < pressurePipeline.dabsForTest().size(); ++i) {
            const qreal dabPressure = pressurePipeline.dabsForTest()[i].pressure;
            releasePressureInterpolated |= dabPressure > 0.5 && dabPressure <= 0.75;
        }
        check(releasePressureInterpolated,
              "input pressure: final segment interpolates toward the release pressure");
    }

    if (g_failures == 0) {
        std::printf("OK: сквозной путь холста — штрих → очередь → тайлы → кадр → отмена\n");
        return 0;
    }
    std::printf("FAILED: %d проверок\n", g_failures);
    return 1;
}
