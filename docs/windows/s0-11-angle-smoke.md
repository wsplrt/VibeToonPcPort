# S0-11: ANGLE smoke build

- **Дата проверки:** 2026-12-03 UTC.
- **Статус: S0-11 пройден (ветка A); исправленный Windows CI зелёный. Физический GPU, ES-контекст и рендеринг не проверялись.**
- **Среда фактической проверки:** Linux x86_64 (`uname -a`: `Linux e2b.local 6.1.158+ #1 SMP PREEMPT_DYNAMIC Mon May 11 18:48:24 UTC 2026 x86_64 GNU/Linux`). Нет `cmake`, `cl.exe`, `powershell.exe`, `pwsh`, `cmd.exe` или Wine в PATH.
- **vcpkg baseline:** `aa51188912cc6622d21fef9663697914f94e2855` — полный `git clone --no-checkout`, затем checkout выполнены в `/tmp/vibetoon-s0-11-vcpkg`; `git rev-parse HEAD` вернул точный baseline. Этот временный каталог не является артефактом репозитория и может не сохраниться.
- **ANGLE порт на baseline:** `chromium_7258`, port-version 3; commit `d9fc4a372074b1079c193c422fc4a180e79b6636` подтверждён по `ports/angle/portfile.cmake`. Сам ANGLE не загружался и не собирался.
- **MSVC / Windows SDK / Windows:** недоступны, версии не определены.
- **Аудит приложения:** `b07a62319bf688791ad73b8270be0b7b44d4c88f`; HEAD исходной ветки на момент проверки — `e867fff6bcaee70bb2a4154490edb2aa1a6537d2`. Выбор владельца A/B/C не сделан.

## GitHub Actions — 2026-12-03

### Результат повторной проверки — ветка A

