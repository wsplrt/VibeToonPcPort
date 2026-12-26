package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * Правила автосейва (sprint 26).
 *
 * **Главное требование приёмки:** фоновый автосейв включается **только после первого реального
 * сохранения** проекта на диск. Причины — практические:
 *  * безымянный проект не имеет предсказуемого места, и автосейв оставлял бы «мусорные»
 *    recovery-файлы в `%USERPROFILE%`, которые нельзя сопоставить ни одному документу;
 *  * восстанавливать нечего: пользователь ещё не решил, куда сохранять;
 *  * «Сохранить как» открывается по `Ctrl+S`, и после него автосейв становится осмысленным.
 *
 * Решение вынесено в чистую функцию: его проверяют тесты, его же использует цикл автосейва —
 * так поведение нельзя «случайно» изменить в одном из мест.
 */
internal data class AutosaveDecision(
    val shouldSave: Boolean,
    /** Причина в журнал: почему сохранили или почему пропустили. */
    val reason: String,
)

internal object AutosavePolicy {

    /** Период фоновой проверки (не чаще): штрих и воспроизведение её пропускают. */
    const val INTERVAL_MS = 20_000L

    /** Минимальный интервал между записями одного файла. */
    const val MIN_WRITE_GAP_MS = 15_000L

    /**
     * Нужно ли писать автосейв прямо сейчас.
     *
     * @param projectPath путь из последнего успешного сохранения (`null` — проект не сохранён,
     *   автосейв запрещён до первого «Сохранить как»)
     * @param dirty есть ли изменения после последнего сохранения
     * @param sinceLastSaveMs сколько прошло с последней записи автосейва/сохранения
     * @param strokePending идёт штрих — писать нельзя (штрих не должен ждать диска)
     * @param playing идёт воспроизведение — фоновая запись конкурировала бы с кадрами
     * @param documentLoading документ ещё грузится
     */
    fun decide(
        projectPath: String?,
        dirty: Boolean,
        sinceLastSaveMs: Long,
        strokePending: Boolean,
        playing: Boolean,
        documentLoading: Boolean,
    ): AutosaveDecision = when {
        projectPath.isNullOrBlank() ->
            AutosaveDecision(false, "проект ещё не сохранён — автосейв включится после первого «Сохранить как»")
        documentLoading -> AutosaveDecision(false, "документ загружается")
        strokePending -> AutosaveDecision(false, "идёт штрих — запись отложена до отпускания пера")
        playing -> AutosaveDecision(false, "идёт воспроизведение")
        !dirty -> AutosaveDecision(false, "изменений нет")
        sinceLastSaveMs < MIN_WRITE_GAP_MS -> AutosaveDecision(false, "слишком часто (${sinceLastSaveMs} мс)")
        else -> AutosaveDecision(true, "фоновая запись изменений")
    }

    /** Каталог recovery-файлов: `%USERPROFILE%\.vibetoon\recovery`. */
    fun recoveryDir(): Path = VtLog.dataDir().resolve("recovery")

    /**
     * Путь recovery-файла для проекта.
     *
     * Имя строится из хэша абсолютного пути и читаемого имени: хэш исключает коллизии и
     * недопустимые символы, а имя оставляет возможность понять, чей это файл.
     */
    fun recoveryPathFor(projectPath: String): Path {
        // Строку пути нельзя разбирать через Paths.get(): она может быть недопустимой для
        // текущей ОС («:», «?», «*» из чужого/перенесённого проекта) — тогда InvalidPathException
        // убил бы автосейв целиком. Имя recovery строится из текста, а не из объекта Path.
        val absolute = runCatching { Paths.get(projectPath).toAbsolutePath().normalize().toString() }
            .getOrElse { projectPath }
        val name = absolute.replace('\\', '/').substringAfterLast('/').removeSuffix(".vtproj")
        val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "-").take(48).ifBlank { "project" }
        val hash = absolute.hashCode().toUInt().toString(16)
        return recoveryDir().resolve("$safe-$hash.vtproj")
    }

    /**
     * Есть ли что восстанавливать: recovery-файл существует и файл проекта отсутствует или
     * старше recovery (иначе изменения уже сохранены штатно).
     */
    fun restoreCandidate(projectPath: String): Path? {
        val recovery = recoveryPathFor(projectPath)
        if (!Files.isRegularFile(recovery)) return null
        val project = runCatching { Paths.get(projectPath) }.getOrNull()
        if (project == null || !Files.isRegularFile(project)) return recovery
        val recoveryTime = runCatching { Files.getLastModifiedTime(recovery).toMillis() }.getOrDefault(0L)
        val projectTime = runCatching { Files.getLastModifiedTime(project).toMillis() }.getOrDefault(Long.MAX_VALUE)
        return if (recoveryTime > projectTime) recovery else null
    }

    /** Убирает recovery-файл (штатное сохранение/корректный выход/после восстановления). */
    fun clearRecovery(projectPath: String): Boolean =
        runCatching { Files.deleteIfExists(recoveryPathFor(projectPath)) }.getOrDefault(false)
}
