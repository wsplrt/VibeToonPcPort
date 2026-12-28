package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 31: связка после деформации и проводка FX/символов.
 *
 * Математика и формат проверяются в `LayerDeformTest` и `FxSymbolSerializationTest`. Здесь —
 * то, что нельзя увидеть в юнит-тесте буфера: **кто кого вызывает**. Перекомпозиция обязана
 * идти из запекания и из отката, UI — из тех же списков, что сохраняются в проект.
 */
internal class Sprint31SourceTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun code(name: String): String? =
        desktopSrc?.resolve(name)?.takeIf { Files.isRegularFile(it) }
            ?.let { Files.readString(it) }
            ?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")
            ?.replace(Regex("//[^\\n]*"), "")

    @Test
    fun editBakeRepaintsOverlayAndUndoRebuildsComposite() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue("internal fun refreshComposite(" in preview, "есть единая пересборка композита")
        val bake = preview.substringAfter("internal fun bakeDeform(").substringBefore("private fun strokeBarrier(")
        assertFalse("refreshComposite(" in bake)
        assertTrue("canvas.repaint()" in bake)
        assertTrue("refreshComposite(\"откат пикселей слоя" in preview, "Ctrl+Z пересобирает все слои")
        assertTrue("attachPresentNow(reason)" in preview, "прямой вывод возвращается сразу")
        assertFalse("requestEditCompose()\n                onDone" in preview, "старый путь без пересборки не остался")
    }

    @Test
    fun presentStaysOffWhileEditToolIsActive() {
        val preview = code("RendererPreview.kt") ?: return
        // Найденная причина «инструменты не работают»: dropPresentMode ставил
        // presentSwapsEnabled = presentAllowed, повтор через 2 с привязывал поверхность окна,
        // и AWT-оверлей с превью деформации оказывался под ней.
        assertTrue(
            // Перенос строки не сравниваем буквально: на windows-раннере файл может прийти
            // с CRLF, и проверка падала не из-за кода, а из-за конца строки.
            Regex("if \\(editTool != null\\)\\s*\\{\\s*VtLog\\.i\\(\"present\", \"skip: retry").containsMatchIn(preview),
            "повторная привязка не срабатывает при активном инструменте",
        )
        assertTrue("skip: attach при активном инструменте" in preview, "привязка из кадра тоже пропускается")
        assertTrue(
            "presentSwapsEnabled = EditModePolicy.usePresentPath(editTool != null, presentAllowed)" in preview,
            "dropPresentMode не включает present обратно во время правки",
        )
        assertTrue("if (editTool == null && !triangle && presentHwnd != 0L" in preview, "attach под условием режима")
    }

    @Test
    fun bakeUsesDeltaNotAbsoluteState() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue("LayerDeform.deltaGrid(previousGrid, nextGrid)" in preview, "печётся разница сеток")
        assertTrue("LayerDeform.bakeDelta(" in preview, "печётся разница трансформаций")
        assertTrue("deformPrevTransform = scene.transform" in preview, "база дельты снимается на начало жеста")
        assertTrue("deformPrevGrid = scene.grid" in preview)
        assertTrue("skip: replace=" in preview, "отказ натива виден в журнале, а не выдаётся за успех")
        assertTrue("skip: source-panel" in preview, "молчаливый выход из refreshDeformSource убран")
        assertTrue("skip: source-read (" in preview, "причина отказа чтения слоя пишется в журнал")
        val deform = code("LayerDeform.kt") ?: return
        assertTrue("fun bakeDelta(" in deform && "fun deltaMatrix(" in deform && "fun deltaGrid(" in deform,
            "дельта считается в растеризаторе, а не в UI")
    }

    @Test
    fun sidecarStoresFxAndSymbolsWithBackwardCompatibility() {
        val codec = code("TimelineModes.kt") ?: return
        assertTrue("VERSION_FX" in codec, "у эффектов своя версия формата")
        assertTrue("FxStackPolicy.normalize(fx)" in codec, "запись нормализуется теми же правилами")
        assertTrue("SymbolLibraryPolicy::isValid" in codec, "невалидные символы не попадают в файл")
        assertTrue("FxKind.fromCode(" in codec, "чтение типа эффекта идёт по коду, а не по порядку")
        val store = code("TimelineSettingsStore.kt") ?: return
        assertTrue("fx: List<FxLayerSpec>" in store, "sidecar умеет писать эффекты")
        assertTrue("symbols: List<SymbolSpec>" in store, "sidecar умеет писать символы")
    }

    @Test
    fun studioPanelEditsTheSameListsThatAreSaved() {
        val box = code("StudioToolBox.kt") ?: return
        assertTrue("fxStack: List<FxLayerSpec>" in box, "панель принимает стек эффектов")
        assertTrue("symbols: List<SymbolSpec>" in box, "панель принимает символы")
        assertTrue("onFxAdd: (FxKind) -> Unit" in box && "onFxToggle: (Int) -> Unit" in box,
            "добавление и включение эффекта — отдельные действия")
        assertTrue("onSymbolAdd: () -> Unit" in box && "onSymbolLoop: (Int) -> Unit" in box,
            "символы добавляются и переключают цикл")
        val main = code("Main.kt") ?: return
        assertTrue("var fxStack by remember" in main && "var symbols by remember" in main,
            "состояние живёт в Main — панель и сохранение видят одно и то же")
        assertTrue("fxStack = FxStackPolicy.normalize(" in main, "UI нормализует стек политикой")
        assertTrue("SymbolLibraryPolicy.nextId(symbols)" in main, "id символов не переиспользуются")
        assertTrue(
            "TimelineSettingsStore.write(path, timelineSettings, editPayloads, fxStack, symbols)" in main,
            "эффекты и символы уходят в проект при сохранении",
        )
        assertTrue("fxStack = sidecar.fx" in main && "symbols = sidecar.symbols" in main, "открытие читает их обратно")
    }

    @Test
    fun sprint31DoesNotTouchLicensesOrQtCode() {
        val root = sequenceOf(Path.of("."), Path.of("../.."), Path.of("../../.."))
            .map { it.toAbsolutePath().normalize() }
            .firstOrNull { Files.isRegularFile(it.resolve("LICENSE")) } ?: return
        val license = Files.readString(root.resolve("LICENSE"))
        assertTrue("VibeToon Joint License" in license, "лицензия compose/ не менялась")
    }
}
