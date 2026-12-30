package com.vibetoon.desktop

import com.vibetoon.desktop.composite.FlatRgbaCompositor
import com.vibetoon.nativebridge.LayerInfo
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import kotlin.math.roundToInt

/** Working editable session model for multi-layer, multi-frame interactive desktop drawing.
 * Pure CPU/JVM logic; GPU textures are synchronized by the render worker on RendererPreview. */
/**
 * Какая из двух историй отменится следующей. Штрихи и правки таймлайна живут в разных
 * стеках, но `Ctrl+Z` обязан идти по общей хронологии — иначе изменение кадров
 * «не отменялось».
 */
internal enum class HistoryTarget { STROKES, TIMELINE }

internal class EditableSessionModel(
    val documentId: String,
    val canvasWidth: Int,
    val canvasHeight: Int,
    val compositeCanvas: Boolean,
    initialLayers: List<LayerEntry>,
    /** Layer ids the native PSD reader observed as pass-through folders (feature bit 16). */
    passThroughLayers: Set<Int> = emptySet(),
    /**
     * Бюджет рабочих пикселей (RGBA8) для этой сессии.
     *
     * Раньше это была константа 256 МиБ, и большой PSD (79 слоёв, 4800x7000) грузился
     * «на треть»: бюджет заканчивался на ~34 слоях, остальные оставались без пикселей.
     * Теперь бюджет считается от физической памяти машины, а константа осталась нижней
     * границей и значением для тестов.
     */
    pixelBudgetOverride: Long? = null,
) {
    /** Immutable, normalized FX stack shared by preview and export on the render worker. */
    @Volatile private var fxStack: List<FxLayerSpec> = emptyList()
    @Volatile private var symbols: List<SymbolSpec> = emptyList()

    /** Installs the session FX stack. The caller supplies an immutable snapshot. */
    fun setFxStack(stack: List<FxLayerSpec>) {
        fxStack = FxStackPolicy.normalize(stack).toList()
    }

    /** Installs timeline symbol instances without changing v1/v2 project pixel data. */
    fun setSymbols(symbols: List<SymbolSpec>) {
        this.symbols = symbols.filter(SymbolLibraryPolicy::isValid).toList()
    }

    /** Resolves a symbol instance to its source frame using the canonical looping policy. */
    fun symbolFrameAt(symbolId: Int, timelineFrame: Int): Int? {
        val symbol = symbols.firstOrNull { it.id == symbolId } ?: return null
        val offset = timelineFrame - symbol.startFrame
        return if (!symbol.loop && offset < 0) symbol.startFrame else SymbolLibraryPolicy.frameFor(symbol, offset)
    }

    /** Returns the symbol instances whose declared ranges cover the timeline frame. */
    fun symbolsAt(timelineFrame: Int): List<SymbolSpec> =
        SymbolLibraryPolicy.covering(symbols, timelineFrame)

    /** Фактический бюджет этой сессии: нижняя граница — [MAX_WORKING_PIXEL_BYTES]. */
    val workingPixelBudget: Long = pixelBudgetOverride ?: adaptivePixelBudget()

    data class LayerEntry(
        val info: LayerInfo,
        val visible: Boolean = info.isVisible,
        val previewable: Boolean = isPreviewable(info),
    )

    /**
     * One timeline column. A layer owns a cel here only when [layerBuffers] contains its id; that
     * cel starts at this frame and stays exposed for [celLengths] frames, so a drawing can be held
     * across several frames without duplicating pixels and without filling every other track.
     */
    data class FrameCell(
        val id: Int,
        val label: String,
        /** Per-layer working RGBA8 buffers (premultiplied top-down) keyed by LayerInfo.id. */
        val layerBuffers: MutableMap<Int, ByteArray> = linkedMapOf(),
        /** Exposure length in frames of the cel that starts here, per layer (default: 1). */
        val celLengths: MutableMap<Int, Int> = linkedMapOf(),
        /** Layer ids whose cel in this frame already holds art (drawn here or decoded from PSD). */
        val celArt: MutableSet<Int> = linkedSetOf(),
    )

    /** One rendered cel span of a layer, used by the timeline dock. */
    data class CelSpan(val layerId: Int, val start: Int, val length: Int, val hasArt: Boolean)

    /** Pixels of a layer that a layer-structure action temporarily keeps out of the document. */
    class DetachedLayer(
        val base: ByteArray?,
        val cels: Map<Int, ByteArray>,
        val lengths: Map<Int, Int>,
        val art: Set<Int>,
    ) {
        val bytes: Int
            get() {
                // base и cel первого кадра могут быть одним и тем же массивом: считаем его один раз.
                var sum = 0
                val seen = java.util.IdentityHashMap<ByteArray, Boolean>()
                base?.let { if (seen.put(it, true) == null) sum += it.size }
                for (buffer in cels.values) if (seen.put(buffer, true) == null) sum += buffer.size
                return sum
            }
    }

    data class EditKeys(val payloads: EditPayloads, val settings: TimelineSettings)
    data class KeyChange(val before: EditKeys, val after: EditKeys)

    sealed interface EditAction {
        data class Deformation(val frameId: Int, val keys: KeyChange, val pixels: LayerDeform.BakeResult?) : EditAction {
            val bytes: Long get() = pixels?.let {
                it.before.rgba.size.toLong() + it.after.rgba.size +
                    (it.overscanBefore?.bytes ?: 0) + (it.overscanAfter?.bytes ?: 0)
            } ?: 0L
        }

        data class Stroke(
            val frameId: Int,
            val layerId: Int,
            val before: StrokePatchHistory.Patch,
            val after: StrokePatchHistory.Patch,
        ) : EditAction
        data class ToggleVisibility(val layerId: Int, val before: Boolean, val after: Boolean) : EditAction
        data class ReorderLayers(val beforeOrder: List<Int>, val afterOrder: List<Int>) : EditAction
        data class LayerOpacity(val layerId: Int, val before: Float, val after: Float) : EditAction

        /** Кривая интерполяции слоя: ключи, пресет и режим зацикливания в одном шаге Undo. */
        data class LayerCurve(val layerId: Int, val before: AnimationCurve?, val after: AnimationCurve?) : EditAction

        /** Creation, grouping or deletion of layers; pixel data of removed layers rides along so undo restores it. */
        class LayerStructure(
            val beforeEntries: List<LayerEntry>,
            val afterEntries: List<LayerEntry>,
            val beforeSelectedId: Int?,
            val afterSelectedId: Int?,
        ) : EditAction {
            val detached: MutableMap<Int, DetachedLayer> = LinkedHashMap()
        }
    }

    data class TimelineSnapshot(
        val frameCount: Int,
        val activeIndex: Int,
        val labels: List<String>,
        val canUndoTimeline: Boolean,
        val canRedoTimeline: Boolean,
        /** Cel spans per layer id, already ordered by start frame. */
        val cels: Map<Int, List<CelSpan>> = emptyMap(),
        /** Кривые интерполяции по id слоя: панель кривых читает их из снимка без гонок с воркером. */
        val curves: Map<Int, AnimationCurve> = emptyMap(),
        /**
         * Cached cel thumbnails: outer key is the layer id, inner key is the index of the frame that
         * starts the cel. Rasterizing happens on the render worker while the snapshot is built, so the
         * UI thread only ever sees immutable [CelThumb] pixel copies.
         */
        val thumbnails: Map<Int, Map<Int, CelThumb>> = emptyMap(),
    )

    /**
     * Снимок структуры таймлайна для Undo/Redo.
     *
     * Пиксели cel'ов **не копируются**: снимок держит те же массивы по ссылке. Раньше здесь
     * был deep-copy, и на холсте 4800x7000 с 79 слоями один снимок требовал ~10 ГиБ — он не
     * влезал в лимит истории, и `pushTimelineUndo` стирал историю таймлайна целиком. Снаружи
     * это выглядело так: «добавил кадр, нажал Ctrl+Z — ничего не произошло».
     *
     * Стоимость истории считается двумя числами: структура ([structureBytes]) и пиксели,
     * которые держит только история ([timelineHeldPixels]) — например cel'ы удалённых кадров.
     */
    private data class TimelineSnapshotInternal(
        val frames: List<FrameSnapshot>,
        val activeIndex: Int,
        val nextFrameId: Int,
    ) {
        /** Оценка памяти на структуру снимка: без пикселей. */
        fun structureBytes(): Long {
            var sum = 96L
            for (f in frames) {
                sum += 96L + f.label.length * 2L + f.layerBuffers.size * 32L +
                    f.celLengths.size * 24L + f.celArt.size * 8L
            }
            return sum
        }
    }

    private data class FrameSnapshot(
        val id: Int,
        val label: String,
        val layerBuffers: Map<Int, ByteArray>,
        val celLengths: Map<Int, Int> = emptyMap(),
        val celArt: Set<Int> = emptySet(),
    )

    /** One cached timeline thumbnail together with the exact cel buffer it was rasterized from. */
    private class CachedCelThumb(val buffer: ByteArray, val thumb: CelThumb)

    companion object {
        const val MAX_LAYERS = 128
        const val MAX_FRAMES = 300
        const val MAX_HISTORY_ENTRIES = 128
        const val MAX_PATCH_HISTORY_BYTES = 32 * 1024 * 1024 // 32 MiB bounded stroke undo/redo
        const val MAX_WORKING_PIXEL_BYTES = 256L * 1024 * 1024 // нижняя граница бюджета рабочих пикселей
        /** Верхняя граница: больше всё равно не нужно ни одному разумному PSD. */
        const val MAX_ADAPTIVE_PIXEL_BYTES = 4096L * 1024 * 1024

        /**
         * Бюджет под пиксели слоёв: четверть физической памяти, но не меньше 256 МиБ и не
         * больше 4 ГиБ.
         *
         * На большом PSD (4800x7000, 79 слоёв) один слой — это 134 МиБ, поэтому 4 ГиБ хватает
         * не на все слои. Верхнюю границу можно поднять явно:
         * `java -Dvibetoon.pixelBudgetMiB=12288 -jar ...` (значение в мегабайтах, только вверх).
         * Без явного значения остаётся автоматический расчёт: так по умолчанию приложение
         * не занимает всю память машины под один документ.
         */
        fun adaptivePixelBudget(): Long {
            val explicit = runCatching {
                System.getProperty("vibetoon.pixelBudgetMiB")?.trim()?.toLongOrNull()
            }.getOrNull()
            if (explicit != null && explicit > 0) {
                return (explicit * 1024L * 1024L).coerceAtLeast(MAX_WORKING_PIXEL_BYTES)
            }
            val total = runCatching {
                val bean = java.lang.management.ManagementFactory.getOperatingSystemMXBean()
                val method = Class.forName("com.sun.management.OperatingSystemMXBean")
                    .getMethod("getTotalMemorySize")
                (method.invoke(bean) as Number).toLong()
            }.getOrDefault(0L)
            if (total <= 0L) return MAX_WORKING_PIXEL_BYTES
            val quarter = total / 4
            return quarter.coerceIn(MAX_WORKING_PIXEL_BYTES, MAX_ADAPTIVE_PIXEL_BYTES)
        }
        /** Лимит памяти на структуру снимков таймлайна (пиксели в снимках не дублируются). */
        const val MAX_TIMELINE_HISTORY_BYTES = 32L * 1024 * 1024
        const val MAX_TIMELINE_HISTORY_ENTRIES = 32
        /**
         * Сколько пикселей разрешено держать **только** истории: cel'ы удалённых кадров, которые
         * ещё можно вернуть отменой. Больше гигабайта не держим — лишние старые снимки
         * отбрасываются, а не съедают память документа.
         */
        const val MAX_TIMELINE_HELD_PIXEL_BYTES = 1024L * 1024 * 1024
        /** Timeline thumbnails kept alive at once; a full eviction just re-rasterizes on demand. */
        const val MAX_THUMBNAIL_ENTRIES = 600
        /** Native kind code for an open folder (see PsdLayerReader mapKind). */
        const val GROUP_KIND = 1
        /** Op-code in the native scene stream: beginGroup / endGroup (Renderer::Op). */
        const val GROUP_BEGIN = 1
        const val GROUP_END = 2
        /** Folder marker blend: pass-through (4). Folder opacity/blend are still applied per layer,
         * so the viewport and the CPU export composite folders the same way; a group mask flag
         * (Renderer::Op flags) is what isolates the group on the GPU. */
        const val GROUP_PASS = 4
        const val STARTER_DOCUMENT_ID = "starter://canvas"
        const val STARTER_WIDTH = 1024
        const val STARTER_HEIGHT = 768

        fun starter(
            width: Int = STARTER_WIDTH,
            height: Int = STARTER_HEIGHT,
            pixelBudgetOverride: Long? = null,
        ): EditableSessionModel {
            require(width in 1..4096 && height in 1..4096 && width.toLong() * height <= MAX_PREVIEW_PIXELS)
            val layers = listOf(
                LayerInfo(1, "Layer 1", 0, 0, width, height, 1f, true, 0, -1, "norm", false, true),
                LayerInfo(2, "Layer 2", 0, 0, width, height, 1f, true, 0, -1, "norm", false, true),
            )
            val model = EditableSessionModel(
                documentId = STARTER_DOCUMENT_ID,
                canvasWidth = width,
                canvasHeight = height,
                compositeCanvas = true,
                initialLayers = layers.map { LayerEntry(it, visible = true, previewable = true) },
                pixelBudgetOverride = pixelBudgetOverride,
            )
            val byteSize = Math.multiplyExact(Math.multiplyExact(width, height), 4)
            for (l in layers) {
                model.putInitialLayerPixels(l.id, ByteArray(byteSize))
            }
            model.selectLayerById(1)
            return model
        }

        fun blendCodeForPsd(mode: String): Int = when (mode) {
            "mul " -> 1
            "scrn" -> 2
            "over" -> 3
            "pass" -> 4
            "sLit" -> 5
            "lddg" -> 6
            "dark" -> 7
            "lite" -> 8
            "div " -> 9
            "idiv" -> 10
            else -> 0 // norm and fallback
        }

        private fun mul8(a: Int, b: Int): Int = (a * b + 127) / 255

        /** CPU premultiplied RGBA8 blend matching vt::Renderer's Blend.frag (codes 0..10) + optional clipping to base alpha. */
        private fun blendChannel(dc: Int, da: Int, sc: Int, sa: Int, code: Int): Int {
            if (sa <= 0) return dc
            if (code == 0 || code == 4 || da <= 0) {
                return (sc + mul8(dc, 255 - sa)).coerceIn(0, 255)
            }
            val df = dc / da.toFloat()
            val sf = sc / sa.toFloat()
            val bf = when (code) {
                1 -> df * sf // Multiply
                2 -> df + sf - df * sf // Screen
                3 -> if (df <= 0.5f) 2f * df * sf else 1f - 2f * (1f - df) * (1f - sf) // Overlay
                5 -> if (sf <= 0.5f) df - (1f - 2f * sf) * df * (1f - df) else { // SoftLight
                    val d = if (df <= 0.25f) ((16f * df - 12f) * df + 4f) * df else kotlin.math.sqrt(df.coerceAtLeast(0f))
                    df + (2f * sf - 1f) * (d - df)
                }
                6 -> (df + sf).coerceIn(0f, 1f) // LinearDodge (Add)
                7 -> minOf(df, sf) // Darken
                8 -> maxOf(df, sf) // Lighten
                9 -> if (sf >= 1f) 1f else (df / (1f - sf)).coerceIn(0f, 1f) // ColorDodge
                10 -> if (sf <= 0f) 0f else (1f - (1f - df) / sf).coerceIn(0f, 1f) // ColorBurn
                else -> sf
            }.coerceIn(0f, 1f)
            // Porter-Duff source-over with non-separable/separable blend:
            // C_out = (1 - sa) * dc + (1 - da) * sc + sa * da * B(Cb, Cs)
            val daf = da / 255f
            val saf = sa / 255f
            val out = (1f - saf) * dc + (1f - daf) * sc + saf * daf * bf * 255f
            return out.roundToInt().coerceIn(0, 255)
        }

        fun applyPatchToRgba(buffer: ByteArray, layerWidth: Int, layerHeight: Int, patch: StrokePatchHistory.Patch) {
            require(layerWidth > 0 && layerHeight > 0 && buffer.size.toLong() == layerWidth.toLong() * layerHeight * 4L)
            require(patch.x >= 0 && patch.y >= 0 && patch.width > 0 && patch.height > 0 &&
                patch.x.toLong() + patch.width <= layerWidth && patch.y.toLong() + patch.height <= layerHeight)
            val rowBytes = patch.width * 4
            for (row in 0 until patch.height) {
                val srcOffset = row * rowBytes
                val dstOffset = ((patch.y + row) * layerWidth + patch.x) * 4
                System.arraycopy(patch.rgba, srcOffset, buffer, dstOffset, rowBytes)
            }
        }

        private fun patchPairBytes(before: StrokePatchHistory.Patch, after: StrokePatchHistory.Patch): Int {
            if (before.x < 0 || before.y < 0 || before.width <= 0 || before.height <= 0) return -1
            if (before.x != after.x || before.y != after.y || before.width != after.width || before.height != after.height) return -1
            if (before.rgba.size != after.rgba.size || before.rgba.size % 4 != 0) return -1
            if (before.width.toLong() * before.height * 4L != before.rgba.size.toLong()) return -1
            val total = before.rgba.size.toLong() + after.rgba.size.toLong()
            return if (total in 1L..Int.MAX_VALUE.toLong()) total.toInt() else -1
        }

    const val PROJECT_MAGIC = "VIBETOON-PROJECT"

    /**
     * Версия формата проекта.
     *
     * 2 — спринт 33: добавлены записи `overscan` (пиксели слоя за его рамкой). Файлы версии 1
     * читаются как раньше: у них просто нет этих записей.
     */
    const val PROJECT_VERSION = 2

    /** Самая старая версия, которую ещё умеем читать. */
    const val PROJECT_MIN_VERSION = 1
    const val PROJECT_EXTENSION = "vtproj"

    /** Читает проект, сохранённый [saveProject]. Бросает исключение с понятной причиной. */
    fun loadProject(path: java.nio.file.Path, documentId: String = path.toString()): EditableSessionModel {
        val blobs = HashMap<String, ByteArray>()
        var manifestRaw: String? = null
        java.util.zip.ZipInputStream(
            java.io.BufferedInputStream(java.nio.file.Files.newInputStream(path)),
        ).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val bytes = zip.readBytes()
                if (entry.name == "manifest.txt") manifestRaw = String(bytes, Charsets.UTF_8)
                else blobs[entry.name] = bytes
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        val manifestText = manifestRaw ?: error("В архиве нет manifest.txt — это не проект VibeToon")
        val lines = manifestText.lineSequence().filter { it.isNotBlank() }.toList()
        val header = lines.firstOrNull()?.split(' ') ?: error("Пустой манифест проекта")
        require(header.size == 2 && header[0] == PROJECT_MAGIC) { "Это не файл проекта VibeToon" }
        val version = header[1].toIntOrNull() ?: 0
        require(version in PROJECT_MIN_VERSION..PROJECT_VERSION) {
            "Проект сохранён несовместимой версией ($version), поддерживаются $PROJECT_MIN_VERSION…$PROJECT_VERSION"
        }
        var width = 0
        var height = 0
        var activeIndex = 0
        var nextFrame = 2
        var nextLayer = 1
        var selected = -1
        var passThrough: Set<Int> = emptySet()
        var locked: Set<Int> = emptySet()
        val layerInfos = ArrayList<LayerInfo>()
        val visibleFlags = ArrayList<Boolean>()
        val framePlan = ArrayList<Pair<Int, String>>()
        val celPlan = ArrayList<IntArray>()      // index, layerId, length, art, bytes
        val basePlan = ArrayList<Pair<Int, Int>>() // layerId, bytes
        val overscanPlan = ArrayList<IntArray>()    // layerId, left, top, width, height, bytes
        for (line in lines.drop(1)) {
            val parts = line.split(' ')
            when (parts[0]) {
                "canvas" -> {
                    width = parts[1].toInt()
                    height = parts[2].toInt()
                }
                "active" -> activeIndex = parts[1].toInt()
                "nextFrame" -> nextFrame = parts[1].toInt()
                "nextLayer" -> nextLayer = parts[1].toInt()
                "selected" -> selected = parts[1].toInt()
                "passThrough" -> passThrough = parts.getOrNull(1).orEmpty()
                    .split(',').mapNotNull { it.toIntOrNull() }.toSet()
                "locked" -> locked = parts.getOrNull(1).orEmpty()
                    .split(',').mapNotNull { it.toIntOrNull() }.toSet()
                "layer" -> {
                    require(parts.size >= 14) { "Повреждена запись слоя" }
                    layerInfos.add(
                        LayerInfo(
                            id = parts[1].toInt(),
                            name = parts.drop(13).joinToString(" "),
                            width = parts[6].toInt(),
                            height = parts[7].toInt(),
                            x = parts[4].toInt(),
                            y = parts[5].toInt(),
                            opacity = parts[8].toFloat(),
                            blendMode = parts[12].replace('_', ' '),
                            kindCode = parts[3].toInt(),
                            parentId = parts[2].toInt(),
                            isClipped = parts[9] == "1",
                            isVisible = parts[11] == "1",
                            hasAlphaChannel = parts[10] == "1",
                        )
                    )
                    visibleFlags.add(parts[11] == "1")
                }
                "frame" -> framePlan.add(parts[2].toInt() to parts.drop(3).joinToString(" "))
                "cel" -> celPlan.add(
                    intArrayOf(parts[1].toInt(), parts[2].toInt(), parts[3].toInt(), parts[4].toInt(), parts[5].toInt())
                )
                "base" -> basePlan.add(parts[1].toInt() to parts[2].toInt())
                // Спринт 33: пиксели слоя, ушедшие за его рамку (координаты холста).
                "overscan" -> if (parts.size >= 7) {
                    overscanPlan.add(
                        intArrayOf(
                            parts[1].toInt(), parts[2].toInt(), parts[3].toInt(),
                            parts[4].toInt(), parts[5].toInt(), parts[6].toInt(),
                        ),
                    )
                }
            }
        }
        require(width > 0 && height > 0) { "В проекте нет размеров холста" }
        require(layerInfos.isNotEmpty()) { "В проекте нет слоёв" }
        val model = EditableSessionModel(
            documentId = documentId,
            canvasWidth = width,
            canvasHeight = height,
            compositeCanvas = canCompositePsdCanvas(width, height),
            initialLayers = layerInfos.mapIndexed { index, info -> LayerEntry(info, visibleFlags[index], isPreviewable(info)) },
            passThroughLayers = passThrough,
        )
        model.layerEntries.clear()
        model.layerEntries.addAll(
            layerInfos.mapIndexed { index, info -> LayerEntry(info, visibleFlags[index], isPreviewable(info)) }
        )
        model.frames.clear()
        val celsByFrame = celPlan.groupBy { it[0] }
        for ((index, idAndLabel) in framePlan.withIndex()) {
            val cell = FrameCell(idAndLabel.first, idAndLabel.second)
            for (cel in celsByFrame[index].orEmpty()) {
                val layerId = cel[1]
                val bytes = blobs["cel_${index}_$layerId"] ?: error("В проекте нет данных рисунка кадра ${index + 1}")
                require(bytes.size == cel[4]) { "Повреждены данные рисунка кадра ${index + 1}" }
                cell.layerBuffers[layerId] = bytes
                cell.celLengths[layerId] = cel[2].coerceAtLeast(1)
                if (cel[3] == 1) cell.celArt.add(layerId)
            }
            model.frames.add(cell)
        }
        require(model.frames.isNotEmpty()) { "В проекте нет кадров" }
        for ((layerId, expected) in basePlan) {
            val bytes = blobs["base_$layerId"] ?: continue
            require(bytes.size == expected) { "Повреждены данные слоя $layerId" }
            model.baseLayerPixels[layerId] = bytes
        }
        for (plan in overscanPlan) {
            val layerId = plan[0]
            val bytes = blobs["overscan_$layerId"] ?: continue
            if (bytes.size != plan[5]) continue
            model.setOverscan(
                layerId,
                LayerDeform.Overscan(plan[1], plan[2], plan[3], plan[4], bytes),
            )
        }
        model.activeFrameIndex = activeIndex.coerceIn(model.frames.indices)
        model.nextFrameId = maxOf(nextFrame, model.frames.size + 1, model.frames.maxOf { it.id } + 1)
        model.nextLayerId = maxOf(nextLayer, layerInfos.maxOf { it.id } + 1)
        model.selectedLayerId = selected.takeIf { id -> layerInfos.any { it.id == id } }
            ?: layerInfos.firstOrNull { isPreviewable(it) }?.id
        model.lockedLayerIds.clear()
        model.lockedLayerIds.addAll(locked)
        model.clampCelLengths()
        model.invalidateAllCelThumbnails()
        return model
    }
    }

    init {
        require(documentId.isNotBlank()) { "Blank documentId" }
        require(canvasWidth in 1..16384 && canvasHeight in 1..16384) { "Invalid canvas dimensions" }
        val ids = initialLayers.map { it.info.id }
        require(ids.toSet().size == ids.size && ids.all { it >= 0 }) { "Duplicate or negative layer IDs" }
    }

    private val layerEntries = ArrayList(initialLayers)
    private var selectedLayerId: Int? = initialLayers.firstOrNull { it.previewable }?.info?.id
    private val baseLayerPixels = linkedMapOf<Int, ByteArray>()

    /**
     * Спринт 33: пиксели слоя за его рамкой.
     *
     * Слой в нативе имеет фиксированную рамку, поэтому при деформации/переносе часть картинки
     * выходит за неё. Такие пиксели хранятся здесь в координатах холста и сохраняются в проект
     * отдельной записью, чтобы «перенос за холст» переживал сохранение и переоткрытие.
     */
    private val overscanPixels = linkedMapOf<Int, LayerDeform.Overscan>()
    private var nextFrameId = 2
    private var nextLayerId = (initialLayers.maxOfOrNull { it.info.id } ?: 0) + 1
    private val frames = mutableListOf(FrameCell(1, "Frame 1"))
    private var activeFrameIndex = 0
    private val passThroughLayerIds = LinkedHashSet(passThroughLayers)
    /** Artist-locked layer ids: still selectable, but painting is refused. Session-local, not a LayerInfo field. */
    private val lockedLayerIds = LinkedHashSet<Int>()
    /** Pixels parked in layer-structure undo/redo entries; counted against the working budget. */
    private var detachedBytesUsed = 0

    private val undoStack = ArrayDeque<EditAction>()
    private val redoStack = ArrayDeque<EditAction>()
    private var patchBytesUsed = 0
    private var deformBytes = 0L

    // Called on the same worker as the upload, before any subsequent stroke.
    fun recordDeformation(keys: KeyChange, pixels: LayerDeform.BakeResult? = null) {
        if (pixels == null && keys.before == keys.after) return
        if (pixels != null) setOverscan(pixels.after.layerId, pixels.overscanAfter)
        pushEdit(EditAction.Deformation(frames[activeFrameIndex].id, keys, pixels))
    }

    /**
     * Монотонная метка «когда запись истории появилась». Одна на обе истории — штриховую и
     * таймлайновую: без неё `Ctrl+Z` умел отменять только штрихи, а изменение кадров молча
     * игнорировал («undo не работает»). Метки параллельны стекам, размеры всегда совпадают.
     */
    private var historyClock = 0L
    private val undoStamps = ArrayDeque<Long>()
    private val redoStamps = ArrayDeque<Long>()
    private val timelineUndoStamps = ArrayDeque<Long>()
    private val timelineRedoStamps = ArrayDeque<Long>()

    private fun nextHistoryStamp(): Long = ++historyClock

    /** Кривые интерполяции по id слоя; живут вне пиксельных данных и пишутся одной записью Undo. */
    private val layerCurves = LinkedHashMap<Int, AnimationCurve>()
    private val timelineUndo = ArrayDeque<TimelineSnapshotInternal>()
    private val timelineRedo = ArrayDeque<TimelineSnapshotInternal>()
    private var timelineBytesUsed = 0L

    /**
     * Cel thumbnail cache keyed by (frame id, layer id). An entry stays valid while the cel still owns
     * the very same buffer object, so new, duplicated and restored cels miss the cache automatically;
     * painting into a cel in place drops its entry explicitly. Entries are only created while a timeline
     * snapshot is built on the render worker, which is also the thread that paints the buffers.
     */
    private val celThumbCache = HashMap<Long, CachedCelThumb>()
    private var celThumbRasterizations = 0

    /** Number of thumbnails rasterized so far; lets tests prove that repeated snapshots hit the cache. */
    val celThumbnailRasterizations: Int get() = celThumbRasterizations

    val layers: List<LayerEntry> get() = layerEntries.toList()
    val currentLayerInfos: List<LayerInfo> get() = layerEntries.map { it.info.copy(isVisible = it.visible) }
    val selectedIndex: Int? get() = selectedLayerId?.let { id -> layerEntries.indexOfFirst { it.info.id == id }.takeIf { it >= 0 } }
    val selectedEntry: LayerEntry? get() = selectedIndex?.let { layerEntries[it] }
    val activeFrame: FrameCell get() = frames[activeFrameIndex]
    val activeFramePosition: Int get() = activeFrameIndex
    val frameCount: Int get() = frames.size
    val retainedPatchBytes: Int get() = patchBytesUsed
    /** Память на структуру снимков таймлайна (пиксели в снимках разделяются с документом). */
    val retainedTimelineBytes: Long get() = timelineBytesUsed

    /** Пиксели, которые держит только история таймлайна (вытесненные cel'ы), в байтах. */
    fun timelineHeldPixels(): Long {
        val live = java.util.IdentityHashMap<ByteArray, Boolean>()
        for (b in baseLayerPixels.values) live[b] = true
        for (frame in frames) for (b in frame.layerBuffers.values) live[b] = true
        val seen = java.util.IdentityHashMap<ByteArray, Boolean>()
        var sum = 0L
        for (stack in listOf(timelineUndo, timelineRedo)) {
            for (snap in stack) {
                for (f in snap.frames) {
                    for (b in f.layerBuffers.values) {
                        if (live.containsKey(b) || seen.put(b, true) != null) continue
                        sum += b.size
                    }
                }
            }
        }
        return sum
    }

    /**
     * Строка диагностики для лога: глубины обеих историй, метки выбора и память истории.
     * Нужна, чтобы «Ctrl+Z не работает» можно было отличить от «история пуста» и от
     * «отмена ушла в таймлайн» по одному логу.
     */
    fun undoDiagnostics(): String =
        "штрихи=${undoStack.size}/${redoStack.size} таймлайн=${timelineUndo.size}/${timelineRedo.size} " +
            "метки=${(undoStamps.lastOrNull() ?: 0L)}/${(timelineUndoStamps.lastOrNull() ?: 0L)} " +
            "история-пиксели=${timelineHeldPixels() / (1024 * 1024)} МиБ"

    val retainedDetachedBytes: Int get() = detachedBytesUsed

    /** Слои, чьи пиксели не поместились в бюджет: строка «имя WxH (N МиБ)». */
    private val refusedPixelLayerNames = ArrayList<String>()

    /** Сколько слоёв PSD осталось без пикселей из-за бюджета (для лога и тестов). */
    val refusedPixelLayerCount: Int get() = refusedPixelLayerNames.size
    val refusedPixelLayerList: List<String> get() = refusedPixelLayerNames.toList()

    /** Последняя причина отказа: имя слоя, нужный объём и остаток бюджета. */
    var lastPixelRefusal: String? = null
        private set

    private fun refusePixelLayer(info: LayerInfo, needed: Long) {
        val neededMiB = (needed + 1024 * 1024 - 1) / (1024 * 1024)
        val freeMiB = ((workingPixelBudget - workingBytesUsed()).coerceAtLeast(0)) / (1024 * 1024)
        val text = "${info.name} ${info.width}x${info.height} ($neededMiB МиБ)"
        if (refusedPixelLayerNames.none { it.startsWith(info.name + " ") }) refusedPixelLayerNames += text
        lastPixelRefusal = "$text — свободно $freeMiB МиБ из ${workingPixelBudget / (1024 * 1024)} МиБ"
    }

    /**
     * Одна строка для лога: сколько слоёв получило пиксели, сколько не влезло и сколько
     * памяти занято. Без неё пустые слои после открытия PSD выглядят как «слой не загрузился».
     */
    fun pixelLoadSummary(): String {
        val previewable = layerEntries.count { it.previewable }
        val withPixels = layerEntries.count { it.previewable && hasLayerPixelsAnywhere(it.info.id) }
        val usedMiB = workingBytesUsed() / (1024 * 1024)
        val budgetMiB = workingPixelBudget / (1024 * 1024)
        val refused = if (refusedPixelLayerNames.isEmpty()) "" else
            ", без пикселей ${refusedPixelLayerNames.size}: ${refusedPixelLayerNames.joinToString()}"
        return "слоёв с пикселями $withPixels из $previewable, занято $usedMiB МиБ из $budgetMiB МиБ$refused"
    }

    /** Layer ids observed as pass-through folders; never part of LayerInfo so the JNI ABI stays fixed. */
    fun passThroughLayers(): Set<Int> = passThroughLayerIds.toSet()

    fun markPassThroughLayers(ids: Collection<Int>) {
        passThroughLayerIds.clear()
        passThroughLayerIds.addAll(ids)
    }

    /** Layer ids the artist locked; painting is refused on them, selection and structure edits still work. */
    fun lockedLayers(): Set<Int> = lockedLayerIds.toSet()

    fun isLayerLocked(layerId: Int): Boolean = layerId in lockedLayerIds

    /** Sets the lock flag. Like folder visibility this is a view-level guard, not an undoable pixel edit. */
    fun setLayerLocked(layerId: Int, locked: Boolean): Boolean {
        if (layerEntries.none { it.info.id == layerId }) return false
        return if (locked) lockedLayerIds.add(layerId) else lockedLayerIds.remove(layerId)
    }

    fun toggleLayerLock(layerId: Int): Boolean = setLayerLocked(layerId, layerId !in lockedLayerIds)

    /**
     * Переименование слоя. Имя живёт только в Kotlin-модели (в нативную сцену уходят id,
     * геометрия и режимы), поэтому это чисто локальная правка — без перестройки сцены.
     */
    fun renameLayer(layerId: Int, name: String): Boolean {
        val index = layerEntries.indexOfFirst { it.info.id == layerId }
        if (index < 0) return false
        val clean = name.trim().take(80).ifBlank { layerEntries[index].info.name }
        if (clean == layerEntries[index].info.name) return false
        val entry = layerEntries[index]
        layerEntries[index] = entry.copy(info = entry.info.copy(name = clean))
        return true
    }

    /** A layer is paint-locked when it or any ancestor folder is locked (locking a folder locks its subtree). */
    fun isLayerLockedEffective(layerId: Int): Boolean =
        layerId in lockedLayerIds || ancestorIds(layerId).any { it in lockedLayerIds }

    fun currentLayerPanelState(error: String? = null, unavailable: Boolean = false): LayerPanelState {
        val state = DesktopLayerState()
        val infos = currentLayerInfos
        if (infos.isNotEmpty() && state.open(documentId, infos)) {
            selectedIndex?.let { state.selectPhysicalIndex(it) }
            return LayerPanelState.from(state, error = error, unavailable = unavailable)
                .copy(passThrough = passThroughLayerIds.toSet(), locked = lockedLayerIds.toSet())
        }
        return LayerPanelState(
            layers = infos,
            selectedIndex = selectedIndex,
            error = error,
            loaded = true,
            unavailable = unavailable,
            passThrough = passThroughLayerIds.toSet(),
            locked = lockedLayerIds.toSet(),
        )
    }

    val canUndoEdit: Boolean get() = undoStack.isNotEmpty()
    val canRedoEdit: Boolean get() = redoStack.isNotEmpty()

    /** Глубины обеих историй: по ним Ctrl+Z выбирает путь и пишет диагностику. */
    val strokeUndoDepth: Int get() = undoStack.size
    val strokeRedoDepth: Int get() = redoStack.size
    val timelineUndoDepth: Int get() = timelineUndo.size
    val timelineRedoDepth: Int get() = timelineRedo.size

    /** Метка самой свежей отменяемой записи (штрихи и таймлайн сравниваются по ней). */
    fun nextUndoTarget(): HistoryTarget? = pickNewer(
        strokesEmpty = undoStack.isEmpty(),
        strokeStamp = undoStamps.lastOrNull() ?: Long.MIN_VALUE,
        timelineEmpty = timelineUndo.isEmpty(),
        timelineStamp = timelineUndoStamps.lastOrNull() ?: Long.MIN_VALUE,
    )

    fun nextRedoTarget(): HistoryTarget? = pickNewer(
        strokesEmpty = redoStack.isEmpty(),
        // Redo replays the oldest undone command first.
        strokeStamp = -(redoStamps.lastOrNull() ?: 0L),
        timelineEmpty = timelineRedo.isEmpty(),
        timelineStamp = -(timelineRedoStamps.lastOrNull() ?: 0L),
    )

    /**
     * Кто отменяется первым: запись с самой свежей меткой.
     *
     * Метки выдаёт один монотонный счётчик на обе истории, и при повторном применении
     * (redo) запись сохраняет свою исходную метку — поэтому порядок отмены совпадает с
     * порядком действий пользователя. При равенстве (метка потерялась при обрезке старой
     * записи) выбираются штрихи: они не двигают кадры и не пересоздают модель.
     */
    private fun pickNewer(
        strokesEmpty: Boolean,
        strokeStamp: Long,
        timelineEmpty: Boolean,
        timelineStamp: Long,
    ): HistoryTarget? = when {
        strokesEmpty && timelineEmpty -> null
        strokesEmpty -> HistoryTarget.TIMELINE
        timelineEmpty -> HistoryTarget.STROKES
        strokeStamp >= timelineStamp -> HistoryTarget.STROKES
        else -> HistoryTarget.TIMELINE
    }
    val canUndoTimeline: Boolean get() = timelineUndo.isNotEmpty()
    val canRedoTimeline: Boolean get() = timelineRedo.isNotEmpty()

    fun workingBytesUsed(): Long {
        var sum = detachedBytesUsed.toLong()
        val seen = java.util.IdentityHashMap<ByteArray, Boolean>()
        for (b in baseLayerPixels.values) if (seen.put(b, true) == null) sum += b.size
        for (f in frames) for (b in f.layerBuffers.values) if (seen.put(b, true) == null) sum += b.size
        return sum
    }

    /**
     * Кладёт пиксели слоя, декодированные из PSD (RGBA8, top-down, без премультипликации).
     *
     * Массив забирается во владение: вызывающий больше его не меняет, поэтому лишняя копия
     * не нужна. Первый кадр, которому нужен cel этого слоя, получает **тот же массив**, что и
     * `baseLayerPixels`: на холсте 4800x7000 слой весит 134 МиБ, и вторая копия «на всякий
     * случай» съедала половину бюджета — из-за этого в памяти помещалось вдвое меньше слоёв
     * PSD, чем могло. Дальнейшие кадры по-прежнему получают свою копию (их рисунок отдельный).
     *
     * `false` — пиксели не поместились в бюджет ([lastPixelRefusal] объясняет, что и сколько).
     */
    fun putInitialLayerPixels(layerId: Int, rgba: ByteArray): Boolean {
        val entry = layerEntries.firstOrNull { it.info.id == layerId && it.previewable } ?: return false
        val expected = entry.info.width.toLong() * entry.info.height * 4L
        if (rgba.size.toLong() != expected) return false
        // base — это отдельный массив; первый кадр получает тот же самый, остальные — копии.
        var additionalBytes = expected
        var sharedWithFirstFrame = false
        for (frame in frames) {
            if (frame.layerBuffers.containsKey(layerId)) continue
            if (sharedWithFirstFrame) additionalBytes += expected else sharedWithFirstFrame = true
        }
        val existingBase = baseLayerPixels[layerId]?.size ?: 0
        if (workingBytesUsed() - existingBase + additionalBytes > workingPixelBudget) {
            refusePixelLayer(entry.info, expected)
            return false
        }
        baseLayerPixels[layerId] = rgba
        var handedOut = false
        for (frame in frames) {
            if (!frame.layerBuffers.containsKey(layerId)) {
                frame.layerBuffers[layerId] = if (!handedOut) rgba.also { handedOut = true } else rgba.copyOf()
                if (!frame.celLengths.containsKey(layerId)) frame.celLengths[layerId] = 1
                frame.celArt.add(layerId)
            }
        }
        invalidateAllCelThumbnails()
        return true
    }

    /** Index of the frame that starts the cel covering [frameIndex], or null when the layer is empty there. */
    fun celStartFrame(layerId: Int, frameIndex: Int = activeFrameIndex): Int? = celStartIndex(layerId, frameIndex)

    /** Exposure (frames) of the cel covering [frameIndex]; 0 when the layer holds nothing there. */
    fun celExposure(layerId: Int, frameIndex: Int = activeFrameIndex): Int {
        val start = celStartIndex(layerId, frameIndex) ?: return 0
        return celLength(frames[start], layerId)
    }

    fun celHasArt(layerId: Int, frameIndex: Int = activeFrameIndex): Boolean {
        val start = celStartIndex(layerId, frameIndex) ?: return false
        return frames[start].celArt.contains(layerId)
    }

    private fun celLength(cell: FrameCell, layerId: Int): Int =
        (cell.celLengths[layerId] ?: 1).coerceIn(1, frames.size.coerceAtLeast(1))

    private fun celStartIndex(layerId: Int, frameIndex: Int): Int? {
        if (frameIndex !in frames.indices) return null
        var index = frameIndex
        while (index >= 0) {
            val cell = frames[index]
            if (cell.layerBuffers.containsKey(layerId)) {
                // The nearest cel start wins; it covers the requested frame only while its exposure lasts.
                return if (index + celLength(cell, layerId) > frameIndex) index else null
            }
            index--
        }
        return null
    }

    /** Any stored pixels for this layer on any frame, independent of the active frame's exposure. */
    fun hasLayerPixelsAnywhere(layerId: Int): Boolean =
        baseLayerPixels.containsKey(layerId) || frames.any { it.layerBuffers.containsKey(layerId) }

    fun hasLayerPixels(layerId: Int, frameIndex: Int = activeFrameIndex): Boolean =
        celStartIndex(layerId, frameIndex) != null

    fun layerPixelsForFrame(layerId: Int, frameIndex: Int = activeFrameIndex): ByteArray? {
        val start = celStartIndex(layerId, frameIndex) ?: return null
        return frames[start].layerBuffers[layerId]
    }

    /** True when the layer and every ancestor folder is visible (group visibility, as in layered PSD editors). */
    fun isEffectivelyVisible(layerId: Int): Boolean {
        var id = layerId
        var guard = 0
        while (id >= 0 && guard++ <= layerEntries.size) {
            val entry = layerEntries.firstOrNull { it.info.id == id } ?: return true
            if (!entry.visible) return false
            id = entry.info.parentId
        }
        return true
    }

    /** Flat pass-through compositing applies each ancestor's opacity to its descendant layers. */
    fun effectiveLayerOpacity(layerId: Int): Float {
        var id = layerId
        var remaining = layerEntries.size
        var alpha = 1f
        while (id >= 0 && remaining-- > 0) {
            val layer = layerEntries.firstOrNull { it.info.id == id }?.info ?: break
            alpha *= layer.opacity.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
            if (alpha == 0f) break
            id = layer.parentId
        }
        return alpha
    }

    fun selectLayerIndex(index: Int): Boolean {
        val entry = layerEntries.getOrNull(index) ?: return false
        if (!entry.previewable) return false
        selectedLayerId = entry.info.id
        return true
    }

    fun selectLayerById(layerId: Int): Boolean {
        val index = layerEntries.indexOfFirst { it.info.id == layerId }
        return if (index >= 0) selectLayerIndex(index) else false
    }

    fun toggleVisibility(index: Int): Boolean {
        val entry = layerEntries.getOrNull(index) ?: return false
        val before = entry.visible
        val after = !before
        layerEntries[index] = entry.copy(visible = after)
        pushEdit(EditAction.ToggleVisibility(entry.info.id, before, after))
        return true
    }

    /**
     * Moves one layer one sibling step up (+1, towards the top of the dock) or down (-1), carrying its
     * whole subtree so a folder never leaves its children behind. Siblings share a parent folder.
     */
    fun moveLayer(index: Int, delta: Int): Boolean {
        require(delta == -1 || delta == 1)
        val entry = layerEntries.getOrNull(index) ?: return false
        // Physical order is bottom-to-top, so +1 walks up the stack.
        val siblings = layerEntries.filter { it.info.parentId == entry.info.parentId }
        val position = siblings.indexOfFirst { it.info.id == entry.info.id }
        val neighbour = siblings.getOrNull(position + delta) ?: return false
        return moveLayerRelativeTo(entry.info.id, neighbour.info.id, above = delta > 0)
    }

    /** True when the layer at [index] has a same-folder neighbour in [delta] (+1 = up). */
    fun canMoveLayer(index: Int, delta: Int): Boolean {
        if (delta != -1 && delta != 1) return false
        val entry = layerEntries.getOrNull(index) ?: return false
        val siblings = layerEntries.filter { it.info.parentId == entry.info.parentId }
        val position = siblings.indexOfFirst { it.info.id == entry.info.id }
        return siblings.getOrNull(position + delta) != null
    }

    /**
     * Drops [layerId] (with its subtree) directly above or below [targetLayerId] inside the target's
     * folder, which is what a separator line between two rows means. Undo restores order, hierarchy
     * and selection, and pixel buffers stay attached because the ids survive the move.
     */
    fun moveLayerRelativeTo(layerId: Int, targetLayerId: Int, above: Boolean): Boolean {
        if (layerId == targetLayerId) return false
        val target = layerEntries.firstOrNull { it.info.id == targetLayerId } ?: return false
        if (layerEntries.none { it.info.id == layerId }) return false
        val subtree = descendantIds(layerId)
        if (targetLayerId in subtree) return false
        val rest = layerEntries.filterNot { it.info.id in subtree }
        val targetSubtree = descendantIds(targetLayerId).subtract(subtree)
        // Use edges of the entire target subtree, not the folder record itself. PSDs may put
        // the header before or after its children; the canvas consumes this physical order.
        val insertion = if (above) rest.indexOfLast { it.info.id in targetSubtree } + 1
            else rest.indexOfFirst { it.info.id in targetSubtree }
        val parent = target.info.parentId.takeIf { it >= 0 && isFolder(it) } ?: -1
        return relocateSubtree(layerId, parent, insertion)
    }

    fun applyLayerDrop(layerId: Int, target: LayerDropTarget): Boolean = when (target) {
        is LayerDropTarget.Before -> moveLayerRelativeTo(layerId, target.targetId, above = true)
        is LayerDropTarget.After -> moveLayerRelativeTo(layerId, target.targetId, above = false)
        is LayerDropTarget.Inside -> moveLayerAsChild(layerId, target.targetId)
    }

    /**
     * Перетаскивание одного слоя **на** другой: цель становится родителем, перетащенный слой
     * уходит в её детей (даже если цель — обычный пиксельный слой). Запись, у которой есть
     * дети, ведёт себя как папка (см. [isFolder]), поэтому отдельная «папка-обёртка» не нужна.
     */
    fun moveLayerAsChild(layerId: Int, parentId: Int): Boolean {
        if (layerId == parentId) return false
        val host = layerEntries.firstOrNull { it.info.id == parentId } ?: return false
        if (layerEntries.none { it.info.id == layerId }) return false
        // Разделитель секции (kindCode 3) не может быть родителем: это не слой.
        if (host.info.kindCode == 3) return false
        val moving = descendantIds(layerId)
        if (parentId in moving) return false
        val rest = layerEntries.filterNot { it.info.id in moving }
        val targetChildren = descendantIds(parentId) - parentId
        val lastChild = rest.indexOfLast { it.info.id in targetChildren }
        val parentIndex = rest.indexOfFirst { it.info.id == parentId }
        // Внутрь цели, сразу под её последним ребёнком — так порядок стека не «переворачивается».
        return relocateSubtree(layerId, parentId, maxOf(lastChild + 1, parentIndex))
    }

    /** Drops a layer (with its subtree) inside [groupId] as that folder's topmost child, studio-style. */
    fun moveLayerIntoGroup(layerId: Int, groupId: Int): Boolean {
        if (groupId < 0) return moveLayerToRoot(layerId)
        if (layerEntries.none { it.info.id == layerId }) return false
        if (!isFolder(groupId)) return false
        val moving = descendantIds(layerId)
        if (groupId in moving) return false
        val rest = layerEntries.filterNot { it.info.id in moving }
        val targetChildren = descendantIds(groupId) - groupId
        val lastChild = rest.indexOfLast { it.info.id in targetChildren }
        val groupIndex = rest.indexOfFirst { it.info.id == groupId }
        return relocateSubtree(layerId, groupId, maxOf(lastChild + 1, groupIndex))
    }

    /** Pulls a layer out of its folder, keeping it right above that folder so it does not jump around. */
    fun moveLayerOutOfGroup(layerId: Int): Boolean {
        val entry = layerEntries.firstOrNull { it.info.id == layerId } ?: return false
        val parentId = entry.info.parentId
        if (parentId < 0) return false
        if (layerEntries.none { it.info.id == parentId }) return relocateSubtree(layerId, -1, layerEntries.size)
        return moveLayerRelativeTo(layerId, parentId, above = true)
    }

    /** Sends a layer (with its subtree) to the canvas root, on top of every folder or at the very bottom. */
    fun moveLayerToRoot(layerId: Int, toTop: Boolean = false): Boolean {
        if (layerEntries.none { it.info.id == layerId }) return false
        val rest = layerEntries.filterNot { it.info.id in descendantIds(layerId) }
        return relocateSubtree(layerId, -1, if (toTop) rest.size else 0)
    }

    /** Includes PSD open/closed folders and records already used as a parent; excludes dividers. */
    fun isFolder(id: Int): Boolean {
        val entry = layerEntries.firstOrNull { it.info.id == id } ?: return false
        return entry.info.kindCode in 1..2 || layerEntries.any { it.info.parentId == id }
    }

    /** Folder ids above [layerId], nearest first; stops on a broken chain or on a cycle. */
    private fun ancestorIds(layerId: Int): List<Int> {
        val out = ArrayList<Int>()
        var id = layerEntries.firstOrNull { it.info.id == layerId }?.info?.parentId ?: -1
        while (id >= 0 && out.size <= layerEntries.size) {
            out.add(id)
            id = layerEntries.firstOrNull { it.info.id == id }?.info?.parentId ?: -1
        }
        return out
    }

    /**
     * Lifts [layerId] and its subtree out of the list and drops that block, still in its own order, at
     * [insertBefore] of the remaining records under [parentId] (-1 = canvas root). Every structural drag
     * and the move buttons funnel through here, so all of them share one undo entry and one validation.
     */
    private fun relocateSubtree(layerId: Int, parentId: Int, insertBefore: Int): Boolean {
        val entry = layerEntries.firstOrNull { it.info.id == layerId } ?: return false
        if (parentId >= 0) {
            // Родителем может быть папка или обычный слой, на который уронили другой слой
            // (тогда он сам становится папкой). Разделитель секции — не слой.
            val parent = layerEntries.firstOrNull { it.info.id == parentId } ?: return false
            if (parent.info.kindCode == 3 && !isFolder(parentId)) return false
        }
        val subtree = descendantIds(layerId)
        if (parentId >= 0 && parentId in subtree) return false
        val block = layerEntries.filter { it.info.id in subtree }
        val rest = layerEntries.filterNot { it.info.id in subtree }
        val at = insertBefore.coerceIn(0, rest.size)
        val after = ArrayList<LayerEntry>(layerEntries.size)
        after.addAll(rest.subList(0, at))
        for (member in block) {
            after.add(
                if (member.info.id == layerId) member.copy(info = member.info.copy(parentId = parentId))
                else member,
            )
        }
        after.addAll(rest.subList(at, rest.size))
        val before = layerEntries.toList()
        if (before == after) return false
        val selected = selectedLayerId?.takeIf { id -> after.any { it.info.id == id && it.previewable } }
            ?: after.firstOrNull { it.previewable }?.info?.id
        val action = EditAction.LayerStructure(before, after, selectedLayerId, selected)
        if (!applyLayerStructure(after, selected, action).applied) return false
        pushEdit(action)
        return true
    }

    /** Editable layer opacity in 0..1; drives scene composition and export, and is undoable. */
    fun setLayerOpacity(index: Int, opacity: Float): Boolean {
        if (!opacity.isFinite()) return false
        val entry = layerEntries.getOrNull(index) ?: return false
        val value = opacity.coerceIn(0f, 1f)
        val before = entry.info.opacity
        if (before == value) return false
        layerEntries[index] = entry.copy(info = entry.info.copy(opacity = value))
        pushEdit(EditAction.LayerOpacity(entry.info.id, before, value))
        return true
    }

    // --- Кривые интерполяции (Curves) ---

    /** Кривая слоя (анимация непрозрачности) или null, если слой не анимирован. */
    fun layerCurve(layerId: Int): AnimationCurve? = layerCurves[layerId]

    /** Все кривые документа: панель редактора показывает по ним ключи выбранного слоя. */
    fun curveEntries(): List<Pair<Int, AnimationCurve>> = layerCurves.entries.map { it.key to it.value }

    /** Устанавливает кривую слоя одной записью Undo; null снимает анимацию. */
    fun setLayerCurve(layerId: Int, curve: AnimationCurve?): Boolean {
        if (layerEntries.none { it.info.id == layerId }) return false
        val before = layerCurves[layerId]
        if (before == curve) return false
        if (curve == null) layerCurves.remove(layerId) else layerCurves[layerId] = curve
        pushEdit(EditAction.LayerCurve(layerId, before, curve))
        return true
    }

    /** Множитель непрозрачности слоя на кадре по его кривой (1 — анимации нет). */
    fun curveOpacity(layerId: Int, frameIndex: Int = activeFrameIndex): Float {
        val curve = layerCurves[layerId] ?: return 1f
        val value = CurveMath.sample(curve, frameIndex)
        return if (value.isFinite()) value.coerceIn(0f, 1f) else 1f
    }

    /** Adds a raster layer above the selection (optionally inside [parentId] or the selected group). */
    fun addLayer(name: String? = null, parentId: Int? = null): Boolean {
        if (layerEntries.size >= MAX_LAYERS) return false
        val width = canvasWidth.coerceIn(1, 4096)
        val height = canvasHeight.coerceIn(1, 4096)
        val size = Math.multiplyExact(Math.multiplyExact(width, height), 4)
        if (workingBytesUsed() + size > workingPixelBudget) return false
        val id = nextLayerId++
        val parent = parentId ?: selectedEntry?.info?.parentId ?: -1
        val info = LayerInfo(id, name ?: "Layer $id", 0, 0, width, height, 1f, true, 0, parent, "norm", false, true)
        val before = layerEntries.toList()
        val beforeSelected = selectedLayerId
        val insertAt = ((selectedIndex ?: (layerEntries.size - 1)) + 1).coerceIn(0, layerEntries.size)
        layerEntries.add(insertAt, LayerEntry(info, visible = true, previewable = true))
        val cell = frames[activeFrameIndex]
        cell.layerBuffers[id] = ByteArray(size)
        cell.celLengths[id] = 1
        selectedLayerId = id
        pushEdit(EditAction.LayerStructure(before, layerEntries.toList(), beforeSelected, id))
        return true
    }

    /** Adds an empty group folder above the selection; the JNI LayerInfo layout is unchanged. */
    fun addGroup(name: String? = null, parentId: Int = -1): Boolean {
        if (layerEntries.size >= MAX_LAYERS) return false
        val id = nextLayerId++
        val info = LayerInfo(id, name ?: "Group $id", 0, 0, 0, 0, 1f, true, GROUP_KIND, parentId, "pass", false, false)
        val before = layerEntries.toList()
        val beforeSelected = selectedLayerId
        val insertAt = ((selectedIndex ?: (layerEntries.size - 1)) + 1).coerceIn(0, layerEntries.size)
        layerEntries.add(insertAt, LayerEntry(info, visible = true, previewable = false))
        pushEdit(EditAction.LayerStructure(before, layerEntries.toList(), beforeSelected, selectedLayerId))
        return true
    }

    /**
     * Wraps [layerIds] (folders included, together with their whole subtree) in one new group folder.
     * The folder inherits the shared parent of the wrapped layers; a mixed-level selection lands on the
     * canvas root because there is no single folder that could hold all of it.
     */
    fun groupLayers(layerIds: Collection<Int>, name: String? = null): Boolean {
        if (layerEntries.size + 1 > MAX_LAYERS) return false
        val existing = LinkedHashSet(layerIds.filter { id -> layerEntries.any { it.info.id == id } })
        if (existing.isEmpty()) return false
        // A selected folder already carries its children, so selecting both must not nest them twice.
        val roots = existing.filter { id -> ancestorIds(id).none { it in existing } }
        if (roots.isEmpty()) return false
        val covered = LinkedHashSet<Int>()
        for (id in roots) covered.addAll(descendantIds(id))
        val block = layerEntries.filter { it.info.id in covered }
        if (block.isEmpty()) return false
        val parents = roots.mapTo(HashSet()) { id -> layerEntries.first { it.info.id == id }.info.parentId }
        val parent = parents.singleOrNull() ?: -1
        val id = nextLayerId++
        val groupInfo = LayerInfo(id, name ?: "Group $id", 0, 0, 0, 0, 1f, true, GROUP_KIND,
            parent, "pass", false, false)
        val before = layerEntries.toList()
        val beforeSelected = selectedLayerId
        val members = roots.toSet()
        // The studio puts a new group where the top-most selected layer was, so unrelated
        // layers keep their place instead of being pushed above a block parked at the lowest member.
        val anchor = layerEntries.lastOrNull { it.info.id in covered }?.info?.id ?: return false
        val after = ArrayList<LayerEntry>(layerEntries.size + 1)
        var emitted = false
        for (layer in layerEntries) {
            if (layer.info.id in covered) {
                if (emitted || layer.info.id != anchor) continue
                emitted = true
                for (member in block) {
                    after.add(
                        if (member.info.id in members) member.copy(info = member.info.copy(parentId = id))
                        else member,
                    )
                }
                after.add(LayerEntry(groupInfo, visible = true, previewable = false))
            } else {
                after.add(layer)
            }
        }
        if (!emitted) return false
        val selected = beforeSelected?.takeIf { sid -> after.any { it.info.id == sid && it.previewable } }
            ?: after.firstOrNull { it.previewable }?.info?.id
        val action = EditAction.LayerStructure(before, after, beforeSelected, selected)
        if (!applyLayerStructure(after, selected, action).applied) return false
        pushEdit(action)
        return true
    }

    /** Wraps the selected layer (with its subtree) in a new group folder that keeps the current selection. */
    fun groupSelectedLayer(name: String? = null): Boolean {
        val id = selectedLayerId ?: return false
        return groupLayers(listOf(id), name)
    }

    /** Removes the layer at [index] and, for a folder, all of its descendants; undo restores every pixel. */
    fun deleteLayer(index: Int): Boolean {
        val entry = layerEntries.getOrNull(index) ?: return false
        if (layerEntries.size <= 1) return false
        val doomed = descendantIds(entry.info.id)
        val remaining = layerEntries.filterNot { it.info.id in doomed }
        if (remaining.isEmpty() || remaining.size > MAX_LAYERS) return false
        val before = layerEntries.toList()
        val beforeSelected = selectedLayerId
        val fallback = remaining.getOrNull(index.coerceAtMost(remaining.lastIndex)) ?: remaining.last()
        val nextSelected = if (selectedLayerId != null && selectedLayerId !in doomed) selectedLayerId
        else (fallback.takeIf { it.previewable } ?: remaining.firstOrNull { it.previewable })?.info?.id
        val action = EditAction.LayerStructure(before, remaining, beforeSelected, nextSelected)
        // Detaches the removed pixels into the action (counted against the working budget) and swaps the list.
        applyLayerStructure(remaining, nextSelected, action)
        pushEdit(action)
        return true
    }

    /** Ids of [rootId] and every descendant folder child recorded in the layer list. */
    private fun descendantIds(rootId: Int): Set<Int> {
        val out = LinkedHashSet<Int>()
        val queue = ArrayDeque<Int>()
        queue.addLast(rootId)
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (!out.add(id)) continue
            for (candidate in layerEntries) if (candidate.info.parentId == id) queue.addLast(candidate.info.id)
        }
        return out
    }

    fun recordStroke(layerId: Int, before: StrokePatchHistory.Patch, after: StrokePatchHistory.Patch): Boolean {
        val entry = layerEntries.firstOrNull { it.info.id == layerId && it.previewable } ?: return false
        if (isLayerLockedEffective(layerId)) return false
        val cost = patchPairBytes(before, after)
        if (cost <= 0 || cost > MAX_PATCH_HISTORY_BYTES) return false
        if (before.x.toLong() + before.width > entry.info.width || before.y.toLong() + before.height > entry.info.height) return false
        val pixels = ensureMutableFrameLayerBuffer(activeFrameIndex, entry.info) ?: return false
        val celIndex = celStartIndex(layerId, activeFrameIndex) ?: activeFrameIndex
        val beforeCopy = StrokePatchHistory.Patch(before.x, before.y, before.width, before.height, before.rgba.copyOf())
        val afterCopy = StrokePatchHistory.Patch(after.x, after.y, after.width, after.height, after.rgba.copyOf())
        applyPatchToRgba(pixels, entry.info.width, entry.info.height, afterCopy)
        frames[celIndex].celArt.add(layerId)
        invalidateCelThumbnail(frames[celIndex].id, layerId)
        pushEdit(EditAction.Stroke(frames[celIndex].id, layerId, beforeCopy, afterCopy))
        return true
    }

    /**
     * Пиксели слоя заменены целиком (деформация `TRANSFORM`/`MESH`/`WARP` и её откат).
     *
     * Модель — источник правды при повторной загрузке текстур (`syncSessionToHost`). Если её не
     * обновить, ближайший сик (смена кадра, видимость слоя, восстановление после потери контекста)
     * вернёт на GPU пиксели «до деформации», и правка визуально исчезнет — именно это выглядело
     * как «Transform/Mesh/Warp не работают».
     *
     * Массив забирается во владение (как в [putInitialLayerPixels]): вызывающий больше его не меняет.
     */
    fun replaceActiveLayerPixels(layerId: Int, rgba: ByteArray): Boolean {
        val entry = layerEntries.firstOrNull { it.info.id == layerId && it.previewable } ?: return false
        val expected = entry.info.width.toLong() * entry.info.height * 4L
        if (rgba.size.toLong() != expected) return false
        if (activeFrameIndex !in frames.indices) return false
        baseLayerPixels[layerId] = rgba
        val celIndex = celStartIndex(layerId, activeFrameIndex) ?: activeFrameIndex
        val buffer = frames[celIndex].layerBuffers[layerId]
        // Общий с базой буфер заменяем тем же массивом (лишней копии не появляется), отдельный —
        // тоже: размер тот же, поэтому бюджет пикселей не растёт.
        if (buffer != null) frames[celIndex].layerBuffers[layerId] = rgba
        invalidateCelThumbnail(frames[celIndex].id, layerId)
        return true
    }

    /**
     * Сбрасывает штриховые записи слоя, чьи пиксели заменены целиком.
     *
     * Патч описывает **старое** изображение и старое поколение текстуры: восстановление такого
     * патча натив отвергает («Stale texture generation or active stroke»), а `Ctrl+Z` вместо
     * отмены деформации получал мёртвое превью. После сброса `Ctrl+Z` идёт в историю ключей,
     * где у записи деформации лежит полный снимок «до/после».
     *
     * @return сколько записей снято (для журнала).
     */
    fun dropStrokeHistoryForLayer(layerId: Int): Int {
        var removed = 0
        fun retain(
            stack: ArrayDeque<EditAction>,
            stamps: ArrayDeque<Long>,
        ): Pair<MutableList<EditAction>, MutableList<Long>> {
            val keptActions = ArrayList<EditAction>(stack.size)
            val keptStamps = ArrayList<Long>(stamps.size)
            stack.forEachIndexed { index, action ->
                if (action is EditAction.Stroke && action.layerId == layerId) {
                    patchBytesUsed -= actionBytes(action)
                    removed++
                } else {
                    keptActions.add(action)
                    keptStamps.add(stamps.elementAtOrNull(index) ?: 0L)
                }
            }
            return keptActions to keptStamps
        }
        val undo = retain(undoStack, undoStamps)
        undoStack.clear()
        undoStack.addAll(undo.first)
        undoStamps.clear()
        undoStamps.addAll(undo.second)
        val redo = retain(redoStack, redoStamps)
        redoStack.clear()
        redoStack.addAll(redo.first)
        redoStamps.clear()
        redoStamps.addAll(redo.second)
        patchBytesUsed = patchBytesUsed.coerceAtLeast(0)
        return removed
    }

    /** Buffer of the cel covering [frameIndex]; a fresh empty cel is started when the layer is empty there. */
    private fun ensureMutableFrameLayerBuffer(frameIndex: Int, info: LayerInfo): ByteArray? {
        if (frameIndex !in frames.indices) return null
        val start = celStartIndex(info.id, frameIndex)
        if (start != null) return frames[start].layerBuffers[info.id]
        val size = Math.multiplyExact(Math.multiplyExact(info.width, info.height), 4)
        if (workingBytesUsed() + size > workingPixelBudget) return null
        val fresh = ByteArray(size)
        val frame = frames[frameIndex]
        frame.layerBuffers[info.id] = fresh
        frame.celLengths[info.id] = 1
        return fresh
    }

    private fun actionBytes(action: EditAction): Int = when (action) {
        is EditAction.Stroke -> patchPairBytes(action.before, action.after).coerceAtLeast(0)
        else -> 0
    }

    /** Releases any pixel data and patch budget an evicted history entry still held. */
    private fun releaseAction(action: EditAction) {
        patchBytesUsed -= actionBytes(action)
        if (action is EditAction.Deformation) deformBytes -= action.bytes
        if (action is EditAction.LayerStructure) {
            for (layer in action.detached.values) detachedBytesUsed -= layer.bytes
            action.detached.clear()
        }
    }

    private fun clearRedoStack() {
        while (redoStack.isNotEmpty()) {
            releaseAction(redoStack.removeLast())
        }
        redoStamps.clear()
    }

    private fun pushEdit(action: EditAction) {
        clearRedoStack()
        // Таймлайновый redo тоже устарел: его снимок вернул бы кадры и cel'ы «как было»,
        // уничтожив только что нарисованное. Раньше он оставался живым — отсюда «Ctrl+Y съел штрих».
        clearTimelineRedo()
        val cost = actionBytes(action)
        val snapshotBytes = (action as? EditAction.Deformation)?.bytes ?: 0L
        while (undoStack.isNotEmpty() &&
            (undoStack.size >= MAX_HISTORY_ENTRIES || patchBytesUsed + cost > MAX_PATCH_HISTORY_BYTES ||
                (snapshotBytes > 0 && deformBytes + snapshotBytes > 256L * 1024 * 1024))) {
            releaseAction(undoStack.removeFirst())
            undoStamps.removeFirstOrNull()
        }
        undoStack.addLast(action)
        undoStamps.addLast(nextHistoryStamp())
        patchBytesUsed += cost
        deformBytes += snapshotBytes
    }

    data class AppliedEdit(
        val action: EditAction,
        val redo: Boolean,
        val switchedFrame: Boolean,
    )

    fun undoEdit(): AppliedEdit? {
        while (undoStack.isNotEmpty()) {
            val action = undoStack.removeLast()
            val stamp = undoStamps.removeLastOrNull() ?: 0L
            val outcome = applyEdit(action, redo = false)
            if (!outcome.applied) {
                releaseAction(action)
                continue
            }
            redoStack.addLast(action)
            redoStamps.addLast(stamp)
            return AppliedEdit(action, redo = false, switchedFrame = outcome.switchedFrame)
        }
        return null
    }

    fun redoEdit(): AppliedEdit? {
        while (redoStack.isNotEmpty()) {
            val action = redoStack.removeLast()
            val stamp = redoStamps.removeLastOrNull() ?: 0L
            val outcome = applyEdit(action, redo = true)
            if (!outcome.applied) {
                releaseAction(action)
                continue
            }
            undoStack.addLast(action)
            undoStamps.addLast(stamp)
            return AppliedEdit(action, redo = true, switchedFrame = outcome.switchedFrame)
        }
        return null
    }

    private data class EditOutcome(val applied: Boolean, val switchedFrame: Boolean)

    private fun applyEdit(action: EditAction, redo: Boolean): EditOutcome = when (action) {
        is EditAction.Deformation -> {
            val bake = action.pixels
            val index = frames.indexOfFirst { it.id == action.frameId }
            if (bake == null) EditOutcome(true, false)
            else if (index < 0) EditOutcome(false, false)
            else {
                val snapshot = if (redo) bake.after else bake.before
                val switched = activeFrameIndex != index
                val oldIndex = activeFrameIndex
                activeFrameIndex = index
                if (replaceActiveLayerPixels(snapshot.layerId, snapshot.rgba.copyOf())) {
                    selectedLayerId = snapshot.layerId
                    setOverscan(snapshot.layerId, if (redo) bake.overscanAfter else bake.overscanBefore)
                    EditOutcome(true, switched)
                } else {
                    activeFrameIndex = oldIndex
                    EditOutcome(false, false)
                }
            }
        }
        is EditAction.ToggleVisibility -> {
            val idx = layerEntries.indexOfFirst { it.info.id == action.layerId }
            if (idx >= 0) {
                layerEntries[idx] = layerEntries[idx].copy(visible = if (redo) action.after else action.before)
                EditOutcome(applied = true, switchedFrame = false)
            } else EditOutcome(applied = false, switchedFrame = false)
        }
        is EditAction.ReorderLayers -> {
            val order = if (redo) action.afterOrder else action.beforeOrder
            val byId = layerEntries.associateBy { it.info.id }
            if (order.size == layerEntries.size && order.all { byId.containsKey(it) }) {
                layerEntries.clear()
                order.forEach { layerEntries.add(checkNotNull(byId[it])) }
                EditOutcome(applied = true, switchedFrame = false)
            } else EditOutcome(applied = false, switchedFrame = false)
        }
        is EditAction.Stroke -> {
            val frameIdx = frames.indexOfFirst { it.id == action.frameId }
            val entry = layerEntries.firstOrNull { it.info.id == action.layerId }
            if (frameIdx < 0 || entry == null) {
                EditOutcome(applied = false, switchedFrame = false)
            } else {
                val buf = ensureMutableFrameLayerBuffer(frameIdx, entry.info)
                if (buf == null) {
                    EditOutcome(applied = false, switchedFrame = false)
                } else {
                    val switched = activeFrameIndex != frameIdx
                    activeFrameIndex = frameIdx
                    val patch = if (redo) action.after else action.before
                    applyPatchToRgba(buf, entry.info.width, entry.info.height, patch)
                    val celIndex = celStartIndex(action.layerId, frameIdx) ?: frameIdx
                    frames[celIndex].celArt.add(action.layerId)
                    invalidateCelThumbnail(frames[celIndex].id, action.layerId)
                    selectedLayerId = action.layerId
                    EditOutcome(applied = true, switchedFrame = switched)
                }
            }
        }
        is EditAction.LayerCurve -> {
            val curve = if (redo) action.after else action.before
            if (layerEntries.none { it.info.id == action.layerId }) {
                EditOutcome(applied = false, switchedFrame = false)
            } else {
                if (curve == null) layerCurves.remove(action.layerId) else layerCurves[action.layerId] = curve
                EditOutcome(applied = true, switchedFrame = false)
            }
        }
        is EditAction.LayerOpacity -> {
            val idx = layerEntries.indexOfFirst { it.info.id == action.layerId }
            if (idx < 0) {
                EditOutcome(applied = false, switchedFrame = false)
            } else {
                val value = if (redo) action.after else action.before
                val entry = layerEntries[idx]
                layerEntries[idx] = entry.copy(info = entry.info.copy(opacity = value))
                EditOutcome(applied = true, switchedFrame = false)
            }
        }
        is EditAction.LayerStructure -> applyLayerStructure(
            target = if (redo) action.afterEntries else action.beforeEntries,
            selectedTarget = if (redo) action.afterSelectedId else action.beforeSelectedId,
            action = action,
        )
    }

    /** Swaps the whole layer list, parking removed pixels in [action] so undo can restore them. */
    private fun applyLayerStructure(
        target: List<LayerEntry>,
        selectedTarget: Int?,
        action: EditAction.LayerStructure,
    ): EditOutcome {
        if (target.isEmpty() || target.size > MAX_LAYERS) return EditOutcome(applied = false, switchedFrame = false)
        val currentIds = layerEntries.mapTo(LinkedHashSet()) { it.info.id }
        val targetIds = target.mapTo(LinkedHashSet()) { it.info.id }
        if (targetIds.size != target.size) return EditOutcome(applied = false, switchedFrame = false)
        // Detach pixels of layers that leave the document.
        for (id in currentIds) {
            if (id in targetIds) continue
            var base: ByteArray? = null
            val cels = LinkedHashMap<Int, ByteArray>()
            val lengths = LinkedHashMap<Int, Int>()
            val art = LinkedHashSet<Int>()
            baseLayerPixels.remove(id)?.let { base = it }
            for (frame in frames) {
                val buffer = frame.layerBuffers.remove(id) ?: continue
                cels[frame.id] = buffer
                frame.celLengths.remove(id)?.let { lengths[frame.id] = it }
                if (frame.celArt.remove(id)) art.add(frame.id)
            }
            val detached = DetachedLayer(base, cels, lengths, art)
            action.detached[id] = detached
            detachedBytesUsed += detached.bytes
        }
        // Re-attach pixels of layers that return to the document.
        for (id in targetIds) {
            if (id in currentIds) continue
            val detached = action.detached.remove(id) ?: continue
            detachedBytesUsed -= detached.bytes
            detached.base?.let { baseLayerPixels[id] = it }
            for (frame in frames) {
                val buffer = detached.cels[frame.id] ?: continue
                frame.layerBuffers[id] = buffer
                detached.lengths[frame.id]?.let { frame.celLengths[id] = it }
                if (frame.id in detached.art) frame.celArt.add(id)
            }
        }
        layerEntries.clear()
        layerEntries.addAll(target)
        val selected = selectedTarget?.takeIf { id -> layerEntries.any { it.info.id == id } }
            ?: layerEntries.firstOrNull { it.previewable }?.info?.id
        selectedLayerId = selected
        invalidateAllCelThumbnails()
        return EditOutcome(applied = true, switchedFrame = false)
    }

    // --- Timeline operations ---

    fun timelineSnapshot(): TimelineSnapshot {
        val spans = celSpansByLayer()
        return TimelineSnapshot(
            frameCount = frames.size,
            activeIndex = activeFrameIndex,
            labels = frames.map { it.label },
            canUndoTimeline = timelineUndo.isNotEmpty(),
            canRedoTimeline = timelineRedo.isNotEmpty(),
            cels = spans,
            curves = LinkedHashMap(layerCurves),
            thumbnails = celThumbnails(spans),
        )
    }

    private fun celThumbKey(frameId: Int, layerId: Int): Long =
        (frameId.toLong() shl 32) or (layerId.toLong() and 0xFFFF_FFFFL)

    /**
     * Rasterizes (or reuses) the thumbnail of every cel that carries art, keyed by layer id and cel start
     * frame so the dock can look it up straight from a [CelSpan]. Runs on the render worker, the same
     * thread that paints the buffers, and hands back immutable pixel copies only.
     */
    private fun celThumbnails(spans: Map<Int, List<CelSpan>>): Map<Int, Map<Int, CelThumb>> {
        if (spans.isEmpty()) return emptyMap()
        val layersById = layerEntries.associateBy { it.info.id }
        val live = HashSet<Long>(celThumbCache.size)
        val out = LinkedHashMap<Int, Map<Int, CelThumb>>(spans.size)
        for ((layerId, layerSpans) in spans) {
            val info = layersById[layerId]?.takeIf { it.previewable }?.info ?: continue
            val perLayer = LinkedHashMap<Int, CelThumb>(layerSpans.size)
            for (span in layerSpans) {
                if (!span.hasArt) continue
                val cell = frames.getOrNull(span.start) ?: continue
                val buffer = cell.layerBuffers[layerId] ?: continue
                val key = celThumbKey(cell.id, layerId)
                val cached = celThumbCache[key]
                val thumb = if (cached != null && cached.buffer === buffer) {
                    cached.thumb
                } else {
                    val fresh = CelThumbnailRasterizer.rasterize(buffer, info.width, info.height) ?: continue
                    celThumbRasterizations++
                    if (celThumbCache.size >= MAX_THUMBNAIL_ENTRIES) celThumbCache.clear()
                    val entry = CachedCelThumb(buffer, fresh)
                    celThumbCache[key] = entry
                    fresh
                }
                live.add(key)
                perLayer[span.start] = thumb
            }
            if (perLayer.isNotEmpty()) out[layerId] = perLayer
        }
        // Forget thumbnails of cels that were deleted, so a long editing session keeps a bounded cache.
        if (celThumbCache.size > live.size) celThumbCache.keys.retainAll(live)
        return out
    }

    /** Drops the cached thumbnail of one cel after its pixels changed in place (stroke, undo, redo). */
    private fun invalidateCelThumbnail(frameId: Int, layerId: Int) {
        celThumbCache.remove(celThumbKey(frameId, layerId))
    }

    /** Drops the whole thumbnail cache after a structural change that can move pixels between cels. */
    private fun invalidateAllCelThumbnails() {
        celThumbCache.clear()
    }

    /** Exposure spans of every previewable layer, keyed by layer id and ordered by start frame. */
    fun celSpansByLayer(): Map<Int, List<CelSpan>> {
        val out = LinkedHashMap<Int, List<CelSpan>>()
        for (entry in layerEntries) {
            if (!entry.previewable) continue
            val spans = ArrayList<CelSpan>()
            frames.forEachIndexed { index, cell ->
                if (!cell.layerBuffers.containsKey(entry.info.id)) return@forEachIndexed
                val length = celLength(cell, entry.info.id).coerceAtMost(frames.size - index)
                spans.add(CelSpan(entry.info.id, index, length, cell.celArt.contains(entry.info.id)))
            }
            if (spans.isNotEmpty()) out[entry.info.id] = spans
        }
        return out
    }

    private fun layerBufferSize(info: LayerInfo): Int =
        Math.multiplyExact(Math.multiplyExact(info.width, info.height), 4)

    /** Next frame index after [from] that starts its own cel of this layer, or the timeline length. */
    private fun nextCelStart(layerId: Int, from: Int): Int {
        for (index in from + 1 until frames.size) {
            if (frames[index].layerBuffers.containsKey(layerId)) return index
        }
        return frames.size
    }

    /**
     * Keeps every exposure inside the timeline and inside the gap to the layer's next cel, so cels
     * never overlap and a span always resolves to exactly one drawing. Lengths of gone buffers drop.
     */
    private fun clampCelLengths() {
        frames.forEachIndexed { index, cell ->
            for (layerId in cell.layerBuffers.keys.toList()) {
                if (!cell.celLengths.containsKey(layerId)) cell.celLengths[layerId] = 1
            }
            for (layerId in cell.celLengths.keys.toList()) {
                if (!cell.layerBuffers.containsKey(layerId)) {
                    cell.celLengths.remove(layerId)
                    continue
                }
                val limit = (nextCelStart(layerId, index) - index).coerceAtLeast(1)
                cell.celLengths[layerId] = (cell.celLengths[layerId] ?: 1).coerceIn(1, limit)
            }
        }
    }

    private fun captureTimeline(): TimelineSnapshotInternal = TimelineSnapshotInternal(
        frames = frames.map { cell ->
            FrameSnapshot(
                id = cell.id,
                label = cell.label,
                // Ссылки, а не копии массивов: см. TimelineSnapshotInternal.structureBytes().
                layerBuffers = LinkedHashMap(cell.layerBuffers),
                celLengths = LinkedHashMap(cell.celLengths),
                celArt = LinkedHashSet(cell.celArt),
            )
        },
        activeIndex = activeFrameIndex,
        nextFrameId = nextFrameId,
    )

    private fun clearTimelineRedo() {
        while (timelineRedo.isNotEmpty()) {
            timelineBytesUsed -= timelineRedo.removeLast().structureBytes()
        }
        timelineRedoStamps.clear()
    }

    /**
     * Обрезка истории таймлайна: по числу снимков, по памяти структуры и по пикселям,
     * которые держит только история. Последняя запись не выбрасывается никогда — иначе
     * «отменить последнее действие» перестало бы работать на большом документе.
     */
    private fun trimTimelineHistory(stack: ArrayDeque<TimelineSnapshotInternal>, stamps: ArrayDeque<Long>) {
        while (stack.size > MAX_TIMELINE_HISTORY_ENTRIES ||
            (stack.size > 1 && timelineBytesUsed > MAX_TIMELINE_HISTORY_BYTES)) {
            timelineBytesUsed -= stack.removeFirst().structureBytes()
            stamps.removeFirstOrNull()
        }
        while (stack.size > 1 && timelineHeldPixels() > MAX_TIMELINE_HELD_PIXEL_BYTES) {
            timelineBytesUsed -= stack.removeFirst().structureBytes()
            stamps.removeFirstOrNull()
        }
        // Счётчик общий на обе истории: после обрезки он не должен уйти в минус.
        timelineBytesUsed = timelineBytesUsed.coerceAtLeast(0L)
    }

    private fun pruneEvictedFrameEdits() {
        val liveFrameIds = frames.mapTo(hashSetOf()) { it.id }
        val retainedUndo = ArrayList<EditAction>(undoStack.size)
        val retainedUndoStamps = ArrayList<Long>(undoStamps.size)
        undoStack.forEachIndexed { index, act ->
            if (act is EditAction.Stroke && act.frameId !in liveFrameIds) {
                patchBytesUsed -= actionBytes(act)
            } else {
                retainedUndo.add(act)
                retainedUndoStamps.add(undoStamps.elementAtOrNull(index) ?: 0L)
            }
        }
        undoStack.clear()
        undoStack.addAll(retainedUndo)
        undoStamps.clear()
        undoStamps.addAll(retainedUndoStamps)

        val retainedRedo = ArrayList<EditAction>(redoStack.size)
        val retainedRedoStamps = ArrayList<Long>(redoStamps.size)
        redoStack.forEachIndexed { index, act ->
            if (act is EditAction.Stroke && act.frameId !in liveFrameIds) {
                patchBytesUsed -= actionBytes(act)
            } else {
                retainedRedo.add(act)
                retainedRedoStamps.add(redoStamps.elementAtOrNull(index) ?: 0L)
            }
        }
        redoStack.clear()
        redoStack.addAll(retainedRedo)
        redoStamps.clear()
        redoStamps.addAll(retainedRedoStamps)
    }

    private fun pushTimelineUndo() {
        clearTimelineRedo()
        // Новая правка обнуляет и штриховой redo: иначе Ctrl+Y возвращал штрих «как было»,
        // затирая только что изменённый кадр — правка исчезала без всякого сообщения.
        clearRedoStack()
        val snap = captureTimeline()
        timelineUndo.addLast(snap)
        timelineUndoStamps.addLast(nextHistoryStamp())
        timelineBytesUsed += snap.structureBytes()
        trimTimelineHistory(timelineUndo, timelineUndoStamps)
    }

    fun seekFrame(index: Int): Boolean {
        if (index !in frames.indices || index == activeFrameIndex) return false
        activeFrameIndex = index
        return true
    }

    fun stepFrame(delta: Int, wrap: Boolean = false): Boolean {
        if (frames.size <= 1) return false
        val raw = activeFrameIndex + delta
        val next = if (wrap) ((raw % frames.size) + frames.size) % frames.size else raw
        if (next !in frames.indices || next == activeFrameIndex) return false
        activeFrameIndex = next
        return true
    }

    /** Advances within an inclusive playback range, wrapping to In only when requested. */
    fun stepFrameInRange(inFrame: Int, outFrame: Int, wrap: Boolean): Boolean {
        if (frames.size <= 1) return false
        val first = inFrame.coerceIn(0, frames.lastIndex)
        val last = outFrame.coerceIn(0, frames.lastIndex)
        if (first > last) return false
        val next = when {
            activeFrameIndex < first -> first
            activeFrameIndex >= last -> if (wrap) first else return false
            else -> activeFrameIndex + 1
        }
        if (next == activeFrameIndex) return false
        activeFrameIndex = next
        return true
    }

    /** Deletes a batch of frame columns across every track as one undoable multi-track ripple. */
    fun rippleDeleteFrames(indices: Set<Int>): Boolean {
        val valid = indices.filter { it in frames.indices }.toSortedSet()
        if (valid.isEmpty() || valid.size >= frames.size) return false
        pushTimelineUndo()
        val oldActive = activeFrameIndex
        val removedBefore = valid.count { it < oldActive }
        val activeRemoved = oldActive in valid
        for (index in valid.toList().asReversed()) frames.removeAt(index)
        activeFrameIndex = if (!activeRemoved) oldActive - removedBefore
            else (oldActive - removedBefore).coerceAtMost(frames.lastIndex)
        clampCelLengths()
        invalidateAllCelThumbnails()
        pruneEvictedFrameEdits()
        return true
    }

    /** Adds a blank frame after the active frame: every layer that owns pixels gets an empty cel there. */
    fun addBlankFrame(): Boolean {
        if (frames.size >= MAX_FRAMES) return false
        val targets = layerEntries.filter { it.previewable && hasLayerPixelsAnywhere(it.info.id) }
        var extraBytes = 0L
        for (entry in targets) extraBytes += layerBufferSize(entry.info)
        if (workingBytesUsed() + extraBytes > workingPixelBudget) return false
        pushTimelineUndo()
        val buffers = linkedMapOf<Int, ByteArray>()
        val lengths = linkedMapOf<Int, Int>()
        for (entry in targets) {
            buffers[entry.info.id] = ByteArray(layerBufferSize(entry.info)) // clean transparent blank frame
            lengths[entry.info.id] = 1
        }
        val id = nextFrameId++
        val insertAt = activeFrameIndex + 1
        frames.add(insertAt, FrameCell(id, "Frame $id", buffers, lengths))
        activeFrameIndex = insertAt
        clampCelLengths()
        return true
    }

    /** Duplicates the active frame (including every cel exposed on it) as a new one-frame drawing. */
    fun duplicateActiveFrame(): Boolean {
        if (frames.size >= MAX_FRAMES) return false
        val source = activeFrameIndex
        val copies = layerEntries.filter { it.previewable }.mapNotNull { entry ->
            layerPixelsForFrame(entry.info.id, source)?.let { entry to it }
        }
        var extraBytes = 0L
        for ((_, pixels) in copies) extraBytes += pixels.size
        if (workingBytesUsed() + extraBytes > workingPixelBudget) return false
        pushTimelineUndo()
        val buffers = linkedMapOf<Int, ByteArray>()
        val lengths = linkedMapOf<Int, Int>()
        val art = linkedSetOf<Int>()
        for ((entry, pixels) in copies) {
            buffers[entry.info.id] = pixels.copyOf()
            lengths[entry.info.id] = 1
            if (celHasArt(entry.info.id, source)) art.add(entry.info.id)
        }
        val id = nextFrameId++
        val insertAt = source + 1
        frames.add(insertAt, FrameCell(id, "Frame $id", buffers, lengths, art))
        activeFrameIndex = insertAt
        clampCelLengths()
        return true
    }

    /**
     * Holds the active frame one frame longer: inserts an empty cell right after it and extends every
     * cel exposed there by one frame, so the new frame shows the very same drawing without forking
     * per-layer pixel buffers (unlike [duplicateActiveFrame], which starts a new drawing everywhere).
     */
    fun holdFrame(): Boolean {
        if (frames.size >= MAX_FRAMES) return false
        val source = activeFrameIndex
        val exposures = ArrayList<Pair<Int, Int>>(layerEntries.size)
        for (entry in layerEntries) {
            if (!entry.previewable) continue
            val start = celStartIndex(entry.info.id, source) ?: continue
            exposures.add(start to entry.info.id)
        }
        pushTimelineUndo()
        val id = nextFrameId++
        val insertAt = source + 1
        frames.add(insertAt, FrameCell(id, "Frame $id"))
        // Every cel visible on the held frame keeps showing its pixels for one more frame.
        for ((start, layerId) in exposures) {
            val cell = frames[start]
            cell.celLengths[layerId] = celLength(cell, layerId) + 1
        }
        activeFrameIndex = insertAt
        clampCelLengths()
        return true
    }

    fun deleteActiveFrame(): Boolean {
        if (frames.size <= 1) return false
        pushTimelineUndo()
        frames.removeAt(activeFrameIndex)
        if (activeFrameIndex >= frames.size) activeFrameIndex = frames.lastIndex
        clampCelLengths()
        // If timeline undo could not retain this snapshot (e.g. >32 MiB), prune stale stroke edits immediately.
        if (timelineUndo.isEmpty()) pruneEvictedFrameEdits()
        return true
    }

    // --- Быстрые операции с кадрами (sprint 23) ---

    /**
     * Очищает рисунок одного слоя на кадре: cel остаётся на месте (экспозиция не меняется),
     * но пиксели становятся прозрачными. Это «стереть кадр», а не «удалить cel».
     *
     * Undo побайтовый: снимок таймлайна держит ссылку на прежний буфер, поэтому отмена
     * возвращает ровно те же байты (и ничего не копирует). Если стирать нечего — пустая
     * запись истории не создаётся.
     */
    fun clearActiveCel(layerId: Int): Boolean {
        val entry = layerEntries.firstOrNull { it.info.id == layerId && it.previewable } ?: return false
        val start = celStartIndex(layerId, activeFrameIndex) ?: return false
        val cell = frames[start]
        val existing = cell.layerBuffers[layerId] ?: return false
        if (existing.all { it == 0.toByte() }) return false
        if (workingBytesUsed() + existing.size > workingPixelBudget) return false
        pushTimelineUndo()
        cell.layerBuffers[layerId] = ByteArray(existing.size)
        cell.celArt.remove(layerId)
        invalidateAllCelThumbnails()
        return true
    }

    /**
     * Ключевые кадры дорожки: кадры, где начинается cel слоя (плюс кадр 0).
     *
     * @param layerId слой, чью дорожку смотрим; null — все видимые слои вместе
     */
    fun keyframeIndices(layerId: Int? = null): List<Int> {
        val starts = sortedSetOf<Int>()
        for ((index, cell) in frames.withIndex()) {
            for (id in cell.layerBuffers.keys) {
                if (layerId != null && id != layerId) continue
                starts.add(index)
            }
        }
        return TimelineFrameOps.keyframeIndices(starts, frames.size)
    }

    /**
     * Переход к следующему/предыдущему ключевому кадру. Это навигация: история и текстуры
     * слоёв не трогаются, обновляется только калька вокруг нового активного кадра.
     */
    fun stepKeyframe(direction: Int, wrap: Boolean = true, layerId: Int? = null): Boolean {
        if (frames.size <= 1) return false
        val target = TimelineFrameOps.nextKey(keyframeIndices(layerId), activeFrameIndex, direction, wrap) ?: return false
        if (target == activeFrameIndex) return false
        return seekFrame(target)
    }

    // --- Per-layer cel (exposure sheet) operations ---

    /** Starts a new empty drawing for one layer at [frameIndex]; other tracks are untouched. */
    fun addCel(layerId: Int, frameIndex: Int = activeFrameIndex): Boolean {
        if (frameIndex !in frames.indices) return false
        val entry = layerEntries.firstOrNull { it.info.id == layerId && it.previewable } ?: return false
        val cell = frames[frameIndex]
        if (cell.layerBuffers.containsKey(layerId)) return false
        val size = layerBufferSize(entry.info)
        if (workingBytesUsed() + size > workingPixelBudget) return false
        pushTimelineUndo()
        cell.layerBuffers[layerId] = ByteArray(size)
        cell.celLengths[layerId] = 1
        clampCelLengths()
        invalidateAllCelThumbnails()
        return true
    }

    /**
     * Inserts a frame right after [frameIndex] that holds a copy of this layer's drawing, leaving the
     * source cel exposed for its own frame only. Other layers simply stay exposed across the new frame.
     */
    fun duplicateCel(layerId: Int, frameIndex: Int = activeFrameIndex): Boolean {
        layerEntries.firstOrNull { it.info.id == layerId && it.previewable } ?: return false
        val start = celStartIndex(layerId, frameIndex) ?: return false
        val pixels = frames[start].layerBuffers[layerId] ?: return false
        if (frames.size >= MAX_FRAMES) return false
        if (workingBytesUsed() + pixels.size > workingPixelBudget) return false
        pushTimelineUndo()
        val id = nextFrameId++
        val cell = FrameCell(id, "Frame $id")
        cell.layerBuffers[layerId] = pixels.copyOf()
        cell.celLengths[layerId] = 1
        if (frames[start].celArt.contains(layerId)) cell.celArt.add(layerId)
        val insertAt = frameIndex + 1
        frames.add(insertAt, cell)
        frames[start].celLengths[layerId] = 1
        activeFrameIndex = insertAt
        clampCelLengths()
        invalidateAllCelThumbnails()
        return true
    }

    /** Holds the cel covering [frameIndex] one more frame, never past the next cel of that layer. */
    fun extendCel(layerId: Int, frameIndex: Int = activeFrameIndex): Boolean {
        val start = celStartIndex(layerId, frameIndex) ?: return false
        val cell = frames[start]
        val current = celLength(cell, layerId)
        val limit = nextCelStart(layerId, start) - start
        if (current >= limit) return false
        pushTimelineUndo()
        cell.celLengths[layerId] = (current + 1).coerceAtMost(limit)
        return true
    }

    /**
     * Меняет длительность группы рисунков (cel) на дорожке: длительность, сдвиг последующих
     * рисунков этой же дорожки (автоподтяжка) и подрезка пустого хвоста таймлайна пишутся в
     * историю **одной** записью — один `Ctrl+Z` возвращает и длину, и позиции сдвинутых кадров.
     */
    fun resizeCelGroup(layerId: Int, frameIndex: Int, newLength: Int, ripple: Boolean = true): Boolean {
        if (layerEntries.none { it.info.id == layerId && it.previewable }) return false
        val start = celStartIndex(layerId, frameIndex) ?: return false
        if (!ripple) {
            // Без автоподтяжки длительность ограничена только промежутком до следующего рисунка.
            val limit = (nextCelStart(layerId, start) - start).coerceAtLeast(1)
            val updated = newLength.coerceIn(1, limit)
            if (updated == celLength(frames[start], layerId)) return false
            pushTimelineUndo()
            frames[start].celLengths[layerId] = updated
            return true
        }
        val spans = celSpansByLayer()[layerId].orEmpty()
        val plan = RippleShift.plan(spans, start, newLength, frames.size) ?: return false
        if (frames.size + plan.framesToAppend > MAX_FRAMES) return false
        pushTimelineUndo()
        // 1. Сначала место справа, чтобы выросшая группа никого не срезала.
        repeat(plan.framesToAppend) {
            val id = nextFrameId++
            frames.add(FrameCell(id, "Frame $id"))
        }
        // 2. Переезд последующих рисунков этой дорожки (порядок важен: не перетираем соседа).
        for (move in RippleShift.orderedMoves(plan)) moveCel(layerId, move.from, move.to)
        // 3. Новая длительность, подрезка пустого хвоста, плейхед внутри таймлайна.
        frames[start].celLengths[layerId] = plan.newLength
        // Хвост режем только за пределами новой группы: иначе рост «съедался» бы сразу же.
        val trimmed = trimTrailingEmptyFrames(keepThrough = start + plan.newLength)
        activeFrameIndex = activeFrameIndex.coerceIn(0, frames.lastIndex)
        clampCelLengths()
        invalidateAllCelThumbnails()
        if (trimmed) pruneEvictedFrameEdits()
        return true
    }

    /**
     * Тянем **левый** край cel'а: рисунок переезжает на [newStart], а правый край остаётся на
     * месте, поэтому длительность меняется сама. Это тот же «hold frame», только с другой
     * стороны: растяжение влево = кадр держится дольше, вправо = короче.
     */
    fun resizeCelGroupLeft(layerId: Int, frameIndex: Int, newStart: Int): Boolean {
        if (layerEntries.none { it.info.id == layerId && it.previewable }) return false
        val start = celStartIndex(layerId, frameIndex) ?: return false
        val end = start + celLength(frames[start], layerId)
        // Левее не пускаем предыдущий рисунок этой дорожки, правее — минимум один кадр.
        val prevEnd = celSpansByLayer()[layerId].orEmpty()
            .filter { it.start < start }
            .maxOfOrNull { it.start + it.length } ?: 0
        val target = newStart.coerceIn(prevEnd, end - 1)
        if (target == start) return false
        val destination = frames.getOrNull(target) ?: return false
        if (destination.layerBuffers.containsKey(layerId)) return false
        pushTimelineUndo()
        moveCel(layerId, start, target)
        frames[target].celLengths[layerId] = end - target
        activeFrameIndex = activeFrameIndex.coerceIn(0, frames.lastIndex)
        clampCelLengths()
        invalidateAllCelThumbnails()
        return true
    }

    /**
     * Двигает всю дорожку группы (папки) во времени: все рисунки слоёв внутри неё
     * переезжают на [delta] кадров одной записью истории. Сдвиг ограничен краями
     * таймлайна, а переезд на занятую колонку отклоняется целиком — половину группы
     * двигать нельзя.
     */
    fun shiftCelGroup(groupLayerId: Int, delta: Int): Boolean {
        if (delta == 0) return false
        // Группа без детей просто не имеет рисунков — shiftCels вернёт false.
        return shiftCels(descendantIds(groupLayerId), delta)
    }

    fun shiftCels(layerIds: Set<Int>, delta: Int): Boolean {
        if (delta == 0 || layerIds.isEmpty()) return false
        val spansByLayer = celSpansByLayer()
        // (слой, кадр-начало, длительность) — Triple вместо локального data-класса.
        val moves = ArrayList<Triple<Int, Int, Int>>()
        var minStart = Int.MAX_VALUE
        var maxEnd = Int.MIN_VALUE
        for (id in layerIds) {
            for (span in spansByLayer[id].orEmpty()) {
                moves.add(Triple(id, span.start, span.length))
                minStart = minOf(minStart, span.start)
                maxEnd = maxOf(maxEnd, span.start + span.length)
            }
        }
        if (moves.isEmpty()) return false
        val shift = delta.coerceAtLeast(-minStart)
        if (shift == 0) return false
        val neededFrames = maxEnd + shift
        if (neededFrames > MAX_FRAMES) return false
        // Куда переезжает каждый рисунок: цели внутри сдвига освобождаются сами.
        val vacated = moves.mapTo(HashSet<Pair<Int, Int>>()) { (layerId, from, _) -> layerId to from }
        for ((layerId, from, _) in moves) {
            val to = from + shift
            if (to < 0) return false
            if (frames.getOrNull(to)?.layerBuffers?.containsKey(layerId) == true && (layerId to to) !in vacated) {
                return false
            }
        }
        pushTimelineUndo()
        while (frames.size < neededFrames) {
            val id = nextFrameId++
            frames.add(FrameCell(id, "Frame $id"))
        }
        // Порядок переезда: при сдвиге вправо — от последних кадров к первым, иначе наоборот.
        val ordered = if (shift > 0) moves.sortedByDescending { it.third } else moves.sortedBy { it.third }
        for ((layerId, from, _) in ordered) moveCel(layerId, from, from + shift)
        val trimmed = trimTrailingEmptyFrames()
        activeFrameIndex = activeFrameIndex.coerceIn(0, frames.lastIndex)
        clampCelLengths()
        invalidateAllCelThumbnails()
        if (trimmed) pruneEvictedFrameEdits()
        return true
    }

    /** Быстрые действия ±1 кадр к длительности группы рисунков (одна запись Undo). */
    fun stepCelGroupLength(layerId: Int, frameIndex: Int, delta: Int): Boolean {
        val start = celStartIndex(layerId, frameIndex) ?: return false
        val current = celLength(frames[start], layerId)
        return resizeCelGroup(layerId, start, current + delta)
    }

    /** Переносит рисунок слоя на другую колонку, сохраняя пиксели, длительность и флаг арта. */
    private fun moveCel(layerId: Int, from: Int, to: Int) {
        if (from == to || from !in frames.indices || to !in frames.indices) return
        val source = frames[from]
        val buffer = source.layerBuffers.remove(layerId) ?: return
        val length = source.celLengths.remove(layerId) ?: 1
        val art = source.celArt.remove(layerId)
        val target = frames[to]
        target.layerBuffers[layerId] = buffer
        target.celLengths[layerId] = length
        if (art) target.celArt.add(layerId)
    }

    /**
     * Снимает пустые кадры в конце таймлайна: после укорочения группы дорожка не тащит за собой
     * пустые колонки, а общая длина пересчитывается. Кадр плейхеда и чужие рисунки не срезаются.
     */
    private fun trimTrailingEmptyFrames(keepThrough: Int = 0): Boolean {
        val minimum = maxOf(activeFrameIndex + 1, keepThrough, 1)
        var removed = false
        while (frames.size > minimum && frames.size > 1) {
            val last = frames.last()
            if (last.layerBuffers.isNotEmpty()) break
            frames.removeAt(frames.lastIndex)
            removed = true
        }
        return removed
    }

    /** Removes the cel covering [frameIndex] from the frame that starts it. */
    fun deleteCel(layerId: Int, frameIndex: Int = activeFrameIndex): Boolean {
        val start = celStartIndex(layerId, frameIndex) ?: return false
        pushTimelineUndo()
        val cell = frames[start]
        cell.layerBuffers.remove(layerId)
        cell.celLengths.remove(layerId)
        cell.celArt.remove(layerId)
        return true
    }

    /** Whether painting the active cel would also change a previous/next frame used for onion skin. */
    fun activeCelIsSharedWithOnionNeighbor(
        layerId: Int, before: Int = 1, after: Int = 1, keyframesOnly: Boolean = false,
    ): Boolean {
        val activeStart = celStartIndex(layerId, activeFrameIndex) ?: return false
        return onionReferenceFrames(before, after).any { frame ->
            (!keyframesOnly || layerEntries.any { entry -> entry.previewable && celStartIndex(entry.info.id, frame) == frame }) &&
                celStartIndex(layerId, frame) == activeStart
        }
    }

    /**
     * Frame indices used as onion-skin references around the active frame: [before] предыдущих и
     * [after] следующих кадров, ближние первыми. Расширенная калька показывает до пяти с каждой
     * стороны; кадры за границами таймлайна просто не попадают в список.
     */
    fun onionReferenceFrames(before: Int = 1, after: Int = 1): List<Int> {
        if (frames.size <= 1) return emptyList()
        val back = before.coerceIn(0, ONION_MAX_DISTANCE)
        val forward = after.coerceIn(0, ONION_MAX_DISTANCE)
        val out = ArrayList<Int>(back + forward)
        for (distance in 1..back) {
            val index = activeFrameIndex - distance
            if (index >= 0) out.add(index)
        }
        for (distance in 1..forward) {
            val index = activeFrameIndex + distance
            if (index <= frames.lastIndex) out.add(index)
        }
        return out
    }

    /** Пары (смещение в кадрах, индекс кадра) для слотов кальки — в порядке отрисовки. */
    fun onionReferenceSlots(before: Int = 1, after: Int = 1, keyframesOnly: Boolean = false): List<Pair<Int, Int>> {
        if (frames.size <= 1) return emptyList()
        fun include(index: Int): Boolean = !keyframesOnly || layerEntries.any { entry ->
            entry.previewable && celStartIndex(entry.info.id, index) == index
        }
        val out = ArrayList<Pair<Int, Int>>(before + after)
        for (distance in 1..before.coerceIn(0, ONION_MAX_DISTANCE)) {
            val index = activeFrameIndex - distance
            if (index >= 0 && include(index)) out.add(-distance to index)
        }
        for (distance in 1..after.coerceIn(0, ONION_MAX_DISTANCE)) {
            val index = activeFrameIndex + distance
            if (index <= frames.lastIndex && include(index)) out.add(distance to index)
        }
        return out
    }

    fun undoTimeline(): Boolean {
        val snap = timelineUndo.removeLastOrNull() ?: return false
        val stamp = timelineUndoStamps.removeLastOrNull() ?: 0L
        timelineBytesUsed -= snap.structureBytes()
        // Снимок держит ссылки на те же буферы, поэтому восстановление ничего не выделяет и
        // не может «не влезть в бюджет». Раньше здесь стояла проверка `base + target > budget`,
        // и на холсте 4800x7000 с 79 слоями она отказывала всегда: отмена кадра не срабатывала.
        val current = captureTimeline()
        timelineRedo.addLast(current)
        timelineRedoStamps.addLast(stamp)
        timelineBytesUsed += current.structureBytes()
        trimTimelineHistory(timelineRedo, timelineRedoStamps)
        restoreTimeline(snap)
        return true
    }

    fun redoTimeline(): Boolean {
        val snap = timelineRedo.removeLastOrNull() ?: return false
        val stamp = timelineRedoStamps.removeLastOrNull() ?: 0L
        timelineBytesUsed -= snap.structureBytes()
        val current = captureTimeline()
        timelineUndo.addLast(current)
        timelineUndoStamps.addLast(stamp)
        timelineBytesUsed += current.structureBytes()
        trimTimelineHistory(timelineUndo, timelineUndoStamps)
        restoreTimeline(snap)
        return true
    }

    private fun restoreTimeline(snap: TimelineSnapshotInternal) {
        frames.clear()
        for (f in snap.frames) {
            // Буферы переиспользуются как есть: отмена структуры не должна копировать гигабайты.
            val map = linkedMapOf<Int, ByteArray>()
            f.layerBuffers.forEach { (k, v) -> map[k] = v }
            frames.add(FrameCell(f.id, f.label, map, LinkedHashMap(f.celLengths), LinkedHashSet(f.celArt)))
        }
        activeFrameIndex = snap.activeIndex.coerceIn(frames.indices)
        nextFrameId = snap.nextFrameId
        clampCelLengths()
        invalidateAllCelThumbnails()
    }

    /** Спринт 33: буфер пикселей за рамкой слоя (или `null`, если его нет). */
    internal fun overscanFor(layerId: Int): LayerDeform.Overscan? = overscanPixels[layerId]

    /** Спринт 33: положить/сбросить буфер пикселей за рамкой слоя. */
    internal fun setOverscan(layerId: Int, overscan: LayerDeform.Overscan?) {
        if (layerId < 0) return
        if (overscan == null || overscan.isEmpty) overscanPixels.remove(layerId)
        else overscanPixels[layerId] = overscan
    }

    /** Сколько слоёв имеет пиксели за рамкой (диагностика и тесты). */
    internal fun overscanLayerCount(): Int = overscanPixels.size

    // --- Сохранение и загрузка проекта (.vtproj) ---

    /**
     * Пишет проект в zip: текстовый манифест со структурой (холст, слои, кадры, cel'ы,
     * длительности) плюс сырые RGBA-буферы. Формат внутренний, версия в первой строке;
     * при несовпадении версии загрузка честно отказывает, а не читает мусор.
     *
     * Вызывается с рабочего потока рендера (пиксели живут там же).
     */
    fun saveProject(path: java.nio.file.Path) {
        val manifest = StringBuilder(1024)
        manifest.append(PROJECT_MAGIC).append(' ').append(PROJECT_VERSION).append('\n')
        manifest.append("canvas ").append(canvasWidth).append(' ').append(canvasHeight).append('\n')
        manifest.append("active ").append(activeFrameIndex).append('\n')
        manifest.append("nextFrame ").append(nextFrameId).append('\n')
        manifest.append("nextLayer ").append(nextLayerId).append('\n')
        manifest.append("selected ").append(selectedLayerId ?: -1).append('\n')
        manifest.append("passThrough ").append(passThroughLayerIds.joinToString(",")).append('\n')
        manifest.append("locked ").append(lockedLayerIds.joinToString(",")).append('\n')
        for (entry in layerEntries) {
            val info = entry.info
            manifest.append("layer ")
                .append(info.id).append(' ')
                .append(info.parentId).append(' ')
                .append(info.kindCode).append(' ')
                .append(info.x).append(' ')
                .append(info.y).append(' ')
                .append(info.width).append(' ')
                .append(info.height).append(' ')
                .append(info.opacity).append(' ')
                .append(if (info.isClipped) 1 else 0).append(' ')
                .append(if (info.hasAlphaChannel) 1 else 0).append(' ')
                .append(if (entry.visible) 1 else 0).append(' ')
                .append(info.blendMode.replace(' ', '_')).append(' ')
                .append(info.name.replace('\n', ' '))
                .append('\n')
        }
        for ((layerId, bytes) in baseLayerPixels) {
            manifest.append("base ").append(layerId).append(' ').append(bytes.size).append('\n')
        }
        // Спринт 33: пиксели за рамкой слоя — отдельные записи, формат тот же (сырые RGBA).
        for ((layerId, overscan) in overscanPixels) {
            if (overscan.isEmpty) continue
            manifest.append("overscan ")
                .append(layerId).append(' ')
                .append(overscan.left).append(' ')
                .append(overscan.top).append(' ')
                .append(overscan.width).append(' ')
                .append(overscan.height).append(' ')
                .append(overscan.rgba.size).append('\n')
        }
        for ((index, cell) in frames.withIndex()) {
            manifest.append("frame ").append(index).append(' ').append(cell.id).append(' ')
                .append(cell.label.replace('\n', ' ')).append('\n')
            for ((layerId, bytes) in cell.layerBuffers) {
                manifest.append("cel ").append(index).append(' ')
                    .append(layerId).append(' ')
                    .append(cell.celLengths[layerId] ?: 1).append(' ')
                    .append(if (layerId in cell.celArt) 1 else 0).append(' ')
                    .append(bytes.size).append('\n')
            }
        }
        java.util.zip.ZipOutputStream(
            java.io.BufferedOutputStream(java.nio.file.Files.newOutputStream(path)),
        ).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("manifest.txt"))
            zip.write(manifest.toString().toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for ((layerId, bytes) in baseLayerPixels) {
                zip.putNextEntry(java.util.zip.ZipEntry("base_$layerId"))
                zip.write(bytes)
                zip.closeEntry()
            }
            for ((layerId, overscan) in overscanPixels) {
                if (overscan.isEmpty) continue
                zip.putNextEntry(java.util.zip.ZipEntry("overscan_$layerId"))
                zip.write(overscan.rgba)
                zip.closeEntry()
            }
            for ((index, cell) in frames.withIndex()) {
                for ((layerId, bytes) in cell.layerBuffers) {
                    zip.putNextEntry(java.util.zip.ZipEntry("cel_${index}_$layerId"))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }
    }

    // --- Scene & Export Composition ---

    data class SceneSpec(
        val canvasWidth: Int,
        val canvasHeight: Int,
        val ops: IntArray,
        val params: FloatArray,
        val itemCount: Int,
        val activeLayerId: Int,
        val activeWidth: Int,
        val activeHeight: Int,
        val activeOffsetX: Int,
        val activeOffsetY: Int,
    )

    /** Builds the Renderer::setScene stream for the current layer stack and active selection.
     * In compositeCanvas mode, all visible loaded layers are composited bottom-to-top;
     * in isolated fallback mode (e.g. giant >4096 PSD canvas), only the selected layer is shown at (0,0) if visible. */
    fun buildSceneSpec(
        uploadedLayerIds: Set<Int>,
        isolateSelectedLayer: Boolean = false,
        excludeLayerId: Int = -1,
    ): SceneSpec {
        val active = selectedEntry?.takeIf { it.previewable && uploadedLayerIds.contains(it.info.id) }
        if (isolateSelectedLayer && compositeCanvas) {
            val info = active?.info
            if (info == null) return SceneSpec(canvasWidth, canvasHeight, IntArray(0), FloatArray(0), 0, -1, 0, 0, 0, 0)
            // Preserve canvas coordinates. Solo is a view, so layer/group visibility, opacity,
            // blend and clipping settings are neither applied in this view nor changed in the project.
            return SceneSpec(
                canvasWidth, canvasHeight, intArrayOf(0, info.id, 0, 0),
                floatArrayOf(info.width.toFloat(), 0f, 0f, info.height.toFloat(), info.x.toFloat(), info.y.toFloat(), 1f, 0f),
                1, info.id, info.width, info.height, info.x, info.y,
            )
        }
        if (!compositeCanvas) {
            val info = active?.info
            if (info == null) {
                return SceneSpec(
                    canvasWidth.coerceIn(1, 4096), canvasHeight.coerceIn(1, 4096),
                    IntArray(0), FloatArray(0), 0, -1, 0, 0, 0, 0,
                )
            }
            val visible = active.visible && info.opacity > 0f
            val ops = if (visible) intArrayOf(0, info.id, 0, 0) else IntArray(0)
            val opacity = if (info.opacity.isFinite()) info.opacity.coerceIn(0f, 1f) else 1f
            val params = if (visible) floatArrayOf(info.width.toFloat(), 0f, 0f, info.height.toFloat(), 0f, 0f, opacity, 0f) else FloatArray(0)
            return SceneSpec(
                info.width, info.height, ops, params, if (visible) 1 else 0,
                info.id, info.width, info.height, 0, 0,
            )
        }
        // Слои снизу вверх и маркеры групп: открытая папка уходит в поток как beginGroup/endGroup,
        // поэтому рендерер может применить её режим наложения (и маску, когда она появится) к
        // общему результату, а не к каждому слою по отдельности. Непрозрачность папки уже
        // размазана по детям через effectiveLayerOpacity, поэтому маркер несёт opacity = 1.
        val opsBuffer = ArrayList<Int>()
        val paramsBuffer = ArrayList<Float>()

        val emittedLayers = HashSet<Int>()

        fun emitLayer(entry: LayerEntry, opacity: Float) {
            val info = entry.info
            emittedLayers.add(info.id)
            opsBuffer.add(0) // kLayer
            opsBuffer.add(info.id)
            opsBuffer.add(blendCodeForPsd(info.blendMode))
            opsBuffer.add(if (info.isClipped) 1 else 0)
            paramsBuffer.add(info.width.toFloat())
            paramsBuffer.add(0f)
            paramsBuffer.add(0f)
            paramsBuffer.add(info.height.toFloat())
            paramsBuffer.add(info.x.toFloat())
            paramsBuffer.add(info.y.toFloat())
            paramsBuffer.add(opacity)
            paramsBuffer.add(0f)
        }

        fun emitGroupMarker(op: Int, info: LayerInfo) {
            opsBuffer.add(op)
            opsBuffer.add(info.id)
            opsBuffer.add(GROUP_PASS)
            opsBuffer.add(0)
            paramsBuffer.add(0f) // w
            paramsBuffer.add(0f)
            paramsBuffer.add(0f)
            paramsBuffer.add(0f) // h
            paramsBuffer.add(0f) // x
            paramsBuffer.add(0f) // y
            paramsBuffer.add(1f) // opacity: уже учтена в слоях
            paramsBuffer.add(0f)
        }

        fun emitSubtree(parentId: Int) {
            for (entry in layerEntries) {
                if (entry.info.parentId != parentId) continue
                val info = entry.info
                if (info.kindCode == GROUP_KIND) {
                    // Скрытая папка убирает всё поддерево — маркеры ей не нужны.
                    if (!isEffectivelyVisible(info.id)) continue
                    val opsMark = opsBuffer.size
                    val paramsMark = paramsBuffer.size
                    emitGroupMarker(GROUP_BEGIN, info)
                    emitSubtree(info.id)
                    if (opsBuffer.size == opsMark + 4) {
                        // Пустая папка: маркер без потомков не нужен.
                        while (opsBuffer.size > opsMark) opsBuffer.removeAt(opsBuffer.size - 1)
                        while (paramsBuffer.size > paramsMark) paramsBuffer.removeAt(paramsBuffer.size - 1)
                        continue
                    }
                    emitGroupMarker(GROUP_END, info)
                    continue
                }
                if (!entry.previewable || info.id !in uploadedLayerIds) continue
                if (!isEffectivelyVisible(info.id)) continue
                // Правка деформации: слой, чьи пиксели сейчас рисует AWT-оверлей, из композита
                // убирается. Иначе под превью оставался старый слой, и «перемещённый» кадр
                // выглядел как две копии — инструменты казались сломанными.
                if (info.id == excludeLayerId) continue
                val opacity = effectiveLayerOpacity(info.id) * curveOpacity(info.id, activeFrameIndex)
                if (opacity <= 0f) continue
                emitLayer(entry, opacity)
            }
        }

        emitSubtree(-1)
        // Страховка: слой с потерянным родителем всё равно попадает в сцену.
        for (entry in layerEntries) {
            val info = entry.info
            if (info.kindCode == GROUP_KIND || info.id in emittedLayers) continue
            if (!entry.previewable || info.id !in uploadedLayerIds) continue
            if (!isEffectivelyVisible(info.id)) continue
            if (info.id == excludeLayerId) continue
            val opacity = effectiveLayerOpacity(info.id)
            if (opacity <= 0f) continue
            emitLayer(entry, opacity)
        }
        val count = opsBuffer.size / 4
        val ops = opsBuffer.toIntArray()
        val params = paramsBuffer.toFloatArray()
        return SceneSpec(
            canvasWidth = canvasWidth,
            canvasHeight = canvasHeight,
            ops = ops,
            params = params,
            itemCount = count,
            activeLayerId = active?.info?.id ?: -1,
            activeWidth = active?.info?.width ?: 0,
            activeHeight = active?.info?.height ?: 0,
            activeOffsetX = active?.info?.x ?: 0,
            activeOffsetY = active?.info?.y ?: 0,
        )
    }

    /** Renders a frame (with all working layer buffers, strokes, visibility, and layer order) into a BufferedImage
     * suitable for FrameExporter (PNG, ZIP, GIF, MOV). */
    fun renderExportFrame(frameIndex: Int): BufferedImage {
        require(frameIndex in frames.indices) { "Frame index out of bounds: $frameIndex" }
        if (!compositeCanvas) {
            val active = selectedEntry?.takeIf { it.previewable }
                ?: layerEntries.firstOrNull { it.previewable && hasLayerPixels(it.info.id, frameIndex) }
                ?: error("No exportable layer in isolated session")
            val w = active.info.width
            val h = active.info.height
            require(w in 1..4096 && h in 1..4096) { "Export dimensions exceed 4096" }
            val image = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB_PRE)
            if (active.visible) {
                val rgba = layerPixelsForFrame(active.info.id, frameIndex)
                if (rgba != null) {
                    val opacity = if (active.info.opacity.isFinite()) (active.info.opacity.coerceIn(0f, 1f) * 255f).roundToInt() else 255
                    val composed = FlatRgbaCompositor.composeWithFx(
                        w, h,
                        listOf(FlatRgbaCompositor.Layer(0, 0, w, h, opacity, true, sanitizePremultiplied(rgba))),
                        fxStack,
                    )
                    writePremultipliedToImage(composed, image)
                }
            }
            return image
        }
        require(canvasWidth in 1..4096 && canvasHeight in 1..4096 && canvasWidth.toLong() * canvasHeight <= 16_000_000L) {
            "Canvas dimensions ${canvasWidth}x${canvasHeight} exceed interactive export limit"
        }
        val visibleEntries = ArrayList<Triple<LayerEntry, ByteArray, Int>>()
        var allNormalUnclipped = true
        for (entry in layerEntries) {
            if (!entry.previewable || !entry.visible || !isEffectivelyVisible(entry.info.id)) continue
            val rgba = layerPixelsForFrame(entry.info.id, frameIndex) ?: continue
            val animated = effectiveLayerOpacity(entry.info.id) * curveOpacity(entry.info.id, frameIndex)
            val opacity = (animated * 255f).roundToInt()
            if (opacity <= 0) continue
            val sanitized = sanitizePremultiplied(rgba)
            visibleEntries.add(Triple(entry, sanitized, opacity))
            val code = blendCodeForPsd(entry.info.blendMode)
            if ((code != 0 && code != 4) || entry.info.isClipped) allNormalUnclipped = false
        }
        val composed = if (allNormalUnclipped) {
            val compLayers = visibleEntries.map { (entry, sanitized, opacity) ->
                FlatRgbaCompositor.Layer(
                    x = entry.info.x,
                    y = entry.info.y,
                    width = entry.info.width,
                    height = entry.info.height,
                    opacity = opacity,
                    visible = true,
                    rgba = sanitized,
                )
            }
            FlatRgbaCompositor.compose(canvasWidth, canvasHeight, compLayers)
        } else {
            val budget = FlatRgbaCompositor.Budget(canvasWidth, canvasHeight)
            for ((entry, sanitized, opacity) in visibleEntries) {
                budget.addLayer(entry.info.width, entry.info.height, sanitized.size.toLong(), opacity)
            }
            val out = ByteArray(budget.canvasBytes.toInt())
            var clipBaseAlpha: ByteArray? = null
            for (idxInVisible in visibleEntries.indices) {
                val (entry, srcRgba, opacity) = visibleEntries[idxInVisible]
                val info = entry.info
                val code = blendCodeForPsd(info.blendMode)
                if (!info.isClipped) {
                    // Record potential clip base alpha lazily only if next visible layer is clipped, or clear previous clip base
                    clipBaseAlpha = null
                }
                // Check if any subsequent visible layer is clipped to this unclipped base
                val needsClipCapture = !info.isClipped && idxInVisible + 1 < visibleEntries.size && visibleEntries[idxInVisible + 1].first.info.isClipped
                val baseAlphaForThisClip = if (info.isClipped) clipBaseAlpha else null
                if (info.isClipped && baseAlphaForThisClip == null) {
                    // Clipped layer without a visible base contributes nothing
                    continue
                }
                val capturedAlpha = if (needsClipCapture) ByteArray(canvasWidth * canvasHeight) else null
                val x0 = maxOf(0L, info.x.toLong())
                val y0 = maxOf(0L, info.y.toLong())
                val x1 = minOf(canvasWidth.toLong(), info.x.toLong() + info.width)
                val y1 = minOf(canvasHeight.toLong(), info.y.toLong() + info.height)
                if (x1 > x0 && y1 > y0) {
                    for (y in y0 until y1) {
                        val cy = y.toInt()
                        for (x in x0 until x1) {
                            val cx = x.toInt()
                            val src = (((y - info.y) * info.width + (x - info.x)) * 4).toInt()
                            val pixelIdx = cy * canvasWidth + cx
                            val dst = pixelIdx * 4
                            val maskA = baseAlphaForThisClip?.let { it[pixelIdx].toInt() and 255 } ?: 255
                            if (maskA <= 0) continue
                            val effWeight = mul8(opacity, maskA)
                            if (effWeight <= 0) continue
                            val sr = mul8(srcRgba[src].toInt() and 255, effWeight)
                            val sg = mul8(srcRgba[src + 1].toInt() and 255, effWeight)
                            val sb = mul8(srcRgba[src + 2].toInt() and 255, effWeight)
                            val sa = mul8(srcRgba[src + 3].toInt() and 255, effWeight)
                            if (capturedAlpha != null) {
                                capturedAlpha[pixelIdx] = mul8(srcRgba[src + 3].toInt() and 255, opacity).toByte()
                            }
                            if (sa <= 0) continue
                            val dr = out[dst].toInt() and 255
                            val dg = out[dst + 1].toInt() and 255
                            val db = out[dst + 2].toInt() and 255
                            val da = out[dst + 3].toInt() and 255
                            val outA = (sa + mul8(da, 255 - sa)).coerceIn(0, 255)
                            out[dst] = blendChannel(dr, da, sr, sa, code).coerceAtMost(outA).toByte()
                            out[dst + 1] = blendChannel(dg, da, sg, sa, code).coerceAtMost(outA).toByte()
                            out[dst + 2] = blendChannel(db, da, sb, sa, code).coerceAtMost(outA).toByte()
                            out[dst + 3] = outA.toByte()
                        }
                    }
                }
                if (needsClipCapture) clipBaseAlpha = capturedAlpha
            }
            out
        }
        val image = BufferedImage(canvasWidth, canvasHeight, BufferedImage.TYPE_INT_ARGB_PRE)
        writePremultipliedToImage(FxPixelBaker.bake(canvasWidth, canvasHeight, composed, fxStack), image)
        return image
    }

    fun renderAllExportFrames(singleActiveOnly: Boolean = false): List<BufferedImage> =
        renderExportFrames(range = null, singleActiveOnly = singleActiveOnly)

    /**
     * Кадры для экспорта в заданном диапазоне (sprint 24).
     *
     * [range] = null — весь ролик (поведение до sprint 24). Диапазон зажимается по таймлайну
     * через [com.vibetoon.desktop.export.ExportFrameRange.resolve], поэтому «от 5 до 2»
     * из диалога не даёт пустой список: границы меняются местами, а не отбрасываются.
     */
    fun renderExportFrames(
        range: com.vibetoon.desktop.export.ExportFrameRange?,
        singleActiveOnly: Boolean = false,
    ): List<BufferedImage> {
        if (singleActiveOnly) return listOf(renderExportFrame(activeFrameIndex))
        if (frames.isEmpty()) return emptyList()
        val resolved = com.vibetoon.desktop.export.ExportFrameRange.resolve(range, frames.size)
        return resolved.indices().map { renderExportFrame(it) }
    }

    private fun sanitizePremultiplied(rgba: ByteArray): ByteArray {
        var needsClamp = false
        var i = 0
        while (i + 3 < rgba.size) {
            val a = rgba[i + 3].toInt() and 255
            if ((rgba[i].toInt() and 255) > a || (rgba[i + 1].toInt() and 255) > a || (rgba[i + 2].toInt() and 255) > a) {
                needsClamp = true
                break
            }
            i += 4
        }
        if (!needsClamp) return rgba
        val copy = rgba.copyOf()
        i = 0
        while (i + 3 < copy.size) {
            val a = copy[i + 3].toInt() and 255
            if ((copy[i].toInt() and 255) > a) copy[i] = a.toByte()
            if ((copy[i + 1].toInt() and 255) > a) copy[i + 1] = a.toByte()
            if ((copy[i + 2].toInt() and 255) > a) copy[i + 2] = a.toByte()
            i += 4
        }
        return copy
    }

    private fun writePremultipliedToImage(rgba: ByteArray, image: BufferedImage) {
        val dst = (image.raster.dataBuffer as DataBufferInt).data
        for (i in dst.indices) {
            val at = i * 4
            val r = rgba[at].toInt() and 255
            val g = rgba[at + 1].toInt() and 255
            val b = rgba[at + 2].toInt() and 255
            val a = rgba[at + 3].toInt() and 255
            dst[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
}
