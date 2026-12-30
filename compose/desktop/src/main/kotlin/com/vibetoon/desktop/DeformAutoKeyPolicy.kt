package com.vibetoon.desktop

import kotlin.math.max

/**
 * Спринт 29, блок 1/2: авто-расстановка ключей деформации по правилам мобильного VibeToon.
 *
 * Порт `app/src/main/java/com/vibetoon/domain/anim/DeformAutoKey.kt` (VibeToon_app, ветка `main`)
 * на модель порта. В мобильном приложении деформер (сетка, точки Warp, пины) — **одно** анимируемое
 * свойство, и правила ключей там такие:
 *
 *  1. первая правка на кадре > 0, когда у деформера ещё нет ни одного ключа, сначала ставит ключ
 *     исходной (недеформированной) формы на кадре 0 — иначе единственный ключ держался бы на всех
 *     кадрах и анимации бы не было ([AutoKeyResult.baselineAtZero]);
 *  2. у уже анимированной деформации на кадре правки появляется ключ с текущим значением — форма
 *     на этом кадре фиксируется целиком, а не «наполовину интерполируется»;
 *  3. точка, которую правят впервые, получает прежнее значение на всех кадрах деформера и новое —
 *     на кадре правки;
 *  4. плавность новых ключей берётся у соседних, чтобы деформер не «рассыпался» по кривым.
 *
 * Перенос на порт: кадры деформера в порте хранят **целую сетку** (`EditPayloads.meshes/warps`),
 * поэтому правила 2–3 выражаются инвариантом «кадр правки получает ключ, остальные кадры
 * деформера сохраняют свои ключи», а правило 4 — тем, что профиль кривой и режим заполнения
 * берутся из [TimelineSettings] этого проекта, а не из нового значения по умолчанию.
 *
 * Дополнительно закрывается то, что в мобильном решалось общим кодом узлов: сетка на кадре правки
 * **выравнивается по размеру** существующих ключей ([AutoKeyResult.dimensionsAdjusted]) — смесь
 * сеток разной размерности `DeformGrid.blend` не смешивает (возвращает `this`), и без выравнивания
 * ключ «другой сетки» молча ломал бы интерполяцию.
 *
 * Обратная совместимость: политика ничего не удаляет. Старые проекты (sidecar v1 без payloads)
 * читаются как раньше — при первом жесте правило 1 просто добавит исходный ключ на кадре 0.
 */
internal data class AutoKeyResult(
    val settings: TimelineSettings,
    val payloads: EditPayloads,
    /** Кадры, получившие ключ помимо кадра правки (базовая форма, «вылеченные» кадры). */
    val addedFrames: List<Int> = emptyList(),
    /** Поставлен ли ключ исходной формы на кадре 0 по правилу 1. */
    val baselineAtZero: Boolean = false,
    /** Подогнана ли сетка правки под размерность существующих ключей (иначе `blend` бы не работал). */
    val dimensionsAdjusted: Boolean = false,
) {
    val changed: Boolean get() = addedFrames.isNotEmpty() || baselineAtZero || dimensionsAdjusted
}

internal object DeformAutoKeyPolicy {

    /** Кадры деформера: и по ключам, и по данным (повреждённый sidecar лечится, а не падает). */
    fun framesOf(settings: TimelineSettings, payloads: EditPayloads, kind: KeyKind): List<Int> {
        val keyFrames = settings.sortedKeys.filter { it.kind == kind }.map { it.frame }
        val dataFrames = when (kind) {
            KeyKind.MESH -> payloads.meshes.keys
            KeyKind.WARP -> payloads.warps.keys
            else -> emptySet<Int>()
        }
        return (keyFrames + dataFrames).filter { it >= 0 }.distinct().sorted()
    }

    /** Есть ли у деформера хотя бы один ключ (порт `DeformAutoKey.animated`). */
    fun animated(settings: TimelineSettings, payloads: EditPayloads, kind: KeyKind): Boolean =
        framesOf(settings, payloads, kind).isNotEmpty()

