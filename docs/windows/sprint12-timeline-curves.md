# Спринт 12. Таймлайн, калька и кривые (порт эталона VibeToon_app)

Порт «Пункта 1» Android-эталона `VibeToon_app` на десктопный порт: группы рисунков (cel'ы) с
автоподтяжкой, расширенная калька на GPU, качество воспроизведения и кривые интерполяции.
Инструменты рисования, символы, кости и Mesh в этом спринте не менялись.

## 1. Группы рисунков (Drawing Groups / Cels)

* Длительность группы — целое число кадров `>= 1`; спаны приходят в UI из
  `EditableSessionModel.TimelineSnapshot.cels` (`CelSpan(layerId, start, length, hasArt)`).
* В `StudioTimelineDock` спан рисуется одной плиткой на всю длительность (`CelSpanCell`),
  превью первого кадра, подпись `Nf` и ручка правой границы. Ручка тянется дискретно по кадрам
  (один кадр = ширина ячейки) и применяет длину на отпускании; в тулбаре есть быстрые `Cel -1` /
  `Cel +1` и текущая длина активного спана.
* **Ripple Shift** — `RippleShift.plan(spans, targetStart, requestedLength, frameCount)`:
  последующие рисунки той же дорожки едут на `delta = newLength - oldLength`, но не левее конца
  предыдущего (`max(from + delta, prevEnd)`), поэтому разрыв сокращается ровно на сдвиг, а не
  схлопывается. Порядок применения: при удлинении — от дальнего к ближнему, при укорочении —
  от ближнего к дальнему (`RippleShift.orderedMoves`), иначе кадр затирает соседа.
* `EditableSessionModel.resizeCelGroup()` делает всю операцию в одном методе: `pushTimelineUndo()`,
  затем добавление кадров справа (`framesToAppend`), переезд рисунков, новая длительность,
  подрезка пустого хвоста (`trimTrailingEmptyFrames` не срезает кадры с рисунками других дорожек и
  не уводит таймлайн левее плейхеда), `clampCelLengths`, сброс превью. Итог: **один** `Ctrl+Z`
  возвращает и длину, и позиции всех сдвинутых кадров (проверяет `RippleShiftTest`).

## 2а. Расширенная калька на GPU

* Ядро (`render/core/ComposeCore.h`): `kMaxOnionDistance = 5`, `kMaxOnionSlots = 10`,
  `onionSlotAlpha(base, distance, falloff) = base * (1 - falloff)^(distance-1)` (значения ниже
  `1/255` не рисуются), `onionSlots(before, after, base, falloff)` — раскладка слотов: `d`-й кадр
  «до» → слот `d-1`, смещение `-d`; `d`-й «после» → слот `5 + d - 1`, смещение `+d`.
  Kotlin-зеркало — `OnionSkin.kt` (`OnionSkinSettings`, `onionSlotAlpha`, `onionSlotPlan`),
  расхождений в формулах нет (это проверяют `OnionSkinSettingsTest` и `ComposeCoreTest`).
* Рендерер: `OnionRes` хранит bbox непрозрачного содержимого (`content[0..3]`, пиксели текстуры),
  `uploadOnion` считает его по альфе и выключает слот, если кадр пустой. Проход кальки идёт
  viewport'ом по этому bbox (в пикселях холста: `floor`/`ceil` с клампом по холсту), а шейдер
  сэмплит текстуру по `(rect.xy + uv * rect.zw) / canvasSize`. Полноэкранных проходов на слот нет,
  клиппинг слоёв и группы не затронуты (калька рисуется в тот же аккумулятор под слоями).
* Настройки из UI: число кадров до/после (1..5), общая непрозрачность, затухание по удалённости,
  отдельные тинты прошлых и будущих кадров. Превью рендерит каждый соседний кадр через
  `renderExportFrame` и загружает его в свой слот (`RendererPreview.uploadOnionFrames` →
  `NativeSmoke.uploadOnionFrame`), загрузка пропускается во время штриха.

## 2б. Play Resolution

* Переключатель `Auto / 75% / 50%` в тулбаре дока. Масштаб применяется к размеру кадра хоста
  (`ceil(compW * scale)`), на паузе всегда 100 %: `RendererPreview.setPlayResolution` +
  пересчёт `pixelWidth/pixelHeight` в `requestFrame`.
* Кэш подготовленных кадров (`PlaybackCache.kt`): ключ `(frame, revision, width, height)`, LRU-бюджет
  64 MiB, кадр больше бюджета не кэшируется. Любая правка содержимого (`mutateSession`, undo/redo,
  не-навигационные действия таймлайна) увеличивает ревизию и чистит кэш, поэтому устаревший кадр не
  выдаётся; во время Play повторный проход цикла берёт готовый кадр и не трогает GPU.

## 3. Кривые интерполяции

* `InterpolationCurves.kt`: `CurveKey(frame, value, outTangent, inTangent)`, `AnimationCurve(keys,
  preset, loop, loopPeriod, loopOffset)`, пресеты `Linear / Ease In / Ease Out / Ease In-Out /
  Custom` (кубический Безье с бисекцией по x, как CSS `cubic-bezier`).
* **Loop Curve**: `Once`, `Loop` (повтор), `Ping-Pong` (`loopedFrame` отражает кадр относительно
  конца, значение читается без повторного зеркалирования сегмента), `Offset` (к каждому циклу
  прибавляется `loopOffset`).
* UI: вкладка `Curves` в `StudioTimelineDock` (`CurveEditorPanel`), интерактивный график:
  перетаскивание ключа по кадру и значению, касательные у `Custom`, двойной клик — новый ключ,
  долгое нажатие — удалить ключ, чипсы пресетов и режима цикла, `Animate layer` / `Clear`.
* Кривая хранится в `EditableSessionModel.layerCurves` и пишется `EditAction.LayerCurve`
  (одна запись Undo на правку), применяется как множитель непрозрачности слоя и во вьюпорте, и в
  экспорте кадра (`curveOpacity`).

## 4. Проверки

* `ComposeCoreTest` (g++, локально) — раскладка слотов кальки, затухание, клампинг, квантование 1/255.
* `D3D11RendererSmoke` (CI, windows-2022 + WARP) — два слота кальки, проход только по прямоугольнику
  содержимого, яркость ближнего слота выше дальнего.
* JVM-тесты: `RippleShiftTest` (включая «один Undo на длину + сдвиги»), `InterpolationCurvesTest`
  (Безье, пресеты, Loop/Ping-Pong/Offset, правка ключей, кривая как запись истории),
  `PlaybackCacheTest` (LRU, ревизии, инвалидация, режимы Play Resolution),
  `OnionSkinSettingsTest` (настройки/слоты/тинты/окно кадров).
