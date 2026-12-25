# Холст Qt: расследование контура кадров и штрихов

Статус: исправления внесены в `arena/c3c63ffc-vibetoonpcport`; сборка и визуальный запуск
в Windows CI ещё не подтверждены. Этот документ отделяет установленные по коду причины от
непроверенного визуального результата.

## Подтверждённая причина `тайлы: 0`

Сама строка диагностики была устаревающей, а не счётчиком, который обновлялся при штрихе.
`MainWindow::rebuildLayerTree()` выводил `layers.totalTiles()` в `m_diagnostics` (до исправления
`qt/src/MainWindow.cpp`, прежняя строка 486), но на пути ввода не было обновления этого текста.
Поэтому после `rebuildLayerTree()` в доке оставался снимок `тайлы: 0`, даже если тайловый слой
уже получил пиксели. Теперь общий вывод вынесен в `MainWindow::updateLayerDiagnostics()`; он
вызывается после начала/продолжения мазка, commit мазка и изменения zoom.

Проверенный по исходникам путь кисти не обрывается до тайлов:

1. QApplication event filter в `MainWindow::eventFilter()` маршрутизирует события от canvas и
   его дочерних виджетов в `InputRouter`; `gestureStarted()` разрешает активную exposure.
2. `CanvasHostWidget::{beginStrokeAt,extendStrokeTo,finishStrokeAt}` преобразуют координаты
   `CanvasView::screenToCanvas()` и передают их в `CanvasPipeline`.
3. `CanvasPipeline::paintNewDabsIntoTiles()` вызывает `TileSurface::stampDab()`, которая
   записывает изменённые пиксели через `KisTiledDataManager::writeBytes()`.

Это также покрывалось уже имеющимися сквозными проверками активного cel, dirty rect и изменённого
пикселя. Добавлена явная проверка `tileCount() > 0` для прямого конвейера и активного cel. Поэтому
точный дефект, объясняющий постоянную надпись `тайлы: 0`, — отсутствие обновления UI-диагностики,
а не доказанный отказ записи пикселей. Сам факт появления видимого штриха в запущенном Windows
приложении этой проверкой не доказывается.

## Подтверждённый дефект пути отображения и resize

`CanvasHostWidget` и `DxgiCanvasWidget` — разные QWidget/нативные HWND. У DXGI-виджета включены
`WA_NativeWindow`, `WA_PaintOnScreen`, `WA_OpaquePaintEvent` и `WA_NoSystemBackground`, а его
paint engine отключён. Следовательно, `update()` родительского backing store не является
достаточной инвалидацией native child. Прежний путь делал `Present` из `CanvasHostWidget::paintEvent`
и рассчитывал на то, что родительский paint будет вызван для всей занятой child-области. При
native child это не гарантировано; resize/expose мог оставить child без нового кадра.

Теперь `DxgiCanvasWidget::setFrame()` сохраняет полный кадр и вызывает `update()` самого native
child; его собственный `paintEvent` делает `Present`. `resizeEvent` child также планирует paint.
`CanvasHostWidget` по-прежнему строит полный CPU composite и оставляет QPainter fallback.

Размер swapchain рассчитывается как размер QWidget в физических пикселях (`DPR` учитывается в
`DxgiBufferLayout::physicalPixelSize`). Во время интерактивного resize используется прежняя
отложенная схема: полный промежуточный кадр масштабируется под существующий буфер, а финальный
`ResizeBuffers` делается после settle. Каждый вызов `present()` получает текущий backbuffer,
создаёт RTV, задаёт viewport/scissor, очищает target и загружает полный CPU composite перед
`Present`; после успешного resize следующий queued child paint проходит этот же полный путь.
RTV не кэшировался между кадрами, поэтому отдельного устаревшего постоянного RTV в исходном
коде не обнаружено.

По коду подтверждена недостающая child-инвалидация как дефект кадрового пути. Нельзя утверждать,
что она была единственной причиной визуальных «копий доков»: это требует запуска на Windows с
перетаскиванием dock-панелей. Полноценного визуального подтверждения пока нет.

## Krita-образец и объём переноса

В `qt/krita` присутствуют исходники ядра ввода/штрихов, тайлового хранилища, пигмента и
`KisTiledDataManager`; реализации UI-классов `KisCanvas2`, `KisAbstractCanvasWidget`,
`KisOpenGLCanvas2` и `KisToolFreehand` в данном checkout нет. Поэтому в этой правке не копировался
несуществующий связный upstream UI-блок и не добавлялись новые зависимости. Сохранена адаптация
к имеющимся `CanvasHostWidget` (контейнер и координаты), `CanvasPipeline` (штрих/dirty rect),
`TileSurface`/активному cel (пиксели) и `DxgiCanvasWidget` (нативный presentation surface).
Новых upstream-файлов Krita и изменений лицензии нет.

## Проверки

- `git diff --check` — выполнен.
- Добавлены проверки DPR 1.0/1.5, активного cel с `tileCount() > 0`, dirty rect и изменения пикселя.
- В среде агента отсутствуют `cmake`, `ctest`, Qt SDK и MSVC, поэтому Release/Debug сборки и тесты
  здесь не запускались. Обязательная Qt workflow на GitHub должна подтвердить компиляцию,
  `vibetoon-qt-dxgi-guard-tests`, полный CTest и packaged-app smoke после push.
