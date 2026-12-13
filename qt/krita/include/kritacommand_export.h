// НАШ файл (не из Krita).
//
// В Krita kritacommand_export.h генерирует CMake из шаблона экспорта (kritacommand_export.h.cmake).
// У нас нет DLL-границ: всё собирается в один исполняемый файл, поэтому макрос пустой.
// Нужен, потому что его подключает скопированный libs/command/kundo2magicstring.h (Блок 4).
#pragma once
#define KRITACOMMAND_EXPORT
