// НАШ файл (не из Krita).
//
// В Krita генерируется CMake из config-debug.h.cmake: там решается, есть ли backtrace
// (execinfo.h/cxxabi.h) и включать ли отладочные помощники. На Windows этих заголовков нет,
// поэтому backtrace выключен; всё остальное в libs/global/kis_debug.cpp от этой опции не
// зависит (категории логирования определяются всегда).
#pragma once

// 0 — без execinfo.h/cxxabi.h (их нет в MSVC), краш-дампы Krita нам не нужны.
#define HAVE_BACKTRACE 0
