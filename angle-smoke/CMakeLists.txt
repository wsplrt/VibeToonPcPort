cmake_minimum_required(VERSION 3.22)
project(angle_smoke LANGUAGES CXX)

find_package(unofficial-angle CONFIG REQUIRED)

# The vcpkg ANGLE library targets do not necessarily propagate the separate
# Khronos registry headers. Resolve them from the selected vcpkg triplet.
find_path(KHRONOS_INCLUDE_DIR NAMES EGL/egl.h
    HINTS "${VCPKG_INSTALLED_DIR}/${VCPKG_TARGET_TRIPLET}/include"
    REQUIRED)
if(NOT EXISTS "${KHRONOS_INCLUDE_DIR}/GLES3/gl3.h")
    message(FATAL_ERROR "GLES3/gl3.h missing from ${KHRONOS_INCLUDE_DIR}")
endif()

add_executable(angle_smoke main.cpp)
target_include_directories(angle_smoke PRIVATE "${KHRONOS_INCLUDE_DIR}")
target_link_libraries(angle_smoke PRIVATE
    unofficial::angle::libEGL
    unofficial::angle::libGLESv2
)
