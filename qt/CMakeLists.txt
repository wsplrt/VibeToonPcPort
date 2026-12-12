cmake_minimum_required(VERSION 3.22)
project(vibetoon_qt LANGUAGES CXX)

# ВАЖНО (лицензия, см. docs/qt/license-and-qt.md):
# Qt используется ТОЛЬКО в динамической компоновке и только модулями под LGPLv3
# (Core, Gui, Widgets). Статическая сборка Qt или модули под GPLv3 в этом
# приложении недопустимы. Готовый билд кладёт рядом Qt6*.dll и плагины Qt,
# чтобы пользователь мог заменить библиотеку (требование LGPLv3 §4).

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)

find_package(Qt6 6.5 REQUIRED COMPONENTS Core Gui Widgets)

add_executable(vibetoon-qt WIN32
    src/main.cpp
    src/MainWindow.cpp
    src/MainWindow.h
    src/CanvasHostWidget.cpp
    src/CanvasHostWidget.h
    src/WindowSessionFilter.cpp
    src/WindowSessionFilter.h
    src/CommandBus.cpp
    src/CommandBus.h
    src/ShortcutMap.cpp
    src/ShortcutMap.h
)

target_link_libraries(vibetoon-qt PRIVATE Qt6::Core Qt6::Gui Qt6::Widgets)

# Тесты каркаса: реестр горячих клавиш проверяется без GPU и без GUI, только QtCore.
# Так C++-часть не остаётся «написанной, но никогда не собранной».
enable_testing()
add_executable(vibetoon-qt-tests tests/shortcut_map_test.cpp src/ShortcutMap.cpp src/ShortcutMap.h)
target_include_directories(vibetoon-qt-tests PRIVATE src)
target_link_libraries(vibetoon-qt-tests PRIVATE Qt6::Core)
if(MSVC)
    target_compile_options(vibetoon-qt-tests PRIVATE /W4 /permissive- /utf-8)
else()
    target_compile_options(vibetoon-qt-tests PRIVATE -Wall -Wextra)
endif()
add_test(NAME ShortcutMap COMMAND vibetoon-qt-tests)

if(MSVC)
    target_compile_options(vibetoon-qt PRIVATE /W4 /permissive- /utf-8)
else()
    target_compile_options(vibetoon-qt PRIVATE -Wall -Wextra)
endif()

# Только Windows: рендер-путь — Direct3D 11 / DXGI поверх дочернего HWND.
if(WIN32)
    target_link_libraries(vibetoon-qt PRIVATE d3d11 dxgi user32)
    target_compile_definitions(vibetoon-qt PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN _WIN32_WINNT=0x0A00)
endif()

# Установка рядом с Qt-зависимостями (windowsdeployqt делает это в CI/релизе).
include(GNUInstallDirs)
install(TARGETS vibetoon-qt RUNTIME DESTINATION ${CMAKE_INSTALL_BINDIR})
