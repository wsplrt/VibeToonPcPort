cmake_minimum_required(VERSION 3.22.1)
project(vibetoon_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Windows-сборка: холст рисует Direct3D 11-рендерер, EGL/ANGLE не используются.
# Android-ветка ниже не меняется.
if(WIN32)
    # FindJNI can interpret raw Windows backslashes in JAVA_HOME as escapes.
    if(DEFINED JAVA_HOME AND NOT "${JAVA_HOME}" STREQUAL "")
        file(TO_CMAKE_PATH "${JAVA_HOME}" JAVA_HOME)
        set(JAVA_HOME "${JAVA_HOME}" CACHE PATH "Java development kit root" FORCE)
    endif()
    if(DEFINED ENV{JAVA_HOME} AND NOT "$ENV{JAVA_HOME}" STREQUAL "")
        file(TO_CMAKE_PATH "$ENV{JAVA_HOME}" _java_home_env)
        set(ENV{JAVA_HOME} "${_java_home_env}")
    endif()
    find_package(JNI REQUIRED)
    # Канва рисуется встроенным Direct3D 11 / DXGI-конвейером: никаких EGL/ANGLE и
    # промежуточных OpenGL-контекстов. d3dcompiler компилирует HLSL на старте.
    add_library(vibetoon_native SHARED
        desktop/ConsoleEncoding.cpp desktop/DesktopBridge.cpp desktop/DesktopRenderHost.cpp desktop/WinPointer.cpp
        desktop/FileDialogPolicy.cpp desktop/FileDialogWin32.cpp
        jni/RenderBridge.cpp jni/FileDialogBridge.cpp
        render/SmudgePolicy.cpp render/StrokeHistoryPolicy.cpp
        render/core/ComposeCore.cpp render/core/PendingUploads.cpp render/d3d11/VibeToonRendererD3D11.cpp)
    target_include_directories(vibetoon_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR} ${JNI_INCLUDE_DIRS})
    target_link_libraries(vibetoon_native PRIVATE
        d3d11 dxgi d3dcompiler ${JAVA_AWT_LIBRARY} comctl32 user32 ole32 shell32)
    target_compile_definitions(vibetoon_native PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN _WIN32_WINNT=0x0602)
    # Русские строки в исходниках должны попадать в лог как настоящий UTF-8, а не как
    # «╨╕╨╖»: без /utf-8 MSVC читает файл в системной кодовой странице и портит литералы.
    if(MSVC)
        target_compile_options(vibetoon_native PRIVATE /utf-8)
    endif()
    enable_testing()
    # Портативное ядро композиции собирается и проверяется без GPU.
    add_executable(ComposeCoreTest ../../test/cpp/ComposeCoreTest.cpp render/core/ComposeCore.cpp
        render/core/PendingUploads.cpp)
    target_include_directories(ComposeCoreTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(ComposeCoreTest PRIVATE /UNDEBUG)
    add_test(NAME ComposeCore COMMAND ComposeCoreTest)
    # D3D11 smoke: устройство (WARP на CI), текстуры слоёв, мазок, композиция, калька, readback.
    # Хост включён в smoke, чтобы смоук, отложенный Undo-патч и кэш слоя проверялись на
    # реальном production-пути, а не на «голом» рендерере.
    add_executable(D3D11RendererSmoke ../../test/cpp/D3D11RendererSmoke.cpp
        desktop/ConsoleEncoding.cpp desktop/DesktopRenderHost.cpp render/SmudgePolicy.cpp render/StrokeHistoryPolicy.cpp
        render/core/ComposeCore.cpp render/d3d11/VibeToonRendererD3D11.cpp)
    target_include_directories(D3D11RendererSmoke PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_link_libraries(D3D11RendererSmoke PRIVATE d3d11 dxgi d3dcompiler comctl32 user32)
    target_compile_definitions(D3D11RendererSmoke PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
    add_test(NAME D3D11RendererSmoke COMMAND D3D11RendererSmoke)
    # Смоук: перенос пигмента без единого чтения слоя (портируемая политика, без GPU).
    add_executable(SmudgePolicyTest ../../test/cpp/SmudgePolicyTest.cpp render/SmudgePolicy.cpp
        render/core/ComposeCore.cpp)
    target_include_directories(SmudgePolicyTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(SmudgePolicyTest PRIVATE /UNDEBUG)
    add_test(NAME SmudgePolicy COMMAND SmudgePolicyTest)
    # Undo-патч по грязному прямоугольнику, бюджет истории и отложенное ожидание снимка.
    add_executable(StrokeHistoryPolicyTest ../../test/cpp/StrokeHistoryPolicyTest.cpp
        render/StrokeHistoryPolicy.cpp render/core/ComposeCore.cpp)
    target_include_directories(StrokeHistoryPolicyTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(StrokeHistoryPolicyTest PRIVATE /UNDEBUG)
    add_test(NAME StrokeHistoryPolicy COMMAND StrokeHistoryPolicyTest)
    add_executable(PaintBackupPolicyTest ../../test/cpp/PaintBackupPolicyTest.cpp)
    target_include_directories(PaintBackupPolicyTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    # The test uses assert(); Release builds must not disable it.
    target_compile_options(PaintBackupPolicyTest PRIVATE /UNDEBUG)
    add_test(NAME PaintBackupPolicy COMMAND PaintBackupPolicyTest)
    add_executable(PaintUndoBudgetTest ../../test/cpp/PaintUndoBudgetTest.cpp)
    target_include_directories(PaintUndoBudgetTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(PaintUndoBudgetTest PRIVATE /UNDEBUG)
    add_test(NAME PaintUndoBudget COMMAND PaintUndoBudgetTest)
    # Политика системных диалогов (sprint 27): фильтры, расширения, классификация результата
    # и решение о фолбэке на Swing. Портативная часть, без COM и без GUI.
    add_executable(FileDialogPolicyTest ../../test/cpp/FileDialogPolicyTest.cpp
        desktop/FileDialogPolicy.cpp)
    target_include_directories(FileDialogPolicyTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(FileDialogPolicyTest PRIVATE /UNDEBUG)
    add_test(NAME FileDialogPolicy COMMAND FileDialogPolicyTest)
    add_executable(PointerPolicyTest ../../test/cpp/PointerPolicyTest.cpp)
    target_include_directories(PointerPolicyTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(PointerPolicyTest PRIVATE /UNDEBUG)
    add_test(NAME PointerPolicy COMMAND PointerPolicyTest)
    add_executable(DesktopStrokeSamplerTest ../../test/cpp/DesktopStrokeSamplerTest.cpp)
    target_include_directories(DesktopStrokeSamplerTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(DesktopStrokeSamplerTest PRIVATE /UNDEBUG)
    add_test(NAME DesktopStrokeSampler COMMAND DesktopStrokeSamplerTest)
    # Регрессия 0x887A0001 / «жёлтого» холста: правила Present без D3D11-зависимостей.
    add_executable(PresentPolicyTest ../../test/cpp/PresentPolicyTest.cpp)
    target_include_directories(PresentPolicyTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(PresentPolicyTest PRIVATE /UNDEBUG)
    add_test(NAME PresentPolicy COMMAND PresentPolicyTest)
    add_executable(ViewportPolicyTest ../../test/cpp/ViewportPolicyTest.cpp)
    target_include_directories(ViewportPolicyTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(ViewportPolicyTest PRIVATE /UNDEBUG)
    add_test(NAME ViewportPolicy COMMAND ViewportPolicyTest)
    # Спринт 21: подложка окна при ресайзе — белой полосы быть не должно.
    add_executable(WindowThemePolicyTest ../../test/cpp/WindowThemePolicyTest.cpp)
    target_include_directories(WindowThemePolicyTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(WindowThemePolicyTest PRIVATE /UNDEBUG)
    add_test(NAME WindowThemePolicy COMMAND WindowThemePolicyTest)
    # Isolated SDK file adapter smoke: sparse I/O, not a PSD parser test.
    set(PSD_SDK_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/third_party/psd_sdk/src)
    add_executable(Win32FileTest ../../test/cpp/Win32FileTest.cpp psd/Win32File.cpp
        ${PSD_SDK_ROOT}/Psd/PsdFile.cpp ${PSD_SDK_ROOT}/Psd/PsdAllocator.cpp)
    target_include_directories(Win32FileTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR} ${PSD_SDK_ROOT})
    target_compile_definitions(Win32FileTest PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
    add_test(NAME Win32File COMMAND Win32FileTest)
    # Compile the Windows PSD path independently of the renderer JNI DLL.
    file(GLOB PSD_SDK_SOURCES CONFIGURE_DEPENDS ${PSD_SDK_ROOT}/Psd/*.cpp)
    list(FILTER PSD_SDK_SOURCES EXCLUDE REGEX ".*/PsdNativeFile.*\\.cpp$")
    list(FILTER PSD_SDK_SOURCES EXCLUDE REGEX ".*/PsdPch\\.cpp$")
    add_library(psd_windows STATIC ${PSD_SDK_SOURCES} psd/Win32File.cpp psd/PsdLayerReader.cpp psd/PsdSession.cpp)
    target_include_directories(psd_windows PUBLIC ${CMAKE_CURRENT_SOURCE_DIR} ${PSD_SDK_ROOT})
    target_compile_definitions(psd_windows PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
    target_sources(vibetoon_native PRIVATE desktop/DesktopPsdBridge.cpp)
    target_link_libraries(vibetoon_native PRIVATE psd_windows)
    add_executable(PsdHeaderWin32Test ../../test/cpp/PsdHeaderWin32Test.cpp)
    target_link_libraries(PsdHeaderWin32Test PRIVATE psd_windows)
    target_compile_definitions(PsdHeaderWin32Test PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
    add_test(NAME PsdHeaderWin32 COMMAND PsdHeaderWin32Test)
    add_executable(psd_dump ../../../../../tools/psd/psd_dump.cpp)
    target_link_libraries(psd_dump PRIVATE psd_windows)
    add_executable(PsdFixtureTest ../../test/cpp/PsdFixtureTest.cpp)
    target_link_libraries(PsdFixtureTest PRIVATE psd_windows)
    target_compile_definitions(PsdFixtureTest PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN)
    return()
endif()

# ---- psd_sdk как статическая библиотека ----
set(PSD_SDK_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/third_party/psd_sdk/src)
file(GLOB PSD_SDK_SOURCES CONFIGURE_DEPENDS ${PSD_SDK_ROOT}/Psd/*.cpp)
# Платформенные файлы (Windows/Linux/Mac) не нужны: у нас свой AndroidFile.
# PsdPch.cpp - прекомпилированный заголовок, тоже не нужен.
list(FILTER PSD_SDK_SOURCES EXCLUDE REGEX ".*/PsdNativeFile.*\\.cpp$")
list(FILTER PSD_SDK_SOURCES EXCLUDE REGEX ".*/PsdPch\\.cpp$")

add_library(psd_sdk STATIC ${PSD_SDK_SOURCES})
target_include_directories(psd_sdk PUBLIC ${PSD_SDK_ROOT} PRIVATE ${PSD_SDK_ROOT}/Psd)
# -w: заглушить предупреждения чужого кода; NDEBUG: отключить assert в psd_sdk
target_compile_options(psd_sdk PRIVATE -w -O2 -DNDEBUG)

# ---- наша нативная библиотека (имя = System.loadLibrary("vibetoon_native")) ----
# Переносимые части (ядро композиции и очередь загрузок) собираются и здесь;
# GPU-бэкенд этого проекта — Direct3D 11, он доступен только на Windows.
add_library(vibetoon_native SHARED
    jni/PsdBridge.cpp
    jni/RenderBridge.cpp
    render/SmudgePolicy.cpp
    render/StrokeHistoryPolicy.cpp
    render/core/ComposeCore.cpp
    render/core/PendingUploads.cpp
    psd/PsdSession.cpp
    psd/AndroidFile.cpp
    psd/PsdLayerReader.cpp)
target_include_directories(vibetoon_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(vibetoon_native PRIVATE -Wall -Wextra)
target_link_libraries(vibetoon_native PRIVATE psd_sdk log jnigraphics)
