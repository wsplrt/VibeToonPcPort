# Сборка VibeToon из архива: пошагово (Windows)

Этот файл — краткий «путь с нуля» для архива `VibeToon-build-kit-*.zip` (снимок ветки
`arena/aa9e41ff-vibetoonpcport`, HEAD `ad491d6`). Архив уже содержит **всё, что относится к
ребрендингу**: `tools/krita/rebrand_tree.py` (замена Krita→VibeToon), `tools/krita/verify_rebranded_tree.py`
(гейт), `tools/krita/import-krita-base.sh` (импорт Krita v5.2.16 + ребрендинг + коммит),
`tools/krita/build-windows.ps1` (сборка) и `vibetoon-branding/`.

Ничего вручную переименовывать не нужно: ребрендинг делает скрипт, детерминированно и с проверкой.

## 0. Что нужно

| Компонент | Требование |
|---|---|
| ОС | Windows 10/11 x64 |
| Git for Windows | даёт `git` + Git Bash (MSYS2) — импорт запускается из него |
| Python 3.10+ | `python` в PATH (нужен `rebrand_tree.py` / verifier) |
| Visual Studio 2022 | «Desktop development with C++» + Windows 10/11 SDK |
| Диск | ~10–12 ГБ (Craft + Qt 5.15 + KF5 + дерево сборки) |
| Время | импорт+ребрендинг 3–8 мин; первая сборка 1.5–3 ч, повторная 25–50 мин |

## 1. Развернуть архив и подготовить git

```bash
# Git Bash, каталог без пробелов и лучше у корня: C:/v/
cd /c/v && unzip VibeToon-build-kit-*.zip      # появится VibeToonPcPort/
cd VibeToonPcPort
git init -q && git add -A && git commit -qm "vibetoon build kit"
```

`git` нужен потому, что импортёр делает коммиты и ветки. Пуш не обязателен.

> Если у вас есть доступ к репозиторию, проще клонировать — история и `origin` уже на месте:
> `git clone https://github.com/wsplrt/VibeToonPcPort && cd VibeToonPcPort && git switch arena/aa9e41ff-vibetoonpcport`

## 2. Проверить план импорта (ничего не меняет)

```bash
bash tools/krita/import-krita-base.sh --tag v5.2.16 --yes --dry-run
```

Печатает 13 шагов, каталоги и ветки; рабочее дерево остаётся чистым.

## 3. Импорт Krita v5.2.16 + ребрендинг (реальный прогон)

Импортёр — POSIX-скрипт, ему нужен **Git Bash** (MSYS2), а не WSL. На Windows проще всего
запустить batch-обёртку: она не подчиняется PowerShell ExecutionPolicy, сама находит `bash.exe`
(Git for Windows, user-scope, scoop, portable — в том числе через расположение `git.exe`) и
отсекает WSL-заглушку из `System32`:

```powershell
tools\krita\import-krita-base.cmd --tag v5.2.16             # реальный прогон
tools\krita\import-krita-base.cmd --tag v5.2.16 --dry-run   # только план
```

То же самое через обёртку на PowerShell (обратите внимание на `-ExecutionPolicy Bypass`):

```powershell
pwsh -ExecutionPolicy Bypass -File tools\krita\import-krita-base.ps1 -Tag v5.2.16
```

Либо напрямую из Git Bash:

```bash
bash tools/krita/import-krita-base.sh --tag v5.2.16 --yes
```

### Если PowerShell блокирует скрипты

Файлы из скачанного zip наследуют Mark-of-the-Web, и при политике `AllSigned`/`RemoteSigned`
любой неподписанный `.ps1` падает с `SecurityError: ... не содержит цифровой подписи`.
Два выхода:

```powershell
# 1) разблокировать дерево один раз
Get-ChildItem -Recurse | Unblock-File
# 2) или запускать с обходом политики для процесса
powershell -ExecutionPolicy Bypass -File tools\krita\build-windows.ps1
```

`tools\krita\import-krita-base.cmd` политике не подчиняется вообще — поэтому он и лежит рядом.

Что произойдёт:

1. создаст ветку-архив текущей линии и ветку `feat/vibetoon-krita-base`;
2. склонирует `KDE/krita` на тег **v5.2.16** во временный каталог (без вложенного `.git`);
3. перенесёт дерево, применит ребрендинг (`rebrand_tree.py`), прогонит гейт
   `verify_rebranded_tree.py` — при любой проблеме прогон **падает до коммита**;
4. положит `tools/krita/build-windows.ps1`, workflow-шаблон и документацию;
5. закоммитит результат (≈11 900 файлов) в `feat/vibetoon-krita-base`.

