# Готовность к переходу на Qt: где мы, что мешает, что проверено

Документ фиксирует состояние после реализации Qt-Блока 11. Его задача — не реклама прогресса, а
честный ответ на вопрос «можно ли уже переключать пользователей на Qt-сборку».

Короткий ответ: **нет**. В Qt теперь есть собственный ограниченный `.vtp`-проект, per-cel пиксельные буферы, PNG sequence и опциональный GIF/MP4 через установленный ffmpeg. Но PSD layer graph, полный Compose document workflow и часть инструментов/истории отсутствуют; локальная сборка/CTest в текущем sandbox невозможны, а Windows/GPU/DPI не проверялись. Ниже перечислены реальные возможности и незакрытые пункты.

## Krita-блоки (прямой перенос исходников, с раунда 24)

Не путать с блоками порта 1–6 ниже: «Krita-блок N» — это порция **скопированного** кода из
официального Krita, подключаемая за одну итерацию. Правила и полный план —
`docs/qt/krita-blocks.md`.

| Krita-блок | Содержимое | Состояние |
| --- | --- | --- |
| 1 | `kis_global.h`, `kis_assert.h`, `KisSpacingInformation`, `KisTimingInformation`, `KisStrokeSpeedMeasurer` | сделан (раунд 24): шаг оттисков и скорость штриха считает код Krita, ctest `KritaLayer` |
| 2 | `KisDistanceInformation` + `KisPaintInformation` + `paintLine()` + поддержка (30 файлов) | сделан (раунд 25): оттиски на холсте ставит родной движок Krita, ctest `KritaStrokeEngine` |
| 3 | `kis_paintop_utils.cpp` (`effectiveSpacing`/`effectiveTiming`) + `vt::BrushPreset`/`BrushSettingsPanel` | сделан (раунд 26): шаг и аэрозоль считаются из настроек кисти родной математикой Krita, ctest `KritaBrushSpacing`; сам `KisSpacingOption` ждёт pigment/kritaui (Блоки 6–7) |
| 4 | типы штриха Krita (`KisStroke`, `KisStrokeJob`, `KisStrokeStrategy`, `Kundo2MagicString`) + наша `vt::StrokeQueue` | сделан (раунд 27): жест пера идёт через очередь штрихов, отмена снимает оттиски штриха, ctest `KritaStrokesQueue`; сама `KisStrokesQueue` с `KisUpdaterContext` ждёт Блока 6 (тайлы/pigment) |
| 5 | `KisShortcutMatcher` (ввод) + `KisAbstractInputAction`, `KisShortcutConfiguration`, тач/native-жесты; наш мост `vt::InputRouter` | сделан (раунд 28): комбинации, автоповтор, жесты Idle/Ready/Running, фокус, текстовые поля/попапы — на коде Krita, ctest `KritaShortcutMatcher`; `KisInputManager`/`KisExtendedModifiersMapper` ждут `kritaui` |
| 6 | тайлы Krita (`kis_tile`, `KisTiledDataManager`, `tiles3/swap`) + цвет/пигмент (`KoColorSpace`, RGBA8, `KoCompositeOpOver`) | сделан (раунд 29): 146 файлов, оттиски штриха ложатся в настоящие тайлы 64×64 через OVER pigment, ctest `KritaTilesAndPigment`; `KoColor`/реестр пространств/конверсии/lcms2 и `KisPaintDevice`+`KisPainter` — Блок 7 |
| 7 | `KoColor` + реестр цветовых пространств (`KoColorSpaceRegistry`) + система и кеш конверсий (`KoColorConversionSystem/Cache`, `KoSimpleColorSpaceEngine`), пространства RGBA16/LABA16/ALPHA | сделан (раунд 30): 52 файла, цвет кисти и конверсии между пространствами — на коде Krita, ctest `KritaColorsAndRegistry`; icc/lcms2, профили из файлов, SIMD-операции и остальные пространства — Блок 8 (сделан) |
| 8 | ICC на lcms2 (`vt_icc`), `XYZA/F32` для `gamutXYY()`/`estimatedTRCXYY()` (код Krita), полный набор режимов наложения Krita (generic, без SIMD) | сделан (раунд 31): lcms2 из vcpkg, icc-движок в реестре, `gamutXYY` на RGBA8 (125 точек, D65), MULTIPLY/SCREEN/DIFF/DARKEN и др. на RGBA8/RGBA16/LABA16, ctest `KritaIccAndGamut`; SIMD (xsimd), дайзеринг, ICC-профили из файлов, proofing и остальные пространства — Блок 9 |
| 9 | ICC-профили из файлов (`KoColorProfileStorage`), дайзеринг Krita, GRAYA/U8 | сделан (раунд 33): 4 файла, `.icc/.icm` на lcms2, 16→8 бит dither-операциями Krita, ctest `KritaIccDitherAndGray`; SIMD-композит и soft-proofing не перенесены |
| 10 | стабилизатор штриха (`KisStabilizerDelayedPaintHelper`, `KisStabilizedEventsSampler`), кривые давления/скорости (`KisCubicCurve` + математика `KisCurveOption`/`KisDynamicSensor*`), `KisSpeedSmoother` | сделан (раунд 41): 7 файлов Krita как есть, адаптеры в `qt/krita/glue`, наш `vt::StrokeStabilizer` и кривые в `vt::BrushPreset`, ctest `KritaStabilizerAndCurves` (зелёный в CI, 13/13); режимы Simple/Weighted/PixelPerfect и редактор кривых не перенесены |
| 11 | слои, тайловые memento undo/redo и DXGI flip-model в `CanvasHostWidget` | реализовано; проверяется CI (`KritaLayersUndoDxgi`) |

