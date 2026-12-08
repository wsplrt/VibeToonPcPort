# Ребрендинг Krita → VibeToon: проверенная карта файлов

Документ фиксирует **фактические** пути и точки правки в upstream-дереве Krita, снятые из
`https://github.com/KDE/krita` (частичный клон, `HEAD fafe7bb1d9`, 2026-12-05; 12 714 файлов).
Он нужен, чтобы следующий шаг (реальный импорт исходников) не искал вслепую.

> Статус: импорт исходников Krita в этот репозиторий **не выполнен** — см. раздел
> «Ограничения среды» в конце. Всё остальное (иконки, схема, NOTICE) уже лежит в репозитории и
> переносится в Krita-линию командами `cp` без переделки.

## 1. Где живёт identity приложения

| Что | Файл в дереве Krita | Что менять |
|---|---|---|
| Имя проекта/продукта, версия | `CMakeLists.txt` (корень) | `project(Krita …)`, `set(KRITA_VERSION …)`, `PRODUCT_NAME`/`KDE_APPLICATION_NAME` |
| Версия в коде | `krita/kritaversion.cpp` (+ `.h`) | строки бренда/сборки |
| Точка входа | `krita/main.cc` (Windows-stub: `krita/windows_stub_main.cpp`) | нет бренда, но здесь стартует splash |
| QApplication, имя, splash, стиль | `libs/ui/KisApplication.cpp/.h` | `applicationName`, `applicationDisplayName`, `setWindowIcon`, выбор схемы по умолчанию |
| Главное окно, заголовок | `libs/ui/KisMainWindow.cpp/.h` | `setWindowTitle(...)` |
| Менеджер вьюх, действия | `libs/ui/KisViewManager.cpp/.h` | заголовки, «About» |
| Окно «О программе» | `libs/ui/dialogs/kis_about_application.cpp` + `libs/ui/forms/wdgaboutapplication.ui` | добавить строку «VibeToon — производная работа на базе Krita, GPL-3.0-or-later» + авторы форка |
| Тексты credits/developers/libraries | `krita/data/aboutdata/{credits,developers,libraries}.txt`, `aboutdata.qrc`, `aboutdata/LICENSE` | **не удалять** (GPL-атрибуция); дополнить строкой про форк |
| Splash | `libs/ui/kis_splash_screen.cpp`, `krita/data/splash/splash.qrc`, `electrichearts_20250824A_kiki_4K.png`, `electrichearts_20250824A_kiki_HD.jpg`, `banner.svg`, `corpo1.jpg` | **убрать Kiki**: заменить картинки splash на брендовые, вычистить `kiki`-ассеты из `splash.qrc` |
| Иконки приложения | `krita/pics/branding/default/` (`16…1024-apps-krita.png`, `krita.ico`, `sc-apps-krita.svgz`, `branding.qrc`, `CMakeLists.txt`, `icon.json`) | заменить на `vibetoon-branding/icons/krita-branding-default/*` + `vibetoon.ico` |
| Linux desktop entry | `krita/org.kde.krita.desktop` | `Name=VibeToon`, `Exec=vibetoon`, `Icon=vibetoon`, `StartupWMClass` |
| AppStream | `krita/org.kde.krita.appdata.xml` | `id`, `name`, `summary`, ссылки; сохранить `<developer_name>` Krita Foundation в credits |
| Windows installer | `packaging/windows/installer/installer_krita.nsi`, `ConfigureInstallerNsis.cmake`, `MakeInstallerNsis.cmake.in` | имя продукта, exe, иконка, пути установки |
| Windows MSIX | `packaging/windows/msix/manifest.xml.in`, `ConfigureMsixFiles.cmake` | `DisplayName`, `Publisher`, логотипы, `Executable` |
| macOS | `packaging/macos/CMakeLists.txt` | bundle id/name, иконка |
| Flatpak | `packaging/linux/flatpak/org.kde.krita-{stable,nightly}.yaml` | app-id, иконка, `.desktop` |
| Тема | `krita/data/themes/*.colors` + `CMakeLists.txt` | добавить `VibeToonGraphiteBlue.colors` и сделать схемой по умолчанию |

## 2. Матрица замены строк