Ожидаемый хвост лога:

```text
rebrand: 2224 files, 7570 changed lines, 8 file renames, 12 semantic fixups
verify: 0 problem(s), 0 leftover display string(s)
```

Добавьте `--push`, только если нужен пуш веток в ваш `origin`.

## 3a. Длинные пути (важно для сборки)

Дерево Krita глубокое, а MSVC/CMake исторически упираются в 260 символов. Включите длинные пути
до сборки (нужны права администратора) и скажите git то же самое:

```powershell
Set-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Control\FileSystem' -Name LongPathsEnabled -Value 1
git config --system core.longpaths true   # если прав нет: git config --global core.longpaths true
```

Плюс держите репозиторий близко к корню диска (`D:\v\VibeToonPcPort`) — у вас сейчас
`D:\doawnloadsi\VibeToon-build-kit-...\VibeToonPcPort`, это 55 символов форы, которых потом
не хватает на `krita/plugins/...`.

## 4. Собрать под Windows

```powershell
# из корня репозитория (ветка feat/vibetoon-krita-base уже активна)
powershell -ExecutionPolicy Bypass -File tools\krita\build-windows.ps1 -DryRun   # план
powershell -ExecutionPolicy Bypass -File tools\krita\build-windows.ps1           # сборка
```

Скрипт: Craft bootstrap (`C:\CraftRoot`) → CMake+Ninja configure → build → `vibetoon.exe --version`
→ `cmake --install` в `stage-windows` + `windeployqt` → повторный smoke с урезанным PATH →
`VibeToon-windows-x64.zip` + SHA256.

Полезные ключи: `-SkipDeps` (Craft уже развёрнут), `-SmokeSeconds 20` (проверить, что GUI стартует),
`-QtDir`/`-KF5Dir` (свои Qt/KF5 вместо Craft), `-SourceDir`, если дерево лежит в другом каталоге.

Скрипт работает и в Windows PowerShell 5.1, и в PowerShell 7+. Если запустить его до импорта,
он не падает с ошибкой CMake, а печатает подсказку и выходит с кодом 2: `krita/CMakeLists.txt`
ещё не существует (это нормально для чистого архива — дерево появляется на шаге 3).

Сообщения во всех `.ps1` специально **ASCII**: Windows PowerShell 5.1 читает файл без BOM как
ANSI, и русский текст в скрипте превращается в синтаксическую ошибку на кодовой странице 1251.

## 5. Что внутри уже отребренжено (и что осталось техническим id)

Заменено: имя приложения и отображаемое имя, `setOrganizationDomain("vibetoon.org")`, пути
конфигурации (`vibetoonrc`), пользовательские строки в UI и C++, `KRITA_*` → `VIBETOON_*`
(синхронно в C++ и CMake), цели и бинарники (`vibetoon`, `vibetoon_version`, …), каталоги установки,
`vibetoon5.xmlgui`, `vibetoon.action`/`vibetoonmenu.action`, macOS bundle id `org.vibetoon`,
Windows manifest/VERSIONINFO/NSIS/MSIX, иконки и имя продукта.

Сознательно оставлено: классы `Kis*`/`Ko*`, `libkis` (`import krita`), формат `application/x-krita`,
`.kra`, `X-Krita-Version`, сервис-типы `Krita/Dock|Tool|Filter`, id инструментов
`KritaShape/KisToolBrush`, ссылки `docs.krita.org/*`, строки копирайта/SPDX.

## 6. Мелочи, которые уже учтены под Windows

- `rebrand_tree.py` сохраняет исходные переводы строк: файлы с LF остаются с LF, файлы с CRLF —
  с CRLF (иначе Python на Windows превратил бы все 2224 переписанных файла в CRLF).
- `import-krita-base.ps1` проверяет, что каталог — git-репозиторий, и что в PATH есть Python 3.
- `build-windows.ps1` заново определяет корень репозитория от своего расположения, поэтому
  работает и из `powershell -File`, и из pwsh, и при вызове по относительному пути.

## 7. Честные ограничения

- Реальная компиляция MSVC, `windeployqt` и запуск GUI на Windows в песочнице не проверялись —
  проверен сам импорт/ребрендинг и корректность дерева (0 проблем гейта, 0 расхождений по
  C++-идентификаторам на 12 007 файлах, валидные JSON/XML/.ui).
- Windows Ink/планшеты, реальные GPU (ANGLE/OpenGL), multi-monitor DPI — не проверяются автоматически.
- Первый прогон Craft — «холодный»: закладывайте 1.5–3 ч и читайте лог.
