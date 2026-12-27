package com.vibetoon.desktop

/**
 * Маршрутизация `Ctrl+Z` / `Ctrl+Y` между двумя историями (sprint 28).
 *
 * В приложении две независимые истории и это правильно: пиксели штрихов отменяет нативный
 * `StrokePatchHistory` (байтовые патчи слоя), а параметры рамки/сетки — [EditHistory]. Плохо
 * было другое: горячая клавиша знала только про штрихи, поэтому «подвинул рамку, нажал Ctrl+Z»
 * отменяло предыдущий мазок, а не правку.
 *
 * Здесь одна точка правды с **явными правилами приоритета** (см. [decide]) и короткая причина
 * в каждое решение — её пишем в лог с троттлингом, чтобы разбор жалоб «отменилось не то» был
 * делом одной строки, а не раскопок.
 *
 * Правила (в порядке проверки):
 *  1. инструмент правки активен, и есть что отменять в параметрах → `PARAMS`;
 *  2. правка параметров была **позже** последнего штриха → `PARAMS`;
 *  3. есть что отменять в штрихах → `STROKE`;
 *  4. остались только параметры → `PARAMS`;
 *  5. отменять нечего → `null` (горячая клавиша ничего не делает и не пишет «ничего не нажато»).
 *
 * Почему так, а не «всегда сначала штрихи»: человек, который только что тянул ручку, ждёт
 * отмены именно этой правки. И наоборот: после мазка первым отменяется мазок, даже если рамку
 * двигали до него.
 */
internal enum class UndoStack { STROKE, PARAMS }

internal enum class UndoReason(val text: String) {
    EDIT_MODE("активен инструмент правки"),
    PARAMS_NEWER("правка параметров свежее штриха"),
    STROKE_NEWER("штрих свежее правок параметров"),
    PARAMS_ONLY("есть только правки параметров"),
    STROKE_ONLY("есть только штрихи"),
    NOTHING("нечего отменять"),
}

internal data class UndoDecision(val stack: UndoStack, val reason: UndoReason)

internal class UndoRouter(private val clock: () -> Long = System::currentTimeMillis) {

    private var editMode = false
    private var lastParamAtMs = 0L
    private var lastStrokeAtMs = 0L
    private var paramEdits = 0
    private var strokeEdits = 0

    val editingParameters: Boolean get() = editMode

    fun noteEditMode(active: Boolean) {
        editMode = active
    }

    /** Пользователь отпустил ручку/узел: правка параметров стала самой свежей. */
    fun noteParamCommit() {
        lastParamAtMs = clock()
        paramEdits += 1
    }

    /** Завершён штрих (пиксельная правка слоя). */
    fun noteStrokeCommit() {
        lastStrokeAtMs = clock()
        strokeEdits += 1
    }

    fun reset() {
        editMode = false
        lastParamAtMs = 0L
        lastStrokeAtMs = 0L
        paramEdits = 0
        strokeEdits = 0
    }

    /**
     * Какая история должна обработать `Ctrl+Z`/`Ctrl+Y`.
     *
     * @param canUndoStroke есть ли что отменять/повторять в истории штрихов
     * @param canUndoParams есть ли что отменять/повторять в [EditHistory]
     */
    fun decide(canUndoStroke: Boolean, canUndoParams: Boolean): UndoDecision? = when {
        !canUndoStroke && !canUndoParams -> null
        editMode && canUndoParams -> UndoDecision(UndoStack.PARAMS, UndoReason.EDIT_MODE)
        canUndoParams && paramEdits > 0 && lastParamAtMs >= lastStrokeAtMs ->
            UndoDecision(UndoStack.PARAMS, UndoReason.PARAMS_NEWER)
        canUndoStroke -> UndoDecision(
            UndoStack.STROKE,
            if (strokeEdits > 0 && lastStrokeAtMs > 0L) UndoReason.STROKE_NEWER else UndoReason.STROKE_ONLY,
        )
        else -> UndoDecision(UndoStack.PARAMS, UndoReason.PARAMS_ONLY)
    }

    /** Текст причины для журнала: одинаковый для тестов и для лога приложения. */
    fun describe(decision: UndoDecision?, undo: Boolean): String {
        val action = if (undo) "отмена" else "повтор"
        if (decision == null) return "$action: ${UndoReason.NOTHING.text}"
        val where = if (decision.stack == UndoStack.STROKE) "штрихи" else "параметры"
        return "$action → $where (${decision.reason.text})"
    }
}

/**
 * Троттлинг записей о маршрутизации.
 *
 * `Ctrl+Z` жмут сериями, и «одна строка на нажатие» превращает журнал в мусор. Пишем только
 * смену решения или то же решение не чаще, чем раз в [minIntervalMs].
 */
internal class UndoDecisionLog(
    private val minIntervalMs: Long = 1_500L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private var lastText: String? = null
    private var lastAtMs = 0L

    fun shouldLog(text: String): Boolean {
        val now = clock()
        if (text == lastText && now - lastAtMs < minIntervalMs) return false
        lastText = text
        lastAtMs = now
        return true
    }

    fun reset() {
        lastText = null
        lastAtMs = 0L
    }
}
