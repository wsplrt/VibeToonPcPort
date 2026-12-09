package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path

/**
 * Библиотека пресетов кистей на диске: один `.vtbrush` на пресет.
 *
 * Отдельный файл на пресет (а не общий индекс) выбран намеренно: пресет можно унести в
 * переписку, положить в репозиторий или отдать через QR, не трогая остальную библиотеку.
 * Каталог по умолчанию — `~/.vibetoon/brushes`; тесты создают свой во временной папке.
 */
internal class BrushPresetStore(val directory: Path) {
    /** Пресеты в стабильном порядке: сначала сохранённые, потом по имени файла. */
    fun list(): List<BrushPreset> {
        if (!Files.isDirectory(directory)) return emptyList()
        val files = try {
            Files.list(directory).use { stream ->
                stream.filter { Files.isRegularFile(it) }
                    .filter { it.fileName.toString().endsWith(".${BrushPresetFormat.EXTENSION}") }
                    .sorted()
                    .toList()
            }
        } catch (_: Throwable) {
            return emptyList()
        }
        return files.mapNotNull { path ->
            when (val result = BrushPresetFormat.read(path)) {
                is BrushPresetResult.Ok -> result.preset
                is BrushPresetResult.Error -> null   // битый файл не должен ломать панель
            }
        }
    }

    fun save(preset: BrushPreset): BrushPresetResult {
        val clean = preset.sanitized()
        return BrushPresetFormat.write(directory.resolve(BrushPresetFormat.fileNameFor(clean)), clean)
    }

    fun delete(preset: BrushPreset): Boolean = try {
        Files.deleteIfExists(directory.resolve(BrushPresetFormat.fileNameFor(preset)))
    } catch (_: Throwable) {
        false
    }

    fun export(preset: BrushPreset, target: Path): BrushPresetResult = BrushPresetFormat.write(target, preset)

    fun import(source: Path): BrushPresetResult = when (val result = BrushPresetFormat.read(source)) {
        is BrushPresetResult.Ok -> {
            // Импорт сразу кладёт пресет в библиотеку: его видно в панели без второго шага.
            when (val saved = save(result.preset)) {
                is BrushPresetResult.Error -> result
                is BrushPresetResult.Ok -> BrushPresetResult.Ok(result.preset, result.warnings + saved.warnings)
            }
        }
        is BrushPresetResult.Error -> result
    }

    companion object {
        fun defaultDirectory(): Path = Path.of(System.getProperty("user.home") ?: ".", ".vibetoon", "brushes")
    }
}

/**
 * Состояние конструктора кистей: текущий пресет плюс история правок.
 *
 * Undo/Redo работает поверх неизменяемых пресетов: каждая правка — новый экземпляр, поэтому
 * историю можно хранить простым стеком и не бояться, что кто-то поправит пресет «на месте».
 * Стек ограничен, чтобы долгая сессия не росла бесконечно.
 */
internal class BrushLabState(initial: BrushPreset = BrushPreset(), private val limit: Int = DEFAULT_LIMIT) {
    var current: BrushPreset = initial.quantized()
        private set

    private val undoStack = ArrayDeque<BrushPreset>()
    private val redoStack = ArrayDeque<BrushPreset>()

    init {
        require(limit > 0) { "limit must be positive" }
    }

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()
    val undoDepth: Int get() = undoStack.size
    val redoDepth: Int get() = redoStack.size

    /**
     * Применяет правку. Возвращает true, если пресет действительно изменился:
     * панель по этому флагу перерисовывает предпросмотр.
     */
    fun edit(block: (BrushPreset) -> BrushPreset): Boolean {
        val next = block(current).quantized()
        if (next == current) return false
        undoStack.addLast(current)
        while (undoStack.size > limit) undoStack.removeFirst()
        redoStack.clear()
        current = next
        return true
    }

    /** Заменяет пресет целиком (выбор из библиотеки, импорт). Тоже шаг истории. */
    fun replace(preset: BrushPreset): Boolean = edit { preset }

    fun undo(): Boolean {
        val previous = undoStack.removeLastOrNull() ?: return false
        redoStack.addLast(current)
        while (redoStack.size > limit) redoStack.removeFirst()
        current = previous
        return true
    }

    fun redo(): Boolean {
        val next = redoStack.removeLastOrNull() ?: return false
        undoStack.addLast(current)
        while (undoStack.size > limit) undoStack.removeFirst()
        current = next
        return true
    }

    /** Сброс истории: например, после сохранения пресета в библиотеку. */
    fun clearHistory() {
        undoStack.clear()
        redoStack.clear()
    }

    /** Текущий пресет глазами движка: радиус, интерполяция и Taper одним пакетом. */
    fun strokeRadius(): Float = current.radius

    companion object {
        const val DEFAULT_LIMIT = 64
    }
}
