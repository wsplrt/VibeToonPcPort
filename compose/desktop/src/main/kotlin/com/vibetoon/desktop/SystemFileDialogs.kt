package com.vibetoon.desktop

import java.io.File
import java.nio.file.Path
import javax.swing.JFileChooser
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Системные диалоги открытия/сохранения (sprint 27).
 *
 * **Зачем.** `JFileChooser` — это Swing-окно 2000-х: без «быстрого доступа», избранного,
 * OneDrive и с собственным (не системным) масштабированием на HiDPI. Современный путь —
 * `IFileOpenDialog`/`IFileSaveDialog` из `compose/app/src/main/cpp/desktop/FileDialogWin32.cpp`
 * (COM, нативный слой).
 *
 * **Почему не «просто вызвать COM».** Нативный вызов может быть недоступен: DLL не собрана,
 * символ отсутствует, поток уже в MTA, COM не инициализировался, диалог вернул ошибку. Тогда
 * приложение обязано остаться работоспособным, поэтому здесь три уровня:
 *  1. нативный бэкенд (`NativeFileDialogBackend`) — основной;
 *  2. Swing-бэкенд (`SwingFileDialogBackend`) — привычный `JFileChooser`, ровно как раньше;
 *  3. отказ от нативного бэкенда до конца сессии после первого сбоя: не дёргаем COM на
 *     каждое «Открыть» и не показываем два диалога подряд.
 *
 * **Разделение отмены и сбоя.** Нативный слой отвечает `cancelled`/`failed`/`chosen`
 * отдельно: после «Отмены» пользователь **не** должен увидеть второй, Swing-диалог — это
 * выглядело бы как «кнопка не сработала». Фолбэк включается только на `failed`.
 */
internal enum class FileDialogKind(val nativeCode: Int) {
    OPEN(0),
    SAVE(1),
    FOLDER(2),
}

/** Фильтр расширений: подпись для человека и шаблоны вида `*.vtproj`. */
internal data class FileFilterSpec(val label: String, val patterns: List<String>) {
    /** Шаблоны для нативного слоя: через `;` — так их склеивает `joinPatterns`. */
    val nativePatterns: String get() = patterns.joinToString(";")

    /** Расширения без `*.` и точки — для Swing `FileNameExtensionFilter`. */
    val extensions: List<String>
        get() = patterns.mapNotNull { pattern ->
            val trimmed = pattern.trim().removePrefix("*.").removePrefix(".").lowercase()
            trimmed.takeIf { it.isNotEmpty() && it.all { c -> c.isLetterOrDigit() } }
        }.distinct()

    companion object {
        /** Один шаблон — самый частый случай: `*.* ` не нужен, диалог сам покажет «все файлы». */
        fun of(label: String, vararg patterns: String): FileFilterSpec =
            FileFilterSpec(label, patterns.toList())
    }
}

/**
 * Запрос к диалогу.
 *
 * @param defaultExtension расширение, которое дописывается к имени при сохранении (`vtproj`)
 * @param suggestedName имя по умолчанию для «Сохранить как»
 */
internal data class FileDialogRequest(
    val kind: FileDialogKind,
    val title: String,
    val defaultExtension: String? = null,
    val suggestedName: String? = null,
    val filters: List<FileFilterSpec> = emptyList(),
) {
    /** Запрос пригоден к показу: у сохранения обязано быть расширение по умолчанию. */
    val isUsable: Boolean
        get() = title.isNotBlank() && (kind != FileDialogKind.SAVE || !defaultExtension.isNullOrBlank())
}

/** Итог нативного вызова — уже разобранный, без строк. */
internal enum class FileDialogOutcome { CHOSEN, CANCELLED, FAILED }

/**
 * Ответ бэкенда.
 *
 * @param path выбранный путь (только для [FileDialogOutcome.CHOSEN])
 * @param detail строка для журнала: почему не получилось
 */
internal data class FileDialogReply(
    val outcome: FileDialogOutcome,
    val path: Path? = null,
    val filterIndex: Int = -1,
    val detail: String = "",
)

/**
 * Бэкенд диалогов. Отдельный интерфейс нужен для тестов: подменяем нативный/на Swing-заглушку
 * и проверяем фолбэк без реальных окон.
 */
internal interface FileDialogBackend {
    fun show(request: FileDialogRequest): FileDialogReply
}

/**
 * Нативный бэкенд: COM-диалог через JNI.
 *
 * Ничего не бросает наружу: любое исключение (нет DLL, нет символа, сбой JNI) превращается в
 * `FAILED`, чтобы `SystemFileDialogs` переключился на Swing.
 */