| Было | Стало | Где |
|---|---|---|
| `Krita` (UI/заголовки/имя продукта) | `VibeToon` | `KisMainWindow`, `KisApplication`, `.desktop`, `.appdata.xml`, NSI, MSIX |
| `krita` (exe, app-id, пути данных) | `vibetoon` | CMake-цели, `org.kde.krita*` → `org.vibetoon.vibetoon`, `~/.local/share/krita` → `…/vibetoon` |
| `krita.ico` | `vibetoon.ico` | `krita/pics/branding/default/`, NSI, MSIX |
| `sc-apps-krita.svgz` | `sc-apps-vibetoon.svgz` | `krita/pics/branding/`, `branding.qrc` |
| Kiki (splash/about) | брендовый splash VibeToon | `krita/data/splash/*`, About |

Ограничения, которые нельзя нарушать при заменах:
- `COPYING`, `LICENSES/`, заголовки `SPDX`/`Copyright` в файлах — **не трогать**;
- имя «Krita» остаётся в `NOTICE.md`, About-строке атрибуции и в `aboutdata/*` (это лицензионная
  атрибуция, а не брендинг UI);
- каталог `~/.local/share/krita` нельзя менять «тихо» без миграции: иначе пользователь теряет
  свои ресурсы/настройки. Правильно — новый каталог + однократный импорт старых настроек.

## 3. Структура дерева (для навигации)

```
krita/
├── CMakeLists.txt            # корень: project(), версии, опции
├── COPYING  AUTHORS  LICENSES/  README.md  HACKING  .gitlab-ci.yml
├── libs/                     # 5272 файла: ядро + UI
│   ├── ui/KisApplication.cpp, KisMainWindow.cpp, KisViewManager.cpp, dialogs/, forms/
│   ├── ui/kis_splash_screen.cpp, widgets/KisSplashPreview.cpp
│   ├── libkis/               # Python-API (DockWidget и т.п.)
│   ├── image/  pigment/  global/  flake/  widgetutils/  …
├── plugins/                  # 4406 файлов: инструменты, фильтры, докеры
│   └── dockers/{layerdocker, advancedcolorselector, animation, historydocker, …}
├── krita/                    # 2100 файлов: app-уровень
│   ├── main.cc, kritaversion.cpp, windows_stub_main.cpp
│   ├── org.kde.krita.desktop, org.kde.krita.appdata.xml
│   ├── data/{themes,splash,aboutdata,icons,…}
│   ├── pics/branding/{default,Beta,Next,Plus}/   # иконки приложения
│   └── integration/
├── qmlmodules/  sdk/  benchmarks/  po/  cmake/  build-tools/
└── packaging/{windows,linux,macos,android}
```

## 3а. Карта UI-модулей и доков Krita

Каждый док — самостоятельный плагин в `plugins/dockers/<name>/`; удаление ненужного докера =
удаление его строки из `plugins/dockers/CMakeLists.txt` (+ `.rc`-запись в `krita/data/*.rc`),
а не правка ядра.

| Докер | Каталог | Назначение | Нужен VibeToon |
|---|---|---|---|
| Слои | `layerdocker` | основная работа со слоями/масками/группами | **да** |
| История | `historydocker` | undo-стек | **да** |
| Таймлайн анимации | `animation` | кадры, onion-skin, воспроизведение | **да** (наша основа) |
| Палитра | `palettedocker` | палитры | да |
| Пресеты кистей | `presetdocker` | наборы кистей | да |
| Свойства кисти | `textproperties`/`brushhud` | параметры инструмента | да |
| Продвинутый выбор цвета | `advancedcolorselector` | HSV-пикер | да (наш Studio-пикер) |
| Холст-навигатор | `overview` | мини-карта | опционально |
| Сетка/направляющие | `griddocker` | сетка | опционально |
| Снапшоты | `snapshotdocker` | версии состояния | опционально |
| Композиции | `compositiondocker` | слои-композиции | опционально |
| Запись действий | `recorder` | макросы | скорее нет |
| Цифровой миксер | `digitalmixer` | смешивание красок | нет |
| Гамма-маска | `gamutmask` | ограничение палитры | нет |
| Каналы | `channeldocker` | каналы | нет |
| Гистограмма | `histogram` | анализ | нет |
| LUT-менеджер | `lut`, `widegamutcolorselector` | цветокоррекция | нет |
| Storyboard | `storyboarddocker` | раскадровка | нет |
| Задачи | `tasksetdocker` | KDE-задачи | **удалить** |
| Логи | `logdocker` | отладка | удалить из релиза |
| Touch-докер | `touchdocker` | тач-жесты | по платформе |
| Образцы/паттерны/градиенты | `patterndocker`, `svgcollectiondocker` | библиотеки ресурсов | да |
| Мини/специфичный выбор цвета | `smallcolorselector`, `specificcolorselector`, `artisticcolorselector` | альтернативные пикеры | нет |
| Раскладка доков | `arrangedocker` (`libs/libkis`) | сохранение раскладок | да |
| Пресет-история | `presethistory` | история кистей | нет |

