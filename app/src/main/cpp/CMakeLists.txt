cmake_minimum_required(VERSION 3.22.1)
project(vibetoon_native LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Windows S1 renderer-only build. The Android build below remains unchanged.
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
    find_package(unofficial-angle CONFIG REQUIRED)
    find_path(KHRONOS_INCLUDE_DIR NAMES EGL/egl.h
        HINTS "${VCPKG_INSTALLED_DIR}/${VCPKG_TARGET_TRIPLET}/include" REQUIRED)
    add_library(vibetoon_native SHARED
        desktop/DesktopBridge.cpp desktop/DesktopGlHost.cpp desktop/WinPointer.cpp jni/RenderBridge.cpp
        render/GlUtil.cpp render/Renderer.cpp render/Paint.cpp render/UploadQueue.cpp)
    target_include_directories(vibetoon_native PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR} ${JNI_INCLUDE_DIRS} ${KHRONOS_INCLUDE_DIR})
    target_link_libraries(vibetoon_native PRIVATE
        unofficial::angle::libEGL unofficial::angle::libGLESv2 ${JAVA_AWT_LIBRARY} comctl32 user32)
    target_compile_definitions(vibetoon_native PRIVATE NOMINMAX WIN32_LEAN_AND_MEAN _WIN32_WINNT=0x0602)
    add_executable(angle_window_smoke desktop/AngleSmoke.cpp)
    target_include_directories(angle_window_smoke PRIVATE ${KHRONOS_INCLUDE_DIR})
    target_link_libraries(angle_window_smoke PRIVATE unofficial::angle::libEGL unofficial::angle::libGLESv2 user32)
    enable_testing()
    add_executable(PaintBackupPolicyTest ../../test/cpp/PaintBackupPolicyTest.cpp)
    target_include_directories(PaintBackupPolicyTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    # The test uses assert(); Release builds must not disable it.
    target_compile_options(PaintBackupPolicyTest PRIVATE /UNDEBUG)
    add_test(NAME PaintBackupPolicy COMMAND PaintBackupPolicyTest)
    add_executable(PaintUndoBudgetTest ../../test/cpp/PaintUndoBudgetTest.cpp)
    target_include_directories(PaintUndoBudgetTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(PaintUndoBudgetTest PRIVATE /UNDEBUG)
    add_test(NAME PaintUndoBudget COMMAND PaintUndoBudgetTest)
    add_executable(PointerPolicyTest ../../test/cpp/PointerPolicyTest.cpp)
    target_include_directories(PointerPolicyTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(PointerPolicyTest PRIVATE /UNDEBUG)
    add_test(NAME PointerPolicy COMMAND PointerPolicyTest)
    add_executable(DesktopStrokeSamplerTest ../../test/cpp/DesktopStrokeSamplerTest.cpp)
    target_include_directories(DesktopStrokeSamplerTest PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
    target_compile_options(DesktopStrokeSamplerTest PRIVATE /UNDEBUG)
    add_test(NAME DesktopStrokeSampler COMMAND DesktopStrokeSamplerTest)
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
    add_executable(psd_dump ../../../../tools/psd/psd_dump.cpp)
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
add_library(vibetoon_native SHARED
    jni/PsdBridge.cpp
    jni/RenderBridge.cpp
    render/GlUtil.cpp
    render/Renderer.cpp
    render/Paint.cpp
    render/UploadQueue.cpp
    psd/PsdSession.cpp
    psd/AndroidFile.cpp
    psd/PsdLayerReader.cpp)
target_include_directories(vibetoon_native PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})
target_compile_options(vibetoon_native PRIVATE -Wall -Wextra)
target_link_libraries(vibetoon_native PRIVATE psd_sdk log android GLESv3 EGL jnigraphics)