[Запуск 47085889448](https://github.com/gladok1123/VibeToonPcPort/actions/runs/47085889448): ANGLE установлен из заданного baseline за 15 минут, DLL найдены, CMake configure и Release build прошли. Фактический вывод программы и код возврата:

```text
OK: EGL 1.5
Vendor: Google Inc. (Microsoft)
Version: 1.5 (ANGLE 2.1.7258 git hash: d9fc4a372074)
EXIT angle_smoke.exe = 0
```

Установлено выполнение критерия `OK: EGL 1.5` и `Vendor: Google Inc.` (с суффиксом `(Microsoft)`). Сам workflow завершился `failure` **после запуска** из-за слишком строгого регулярного выражения, требовавшего точное совпадение vendor без суффикса. Проверка workflow исправлена; [повторный запуск 47089102796](https://github.com/gladok1123/VibeToonPcPort/actions/runs/47089102796) прошёл успешно с тем же выводом EGL и кодом 0. Это не означает проверки backend D3D11, аппаратного GPU, ES-контекста или кадра Renderer. Физическая GPU-проверка остаётся обязательной; S1 ещё не начат, вопрос выбора A/B/C для исходного коммита отдельно открыт.

### Предыдущие попытки

[Запуск полного smoke-теста](https://github.com/gladok1123/VibeToonPcPort/actions/runs/47083210455) на `windows-2022` завершился **ошибкой** за 14 минут 36 секунд, не по таймауту. Подтверждены baseline `aa51188912cc6622d21fef9663697914f94e2855`, ANGLE `chromium_7258#3`, commit `d9fc4a372074b1079c193c422fc4a180e79b6636`, успешный `vcpkg install angle:x64-windows` (11 минут), наличие обеих DLL и успешный CMake configure с `find_package`.

CMake build не прошёл: `main.cpp(1,10): error C1083: Cannot open include file: 'EGL/egl.h': No such file or directory`. `angle_smoke.exe` не создан и не запускался; загрузка DLL и EGL не проверялись. Добавлено явное определение каталога заголовков Khronos registry; исправление подтвердил запуск 47085889448. MSVC `19.44.35230`, SDK `10.0.26100.0`, CMake `3.31.6`, JDK `17.0.21.1`.

 Workflow — `.github/workflows/s0-11-angle-smoke.yml`; полный вывод и диагностические логи сохраняются в артефакт `s0-11-result`, если workflow дойдёт до этапа загрузки.

Предыдущие попытки завершились до vcpkg из-за ошибки кавычек при запуске `VsDevCmd` в самом workflow (например, [47083097930](https://github.com/gladok1123/VibeToonPcPort/actions/runs/47083097930)); это не ошибка ANGLE. На этом runner обнаружены Windows `10.0.20348`, CMake `3.31.6` и Visual Studio 2022 Enterprise. В том запуске Java по умолчанию была 8; последующая версия workflow явно выбирает `JAVA_HOME_17_X64`.

Пользователь разрешил условное исключение для S1, если сборка ANGLE и DLL подтверждены, но `eglGetDisplay` не работает в CI; до подтверждения этих условий исключение не применяется. Отсутствие EGL на CI само по себе не доказывает отсутствие GPU или причину сбоя, а физическая GPU-проверка остаётся незавершённой и должна быть выполнена до S4. Начало S1 требует отдельного задания владельца.

## Предыдущая локальная проверка

| Критерий | Статус и данные |
|---|---|
| vcpkg checkout | Выполнен на Linux, точный hash подтверждён; Windows-каталог `C:\vcpkg` не создан. |
| bootstrap и `install angle:x64-windows` | Не выполнены: нет Windows/MSVC/SDK; лога сборки нет. |
| `libEGL.dll` и `libGLESv2.dll` | Не проверены: установка не выполнена. |
| `find_package(unofficial-angle)` и сборка CMake | Не выполнены: нет CMake и Windows toolchain. |
| `angle_smoke.exe` и EGL 1.5+ / vendor | Не выполнены; вывода программы нет. |

Диагностика среды: `uname -a` вернул строку выше; `command -v cmake cl.exe powershell.exe pwsh wine cmd.exe` не нашёл инструменты; `cmake --version` вернул `/bin/bash: cmake: command not found`. Это не лог попытки Windows-сборки и не свидетельствует о дефекте ANGLE.

## Повторение на Windows

Нужна Windows 10/11 x64, Visual Studio 2022 с C++ workload, Windows SDK и CMake >= 3.22.1; JDK 17 x64 — условие заданной среды. Использовать PowerShell из корня этого репозитория, а `cl` — из Developer PowerShell for VS 2022. При необходимости выбрать незанятый путь вместо `C:\vcpkg`, не меняя baseline. Собрать и сохранить полный вывод каждого шага в лог вне Git; не скрывать коды ошибок.

```powershell
git clone https://github.com/microsoft/vcpkg.git C:\vcpkg
git -C C:\vcpkg checkout --detach aa51188912cc6622d21fef9663697914f94e2855
git -C C:\vcpkg rev-parse HEAD
C:\vcpkg\bootstrap-vcpkg.bat
C:\vcpkg\vcpkg.exe install angle:x64-windows
Test-Path C:\vcpkg\installed\x64-windows\bin\libEGL.dll
Test-Path C:\vcpkg\installed\x64-windows\bin\libGLESv2.dll
cmake -S angle-smoke -B angle-smoke\out -G "Visual Studio 17 2022" -A x64 `
  -DCMAKE_TOOLCHAIN_FILE="C:/vcpkg/scripts/buildsystems/vcpkg.cmake" `
  -DVCPKG_TARGET_TRIPLET=x64-windows
cmake --build angle-smoke\out --config Release
Copy-Item C:\vcpkg\installed\x64-windows\bin\libEGL.dll angle-smoke\out\Release\
Copy-Item C:\vcpkg\installed\x64-windows\bin\libGLESv2.dll angle-smoke\out\Release\
.\angle-smoke\out\Release\angle_smoke.exe
```

Выполнять последовательно, останавливаясь при ненулевом коде каждого внешнего процесса (`$LASTEXITCODE`) и при `False` от `Test-Path`. Зафиксировать Windows, MSVC (`cl`), SDK, CMake, версии JDK, полный лог и результат. Наличие двух DLL не доказывает отсутствие других runtime-зависимостей; при ошибке загрузки использовать `dumpbin /dependents` и проверить зависимости. Если EGL не инициализируется, сохранить код `eglGetError` и диагностировать runtime и D3D11, не объявляя это ошибкой сборки.

**Критерий gate:** указанная Windows-сборка и CMake link успешны; обе DLL найдены; программа запускается и выводит EGL 1.5 или выше и vendor `Google Inc.` либо `ANGLE`. Простая EGL-инициализация не подтверждает создание ES-контекста, D3D11 backend или отображение редактора. При другом vendor не объявлять успех без расследования фактически загруженного EGL.

**План Б:** если именно сборка ANGLE на Windows не проходит после диагностики, предложить владельцу сборку upstream на том же commit (`+8–16 ч`, отдельно и только с разрешения); это не автоматическое решение runtime-проблемы. До успешной проверки или явно одобренного владельцем исключения S1 не начинать.
