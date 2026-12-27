package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Sidecar-хранилище настроек таймлайна рядом с проектом (sprint 26).
 *
 * Почему отдельный файл, а не поле в `.vtproj`: формат проекта пишет нативный слой, и менять
 * его ради UI-настроек — риск сломать совместимость готовых документов. Sidecar
 * (`<проект>.timeline`) необязателен: нет файла — открываемся с настройками по умолчанию,
 * битый файл — тоже (с записью причины в журнал, без падения).
 *
 * Запись атомарная (временный файл + `ATOMIC_MOVE`): прерванная запись не оставит
 * полуфайл, из-за которого настройки «прыгали» бы при следующем открытии.
 */
internal object TimelineSettingsStore {

    /** Расширение sidecar-файла: `<имя>.vtproj.timeline`. */
    const val EXTENSION = "timeline"

    fun sidecarPath(project: Path): Path =
        project.resolveSibling(project.fileName.toString() + "." + EXTENSION)

    /** Читает настройки; отсутствие/порча файла — значения по умолчанию (и строка в журнал). */
    fun read(project: Path): TimelineSettings = readFile(project).settings

    /**
     * Читает sidecar целиком: настройки **и** данные правок (sprint 27).
     *
     * Файл версии 1 (sprint 26) читается как раньше — просто без данных правок, поэтому старые
     * проекты открываются без миграций.
     */
    fun readFile(project: Path): TimelineSettingsCodec.File {
        val path = sidecarPath(project)
        if (!Files.isRegularFile(path)) return TimelineSettingsCodec.File()
        return runCatching {
            val bytes = Files.readAllBytes(path)
            TimelineSettingsCodec.decodeFile(bytes)
        }.getOrElse { failure ->
            VtLog.w("timeline", "настройки таймлайна не прочитаны (${path.fileName}): ${failure.message}")
            TimelineSettingsCodec.File()
        }
    }

    /** Пишет настройки атомарно. Ошибки логируются и не ломают сохранение проекта. */
    fun write(project: Path, settings: TimelineSettings): Boolean = write(project, settings, EditPayloads.EMPTY)

    /** Пишет настройки вместе с данными ключей (`TRANSFORM`/`MESH`/`WARP`). */
    fun write(project: Path, settings: TimelineSettings, payloads: EditPayloads): Boolean =
        write(project, settings, payloads, emptyList(), emptyList())

    /**
     * Спринт 31: те же настройки плюс эффекты слоя и символы (версия 3 sidecar).
     *
     * Пустые списки пишутся прежней версией файла, поэтому старые сборки продолжают его читать.
     */
    fun write(
        project: Path,
        settings: TimelineSettings,
        payloads: EditPayloads,
        fx: List<FxLayerSpec>,
        symbols: List<SymbolSpec>,
    ): Boolean = runCatching {
        val target = sidecarPath(project)
        val bytes = TimelineSettingsCodec.encode(settings, payloads, fx, symbols)
        val temp = target.resolveSibling(target.fileName.toString() + ".tmp")
        Files.write(temp, bytes)
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        true
    }.getOrElse { failure ->
        VtLog.w("timeline", "настройки таймлайна не записаны: ${failure.message}")
        false
    }
}
