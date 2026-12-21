package com.vibetoon.desktop

import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.Path

/**
 * Единая система горячих клавиш (по образцу action-map из Godot InputMap и
 * keymap-профилей Krita/Blender: одно действие = одно имя, у действия может быть несколько
 * комбинаций, комбинации меняются и сбрасываются, профиль сохраняется в файл).
 *
 * Ключевые идеи:
 *  * действие описывается [ActionId], а не разбросанным `when (keyCode)` по обработчикам;
 *  * у действия есть **контекст** — глобальный, холст, таймлайн. Пока фокус в текстовом поле
 *    или открыт попап, срабатывают только действия, которым это разрешено;
 *  * привязки живут в [ShortcutRegistry], который умеет переназначение, сброс, поиск
 *    конфликтов и сохранение/загрузку JSON-профиля.
 */

/** Контекст, в котором действие имеет смысл. */
internal enum class ShortcutContext(val title: String) {
    GLOBAL("Глобальные"),
    CANVAS("Холст и кисти"),
    TIMELINE("Таймлайн"),
}

/** Комбинация: клавиша + модификаторы. */
internal data class KeyChord(
    val keyCode: Int,
    val ctrl: Boolean = false,
    val shift: Boolean = false,
    val alt: Boolean = false,
) {
    /** Текст для интерфейса: «Ctrl+Shift+Z». */
    fun display(): String = buildString {
        if (ctrl) append("Ctrl+")
        if (alt) append("Alt+")
        if (shift) append("Shift+")
        append(KeyEvent.getKeyText(keyCode).ifEmpty { "Key$keyCode" })
    }

    /** Компактная запись для профиля: `ctrl+shift+90`. */
    fun token(): String = buildString {
        if (ctrl) append("ctrl+")
        if (alt) append("alt+")
        if (shift) append("shift+")
        append(keyCode)
    }

    companion object {
        fun parse(token: String): KeyChord? {
            val parts = token.trim().lowercase().split('+').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return null
            val code = parts.last().toIntOrNull() ?: return null
            if (code <= 0) return null
            return KeyChord(
                keyCode = code,
                ctrl = parts.dropLast(1).contains("ctrl"),
                shift = parts.dropLast(1).contains("shift"),
                alt = parts.dropLast(1).contains("alt"),
            )
        }
    }
}

/**
 * Все действия редактора. [default] — комбинации «из коробки», [worksInText] — разрешено ли
 * действие, когда фокус в текстовом поле (иначе буквенные хоткеи съедали бы ввод).
 */
