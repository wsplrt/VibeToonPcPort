# VibeToon — Qt-оболочка (Блоки 1–11)

Отдельный проект, **не входящий** в текущую сборку (Gradle + CMake в `app/src/main/cpp`)
и в текущий portable-релиз. Существующий Kotlin-редактор продолжает работать как раньше;
перевод идёт блоками, по одному за итерацию.

## Прямой перенос Krita (с раунда 24)

В `qt/krita/` лежат **исходники Krita, скопированные из официального репозитория**
(<https://github.com/KDE/krita>, `master` @ `3e209ff68cdfbfda7826d52fdd0a02d711d628ce`).
Они собираются только в `vibetoon-qt.exe`, поэтому этот бинарник распространяется под
**GPL-3.0-or-later**; остальной проект (`desktop/`, `app/src/main/cpp/`) кода Krita не
содержит и остаётся под VibeToon Joint License 1.0.

Блок 1: `KisSpacingInformation` (шаг оттисков), `KisTimingInformation` (интервальный
спейсинг), `KisStrokeSpeedMeasurer` (скорость штриха, показывается внизу холста),
плюс `kis_global.h`/`kis_assert.h` как их зависимости.

Блок 2: `KisDistanceInformation` + `KisPaintInformation` + шаблон
`KisPaintOpUtils::paintLine()` — **сам движок шага оттисков**. `vt::StrokeStepper`
(`src/StrokeStepper.*`) упаковывает события Qt в `KisPaintInformation` и отдаёт их родному
`paintLine()`; оттиски рисуются на холсте, их число видно в строке состояния. Блоку нужны
boost (utility/optional/random/accumulators) и Eigen3 — в CI они ставятся через vcpkg,
локально достаточно любых заголовков, которые найдёт CMake.

Блок 3: `kis_paintop_utils.cpp` (`effectiveSpacing()`/`effectiveTiming()`) — шаг оттисков и
аэрозольный интервал считаются **из настроек кисти** родной математикой Krita. Наш слой —
`src/BrushPreset.*` (размер, шаг %, изотропность, авто-спейсинг, аэрозоль, давление, XML-пресет)
и панель `src/BrushSettingsPanel.*` над холстом. Настройки применяются на лету, в том числе
посреди штриха (`StrokeStepper::applyPreset()`); аэрозольный тайминг при регистрации оттисков
не затирается.

Блок 4: типы штриха Krita — `KisStroke` (очередь джобов штриха, завершение и отмена),
`KisStrokeJob`/`KisStrokeJobData` (последовательность и эксклюзивность),
`KisStrokeStrategy` (фабрики init/dab/finish/cancel), `KUndo2MagicString` (имя штриха для
будущей истории правок). Сама `KisStrokesQueue` не копировалась: её замыкание — 92 файла с
pigment и `KisUpdaterContext` (Блок 6). Вместо неё `src/StrokeQueue.*` — наша очередь с тем же
смыслом API, а `src/PaintStrokeStrategy.*` превращает жест пера в штрих: init-джоб ставит
оттиск в точке касания, dab-джобы двигают `StrokeStepper`, finish закрывает штрих, cancel
снимает оттиски именно этого штриха. Esc (или «Правка → Отменить текущий штрих») отменяет
открытый штрих без зависших состояний.

Блок 5: матчер ввода Krita — `KisShortcutMatcher` со всеми привязками
(`KisSingleActionShortcut`, `KisStrokeShortcut`, тач/native-жесты,
`KisShortcutConfiguration`) и `KisAbstractInputAction`. Он заменил наш прежний
`src/ShortcutMatcher.*`: состояние Idle → Ready → Running, модификаторы из событий,
автоповтор без повтора действия, потеря фокуса, текстовые поля и попапы. Мост — наш
`src/InputRouter.*` (роль `KisInputManager` без UI-зависимостей) и `src/CommandAction.*`
(действие с колбэком). Рисование стало долгим жестом матчера: `src/CanvasHostWidget.*`
получает `beginStrokeAt()`/`extendStrokeTo()`/`finishStrokeAt()` от матчера, а очередь
штрихов — та же, что в Блоке 4; Esc — команда профиля `CANCEL_TOOL`, которая отменяет
открытый штрих. Не копировались `kis_input_manager.*` и `kis_extended_modifiers_mapper.*`
(60+ файлов `kritaui`/pigment) — подробности в `docs/qt/krita-blocks.md` §5.

Блок 6: тайлы и цвет/пигмент Krita. Холст получил настоящий пиксельный слой:
`KisTiledDataManager` (тайлы 64×64, copy-on-write, extent, своп на диск) и цветовое
пространство pigment `KoRgbU8ColorSpace` с композитной операцией `KoCompositeOpOver`.
Каждый оттиск штриха режется на патчи размером с тайл и композитится OVER'ом — мост наш
(`src/TileSurface.*`), тайлы и композит — Krita. `src/CanvasHostWidget.*` переносит оттиски
в тайлы после каждого шага очереди и перерисовывает слой при отмене штриха. Не копировались
(Блок 7): `KoColor`, реестр цветовых пространств, конверсии и icc-движок lcms2,
`KisPaintDevice`/`KisPainter` — подробности в `docs/qt/krita-blocks.md` §6.

Блок 7: значения цвета и конверсии Krita. `KoColor` — цвет как значение pigment
(пространство + профиль + пиксель), `KoColorSpaceRegistry` — реестр цветовых пространств и
профилей (RGBA8, RGBA16, LABA16, ALPHA8/16/32, ленивое создание, кеш по «id + профиль»),
`KoColorConversionSystem`/`KoColorConversionCache` и «простой» движок
`KoSimpleColorSpaceEngine` — конверсии между пространствами без lcms2 (штатный путь Krita).
Временные заглушки Блока 6 (реестр, конверсии, `KoFallBackColorTransformation`, 16 функций
`KoColorSpace.cpp`) удалены: работает настоящий код Krita. `src/TileSurface.*` берёт
пространство слоя из реестра, а `stampDab()` принимает цвет `KoColor` из любого пространства
и конвертирует его в пространство слоя; холст (`src/CanvasHostWidget.*`) красит оттиски
`KoColor`. Не копировались (Блок 8): icc-движок lcms2, профили из файлов, SIMD-композитные
операции и дайзеринг, остальные пространства Krita (CMYK, GRAY, XYZ, YCbCr, F16/F32).
Подробности — `docs/qt/krita-blocks.md` §7.

Блоки 8–9: ICC на lcms2 (`vt::iccConvertPixelsTo`, движок `icc` в реестре), `XYZA/F32` для
`gamutXYY()`/`estimatedTRCXYY()` и полный generic-набор режимов наложения Krita; настоящее
хранилище профилей `KoColorProfileStorage`, чтение `.icc/.icm` из файла, дайзеринг Krita
(16→8 бит) и пространство GRAYA/U8. Подробности — `docs/qt/krita-blocks.md` §8 и §10.

Блок 10: стабилизатор штриха и кривые давления/скорости. Из Krita скопированы
`KisStabilizerDelayedPaintHelper` (отложенная отрисовка: `QTimer` 20 мс + очередь),
`KisStabilizedEventsSampler` (растягивание событий пера по времени с интерполяцией) и
`KisCubicCurve` + `kis_cubic_curve_spline.h` (кубический сплайн на `Eigen::SparseLU`, таблицы
переноса, строка пресета). Наш слой: `src/StrokeStabilizer.*` (сэмплер + помощник + окно
усреднения, как `KisToolFreehandHelper::stabilizer*`), адаптеры `qt/krita/glue/vt_curve_option.*`,
`vt_dynamic_sensors.*`, `vt_speed_smoother.*`, `vt_cubic_curve.h` (математика `KisCurveOption`
и сенсоров без `KisConfig`/`KoID`/XML paintop'а) и кривые в `src/BrushPreset.*` — они меняют
`dabSize()` и `spacing()`. В GUI: чекбоксы «Стабилизатор»/«Задержка», спинбокс окна
усреднения, комбо кривых давления/скорости и сила влияния. Не перенесены: режимы
`Simple`/`Weighted`/`PixelPerfect` (`KisSmoothingOptions`) и редактор кривых
`KisCurveWidget` — кривые задаются заготовками в родном формате строки Krita.
Подробности — `docs/qt/krita-blocks.md` §12.

Состав блоков, отклонения от upstream и план дальнейших блоков — `docs/qt/krita-blocks.md`;
лицензионные правила — `docs/qt/license-and-qt.md` §7, перечень файлов —
`THIRD_PARTY_NOTICES.txt` пункты 13–25.

## Лицензия

Qt используется только модулями под **LGPLv3** (Core, Gui, Widgets, Xml) и только в
**динамической** компоновке. Скопированный код Krita (см. выше) делает сам `vibetoon-qt.exe`
GPL-3.0-or-later — это отдельный бинарник, а не приложение в целом. Подробный разбор совместимости с VibeToon Joint License 1.0,
список обязательств и запретов — `docs/qt/license-and-qt.md`. Статическая сборка Qt
(«один exe») в этом проекте запрещена: это GPLv3-сценарий.

## Сборка

```powershell
# Qt 6.5+ (MSVC 2019/2022 x64), например через онлайн-установщик Qt
cmake -S qt -B build-qt -G "Visual Studio 17 2022" -A x64 -DCMAKE_PREFIX_PATH=C:\Qt\6.7.2\msvc2019_64
cmake --build build-qt --config Release
.\build-qt\Release\vibetoon-qt.exe
```

Для запуска вне Qt Creator нужны рядом с exe: `Qt6Core.dll`, `Qt6Gui.dll`,
`Qt6Widgets.dll` и `platforms\qwindows.dll` (обычно `windeployqt vibetoon-qt.exe`).

## Оболочка Studio и паритет Compose

Главное окно собрано вокруг рабочего пространства: слева док «Инструменты / слои», в центре
холст, справа «Свойства / диагностика», снизу таймлайн. Доки переставляются/скрываются через
«Окно»; тёмная палитра и группы инструментов повторяют иерархию Compose. Слои поддерживают
добавление/удаление, выбор, порядок, видимость и opacity в живом `LayerStack`; последний слой
защищён. Правая колонка содержит цвет, режим смешивания, дайзеринг, параметры кисти и диагностику.

Таймлайн связан с `LayerStack` стабильными ID экспозиций: переключение кадра, scrub и playback
выбирают свой cel-buffer на каждом track; F5 держит существующий buffer, blank/duplicate/ripple
обновляют ссылки, а кисть пишет в активный cel. Undo/Redo чередует завершённые штрихи и операции
таймлайна; surface остаётся доступен, пока история может ссылаться на его memento. Таблица кадров
показывает ключевые cels и удержания. Onion skin композитится перед текущим кадром с тёплым/холодным
tint, числом соседей, alpha и фильтром keyframes-only; CPU-кэш использует revisions cel surfaces и
сбрасывается адресно по изменившемуся содержимому. PSD document graph остаётся отдельным gap.
Собственный `.vtp` project round-trip и PNG sequence экспорт реализованы; GIF/MP4/MOV используют
найденный `ffmpeg` (GIF palette pipeline, H.264 для видео). PSD через Qt image plugin читается
только как flattened raster; PSD layer metadata/export отсутствуют. Сводная матрица — `docs/qt/parity.md`.

При активном native move/resize холст переиспользует последний кадр и откладывает DXGI
`ResizeBuffers` до settle/debounce; после смены экрана запрашивается полная перерисовка.
Реальный перенос между DPI-мониторами, чистое закрытие и измерение плавности требуют ручного
Windows/GPU прогона; checklist — `docs/qt/parity.md`.

## Файлы и текущие ограничения

- Собственный формат `.vtp` — атомарный JSON через `QSaveFile`; timeline, track/cel exposures,
  layer order/name/visibility/opacity/blend, active layer, onion settings, brush preset и цвет
  кисти сохраняются вместе с PNG-буферами cels. `KritaCanvasPipeline` содержит round-trip и PNG sequence тесты.
- PNG sequence экспортирует `frame_0001.png`, …; ZIP содержит PNG кадры `frame-000000.png`, …
  в стандартном классическом ZIP archive с атомарной публикацией.
- GIF/MP4/MOV доступны только если `ffmpeg` найден через `QStandardPaths`; GIF использует общую
  палитру, видео кодируется H.264/yuv420p с padding нечётных размеров. Encoder не включён в
  дистрибутив; FPS выбирается в диалоге, без encoder интерфейс показывает диагностическое сообщение.
- PSD import, если установленный Qt image plugin его читает, даёт сведённую картинку и
  предупреждение. PSD layers, names, visibility, opacity, blend/order и PSD export не поддержаны.
- Кисть имеет size/spacing/opacity/flow/hardness/pressure/stabilizer, интерполяцию Off/Soft/Strong,
  entry/exit taper и общий `.vtbrush`/XML обмен. Tool rail подключает brush, marker, erase,
  eyedropper, hand, zoom, rectangular marquee и перемещение выбранных пикселей; lasso/feather,
  scale/rotate/free transform и временный eraser modifier отсутствуют.

## Что уже есть в Блоке 1

* `MainWindow` — окно, меню «Правка/Вид», статус-строка;
* `CanvasHostWidget` — нативная дочерняя поверхность (будущий HWND для DXGI swap chain),
  политика жеста и дебаунс ресайза 120 мс;
* `WindowSessionFilter` — `WM_ENTERSIZEMOVE` / `WM_EXITSIZEMOVE` / `WM_SIZE` из Win32
  (паттерн GLFW `win32_window.c` и Dear ImGui #3672): во время перетаскивания/ресайза
  окно показывает последний готовый кадр, тяжёлая работа откладывается;
* `CommandBus` — именованные команды с очередью «адресат ещё не готов»: `Ctrl+Z`,
  нажатый до создания документа, откладывается, а не выдаёт «превью ещё не создано»;
* `ShortcutMap` (Блок 4) — реестр горячих клавиш: 23 действия, контексты
  `Global/Canvas/Timeline`, общий с Compose-версией профиль `~/.vibetoon/shortcuts.json`,
  атомарное сохранение, отбор комбинации у прежнего владельца и её возврат при сбросе.
  Подробности — `docs/windows/shortcut-system.md`;
* `InputRouter` + `CommandAction` поверх **настоящего** `KisShortcutMatcher` из Krita
  (Блок 5): зажатые клавиши, автоповтор, Ready/Running для жестов (ЛКМ = штрих,
  Space+ЛКМ = панорама), закрытие действий при потере фокуса, починка рассинхрона
  модификаторов, текстовые поля (`worksInText`) и попапы;
* `StrokeSampler` (образец — `KisPaintOpUtils` из Krita): эффективный шаг оттисков,
  равномерные оттиски между событиями, грязные прямоугольники патчами 128…512 px.
  Что именно взято и как адаптировано — `docs/qt/krita-patterns.md`.

## Проверка

```powershell
cmake -S qt -B build-qt -G "Visual Studio 17 2022" -A x64 -DCMAKE_PREFIX_PATH=C:\Qt\6.7.2\msvc2019_64
cmake --build build-qt --config Release
ctest --test-dir build-qt -C Release --output-on-failure
```

`vibetoon-qt-tests` — тесты реестра горячих клавиш (паритет с `ShortcutSystemTest`).
`TimelineModel` покрывает In/Out, scrub/playback boundary, hold, ripple и onion-reference логики.
Тесты Krita-блоков: `ctest -R Krita` — `KritaLayer`, `KritaStrokeEngine`, `KritaBrushSpacing`,
`KritaStrokesQueue` (очередь штрихов: порядок джобов, завершение, отмена, граничные случаи),
`KritaShortcutMatcher` (матчер ввода: комбинации, автоповтор, жесты Idle/Ready/Running,
потеря фокуса, текстовое поле, попап, `KisShortcutConfiguration`),
`KritaTilesAndPigment` (тайлы 64×64 и copy-on-write `KisTiledDataManager`, RGBA8-пространство
pigment, OVER с маской и непрозрачностью, оттиск кисти и его нарезка на патчи по тайлам),
`KritaColorsAndRegistry` (`KoColor` и XML, реестр пространств и профилей, конверсии
RGBA8↔RGBA16↔LABA16, прозрачность и клиппинг, кеш конверсий, оттиск цветом `KoColor`
из другого пространства), `KritaIccAndGamut` (ICC на lcms2: конверсии RGBA8↔RGBA16 через
`vt::iccConvertPixelsTo` и движок `icc` в реестре; `XYZA/F32` и `gamutXYY()`/`estimatedTRCXYY()`
на коде Krita; полный generic-набор режимов наложения Krita — MULTIPLY/SCREEN/DIFF/DARKEN
и др. — на RGBA8/RGBA16/LABA16). У `KoLabColorSpace` в порте одна правка против upstream:
каналы в `toQColor`/`fromQColor` читаются как 16-битные (в снимке они читались побайтно,
и Lab через «простой» движок превращался в чёрный) — см. `docs/qt/krita-blocks.md` §7.
ICC-слой (lcms2) для холста берёт RGBA-пары: Lab в Krita хранится в устаревшей 8-битной
кодировке, поэтому Lab конвертирует сам Krita. lcms ставится vcpkg-пакетом `lcms`
(интерфейсная цель `vt-lcms` в `qt/CMakeLists.txt`).
`KritaIccDitherAndGray` — Блок 9: настоящее хранилище профилей Krita (`KoColorProfileStorage`),
чтение ICC-профилей из памяти и файла через lcms2 (`vt::loadIccProfileFile`,
`vt::registerIccProfileFile`, `rgb8(profile)`) и границы (пустые данные, мусор, короткий или
отсутствующий файл); дайзеринг Krita (`vt::ensureDitherOps`, `ditherRowRgba16ToRgba8`,
`TileSurface::setDitheringEnabled` — 16-битный цвет 32768 даёт 2+ значения в строке с
разницей ≤ 1, 8-битный источник не меняется); новое пространство GRAYA/U8 (регистрация,
Rec.709, конверсии RGBA8/LABA16, альфа, оттиск серым `KoColor`, OVER). SIMD-композит в порт
не перенесён: в снимке Krita нет xsimd и генерируемого `KoMultiArchBuildSupport.h`.
`KritaStabilizerAndCurves` — Блок 10: скопированные `KisCubicCurve` (сплайн на Eigen,
`floatTransfer`/`interpolateLinear`, строка пресета с `is_corner`),
`KisStabilizerDelayedPaintHelper` (очередь отложенной отрисовки, «в голове всегда остаётся
точка», `end()`/`cancel()`) и `KisStabilizedEventsSampler` (интерполяция событий по времени);
наши адаптеры `vt::CurveOption` (пять режимов агрегации, `sizeLike`/`rotationLike`, границы
strength), `vt::dynamic_sensors` (16 сенсоров Krita), `vt::SpeedSmoother`; наш
`vt::StrokeStabilizer` (мгновенный и отложенный режимы, уменьшение дрожания, «хвост»,
отмена); влияние кривых на размер оттиска и шаг (`vt::BrushPreset`, XML round-trip) и
сквозной путь `vt::CanvasPipeline` со стабилизатором (undo, отмена посреди штриха,
NaN-давление). Подробности — `docs/qt/krita-blocks.md` §12.
`KritaLayersUndoDxgi` — Блок 11: стек слоёв `vt::LayerStack` (видимость, opacity, композит), `vt::UndoStack` с макрокомандами, undo/redo тайлового штриха через `KisTiledDataManager` memento и API DXGI flip-model presenter; на Windows холст выводит готовый CPU-кадр на отдельный HWND через DXGI, при ошибке остаётся QPainter fallback. Подробности — `docs/qt/krita-blocks.md` §14.
`KritaCanvasPipeline` — сквозной тест холста: ввод штриха → очередь штрихов Krita →
оттиски → тайловый слой → кадр для экрана (`TileSurface::toImage`, `QImage::Format_ARGB32`) →
отмена текущего штриха и undo последнего завершённого; плюс `vt::CanvasView` (зум колесом
вокруг курсора, панорама `Space+ЛКМ`, перевод координат холст↔экран). Экран теперь выводит
**тайлы**, а не список оттисков; цвет кисти (`KoColor`) и режим наложения задаются из панели
над холстом. Подробности — `docs/qt/krita-blocks.md` §9.
В CI это job `Qt skeleton build` (`.github/workflows/qt-build.yml`).

## Что дальше по блокам

| Блок | Содержимое |
| --- | --- |
| 2 | PSD node graph (79 слоёв), группы/маски, полноценная история документа — в Qt пока нет |
| 3 | Тайловые слои/cels, композиция, DXGI flip-model и stroke undo/redo на memento реализованы; SIMD-композит и camera rotation не перенесены |
| 4 | `ShortcutMap`/`InputRouter`, кисть/маркер/ластик/пипетка/рука/масштаб и прямоугольное выделение с pixel move подключены; advanced transform, временный eraser и UI редактор биндингов остаются gaps |
| 5 | Общий `.vtbrush`/XML обмен, size/spacing/pressure/opacity/flow/hardness/stabilizer, Soft/Strong interpolation и taper доступны; QR, tilt response и curve point editor отсутствуют |
| 6 | `.vtp` round-trip, PNG sequence/ZIP доступны; GIF/MP4/MOV зависят от ffmpeg; PSD editable layers/export и физическая GPU/DPI проверка не готовы — `docs/qt/readiness.md` |