## Что сделано по блокам

| Блок | Содержимое | Где живёт | Состояние |
| --- | --- | --- | --- |
| 1 | отложенные `Ctrl+Z/Y`, кодировка логов, измеряемость кадров, каркас окна Qt | Compose + `qt/` | закрыт |
| 2 | модель документа, слои PSD 4800×7000 / 79 слоёв, единый Undo/Redo | Compose (`EditableSessionModel`) | закрыт |
| 3 | холст: D3D11/DXGI, композит, зум/панорама/поворот, быстрый путь камеры | нативный `render/d3d11` | закрыт |
| 4 | горячие клавиши: контексты, профиль, конфликты; Qt-реестр `ShortcutMap` | Compose + `qt/` | закрыт |
| 5 | кисти `.vtbrush`, конструктор, QR, стабилизатор/Taper | Compose | закрыт |
| 6 | стабилизация (фокус ввода), тесты, CI, этот документ | оба | этот блок |

Важно понимать разделение: Compose Desktop использует нативные C++/D3D11 компоненты через JNI. Qt-порт повторно использует Krita-движок для штрихов/тайлов, но его собственная модель проекта `.vtp` ограничена и не эквивалентна Compose/PSD document model.

## Паритет: что уже есть в Qt

| Возможность | Compose | Qt |
| --- | --- | --- |
| окно, меню, статус-строка | да | да |
| жест перемещения/ресайза (`WM_ENTERSIZEMOVE`) | да | да (`WindowSessionFilter`) |
| шина команд с очередью «превью ещё не создано» | да | да (`CommandBus`) |
| горячие клавиши: контексты, профиль JSON, конфликты | да | да (`ShortcutMap`, общий `shortcuts.json`) |
| разбор ввода: модификаторы, автоповтор, жесты, фокус | да | да (`KisShortcutMatcher` Krita + `InputRouter`) |
| инструменты (кисть/маркер/ластик/…) | да | brush/marker/eraser выбор через пресет, прямоугольное выделение и перемещение пикселей, erase composite/eyedropper/hand/zoom подключены; lasso/feather/scale/rotate и временный eraser отсутствуют |
| документ/PSD | да | `.vtp` с timeline, cels, слоями, порядком, видимостью, opacity, blend, onion, brush preset и цветом; PSD — только flattened через Qt image plugin |
| слои холста, undo/redo | да | `LayerStack`, cel buffers, Krita tile memento; interleaved history для timeline, штрихов, layer name/order/visibility/opacity/blend, brush preset и цвета; add/remove undoable через snapshot, очищает только native stroke/timeline history |
| цвет: ICC-профили из файлов, дайзеринг, GRAYA/U8 | да | `vt_icc_profile`, `vt_dither`, `vt_gray_u8_colorspace`; color dialog + swatches; SIMD-композита нет |
| холст, композит, камера | да (нативно) | тайловые слои, композит, зум/панорама, DXGI flip-model с QPainter fallback |
| кисти `.vtbrush`, конструктор, QR | да | общий `.vtbrush` import/export и XML, size/spacing/opacity/flow/hardness/pressure/stabilizer, Soft/Strong interpolation и entry/exit taper | QR, tilt response и редактор точек кривых отсутствуют; taper финализируется на pointer-up в атомарном undo-штрихе |
| стабилизатор штриха (окно усреднения, отложенная отрисовка) | да | да (`vt::StrokeStabilizer` на классах Krita; режимов Simple/Weighted/PixelPerfect нет) |
| кривые давления/скорости | да | да (кривые Krita `KisCubicCurve`; в UI — заготовки, а не редактор точек) |
| экспорт PNG/ZIP/GIF/MOV | да | PNG sequence и ZIP из PNG-кадров; GIF palette-aware; MP4/MOV H.264 через ffmpeg с FPS control | PSD export отсутствует; video/GIF encoder внешний

