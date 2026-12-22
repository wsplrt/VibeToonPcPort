package com.vibetoon.desktop

/**
 * Что делать с активным штрихом, когда окно теряет фокус.
 *
 * Образец — Krita (`KisShortcutMatcher::lostFocusEvent` → `forceEndRunningShortcut`): при
 * уходе фокуса незавершённое долгое действие **завершается**, а не откатывается. Пользователь
 * уже нарисовал часть мазка, и терять её из-за Alt+Tab нельзя; откат допустим только по
 * явной отмене (Esc/жест отмены).
 *
 * Наш прежний код обрабатывал потерю фокуса только для меню и текстовых полей, поэтому
 * штрих, начатый перед переключением окна, «висел» до срабатывания сторожа залипшего штриха
 * (и до этого момента каждая отмена отклонялась как «штрих не завершён»).
 */
internal enum class FocusLossStrokeAction {
    /** Делать нечего: штриха нет или он уже завершается. */
    NONE,

    /** Отправить обычный UP в последней известной точке — мазок останется в истории. */
    FINISH,
}

/**
 * Решение по состоянию штриха.
 *
 * @param strokeDown перо/кнопка всё ещё «нажаты» с точки зрения превью;
 * @param finishing штрих уже завершается (UP отправлен, ждём воркер).
 */
internal fun focusLossStrokeAction(strokeDown: Boolean, finishing: Boolean): FocusLossStrokeAction =
    if (strokeDown && !finishing) FocusLossStrokeAction.FINISH else FocusLossStrokeAction.NONE