internal object NativeFileDialogBackend : FileDialogBackend {

    /** Первая неудача отключает нативный путь до конца сессии (см. KDoc класса). */
    @Volatile
    var supported: Boolean = true

    override fun show(request: FileDialogRequest): FileDialogReply {
        if (!supported) return FileDialogReply(FileDialogOutcome.FAILED, detail = "нативные диалоги отключены")
        if (!request.isUsable) {
            return FileDialogReply(FileDialogOutcome.FAILED, detail = "некорректный запрос диалога")
        }
        val raw = runCatching {
            NativeSmoke.load()
            NativeFileDialog.show(
                kind = request.kind.nativeCode,
                title = request.title,
                defaultExtension = request.defaultExtension.orEmpty(),
                suggestedName = request.suggestedName.orEmpty(),
                filterLabels = request.filters.map { it.label }.toTypedArray(),
                filterPatterns = request.filters.map { it.nativePatterns }.toTypedArray(),
            )
        }.getOrElse { error ->
            supported = false
            return FileDialogReply(
                FileDialogOutcome.FAILED,
                detail = "нативный диалог недоступен: ${error.message ?: error::class.simpleName}",
            )
        } ?: run {
            supported = false
            return FileDialogReply(FileDialogOutcome.FAILED, detail = "нативный диалог не ответил")
        }
        // Контракт JNI: [итог, путь, индекс фильтра, пояснение].
        val outcome = when (raw.getOrNull(0)) {
            "chosen" -> FileDialogOutcome.CHOSEN
            "cancelled" -> FileDialogOutcome.CANCELLED
            else -> FileDialogOutcome.FAILED
        }
        val path = raw.getOrNull(1)?.takeIf { it.isNotBlank() }?.let { runCatching { Path.of(it) }.getOrNull() }
        val index = raw.getOrNull(2)?.toIntOrNull() ?: -1
        if (outcome == FileDialogOutcome.CHOSEN && path == null) {
            return FileDialogReply(FileDialogOutcome.FAILED, detail = "нативный диалог вернул непонятный путь")
        }
        if (outcome == FileDialogOutcome.FAILED) supported = false
        return FileDialogReply(outcome, path, index, raw.getOrNull(3).orEmpty())
    }
}

/** Прежний `JFileChooser` — фолбэк и поведение «как было». */
internal object SwingFileDialogBackend : FileDialogBackend {
    override fun show(request: FileDialogRequest): FileDialogReply {
        if (!request.isUsable) {
            return FileDialogReply(FileDialogOutcome.FAILED, detail = "некорректный запрос диалога")
        }
        return runCatching {
            val chooser = JFileChooser().apply {
                dialogTitle = request.title
                if (request.filters.isNotEmpty()) {
                    // Первый фильтр — тот, который требует сценарий (проект, PNG, GIF, MP4).
                    val spec = request.filters.first()
                    fileFilter = FileNameExtensionFilter(spec.label, *spec.extensions.toTypedArray())
                    isAcceptAllFileFilterUsed = request.kind != FileDialogKind.SAVE
                }
                if (request.suggestedName != null && request.kind == FileDialogKind.SAVE) {
                    selectedFile = File("${request.suggestedName}.${request.defaultExtension.orEmpty()}".trimEnd('.'))
                }
                fileSelectionMode = when (request.kind) {
                    FileDialogKind.FOLDER -> JFileChooser.DIRECTORIES_ONLY
                    else -> JFileChooser.FILES_ONLY
                }
            }
            val code = when (request.kind) {
                FileDialogKind.OPEN -> chooser.showOpenDialog(null)
                else -> chooser.showSaveDialog(null)
            }
            if (code != JFileChooser.APPROVE_OPTION) {
                FileDialogReply(FileDialogOutcome.CANCELLED, detail = "отменено в Swing-диалоге")
            } else {
                val target = chooser.selectedFile?.toPath()
                FileDialogReply(
                    if (target == null) FileDialogOutcome.FAILED else FileDialogOutcome.CHOSEN,
                    target,
                    detail = "выбрано в Swing-диалоге",
                )
            }
        }.getOrElse { error ->
            FileDialogReply(FileDialogOutcome.FAILED, detail = "Swing-диалог упал: ${error.message}")
        }
    }
}

/**
 * Точка входа для UI: нативный диалог, при сбое — Swing.
 *
 * Все места «Открыть»/«Сохранить как»/«выбор папки»/экспорт проходят через этот объект, поэтому
 * политика фолбэка у них общая, а тесты подменяют бэкенды и проверяют её без окон.
 */
internal object SystemFileDialogs {

