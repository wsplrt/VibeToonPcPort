package com.vibetoon.desktop

/**
 * Политика отрисовки во время перетаскивания и ресайза окна.
 *
 * Проблема, которую она решает: пока пользователь тянет рамку, Windows крутит модальный цикл
 * (`WM_ENTERSIZEMOVE`/`WM_SIZING`), окно меняет размер десятки раз в секунду. Полный путь
 * «ResizeBuffers + пересчёт сцены» на каждое такое изменение забивал поток рендера и картинка
 * «замерзала». Правильное поведение (как в DirectX Tool Kit / GLFW-примерах): во время жеста
 * только **пере-презентовать уже готовый кадр** (DXGI растягивает back buffer на клиентскую
 * область), а тяжёлый ресайз сделать один раз, когда размер устоялся.
 *
 * Дополнительно есть жёсткий потолок: даже если событий бесконечно много, полный кадр
 * делается не позже [MAX_DEFER_MILLIS] после начала жеста — зависнуть «на старом кадре» нельзя.
 */
internal object ResizeSmoothing {
    /** Сколько миллисекунд размер должен не меняться, чтобы считаться устоявшимся. */
    const val SETTLE_MILLIS = 120L

    /** Потолок откладывания: дольше этого кадр не обновляется только «растяжкой». */
    const val MAX_DEFER_MILLIS = 700L

    enum class Action {
        /** Обычный путь: ResizeBuffers (если нужно) и полный кадр. */
        RENDER,

        /** Жест идёт: пере-презентовать готовый кадр без ресайза и без пересчёта. */
        PRESENT_CACHED,

        /** Размер ещё «прыгает»: подождать, кадр не отбрасывать. */
        DEFER,
    }

    fun decide(
        nowNanos: Long,
        lastSizeChangeNanos: Long,
        gestureStartNanos: Long,
        interactiveUntilNanos: Long,
        presentMode: Boolean,
        hasFrame: Boolean,
        sizeChanged: Boolean,
    ): Action {
        val interactive = nowNanos < interactiveUntilNanos
        val gestureTooLong = gestureStartNanos > 0L &&
            millisBetween(gestureStartNanos, nowNanos) >= MAX_DEFER_MILLIS
        if (interactive) {
            if (gestureTooLong) return Action.RENDER
            // Пока окно двигают/тянут, полный кадр не нужен: пере-презентуем готовый.
            return if (presentMode && hasFrame) Action.PRESENT_CACHED else Action.DEFER
        }
        if (!sizeChanged) return Action.RENDER
        // Размер только что изменился и ещё не устоялся: подождём следующий WM_SIZE.
        if (millisBetween(lastSizeChangeNanos, nowNanos) < SETTLE_MILLIS) return Action.DEFER
        return Action.RENDER
    }

    fun millisBetween(fromNanos: Long, toNanos: Long): Long =
        if (fromNanos <= 0L) Long.MAX_VALUE / 2 else (toNanos - fromNanos) / 1_000_000L
}