internal enum class ActionId(
    val context: ShortcutContext,
    val title: String,
    val default: List<KeyChord>,
    val worksInText: Boolean = false,
) {
    UNDO(ShortcutContext.GLOBAL, "Отменить", listOf(KeyChord(KeyEvent.VK_Z, ctrl = true)), worksInText = true),
    REDO(
        ShortcutContext.GLOBAL, "Повторить",
        listOf(KeyChord(KeyEvent.VK_Z, ctrl = true, shift = true), KeyChord(KeyEvent.VK_Y, ctrl = true)),
        worksInText = true,
    ),
    SAVE(ShortcutContext.GLOBAL, "Сохранить проект", listOf(KeyChord(KeyEvent.VK_S, ctrl = true)), worksInText = true),
    SAVE_AS(
        ShortcutContext.GLOBAL, "Сохранить как…",
        listOf(KeyChord(KeyEvent.VK_S, ctrl = true, shift = true)), worksInText = true,
    ),
    NEW_PROJECT(
        ShortcutContext.GLOBAL, "Новый проект",
        listOf(KeyChord(KeyEvent.VK_N, ctrl = true)), worksInText = true,
    ),
    OPEN_PSD(ShortcutContext.GLOBAL, "Открыть PSD", listOf(KeyChord(KeyEvent.VK_O, ctrl = true)), worksInText = true),
    SETTINGS(
        ShortcutContext.GLOBAL, "Настройки",
        listOf(KeyChord(KeyEvent.VK_COMMA, ctrl = true)), worksInText = true,
    ),
    RESET_VIEW(ShortcutContext.GLOBAL, "Сбросить вид", listOf(KeyChord(KeyEvent.VK_0, ctrl = true))),
    HELP(ShortcutContext.GLOBAL, "Справка по клавишам", listOf(KeyChord(KeyEvent.VK_F1))),
    TOOL_BRUSH(ShortcutContext.CANVAS, "Кисть", listOf(KeyChord(KeyEvent.VK_B))),
    TOOL_MARKER(ShortcutContext.CANVAS, "Маркер", listOf(KeyChord(KeyEvent.VK_M))),
    TOOL_ERASER(ShortcutContext.CANVAS, "Ластик", listOf(KeyChord(KeyEvent.VK_E))),
    TOOL_EYEDROPPER(ShortcutContext.CANVAS, "Пипетка", listOf(KeyChord(KeyEvent.VK_I))),
    TOOL_HAND(ShortcutContext.CANVAS, "Рука", listOf(KeyChord(KeyEvent.VK_H))),
    TOOL_ZOOM(ShortcutContext.CANVAS, "Лупа", listOf(KeyChord(KeyEvent.VK_Z))),
    CANCEL_TOOL(ShortcutContext.CANVAS, "Выйти из инструмента", listOf(KeyChord(KeyEvent.VK_ESCAPE))),
    BRUSH_SMALLER(
        ShortcutContext.CANVAS, "Кисть меньше",
        listOf(KeyChord(KeyEvent.VK_OPEN_BRACKET), KeyChord(KeyEvent.VK_OPEN_BRACKET, shift = true)),
    ),
    BRUSH_LARGER(
        ShortcutContext.CANVAS, "Кисть больше",
        listOf(KeyChord(KeyEvent.VK_CLOSE_BRACKET), KeyChord(KeyEvent.VK_CLOSE_BRACKET, shift = true)),
    ),
    ZOOM_IN(
        ShortcutContext.CANVAS, "Приблизить",
        listOf(
            KeyChord(KeyEvent.VK_EQUALS), KeyChord(KeyEvent.VK_PLUS),
            KeyChord(KeyEvent.VK_ADD), KeyChord(KeyEvent.VK_EQUALS, shift = true),
        ),
    ),
    ZOOM_OUT(
        ShortcutContext.CANVAS, "Отдалить",
        listOf(KeyChord(KeyEvent.VK_MINUS), KeyChord(KeyEvent.VK_SUBTRACT)),
    ),
    PLAY_TOGGLE(ShortcutContext.TIMELINE, "Воспроизведение", listOf(KeyChord(KeyEvent.VK_SPACE))),
    HOLD_FRAME(ShortcutContext.TIMELINE, "Продлить кадр", listOf(KeyChord(KeyEvent.VK_F5))),
    FRAME_PREV(ShortcutContext.TIMELINE, "Кадр назад", listOf(KeyChord(KeyEvent.VK_LEFT))),
    FRAME_NEXT(ShortcutContext.TIMELINE, "Кадр вперёд", listOf(KeyChord(KeyEvent.VK_RIGHT))),
    ;

    companion object {
        /** Быстрый поиск по единственной комбинации (для таблицы конфликтов). */
        fun byName(name: String): ActionId? = entries.firstOrNull { it.name == name }
    }
}

/**
 * Реестр привязок. Не знает ничего про AWT-обработчики: маршрутизация — отдельный шаг
 * ([resolve]), поэтому логику легко покрыть unit-тестами.
 */
internal class ShortcutRegistry(private val profilePath: Path? = defaultProfilePath()) {
    private val overrides = LinkedHashMap<ActionId, List<KeyChord>>()

    /**
     * Что у кого отобрали при переназначении: действие → комбинации, снятые с него.
     * Нужно, чтобы «Сброс» возвращал хоткей прежнему владельцу, а не оставлял действие
     * без клавиши навсегда (раньше после сброса Space не возвращался к воспроизведению).
     */
    private val removedBy = LinkedHashMap<ActionId, MutableList<KeyChord>>()

    fun chords(action: ActionId): List<KeyChord> = overrides[action] ?: action.default

    fun isCustomized(action: ActionId): Boolean = overrides.containsKey(action)

