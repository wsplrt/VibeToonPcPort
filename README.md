# VibeToon

**2D Animation & Raster Studio** — лёгкий десктопный редактор для цифровой живописи
и покадровой анимации. C++20, OpenGL 3.3, Dear ImGui, ядро слоёв по мотивам
Chimera (MIT).

<p align="center">
  <img src="vibetoon-branding/icons/vibetoon_icon_256.png" width="140" alt="VibeToon">
</p>

## Что уже есть

- **Слои**: добавление, дублирование, удаление, перестановка, видимость,
  непрозрачность 0–100 %, 27 режимов наложения Photoshop-класса
  (Multiply, Screen, Overlay, Soft Light, Color Dodge/Burn, Hue/Saturation/Color/
  Luminosity и остальные) — математика взята из ядра Chimera.
- **Маски слоя**: «вся видима» и «скрыть всё», включение/выключение, рисование
  кистью прямо в маску, применение при композитинге.
- **OpenGL-холст**: кадр рендерится в FBO, шахматка прозрачности, плавный зум
  колесом к курсору, панорамирование, сетка и рамка кадра.
- **Инструменты**: кисть (размер, жёсткость, непрозрачность), ластик, пипетка,
  заливка с допуском, перемещение/зум.
- **Таймлайн**: кадры, переключение активного кадра, `+ Кадр`, `Дублировать`,
  `Удалить`, `Play/Stop` с FPS и **Onion Skin (калька)** предыдущего/следующего
  кадра с настраиваемой плотностью.
- **Студийный интерфейс**: док-панели Dear ImGui (инструменты слева, холст в
  центре, слои/свойства справа, таймлайн снизу), графитово-синяя тема
  VibeToon, диалог «О программе VibeToon» с иконкой.

## Структура проекта

```
CMakeLists.txt              сборка: C++20 + OpenGL + ImGui + GLFW (FetchContent)
cmake/vibetoon.rc.in        Windows-ресурсы: иконка, ProductName, FileDescription
src/
  main.cpp                  точка входа (WinMain на Windows)
  app/Application.*         окно GLFW, контекст OpenGL 3.3, цикл рендера, иконка окна
  gfx/GLCore.*              минимальный загрузчик OpenGL 3.3 (без системных GL-заголовков)
  gfx/CanvasRenderer.*      FBO-холст, шейдеры, шахматка, зум/пан
  gfx/Texture.*             текстуры RGBA8 и декодирование PNG (stb)
  model/Document.*          кадры, слои, маски, композитинг (через Chimera blend)
  model/Painter.*           кисть, ластик, заливка, пипетка
  model/Project.*           настройки и пути: %APPDATA%/VibeToon, ~/.config/VibeToon
  ui/VibeToonTheme.*        графитово-синяя палитра → стиль ImGui
  ui/StudioUI.*             меню, инструменты, холст, слои, свойства, таймлайн, «О программе»
third_party/chimera/        MIT-ядро Chimera: режимы наложения (blend.h/blend.cpp)
third_party/stb/            stb_image (PNG для иконки)
tests/engine_tests.cpp      автотесты ядра: наложение, слои, маски, таймлайн, кисти
vibetoon-branding/          иконка-источник, .ico 16–256, PNG 16–1024, сплэш, токены темы
resources/                  иконки, которые копируются рядом с exe
scripts/build-windows.ps1   локальная сборка + упаковка VibeToon-windows-x64.zip
scripts/make-branding-assets.py  перегенерация иконок и токенов темы из source-icon.png
```

## Сборка под Windows

Нужен только **CMake ≥ 3.21** и **Visual Studio 2022** (Desktop development with C++).
Ни Qt, ни KDE, ни Python, ни Gradle не требуются.

```powershell
git clone <этот-репозиторий> VibeToon
cd VibeToon
powershell -ExecutionPolicy Bypass -File scripts\build-windows.ps1
```

Скрипт соберёт `build\...\VibeToon.exe`, прогонит тесты ядра и положит рядом
портативный `VibeToon-windows-x64.zip` (exe + ресурсы + лицензии).

Вручную:

```powershell
cmake -S . -B build -A x64
cmake --build build --config Release --parallel
.\build\Release\VibeToon.exe
```

CI: `.github/workflows/build-windows.yml` собирает архив на `windows-latest`
и публикует его как artifact `VibeToon-windows-x64`.

## Сборка под Linux

```bash
sudo apt install build-essential cmake libgl1-mesa-dev libx11-dev \
                 libxrandr-dev libxinerama-dev libxcursor-dev libxi-dev
cmake -S . -B build -DCMAKE_BUILD_TYPE=Release
cmake --build build -j
./build/VibeToon
```

Проверка без GPU (только сборка, GLFW в режиме null-платформы):

```bash
cmake -S . -B build -DVIBETOON_GLFW_NULL_PLATFORM=ON
cmake --build build -j && ./build/vibetoon_tests
```

## Горячие клавиши

| Клавиша | Действие |
|---|---|
| `B` / `E` / `G` / `I` / `H` | кисть / ластик / заливка / пипетка / перемещение |
| `Alt` + ЛКМ, ПКМ | взять цвет с холста |
| СКМ, `Пробел` | панорама |
| Колесо | зум к курсору |
| `0` / `1` | вписать холст / масштаб 100 % |
| `N` | новый кадр |
| `←` / `→` | предыдущий / следующий кадр |
| `Пробел` | воспроизведение |

Настройки хранятся в `%APPDATA%\VibeToon\settings.ini` (Linux: `~/.config/VibeToon`).

## Лицензия и авторы

**VibeToon Joint License 1.0** — см. `LICENSE`. Уведомления сторонних
библиотек (все MIT / zlib / общественное достояние) — `THIRD_PARTY_NOTICES.md`.
GPL-компонентов в проекте нет.

Авторы и правообладатели:

- **Владимир Мещеряков (wsplrt)**
- **Квас (Kvas)**

Брендинг: иконка и токены темы — в `vibetoon-branding/`.