    /** Бэкенды вынесены в `var`, чтобы тесты подставляли заглушки. */
    var native: FileDialogBackend = NativeFileDialogBackend
    var fallback: FileDialogBackend = SwingFileDialogBackend

    /** Сколько раз за сессию нативный путь подменялся фолбэком (диагностика и тесты). */
    @Volatile
    var fallbackCount: Int = 0
        private set

    /** Последний ответ: журнал пишет его как есть, UI показывает `detail` в статусе. */
    @Volatile
    var lastReply: FileDialogReply? = null
        private set

    fun open(title: String, filters: List<FileFilterSpec> = emptyList()): Path? =
        request(FileDialogRequest(FileDialogKind.OPEN, title, filters = filters))

    fun save(
        title: String,
        defaultExtension: String,
        suggestedName: String? = null,
        filters: List<FileFilterSpec> = emptyList(),
    ): Path? = request(
        FileDialogRequest(
            FileDialogKind.SAVE,
            title,
            defaultExtension = defaultExtension,
            suggestedName = suggestedName,
            filters = filters,
        ),
    )

    fun folder(title: String): Path? = request(FileDialogRequest(FileDialogKind.FOLDER, title))

    /** Общий путь: нативный вызов → анализ итога → при сбое фолбэк. */
    fun request(request: FileDialogRequest): Path? {
        val nativeReply = runCatching { native.show(request) }.getOrElse { error ->
            FileDialogReply(FileDialogOutcome.FAILED, detail = "нативный бэкенд упал: ${error.message}")
        }
        val reply = if (nativeReply.outcome == FileDialogOutcome.FAILED) {
            fallbackCount += 1
            VtLog.w("dialog", "«${request.title}»: ${nativeReply.detail} — показываю Swing-диалог")
            runCatching { fallback.show(request) }.getOrElse { error ->
                FileDialogReply(FileDialogOutcome.FAILED, detail = "Swing-бэкенд упал: ${error.message}")
            }
        } else {
            nativeReply
        }
        lastReply = reply
        if (reply.outcome == FileDialogOutcome.CHOSEN) {
            VtLog.i("dialog", "«${request.title}»: ${reply.detail} (${reply.path?.fileName})")
        }
        return reply.path?.takeIf { reply.outcome == FileDialogOutcome.CHOSEN }
    }

    /** Дописывает расширение к выбранному пути (для «Сохранить как»). */
    fun withExtension(path: Path, extension: String): Path {
        val ext = extension.trim().removePrefix(".").lowercase()
        if (ext.isEmpty()) return path
        val name = path.fileName?.toString() ?: return path
        return if (name.lowercase().endsWith(".$ext")) path else path.resolveSibling("$name.$ext")
    }

    /** Только для тестов: вернуть состояние в исходное. */
    internal fun resetForTests() {
        native = NativeFileDialogBackend
        fallback = SwingFileDialogBackend
        fallbackCount = 0
        lastReply = null
        NativeFileDialogBackend.supported = true
    }
}

/** JNI-мост нативного диалога (реализация — `jni/FileDialogBridge.cpp`). */
internal object NativeFileDialog {
    /**
     * @return массив `[итог, путь, индекс фильтра, пояснение]` или `null`, если символ
     *   недоступен (тогда `SystemFileDialogs` показывает Swing-диалог)
     */
    fun show(
        kind: Int,
        title: String,
        defaultExtension: String,
        suggestedName: String,
        filterLabels: Array<String>,
        filterPatterns: Array<String>,
    ): Array<String>? = runCatching { showNative(kind, title, defaultExtension, suggestedName, filterLabels, filterPatterns) }
        .getOrNull()

    private fun showNative(
        kind: Int,
        title: String,
        defaultExtension: String,
        suggestedName: String,
        filterLabels: Array<String>,
        filterPatterns: Array<String>,
    ): Array<String>? = NativeFileDialogJni.show(kind, title, defaultExtension, suggestedName, filterLabels, filterPatterns)

    /** Версия ABI моста: старая DLL не должна отвечать новому контракту. */
    fun abiVersion(): Int = runCatching { NativeFileDialogJni.abiVersion() }.getOrDefault(0)
}

/**
 * Тонкая обёртка над `external`-функциями: отдельный объект нужен, чтобы `NativeFileDialog.show`
 * можно было безопасно перехватывать в тестах и не ловить `UnsatisfiedLinkError` в UI.
 */
internal object NativeFileDialogJni {
    external fun show(
        kind: Int,
        title: String,
        defaultExtension: String,
        suggestedName: String,
        filterLabels: Array<String>,
        filterPatterns: Array<String>,
    ): Array<String>?

    external fun abiVersion(): Int
}
