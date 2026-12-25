# Спринт 18 — горячий путь штриха, смоук и единый нативный хост

Отчёт о прогоне по трём открытым дефектам после мержа PR #15 (`a78694d`) и
диагностического патча `f3deea7`. Все правки — только в `compose/`, `qt/` не тронут.

## 1. Зависание при перетаскивании окна на стартовом экране

**Что было.** Стек `vibetoon-edt-watchdog: EDT занят >1.5 c` указывал в
`Direct3DContextHandler.flush <- ContextHandler.draw <- Direct3DRedrawer.drawAndSwap <-
SkiaLayer.tryRedrawImmediately <- SkiaLayer.paint <- WindowSkiaLayerComponent <-
RepaintManager.paintDoubleBuffered`. Архитектура оставалась гибридной: холст редактора —
нативная D3D11-поверхность в `SwingPanel`, а окно Compose целиком рисует Skiko через
собственный D3D-путь (`SkiaLayer`), и во время модального цикла перетаскивания окна этот
flush выполняется на EDT.

**Что сделано в этом проходе.**
- Инвариант единого хоста зафиксирован и стал проверяемым: `RenderThreadAccessGuard`
  (`compose/desktop/.../RenderThreadAccessGuard.kt`) считает обращения к D3D-хосту по
  потокам; все точки `present`/`present-stretched`/`resize` в `RendererPreview` идут через
  него, а нарушение попадает в лог и в `hostAccessDiagnostics()`.
- Нативная сторона считает обращения не с рабочего потока (`чужой-поток=` в строке
  статистики кадра) и по-прежнему принадлежит одному потоку `vibetoon-render`.
- Тест `RenderThreadAccessGuardTest` проверяет серию из 200 move/resize событий: с EDT —
  ноль обращений к D3D, вся работа (`present`, `resize`) — только из `vibetoon-render`.
- `ResizeBuffers` и `Present` не выполняются на EDT: `resizeHost`/`attachPresentSurface`/
  `presentInteractiveFrame`/`presentStretchedFrame` вызываются из задачи воркера, а EDT
  только складывает намерение и переставляет таймер.

**Что остаётся.** Полная замена поверхности окна Compose (Skiko) на нативный D3D11-хост
(HWND + swapchain владеет приложение, а Compose отдаёт только UI-кадры) в этом проходе не
сделана: это переписывание оконного слоя UI, а не точечная правка. Инвариант «EDT не
трогает D3D и не ждёт GPU» проверяется тестом и счётчиками; сам `SkiaLayer` как путь
отрисовки UI остаётся и должен быть заменён следующим шагом (см. «Остаётся проверить
вручную»).

## 2. Провалы и «залипание» курсора при быстром рисовании

**Что было.** При быстром ведении кистью FPS падал со 166,8 до 0,2 кадр/с, регион
раздувался с 400 до 3668, мазки пропадали. Две причины:

1. `captureStrokeBefore()` на каждом касании пера делал **полный** `readLayer()`:
   staging-текстура размером со весь слой (4800x7000 = 134 МБ), `CopyResource` всего слоя
   и блокирующий `Map(READ)`. `commitStrokePatch()` на UP читал слой ещё раз целиком.
2. Переполнение кольцевой очереди ввода **отменяло штрих**
   (`inputOverflowed()` → `cancelMouseStroke()`), из-за чего на холсте оставалась «линия
   из точечек».

**Что сделано.**
- `StrokeSampleQueue.coalesceMoves()` + `StrokeInputPipeline`: переполнение больше не
  отменяет штрих. Очередь вытесняет каждый второй промежуточный MOVE-сэмпл, всегда сохраняя
  `DOWN`/`UP`/`CANCEL` и **самую новую** точку пера; при исчерпании коалесинга вытесняется
  самый старый сэмпл. Память ограничена ёмкостью очереди, в полёте не больше
  `MAX_IN_FLIGHT_DRAINS = 2` задач дренажа (1–2 «кадра» запаздывания).
- `RendererPreview` переведён на пайплайн: `inputOverflowed()`/отмена штриха удалены,
  осталась диагностика (`переполнений=… коалесировано=… принудительно=… в полёте=…`).
