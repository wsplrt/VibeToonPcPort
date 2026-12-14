# Готовность к переходу на Qt: где мы, что мешает, что проверено

Документ фиксирует состояние после реализации Qt-Блока 11. Его задача — не реклама прогресса, а
честный ответ на вопрос «можно ли уже переключать пользователей на Qt-сборку».

Короткий ответ: **нет**. Qt-оболочка собирается, тестируется и умеет часть оболочки, но
полноценной модели документа и экспорта в ней по-прежнему нет — они живут в Compose-ветке. Тайловый холст, слои, штриховой undo/redo и DXGI-вывод добавлены в Qt-Блоке 11. Ниже это
разложено по пунктам, чтобы решение о переходе принималось по фактам, а не по названиям
блоков.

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

Важно понимать разделение: **рендер и модель документа уже нативные (C++/D3D11)**, а оболочка
на Compose Desktop ходит в них через JNI. Переход на Qt — это замена оболочки, а не движка.

## Паритет: что уже есть в Qt

| Возможность | Compose | Qt |
| --- | --- | --- |
| окно, меню, статус-строка | да | да |
| жест перемещения/ресайза (`WM_ENTERSIZEMOVE`) | да | да (`WindowSessionFilter`) |
| шина команд с очередью «превью ещё не создано» | да | да (`CommandBus`) |
| горячие клавиши: контексты, профиль JSON, конфликты | да | да (`ShortcutMap`, общий `shortcuts.json`) |
| разбор ввода: модификаторы, автоповтор, жесты, фокус | да | да (`KisShortcutMatcher` Krita + `InputRouter`) |
| инструменты (кисть/маркер/ластик/…) | да | только команда `tool.*` в шине, кисти нет |
| документ/PSD | да | **нет** (слойная модель документа ещё не перенесена) |
| слои холста, undo/redo штрихов | да | да (`LayerStack`, Krita tile memento, `UndoStack`) |
| цвет: ICC-профили из файлов, дайзеринг, GRAYA/U8 | да | да (`vt_icc_profile`, `vt_dither`, `vt_gray_u8_colorspace`; SIMD-композита нет) |
| холст, композит, камера | да (нативно) | тайловые слои, композит, зум/панорама, DXGI flip-model с QPainter fallback |
| кисти `.vtbrush`, конструктор, QR | да | **нет** |
| стабилизатор штриха (окно усреднения, отложенная отрисовка) | да | да (`vt::StrokeStabilizer` на классах Krita; режимов Simple/Weighted/PixelPerfect нет) |
| кривые давления/скорости | да | да (кривые Krita `KisCubicCurve`; в UI — заготовки, а не редактор точек) |
| экспорт PNG/ZIP/GIF/MOV | да | **нет** |

То есть Qt сейчас — это окно, клавиатура и ввод (матчер Krita). Всё остальное — предмет следующих работ, и
называть это «портом» пока нельзя.

## CI

* `Sprint 1 Windows build` — основной прогон: нативная сборка, `ctest` (ComposeCore,
  D3D11 smoke на WARP, DesktopStrokeSampler, PointerPolicy, Win32File, PsdHeader), фикстуры
  PSD, JNI-смоуки, Gradle-тесты домена и десктопа, Compose-смоуки, проверка манифеста
  портативного архива. Именно этот прогон кладёт zip в релиз.
* `Qt skeleton build` — ставит Qt 6.7.2 (MSVC 2019 x64), конфигурирует `qt/`, собирает
  `vibetoon-qt` и тестовые исполняемые файлы, запускает `ctest` (**14 тестов**, включая
  Krita-блоки 1–11: слои, memento undo/redo и DXGI/QPainter fallback — `KritaLayersUndoDxgi`; стабилизатор штриха и кривые давления/скорости —
  `KritaStabilizerAndCurves`, ICC-профили из файлов, дайзеринг и GRAYA/U8 —
  `KritaIccDitherAndGray`, и сквозной тест холста `KritaCanvasPipeline`). Раньше `qt/**` не
  компилировался нигде: код писался «в стол».
