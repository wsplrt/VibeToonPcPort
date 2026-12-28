package com.vibetoon.desktop

/**
 * Инструменты выделения и деформации (sprint 27).
 *
 * Отдельный перечень, а не новые значения [StudioTool]: набор кистей участвует в нативном
 * конвейере штриха и в сохранённых сессиях (`SessionStateCodec` VTS2), и добавление туда
 * нерисуночных инструментов сломало бы совместимость ради косметики. Здесь — надстройка:
 * она переиспользует курсоры ([ToolCursorPolicy]), геометрию ([SelectionModel],
 * [TransformFrame], [DeformGrid]) и историю ([EditHistory]), но не трогает формат сессий.
 */
internal enum class EditTool(val label: String, val glyph: CursorGlyph, val mode: TransformMode?) {
    SELECT_RECT("Выделение рамкой", CursorGlyph.MARQUEE, null),
    SELECT_LASSO("Выделение лассо", CursorGlyph.CROSSHAIR, null),
    MOVE("Перемещение", CursorGlyph.MOVE, TransformMode.MOVE),
    SCALE("Масштаб", CursorGlyph.SCALE, TransformMode.SCALE),
    ROTATE("Поворот", CursorGlyph.ROTATE, TransformMode.ROTATE),
    MESH("Сетка", CursorGlyph.NODE, null),
    WARP("Деформация", CursorGlyph.NODE, null),
    ;

    /** Рисует ли инструмент, а не выделяет/деформирует. */
    val isSelection: Boolean get() = this == SELECT_RECT || this == SELECT_LASSO

    /** Тип ключа, к которому привязываются правки инструмента. */
    val keyKind: KeyKind?
        get() = when (this) {
            MOVE, SCALE, ROTATE -> KeyKind.TRANSFORM
            MESH -> KeyKind.MESH
            WARP -> KeyKind.WARP
            SELECT_RECT, SELECT_LASSO -> null
        }

    companion object {
        fun fromLetter(letter: Char): EditTool? = when (letter.lowercaseChar()) {
            'q' -> SELECT_RECT
            'w' -> SELECT_LASSO
            'v' -> MOVE
            'x' -> SCALE
            'r' -> ROTATE
            'g' -> MESH
            'f' -> WARP
            else -> null
        }
    }
}

/**
 * Курсор инструмента правки: та же политика DPI/зума, что у кистей, но без привязки к диаметру
 * кисти — размер рамки не должен зависеть от толщины пера.
 */
internal object EditToolCursors {

    fun spec(tool: EditTool, zoom: Float = 1f, dpiScale: Float = 1f): ToolCursorSpec =
        ToolCursorPolicy.specForGlyph(tool.glyph, zoom, dpiScale)

    /**
     * Спринт 33: курсор инструмента правки — стандартная системная стрелка.
     *
     * Свои нарисованные курсоры у `Transform`/`Mesh`/`Warp` убраны (см. [EditCursorPolicy]):
     * форма действия читается по ручке/узлу, а указатель остаётся системным.
     */
    fun cursor(@Suppress("UNUSED_PARAMETER") tool: EditTool,
               @Suppress("UNUSED_PARAMETER") zoom: Float = 1f,
               @Suppress("UNUSED_PARAMETER") dpiScale: Float = 1f): java.awt.Cursor =
        EditCursorPolicy.systemCursor()
}

/**
 * Результат одного шага правки — то, что UI применяет за один вызов.
 *
 * Держим вместе настройки, данные и подпись для истории: «ключ записан, но не попал в
 * `Undo`» (или наоборот) становится невозможно, потому что это один объект.
 */
internal data class EditStep(
    val label: String,
    val settings: TimelineSettings,
    val payloads: EditPayloads,
    /** Состояние сетки/рамки, которое видит пользователь после шага. */
    val selection: Selection = Selection.NONE,
    val transform: TransformState = TransformState.IDENTITY,
    /**
     * Sprint 29: кадр, на котором сделана правка.
     *
     * Нужен авто-ключам деформации (`DeformAutoKeyPolicy`): правило «первая правка на кадре > 0
     * ставит исходную форму на кадр 0» зависит именно от кадра, а не от подписи шага.
     */
    val frame: Int = 0,
)

