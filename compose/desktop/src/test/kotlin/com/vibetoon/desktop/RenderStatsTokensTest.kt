package com.vibetoon.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Разбор диагностики кадра. Формат строки задаёт `DesktopRenderHost::frameStats`; тест ловит
 * переименование токена, иначе смоук молча перестал бы видеть счётчики кальки и прогрева.
 */
class RenderStatsTokensTest {
    private val line = "слоёв=3 отсечено=0 калька=2 групп=1/плоско=2 регион=786432(полностью) полных=17 " +
        "по области=3 только-вывод=9 readback=0 layer-readback=0 history-readback=0 snapshot-poll=1 " +
        "штрих-readback=0 кэш-слоя=4 промах-кэша=1 чужой-поток=0 без-Undo=0 калька-вывод=12 " +
        "калька-полных=5 подготовка=180 us прогрев=4200 us present=88 ресурсы-слоёв=4096/8192 KiB frame=2100 us"

    @Test fun readsPlainTokens() {
        assertEquals(17L, RenderStatsTokens.long(line, "полных"))
        assertEquals(3L, RenderStatsTokens.long(line, "по области"))
        assertEquals(0L, RenderStatsTokens.long(line, "штрих-readback"))
        assertEquals(180L, RenderStatsTokens.long(line, "подготовка"))
        assertEquals(4200L, RenderStatsTokens.long(line, "прогрев"))
    }

    @Test fun readsFullRedrawCauses() {
        // Sprint 23: блок причин полного кадра. `полных=` не должен «съесть» его значение,
        // а причины разбираются по именам, а не по порядку.
        val withCauses = line.replace(
            "frame=2100 us",
            "живой-забор=0 живой-оттисков=0 полных-причин=force:2/новый:0/кадр:34/область:1 frame=2100 us",
        )
        assertEquals(17L, RenderStatsTokens.long(withCauses, "полных"), "«полных» читается как раньше")
        assertEquals(2L, RenderStatsTokens.fullRedrawCause(withCauses, "force"))
        assertEquals(0L, RenderStatsTokens.fullRedrawCause(withCauses, "новый"))
        assertEquals(34L, RenderStatsTokens.fullRedrawCause(withCauses, "кадр"))
        assertEquals(1L, RenderStatsTokens.fullRedrawCause(withCauses, "область"))
        assertNull(RenderStatsTokens.fullRedrawCause(withCauses, "нет-такой"), "неизвестная причина — null")
        assertNull(RenderStatsTokens.fullRedrawCause(line, "кадр"), "без блока причин — null, а не ноль")
        assertNull(RenderStatsTokens.fullRedrawCause(withCauses, ""), "пустое имя причины")
    }

    @Test fun distinguishesPrefixTokens() {
        // `калька` не должен съесть значение `калька-вывод`/`калька-полных`.
        assertEquals(2L, RenderStatsTokens.long(line, "калька"))
        assertEquals(12L, RenderStatsTokens.long(line, "калька-вывод"))
        assertEquals(5L, RenderStatsTokens.long(line, "калька-полных"))
    }

    @Test fun missingTokenIsNullNotZero() {
        assertNull(RenderStatsTokens.long(line, "нет-такого"))
        assertNull(RenderStatsTokens.long("", "полных"))
        assertNull(RenderStatsTokens.long(line, ""))
        // Токен без числа — тоже «нет данных», а не ноль.
        assertNull(RenderStatsTokens.long("полных= систем", "полных"))
    }

    @Test fun wholeRegionMarker() {
        assertTrue(RenderStatsTokens.fullRedraw(line))
        assertFalse(RenderStatsTokens.fullRedraw(line.replace("(полностью)", "(частично)")))
    }
}