    /**
     * Ключ правки сетки с авто-расстановкой.
     *
     * @param edited сетка после жеста (в координатах кадра правки)
     * @return новые настройки/данные; если править нечего — исходные объекты без изменений
     */
    fun key(
        settings: TimelineSettings,
        payloads: EditPayloads,
        kind: KeyKind,
        frame: Int,
        edited: DeformGrid,
    ): AutoKeyResult {
        require(kind == KeyKind.MESH || kind == KeyKind.WARP) { "авто-ключи деформации только для MESH/WARP" }
        if (frame < 0) return AutoKeyResult(settings, payloads)

        val existing = framesOf(settings, payloads, kind)
        // Правило 4 + размерность: форма сетки у существующих ключей — образец для новой.
        val sample = existing.lastOrNull()?.let { gridAt(payloads, kind, it) }
        val aligned = if (sample != null && (sample.cols != edited.cols || sample.rows != edited.rows)) {
            alignTo(edited, sample.cols, sample.rows)
        } else {
            edited
        }
        val adjusted = aligned !== edited

        var nextSettings = settings.withKey(TimelineKey(frame, kind))
        var nextPayloads = payloads.withGrid(kind, frame, aligned)
        val added = ArrayList<Int>(2)

        // Правило 1: первая правка на кадре > 0 — исходная форма на кадре 0.
        var baseline = false
        if (existing.isEmpty() && frame > 0) {
            val identity = DeformGrid.template(aligned.cols, aligned.rows)
            nextSettings = nextSettings.withKey(TimelineKey(0, kind))
            nextPayloads = nextPayloads.withGrid(kind, 0, identity)
            added += 0
            baseline = true
        }

        // Правила 2–3: у анимированного деформера каждый его кадр остаётся ключом, а кадр правки
        // фиксирует форму целиком. Ключи без данных (старый/битый sidecar) восстанавливаем из
        // данных кадра — «ключ есть, значения нет» превращало бы деформер в тождественный.
        for (f in existing) {
            if (f == frame) continue
            if (gridAt(nextPayloads, kind, f) != null) continue
            val fallback = DeformAutoKeyPolicy.gridAt(payloads, kind, f) ?: DeformGrid.template(aligned.cols, aligned.rows)
            nextSettings = nextSettings.withKey(TimelineKey(f, kind))
            nextPayloads = nextPayloads.withGrid(kind, f, fallback)
            added += f
        }

        return AutoKeyResult(
            settings = nextSettings,
            payloads = nextPayloads,
            addedFrames = added.distinct().sorted(),
            baselineAtZero = baseline,
            dimensionsAdjusted = adjusted,
        )
    }

    /** Данные кадра без учёта кривых: для авто-ключей нужна именно записанная сетка. */
    private fun gridAt(payloads: EditPayloads, kind: KeyKind, frame: Int): DeformGrid? = when (kind) {
        KeyKind.MESH -> payloads.meshes[frame]
        KeyKind.WARP -> payloads.warps[frame]
        else -> null
    }

    /**
     * Пересэмплирование сетки под другую размерность по нормализованной позиции.
     *
     * Используется существующая математика [DeformGrid.warp]: значение берётся в узлах шаблона
     * целевой сетки, поэтому форма сохраняется, а не «обрезается». Если размерности совпали —
     * возвращается исходная сетка без копирования.
     */
    fun alignTo(grid: DeformGrid, cols: Int, rows: Int): DeformGrid {
        if (cols !in 2..DeformGrid.MAX_STEPS || rows !in 2..DeformGrid.MAX_STEPS) return grid
        if (grid.cols == cols && grid.rows == rows) return grid
        val target = DeformGrid.template(cols, rows)
        val nodes = ArrayList<DeformNode>(cols * rows)
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val base = target.templatePoint(col, row)
                val moved = grid.warp(base.x, base.y)
                nodes += DeformNode(col, row, moved.x - base.x, moved.y - base.y)
            }
        }
        return DeformGrid(cols, rows, nodes)
    }

    /** Сколько ключей деформера появится от правки — для статуса инструмента и тестов. */
    fun plannedFrames(settings: TimelineSettings, payloads: EditPayloads, kind: KeyKind, frame: Int): Set<Int> {
        val existing = framesOf(settings, payloads, kind).toSet()
        val out = HashSet<Int>(existing.size + 2)
        out += max(0, frame)
        if (existing.isEmpty() && frame > 0) out += 0
        out += existing
        return out
    }
}