    /** Полностью заменяет комбинации действия. Пустой список = действие без клавиши. */
    fun assign(action: ActionId, chords: List<KeyChord>) {
        require(chords.isEmpty() || chords.all { it.keyCode > 0 }) { "пустая комбинация" }
        if (chords.isEmpty()) overrides[action] = emptyList() else overrides[action] = chords.distinct()
        // Одна комбинация не может принадлежать двум действиям: у нового владельца
        // отбираем конфликтующий chord, иначе маршрутизация станет неоднозначной.
        // Отбор не молчит: иначе у пользователя «пропадал» хоткей другого действия без следа.
        val taken = overrides[action].orEmpty().toSet()
        for (other in ActionId.entries) {
            if (other == action) continue
            val current = chords(other)
            if (current.none { it in taken }) continue
            val cleaned = current.filterNot { it in taken }
            overrides[other] = cleaned
            removedBy.getOrPut(other) { mutableListOf() }.addAll(current.filter { it in taken })
            val stolen = current.filter { it in taken }.joinToString(", ") { it.display() }
            VtLog.i(
                "keys",
                "привязка ${action.name} (${action.title}) забрала $stolen у ${other.name} " +
                    if (cleaned.isEmpty()) "— у действия не осталось клавиши" else "— осталось ${cleaned.size}",
            )
        }
    }

    /** Добавляет комбинацию к действию (второй способ запуска, как в Blender). */
    fun add(action: ActionId, chord: KeyChord) {
        val current = chords(action).toMutableList()
        if (current.contains(chord)) return
        current.add(chord)
        assign(action, current)
    }

    /** Возвращает действие к комбинациям по умолчанию и отдаёт назад отобранные у других. */
    fun reset(action: ActionId) {
        overrides.remove(action)
        restoreTakenChords()
    }

    fun resetAll() {
        overrides.clear()
        removedBy.clear()
    }

    /**
     * Возвращает комбинации их прежним владельцам, если они всё ещё свободны.
     * Вызывается после сброса: без этого «Сброс» у переназначенного действия оставлял
     * другое действие вообще без клавиши.
     */
    private fun restoreTakenChords() {
        if (removedBy.isEmpty()) return
        val pending = removedBy.entries.toList()
        removedBy.clear()
        for ((owner, chordsRemoved) in pending) {
            val free = chordsRemoved.filter { chord -> ActionId.entries.none { it != owner && chords(it).contains(chord) } }
            if (free.isEmpty()) continue
            val merged = (chords(owner) + free).distinct()
            if (merged == owner.default) overrides.remove(owner) else overrides[owner] = merged
        }
    }

    /** Действие для комбинации. [active] — контексты, доступные прямо сейчас. */
    fun actionFor(chord: KeyChord, active: Set<ShortcutContext>): ActionId? {
        // Порядок: сначала контекстные действия (холст/таймлайн), затем глобальные —
        // так «Space» в таймлайне не перебивает глобальные биндинги и наоборот.
        val ordered = ActionId.entries.sortedBy {
            when (it.context) {
                ShortcutContext.GLOBAL -> 1
                else -> 0
            }
        }
        return ordered.firstOrNull { it.context in active && chords(it).contains(chord) }
    }

    /**
     * Маршрутизация нажатия.
     *
     * @param inTextField фокус в текстовом поле: работают только [ActionId.worksInText];
     * @param popupOpen открыт попап/меню: остаются только глобальные действия;
     * @param timelineActive доступен ли контекст таймлайна.
     */
    fun resolve(
        chord: KeyChord,
        inTextField: Boolean = false,
        popupOpen: Boolean = false,
        timelineActive: Boolean = true,
    ): ActionId? {
        val active = buildSet {
            add(ShortcutContext.CANVAS)
            if (timelineActive) add(ShortcutContext.TIMELINE)
            add(ShortcutContext.GLOBAL)
        }
        val action = actionFor(chord, active) ?: return null
        if (inTextField && !action.worksInText) return null
        if (popupOpen && action.context != ShortcutContext.GLOBAL) return null
        return action
    }

    /**
     * Комбинации, которые достались двум действиям.
     *
     * [actionFor] возвращает только одно действие на комбинацию, поэтому второе фактически
     * недостижимо — и это надо показывать, а не молча терять. Дубли внутри и между контекстами
     * равнозначны: приоритет контекста решает, кто выиграет, но проигравший хоткей мёртв.
     */
    fun conflicts(): List<Pair<ActionId, ActionId>> = shadowed().map { it.second to it.third }

    /**
     * Кто перекрывает кого: (комбинация, выигравшее действие, недостижимое действие).
     * В норме список пуст: [assign] разводит конфликты при переназначении и загрузке профиля.
     */
    fun shadowed(): List<Triple<KeyChord, ActionId, ActionId>> {
        val seen = HashMap<KeyChord, ActionId>()
        val result = mutableListOf<Triple<KeyChord, ActionId, ActionId>>()
        for (action in ActionId.entries) {
            for (chord in chords(action)) {
                val owner = seen.putIfAbsent(chord, action)
                if (owner != null && owner != action) result += Triple(chord, owner, action)
            }
        }
        return result
    }

