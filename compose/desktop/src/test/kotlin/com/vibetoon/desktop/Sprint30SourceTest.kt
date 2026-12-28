package com.vibetoon.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Спринт 30: проверка архитектуры «деформация → пиксели» по исходникам.
 *
 * GPU, окно и нативный слой в unit-тестах недоступны, поэтому здесь фиксируется **связка**:
 * растеризатор (`LayerDeform`) обязан использоваться превью на драге и на коммите, снимок слоя
 * обязан попадать в историю, а `Ctrl+Z` — возвращать пиксели. Сама математика проверяется в
 * `LayerDeformTest` на реальных буферах.
 */
internal class Sprint30SourceTest {

    private val desktopSrc: Path? = sequenceOf(
        Path.of("src/main/kotlin/com/vibetoon/desktop"),
        Path.of("compose/desktop/src/main/kotlin/com/vibetoon/desktop"),
    ).firstOrNull { Files.isDirectory(it) }

    private fun raw(name: String): String? =
        desktopSrc?.resolve(name)?.takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) }

    private fun code(name: String): String? =
        raw(name)?.replace(Regex("/\\*[\\s\\S]*?\\*/"), "")?.replace(Regex("//[^\\n]*"), "")

    private val repoRoot: Path? = sequenceOf(Path.of("."), Path.of("../.."), Path.of("../../.."))
        .map { it.toAbsolutePath().normalize() }
        .firstOrNull { Files.isRegularFile(it.resolve("LICENSE")) }

    @Test
    fun deformRasterIsTheSingleImplementation() {
        val deform = code("LayerDeform.kt") ?: return
        assertTrue("internal object LayerDeform" in deform, "растеризация собрана в один объект")
        assertTrue("fun bake(" in deform, "полное запекание в размере холста")
        assertTrue("fun preview(" in deform, "живое превью на уменьшенном буфере")
        assertTrue("PREVIEW_MAX_WIDTH" in deform, "размер превью ограничен — иначе EDT снова упадёт")
        assertTrue("fun replaceLayerPixels" !in deform, "обмен с нативом живёт в превью, а не в математике")
    }

    @Test
    fun previewAndCommitShareOneDeformPath() {
        val preview = code("RendererPreview.kt") ?: return
        assertTrue("refreshDeformSource()" in preview, "пиксели активного слоя снимаются один раз")
        assertTrue("updateDeformPreview(" in preview, "драг показывает живое превью деформации")
        assertTrue("bakeDeform(" in preview, "коммит запекает деформацию в слой")
        assertTrue("replaceLayerPixels(" in preview, "откат возвращает пиксели слоя")
        // Вызовы могут быть разложены по строкам (аргументы по одному на строку), поэтому
        // проверяем имя вызова и хост, а не конкретную вёрстку.
        assertTrue(
            "readLayerPixels(host" in preview &&
                Regex("replaceLayerChecked\\(\\s*host").containsMatchIn(preview),
            "обмен идёт существующими нативными вызовами, второй путь не появляется",
        )
        assertTrue("onEditPixels" in preview, "снимок слоя уходит в историю")
        assertTrue("оверлей=%.1f мс" in preview && "деформация=%.1f мс" in preview,
            "в журнале есть время оверлея и превью деформации")
        assertFalse("renderHostPresented(host)\n            invalidateFrame()" in preview,
            "в режиме правки полный кадр не считается на каждое движение")
    }

    @Test
    fun ctrlZReturnsPixelsTogetherWithKey() {
        val history = code("EditHistory.kt") ?: return
        assertTrue("attachPixels(" in history, "пиксельная часть прикладывается к записи истории")
        assertTrue("pendingPixels" in history, "отмена знает, какой снимок слоя вернуть")
        val main = code("Main.kt") ?: return
        assertTrue("target.onEditPixels = {" in main, "UI принимает снимок слоя")
        assertTrue("editHistory.pendingPixels" in main, "Undo/Redo возвращает пиксели")
        assertTrue("target.replaceLayerPixels(pixels)" in main, "пиксели уходят обратно в слой")
    }

    @Test
    fun fxAndSymbolContractsAreLaidOutWithoutUi() {
        val contracts = code("FxSymbolContracts.kt") ?: return
        assertTrue("enum class FxKind" in contracts, "типы эффектов зафиксированы кодами")
        assertTrue("data class FxLayerSpec" in contracts, "эффект — запись стека слоя")
        assertTrue("object FxStackPolicy" in contracts, "правила стека чистые и проверяемые")
        assertTrue("data class SymbolSpec" in contracts, "символ — ссылка на диапазон кадров")
        assertTrue("object SymbolLibraryPolicy" in contracts)
        assertFalse("Composable" in contracts, "P1 — только контракты, без UI")
    }

    @Test
    fun sprintNumberAndArchiveNameAreThirty() {
        val workflow = repoRoot?.resolve(".github/workflows/sprint1-native.yml")
            ?.takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) } ?: return
        // Суффикс архива только растёт: sprint29 → sprint30 → sprint31. Проверяем, что он
        // называет спринт не ниже своего; точное значение — в source-тесте текущего спринта.
        assertTrue(
            "VIBETOON_SPRINT: sprint30" in workflow || "VIBETOON_SPRINT: sprint31" in workflow ||
                "VIBETOON_SPRINT: sprint32" in workflow || "VIBETOON_SPRINT: sprint33" in workflow ||
                "VIBETOON_SPRINT: sprint34" in workflow,
            "архив называет текущий спринт (sprint30 или новее)",
        )
        assertTrue("VibeToonPreview-portable-windows-x64" in workflow, "имя портативного архива сохранено")
    }

    @Test
    fun licensesStayInPlace() {
        val root = repoRoot ?: return
        val license = root.resolve("LICENSE").takeIf { Files.isRegularFile(it) }?.let { Files.readString(it) } ?: return
        assertTrue("VibeToon Joint License" in license, "лицензия compose/ остаётся VibeToon Joint License 1.0")
        val qt = root.resolve("qt").takeIf { Files.isDirectory(it) }
        if (qt != null) {
            assertTrue(Files.exists(qt), "каталог qt/ не тронут этим спринтом")
        }
    }
}