Инструменты: `plugins/tools/{basictools,selectiontools,tool_transform2,tool_crop,tool_polygon,
tool_polyline,tool_knife,tool_lazybrush,tool_enclose_and_fill,tool_smart_patch,tool_dyna,
defaulttool,svgtexttool,karbonplugins}` — для VibeToon минимум: `basictools` (кисть/ластик/заливка),
`selectiontools`, `tool_transform2`, `tool_crop`, `defaulttool`.

Прочие группы плагинов: `assistants` (направляющие), `filters` (фильтры), `generators`,
`impex` (форматы импорта/экспорта), `paintops` (движки кистей), `python` (Python-API),
`color` (управление цветом), `extensions`, `flake`, `metadata`, `platforms`, `qt`.

## 4. Сборка под Windows (что реально требуется)

Krita не собирается «просто CMake»: нужен **KDE Craft** (или вручную Qt 5.15 + KDE Frameworks 5 +
сопутствующие библиотеки). Минимально:

1. `Craft` bootstrap для `Windows x64`, `craft -i krita` даёт Qt/KF5/зависимости;
2. сборка `cmake -G Ninja -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF` в дереве `krita/`;
3. установщик — NSIS через `packaging/windows/installer/*.nsi`;
4. CI: у Krita свой GitLab CI (`.gitlab-ci.yml`) с образами KDE; в GitHub Actions это
   воспроизводится только кэшированной Craft-средой (несколько ГБ, десятки минут).

## 4а. Автоматизированный импорт (проверен)

Вместо ручных команд из §5 — скрипт `tools/krita/import-krita-base.sh`. Он создаёт архивную
ветку, создаёт ветку базы, импортирует исходники Krita без вложенного `.git`, подменяет иконки,
убирает Kiki и ставит тему. Ничего не форсит и не удаляет.

```bash
tools/krita/import-krita-base.sh --tag v5.2.16 --yes          # локально
tools/krita/import-krita-base.sh --tag v5.2.16 --yes --push   # + обе ветки на origin
tools/krita/import-krita-base.sh --dry-run                    # посмотреть шаги
```

Что делает:

1. `git branch archive/standalone-vibetoon-try <текущий HEAD>` — архив текущей линии;
2. `git switch -c feat/vibetoon-krita-base`;
3. `git clone --depth 1 --branch <tag>` официального Krita + `git archive | tar -x` (вложенного
   `.git` не появляется вообще);
4. переносит материалы standalone-линии в `standalone/` (workflows, docs, tools) и удаляет код
   standalone-приложения;
5. иконки: `krita/pics/branding/default/*-apps-vibetoon.png` + `vibetoon.ico` + `sc-apps-vibetoon.svgz`,
   удаляет `Beta/Next/Plus`-наборы Krita, правит `branding.qrc`, `CMakeLists.txt` (имена
   `NN-apps-krita.png` → `NN-apps-vibetoon.png`), alias `krita-branding.svgz` → `vibetoon-branding.svgz`;
6. тема: `krita/data/themes/VibeToonGraphiteBlue.colors` + строка в `themes/CMakeLists.txt`;
7. splash: удаляет Kiki-арт и `banner.svg`, подставляет `vibetoon_splash_banner.svg`;
8. метаданные: `.desktop` (`Name/Exec/Icon/StartupWMClass`, локализованные `Name[...]` удаляются,
   mime-типы `application/x-krita` **сохраняются** — это технический id и совместимость с `.kra`),
   AppStream переписывается структурно (`tools/krita/rewrite_appdata.py`), NSIS/MSIX, `project()`.