Qt уже умеет редактировать тайловые cels, основные инструменты, собственный проект и frame export. Это всё ещё не функциональный parity с Compose и не готовая замена основного приложения: ключевые ограничения — PSD document graph, полноценная история документа, отсутствующие инструменты и непроверенный Windows/GPU путь.

## CI

* `Sprint 1 Windows build` — основной прогон: нативная сборка, `ctest` (ComposeCore,
  D3D11 smoke на WARP, DesktopStrokeSampler, PointerPolicy, Win32File, PsdHeader), фикстуры
  PSD, JNI-смоуки, Gradle-тесты домена и десктопа, Compose-смоуки, проверка манифеста
  портативного архива. Именно этот прогон кладёт zip в релиз.
* `Qt skeleton build` — ставит Qt 6.7.2 (MSVC 2019 x64), конфигурирует `qt/`, собирает
  `vibetoon-qt` и тестовые исполняемые файлы, запускает CTest. В `qt/CMakeLists.txt` сейчас
  зарегистрировано 15 CTest cases; `KritaCanvasPipeline` также проверяет `.vtp` round-trip, PNG sequence/ZIP и stroke dynamics. Самый последний исход CI после новых изменений ещё должен быть проверен; в
  текущем sandbox `cmake`/Qt отсутствуют, поэтому локальная сборка и CTest не выполнялись; Java также отсутствует, поэтому Gradle-тесты не запускались.
* `Publish build to repository` — публикация портативного архива в Releases по
  `.github/publish-build.json`.

## Что мешает переключиться

1. **Лицензия.** Qt под LGPLv3 в динамической компоновке против Joint License 1.0 проекта —
   вопрос **не закрыт** (см. `docs/qt/license-and-qt.md`). Нельзя выдавать это за решённое:
   либо проект принимает LGPL-обязательства целиком, либо Qt-сборка не может быть
   официальной заменой. Пока Qt-сборка не входит в релиз.
