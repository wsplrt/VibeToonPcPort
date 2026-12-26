package com.vibetoon.desktop

/**
 * Быстрый пресет кисти — чип в панели: готовый [BrushPreset] плюс параметры смоука.
 *
 * Зачем отдельный тип поверх `BrushPreset`. `BrushPreset` описывает движок штриха
 * (размер, прозрачность, жёсткость, spacing, стабилизация, интерполяция, Taper), но не
 * описывает `Smudge`: перенос пигмента живёт в `SmudgeSettings` и считается на CPU, без
 * чтения слоя с GPU (`readback=0`). Быстрый пресет связывает оба набора в один чип, чтобы
 * «Smudge Soft» включал инструмент, кисть и перенос одним нажатием.
 *
 * @param id стабильный идентификатор (`ink`, `marker`, `user:<имя>`); попадает в журнал и отчёт
 * @param label подпись чипа
 * @param preset параметры движка штриха
 * @param smudge параметры смоука или null для «мажущих» пресетов без смоука
 * @param builtin встроенный (нельзя удалить) или пользовательский (из библиотеки `.vtbrush`)
 */
internal data class BrushQuickPreset(
    val id: String,
    val label: String,
    val preset: BrushPreset,
    val smudge: SmudgeSettings? = null,
    val builtin: Boolean = true,
) {
    /** Инструмент пресета: по нему панель переключает активный инструмент. */
    val tool: StudioTool get() = preset.tool

    /** Чип применяется к движку штриха, только если инструмент вообще рисует. */
    val paints: Boolean get() = preset.tool.isPainting
}

/**
 * Каталог быстрых пресетов кисти и правило «изменено вручную».
 *
 * Правило нужно, чтобы панель честно показывала состояние: выбрали «Ink» → правим размер
 * ползунком → чип помечается «изменено», а кнопка `Revert` возвращает ровно параметры
 * пресета. Сравнение идёт по **квантованному** пресету ([BrushPreset.quantized]): проценты и
 * десятые доли пикселя, как в `.vtbrush` и в QR. Иначе дрожание ползунка на тысячную
 * навсегда помечало бы пресет «испорченным» (та же ошибка, что была в журнале `[input]`).
 *
 * Пресеты — чистые данные, поэтому каталог и правило проверяются unit-тестом
 * [BrushQuickPresetsTest] без Compose и без нативной части.
 */
internal object BrushQuickPresets {

    /** Встроенные пресеты: порядок фиксирован — он же порядок чипов в панели. */
    val BUILTINS: List<BrushQuickPreset> = listOf(
        BrushQuickPreset(
            id = "ink",
            label = "Ink",
            preset = BrushPreset(
                name = "Ink pen",
                tool = StudioTool.BRUSH,
                diameter = 16f,
                opacity = 1f,
                hardness = 0.6f,
                spacing = 0.12f,
                stabilizer = false,
                stabilizerStrength = 0.65f,
                interpolation = StrokeInterpolation.OFF,
                taper = StrokeTaper(enabled = true, entryLength = 18f, exitLength = 18f),
                pressureSize = 0.55f,
                pressureOpacity = 0.35f,
            ),
        ),
        BrushQuickPreset(
            id = "ink-soft",
            label = "Ink Soft",
            preset = BrushPreset(
                name = "Ink soft",
                tool = StudioTool.BRUSH,
                diameter = 22f,
                opacity = 0.85f,
                hardness = 0.25f,
                spacing = 0.08f,
                stabilizer = true,
                stabilizerStrength = 0.45f,
                interpolation = StrokeInterpolation.SOFT,
                taper = StrokeTaper(enabled = true, entryLength = 24f, exitLength = 26f),
                pressureSize = 0.65f,
                pressureOpacity = 0.5f,
            ),
        ),
        BrushQuickPreset(
            id = "pencil",
            label = "Pencil",
            preset = BrushPreset(
                name = "Pencil",
                tool = StudioTool.BRUSH,
                diameter = 5f,
                opacity = 0.9f,
                hardness = 0.9f,
                spacing = 0.06f,
                stabilizer = true,
                stabilizerStrength = 0.3f,
                interpolation = StrokeInterpolation.OFF,
                taper = StrokeTaper(enabled = true, entryLength = 10f, exitLength = 12f),
                pressureSize = 0.8f,
                pressureOpacity = 0.45f,
            ),
        ),
        BrushQuickPreset(
            id = "marker",
            label = "Marker",
            preset = BrushPreset(
                name = "Marker",
                tool = StudioTool.MARKER,
                diameter = 28f,
                opacity = 0.9f,
                hardness = 0.95f,
                spacing = 0.1f,
                stabilizer = false,
                stabilizerStrength = 0.45f,
                interpolation = StrokeInterpolation.OFF,
                // Маркер не сужается: ровная кромка на входе и выходе.
                taper = StrokeTaper(enabled = false),
                pressureSize = 0.15f,
                pressureOpacity = 0.1f,
            ),
        ),
        BrushQuickPreset(
            id = "smudge-soft",
            label = "Smudge Soft",
            preset = BrushPreset(
                name = "Smudge soft",
                tool = StudioTool.SMUDGE,
                diameter = 40f,
                opacity = 1f,
                hardness = 0.3f,
                spacing = 0.1f,
                stabilizer = true,
                stabilizerStrength = 0.35f,
                interpolation = StrokeInterpolation.OFF,
                taper = StrokeTaper(enabled = false),
                pressureSize = 0.4f,
                pressureOpacity = 0.2f,
            ),
            smudge = SmudgeSettings.SOFT,
        ),
        BrushQuickPreset(
            id = "smudge-sharp",
            label = "Smudge Sharp",
            preset = BrushPreset(
                name = "Smudge sharp",
                tool = StudioTool.SMUDGE,
                diameter = 22f,
                opacity = 1f,
                hardness = 0.6f,
                spacing = 0.08f,
                stabilizer = false,
                stabilizerStrength = 0.65f,
                interpolation = StrokeInterpolation.OFF,
                taper = StrokeTaper(enabled = false),
                pressureSize = 0.5f,
                pressureOpacity = 0.2f,
            ),
            smudge = SmudgeSettings.SHARP,
        ),
        BrushQuickPreset(
            id = "eraser",
            label = "Eraser",
            preset = BrushPreset(
                name = "Eraser",
                tool = StudioTool.ERASER,
                diameter = 30f,
                opacity = 1f,
                hardness = 0.95f,
                spacing = 0.1f,
                stabilizer = false,
                stabilizerStrength = 0.65f,
                interpolation = StrokeInterpolation.OFF,
                taper = StrokeTaper(enabled = false),
                pressureSize = 0.35f,
                pressureOpacity = 0f,
            ),
        ),
    )

