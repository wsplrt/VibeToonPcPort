package com.vibetoon.desktop

/**
 * Спринт 29-fix: политика режима правки и сброса после смены документа.
 *
 * Почему это отдельный чистый модуль: баг воспроизводился только на железе (Win11/GTX 1650), а
 * причины — арифметика и состояния, которые можно проверить без окна:
 *
 *  1. включение `Transform`/`Mesh`/`Warp` гасило present-путь (`presentSwapsEnabled = false`) и
 *     оставляло окно на «пустом» кадре — отсюда жёлтый неинициализированный буфер, а каждый
 *     последующий кадр шёл полным CPU-путём (0.2–1.6 кадра/с и рост readback);
 *  2. создание нового проекта поверх старого не сбрасывало ни инструмент правки, ни базовый кадр,
 *     ни размеры хоста — новый документ наследовал старый кадр и «схлопывался» (`0×0`/рассинхрон).
 *
 * Здесь зафиксированы два правила, которые проверяются тестом `EditSessionResetTest`:
 *  * **present-путь не гасится на время правки без нужды**: если инструмент выключен и present
 *    разрешён, кадр идёт прямым путём; включение инструмента только *приостанавливает* привязку,
 *    а снятие инструмента восстанавливает её сразу, без ожидания таймера повтора;
 *  * **смена документа — полный сброс**: инструмент, жест, оверлей, базовый кадр, размеры хоста,
 *    ключи и выделение старого проекта не переезжают в новый.
 */
internal object EditModePolicy {

    /**
     * Минимальный интервал пересчёта базового кадра при активном инструменте правки.
     *
     * Оверлей рамки/сетки живёт на AWT-слое и перерисовывается `canvas.repaint()` — базовый кадр
     * при этом трогать не нужно. Без ограничения каждое движение мыши и каждый тик таймера
     * заказывали полную CPU-композицию с readback (это и давало 0.2–1.6 кадра/с).
     */
    const val EDIT_COMPOSE_MIN_INTERVAL_MS = 120L

    /** Идёт ли кадр прямым (present) путём. */
    fun usePresentPath(editToolActive: Boolean, presentAllowed: Boolean): Boolean = !editToolActive && presentAllowed

    /**
     * Нужно ли считать новый базовый кадр.
     *
     * Без валидного кадра считаем сразу (иначе на экране остался бы предыдущий/пустой буфер),
     * дальше — не чаще [EDIT_COMPOSE_MIN_INTERVAL_MS].
     */
    fun shouldCompose(editToolActive: Boolean, hasValidFrame: Boolean, msSinceLastCompose: Long): Boolean {
        if (!hasValidFrame) return true
        if (!editToolActive) return true
        return msSinceLastCompose >= EDIT_COMPOSE_MIN_INTERVAL_MS
    }

    /**
     * Нужно ли прямо сейчас повторить привязку present-поверхности.
     *
     * Снятие инструмента правки не ждёт таймера повтора: иначе пользователь продолжает видеть
     * CPU-кадр секундами после выхода из режима.
     */
    fun shouldRetryPresent(
        editToolActive: Boolean,
        presentAllowed: Boolean,
        attached: Boolean,
        msSinceRetryAt: Long,
    ): Boolean {
        if (!presentAllowed || attached) return false
        if (editToolActive) return false
        return msSinceRetryAt >= 0L
    }

    /**
     * Валиден ли базовый кадр для оверлея: непустой и совпадает по размеру с холстом хоста.
     *
     * Именно рассинхрон размеров давал «сжатый» холст после смены проекта: оверлей рисовался на
     * кадре прошлого документа.
     */
    fun overlayBaseValid(frameWidth: Int, frameHeight: Int, hostWidth: Int, hostHeight: Int): Boolean {
        if (frameWidth <= 0 || frameHeight <= 0) return false
        if (hostWidth <= 0 || hostHeight <= 0) return false
        return frameWidth == hostWidth && frameHeight == hostHeight
    }
}

/**
 * План сброса при смене документа (новый проект, открытие проекта/PSD).
 *
 * Значения не «на всякий случай»: каждое поле закрывает конкретный симптом из отчёта.
 */
internal data class EditSessionResetPlan(
    /** Инструмент правки выключается — иначе новый документ стартует в режиме правки. */
    val clearTool: Boolean = true,
    /** Жест/перетаскивание отменяется: незавершённый шаг не должен уехать в ключи нового проекта. */
    val cancelGesture: Boolean = true,
    /** Оверлей (hover, живая сетка, выделение-черновик) очищается. */
    val clearOverlay: Boolean = true,
    /** Базовый кадр старого документа выбрасывается — иначе новый рисуется «поверх» старого. */
    val clearBaseFrame: Boolean = true,
    /** Размеры хоста сбрасываются: следующий кадр считается от нового документа, не от старого. */
    val resetHostSize: Boolean = true,
    /** Present-путь возвращается, если он разрешён: после сброса кадр снова идёт напрямую. */
    val restorePresent: Boolean = true,
    /** Ключи/настройки таймлайна старого проекта не переезжают в новый. */
    val clearTimelineKeys: Boolean = true,
    /** Выделение старого документа сбрасывается (рамка нового проекта начинается с пустой). */
    val clearSelection: Boolean = true,
    /** История правок очищается: `Ctrl+Z` в новом проекте не должен возвращать чужой кадр. */
    val clearHistory: Boolean = true,
) {
    companion object {
        val FOR_NEW_DOCUMENT = EditSessionResetPlan()

        /** Открытие чужого файла (проект/PSD): ключи читаются из sidecar, поэтому не сбрасываются. */
        fun forOpenedDocument(): EditSessionResetPlan = FOR_NEW_DOCUMENT.copy(clearTimelineKeys = false)
    }
}
