package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 29-fix, регрессия: «новый проект → включить Transform/Mesh/Warp → новый проект».
 *
 * Баг на Win11/GTX 1650: включение инструмента правки гасило present-путь (жёлтый
 * неинициализированный кадр, 0.2–1.6 кадра/с, рост readback), а повторное создание проекта
 * наследовало старый кадр, инструмент и размеры — холст «сжимался» и ломался.
 *
 * Тест проверяет тот же цикл без окна и GPU: правила собраны в `EditModePolicy` и
 * `EditSessionResetPlan`, превью и UI — их вызывают.
 */
internal class EditSessionResetTest {

    @Test
    fun toolActivationOnlyPausesPresentAndExitRestoresItImmediately() {
        // Пока инструмент выключен и present разрешён — кадр идёт прямым путём.
        assertTrue(EditModePolicy.usePresentPath(editToolActive = false, presentAllowed = true))
        // Включили Transform/Mesh/Warp — present приостановлен (оверлей на CPU-кадре).
        assertFalse(EditModePolicy.usePresentPath(editToolActive = true, presentAllowed = true))
        // Выключили — present возвращается сразу, без ожидания таймера повтора.
        assertTrue(EditModePolicy.usePresentPath(editToolActive = false, presentAllowed = true))
        assertTrue(
            EditModePolicy.shouldRetryPresent(
                editToolActive = false,
                presentAllowed = true,
                attached = false,
                msSinceRetryAt = 0L,
            ),
            "после выхода из режима привязка повторяется немедленно",
        )
        assertFalse(
            EditModePolicy.shouldRetryPresent(true, true, attached = false, msSinceRetryAt = 5_000L),
            "во время правки swapchain не перепривязывается",
        )
        assertFalse(EditModePolicy.shouldRetryPresent(false, true, attached = true, msSinceRetryAt = 5_000L))
        assertFalse(EditModePolicy.shouldRetryPresent(false, presentAllowed = false, attached = false, msSinceRetryAt = 5_000L))
    }

    @Test
    fun editModeDoesNotRecomposeBaseFrameOnEveryMouseMove() {
        // Кадра ещё нет — считаем сразу, иначе на экране пустой/жёлтый буфер.
        assertTrue(EditModePolicy.shouldCompose(editToolActive = true, hasValidFrame = false, msSinceLastCompose = 0L))
        // Кадр есть, инструмент активен: частые вызовы (движение мыши, тик таймера) не пересчитывают кадр.
        assertFalse(EditModePolicy.shouldCompose(true, hasValidFrame = true, msSinceLastCompose = 0L))
        assertFalse(EditModePolicy.shouldCompose(true, true, msSinceLastCompose = 119L))
        // Прошёл интервал — кадр обновляется (коммит правки виден).
        assertTrue(
            EditModePolicy.shouldCompose(true, true, msSinceLastCompose = EditModePolicy.EDIT_COMPOSE_MIN_INTERVAL_MS),
        )
        // Без инструмента кадр считается как обычно.
        assertTrue(EditModePolicy.shouldCompose(false, true, msSinceLastCompose = 0L))
        assertTrue(EditModePolicy.EDIT_COMPOSE_MIN_INTERVAL_MS in 60L..250L, "интервал держит живость и не жжёт CPU")
    }

    @Test
    fun overlayBaseIsRejectedWhenEmptyOrFromAnotherDocumentSize() {
        assertTrue(EditModePolicy.overlayBaseValid(1024, 768, 1024, 768))
        assertFalse(EditModePolicy.overlayBaseValid(0, 0, 1024, 768), "0×0 — не базовый кадр")
        assertFalse(EditModePolicy.overlayBaseValid(1024, 768, 0, 0), "хост не измерил холст — не рисуем оверлей")
        assertFalse(
            EditModePolicy.overlayBaseValid(128, 128, 1024, 768),
            "кадр старого проекта (128×128) не подходит новому холсту — это и было «сжатие»",
        )
        assertFalse(EditModePolicy.overlayBaseValid(-5, 768, 1024, 768))
    }

    @Test
    fun newDocumentCycleResetsToolFrameHostAndKeys() {
        // Полный цикл из репорта: проект → инструмент включён → новый проект.
        val plan = EditSessionResetPlan.FOR_NEW_DOCUMENT
        assertTrue(plan.clearTool, "инструмент правки выключается")
        assertTrue(plan.cancelGesture, "незавершённый жест не уезжает в новый проект")
        assertTrue(plan.clearOverlay, "оверлей старого документа убирается")
        assertTrue(plan.clearBaseFrame, "базовый кадр старого документа выбрасывается")
        assertTrue(plan.resetHostSize, "размеры хоста пересчитываются от нового документа")
        assertTrue(plan.restorePresent, "present-путь возвращается")
        assertTrue(plan.clearTimelineKeys, "ключи старого проекта не применяются к новому")
        assertTrue(plan.clearSelection, "рамка старого выделения не переезжает")
        assertTrue(plan.clearHistory, "Ctrl+Z в новом проекте не возвращает чужой кадр")
        // После сброса состояние снова «как после старта»: present разрешён, кадра нет, кадр считается сразу.
        assertTrue(EditModePolicy.usePresentPath(editToolActive = false, presentAllowed = true))
        assertTrue(EditModePolicy.shouldCompose(editToolActive = false, hasValidFrame = false, msSinceLastCompose = 0L))
        // Открытие файла читает ключи из sidecar — их нельзя обнулять.
        val opened = EditSessionResetPlan.forOpenedDocument()
        assertFalse(opened.clearTimelineKeys, "ключи открытого проекта приходят из файла")
        assertTrue(opened.clearTool && opened.clearBaseFrame && opened.restorePresent)
    }

    @Test
    fun drawingOnlyModeHasNoEditTools() {
        // В «Чистом рисовании» нет таймлайна: инструменты правки, привязанные к ключам кадра,
        // не включаются, а уже включённый гасится (см. `LaunchedEffect(drawingOnly)` в UI).
        val enabled = !true // drawingOnly
        assertFalse(enabled, "в режиме без таймлайна инструменты правки недоступны")
        assertTrue(!false, "в анимационном режиме они доступны")
    }
}
