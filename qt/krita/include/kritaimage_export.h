// НАШ файл (не из Krita).
//
// В Krita генерируется CMake'ом (libs/image/kritaimage_export.h.cmake) для библиотеки
// kritaimage. У нас kritaimage-код (спейсинг, тайминг, измеритель скорости) — обычные
// объектные файлы внутри vibetoon-qt.exe, экспорт не нужен.
#pragma once

#ifndef KRITAIMAGE_EXPORT
#define KRITAIMAGE_EXPORT
#endif
