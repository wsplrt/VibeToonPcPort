package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 32.2: EDIT TOOLS — вёрстка в узком доке и диагностика «что держит EDT».
 *
 * Скриншот ручного теста (Win11 / GTX 1650): у кнопок `Transform`/`Mesh`/`Warp` подрезаны нижние
 * края подписей, а «Поворот» обрезан до «Пово» — ряд подрежимов делил строку с `pivot` и `Off`.
 * Второй пункт — не «лагает», а видно, на что уходит EDT: переключение инструмента, жест и
 * EDT-рисование оверлея пишутся в журнал с временем и дельтой readback/композитов.
 */
internal class Sprint32EditToolsLayoutTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun code(name: String): String? = desktopSrc?.resolve(name)
        ?.takeIf { Files.isRegularFile(it) }
        ?.let { Files.readString(it) }
        ?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
        ?.replace(Regex("//[^\\n]*"), "")

    // --- 1. вёрстка EDIT TOOLS --------------------------------------------------------------

    @Test
    fun toolButtonsShareWidthAndFitTheirLabels() {
        val rack = code("EditToolRack.kt") ?: return
        assertFalse(
            "width = 62.dp" in rack,
            "фиксированные 62 dp выталкивали третий столбец за край узкого дока",
        )
        assertTrue(
            "modifier = Modifier.weight(1f)" in rack,
            "кнопки делят ширину дока поровну",
        )
        val button = rack.substringAfter("private fun EditToolSlotButton(")
            .substringBefore("private fun ToolGlyph(")
        assertTrue("modifier: Modifier = Modifier" in button, "кнопка принимает Modifier от строки")
        assertTrue("height(52.dp)" in button, "52 dp хватает на глиф + подпись + хоткей (было 40 dp)")
        assertFalse("size(width = 62.dp" in button, "фиксированной ширины больше нет")
        assertTrue(
            "maxLines = 1" in button && "overflow = TextOverflow.Ellipsis" in button,
            "подпись Transform/Mesh/Warp не подрезается снизу и не рвётся",
        )
        assertTrue(
            "padding(vertical = 3.dp)" in button && "spacedBy(1.dp)" in button,
            "компактные отступы: содержимое укладывается в высоту кнопки",
        )
    }

    @Test
    fun subModeRowHasOwnLineSoRotateIsNotClipped() {
        val rack = code("EditToolRack.kt") ?: return
        val panel = rack.substringAfter("internal fun EditToolRackPanel(")
            .substringBefore("private fun EditModeChip(")
        assertTrue(
            "private fun EditModeChip(" in rack,
            "подрежимы рисуются чипом, который принимает Modifier (общий StudioChip — нет)",
        )
        assertTrue(
            "label = tool.label" in panel && "modifier = Modifier.weight(1f)," in panel,
            "Перемещение/Масштаб/Поворот делят ширину поровну",
        )
        assertFalse(
            "StudioChip(tool.label" in rack,
            "старый ряд с общим чипом больше не используется: он и обрезал «Поворот»",
        )
        // pivot и Off — отдельная строка: раньше они отнимали ширину у «Поворота».
        val pivotLine = panel.indexOf("label = \"pivot: ")
        val offLine = panel.indexOf("label = \"Off\"")
        val toolsRow = panel.indexOf("for (tool in EditToolSlot.TRANSFORM.tools)")
        assertTrue(toolsRow in 0 until pivotLine, "подрежимы идут до строки pivot")
        assertTrue(pivotLine < offLine, "pivot и Off стоят в одной строке друг с другом")
        val status = panel.substringAfter("EditToolRack.status(")
        assertTrue("overflow = TextOverflow.Ellipsis" in status, "длинный статус заканчивается многоточием")
    }

    // --- 2. диагностика: что держит EDT ------------------------------------------------------

    @Test
    fun toolSwitchAndGestureLogTheirEdtCost() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue(
            "VtLog.i(\"edit\", \"переключение инструмента " in preview,
            "переключение инструмента пишет время EDT",
        )
        // Шаблоны в исходнике экранируются: это строка-образец, а не шаблон теста.
        assertTrue(
            "жест \${tool?.name ?: \"?\"}: EDT \${elapsedMs} мс, readback-слоёв=+" in preview,
            "жест пишет время EDT и дельту readback слоёв",
        )
        assertTrue(
            "композитов=+\${composeCount - gestureComposesAtStart}" in preview,
            "жест пишет, сколько раз пересобирался композит (ловит двойной пересчёт)",
        )
        assertTrue(
            "EDT-рисование оверлея: " in preview && "avg " in preview && "max " in preview,
            "раз в окно пишется стоимость EDT-рисования оверлея",
        )
        assertTrue(
            "чтение=%.1f мс, растеризация=%.1f мс, readback-слоёв=+%d" in preview,
            "запекание пишет чтение/растеризацию/readback на жест",
        )
        assertTrue(
            "gestureReadbacksAtStart = runCatching { NativeSmoke.layerReadbacks(host) }" in preview,
            "снимок счётчика readback берётся на начало жеста",
        )
    }

    @Test
    fun hoverCursorIsThrottledInEditMode() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue(
            "internal const val HOVER_CURSOR_MIN_NANOS = 24_000_000L" in preview,
            "порог обновления курсора зафиксирован (~40 Гц)",
        )
        assertTrue(
            "if (now - lastHoverCursorNanos >= HOVER_CURSOR_MIN_NANOS)" in preview,
            "наведение в режиме правки не строит сцену и hit-test на каждое событие мыши",
        )
        val moved = preview.substringAfter("override fun mouseMoved(")
            .substringBefore("override fun mouseExited(")
        assertTrue("lastHoverCursorNanos = now" in moved, "порог применяется в обработчике движения")
        assertTrue("refreshEditCursor(e.x, e.y)" in moved, "курсор всё равно обновляется по порогу")
    }

    @Test
    fun perTickGesturePathHasNoSyncReadbackOrComposite() {
        val preview = code("RendererPreview.kt") ?: return
        val move = preview.substringAfter("private fun continueEditGesture(")
            .substringBefore("private fun finishEditGesture(")
        assertFalse("readLayerPixels" in move, "на тик движения нет синхронного layer-readback")
        assertFalse("refreshComposite" in move, "на тик движения нет пересбора композита")
        assertFalse("submitDeform" in move, "на тик движения нет постановки запекания")
        val release = preview.substringAfter("private fun finishEditGesture(")
            .substringBefore("private fun refreshDeformSource(")
        assertFalse("readLayerPixels" in release, "отпускание мыши не читает слой на EDT")
        assertTrue(
            "bakeDeform(" in release,
            "пиксели меняются на рабочем потоке (bakeDeform → submitDeform)",
        )
        val switch = preview.substringAfter("internal fun setEditTool(")
            .substringBefore("internal fun resetForNewDocument(")
        assertFalse("readLayerPixels" in switch, "переключение инструмента не читает слой на EDT")
        assertFalse("refreshComposite" in switch, "переключение инструмента не пересобирает композит на месте")
        assertEquals(
            1,
            Regex("refreshComposite\\(\"выход из режима правки\"\\)").findAll(preview).count(),
            "на выход из инструмента ровно один пересчёт композита",
        )
    }
}
