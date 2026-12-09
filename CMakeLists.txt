cmake_minimum_required(VERSION 3.21)
project(VibeToon VERSION 1.0.0 LANGUAGES C CXX)

# VibeToon — 2D Animation & Raster Studio.
# C++20 + OpenGL 3.3 + Dear ImGui + ядро слоёв по мотивам Chimera (MIT).
# Лицензия проекта: VibeToon Joint License 1.0 (см. LICENSE).

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

# Портативность: статический CRT, чтобы архив не требовал Visual C++ Redistributable.
if(MSVC)
    set(CMAKE_MSVC_RUNTIME_LIBRARY "MultiThreaded$<$<CONFIG:Debug>:Debug>" CACHE STRING "" FORCE)
endif()

if(NOT CMAKE_BUILD_TYPE AND NOT CMAKE_CONFIGURATION_TYPES)
    set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
endif()

option(VIBETOON_BUILD_TESTS "Собрать автотесты ядра (без OpenGL)" ON)
option(VIBETOON_GLFW_NULL_PLATFORM "Собирать GLFW без X11/Wayland (проверка сборки без GPU)" OFF)
# Dear ImGui берём из ветки docking (док-панели студии), пришпиленной к коммиту.
set(VIBETOON_IMGUI_REF "c1e71618a602b32b56e00cd2924775acd0f4f512" CACHE STRING "Коммит Dear ImGui (docking)")
set(VIBETOON_GLFW_TAG "3.4" CACHE STRING "Тег GLFW")

include(FetchContent)

# ---------------------------------------------------------------- Dear ImGui
set(IMGUI_SOURCES "")
FetchContent_Declare(
    imgui
    URL https://github.com/ocornut/imgui/archive/${VIBETOON_IMGUI_REF}.tar.gz
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)
FetchContent_MakeAvailable(imgui)

add_library(vibetoon_imgui STATIC
    ${imgui_SOURCE_DIR}/imgui.cpp
    ${imgui_SOURCE_DIR}/imgui_draw.cpp
    ${imgui_SOURCE_DIR}/imgui_tables.cpp
    ${imgui_SOURCE_DIR}/imgui_widgets.cpp
    ${imgui_SOURCE_DIR}/imgui_demo.cpp
    ${imgui_SOURCE_DIR}/backends/imgui_impl_glfw.cpp
    ${imgui_SOURCE_DIR}/backends/imgui_impl_opengl3.cpp
)
target_include_directories(vibetoon_imgui PUBLIC ${imgui_SOURCE_DIR} ${imgui_SOURCE_DIR}/backends)

# ---------------------------------------------------------------------- GLFW
set(GLFW_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(GLFW_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(GLFW_BUILD_DOCS OFF CACHE BOOL "" FORCE)
set(GLFW_INSTALL OFF CACHE BOOL "" FORCE)
if(VIBETOON_GLFW_NULL_PLATFORM)
    set(GLFW_BUILD_X11 OFF CACHE BOOL "" FORCE)
    set(GLFW_BUILD_WAYLAND OFF CACHE BOOL "" FORCE)
    set(GLFW_BUILD_NULL ON CACHE BOOL "" FORCE)
endif()
FetchContent_Declare(
    glfw
    URL https://github.com/glfw/glfw/archive/refs/tags/${VIBETOON_GLFW_TAG}.tar.gz
    DOWNLOAD_EXTRACT_TIMESTAMP TRUE
)
FetchContent_MakeAvailable(glfw)
set_target_properties(vibetoon_imgui PROPERTIES AUTOMOC OFF)
target_link_libraries(vibetoon_imgui PUBLIC glfw)
target_compile_definitions(vibetoon_imgui PUBLIC GLFW_INCLUDE_NONE)

# ------------------------------------------------------------ ядро (без GPU)
add_library(vibetoon_core STATIC
    src/model/Document.cpp
    src/model/Painter.cpp
    src/model/Project.cpp
    third_party/chimera/blend.cpp
)
target_include_directories(vibetoon_core
    PUBLIC ${CMAKE_CURRENT_SOURCE_DIR}/src
           ${CMAKE_CURRENT_SOURCE_DIR}/third_party
)
target_compile_features(vibetoon_core PUBLIC cxx_std_20)
target_compile_definitions(vibetoon_core PUBLIC VIBETOON_ASSETS_DIR="resources")

# ------------------------------------------------------------------ приложение
add_executable(VibeToon
    src/main.cpp
    src/app/Application.cpp
    src/gfx/GLCore.cpp
    src/gfx/CanvasRenderer.cpp
    src/gfx/Texture.cpp
    src/ui/VibeToonTheme.cpp
    src/ui/StudioUI.cpp
)
target_link_libraries(VibeToon PRIVATE vibetoon_core vibetoon_imgui glfw)

if(WIN32)
    target_sources(VibeToon PRIVATE ${CMAKE_CURRENT_BINARY_DIR}/vibetoon.rc)
    set_target_properties(VibeToon PROPERTIES WIN32_EXECUTABLE TRUE OUTPUT_NAME "VibeToon")
    configure_file(${CMAKE_CURRENT_SOURCE_DIR}/cmake/vibetoon.rc.in
                   ${CMAKE_CURRENT_BINARY_DIR}/vibetoon.rc @ONLY)
else()
    target_link_libraries(VibeToon PRIVATE ${CMAKE_DL_LIBS})
endif()

target_compile_definitions(VibeToon PRIVATE
    VIBETOON_VERSION="${PROJECT_VERSION}"
)
if(MSVC)
    target_compile_options(VibeToon PRIVATE /utf-8 /W3)
    target_compile_options(vibetoon_core PRIVATE /utf-8 /W3)
endif()

# Ресурсы (иконка для UI и окна) кладём рядом с бинарником.
add_custom_command(TARGET VibeToon POST_BUILD
    COMMAND ${CMAKE_COMMAND} -E copy_directory
            ${CMAKE_CURRENT_SOURCE_DIR}/resources
            $<TARGET_FILE_DIR:VibeToon>/resources
)

# --------------------------------------------------------------------- тесты
if(VIBETOON_BUILD_TESTS)
    enable_testing()
    add_executable(vibetoon_tests tests/engine_tests.cpp)
    target_link_libraries(vibetoon_tests PRIVATE vibetoon_core)
    add_test(NAME engine_tests COMMAND vibetoon_tests)
endif()