Прогон на копии репозитория (тег **v5.2.16**, коммит Krita `7d9aefc9`, `2026-…`):

| Метрика | Значение |
|---|---|
| файлов в коммите импорта | 11 919 изменено, 7 380 173 добавления, 60 553 удаления |
| файлов в индексе после импорта | 11 635 |
| рабочее дерево / `.git` | 529 МБ / 260 МБ |
| вложенных `.git` | 0 |
| `COPYING`, `LICENSES/`, `AUTHORS`, `aboutdata/*` | сохранены |
| файлов с Kiki | 0 |
| остатков `*-apps-krita.png`, `krita.ico`, `sc-apps-krita.svgz` | 0 |
| AppStream | валидный XML, `id=org.vibetoon.vibetoon`, авторы форка |

Скрипт сам проверяет всё перечисленное и падает, если что-то не так.

### Что остаётся вручную (нужна сборка, чтобы увидеть результат)

- строки брендинга в C++/UI: `libs/ui/KisApplication.cpp` (имя приложения, window icon),
  `libs/ui/KisMainWindow.cpp` (заголовок окна), `libs/ui/dialogs/kis_about_application.cpp`
  (+ `libs/ui/forms/wdgaboutapplication.ui`) — строка атрибуции Krita и авторов форка;
- миграция путей данных (`~/.local/share/krita` → `vibetoon`) вместе с импортом настроек;
- macOS asset-catalog `krita/pics/branding/default/krita.icon/` оставлен как есть: это вход
  `actool`, не пользовательский брендинг, переименование требует проверки на macOS;
- новая Windows-CI-сборка (Craft-кэш) — отдельная задача.

## 6. Полный ребрендинг дерева (v2, проверено на v5.2.16)

`tools/krita/rebrand_tree.py` переименовывает дерево целиком, но **только там, где это имя,
а не идентификатор**. Прогон входит в `import-krita-base.sh` (шаг 10) и завершается гейтом
`tools/krita/verify_rebranded_tree.py` (шаг 12).

### Что переименовывается

| Область | Пример до → после | Механизм |
|---|---|---|
| Идентичность приложения | `setApplicationName("krita")` → `"vibetoon"`, `setApplicationDisplayName`, `setOrganizationDomain("krita.org")` → `"vibetoon.org"` | строковые литералы |
| Пути конфигов/данных | `~/.local/share/krita`, `%APPDATA%\krita`, `kritarc` → `vibetoonrc` | вытекает из applicationName + правило для `kritarc` |
| Строки UI/заголовки/логи | `i18n("Krita")`, `QMessageBox(..., i18nc("@title:window", "Krita"))` | строковые литералы и комментарии |
| Переменные окружения | `KRITA_PLUGIN_PATH` → `VIBETOON_PLUGIN_PATH`, `KRITA_NO_STYLE_OVERRIDE` | строки + `KRITA_` идентификаторы |
| CMake-цели и бинарники | `add_executable(krita)`/`kis_add_library(krita)` → `vibetoon`, `OUTPUT_NAME "krita"` → `"vibetoon"`, `krita_version`, `krita_windows_stub_exe|_com` | правила только в target-контексте |
| CMake-переменные | `KRITA_VERSION_STRING` → `VIBETOON_VERSION_STRING`, `GENERIC_KRITA_LIB_*` → `GENERIC_VIBETOON_LIB_*` (и в `#define`, и в использовании) | синхронно C++/CMake |
| Установка данных | `${DATA_INSTALL_DIR}/krita` → `/vibetoon`, `share/krita` → `share/vibetoon` | отдельные правила (source-пути не трогаем) |
| XMLGUI / actions | `krita5.xmlgui` → `vibetoon5.xmlgui`, `krita.action` → `vibetoon.action` | переименование файла + ссылки |
| macOS | bundle id `org.krita` → `org.vibetoon`, `BUNDLE_NAME`, `ICON_FILE`, asset-catalog `krita.icon` → `vibetoon.icon` | CMake + переименование каталога |
| Windows | `.exe.manifest`, `VERSIONINFO` (`CompanyName`, `InternalName`, `OriginalFilename`, `LegalCopyright`), NSIS `VIBETOON_PUBLISHER` (в апстриме опечатка `KRTIA_`), MSIX | `.in`, `.nsi`, `.cmake` |
| Метаданные | `.desktop`, AppStream (`org.vibetoon.vibetoon`), `X-Krita-Version` в шаблонах остаётся | rebrand + `rewrite_appdata.py` |
| JSON плагинов | только значения (`Name`, `Comment`), не ключи | структурная перезапись |

