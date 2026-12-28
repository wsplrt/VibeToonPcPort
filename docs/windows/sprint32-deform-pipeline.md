# Sprint 32 — полный фикс деформации (Transform / Mesh / Warp), present и композита

Строго `compose/` (плюс необязательный CI-суффикс); `qt/` не тронут. Новых фич нет.
Лицензии: `compose/` — VibeToon Joint License 1.0, `qt/` — GPLv3 (файлы остались на месте).

## 1. Аудит перед фиксом

- Ветка `arena/eb2ae65b-vibetoonpcport`: `5d9c0e3` (дельта + гарды present) и `4d13c42`
  (`FxSymbolSerializationTest` — ошибка компиляции тестов спринта 31). Оба фикса на месте,
  `sprint29-bugfix` (`1de1e92`) и `sprint30` (`8478f8a`) не потеряны — `git log` непрерывен.
- Прогоны на `b2f4c63` падали (`:desktop:compileTestKotlin`, `assertNotEquals(null, …)`);
  `4d13c42` это лечит, новых прогонов до текущего коммита не было.
- Тесты в наборе CI: `EditSessionResetTest`, `EditMeshWarpCommitTest`, `LayerDeformEndToEndTest`,
  `FxSymbolSerializationTest`, `Sprint31SourceTest` — все перечислены в
  `.github/workflows/compose-kotlin-check.yml`; добавлен `Sprint32DeformPipelineTest`.
- Артефакт: `VIBETOON_SPRINT: sprint32` → `vibetoon-experimental-windows-x64-portable-sprint32`.

## 2. Причины (по коду, каждая проверена тестом)

1. **Замена слоя вообще не доходила до натива.** `RendererPreview` вызывал
   `NativeSmoke.replaceLayerChecked(host, id, w, h, ByteBuffer.wrap(after))`. JNI берёт адрес
   через `GetDirectBufferAddress` (`DesktopBridge.cpp:694`), а у буфера в куче Java адреса нет:
   `pixels == nullptr` → `fail(env, "invalid replacement buffer")`, код `-99`. Исключение
   проглатывалось `runCatching`, в журнале оставалось «смена слоя=-1». Ключи писались, история
   росла, **пиксели не менялись ни разу** — отсюда «Transform/Mesh/Warp не работают».
2. **Опорная точка и рамка слоя.** Превью считало матрицу вокруг `scene.pivot` (выбранная точка,
   `TransformPivotPolicy`), а запекание — вокруг центра буфера слоя
   (`ImagePoint(width/2, height/2)`). Для `MOVE` это незаметно, для `SCALE`/`ROTATE` картинка под
   курсором и запечённый слой расходились; слой меньше холста (PSD 800×600 в 1920×1080 @ 100,50)
   масштабировался вокруг своего центра и «уезжал» ещё и на смещение.
3. **Старый слой оставался в композите.** `paintPreview` рисовал превью деформации поверх кадра,
   в котором активный слой уже есть: перемещение выглядело как две копии, а при неудачном
   readback — как «ничего не происходит».
4. **Гонка `Ctrl+Z` с запеканием.** Ключ уходил в историю на EDT, пиксели прикладывались
   позже (`onEditPixels` в `invokeLater`). `Ctrl+Z` в этом окне отменял ключ без картинки, а
   снимок затем приклеивался к предыдущей записи.
5. **Смена кадра/слоя.** Источник превью кэшировался по `layerId` и не переснимался при смене
   кадра: превью показывало пиксели прошлого cel, а `replaceLayerChecked` писал деформацию в
   текущий.

## 3. Варианты

| Вариант | Плюсы | Минусы | Риск | Объём |
|---|---|---|---|---|
| A. Починить пайплайн: прямой буфер, общая опора/рамка, исключение слоя из сцены, гонка undo | без нативных изменений, без новых сущностей, точечно | present по-прежнему выключен на время правки (оверлей — AWT-слой) | низкий | M |
| B. Рисовать оверлей и превью в swap chain (нативный слой) | present не гасится, потенциально быстрее | новый проход рендера, изменения в D3D, регресс для штриха | высокий | L |
| C. Только fallback «не работает — перезапустить превью» | почти нулевой объём | ничего не лечит, отчёт остаётся | — | XS |

Выбран **A**: он устраняет все пять причин в Kotlin-слое, не трогая рендерер, и оставляет
вариант B отдельной задачей («оверлей внутри swap chain»).

## 4. Что поменялось

- `RendererPreview`:
  * `deformPixelsBuffer` — переиспользуемый **прямой** буфер; `replaceLayerBytes` — единственная
    точка замены пикселей с кодами `0/-3/-1/-99`, одним повтором на `-1` и логом причины;
  * `bakeDeform` берёт опорную точку `deformPrevPivot`/`scene.pivot` и рамку `deformFrame()`;
    снимок «до/после» уходит в историю только после `0` от натива;
  * `deformPending` держит `Ctrl+Z` до прикладывания пикселей (`historyReady()`);
  * `deformHiddenLayerId` + `reapplySceneForDeform`: активный слой исключается из композита на
    время правки и возвращается на выходе/новом документе;
  * `invalidateFrame` переснимает источник при смене кадра или слоя;
  * `paintPreview` рисует превью (всегда размером холста) как единственный источник пикселей
    активного слоя; жест, вернувшийся в исходную точку, не гасит слой;
  * `resetForNewDocument` сбрасывает источник, опору, дельту и исключение.
