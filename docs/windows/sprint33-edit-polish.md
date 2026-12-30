# Спринт 33: доводка Transform/Mesh/Warp, окон, курсоров и пикселей за холстом

Спринт закрывает четыре конкретные жалобы ручного теста на GTX 1650 (Windows 11) поверх
сборки спринта 32.2 (`471a78d`). Всё правки — в `compose/`; `qt/` не тронут, D3D11-путь
(`464ab6b`/`902a09c`/`471a78d`) и `EditOverlayBuffer` сохранены.

## 1. Transform: попадание ручек = их отрисовка, база дельты = пиксели слоя

* **Hit-test.** `EditGesture.targetAt` считал попадание по **исходной** рамке, а оверлей рисует
  ручки **после** трансформации (`EditOverlayBuilder.build` → `liveTransform.transform`). При
  сдвинутом или повёрнутом слое ручки были в одном месте, а хватались в другом. Теперь точка
  экрана переводится обратным преобразованием (`TransformState.inverseTransform`) в координаты
  рамки, а допуск делится на масштаб (`TransformState.scaleFactor`): ручки ловятся ровно там,
  где нарисованы, при любом масштабе.
* **Скачок 1:1 после Mesh/Warp.** Дельта жеста — это `next ∘ previous⁻¹`, и `previous` обязан
  описывать **пиксели**. Раньше базой служил `scene.transform` на начало жеста: если прошлое
  запекание ещё не приземлилось, предыдущий масштаб применялся второй раз. Теперь состояние
  «пиксели ↔ ключ» живёт в `EditSource.baseTransform/baseGrid` и меняется в рабочем потоке в той
  же точке, где меняются пиксели (`bakeDeform`), а `beginEditGesture` берёт базу оттуда.

## 2. Окно: перемещение отдано системе, фон на паузе

* Натив: `NativeSmoke.beginWindowMove(hwnd)` → `DesktopBridge.cpp`:
  `GetAncestor(GA_ROOT)` → `ReleaseCapture` → `PostMessageW(WM_NCLBUTTONDOWN, HTCAPTION)`.
  Окно двигает системный модальный цикл — Compose не пересобирает иерархию и не делает
  Skia-Present на каждый пиксель. `PostMessage`, а не `SendMessage`: EDT не ждёт конца жеста.
* `StudioChrome.beginSystemWindowMove` вызывается из `onDragStart` шапки; прежний ручной перенос
  (с `WindowGeometryThrottle`) остался фолбэком для платформ без Win32.
* Пауза: `WindowGestureState` заполняется `WM_ENTERSIZEMOVE/EXITSIZEMOVE`. Пока жест идёт,
  `RendererPreview.requestFrame` не считает кадры (`frameDeferredDuringWindowGesture`), а после
  жеста заказывает ровно один кадр. Стартовый экран получает `dragPaused`: карточки проектов не
  декодируют эскизы (`StartScreenThumbnails` отдаёт только кэш, новую работу считает
  `WindowDragPause.shouldDefer` и откладывает), наведение заморожено.

## 3. Курсоры: стандартная системная стрелка

У `Transform`/`Mesh`/`Warp` больше нет нарисованных курсоров (`EditCursorPolicy.cursorFor` и
`EditToolCursors.cursor` возвращают `Cursor.getDefaultCursor()`). Форму действия читает оверлей
(ручка, кольцо поворота, узел сетки), а указатель — системный. `glyphFor` остался как описание
цели для журнала и тестов.

## 4. Пиксели за рамкой слоя: не обрезаются

Слой в нативе имеет фиксированную рамку, поэтому сдвиг/масштаб выносил часть картинки за неё, и
`deformLayerInCanvas` обрезал её безвозвратно. Теперь:

* `LayerDeform.Overscan` — плотная вырезка пикселей вне рамки слоя (координаты холста, RGBA).
  `bakeDeltaWithOverscan` возвращает `DeformResult(layer, overscan)`; предыдущий буфер
  возвращается в холст перед деформацией (`previousOverscan`), поэтому повторный жест не
  «отрезает» уже ушедшее.
* Рендерер хранит буфер (`deformOverscan`), рисует его поверх кадра по координатам холста
  (`paintOverscan`) и кэширует ARGB-картинку.
* `Undo`/`Redo`: `EditHistory` хранит `overscanBefore/overscanAfter`, `pendingOverscan`
  возвращается вместе с пикселями слоя (`Main.runHistoryCommand` → `setOverscan`).
* Сериализация: формат проекта версии **2** — записи `overscan <layerId> <left> <top> <w> <h>
  <bytes>` в манифесте и блоб `overscan_<layerId>`; версия 1 читается по-прежнему.

## Тесты

`Sprint33EditPolishTest`: hit-test по геометрии оверлея (и неизменность для identity), база дельты
и `Overscan` (перенос за рамку + возврат), Undo/Redo буфера, сохранение/переоткрытие проекта,
системный курсор, нативный `beginWindowMove`, пауза кадров и эскизов.

## Ручная проверка на GTX 1650 (Windows 11)

1. Открыть проект 1024×768, включить `V` (Transform), потянуть ручки: курсор — системная стрелка,
   ручки хватаются там, где нарисованы; после `G`/`F` и обратно в `V` слой не «прыгает» 1:1.
2. Потянуть окно за заголовок: окно идёт за курсором плавно, холст не перерисовывается по пути,
   после отпускания появляется один новый кадр (в журнале «окно: жест закончился, отложенный
   кадр заказан»). На стартовом экране карточки не мигают.
3. Перенести содержимое слоя за границу холста: край не пропадает, `Ctrl+Z`/`Ctrl+Y` возвращают
   картинку вместе с ушедшей частью, `Ctrl+S` → переоткрытие проекта сохраняет её.

## Прогоны CI (коммит `3e2400d`)

| Проверка | Прогон | Итог |
|---|---|---|
| Compose Kotlin check | [52349570641](https://github.com/wsplrt/VibeToonPcPort/actions/runs/52349570641) | ✅ success |
| Sprint 1 Windows build | [52349570657](https://github.com/wsplrt/VibeToonPcPort/actions/runs/52349570657) | ✅ success |
| D3D11 Renderer Smoke | [52349570633](https://github.com/wsplrt/VibeToonPcPort/actions/runs/52349570633) | ✅ success |

Артефакт сборки: `vibetoon-experimental-windows-x64-portable-sprint32`
(id `18071439105`, прогон `52349570657`).

Промежуточные прогоны этого же спринта, где падало и почему:

* [52348371085](https://github.com/wsplrt/VibeToonPcPort/actions/runs/52348371085) — `StartScreen.kt:155`:
  `thumbnailPngBase64` — nullable, нужен `isNullOrEmpty()`.
* [52348810003](https://github.com/wsplrt/VibeToonPcPort/actions/runs/52348810003) — 1 из 377 тестов:
  `Sprint32DeformPipelineTest.previewAndBakeUseSameDeltaPivotAndFrame` (превью ↔ запекание байт в байт).
  Причина: убранный быстрый путь в `deformLayerInCanvas` заставлял копировать слой через `drawImage`,
  а премультипликация округляет полупрозрачные пиксели. Быстрый путь возвращён: он и раньше
  означал «слой = холст, масштаб 1, за рамкой ничего нет».