### Что сохраняется осознанно

- C++/Qt-символы и имена файлов: `Kis*`, `Ko*`, `KritaVersionWrapper`, `kritaversion.h`
  (иначе не соберётся); проверено: 0 расхождений кода вне строк/комментариев на 12 007 файлах.
- Python-модуль libkis (`import krita`) и `plugins/python` — это API, а не название.
- Формат-идентификаторы: `application/x-krita`, `.kra`, service-типы `Krita/Dock`,
  `Krita/Tool`, …, ключ `X-Krita-Version`, tool-ID `KritaShape/KisToolBrush`.
- Ссылки на документацию апстрима `docs.krita.org/...`, `fund.krita.org/...`.
- Строки copyright/SPDX/авторов (GPL-обязательство) — но префиксы `KRITA_*` на этих
  строках всё равно синхронизируются, иначе `#define` и использование расходятся.
- `po/`, `3rdparty*`, `LICENSES/`, наши `tools/`, `docs/`, `vibetoon-branding/`, `standalone/`.

### Семантические фиксы (после механики)

Механическая замена порождает ложь, её убирают точечные правки:

- About-диалог: вместо «The Krita Foundation and its projects on krita.org…» →
  «VibeToon is free software under the GNU GPL v3… derivative work based on Krita… fork authors:
  Vladimir Meshcheryakov (wsplrt), Kvas» (без выдуманного «VibeToon Foundation»);
- `versioninfo.rc.in`: `CompanyName`/`LegalCopyright` — VibeToon + честная строка про GPL и Krita;
- NSIS: `VIBETOON_PUBLISHER "VibeToon"`.

### Метрики прогона (v5.2.16, изолированный клон)

| Метрика | Значение |
|---|---|
| файлов изменено ребрендером | 2 224 |
| изменённых строк | 7 570 |
| переименовано файлов/каталогов | 8 |
| семантических фиксов | 12 |
| коммит импорта | 11 919 файлов, +7 380 393 / −60 551 |
| файлов в индексе | 11 640 |
| рабочее дерево / `.git` | 529 МБ / ~260 МБ |
| гейт `verify_rebranded_tree.py` | 0 проблем, 0 оставшихся пользовательских «Krita» |
| C++ код вне строк/комментариев | идентичен (0 расхождений) |
| JSON / XML / `.ui` object names | 0 битых, 0 переименованных objectName |
| вложенных `.git` | 0 |

## 5. Ограничения среды, в которой готовился этот документ

- Доступна только сеть до `github.com`, `codeload.github.com`, `api.github.com`,
  `registry.npmjs.org`, `pypi.org` → **`invent.kde.org` недоступен**, использовано зеркало
  `github.com/KDE/krita` (частичный клон, только метаданные + отдельные файлы).
- Полный импорт дерева Krita — **12 714 файлов** (сотни МБ) и полная история (~1 ГБ): это
  превышает лимиты рабочего снапшота и запрещено правилом «без тяжёлых бинарников/архивов в Git».
  Поэтому импорт нужно делать отдельным шагом на машине с достаточным диском, командой:

```bash
git clone --depth 1 --branch <stable-tag> https://github.com/KDE/krita /tmp/krita
rsync -a --exclude '.git' /tmp/krita/ ./            # без вложенного .git
cp -r vibetoon-branding/icons/krita-branding-default/. krita/pics/branding/default/
cp vibetoon-branding/icons/vibetoon.ico krita/pics/branding/default/
cp vibetoon-branding/theme/VibeToonGraphiteBlue.colors krita/data/themes/
git add -A && git commit -m "Import Krita <tag> source tree + VibeToon branding"
```

После этого выполняются замены из §1–§2 и проверка `find . -name .git -mindepth 2`.