    /** Префикс идентификатора пользовательского пресета (из библиотеки `.vtbrush`). */
    const val USER_PREFIX = "user:"

    /** Сколько пользовательских чипов показываем: панель не должна уезжать в бесконечную ленту. */
    const val MAX_USER = 24

    /** Встроенные и пользовательские пресеты одним списком (пользовательские — после встроенных). */
    fun all(library: List<BrushPreset> = emptyList()): List<BrushQuickPreset> =
        BUILTINS + library.asSequence()
            .filter { it.name.isNotBlank() }
            .map(::fromLibrary)
            .distinctBy { it.id }
            .take(MAX_USER)
            .toList()

    /** Пресет из библиотеки `.vtbrush` как быстрый чип. */
    fun fromLibrary(preset: BrushPreset): BrushQuickPreset {
        val clean = preset.sanitized()
        return BrushQuickPreset(
            id = USER_PREFIX + clean.name.trim().lowercase(),
            label = clean.name.trim(),
            preset = clean,
            smudge = if (clean.tool == StudioTool.SMUDGE) SmudgeSettings() else null,
            builtin = false,
        )
    }

    fun byId(id: String, library: List<BrushPreset> = emptyList()): BrushQuickPreset? =
        all(library).firstOrNull { it.id == id }

    /**
     * Чем текущие параметры отличаются от пресета — для чипа «изменено вручную».
     *
     * Пустой список означает «параметры ровно пресетные». Возвращаются короткие подписи
     * полей, а не числа: панель показывает их в подсказке, а отчёт — в журнале.
     */
    fun differences(
        quick: BrushQuickPreset,
        current: BrushPreset,
        smudge: SmudgeSettings? = null,
    ): List<String> {
        val target = quick.preset.quantized()
        val now = current.quantized()
        val out = ArrayList<String>(6)
        if (now.tool != target.tool) out += "инструмент"
        if (now.diameter != target.diameter) out += "размер"
        if (now.opacity != target.opacity) out += "прозрачность"
        if (now.hardness != target.hardness) out += "жёсткость"
        if (now.spacing != target.spacing) out += "spacing"
        if (now.stabilizer != target.stabilizer || now.stabilizerStrength != target.stabilizerStrength) {
            out += "стабилизатор"
        }
        if (now.interpolation != target.interpolation) out += "сглаживание"
        if (now.taper != target.taper) out += "Taper"
        if (now.pressureSize != target.pressureSize || now.pressureOpacity != target.pressureOpacity) {
            out += "нажим"
        }
        val wantSmudge = quick.smudge
        if (wantSmudge != null) {
            val nowSmudge = (smudge ?: SmudgeSettings()).sanitized()
            val want = wantSmudge.sanitized()
            if (nowSmudge.strength != want.strength || nowSmudge.lengthPx != want.lengthPx ||
                nowSmudge.pressureInfluence != want.pressureInfluence
            ) {
                out += "смоук"
            }
        }
        return out
    }

    /** Правда ли, что параметры всё ещё ровно пресетные. */
    fun matches(quick: BrushQuickPreset, current: BrushPreset, smudge: SmudgeSettings? = null): Boolean =
        differences(quick, current, smudge).isEmpty()
}
