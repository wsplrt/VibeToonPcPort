// НАШ файл (не из Krita). Заменяет одноимённый заголовок Krita по тому же пути.
//
// В Krita `KisImageConfig` — это чтение/запись пользовательских настроек через
// `KisPropertiesConfiguration` + `KConfig`-подобный `KisConfig`. Их замыкание тянет
// `KoColor`, `KisProofingConfiguration`, pigment-реестр и lcms2 — то есть управление
// цветом (Блок 7) и настройки приложения (там же).
//
// Для Блока 6 нужны только лимиты памяти и параметры свопа, которые читают тайлы
// (`kis_tile_data_pooler.cc`, `swap/kis_swapped_data_store.cpp`,
// `swap/kis_tile_data_swapper_p.h`). Поэтому здесь — минимальный адаптер с теми же
// именами методов и разумными значениями по умолчанию: те же поля, что у Krita в
// `krita6rc`, но без хранилища настроек.
//
// [Блок 6, наше отклонение от upstream] Отличие от Krita: настройки не читаются и не
// сохраняются (нет `set*()`), значения постоянные. Когда появится экран настроек
// (Блок 8, DXGI/производительность), адаптер заменится настоящим KisImageConfig из
// libs/image.
#pragma once

#include <QDir>
#include <QString>

class KisImageConfig {
public:
    /** Аргумент как в Krita: `true` — читать с диска (у нас — ничего не делать). */
    explicit KisImageConfig(bool readFromFile = false) {
        Q_UNUSED(readFromFile)
    }

    /** Потолок кеша тайлов в памяти, МиБ (Krita по умолчанию — четверть RAM). */
    quint64 tilesHardLimit() const { return 512; }
    /** Порог, после которого тайлы начинают свопиться, МиБ. */
    quint64 tilesSoftLimit() const { return 256; }
    /** Лимит пула тайловых данных, МиБ. */
    quint64 poolLimit() const { return 512; }
    /** Размер файла свопа, МиБ. */
    quint64 maxSwapSize() const { return 2000; }
    /** Размер «плиты» свопа (сколько отводится за раз), МиБ. */
    quint64 swapSlabSize() const { return 64; }
    /** Размер окна свопа, МиБ. */
    quint64 swapWindowSize() const { return 256; }
    /** Каталог файла свопа: системный временный (там же, где Krita по умолчанию). */
    QString swapDir() const { return QDir::tempPath(); }

    /** Своп включён: иначе тест тайлов мог бы писать на диск без нужды. */
    bool enableSwapOnLowMemory() const { return true; }
};
