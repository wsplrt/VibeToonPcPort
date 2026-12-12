// НАШ файл (не из Krita).
//
// В Krita это конфигурационный заголовок, который CMake генерирует из KoConfig.h.cmake
// (ENV64BIT/ENV32BIT, WORDS_BIGENDIAN, USE_DRMINGW, _FILE_OFFSET_BITS и прочее).
// Из скопированных в Блоке 1 файлов KoConfig.h подключает только libs/global/kis_global.h,
// и ни один его макрос там не используется. Поэтому здесь повторены только безопасные
// определения разрядности — на случай, если следующий блок начнёт их использовать.
#pragma once

#if defined(_WIN64) || defined(__x86_64__) || defined(__aarch64__) || defined(__ppc64__)
#define ENV64BIT
#else
#define ENV32BIT
#endif

#ifndef _FILE_OFFSET_BITS
#define _FILE_OFFSET_BITS 64
#endif