- `LayerDeform`: `CanvasFrame` (размер холста + смещение слоя, `expandedFor` для слоя больше
  холста), `deformLayerInCanvas` (холст → обрезка по рамке слоя), `canvasOf`, `previewDelta`,
  принимающий ту же пару состояний, опору и рамку, что `bakeDelta`.
- `EditableSessionModel.buildSceneSpec(uploadedLayerIds, isolateSelectedLayer, excludeLayerId)`.
- Тесты: `Sprint32DeformPipelineTest` (контракт JNI, опора/рамка, два жеста, исключение слоя,
  гонка undo, сброс документа, present) + в `LayerDeformEndToEndTest` — все коды отказа натива.
- CI: `sprint32` в суффиксе архива, `Sprint32DeformPipelineTest` в наборе
  `compose-kotlin-check.yml`, прогрессивные проверки суффикса обновлены в
  `Sprint28SourceTest`/`Sprint30SourceTest`.

Осталось (сознательно вне спринта): оверлей и превью в swap chain (вариант B), FX-стек без
рендера, GPU-растеризация деформации вместо CPU.

## 5. Правка регрессий ручного теста (Win11 / GTX 1650)

### `IllegalStateException: Stale texture generation or active stroke`

Цепочка отказа (журнал → код):

1. `bakeDeform` кладёт пиксели через `replaceLayerBytes` → `NativeSmoke.replaceLayerChecked`.
   Натив **выдаёт слою новое поколение текстуры**.
2. `uploadedLayerGenerations[layerId]` в `RendererPreview` оставался со старым поколением, штриховые
   записи (`EditAction.Stroke`) этого слоя тоже оставались — они описывают изображение «до».
3. Первый `Ctrl+Z` шёл в `moveStrokeHistory` → `restoreLayerStrokePatch(host, layer, старое поколение, …)`.
   Натив отклонял вызов (`DesktopRenderHost.cpp:1665`: `strokeActive_` / `genIt->second != generation`)
   и бросал `IllegalStateException`, текст которого приходит в панель слоёв.
4. Исключение попадало в общий `catch` `moveStrokeHistory` → `publishRendererFailure` → `failed = true`,
   превью мёртвое до перезапуска, в доке — «Layer preview unavailable».

Что сделано:

- `RenderPreview.noteLayerPixelsReplaced(layerId)`: после замены пикселей кэш поколений переснимается
  у натива (`NativeSmoke.layerGeneration`), буфер cel в `uploadedCelBuffers` забывается, модель
  получает те же байты (`EditableSessionModel.replaceActiveLayerPixels`), а штриховая история слоя
  снимается с корректировкой `patchBytesUsed` (`dropStrokeHistoryForLayer`). В журнале:
  `[deform] слой N W×H: поколение=…, штрихов сброшено=…`.
- `moveStrokeHistory`: восстановление штриха — локальный `runCatching`. Устаревшее поколение больше
  не уходит в общий `catch`: запись снимается, текстуры перезагружаются из модели
  (`syncSessionToHost(reloadAllTextures = true)`), пользователю — `Undo: штрих недоступен после
  деформации`, в журнале — `[history] штрих не восстановлен (…): поколение текстуры слоя N
  устарело, штрихов сброшено=…`. Превью остаётся живым.
- Синхронизация модели — это же и главная причина «Transform/Mesh/Warp не работает»: раньше
  следующий `syncSessionToHost` приносил в натив пиксели «до деформации», и запечённый результат
  откатывался визуально. Теперь модель и GPU отдают одно и то же изображение, а откат деформации
  идёт штатной записью истории ключей.

### Лаги окна / инструмента

- `LayerDeform.canvasOf` (полноразмерная копия холста: 4K-слой ≈ 33 МБ) вызывался на EDT в четырёх
  точках: вход в инструмент, возврат жеста в исходную точку, после запекания, отмена жеста сменой
  инструмента. Теперь в этих местах `deformPreviewImage = null`, а `paintPreview` рисует активный
  слой из `deformSource` по его рамке (`paintDeformLayerFallback`) — без копий и аллокаций на EDT.
- Проверен стартовый контур: `refreshComposite` только ставит флаги (`editComposeRequested`/`dirty`)
  и заказывает кадр; `celThumbnails` растеризуются на рабочем потоке; кадры превью не заказываются,
  пока висит стартовый экран (`setStartScreenCovered`).

### Тесты

`Sprint32UndoGenerationTest`: переснятие поколения и синхронизация модели после замены пикселей;
отказ восстановления штриха не вызывает `publishRendererFailure`; живой сценарий модели
«штрих → деформация → Ctrl+Z» (пиксели модели обновлены, штриховая отмена недоступна, чужие слои в
истории остаются); отсутствие `canvasOf` в `RendererPreview`.
`Sprint32DeformPipelineTest` обновлён под отрисовку без полноразмерных копий.