2. **Документ в Qt ограничен.** `.vtp` сохраняет тайловые слои/cels, timeline, onion, brush preset и paint color; PSD 79-layer node graph, группы/маски, colorspace metadata и полная cross-property history ещё не реализованы.
3. **Холст в Qt частично подключён.** Тайлы `KisTiledDataManager` выводятся через `TileSurface::toImage()` и DXGI/QPainter fallback; доступна interleaved Undo/Redo для штрихов, timeline и ряда свойств. Это ещё не транзакционная история всех операций документа, а реальные GPU/DPI/tablet проверки остаются обязательными.
4. **Файловые форматы ограничены.** `.vtp` round-trip, PNG sequence и ZIP из кадров реализованы; PSD импорт возможен только как flattened image через доступный Qt plugin. Editable PSD import/export отсутствует. GIF/MP4/MOV требуют установленный `ffmpeg`.
5. **Проверка на живом железе.** CI на WARP и синтетических указателях есть для предыдущих ревизий, но не подтверждает текущий незакоммиченный diff; реальный GPU, планшеты и DPI-масштабирование в CI не проверяются.

## Критерии, при которых переход считается готовым

- [ ] лицензионный вопрос Qt закрыт юридически и зафиксирован в `docs/qt/license-and-qt.md`;
- [ ] Qt-сборка открывает PSD 4800×7000 / 79 слоёв с редактируемыми PSD-слоями и не падает на бюджете пикселей (сейчас PSD лишь flattened raster через plugin);
- [~] `.vtp` сохраняет/восстанавливает слои, timeline/cels, onion, brush preset и цвет; interleaved Undo/Redo покрывает add/remove через snapshots и ряд свойств, но структурное изменение очищает native stroke/timeline history и не все операции документа;
- [~] холст: zoom/pan, compositing layers, DXGI, rectangular selection и pixel move есть; canvas rotation, lasso/feather, scale/rotate/free transform и GPU/DPI validation отсутствуют;
- [~] обе оболочки читают/пишут общий `.vtbrush`; Qt применяет pressure/spacing/stabilizer/interpolation/taper, но полное совпадение shape и tilt parity не подтверждены; QR отсутствует;
- [~] PNG sequence/ZIP, GIF, MP4 и MOV доступны; GIF/видео требуют ffmpeg; PSD export отсутствует;
- [ ] `Qt skeleton build` зелёный на каждый коммит в `qt/**`;
- [ ] проверены реальный GPU, планшет и 150 %/200 % DPI на живой Windows-машине.

Юридический вопрос не останавливает запрошенную разработку; официальная замена в релизе всё равно требует отдельного решения проекта. Критерии проверки `.vtbrush`-поведения, полноценного document parity и физической проверки остаются незакрытыми; частичные функции отмечены `~`, а не объявлены полным parity.

## Риски, которые уже видны

* **Две оболочки живут параллельно.** Любая правка поведения (например, маршрутизация
  хоткеев) должна появляться в обеих; тест `vibetoon-qt-tests` дублирует
  `ShortcutSystemTest` намеренно, чтобы расхождение ловилось сразу.
* **Общий профиль `~/.vibetoon/shortcuts.json`** означает, что обе оболочки обязаны
  понимать один формат. Файл общий — значит совместимость формата это не пожелание, а
  требование: любое изменение ключей ломает чужой профиль.
* **Коды клавиш в AWT-виде** в общем профиле — сознательный компромисс: Qt переводит
  `Qt::Key` в AWT-коды таблицей. Новая служебная клавиша должна добавляться в обе таблицы.
* **Ограниченная локальная валидация.** В этом sandbox отсутствуют `cmake`, Qt SDK и Java; после последних правок C++-сборка/CTest и Gradle-тесты не запускались. Нужен CI-прогон. Физический Windows GPU/DPI/tablet прогон также остаётся ручным.

## Как проверять сейчас

```powershell
# Qt-каркас и его тесты (локально, нужен Qt 6.5+)
cmake -S qt -B build-qt -G "Visual Studio 17 2022" -A x64 -DCMAKE_PREFIX_PATH=C:\Qt\6.7.2\msvc2019_64
cmake --build build-qt --config Release
ctest --test-dir build-qt -C Release --output-on-failure
```

```powershell
# Приложение целиком (Compose-сборка, см. docs/windows/builds.md)
.\gradlew.bat :desktop:run
```

Логи: `%USERPROFILE%\.vibetoon\logs`. Строка `[keys]` показывает маршрутизацию клавиш,
`[render]` — кадры и долю кадров «только вывод».