    /** Короткая строка состояния профиля для лога и окна горячих клавиш. */
    fun profileSummary(): String {
        val conflicts = shadowed()
        val custom = overrides.size
        val disabled = ActionId.entries.count { chords(it).isEmpty() }
        val text = "профиль: действий ${ActionId.entries.size}, перенастроено $custom"
        return buildString {
            append(text)
            if (disabled > 0) append(", без клавиши $disabled")
            if (conflicts.isNotEmpty()) {
                append(", конфликтов ${conflicts.size}: ")
                append(conflicts.joinToString("; ") { "${it.first.display()} → ${it.second.name}/${it.third.name}" })
            }
        }
    }

    // ---- профиль ---------------------------------------------------------

    fun toJson(): String {
        val custom = overrides.entries.toList()
        return buildString {
            appendLine("{")
            appendLine("  \"version\": 1,")
            appendLine("  \"profile\": \"vibetoon\",")
            appendLine("  \"bindings\": {")
            custom.forEachIndexed { index, (action, chords) ->
                val list = chords.joinToString(", ") { "\"${it.token()}\"" }
                append("    \"${action.name}\": [$list]")
                if (index != custom.lastIndex) append(',')
                appendLine()
            }
            appendLine("  }")
            appendLine("}")
        }
    }

    /**
     * Загружает профиль; возвращает число применённых привязок.
     *
     * Мусор игнорируется, но **не стирает** текущие привязки: раньше здесь сразу шёл
     * `overrides.clear()`, и обрезанный/пустой файл профиля (например, после падения
     * посреди записи) превращал все хоткеи в «не работают», а пользователь видел только
     * «загружено 0». Теперь профиль применяется только если из текста реально разобрано
     * хотя бы одно действие, и каждая привязка проходит через [assign] — так конфликты
     * разводятся по тем же правилам, что и при ручном переназначении.
     */
    fun loadJson(text: String): Int {
        val actionPattern = Regex("\"([A-Za-z_]+)\"\\s*:\\s*\\[([^\\]]*)\\]")
        val parsed = LinkedHashMap<ActionId, List<KeyChord>>()
        for (match in actionPattern.findAll(text)) {
            val action = ActionId.byName(match.groupValues[1]) ?: continue
            val tokens = Regex("\"([^\"]*)\"").findAll(match.groupValues[2]).map { it.groupValues[1] }
            parsed[action] = tokens.mapNotNull { KeyChord.parse(it) }.toList()
        }
        if (parsed.isEmpty()) {
            VtLog.w("keys", "профиль горячих клавиш пуст или не разобран — оставляю текущие привязки")
            return 0
        }
        overrides.clear()
        for ((action, chords) in parsed) assign(action, chords)
        VtLog.i("keys", "профиль загружен: ${parsed.size} привязок; ${profileSummary()}")
        return parsed.size
    }

    /**
     * Сохраняет профиль атомарно: сначала временный файл, затем переименование.
     *
     * Прямая запись поверх профиля опасна: если приложение упадёт посреди записи, останется
     * обрезанный JSON, и после перезапуска пользователь получит «все хоткеи слетели».
     */
    fun save(): Boolean {
        val path = profilePath ?: return false
        return runCatching {
            path.parent?.let { Files.createDirectories(it) }
            val temp = path.resolveSibling(path.fileName.toString() + ".tmp")
            Files.writeString(temp, toJson())
            runCatching {
                Files.move(
                    temp, path,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            }.recoverCatching {
                // Некоторые файловые системы не умеют ATOMIC_MOVE поверх существующего файла.
                Files.move(temp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }.getOrThrow()
            VtLog.i("keys", "профиль горячих клавиш сохранён: ${profileSummary()}")
            true
        }.onFailure { VtLog.w("keys", "профиль горячих клавиш не сохранён: ${it.message}") }
            .getOrDefault(false)
    }

    fun load(): Int {
        val path = profilePath ?: return 0
        if (!Files.exists(path)) return 0
        return runCatching { loadJson(Files.readString(path)) }
            .onFailure { VtLog.w("keys", "профиль горячих клавиш не прочитан: ${it.message}") }
            .getOrDefault(0)
    }

    companion object {
        fun defaultProfilePath(): Path =
            Path.of(System.getProperty("user.home") ?: ".", ".vibetoon", "shortcuts.json")
    }
}