- Горячий путь рисования больше не читает слой с GPU:
  - «before» для Undo берётся из **CPU-копии слоя** (`LayerMirror`, бюджет 320 МБ, LRU),
    которая заполняется тем, что и так приходит при загрузке слоя/патчами;
  - снимок «after» — `beginLayerSnapshot()` по **грязному прямоугольнику** в
    переиспользуемую staging-текстуру, а пиксели забирает `pollLayerSnapshot()` на
    следующем такте воркера через `Map(D3D11_MAP_FLAG_DO_NOT_WAIT)`; пока снимок не готов,
    штрих считается незавершённым (`pendingPatchWaiting`), и Undo откладывается, а не
    теряется;
  - Undo/Redo пишут только прямоугольник (`uploadLayerRegion`, `UpdateSubresource` с
    `D3D11_BOX`) вместо «прочитать весь слой → загрузить весь слой».
- Диагностика: `history-readback=`, `snapshot-poll=`, `штрих-readback=` (обязан быть 0),
  `кэш-слоя=`, `промах-кэша=`, `чужой-поток=`. Kotlin пишет предупреждение, если
  `strokeReadbacks()` вырос за штрих.
- Тест на 20 000 точек переписан на **production-путь**: `StrokeInputPipelineTest`
  прогоняет зигзаг через реальный пайплайн с медленным потребителем и проверяет, что
  штрих не отменяется, DOWN/UP доходят по одному разу, порядок точек сохраняется,
  коалесинг срабатывает, принудительных потерь нет, очередь не растёт и слотов дренажа
  не больше двух.

## 3. Смоук при `readback=0`

**Что было.** Инструмента не было вовсе; «правильная» реализация через чтение слоя на
каждый оттиск дала бы ровно тот stall, из-за которого падал FPS.

**Что сделано.** Перенос пигмента считается на CPU по CPU-копии слоя:
- `render/SmudgePolicy.h/.cpp` — портируемая политика: `PigmentCarrier` (сетка 4x4
  premultiplied-пигмента), забор из CPU-копии (`pickUp`), подмешивание свежего пигмента раз
  в радиус пути (`pickupWeight`), истощение по пути (`depletionPerPx`), затухание по длине
  переноса (`lengthPx`), влияние давления (`pressureInfluence`) и шаг оттисков (`spacing`).
  Цвет оттиска — **пигмент холста**, а не краска пресета.
- Нативный хост: инструмент `tool=3` (`StrokeTool.SMUDGE`), `setSmudgeParams(...)`,
  оттиски уходят в тот же `paintDabBatch` (per-instance цвет уже поддерживается), с той же
  компенсацией перекрытия, что у кисти.
- Undo/Redo, миниатюра слоя и dirty rect — общий путь штриха (патч по dirty rect), поэтому
  смоук отменяется и повторяется как обычный мазок.
- Тесты: `SmudgePolicyTest` (политика), блок «смоук через реальный хост» в
  `D3D11RendererSmoke` (readback=0, перенос пигмента, Undo/Redo, прямоугольник патча) и
  блок смоука в `PenHostSmoke` (JNI-путь).

**Ограничение, которое надо знать.** Пигмент забирается из CPU-копии слоя, а копия внутри
штриха намеренно не обновляется: она — источник «before»-пикселей для Undo и для отката по
бюджету, и если писать в неё смазанные пиксели, отмена стала бы приблизительной. Поэтому
повторный проход смоуком по уже размазанному месту подхватывает цвет, который был там **до**
штриха (в чистых местах это «нечего размазывать»). Обновление копии происходит на UP, по
снимку прямоугольника, поэтому со второго штриха данные точные. Полноценный «живой» носитель
(тайловый буфер штриха) — следующий шаг; на критерий `readback=0` это не влияет.

**Критерий приёмки `readback=0`** проверяется счётчиком `штрих-readback`:
за весь цикл `DOWN → MOVE* → UP` он остаётся нулевым, полного `readLayer()` нет ни на
касании, ни на UP. Чтения области для Undo-патча происходят **после** завершения штриха,
по прямоугольнику и без блокирующего `Map`; они учитываются отдельно
(`history-readback=`, `snapshot-poll=`).

## Изменённые файлы