/**
 * Сборка шагов правки поверх готовых частей.
 *
 * Всё, что делает UI при отпускании пера/мыши, проходит здесь: коммит выделения →
 * привязка к ключу кадра → правка сетки при необходимости. Никакого второго пути записи
 * ключей нет, поэтому `sortedKeys`, sidecar и `Undo` всегда согласованы.
 */
internal object EditPipeline {

    /**
     * Шаг трансформации: параметры рамки становятся ключом `TRANSFORM` на кадре [frame].
     */
    fun commitTransform(
        settings: TimelineSettings,
        payloads: EditPayloads,
        frame: Int,
        state: TransformState,
        selection: Selection,
    ): EditStep {
        val (nextSettings, nextPayloads) = EditKeyBinding.bindTransform(settings, frame, payloads, state)
        return EditStep(
            label = "Transform @ $frame",
            settings = nextSettings,
            payloads = nextPayloads,
            selection = selection,
            transform = state,
            frame = frame,
        )
    }

    /**
     * Шаг сетки: узел [col]×[row] сдвинут на ([dx], [dy]) в нормализованных координатах.
     * Ключ `MESH`/`WARP` создаётся или обновляется существующим upsert.
     */
    fun commitNode(
        settings: TimelineSettings,
        payloads: EditPayloads,
        frame: Int,
        kind: KeyKind,
        grid: DeformGrid,
        col: Int,
        row: Int,
        dx: Float,
        dy: Float,
        selection: Selection = Selection.NONE,
    ): EditStep {
        val edited = grid.withNode(col, row, dx, dy)
        val (nextSettings, nextPayloads) = EditKeyBinding.bindGrid(settings, frame, payloads, kind, edited)
        return EditStep(
            label = "${if (kind == KeyKind.MESH) "Mesh" else "Warp"} @ $frame",
            settings = nextSettings,
            payloads = nextPayloads,
            selection = selection,
            frame = frame,
        )
    }

    /**
     * Шаг сетки целиком (Sprint 29, инструмент `Warp`).
     *
     * `Warp` двигает все узлы в радиусе влияния, поэтому коммитится сетка, а не один узел.
     * Ключ `MESH`/`WARP` пишется тем же upsert, что и `commitNode`, — второй путь записи ключей
     * не появляется, sidecar/`Undo` остаются согласованными.
     */
    fun commitGrid(
        settings: TimelineSettings,
        payloads: EditPayloads,
        frame: Int,
        kind: KeyKind,
        grid: DeformGrid,
        selection: Selection = Selection.NONE,
    ): EditStep {
        val (nextSettings, nextPayloads) = EditKeyBinding.bindGrid(settings, frame, payloads, kind, grid)
        return EditStep(
            label = "${if (kind == KeyKind.MESH) "Mesh" else "Warp"} (локально) @ $frame",
            settings = nextSettings,
            payloads = nextPayloads,
            selection = selection,
            frame = frame,
        )
    }

    /** Сетка кадра для показа/редактирования: с учётом интерполяции [GapFillMode]. */
    fun gridFor(
        settings: TimelineSettings,
        payloads: EditPayloads,
        frame: Int,
        kind: KeyKind,
    ): DeformGrid = EditKeyBinding.gridAt(settings, frame, payloads, kind) ?: templateFor(kind)

    /**
     * Сетка по умолчанию для инструмента.
     *
     * Sprint 29-fix: `Warp` работает на канонной решётке 4×4 (`WARP_LATTICE_STEPS`),
     * а не на 3×3 от `Mesh`. Раньше `Warp` показывал 3×3 и «локальная деформация» двигала три
     * узла вместо шестнадцати — инструмент выглядел неработающим.
     */
    fun templateFor(kind: KeyKind): DeformGrid = when (kind) {
        KeyKind.WARP -> DeformGrid.template(WARP_LATTICE_STEPS, WARP_LATTICE_STEPS)
        else -> DeformGrid.template()
    }

    /** Параметры рамки на кадре — то, что показывает панель и применяет композитор. */
    fun transformFor(settings: TimelineSettings, payloads: EditPayloads, frame: Int): TransformState =
        EditKeyBinding.transformAt(settings, frame, payloads) ?: TransformState.IDENTITY
}
