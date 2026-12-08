# Сборка VibeToon (линия Krita) под Windows

Документ описывает, как получить `VibeToon-windows-x64.zip` — либо локально одним скриптом,
либо автоматически через GitHub Actions. Относится к ветке `feat/vibetoon-krita-base`
(её создаёт `tools/krita/import-krita-base.sh`).

## Что требуется

| Компонент | Требование | Зачем |
|---|---|---|
| ОС | Windows 10/11 x64 | MSVC-цель, resource-компилятор для `.rc`/`.ico` |
| Visual Studio 2022 | «Desktop development with C++» + Windows 10/11 SDK | компилятор, `rc.exe`, `mt.exe` |
| Python 3.10+ | `python` в PATH | bootstrap KDE Craft |
| CMake + Ninja | ставятся Craft'ом; либо свои | конфигурация/сборка |
| Диск | ~10 ГБ свободно (Craft + зависимости + build) | Krita тянет Qt 5.15, KF5, ICU, exiv2, OpenColorIO, … |
| Время | первый запуск 1.5–3 ч, повторный 25–50 мин | bootstrap Craft занимает почти всё первое время |

Krita **не собирается** «просто CMake»: нужен Qt 5.15 + KDE Frameworks 5 + десятки
библиотек. На Windows официальный путь — KDE Craft; скрипт сам его разворачивает в
`C:\CraftRoot` и переиспользует.

## Вариант A. Локальная сборка одним скриптом

```powershell
# из корня репозитория на ветке feat/vibetoon-krita-base
powershell -ExecutionPolicy Bypass -File tools\krita\build-windows.ps1

# если Craft уже развёрнут и нужно просто пересобрать:
powershell -ExecutionPolicy Bypass -File tools\krita\build-windows.ps1 -SkipDeps

# с проверкой, что GUI стартует (нужен интерактивный рабочий стол):
powershell -ExecutionPolicy Bypass -File tools\krita\build-windows.ps1 -SmokeSeconds 20

# посмотреть план, ничего не делая:
powershell -ExecutionPolicy Bypass -File tools\krita\build-windows.ps1 -DryRun
```

Что делает скрипт (7 шагов, каждый логируется):

1. **окружение** — находит `C:\CraftRoot`, подхватывает `CraftEnv.ps1`; если Craft нет —
   качает `CraftBootstrap.py`, ставит Craft и тянет дерево зависимостей Krita (`craft -i krita`);
   альтернатива — `-QtDir`/`-KF5Dir` для уже установленных Qt/KF5;
2. **configure** — `cmake -G Ninja -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF`;
3. **build** — `cmake --build --parallel` (появляются `vibetoon.dll`, `vibetoon.exe`, плагины);
4. **smoke (build)** — `vibetoon.exe --version` должен вернуть 0 и напечатать версию;
5. **install + stage** — `cmake --install` в `stage-windows`, затем `windeployqt` и копирование
   runtime-DLL/плагинов из Craft (ICU, KF5, imageformats, platforms, styles…);
6. **smoke (stage)** — повторный `--version`, но с `PATH`, урезанным до staging-каталога:
   именно это доказывает, что портативный архив запустится на чистой машине;
7. **package** — `VibeToon-windows-x64.zip` + SHA256 в консоль.

Результат: `VibeToon-windows-x64.zip` в корне репозитория (пункт 7 печатает размер и хеш).

Типичные проблемы:

- *`cmake` не найден* — Craft не подхватился: проверьте `C:\CraftRoot\CraftEnv.ps1` и повторите.
- *staged `--version` падает с 0xc0000135 / «не найден DLL»* — не хватает зависимости:
  скрипт печатает вывод; добавьте нужную DLL из `C:\CraftRoot\bin` в `stage-windows\bin`.
- *долгая линковка / нехватка памяти* — Krita линкуется в 1–2 потока на 16 ГБ RAM:
  запустите с `-Config Release` (по умолчанию) и закройте лишнее.
- *длинные пути* — включите `LongPathsEnabled` или разместите репозиторий ближе к корню (`C:\v\`).

## Вариант B. GitHub Actions (после `--push`)

Импорт кладёт в ветку `.github/workflows/krita-vibetoon-windows.yml`. Он запускается на
`push` в `feat/vibetoon-krita-base` и вручную (`workflow_dispatch`), шаги:

1. `verify_rebranded_tree.py` — падает, если в дереве остались пользовательские «Krita»,
   битый XML/JSON или сломанные CMake-цели;
2. кэш `C:\CraftRoot` (`actions/cache`, ключ `craft-windows-krita5-<key>`);
3. `build-windows.ps1` (configure → build → smoke → stage → smoke → zip);
4. artifact **`VibeToon-windows-x64`** (retention 30 дней) + summary с размером и SHA256.

Время и ограничения (честно):

| Сценарий | Длительность | Комментарий |
|---|---|---|
| первый прогон (кэш пуст) | 90–180 мин | bootstrap Craft + все зависимости Krita |
| повторный (кэш горячий) | 25–50 мин | configure + build + packaging |
| лимит job'а | 300 мин | заложен с запасом на холодный кэш |
| размер кэша | 3–6 ГБ | квота GitHub Actions |

Скачать артефакт:

```bash
gh run list --branch feat/vibetoon-krita-base --limit 3
gh run watch <run-id>
gh run download <run-id> -n VibeToon-windows-x64 -D .
```

## Что проверено, а что нет

- Проверено здесь (Linux-песочница): сам импорт и ребрендинг — полный прогон на
  Krita v5.2.16, 11 919 файлов, `verify_rebranded_tree.py` = 0 проблем, C++-идентификаторы
  не изменены (0 расхождений на 12 007 файлах), JSON/XML/.ui валидны.
- **Не проверено**: реальная компиляция MSVC, `windeployqt`, запуск GUI на Windows.
  В песочнице нет Windows, MSVC, Qt и Craft, поэтому сборка возможна только на вашей машине
  или в GitHub Actions. Скрипт построен на документированных шагах Craft/CMake, но первый
  запуск считается «холодным» — закладывайте время и читайте лог.
- Не проверяется автоматически: Windows Ink/планшеты, реальные GPU (ANGLE/OpenGL),
  multi-monitor DPI, старые сборки Windows.
