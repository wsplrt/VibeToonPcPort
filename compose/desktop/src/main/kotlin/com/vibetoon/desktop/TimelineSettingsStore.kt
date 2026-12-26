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
    fun read(project: Path): TimelineSettings {
        val path = sidecarPath(project)
        if (!Files.isRegularFile(path)) return TimelineSettings()
        return runCatching {
            val bytes = Files.readAllBytes(path)
            TimelineSettingsCodec.decode(bytes)
        }.getOrElse { failure ->
            VtLog.w("timeline", "настройки таймлайна не прочитаны (${path.fileName}): ${failure.message}")
            TimelineSettings()
        }
    }

    /** Пишет настройки атомарно. Ошибки логируются и не ломают сохранение проекта. */
    fun write(project: Path, settings: TimelineSettings): Boolean = runCatching {
        val target = sidecarPath(project)
        val bytes = TimelineSettingsCodec.encode(settings)
        val temp = target.resolveSibling(target.fileName.toString() + ".tmp")
        Files.write(temp, bytes)
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        true
    }.getOrElse { failure ->
        VtLog.w("timeline", "настройки таймлайна не записаны: ${failure.message}")
        false
    }
}