* `Publish build to repository` — публикация портативного архива в Releases по
  `.github/publish-build.json`.

## Что мешает переключиться

1. **Лицензия.** Qt под LGPLv3 в динамической компоновке против Joint License 1.0 проекта —
   вопрос **не закрыт** (см. `docs/qt/license-and-qt.md`). Нельзя выдавать это за решённое:
   либо проект принимает LGPL-обязательства целиком, либо Qt-сборка не может быть
   официальной заменой. Пока Qt-сборка не входит в релиз.
2. **Документ, слои, история в Qt отсутствуют.** Модель есть в Kotlin
   (`EditableSessionModel`), а не в C++. Значит перенос — это либо вынос модели в C++,
   либо хостинг JVM-модели из Qt-процесса (второе дешевле, но сохраняет зависимость от JRE).
3. **Холст в Qt частично подключён** (раунд 32): тайлы `KisTiledDataManager` выводятся на
   экран через `TileSurface::toImage()` → `paintEvent`, работают зум колесом, панорама
   `Space+ЛКМ`, цвет кисти (`KoColor`), режимы наложения и отмена штриха/undo последнего
   штриха. Не хватает swap chain DXGI (сейчас кадр идёт через `QPainter`), композита
   нескольких слоёв, redo и memento тайлов; см. `docs/qt/krita-blocks.md` §9.
4. **Кисти и экспорт в Qt не портированы.** Движок штриха нативный, но пресеты, конструктор,
   QR и экспорт — Kotlin.
5. **Проверка на живом железе.** Все релизы собраны и проверены в CI на WARP и синтетических
   указателях; реальный GPU, планшеты и DPI-масштабирование в CI не проверяются.

## Критерии, при которых переход считается готовым

- [ ] лицензионный вопрос Qt закрыт юридически и зафиксирован в `docs/qt/license-and-qt.md`;
- [ ] Qt-сборка открывает PSD 4800×7000 / 79 слоёв и не падает на бюджете пикселей;
- [ ] в Qt работают Undo/Redo с той же единой очередью, что и в Compose (нет расхождения
      «отменил штрих — откатился таймлайн»);
- [~] холст: зум/панорама есть (раунд 32), поворота нет, композита слоёв нет;
- [ ] камера/поворот и композит без пересборки полного кадра;
- [ ] кисти: `.vtbrush` читается обеими оболочками, штрих совпадает по форме;
- [ ] экспорт PNG/ZIP/GIF/MOV даёт те же файлы, что Compose-сборка (сверка структурная);
- [ ] `Qt skeleton build` зелёный на каждый коммит в `qt/**`;
- [ ] проверены реальный GPU, планшет и 150 %/200 % DPI на живой Windows-машине.

Пункты 2–6 сейчас не выполнены — это и есть содержание следующих итераций, а не «мелочи».

## Риски, которые уже видны

* **Две оболочки живут параллельно.** Любая правка поведения (например, маршрутизация
  хоткеев) должна появляться в обеих; тест `vibetoon-qt-tests` дублирует
  `ShortcutSystemTest` намеренно, чтобы расхождение ловилось сразу.
* **Общий профиль `~/.vibetoon/shortcuts.json`** означает, что обе оболочки обязаны
  понимать один формат. Файл общий — значит совместимость формата это не пожелание, а
  требование: любое изменение ключей ломает чужой профиль.
* **Коды клавиш в AWT-виде** в общем профиле — сознательный компромисс: Qt переводит
  `Qt::Key` в AWT-коды таблицей. Новая служебная клавиша должна добавляться в обе таблицы.
* **Отсутствие локальной сборки.** Ни Qt, ни JDK в рабочем окружении нет, поэтому все
  прогоны идут через CI: ошибка видна через 5–15 минут, а не сразу.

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
