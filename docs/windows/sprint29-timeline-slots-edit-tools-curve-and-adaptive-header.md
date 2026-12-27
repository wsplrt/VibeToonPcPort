# Спринт 29: слоты таймлайна, инструменты Transform/Mesh/Warp, один контрол кривой, адаптивная верхняя панель

Дата: 2026-12-25. Ветка: `arena/eb2ae65b-vibetoonpcport` (от `2a91d55` = merge PR #26, sprint 28 в `main`).
PR: [#27](https://github.com/wsplrt/VibeToonPcPort/pull/27). Проект: `compose/` (Compose Desktop). `qt/` не трогался.

Коммиты: `5b73833` (слоты/инструменты/кривая/панель + тесты), `d729a07` (тест sprint 28 без удалённого
файла панели-строки), `fbdc13d` (non-null вид деформации в авто-ключах), `8515633` (импорт
`fillMaxWidth`), `134c00a` (тесты подписи режима и суффикса `sprint29`), `f9afbb2` (CI summary выносит
падения JVM-тестов в начало), `8d72772` (тесты статуса инструмента и выравнивания сетки).

## 0. Опора на оригинальный мобильный VibeToon

Перед кодом прочитан исходник мобильного приложения `hochykvasik/VibeToon_app` (ветка `main`,
доступна через `api.github.com`). Ниже — карта заимствований: что именно взято, из какого файла,
и где это живёт в порте. Заимствуется **логика и формулы**, не UI-код: слои/целы, ключи, сетка и
сериализация в порте свои (`EditableSessionModel`, `TimelineSettingsCodec`), но правила
деформаций/ключей/кривых теперь канонные.

| Мобильный файл (VibeToon_app, `main`) | Что взято | Файл порта |
| --- | --- | --- |
| `domain/anim/MeshMath.kt` | `Mesh` = вершины в долях слоя + топология; смещение вершины — обычный узел анимации (значит, ключи/Undo/сохранение общие); `MAX_VERTS = 1024`, `ALPHA_CELL_MIN = 2` | `EditToolRack.kt` (канон в KDoc), `DeformGrid.kt` (модель узлов/смещений) |
| `domain/anim/WarpMath.kt` | `Warp` = **16** контрольных точек (4×4, 3×3 ячейки); решётка `(k % 4)/3`, `(k / 4)/3`; смещение = форма привязки + анимация | `EditToolRack.kt` (`WARP_LATTICE_STEPS = 4`, `templateFor`), тест `warpTemplateFollowsMobileCanon` |
| `domain/anim/DeformAutoKey.kt` | правила авто-ключей: первая правка на кадре > 0 ставит исходную форму на кадр 0; кадр правки фиксирует форму целиком; правленый узел получает прежние значения на остальных кадрах; плавность — от соседних ключей | `DeformAutoKeyPolicy.kt` (`AutoKeyResult.baselineAtZero`, `addedFrames`, `alignTo`), подключение в `Main.kt` (`onEditCommit`) |
| `domain/raster/DeformBrush.kt` | спад деформации `w = 1 − d²/r²` (0.8.2, «спад по d²/r²»), `MAX_SHIFT = 1000`, `MIN_RADIUS = 2` | `WarpInfluence.kt` (`weight`, `apply`, `MAX_SHIFT`, `MIN_RADIUS_PX`), жест `Warp` в `EditGesture.kt` |
| `domain/anim/TimelineModes.kt` (`KeyMode`) | в режиме ключей на экране только то, что относится к ключам; переход «◀ Ключ / Ключ ▶» по кадрам с ключами всех типов (`KeyMode.step`) | `TimelineSlot.kt` (`KeyTrackLayout.step`, `visibleKeys`), `StudioTimelineSlot.kt` |
| `ui/timeline/TimelinePanel.kt`, `ui/timeline/TimelineMath.kt` | шкала времени и дорожка считаются в одном месте; управление воспроизведением держится первым рядом, вторичные подписи сжимаются | `TimelineSlot.kt` (`TimeRuler`), `AdaptiveHeader.kt` (`HeaderItemId.priorityOrder`) |
| `domain/anim/CurveMath.kt`, `ui/timeline/CurveEditor.kt` | кривая одна на проект, превью профиля рисуется по `CurveMath`, а не по своей формуле | `CurveProfileControl.kt` (`CurveProfileModel.thumbnail` → `CurveMath.bezierEase`) |

Обратная совместимость: `.vtproj` не менялся; sidecar версии не менялись (v1 — байты как раньше,
v2 = v1 + `EditPayloadsCodec`, magic `0x56545431`). Авто-ключи только **добавляют** ключи (кадр 0 по
правилу 1) и не удаляют существующие; старые проекты с сеткой 3×3 продолжают читаться, а размерность
нового ключа выравнивается по существующим (`DeformAutoKeyPolicy.alignTo`), иначе `DeformGrid.blend`
не смешал бы сетки разной размерности.

## 1. Блок 1: один слот таймлайна вместо двух панелей

Было: полоса ключей отдельным треком **над** покадровой сеткой, панель-строка `Transform`/`+Mesh`/
`+Warp` третьим треком, вкладка `Curves` четвёртым состоянием; высота дока распухала, а холст рядом
схлопывался (та самая причина `0×0` из sprint 28).

Стало (`TimelineSlot.kt`, `StudioTimelineSlot.kt`, `StudioTimelineDock.kt`):

* `TimelineSlotPlan.of(mode, frameCount, tracksHeightDp)` — взаимоисключающие `frameByFrameVisible` /
  `keyframesVisible`, высота панели `max(MIN_PANEL_HEIGHT_DP, tracksHeight)` (никогда не 0), кадров
  минимум 1;
* `FRAME_BY_FRAME` — прежняя крупная панель кадров: мини-превью cel'ов, номера кадров,
  `+ Frame`/`Dup`/`Clear`/`Cel ±1f`, калькирование; отдельной полосы ключей больше нет;
* `KEYFRAMES` — крупная панель **той же высоты**: шкала времени (`TimeRuler.ticks`), широкая дорожка
  в духе Blender (`KeyTrackCanvas`) со строками `TRANSFORM`/`MESH`/`WARP`, маркеры с контрастной
  обводкой, подсветка активного кадра и линия проигрывателя, оверлей кривой заполнения промежутков
  через `TimelineSettings.valueAt` → `CurveMath.sample`, `◀ Key`/`Key ▶` по ключам всех типов,
  под дорожкой — `CurveEditorPanel`;
* переключатель слота — это `settings.mode` (чипы `Cels`/`Keys`), третьего состояния нет;
  `curvesTab` из дока удалён.

## 2. Блок 2: три инструмента в основной панели инструментов

Было: `Transform` / `+Mesh` / `+Warp` — кнопки в строке правки кадра (`StudioEditKeys.kt`), не
показывали активность, не имели курсоров и хоткеев; файл удалён, тесты sprint 27/28 переписаны на
новое место (это осознанная замена заглушек настоящими инструментами, см. §5).

Стало (`EditToolRack.kt`, `StudioToolBox.kt`, `Main.kt`, `EditGesture.kt`, `RendererView`-оверлей):

* `EditToolSlot` = `TRANSFORM` (Move/Scale/Rotate), `MESH`, `WARP`; кнопки с иконкой-глифом, подписью
  хоткея, выделением и `contentDescription`; блок `EDIT TOOLS` в панели `Tools` над палитрой;
* один переход для кнопок и хоткеев: `EditToolRack.toggle` / `subMode` / `escape`; хоткеи `V` (Transform),
  `G` (Mesh), `F` (Warp), `X`/`R` (Scale/Rotate), `Esc` сначала сбрасывает инструмент правки, потом
  возвращает кисть; при вводе текста ветка недостижима (`if (textFocus.editing) return false`);
* курсоры — `EditToolRack.cursor` → `EditToolCursors.cursor` → `ToolCursorPolicy`/`ToolCursors`
  (та же политика DPI/зума, что у кистей);
* `Transform`: рамка с ручками (sprint 28), Move/Scale/Rotate, **опорная точка** — `TransformPivot`
  (центр/4 угла, одна кнопка `pivot:`), маркер-перекрестие на холсте (`overlay.pivot`). Поворот вокруг
  выбранной точки **запекается** в сдвиг (`TransformPivotPolicy.bake`), поэтому ключ остаётся пятью
  числами `translate/scale/rotation` — формат проекта не меняется;
* `Mesh`: топология/ячейки и узлы сетки, `templateFor(MESH)` = 3×3 (модель порта), привязка к ключу
  `MESH` кадра;
* `Warp`: локальная деформация с радиусом влияния `WarpInfluence` (канон `DeformBrush`), живое превью
  на каждом шаге жеста, коммит **всей** сетки кадра через новый `EditPipeline.commitGrid` (иначе от
  локального жеста остался бы один узел). Радиус по умолчанию — четверть короткой стороны холста;
* `EditStep.frame` — шаг помнит кадр, чтобы авто-ключи работали от кадра, а не от подписи.

## 3. Блок 3: ровно один контрол кривой

`CurveProfileControl.kt`: миниатюра графика (кнопка: правая половина — следующий профиль, левая —
предыдущий) + компактная метка профиля, открывающая список; подпись `Ease In-Out · Linear` рядом.
Пять чипов `Linear`/`Ease In`/`Ease Out`/`Ease In-Out`/`Custom`, отдельная миниатюра сбоку и
`nextCurve`-стрелки из строки настроек убраны (`nextCurve` остался тонкой обёрткой над
`CurveProfileModel.next` для старых вызовов). Миниатюра, оверлей на дорожке и воспроизведение считают
одну функцию `CurveMath.bezierEase`/`CurveMath.sample`; профиль хранится в `settings.curve`.

## 4. Блок 4: адаптивная верхняя панель

`AdaptiveHeader.kt` + правки дока:

* `AdaptiveHeader.layout(widthDp)` — три состояния: полные подписи, компактные (`100%`, `▦`, `◆`, `∿`),
  прокрутка; порядок фиксирован по приоритету `Play → % → Cells → Keys → Curve → Onion → Loop → fps →
  Undo/Redo`;
* строка настроек таймлайна прокручивается по горизонтали (`horizontalScroll`), а `HeaderScrollHint`
  показывает, что справа есть ещё элементы (в Compose Desktop своей полосы прокрутки нет);
* `StudioTimelineModeBar` больше не просит `fillMaxWidth` внутри прокручиваемой строки (бесконечная
  ширина ломала бы измерение).

## 5. Что изменено в чужих тестах и почему

| Тест | Было | Стало |
| --- | --- | --- |
| `Sprint26SourceTest` | `TimelineKeyStrip(` в доке | дорожка ключей ищется в `StudioTimelineSlot.kt` (`TimelineKeyStrip(`/`KeyTrackCanvas(`) |
| `Sprint27SourceTest` | `StudioEditKeysPanel(` в доке | `EditToolRackPanel(` в `StudioToolBox.kt` |
| `Sprint28SourceTest` | `StudioEditKeysPanel(` в доке | `EditToolRackPanel(` в `StudioToolBox.kt` |

Причина одна: спринт 29 по требованию убирает панель-строку с кнопками-заглушками и поднимает
инструменты в основную панель. Сами проверяемые контракты (полоса ключей с фигурами и оверлеем;
панель правки встроена в UI; состояние инструмента одно) сохранены — сменилось место.

## 6. Тесты

Новые (Compose Kotlin check, шаг `--tests`):

| Класс | Что проверяет | Тестов |
| --- | --- | --- |
| `TimelineSlotTest` | взаимоисключающие слоты, высота ≥72 dp и не 0, шкала (шаг подписей, кадр↔пиксель, границы), строки и подпись дорожки, переход по ключам всех типов, ширина колонки кадров, единый профиль кривой (миниатюра == `CurveMath`) | 7 |
| `EditToolsSprint29Test` | три инструмента и взаимоисключение, Esc, подрежимы, хоткеи, канонный шаблон Warp 4×4, опорная точка (совпадение матриц после запекания, маркер оверлея), формула спада `1 − d²/r²` и `MAX_SHIFT`, локальная деформация только внутри радиуса, коммит всей сетки в ключ кадра, авто-ключи (кадр 0, выравнивание размерности, лечение данных), адаптивная панель (полные/компактные подписи, прокрутка, приоритет) | 10 |
| `Sprint29SourceTest` | один слот (нет полосы ключей и `curvesTab` в доке), три инструмента в панели и хоткеи `V/G/F/X/R`, коммит `Warp` всей сеткой, один контрол кривой и общий `CurveMath`, адаптивная панель, карта заимствований в коде | 5 |

Регрессия: `SelectionTransformTest`, `EditKeysTest`, `EditGestureTest`, `UndoRoutingTest`,
`TimelineModesTest`, `Sprint25/26/27/28SourceTest` — в том же прогоне (`--tests`).

Локально компилятора нет (в песочнице нет JDK/Gradle), поэтому всё подтверждается прогонами CI.

## 7. Инварианты

* `штрих-readback=0`, `layer-readback=0` на EDT: новых чтений пикселей нет — оверлей правки по-прежнему
  рисуется из `EditScene`/`EditOverlay` (AWT-слой по CPU-кадру, `presentSwapsEnabled=false` пока
  инструмент правки активен);
* `force:0` в штатной работе: не менялось;
* калька: `калька-обновл`/`калька-вывод`/`калька-полных` не тронуты (панель кадров рисует те же cel'ы);
* единый UTF-8 `vibetoon.log`: новые записи — через `VtLog.i/w` с тегом `edit`/`keys`, файл не
  переоткрывается;
* `Space` только через `PlaybackToggle`, `GifTiming`, `AutosavePolicy` (после первого сохранения),
  фолбэк `IFileDialog` — не менялись;
* AWT-клавиши: новые хоткеи добавлены в единственную точку `handleAwtKey`, `KeyEvent` не создаётся.

## 8. CI

| Прогон | Коммит | Результат |
| --- | --- | --- |
| [Compose Kotlin check](https://github.com/wsplrt/VibeToonPcPort/actions/runs/52086491187) | `8d72772` | ✅ успех (657 JVM-тестов, включая 22 новых) |
| [Sprint 1 Windows build](https://github.com/wsplrt/VibeToonPcPort/actions/runs/52087458058) | `706ef03` | ✅ успех (нативные смоуки, Compose-смоук, JVM-тесты, portable-архив) |
| D3D11 Renderer Smoke | — | `cpp/render/**` и `CMakeLists.txt` не менялись — не запускается |

Промежуточные прогоны (красные, причины найдены и исправлены): `52082643028`/`52082642969`
(`Unresolved reference 'fillMaxWidth'`), `52082781783` (`describe` ждал английскую подпись режима,
суффикс архива был `sprint28`), `52085304014` (две новые проверки: подписи статуса на русском и
семантика выравнивания сетки).

Артефакт: `vibetoon-experimental-windows-x64-portable-sprint29`, размер **87 359 177 байт**
(внутри — `VibeToonPreview-portable-windows-x64-sprint29.zip`; суффикс из `VIBETOON_SPRINT=sprint29`).

## 9. Ручной чек-лист (Win11, GTX 1650)

1. Таймлайн: переключить `Cels` ↔ `Keys` — на экране ровно одна панель, высота не прыгает, холст
   ненулевой (`холст=1024x768` в смоуке), ключи читаемы, оверлей кривой совпадает с профилем.
2. Инструменты: `V`/`G`/`F` включают Transform/Mesh/Warp, повторное нажатие и `Esc` выключают; курсор
   меняется; кнопка `pivot:` переключает опорную точку, маркер-перекрестие стоит в углу рамки.
3. Transform: поворот вокруг `верх-лево` — рамка вращается вокруг угла, после отпускания ключ
   `TRANSFORM` кадра совпадает с картинкой; `Ctrl+Z` возвращает байт-в-байт.
4. Warp: жест внутри радиуса двигает только ближние узлы, дальние стоят; после отпускания в ключ
   `WARP` уходит вся сетка; повторный `Ctrl+Z` возвращает.
5. Авто-ключи: правка на кадре 6 в новом проекте добавляет ключ исходной формы на кадр 0 (видно в
   панели ключей: два маркера), на кадре 0 правка базовой формы не появляется.
6. Кривая: клик по миниатюре справа/слева листает профиль, метка открывает список, оверлей на дорожке
   меняется вместе с профилем.
7. Узкое окно (~420 dp док): подписи `100%`/`▦`/`◆`, полоса-индикатор прокрутки, `Play`/`%`/`Cells`/
   `Curve` достижимы.
8. Долгая сессия: `vibetoon.log` цел после `[warmup]`, кисть пишет без `force`, калька обновляется.

## 9. Исправление 29-fix: жёлтый кадр и «сжатый» холст после Transform/Mesh/Warp

Репорт: после создания проекта и включения `Transform`/`Mesh`/`Warp` холст уходил в жёлтый
неинициализированный буфер с 0.2–1.6 FPS и ростом readback, а создание нового проекта поверх
старого давало сжатый/битый холст.

Причина в двух местах:

1. `RendererPreview.setEditTool` ставил `presentSwapsEnabled = value == null && presentAllowed` и
   из рабочего потока вызывал `dropPresentMode(...)` — прямой вывод гасился, а возвращался только
   таймером повтора; всё это время на экран шёл CPU-кадр, а на старте — ещё не заполненный буфер.
2. `newStarterDocument` не сбрасывал инструмент, оверлей, базовый кадр и размеры хоста: новый
   документ наследовал кадр старого (128×128 против 1024×768) и применял чужие ключи.

Что сделано:

- новый файл `EditSessionReset.kt`: `EditModePolicy` (`usePresentPath`, `shouldCompose`,
  `shouldRetryPresent`, `overlayBaseValid`, `EDIT_COMPOSE_MIN_INTERVAL_MS = 120`) и
  `EditSessionResetPlan` (`FOR_NEW_DOCUMENT`, `forOpenedDocument()`);
- `setEditTool`: переход в режим правки только приостанавливает present-путь и заказывает базовый
  кадр, если он пустой или не совпадает с холстом; выход возвращает swapchain сразу
  (`attachPresentNow`), без ожидания таймера;
- `requestFrame`: в режиме правки полная CPU-композиция троттлится (120 мс), оверлей живёт на
  AWT-слое — это и было 0.2–1.6 кадра/с;
- `resetForNewDocument(plan)` вызывается в `newStarterDocument`, `openPsdDocument`,
  `openProjectDocument`; открытие файла не обнуляет ключи (`forOpenedDocument()`);
- `Main.kt`: `onEditToolReset` выключает инструмент и выделение при смене документа, новый проект
  сбрасывает `timelineSettings`, `editPayloads` и `editHistory`; «Чистое рисование» гасит
  инструменты правки (`editToolsEnabled = !drawingOnly`);
- регрессия `EditSessionResetTest` (цикл «проект → инструмент → новый проект», троттлинг,
  валидность базового кадра, план открытия файла) и проверка проводки в `Sprint29SourceTest`.

Коммит: `bee914b`.