Нативная часть (`compose/app/src/main/cpp`):
- `render/SmudgePolicy.h`, `render/SmudgePolicy.cpp` — политика смоука (новое);
- `render/StrokeHistoryPolicy.h`, `render/StrokeHistoryPolicy.cpp` — план снимка области
  штриха, бюджет, конечное отложенное ожидание (новое);
- `render/d3d11/VibeToonRendererD3D11.h/.cpp` — `beginLayerSnapshot`/`pollLayerSnapshot`
  (DO_NOT_WAIT), `readLayerRegion`, `uploadLayerRegion`, счётчики `historySnapshots`,
  `snapshotPolls`, `regionReadbacks`, `strokeReadbacks`, `regionUploads`;
- `desktop/DesktopRenderHost.h/.cpp` — CPU-копия слоя (LRU), отказ от полного `readLayer()`
  на штрихе, отложенный Undo-патч, откат штриха и отмена по копии, запись региона вместо
  полного слоя, `setSmudgeParams`, счётчики `strokeReadback`/`chужой-поток`;
- `desktop/DesktopBridge.cpp` — JNI: `pollStrokePatch`, `strokePatchPending`,
  `strokeReadbacks`, `setSmudgeParams`;
- `CMakeLists.txt` — новые источники и тесты `SmudgePolicy`, `StrokeHistoryPolicy`, хост в
  составе `D3D11RendererSmoke`.

Тесты (`compose/app/src/test/cpp`, `compose/desktop`):
- `SmudgePolicyTest.cpp`, `StrokeHistoryPolicyTest.cpp` (новые, портируемые);
- `D3D11RendererSmoke.cpp` — снимок прямоугольника без полного чтения слоя, запись региона,
  смоук через реальный хост с readback=0 и Undo/Redo;
- `compose/desktop/jni-smoke/.../NativeSmoke.java`, `PenHostSmoke.java` — отложенный патч и
  JNI-тест смоука.

Kotlin (`compose/desktop/src`):
- `StrokeSampleQueue.kt` — коалесинг, `dropOldest`, счётчики;
- `StrokeInputPipeline.kt` (новое) — production-пайплайн ввода с backpressure;
- `RendererPreview.kt` — пайплайн вместо отмены штриха, отложенный Undo-патч, параметры
  смоука, учёт обращений к D3D по потокам;
- `SmudgeSettings.kt` (новое), `RenderThreadAccessGuard.kt` (новое);
- `StrokeTool.SMUDGE`, `StudioTool.SMUDGE` (+ глиф, подпись, буква `s`, пресеты);
- `NativeSmoke.kt` — новые JNI-точки;
- тесты `StrokeInputPipelineTest.kt`, `SmudgeSettingsTest.kt`,
  `RenderThreadAccessGuardTest.kt`.

CI и документация:
- `.github/workflows/sprint1-native.yml` — шаги `smudge pigment policy`,
  `stroke history snapshot policy`;
- `.github/workflows/compose-kotlin-check.yml` (новое) — быстрая компиляция Kotlin и чистые
  тесты горячего пути;
- этот документ.

## Остаётся проверить вручную на Windows 11 / GTX 1650

1. Перетаскивание стартового окна: нет ли `vibetoon-edt-watchdog: EDT занят >1.5 c` в логе
   (`VtLog`), нет ли `чужой-поток>0` в строке `renderStats`. Полная замена Skiko-поверхности
   окна на нативный хост **не** входит в этот проход — если зависание повторится, стек
   снова будет указывать в `SkiaLayer.paint`, и это следующий шаг работы.
2. Быстрый зигзаг кистью (20 000+ точек, стилус 240–1000 Гц): FPS не должен падать до
   единиц, `регион` не должен раздуваться, штрих не должен рваться; в логе допустимы
   строки `очередь ввода: переполнений=… коалесировано=…`, но не «штрих отменяется».
3. Смоук (панель инструментов, у инструмента своя иконка-«палец»; отдельного
   шортката нет — `S` уже занят сохранением): `штрих-readback=0` в строке статистики после серии
   мазков, реальный перенос цвета вдоль траектории, Undo/Redo и миниатюра слоя.
4. Отсутствие регрессий по чек-листу: D3D11 (`NVIDIA GeForce GTX 1650`, `warp=0`), кэш
   шейдеров, открытие/сохранение проектов, PSD-импорт, экспорт, DPI/фокус/горячие клавиши.
