# VibeToon — каркас Qt-порта (Блоки 1–4)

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

Состав блоков, отклонения от upstream и план блоков 5–8 — `docs/qt/krita-blocks.md`;
лицензионные правила — `docs/qt/license-and-qt.md` §7, перечень файлов —
`THIRD_PARTY_NOTICES.txt` пункты 13–16.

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
* `ShortcutMatcher` (образец — `KisShortcutMatcher` из Krita): состояние ввода —
  зажатые клавиши, автоповтор, Ready/Running для жестов (Space+ЛКМ = панорама),
  закрытие действий при потере фокуса, починка рассинхрона модификаторов;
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
Тесты Krita-блоков: `ctest -R Krita` — `KritaLayer`, `KritaStrokeEngine`, `KritaBrushSpacing`,
`KritaStrokesQueue` (очередь штрихов: порядок джобов, завершение, отмена, граничные случаи).
В CI это job `Qt skeleton build` (`.github/workflows/qt-build.yml`).

## Что дальше по блокам

| Блок | Содержимое |
| --- | --- |
| 2 | Модель документа, слои PSD 4800×7000 / 79 слоёв, жизненный цикл Undo/Redo |
| 3 | Холст и рендер: D3D11/DXGI (или QRhi), композит, зум/панорама, большой холст |
| 4 | Горячие клавиши (профили, контексты, текстовые поля/попапы), инструменты, панели — **реестр и разбор нажатий готовы** (`ShortcutMap`), панели — дальше |
| 5 | Кисти `.vtbrush`, конструктор с предпросмотром, QR, стабилизатор/интерполяция/taper |
| 6 | Стабилизация, тесты, сборка/CI, готовность к переходу — `docs/qt/readiness.md` (переход пока **не** готов: в Qt нет документа, холста, кистей и экспорта) |
