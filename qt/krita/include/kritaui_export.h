// НАШ файл (не из Krita).
//
// В Krita этот заголовок генерируется CMake'ом из шаблона
// (libs/ui/kritaui_export.h.cmake) и раскрывается в
// `__declspec(dllexport/dllimport)` для общей библиотеки kritaui.
// У нас все скопированные файлы Krita собираются в один исполняемый файл
// vibetoon-qt.exe, поэтому макрос пустой. Заголовок понадобился в Блоке 5:
// его подключают kis_abstract_shortcut.h, kis_shortcut_configuration.h,
// kis_abstract_input_action.h, kis_shortcut_matcher.h и
// KisTouchHoldEventsPostponer.h.
#pragma once

#ifndef KRITAUI_EXPORT
#define KRITAUI_EXPORT
#endif
