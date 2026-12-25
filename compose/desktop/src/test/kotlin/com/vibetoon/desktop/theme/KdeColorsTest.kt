package com.vibetoon.desktop.theme

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class KdeColorsTest {
    @Test fun readsRealFrappeTokens() {
        val p = KdeColors.loadResource()
        assertEquals(KdeColors.Rgb(41, 44, 60), p.rgb("Colors:Window", "BackgroundNormal"))
        assertEquals(KdeColors.Rgb(198, 208, 245), p.rgb("Colors:Window", "ForegroundNormal"))
        assertEquals(KdeColors.Rgb(140, 170, 238), p.rgb("Colors:Selection", "BackgroundNormal"))
        assertEquals(KdeColors.Rgb(17, 17, 27), p.rgb("Colors:Selection", "ForegroundNormal"))
        assertEquals(KdeColors.Rgb(231, 130, 132), p.rgb("Colors:Window", "ForegroundNegative"))
    }
    @Test fun whitespaceCommentsAndSections() {
        val p = KdeColors.parse("\uFEFF# comment\r\n[Colors:Window]\r\nBackgroundNormal =  1, 2, 255\r\n; comment\r\n[General]\r\nName=x\r\n")
        assertEquals(KdeColors.Rgb(1, 2, 255), p.rgb("Colors:Window", "BackgroundNormal"))
        assertFailsWith<IllegalArgumentException> { p.rgb("Colors:Window", "Missing") }
    }
    @Test fun malformedMissingAndDuplicateFail() {
        assertFailsWith<IllegalArgumentException> { KdeColors.parse("x=1") }
        assertFailsWith<IllegalArgumentException> { KdeColors.parse("[A]\nk=1\nk=2") }
        for (bad in listOf("1,2", "-1,2,3", "1,2,256", "1,x,3", "1,2,3,4")) {
            assertFailsWith<IllegalArgumentException> { KdeColors.parse("[A]\nk=$bad").rgb("A", "k") }
        }
    }
}
