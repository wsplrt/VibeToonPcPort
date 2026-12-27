# Sprint 31-fix — рентген деформаций: почему Transform / Mesh / Warp не доходили до экрана

Строго `compose/`; `qt/` не тронут. Без новых фич: FX/символы/UI/сериализация не менялись.
Лицензии на месте (`LICENSE` — VibeToon Joint License 1.0 для `compose/`, `qt/` — GPLv3).

## 1. Как было написано (карта кода)

Вход в инструмент:
`Main` (`editTool`) → `RendererPreview.setEditTool` (EDT, `:1514`) →
`presentSwapsEnabled = EditModePolicy.usePresentPath(...)` (`:1530`) →
`refreshDeformSource()` (`:1795`) → `worker.execute` → `NativeSmoke.readLayerPixels` →
`SwingUtilities.invokeLater { deformSource = image }`.

Драг:
`canvas.mouseDragged` → `continueEditGesture` (`:1747`) → `EditGesture.drag` →
`updateDeformPreview` (`:1833`, пересчёт ≤320 px) → `canvas.repaint()` →
`paintPreview` (`:4596`): `if (presentMode) { pushCursorRing(); return }` → иначе
`fill(background)` + `drawImage(frame)` + `drawImage(deformPreview)` + `paintEditOverlay`.

Коммит:
`canvas.mouseReleased` → `finishEditGesture` (`:1753`) → `EditGesture.end()` → `onEditCommit`
(`Main.onEditCommit`, EDT) → `editHistory.push` → `bakeDeform` (`:1886`) → worker:
`readLayerPixels` → растеризация → `NativeSmoke.replaceLayerChecked` →
invokeLater `refreshComposite` (`:3887`) → `requestFrame` (`:4003`) → композит в worker.

Откат:
`Main.runHistoryCommand` (`:197`) → `UndoRouter.decide` → `EditHistory.undo/redo` →
`pendingPixels` → `replaceLayerPixels` (`:1935`) → worker `replaceLayerChecked` →
invokeLater `refreshComposite`.

Present:
`dropPresentMode` (`:1300`) ставил `presentSwapsEnabled = presentAllowed` и
`schedulePresentRetry` (`:1270`) через `presentRetryAt` → `invalidateFrame` → в worker
`if (!triangle && presentHwnd != 0L && presentSwapsEnabled && …) attachPresentSurface` (`:4151`).

## 2. Найденные причины

1. **Present возвращался поверх оверлея — инструменты становились невидимыми.**
   `dropPresentMode` (`:1318`) безусловно возвращал `presentSwapsEnabled = presentAllowed`, а
   `schedulePresentRetry` (`:1271`) проверял только `presentSwapsEnabled`. Через `presentRetryDelayMs`
   (2 c) привязка окна (`:4151`) снова накрывала `Canvas`, а `paintPreview` при `presentMode` делает
   ранний `return` — ни рамки, ни сетки, ни превью деформации, а «источник правды на экране» —
   swap chain со старым содержимым. Отсюда «картинка не меняется / инструменты не работают».
2. **Двойное применение деформации.** Ключи абсолютные (`TransformPolicy.drag` и
   `DeformGrid.withNode` считают от состояния на начало жеста), а `bakeDeform` пёк **новое
   состояние** на уже сдвинутые пиксели: жест «+6» при ключе 12 давал по картинке 18.
3. **Молчаливые выходы.** `refreshDeformSource` (`val layer = inputPreviewLayer(...) ?: return`)
   не писал ничего, если панель слоёв не готова/`selecting`/слой не previewable → `deformLayerId`
   оставался `-1`, и `bakeDeform` выходил с «активный слой неизвестен». `runCatching` вокруг
   `readLayerPixels`/`replaceLayerChecked` глотал текст нативной ошибки, а ответ
   `replaceLayerChecked` (`0` — успех, `-3` — идёт штрих, `-1` — слой не загружен, `-99` — ошибка)
   вообще не проверялся: отказ печатался как успешный «смена слоя=-1».

## 3. Варианты

| Вариант | Плюсы | Минусы | Риск регрессии | Объём |
|---|---|---|---|---|
| A. Точечный фикс текущего пайплайна (present-гард + дельта + диагностика) | минимальные правки, нет новых сущностей, поведение остальных путей не меняется | AWT-оверлей всё ещё требует выключенного present | низкий | S |
| B. Единый буфер «композит + оверлей» без рассинхрона с present | можно держать present включённым | нужен путь отрисовки оверлея в swap chain (нативный слой) — большая переделка | высокий | L |
| C. Временный fallback «правка только на CPU-кадре, present выключен до выхода из инструмента» | просто и предсказуемо | это уже часть A; без дельты проблема двойного применения остаётся | низкий | XS |

Выбран **A**: он устраняет обе доказанные причины (возврат present и накопление деформации) и
превращает все молчаливые выходы в журнал, не трогая рендерер и не добавляя фич.

## 4. Что поменялось

- `schedulePresentRetry`: при `editTool != null` — `skip: retry`, привязки нет.
- привязка в кадре: `if (editTool == null && …)`, иначе `present: skip: attach при активном инструменте`.
- `dropPresentMode`: `presentSwapsEnabled = EditModePolicy.usePresentPath(editTool != null, presentAllowed)`.
- `LayerDeform.bakeDelta/previewDelta/deltaMatrix/deltaGrid` — печётся `next ∘ prev⁻¹`
  (трансформация) и `next − prev` (сетка); превью и коммит используют один код.
- `RendererPreview`: `deformPrevTransform/deformPrevGrid` снимаются в `beginEditGesture`;
  `bakeDeform(previousTransform, nextTransform, previousGrid, nextGrid)` проверяет ответ натива и
  пишет причины: `skip: layer-unknown`, `skip: no-delta`, `skip: read`, `skip: raster`,
  `skip: no-visual-change`, `skip: replace=<-3|-1|-99>`, `skip: source-panel`, `skip: source-read`,
  `skip: undo-replace`.
- Тест `LayerDeformEndToEndTest`: источник → коммит дельты → композит → Undo → Redo, второй жест
  (ключ 12 даёт сдвиг 12, а не 18), сетка 3×3 с дельтой 0.10, отказ натива не считается успехом и
  не попадает в историю, композит после отката показывает исходное положение.
- `Sprint31SourceTest`: проверки present-гарда и дельта-пути по источникам.

Осталось: present всё ещё выключается на время правки (оверлей — AWT-слой), поэтому вариант B
(оверлей внутри swap chain) — отдельная задача; FX-стек по-прежнему без рендера.
